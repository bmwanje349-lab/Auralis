#include "virtual_bass.h"

#include <algorithm>
#include <cmath>
#include <complex>

namespace auralis {

namespace {

constexpr double kPi = 3.14159265358979323846;
// Quality factors of the two sections of a fourth-order Butterworth filter.
constexpr double kButterworthQ1 = 0.54119610014619698;
constexpr double kButterworthQ2 = 1.30656296487637653;

// Analysis band-pass: the bass whose harmonics are built. The lower corner keeps inaudible rumble out
// (the paper removes everything under 20 Hz); the upper corner sits below the synthesis band.
constexpr double kAnalysisLowHz = 35.0;
constexpr double kAnalysisHighHz = 100.0;
// Synthesis band-pass: where the harmonics are kept. The paper illustrates 300-1000 Hz for small portable
// speakers; the lower corner here is set lower so the third harmonic of the deepest notes (about 45 Hz and up)
// is kept for headphones and larger speakers as well. The NLD hands over harmonics only, so a low corner is safe.
constexpr double kSynthesisLowHz = 130.0;
constexpr double kSynthesisHighHz = 1000.0;

// Frequencies at which the group delay of the bass path is measured to match the original's delay:
// the middle of the analysis band, and the middle of the synthesis band.
constexpr double kDelayProbeBassHz = 70.0;
constexpr double kDelayProbeHarmonicHz = 250.0;

// How hard the NLD is driven (after the envelope normalisation), and the amplifier gain at the Rock Maximum
// (amount = 1) as a multiple of the bass band's own level.
constexpr double kNldDrive = 2.5;
constexpr double kRockGain = 2.5;

// Level follower of the bass band: quick to rise (so kicks stay sharp), slow to fall (so the harmonics do not
// ripple within one cycle of a low note). Below the floor the bass is treated as silence.
constexpr double kAttackSeconds = 0.003;
constexpr double kReleaseSeconds = 0.100;
constexpr double kEnvFloor = 0.002;
constexpr double kEnvTiny = 1.0e-15;

// Enabling, disabling and amount changes ease over this time constant.
constexpr double kSmoothSeconds = 0.030;
constexpr double kSilent = 1.0e-4;
// Far below any audible level, keeps the filters out of denormal numbers during digital silence.
constexpr double kDenormGuard = 1.0e-20;

inline double timeConstantCoeff(double seconds, double sampleRate) noexcept {
    return 1.0 - std::exp(-1.0 / (seconds * sampleRate));
}

// The paper's Exp1: y = sign(x) (1 - e^-|x|) / (1 - e^-1). Odd-symmetric, so odd harmonics only; y(1) = 1.
inline double exp1(double x) noexcept {
    constexpr double kNormal = 1.0 / (1.0 - 0.36787944117144233);
    return std::copysign((1.0 - std::exp(-std::fabs(x))) * kNormal, x);
}

// Amplitude of the fundamental that the NLD produces from a sine of unit level (after the drive), found by
// integrating over one period. Subtracting this much of the linear signal leaves the harmonics alone.
inline double nldFundamentalGain() noexcept {
    constexpr int kPoints = 4096;
    double sum = 0.0;
    for (int n = 0; n < kPoints; ++n) {
        const double s = std::sin(2.0 * kPi * static_cast<double>(n) / kPoints);
        sum += exp1(kNldDrive * s) * s;
    }
    return 2.0 * sum / kPoints;
}

} // namespace

void VirtualBass::Biquad::lowPass(double fs, double hz, double q) noexcept {
    const double w0 = 2.0 * kPi * std::min(hz, fs * 0.45) / fs;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * q);
    const double a0 = 1.0 + alpha;
    b0 = ((1.0 - cw) * 0.5) / a0;
    b1 = (1.0 - cw) / a0;
    b2 = b0;
    a1 = (-2.0 * cw) / a0;
    a2 = (1.0 - alpha) / a0;
}

void VirtualBass::Biquad::highPass(double fs, double hz, double q) noexcept {
    const double w0 = 2.0 * kPi * std::min(hz, fs * 0.45) / fs;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * q);
    const double a0 = 1.0 + alpha;
    b0 = ((1.0 + cw) * 0.5) / a0;
    b1 = (-(1.0 + cw)) / a0;
    b2 = b0;
    a1 = (-2.0 * cw) / a0;
    a2 = (1.0 - alpha) / a0;
}

double VirtualBass::Biquad::delaySamples(double fs, double hz) const noexcept {
    const double w = 2.0 * kPi * hz / fs;
    const double dw = w * 0.01;
    const auto response = [this](double omega) {
        const std::complex<double> z1 = std::polar(1.0, -omega);
        const std::complex<double> z2 = z1 * z1;
        return (b0 + b1 * z1 + b2 * z2) / (1.0 + a1 * z1 + a2 * z2);
    };
    // Phase slope from the product of neighbouring responses, which needs no phase unwrapping.
    const std::complex<double> up = response(w + dw);
    const std::complex<double> down = response(w - dw);
    return -std::arg(up * std::conj(down)) / (2.0 * dw);
}

void VirtualBass::Filter4::lowPass(double fs, double hz) noexcept {
    first.lowPass(fs, hz, kButterworthQ1);
    second.lowPass(fs, hz, kButterworthQ2);
}

void VirtualBass::Filter4::highPass(double fs, double hz) noexcept {
    first.highPass(fs, hz, kButterworthQ1);
    second.highPass(fs, hz, kButterworthQ2);
}

void VirtualBass::prepare(int sampleRate) noexcept {
    sampleRate_ = static_cast<double>(std::max(8000, sampleRate));
    smoothCoeff_ = timeConstantCoeff(kSmoothSeconds, sampleRate_);
    attackCoeff_ = timeConstantCoeff(kAttackSeconds, sampleRate_);
    releaseCoeff_ = timeConstantCoeff(kReleaseSeconds, sampleRate_);
    analysisHigh_.highPass(sampleRate_, kAnalysisLowHz);
    analysisLow_.lowPass(sampleRate_, kAnalysisHighHz);
    synthesisHigh_.highPass(sampleRate_, kSynthesisLowHz);
    synthesisLow_.lowPass(sampleRate_, kSynthesisHighHz);
    fundamentalGain_ = nldFundamentalGain();

    // The original path waits as long as the bass path takes: the band-pass in front of the NLD at a bass
    // frequency, and the band-pass behind it at a harmonic frequency.
    const double bassPath = analysisHigh_.delaySamples(sampleRate_, kDelayProbeBassHz)
                          + analysisLow_.delaySamples(sampleRate_, kDelayProbeBassHz);
    const double harmonicPath = synthesisHigh_.delaySamples(sampleRate_, kDelayProbeHarmonicHz)
                              + synthesisLow_.delaySamples(sampleRate_, kDelayProbeHarmonicHz);
    const double total = std::isfinite(bassPath + harmonicPath) ? bassPath + harmonicPath : 0.0;
    delayFrames_ = static_cast<int>(std::clamp(std::lround(total), 1L, static_cast<long>(kRingFrames - 1)));
    resetState();
}

void VirtualBass::configure(bool enabled, double amount) noexcept {
    enabled_ = enabled;
    amountTarget_ = std::isfinite(amount) ? std::clamp(amount, 0.0, 1.0) : 0.0;
}

void VirtualBass::resetState() noexcept {
    analysisHigh_.reset();
    analysisLow_.reset();
    synthesisHigh_.reset();
    synthesisLow_.reset();
    ring_.fill(0.0f);
    writeIndex_ = 0;
    amount_ = amountTarget_;
    mix_ = 0.0;
    env_ = 0.0;
}

void VirtualBass::process(float* x, std::size_t frames) noexcept {
    if (x == nullptr || frames == 0) return;
    if (!enabled_ && mix_ <= kSilent) {
        if (running_) {
            resetState();
            running_ = false;
        }
        return;
    }
    if (!running_) {
        // Starting from silence: begin at the requested strength. Until real history exists the delay line holds the
        // first frame, so the delayed copy is continuous when it takes over from it and blending into it never steps.
        resetState();
        amount_ = amountTarget_;
        const float firstL = std::isfinite(x[0]) ? x[0] : 0.0f;
        const float firstR = std::isfinite(x[1]) ? x[1] : 0.0f;
        for (std::size_t k = 0; k < static_cast<std::size_t>(kRingFrames); ++k) {
            ring_[2 * k] = firstL;
            ring_[2 * k + 1] = firstR;
        }
        running_ = true;
    }

    const std::size_t mask = static_cast<std::size_t>(kRingFrames) - 1;
    const std::size_t delay = static_cast<std::size_t>(delayFrames_);
    const double mixTarget = enabled_ ? 1.0 : 0.0;
    for (std::size_t i = 0; i < frames; ++i) {
        mix_ += (mixTarget - mix_) * smoothCoeff_;
        amount_ += (amountTarget_ - amount_) * smoothCoeff_;

        const float inL = x[2 * i];
        const float inR = x[2 * i + 1];

        // Original path: delayed so it lines up with the synthesized harmonics.
        ring_[2 * writeIndex_] = inL;
        ring_[2 * writeIndex_ + 1] = inR;
        const std::size_t readIndex = (writeIndex_ - delay) & mask;
        const double delayedL = static_cast<double>(ring_[2 * readIndex]);
        const double delayedR = static_cast<double>(ring_[2 * readIndex + 1]);
        writeIndex_ = (writeIndex_ + 1) & mask;

        // Bass path: the centre of the stereo image, band-limited to the bass whose harmonics are built.
        double mid = 0.5 * (static_cast<double>(inL) + static_cast<double>(inR));
        if (!std::isfinite(mid)) mid = 0.0;
        const double bass = analysisLow_.process(analysisHigh_.process(mid + kDenormGuard));

        // Level reference: follow the bass level, quick to rise and slow to fall.
        const double magnitude = std::fabs(bass);
        env_ += (magnitude - env_) * (magnitude > env_ ? attackCoeff_ : releaseCoeff_);
        if (env_ < kEnvTiny) env_ = 0.0;

        // Nonlinear device on the level-normalised bass with its own fundamental taken out, scaled back to the
        // bass level; the synthesis band-pass then keeps only the harmonics.
        const double reference = std::max(env_, kEnvFloor);
        const double level = bass / reference;
        const double shaped = (exp1(kNldDrive * level) - fundamentalGain_ * level) * env_;
        const double harmonics = synthesisLow_.process(synthesisHigh_.process(shaped));

        // Amplifier: strength follows a gentle curve, 1.0 being the Rock Maximum.
        const double strength = std::max(amount_, 0.0);
        const double synthesized = harmonics * kRockGain * strength * std::sqrt(strength);

        // Combiner, blended in with the same smoothing as everything else.
        x[2 * i] = static_cast<float>(inL + (delayedL + synthesized - inL) * mix_);
        x[2 * i + 1] = static_cast<float>(inR + (delayedR + synthesized - inR) * mix_);
    }
}

} // namespace auralis
