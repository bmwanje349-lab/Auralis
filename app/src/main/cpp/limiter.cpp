#include "limiter.h"

#include <algorithm>
#include <cmath>

namespace auralis {

namespace {
constexpr double kLookaheadSeconds = 0.003;    // the gain ramps down over this long before a peak
constexpr double kHoldSeconds = 0.008;         // and stays down this long after it (bridges deep bass waves)
constexpr double kFastReleaseSeconds = 0.025;  // recovery after isolated peaks
constexpr double kSlowReleaseSeconds = 0.150;  // recovery while limiting hard and often
constexpr double kBusySeconds = 0.150;         // how far back "limiting hard and often" looks
constexpr float kBusyReference = 0.30f;        // average reduction (about -3 dB) that counts as fully busy
constexpr float kReleased = 1.0e-5f;           // closer to unity than this is unity (-0.0001 dB)

double besselI0(double x) noexcept {
    double sum = 1.0, term = 1.0;
    for (int k = 1; k < 50; ++k) {
        term *= (x / (2.0 * k)) * (x / (2.0 * k));
        sum += term;
        if (term < 1.0e-12 * sum) break;
    }
    return sum;
}

double coefficientFor(double seconds, int sampleRate) noexcept {
    return 1.0 - std::exp(-1.0 / (seconds * sampleRate));
}
}  // namespace

OutputLimiter::OutputLimiter(int sampleRate, double ceilingDb) {
    sampleRate = std::max(sampleRate, 8000);
    ceiling_ = static_cast<float>(std::pow(10.0, std::min(ceilingDb, 0.0) / 20.0));
    lookahead_ = std::max<std::size_t>(8, static_cast<std::size_t>(std::lround(kLookaheadSeconds * sampleRate)));
    window_ = lookahead_ + static_cast<std::size_t>(std::lround(kHoldSeconds * sampleRate));
    // The interpolator sees a peak half its kernel after it happened, so the audio waits that much longer.
    latency_ = lookahead_ + kTaps / 2;
    delay_.assign(latency_ * 2, 0.0f);

    // Windowed-sinc interpolation at 1/4, 2/4 and 3/4 of the way between two samples: 24 taps per
    // phase, Kaiser window, each phase normalised to unity. (A 12-tap kernel, as in the BS.1770 meter,
    // misses up to 0.8 dB on noisy transients such as cymbals.)
    constexpr double kPi = 3.14159265358979323846;
    constexpr double kBeta = 9.0;
    for (int p = 0; p < kPhases; ++p) {
        const double fraction = (p + 1) / 4.0;
        double total = 0.0;
        double raw[kTaps];
        for (int k = 0; k < kTaps; ++k) {
            const double d = (kTaps / 2 - 1) + fraction - k;
            const double x = kPi * d;
            const double sinc = std::fabs(x) < 1.0e-12 ? 1.0 : std::sin(x) / x;
            const double r = d / (kTaps / 2);
            const double window = besselI0(kBeta * std::sqrt(std::max(0.0, 1.0 - r * r))) / besselI0(kBeta);
            raw[k] = sinc * window;
            total += raw[k];
        }
        for (int k = 0; k < kTaps; ++k) phase_[p][k] = static_cast<float>(raw[k] / total);
    }

    queueIndex_.assign(window_ + 2, 0);
    queueValue_.assign(window_ + 2, 1.0f);

    // Two moving averages whose combined reach is exactly lookahead_ + 1 frames.
    const std::size_t total = lookahead_ + 2;
    const std::size_t first = (total + 1) / 2;
    ring1_.assign(first, 1.0f);
    ring2_.assign(total - first, 1.0f);

    alphaFast_ = static_cast<float>(coefficientFor(kFastReleaseSeconds, sampleRate));
    alphaSlow_ = static_cast<float>(coefficientFor(kSlowReleaseSeconds, sampleRate));
    alphaBusy_ = static_cast<float>(coefficientFor(kBusySeconds, sampleRate));
    reset();
}

void OutputLimiter::clearAverages() noexcept {
    std::fill(ring1_.begin(), ring1_.end(), 1.0f);
    std::fill(ring2_.begin(), ring2_.end(), 1.0f);
    sum1_ = static_cast<double>(ring1_.size());
    sum2_ = static_cast<double>(ring2_.size());
    pos1_ = pos2_ = 0;
    gain_ = 1.0f;
}

void OutputLimiter::reset() noexcept {
    std::fill(delay_.begin(), delay_.end(), 0.0f);
    delayPos_ = 0;
    skip_ = latency_;
    held_ = 0;
    for (auto& channel : history_) std::fill(std::begin(channel), std::end(channel), 0.0f);
    historyPos_ = 0;
    queueHead_ = queueTail_ = 0;
    frame_ = 0;
    envelope_ = 1.0f;
    busy_ = 0.0f;
    quiet_ = 0;
    clearAverages();
}

double OutputLimiter::gainReductionDb() const noexcept {
    return gain_ >= 1.0f ? 0.0 : 20.0 * std::log10(std::max(gain_, 1.0e-6f));
}

float OutputLimiter::slidingMinimum(float required) noexcept {
    const std::size_t size = queueIndex_.size();
    while (queueTail_ > queueHead_ && queueValue_[(queueTail_ - 1) % size] >= required) --queueTail_;
    queueIndex_[queueTail_ % size] = frame_;
    queueValue_[queueTail_ % size] = required;
    ++queueTail_;
    while (queueIndex_[queueHead_ % size] + window_ < frame_) ++queueHead_;
    return queueValue_[queueHead_ % size];
}

float OutputLimiter::releaseEnvelope(float minimum) noexcept {
    if (minimum <= envelope_) {
        envelope_ = minimum;
    } else {
        // Recover quickly after isolated peaks, slowly while the limiter is busy all the time.
        const float busy = std::min(1.0f, busy_ / kBusyReference);
        const float alpha = alphaFast_ + (alphaSlow_ - alphaFast_) * busy;
        envelope_ += (1.0f - envelope_) * alpha;
        if (envelope_ > minimum) envelope_ = minimum;
        if (1.0f - envelope_ < kReleased) envelope_ = 1.0f;
    }
    busy_ += ((1.0f - envelope_) - busy_) * alphaBusy_;
    return envelope_;
}

float OutputLimiter::smooth(float value) noexcept {
    if (value >= 1.0f) {
        ++quiet_;
    } else {
        quiet_ = 0;
    }
    if (quiet_ > ring1_.size() + ring2_.size()) {
        // Everything in both averages is exactly 1: keep it exact, with no rounding drift.
        if (gain_ != 1.0f || sum1_ != static_cast<double>(ring1_.size())) clearAverages();
        return 1.0f;
    }
    sum1_ += static_cast<double>(value) - ring1_[pos1_];
    ring1_[pos1_] = value;
    if (++pos1_ == ring1_.size()) pos1_ = 0;
    const float stage1 = static_cast<float>(sum1_ / static_cast<double>(ring1_.size()));
    sum2_ += static_cast<double>(stage1) - ring2_[pos2_];
    ring2_[pos2_] = stage1;
    if (++pos2_ == ring2_.size()) pos2_ = 0;
    const float g = static_cast<float>(sum2_ / static_cast<double>(ring2_.size()));
    return std::min(1.0f, g);
}

float OutputLimiter::step(float left, float right) noexcept {
    const float in[2] = {left, right};
    float peak = 0.0f;
    for (int c = 0; c < 2; ++c) {
        float* h = history_[c];
        h[historyPos_] = h[historyPos_ + kTaps] = in[c];
        const float* window = h + historyPos_ + 1;  // oldest .. newest
        // The sample half a kernel back, plus what lies a quarter, half and three quarters of the way to the next.
        float p = std::fabs(window[kTaps / 2 - 1]);
        for (int ph = 0; ph < kPhases; ++ph) {
            float acc = 0.0f;
            for (int k = 0; k < kTaps; ++k) acc += phase_[ph][k] * window[k];
            p = std::max(p, std::fabs(acc));
        }
        peak = std::max(peak, p);
    }
    if (++historyPos_ == kTaps) historyPos_ = 0;
    // A sample that is not finite must not poison the gain.
    const float required = (peak > ceiling_ && std::isfinite(peak)) ? ceiling_ / peak : 1.0f;
    const float minimum = slidingMinimum(required);
    ++frame_;
    gain_ = smooth(releaseEnvelope(minimum));
    return gain_;
}

std::size_t OutputLimiter::process(const float* in, float* out, std::size_t frames) noexcept {
    if (in == nullptr || out == nullptr) return 0;
    std::size_t written = 0;
    for (std::size_t i = 0; i < frames; ++i) {
        const float l = in[2 * i], r = in[2 * i + 1];
        const float inL = std::isfinite(l) ? l : 0.0f, inR = std::isfinite(r) ? r : 0.0f;
        const float g = step(inL, inR);
        // The frame leaving is the one that entered latency_ frames ago: the slot about to be overwritten.
        const float outL = delay_[2 * delayPos_], outR = delay_[2 * delayPos_ + 1];
        delay_[2 * delayPos_] = inL;
        delay_[2 * delayPos_ + 1] = inR;
        if (++delayPos_ == latency_) delayPos_ = 0;
        ++held_;
        if (skip_ > 0) {  // what is leaving is start-up silence, not music
            --skip_;
            continue;
        }
        --held_;
        out[2 * written] = std::clamp(outL * g, -1.0f, 1.0f);
        out[2 * written + 1] = std::clamp(outR * g, -1.0f, 1.0f);
        ++written;
    }
    return written;
}

std::size_t OutputLimiter::flush(float* out, std::size_t maxFrames) noexcept {
    if (out == nullptr) return 0;
    std::size_t written = 0;
    while (written < maxFrames && held_ > 0) {
        const float g = step(0.0f, 0.0f);  // silence follows the end
        const float outL = delay_[2 * delayPos_], outR = delay_[2 * delayPos_ + 1];
        delay_[2 * delayPos_] = 0.0f;
        delay_[2 * delayPos_ + 1] = 0.0f;
        if (++delayPos_ == latency_) delayPos_ = 0;
        if (skip_ > 0) {  // a stream shorter than the delay: its start-up silence still has to pass
            --skip_;
            continue;
        }
        --held_;
        out[2 * written] = std::clamp(outL * g, -1.0f, 1.0f);
        out[2 * written + 1] = std::clamp(outR * g, -1.0f, 1.0f);
        ++written;
    }
    return written;
}

}  // namespace auralis
