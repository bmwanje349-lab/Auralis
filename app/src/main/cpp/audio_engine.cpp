#include "audio_engine.h"
#include "poweramp/poweramp_engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>

namespace auralis {
namespace {
constexpr double kPi = 3.1415926535897932384626433832795;
inline double clampd(double v, double lo, double hi) noexcept { return std::max(lo, std::min(hi, v)); }
constexpr double kMaxVolumeBoostDb = 15.0;

// Multiplies the block by a gain that glides to its target. At a settled gain of exactly 1 nothing is written.
void glideGain(float* x, std::size_t frames, double& gain, double target, double smooth) noexcept {
    if (gain == 1.0 && target == 1.0) return;
    for (std::size_t i = 0; i < frames; ++i) {
        gain += (target - gain) * smooth;
        if (std::abs(target - gain) < 1.0e-6) gain = target;
        x[2 * i] = static_cast<float>(x[2 * i] * gain);
        x[2 * i + 1] = static_cast<float>(x[2 * i + 1] * gain);
    }
}
}

double BiquadState::process(double x, const BiquadCoefficients& c) noexcept {
    const double y = c.b0 * x + z1;
    z1 = c.b1 * x - c.a1 * y + z2;
    z2 = c.b2 * x - c.a2 * y;
    return y;
}

bool calculateBiquad(int sampleRate, int frequencyHz, EqFilterType type,
                     double q, double gainDb, BiquadCoefficients& out) noexcept {
    if (sampleRate <= 0 || frequencyHz < 1 || frequencyHz > 24000 ||
        q < 0.1 || q > 12.0 || gainDb < -15.0 || gainDb > 15.0) return false;
    // Native kernel 0x306FD8 operation order, in double precision. Q and gain arrive as Float32.
    const double qd = static_cast<double>(static_cast<float>(q));
    const double gd = static_cast<double>(static_cast<float>(gainDb));
    // The kernel clamps the frequency to [0, sampleRate/2 - 1].
    const int nyquist = sampleRate / 2;
    const int f = frequencyHz < nyquist ? frequencyHz : nyquist - 1;
    const double w = static_cast<double>(f) * (2.0 * kPi) / static_cast<double>(sampleRate);
    const double c = std::cos(w);
    const double s = std::sin(w);
    const double alpha = s / (qd + qd);
    double b0, b1, b2, a0, a1, a2;
    switch (type) {
        case EqFilterType::LowPass: {
            const double t = 1.0 - c;
            b0 = t * 0.5; b1 = t; b2 = b0;
            a0 = alpha + 1.0; a1 = c * -2.0; a2 = 1.0 - alpha; break;
        }
        case EqFilterType::HighPass: {
            const double t = c + 1.0;
            b0 = t * 0.5; b1 = -t; b2 = b0;
            a0 = alpha + 1.0; a1 = c * -2.0; a2 = 1.0 - alpha; break;
        }
        case EqFilterType::BandPass:
            b0 = alpha; b1 = 0.0; b2 = -alpha;
            a0 = alpha + 1.0; a1 = c * -2.0; a2 = 1.0 - alpha; break;
        case EqFilterType::Peaking: {
            const double A = std::pow(10.0, gd * 0.025);
            const double aA = alpha * A;
            const double aOverA = alpha / A;
            b0 = aA + 1.0; b1 = c * -2.0; b2 = 1.0 - aA;
            a0 = aOverA + 1.0; a1 = b1; a2 = 1.0 - aOverA; break;
        }
        case EqFilterType::LowShelf: {
            const double A = std::pow(10.0, gd * 0.025);
            const double sqrtA = std::sqrt(A);
            const double Ap1 = A + 1.0, Am1 = A + -1.0;
            const double Am1c = Am1 * c;
            const double d5 = Ap1 - Am1c;
            const double beta = sqrtA * (alpha + alpha);
            b0 = (d5 + beta) * A;
            const double Ap1c = Ap1 * c;
            const double t1 = Am1 - Ap1c;
            b1 = A * (t1 + t1);
            b2 = (d5 - beta) * A;
            const double e5 = Am1c + Ap1;
            a0 = e5 + beta;
            a1 = (Ap1c + Am1) * -2.0;
            a2 = e5 - beta; break;
        }
        case EqFilterType::HighShelf: {
            const double A = std::pow(10.0, gd * 0.025);
            const double sqrtA = std::sqrt(A);
            const double Ap1 = A + 1.0, Am1 = A + -1.0;
            const double Am1c = Am1 * c;
            const double d5 = Am1c + Ap1;
            const double beta = sqrtA * (alpha + alpha);
            b0 = (d5 + beta) * A;
            const double Ap1c = Ap1 * c;
            b1 = (A * -2.0) * (Ap1c + Am1);
            b2 = (d5 - beta) * A;
            const double e5 = Ap1 - Am1c;
            a0 = e5 + beta;
            const double t3 = Am1 - Ap1c;
            a1 = t3 + t3;
            a2 = e5 - beta; break;
        }
        default: return false;
    }
    if (!std::isfinite(a0) || std::abs(a0) < std::numeric_limits<double>::epsilon()) return false;
    const double inv = 1.0 / a0;  // the kernel multiplies by the reciprocal instead of dividing
    out = {b0 * inv, b1 * inv, b2 * inv, a1 * inv, a2 * inv};
    return true;
}

double evaluateBiquadMagnitudeDb(const BiquadCoefficients& c, double frequencyHz,
                                  double sampleRate) noexcept {
    if (sampleRate <= 0.0) return -std::numeric_limits<double>::infinity();
    const double w = 2.0 * kPi * frequencyHz / sampleRate;
    const double cr = std::cos(w), ci = -std::sin(w);
    const double cr2 = std::cos(2.0 * w), ci2 = -std::sin(2.0 * w);
    const double nr = c.b0 + c.b1 * cr + c.b2 * cr2;
    const double ni = c.b1 * ci + c.b2 * ci2;
    const double dr = 1.0 + c.a1 * cr + c.a2 * cr2;
    const double di = c.a1 * ci + c.a2 * ci2;
    const double den = dr * dr + di * di;
    if (den <= 0.0) return 0.0;
    const double mag = std::sqrt((nr * nr + ni * ni) / den);
    return 20.0 * std::log10(std::max(mag, 1e-15));
}

void ReplayGain::configure(int type, int source, int defaultGainMb, int preampMb) noexcept {
    type_ = (type >= 0 && type <= 2) ? type : 0;
    source_ = (source == 1) ? 1 : 0;
    defaultGainMb_ = defaultGainMb;
    preampMb_ = preampMb;
}

double ReplayGain::dbToLinear(double db) noexcept { return std::pow(10.0, db / 20.0); }
double ReplayGain::millibelsToLinear(double millibels) noexcept { return std::pow(10.0, millibels / 2000.0); }

// Native routine 0x320348, Float32 throughout:
//   type 0 -> 0 mB; no tags at all -> default gain only (no preamp);
//   album source uses album tags, falling back to track tags; track source uses track tags only
//   (album-only tags then give 0 mB, not the default); requested = fmaf(tagGainDb, 100, preamp);
//   type 2 caps it at 2000*log10f(1/peak) when peak > 0 (fminnm; an infinite peak caps to -inf).
float ReplayGain::appliedMillibels(const ReplayGainMetadata& m) const noexcept {
    if (type_ == 0) return 0.0f;
    if (!m.albumAvailable && !m.trackAvailable) return static_cast<float>(defaultGainMb_);
    float gainDb, peak;
    if (source_ == 0 && m.albumAvailable) {
        gainDb = static_cast<float>(m.albumGainDb); peak = static_cast<float>(m.albumPeakLinear);
    } else if (m.trackAvailable) {
        gainDb = static_cast<float>(m.trackGainDb); peak = static_cast<float>(m.trackPeakLinear);
    } else {
        return 0.0f;
    }
    float mb = std::fmaf(gainDb, 100.0f, static_cast<float>(preampMb_));
    if (type_ == 2 && peak > 0.0f) {
        const float cap = std::log10(1.0f / peak) * 2000.0f;
        mb = std::fmin(cap, mb);
    }
    return mb;
}

double ReplayGain::linearGain(const ReplayGainMetadata& m) const noexcept {
    if (type_ == 0) return 1.0;
    return millibelsToLinear(static_cast<double>(appliedMillibels(m)));
}

void StereoWide::configure(bool enabled, double sliderPercent) noexcept {
    enabled_ = enabled;

    // The native parameter handler receives a normalized Float32 slider value,
    // clamps it to [0,1], then computes g = fma(p, 2, 1) in Float32 and stores
    // that Float32 result at context +0xC0. Reproduce those rounding points.
    const float percent = static_cast<float>(sliderPercent);
    const float normalized = std::isnan(percent)
        ? 0.0f
        : std::max(0.0f, std::min(percent / 100.0f, 1.0f));
    sideGain_ = std::fma(2.0f, normalized, 1.0f);
    widthActive_ = normalized != 0.0f;
}
void StereoWide::process(float* x, std::size_t frames) const noexcept {
    if (!enabled_ || !widthActive_ || x == nullptr) return;
    const float g = sideGain_;
    for (std::size_t i = 0; i < frames; ++i) {
        const float l = x[2 * i], r = x[2 * i + 1];

        // Poweramp computes the common-mode sample first, derives each side
        // independently as channel - mid, and uses fused multiply-add for output.
        // This is algebraically equivalent to (L-R)/2 but matches native Float32
        // rounding and FMLA behavior more closely.
        const float mid = (l + r) * 0.5f;
        x[2 * i] = std::fma(l - mid, g, mid);
        x[2 * i + 1] = std::fma(r - mid, g, mid);
    }
}
void StereoWide::process(double* x, std::size_t frames) const noexcept {
    if (!enabled_ || !widthActive_ || x == nullptr) return;
    // Poweramp's double callback converts its Float32 context gain to double;
    // it does not derive a separate higher-precision slider coefficient.
    const double g = static_cast<double>(sideGain_);
    for (std::size_t i = 0; i < frames; ++i) {
        const double l = x[2 * i], r = x[2 * i + 1];
        const double mid = (l + r) * 0.5;
        x[2 * i] = std::fma(l - mid, g, mid);
        x[2 * i + 1] = std::fma(r - mid, g, mid);
    }
}

void Balance::configure(bool enabled, double normalized) noexcept {
    enabled_ = enabled;
    // Native handler (plugin type 3, 0x21FE5C): the value is a Float32; > 1 clamps to 1,
    // while < -1 and NaN both clamp to -1. Positive attenuates the left channel and
    // negative the right, with gain = exp2f(value * +/-7.97263) (log2(10) * 2.4, from
    // 0xC0FF1FC4 / 0x40FF1FC4). The extremes +/-1 store an exact zero gain, so that
    // channel is silenced rather than reduced by 48 dB.
    float p = static_cast<float>(normalized);
    if (p > 1.0f) p = 1.0f;
    else if (!(p >= -1.0f)) p = -1.0f;
    balance_ = static_cast<double>(p);
    leftGain_ = 1.0;
    rightGain_ = 1.0;
    const auto bits = [](std::uint32_t b) { float f; std::memcpy(&f, &b, 4); return f; };
    if (p > 0.0f) {
        leftGain_ = (p == 1.0f) ? 0.0 : static_cast<double>(std::exp2(p * bits(0xC0FF1FC4u)));
    } else if (p < 0.0f) {
        rightGain_ = (p == -1.0f) ? 0.0 : static_cast<double>(std::exp2(p * bits(0x40FF1FC4u)));
    }
}
void Balance::process(float* x, std::size_t frames) const noexcept {
    if (!enabled_ || x == nullptr || balance_ == 0.0) return;
    const float left = static_cast<float>(leftGain_);
    const float right = static_cast<float>(rightGain_);
    for (std::size_t i = 0; i < frames; ++i) {
        x[2 * i] *= left;
        x[2 * i + 1] *= right;
    }
}
void Mono::process(float* x, std::size_t frames) const noexcept {
    if (!enabled_ || x == nullptr) return;
    for (std::size_t i = 0; i < frames; ++i) {
        const float mid = (x[2 * i] + x[2 * i + 1]) * 0.5f;
        x[2 * i] = mid;
        x[2 * i + 1] = mid;
    }
}

AuralisDsp::AuralisDsp(int sampleRate) : engine_(std::make_unique<poweramp::Engine>(sampleRate)), sampleRate_(std::max(1, sampleRate)), reverb_(sampleRate_) {
    engine_->setNoDvcMb(0.0f);  // the app sends the listener's setting
    setLimiter(false);
    engine_->plugins().add({0, 0, &AuralisDsp::insertStage, this});

    bassBoost_.prepare(sampleRate_);
    bassLimiter_.prepare(sampleRate_);
}
void AuralisDsp::setBassBoost(bool enabled, double amount) noexcept {
    bassBoost_.configure(enabled, amount);
    bassBoostOn_ = enabled && std::isfinite(amount) && amount > 0.0;
    headroomDirty_ = true;
}
void AuralisDsp::setBassTone(bool enabled, double amount) noexcept {
    bassAmount_ = BassTone::sanitize(enabled, amount);
    bassLimiter_.setEnabled(bassAmount_ > 0.0);
    eqMatchDirty_ = true;
    headroomDirty_ = true;
}
void AuralisDsp::setStereoWide(bool enabled, double percent) noexcept {
    engine_->stereoWide().configure(enabled, percent);
    wideAmount_ = enabled && std::isfinite(percent) ? clampd(percent / 100.0, 0.0, 1.0) : 0.0;
    headroomDirty_ = true;
}
void AuralisDsp::setBalance(bool enabled, double normalized) noexcept { engine_->balance().configure(enabled, normalized); }
void AuralisDsp::setMono(bool enabled) noexcept { engine_->mono().configure(enabled); }
void AuralisDsp::setReverbEnabled(bool enabled) noexcept {
    reverb_.setEnabled(enabled);
    reverbOn_ = enabled;
    headroomDirty_ = true;
}
void AuralisDsp::setReverbParameter(int index, double value) noexcept {
    reverb_.setParameter(index, value);
    if (index == 2 && std::isfinite(value)) {
        reverbAmount_ = clampd(value, 0.0, 1.0);
        headroomDirty_ = true;
    }
}
bool AuralisDsp::setEqBand(int index, bool enabled, int type, int frequencyHz, double q,
                           double gainDb, int channel) noexcept {
    if (index < 0 || index >= kMaxEqBands || type < 0 || type > 5 || channel < 0 || channel > 2) return false;
    EqBand candidate{};
    candidate.enabled = enabled;
    candidate.type = static_cast<EqFilterType>(type);
    candidate.frequencyHz = frequencyHz;
    candidate.q = q;
    candidate.gainDb = gainDb;
    candidate.channel = channel;
    if (!calculateBiquad(sampleRate_, frequencyHz, candidate.type, q, gainDb, candidate.coefficients)) return false;
    EqBand& slot = bands_[static_cast<std::size_t>(index)];
    // Keep the filter memory while a live band is only being re-tuned, so dragging never clicks.
    if (slot.enabled && enabled && slot.type == candidate.type && slot.channel == candidate.channel) {
        candidate.left = slot.left;
        candidate.right = slot.right;
    }
    slot = candidate;
    eqMatchDirty_ = true;
    headroomDirty_ = true;
    return true;
}
void AuralisDsp::setReplayGain(int type, int source, int defaultGainMb, int preampMb) noexcept {
    engine_->setReplayGain(type, source, defaultGainMb, preampMb);
    levelling_.configure(type, source, defaultGainMb, preampMb);
    levellingSource_ = source;
    headroomDirty_ = true;
}
void AuralisDsp::setReplayGainMetadata(const ReplayGainMetadata& m) noexcept {
    engine_->setTrackTags(0, m, false);
    trackTags_ = m;
    headroomDirty_ = true;
}
void AuralisDsp::setEqPreampDb(double db) noexcept { engine_->setEqPreampMb(static_cast<float>(db * 100.0)); }
void AuralisDsp::setMasterGainDb(double db) noexcept { engine_->setMasterMb(static_cast<float>(db * 100.0)); }
// The engine's own No-DVC gain stays at 0; the headroom is applied in insert(), ahead of the equalizer.
void AuralisDsp::setNoDvcMb(int mb) noexcept {
    headroomSettingDb_ = -std::clamp(mb, -1000, 0) / 100.0;
    headroomDirty_ = true;
}
void AuralisDsp::setLimiter(bool on) noexcept { engine_->setLimiterMode(on ? poweramp::LimiterMode::Hard : poweramp::LimiterMode::Off); }
double AuralisDsp::stereoSideGain() const noexcept { return engine_->stereoWide().sideGain(); }
double AuralisDsp::balanceLeftGain() const noexcept { return engine_->balance().leftGain(); }
double AuralisDsp::balanceRightGain() const noexcept { return engine_->balance().rightGain(); }
AuralisDsp::~AuralisDsp() = default;
void AuralisDsp::setEqVolumeMatch(bool enabled) noexcept {
    eqVolumeMatch_ = enabled;
    eqMatchDirty_ = true;
    headroomDirty_ = true;
}
void AuralisDsp::setVolumeBoostDb(double db) noexcept {
    volumeBoostDb_ = std::isfinite(db) ? clampd(db, 0.0, kMaxVolumeBoostDb) : 0.0;
    headroomDirty_ = true;
}
double AuralisDsp::eqMatchGainDb() const noexcept { return eqMatchDb_; }

// Estimates how much the whole curve changes loudness, using a spectrum weighted like typical music
// (even energy per octave, less for deep sub-bass, a little more where hearing is most sensitive).
// Only a loss is compensated: a curve that makes music louder is left exactly as drawn.
void AuralisDsp::updateEqMatch() noexcept {
    eqMatchDirty_ = false;
    eqMatchDb_ = 0.0;
    if (!eqVolumeMatch_) return;
    constexpr int kPoints = 72;
    const double top = std::min(14000.0, sampleRate_ * 0.45);
    double weighted = 0.0, total = 0.0;
    for (int i = 0; i < kPoints; ++i) {
        const double f = 40.0 * std::pow(top / 40.0, static_cast<double>(i) / (kPoints - 1));
        const double weight = f < 80.0 ? 0.5 : (f < 200.0 ? 0.8 : (f < 1500.0 ? 1.0 : (f < 6000.0 ? 1.4 : 0.8)));
        double leftDb = 0.0, rightDb = 0.0;
        for (const EqBand& band : bands_) {
            if (!band.enabled) continue;
            const double db = evaluateBiquadMagnitudeDb(band.coefficients, f, sampleRate_);
            if (band.channel != 2) leftDb += db;
            if (band.channel != 1) rightDb += db;
        }
        // The Bass knob is part of the curve too. It only boosts, so it never asks for make-up gain on its own,
        // but it counts when the bands cut the same region.
        const double toneDb = BassTone::curveDb(f, bassAmount_);
        leftDb += toneDb;
        rightDb += toneDb;
        weighted += weight * 0.5 * (std::pow(10.0, leftDb / 10.0) + std::pow(10.0, rightDb / 10.0));
        total += weight;
    }
    const double changeDb = 10.0 * std::log10(std::max(weighted / total, 1.0e-12));
    if (changeDb < 0.0) eqMatchDb_ = std::min(-changeDb, 12.0);
}
// How much the switched-on processing can raise a peak, never more than the listener's headroom.
double AuralisDsp::processingGainDb() const noexcept {
    const double full = headroomSettingDb_;
    // Bass Boost and the Bass knob's limiter react to the level they hear, so they get the whole headroom and
    // sound exactly as they did.
    if (bassBoostOn_ || bassAmount_ > 0.0) return full;
    double need = 0.0;

    bool anyBand = false;
    for (const EqBand& band : bands_) anyBand = anyBand || band.enabled;
    if (anyBand) {
        double peak = -200.0;
        const auto at = [&](double f) {
            double leftDb = 0.0, rightDb = 0.0;
            for (const EqBand& band : bands_) {
                if (!band.enabled) continue;
                const double db = evaluateBiquadMagnitudeDb(band.coefficients, f, sampleRate_);
                if (band.channel != 2) leftDb += db;
                if (band.channel != 1) rightDb += db;
            }
            peak = std::max(peak, std::max(leftDb, rightDb));
        };
        constexpr int kPoints = 192;
        const double top = sampleRate_ * 0.49;
        for (int i = 0; i < kPoints; ++i) at(10.0 * std::pow(top / 10.0, static_cast<double>(i) / (kPoints - 1)));
        for (const EqBand& band : bands_)
            if (band.enabled) at(std::min<double>(band.frequencyHz, top));
        // The volume match gain comes on top of the curve.
        const double total = peak + eqMatchDb_;
        if (total > 0.01) need += total;
    }
    if (wideAmount_ > 0.0) need += 20.0 * std::log10(1.0 + 2.0 * wideAmount_);
    if (reverbOn_ && reverbAmount_ > 0.0) need += 20.0 * std::log10(1.0 + 0.9 * reverbAmount_);
    // Volume levelling stops itself at full scale when the file says how high its peak is. Without that, a gain
    // above zero needs the room too.
    const bool album = levellingSource_ == 0 && trackTags_.albumAvailable;
    const double filePeak = album ? trackTags_.albumPeakLinear : trackTags_.trackPeakLinear;
    const double levelDb = levelling_.appliedMillibels(trackTags_) / 100.0;
    if (levelDb > 0.0 && !(filePeak > 0.0)) need += levelDb;
    return std::min(need, full);
}
void AuralisDsp::updateHeadroom() noexcept {
    headroomDirty_ = false;
    // The Volume boost takes its room back in step with how far it is turned up: none at 100 percent, all of it at
    // 200 percent. The level only ever rises with the slider, and the top of the slider is as loud as before.
    const double forBoost = headroomSettingDb_ * volumeBoostDb_ / kMaxVolumeBoostDb;
    headroomDb_ = std::max(processingGainDb(), forBoost);
}
void AuralisDsp::process(float* x, std::size_t frames) noexcept { engine_->process(x, frames); }
// Auralis's own effects run inside the engine, between track gain and master.
void AuralisDsp::insertStage(void* self, float* x, std::size_t frames) { static_cast<AuralisDsp*>(self)->insert(x, frames); }
void AuralisDsp::insert(float* x, std::size_t frames) noexcept {
    if (eqMatchDirty_) updateEqMatch();
    if (headroomDirty_) updateHeadroom();
    const double preTarget = ReplayGain::dbToLinear(-headroomDb_);
    const double postTarget = ReplayGain::dbToLinear(eqMatchDb_ + volumeBoostDb_);
    if (!processedOnce_) { preGain_ = preTarget; postGain_ = postTarget; }  // a new song starts at its level
    processedOnce_ = true;
    const double smooth = 1.0 - std::exp(-1.0 / (0.02 * sampleRate_));
    glideGain(x, frames, preGain_, preTarget, smooth);
    for (EqBand& band : bands_) {
        if (!band.enabled) continue;
        for (std::size_t i = 0; i < frames; ++i) {
            if (band.channel != 2) x[2 * i] = static_cast<float>(band.left.process(x[2 * i], band.coefficients));
            if (band.channel != 1) x[2 * i + 1] = static_cast<float>(band.right.process(x[2 * i + 1], band.coefficients));
        }
    }
    // As in Muso, the limiter comes right after the equalizer and its bass curve. It does nothing while the Bass
    // knob is at zero.
    bassLimiter_.process(x, frames);
    // Bass Boost stays where it always was: after the equalizer, hearing the equalized signal. Its level-aware
    // boost and non-linear virtual bass react to the level they hear, so moving it would change how it sounds.
    // It adds no delay. (Protected - see the bass-boost order checks in tests/sound_tests.cpp.)
    bassBoost_.process(x, frames);
    // Nothing from here on limits the music: peaks above full scale stay intact in the rest of this chain. A big
    // boost on loud music is expected to clip a little at the top: that is the price of a boost that is heard.
    glideGain(x, frames, postGain_, postTarget, smooth);
    reverb_.process(x, frames);
}

AudioRing::AudioRing(std::uint32_t slots) : capacity_(slots > 0 ? slots : 1), slots_(capacity_) {}
bool AudioRing::push(const float* x, std::size_t frames) noexcept {
    if (x == nullptr || frames == 0 || frames > kChunkFrames) return false;
    const std::uint32_t head = head_.load(std::memory_order_relaxed);
    const std::uint32_t tail = tail_.load(std::memory_order_acquire);
    if (head - tail >= capacity_) return false;
    Slot& slot = slots_[head % capacity_];
    std::copy_n(x, frames * 2, slot.samples.data());
    slot.frames = static_cast<std::uint32_t>(frames);
    slot.readOffsetFrames = 0;
    head_.store(head + 1, std::memory_order_release);
    return true;
}
std::size_t AudioRing::pop(float* x, std::size_t capacityFrames) noexcept {
    if (x == nullptr) return 0;
    const std::uint32_t tail = tail_.load(std::memory_order_relaxed);
    const std::uint32_t head = head_.load(std::memory_order_acquire);
    if (tail == head) return 0;
    Slot& slot = slots_[tail % capacity_];
    const std::size_t remaining = static_cast<std::size_t>(slot.frames - slot.readOffsetFrames);
    const std::size_t frames = std::min(remaining, capacityFrames);
    std::copy_n(slot.samples.data() + static_cast<std::size_t>(slot.readOffsetFrames) * 2, frames * 2, x);
    slot.readOffsetFrames += static_cast<std::uint32_t>(frames);
    if (slot.readOffsetFrames == slot.frames) tail_.store(tail + 1, std::memory_order_release);
    return frames;
}
bool AudioRing::empty() const noexcept {
    return tail_.load(std::memory_order_acquire) == head_.load(std::memory_order_acquire);
}
bool AudioRing::full() const noexcept {
    const std::uint32_t head = head_.load(std::memory_order_acquire);
    const std::uint32_t tail = tail_.load(std::memory_order_acquire);
    return head - tail >= capacity_;
}

AudioPipeline::AudioPipeline(int sampleRate)
    : input_(static_cast<std::uint32_t>(kInputQueueSlots)), dsp_(sampleRate) {
    bassTone_.prepare(sampleRate);
    // The engine's own limiter stays off: what the Volume boost adds beyond what the No-DVC headroom controls goes
    // on to the output unchanged. The headroom itself is left exactly as it was.
    dsp_.setLimiter(false);
}
bool AudioPipeline::publish(const ControlCommand& c) noexcept {
    const std::uint32_t head = controlHead_.load(std::memory_order_relaxed);
    const std::uint32_t tail = controlTail_.load(std::memory_order_acquire);
    if (head - tail >= controls_.size()) return false;
    controls_[head % controls_.size()] = c;
    controlHead_.store(head + 1, std::memory_order_release);
    return true;
}
void AudioPipeline::setStereoWide(bool enabled, double percent) noexcept {
    ControlCommand c{}; c.kind = 1; c.b0 = enabled; c.d0 = percent; (void)publish(c);
}
void AudioPipeline::setBalance(bool enabled, double normalized) noexcept {
    ControlCommand c{}; c.kind = 3; c.b0 = enabled; c.d0 = normalized; (void)publish(c);
}
void AudioPipeline::setMono(bool enabled) noexcept {
    ControlCommand c{}; c.kind = 4; c.b0 = enabled; (void)publish(c);
}
void AudioPipeline::setReverbEnabled(bool enabled) noexcept {
    ControlCommand c{}; c.kind = 6; c.b0 = enabled; (void)publish(c);
}
void AudioPipeline::setReverbParameter(int index, double value) noexcept {
    if (index < 0 || index > 2) return;
    ControlCommand c{}; c.kind = 7; c.i0 = index; c.d0 = value; (void)publish(c);
}
bool AudioPipeline::setEqBand(int index, bool enabled, int type, int frequencyHz, double q, double gainDb, int channel) noexcept {
    if (index < 0 || index >= kMaxEqBands || type < 0 || type > 5 ||
        frequencyHz < 1 || frequencyHz > 24000 || q < 0.1 || q > 12.0 ||
        gainDb < -15.0 || gainDb > 15.0 || channel < 0 || channel > 2) return false;
    ControlCommand c{}; c.kind = 2; c.i0 = index; c.i1 = type; c.i2 = frequencyHz; c.i3 = channel; c.b0 = enabled;
    c.d0 = q; c.d1 = gainDb;
    return publish(c);
}
void AudioPipeline::setReplayGain(int type, int source, int defaultGainMb, int preampMb) noexcept {
    ControlCommand c{}; c.kind = 8; c.i0 = type; c.i1 = source; c.i2 = defaultGainMb; c.i3 = preampMb;
    (void)publish(c);
}
void AudioPipeline::setReplayGainMetadata(const ReplayGainMetadata& metadata) noexcept {
    ControlCommand c{}; c.kind = 9;
    c.b0 = metadata.albumAvailable; c.b1 = metadata.trackAvailable;
    c.d0 = metadata.albumGainDb; c.d1 = metadata.albumPeakLinear;
    c.d2 = metadata.trackGainDb; c.d3 = metadata.trackPeakLinear;
    (void)publish(c);
}
void AudioPipeline::setMasterGainDb(double db) noexcept {
    if (!std::isfinite(db)) return;
    ControlCommand c{}; c.kind = 10; c.d0 = std::clamp(db, -30.0, 30.0);
    (void)publish(c);
}
void AudioPipeline::setBassBoost(bool enabled, double amount) noexcept {
    ControlCommand c{}; c.kind = 11; c.b0 = enabled; c.d0 = amount; (void)publish(c);
}
void AudioPipeline::setBassTone(bool enabled, double amount) noexcept {
    ControlCommand c{}; c.kind = 15; c.b0 = enabled; c.d0 = amount; (void)publish(c);
}
void AudioPipeline::setEqVolumeMatch(bool enabled) noexcept {
    ControlCommand c{}; c.kind = 12; c.b0 = enabled; (void)publish(c);
}
void AudioPipeline::setVolumeBoostDb(double db) noexcept {
    ControlCommand c{}; c.kind = 13; c.d0 = db; (void)publish(c);
}
void AudioPipeline::applyPendingControls() noexcept {
    for (;;) {
        const std::uint32_t tail = controlTail_.load(std::memory_order_relaxed);
        const std::uint32_t head = controlHead_.load(std::memory_order_acquire);
        if (tail == head) break;
        const ControlCommand c = controls_[tail % controls_.size()];
        controlTail_.store(tail + 1, std::memory_order_release);
        if (c.kind == 1) dsp_.setStereoWide(c.b0, c.d0);
        else if (c.kind == 2) (void)dsp_.setEqBand(c.i0, c.b0, c.i1, c.i2, c.d0, c.d1, c.i3);
        else if (c.kind == 3) dsp_.setBalance(c.b0, c.d0);
        else if (c.kind == 4) dsp_.setMono(c.b0);
        else if (c.kind == 6) dsp_.setReverbEnabled(c.b0);
        else if (c.kind == 7) dsp_.setReverbParameter(c.i0, c.d0);
        else if (c.kind == 8) dsp_.setReplayGain(c.i0, c.i1, c.i2, c.i3);
        else if (c.kind == 9) {
            ReplayGainMetadata metadata{};
            metadata.albumAvailable = c.b0; metadata.trackAvailable = c.b1;
            metadata.albumGainDb = c.d0; metadata.albumPeakLinear = c.d1;
            metadata.trackGainDb = c.d2; metadata.trackPeakLinear = c.d3;
            dsp_.setReplayGainMetadata(metadata);
        } else if (c.kind == 10) {
            dsp_.setMasterGainDb(c.d0);
        } else if (c.kind == 11) {
            dsp_.setBassBoost(c.b0, c.d0);
        } else if (c.kind == 15) {
            bassTone_.configure(c.b0, c.d0);
            dsp_.setBassTone(c.b0, c.d0);
        } else if (c.kind == 12) {
            dsp_.setEqVolumeMatch(c.b0);
        } else if (c.kind == 14) {
            dsp_.setNoDvcMb(c.i0);
        } else if (c.kind == 13) {
            dsp_.setVolumeBoostDb(c.d0);
        }
    }
}
void AudioPipeline::setNoDvcMb(int mb) noexcept {
    ControlCommand c{}; c.kind = 14; c.i0 = mb; (void)publish(c);
}
bool AudioPipeline::enqueueInput(const float* x, std::size_t frames) noexcept { return input_.push(x, frames); }
int AudioPipeline::processOne() noexcept {
    applyPendingControls();
    if (output_.full()) return -1;
    std::size_t frames = bassTone_.pull(scratch_.data(), kChunkFrames);
    if (frames == 0) {
        const std::size_t taken = input_.pop(scratch_.data(), kChunkFrames);
        if (taken == 0) return 0;
        bassTone_.push(scratch_.data(), taken);
        frames = bassTone_.pull(scratch_.data(), kChunkFrames);
        if (frames == 0) return static_cast<int>(taken);  // the bass filter is still filling its window
    }
    return handOn(frames);
}
int AudioPipeline::flushTail() noexcept {
    applyPendingControls();
    bassTone_.finish();
    if (output_.full()) return -1;
    const std::size_t frames = bassTone_.pull(scratch_.data(), kChunkFrames);
    if (frames == 0) return 0;
    (void)handOn(frames);
    return -1;  // there may be more; the caller asks again
}
int AudioPipeline::handOn(std::size_t frames) noexcept {
    dsp_.process(scratch_.data(), frames);
    return output_.push(scratch_.data(), frames) ? static_cast<int>(frames) : -1;
}
std::size_t AudioPipeline::dequeueOutput(float* x, std::size_t capacityFrames) noexcept {
    return output_.pop(x, capacityFrames);
}

double clampRecoveredTempo(double factor) noexcept { return clampd(factor, 0.5, 3.0); }
int clampRecoveredResamplerCutoff(int cutoffPercent) noexcept { return std::clamp(cutoffPercent, 80, 99); }
int recoveredNoDvcHeadroomMb(int valueMb) noexcept {
    const int clamped = std::clamp(valueMb, -1000, 0);
    return static_cast<int>(std::lround(static_cast<double>(clamped) / 50.0)) * 50;
}
double recoveredBorderGainCeilingDb(double s) noexcept { return 12.5 - s / 120.0; }

double recoveredBalanceAttenuation(double magnitude) noexcept {
    return std::pow(10.0, -48.0 * std::abs(magnitude) / 20.0);
}
double recoveredDsdCutoff(double ratio) noexcept {
    if (ratio >= 0.833) return 0.85;
    return std::nextafter(ratio / 0.98, 0.0);
}

} // namespace auralis
