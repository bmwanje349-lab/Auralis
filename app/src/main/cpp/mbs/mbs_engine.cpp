#include "mbs_engine.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace mbs {

using auralis::BiquadCoefficients;
using auralis::EqFilterType;

float millibelsToGain(float millibels) noexcept { return std::exp2(millibels * kMillibelToLog2); }

// ---------------------------------------------------------------- gain ramp

void GainRamp::set(float value, bool instant) noexcept {
    target = value;
    if (instant) {
        current = value;
        delta = 0.0f;
    }
}

void GainRamp::apply(float* x, std::size_t frames) noexcept {
    if (x == nullptr || frames == 0) return;
    if (current == target) {
        delta = 0.0f;
        if (current != 1.0f) {
            for (std::size_t i = 0; i < frames * 2; ++i) x[i] *= current;
        }
        return;
    }
    delta = (target - current) / static_cast<float>(frames);
    float gain = current;
    std::size_t frame = 0;
    for (; frame + 4 <= frames; frame += 4) {
        for (std::size_t j = 0; j < 8; ++j) x[2 * frame + j] *= gain;
        gain += 4.0f * delta;
    }
    for (; frame < frames; ++frame) {
        x[2 * frame] *= gain;
        x[2 * frame + 1] *= gain;
        gain += delta;
    }
    current = target;
    delta = 0.0f;
}

// ---------------------------------------------------------------- track gain

void TrackGain::setNoDvcMb(float mb) noexcept {
    if (!(mb >= -2400.0f && mb <= 0.0f)) return;
    noDvcMb_ = mb;
    for (int i = 0; i < kSlots; ++i) update(i, false);
}

void TrackGain::setDvcActive(bool active) noexcept {
    dvcActive_ = active;
    for (int i = 0; i < kSlots; ++i) update(i, false);
}

void TrackGain::setEqPreampMb(float mb) noexcept {
    if (!std::isfinite(mb)) return;
    preampMb_ = mb;
    for (int i = 0; i < kSlots; ++i) update(i, false);
}

void TrackGain::setReplayGainMb(int slot, float mb, bool instant) noexcept {
    if (slot < 0 || slot >= kSlots || std::isnan(mb)) return;  // -infinity is valid: silence
    slots_[slot].replayGainMb = mb;
    update(slot, instant);
}

void TrackGain::setVolume(int slot, float linear, bool instant) noexcept {
    if (slot < 0 || slot >= kSlots || std::isnan(linear)) return;
    slots_[slot].volume = std::max(0.0f, std::min(linear, 1.0f));
    update(slot, instant);
}

void TrackGain::update(int slot, bool instant) noexcept {
    Slot& s = slots_[slot];
    const float noDvc = dvcActive_ ? 0.0f : noDvcMb_;
    const float combined = s.replayGainMb + preampMb_ + noDvc;  // native summing order
    s.base = millibelsToGain(combined);
    s.ramp.set(s.base * s.volume, instant);
}

void TrackGain::apply(int slot, float* x, std::size_t frames) noexcept {
    if (slot >= 0 && slot < kSlots) slots_[slot].ramp.apply(x, frames);
}
float TrackGain::baseGain(int slot) const noexcept { return slots_[slot & 1].base; }
float TrackGain::targetGain(int slot) const noexcept { return slots_[slot & 1].ramp.target; }

// ---------------------------------------------------------------- master volume

void MasterVolume::setMillibels(float mb, bool instant) noexcept {
    if (!(mb >= -20000.0f && mb <= 1000.0f)) return;
    mb_ = mb;
    ramp_.set(mb <= -9600.0f ? 0.0f : millibelsToGain(mb), instant);
}

float MasterVolume::limiterCeiling() const noexcept {
    return ramp_.target > 0.001f ? 1.0f / ramp_.target : 999.99994f;
}

// ---------------------------------------------------------------- EQ

// Same operation order as the verified native kernel (and auralis::calculateBiquad), without the
// +/-15 dB input check, because Smooth EQ's second factor can reach 22.5 dB.
bool eqKernel(int sampleRate, int frequencyHz, EqFilterType type, float q, float gainDb,
              BiquadCoefficients& out) noexcept {
    if (sampleRate <= 0 || frequencyHz < 1 || !(q > 0.0f && q <= 12.0f) || !std::isfinite(gainDb)) return false;
    constexpr double kPi = 3.1415926535897932384626433832795;
    const double qd = static_cast<double>(q);
    const double gd = static_cast<double>(gainDb);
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
    const double inv = 1.0 / a0;
    out = {b0 * inv, b1 * inv, b2 * inv, a1 * inv, a2 * inv};
    return true;
}

SmoothEqFactors smoothEqFactors(float s, bool enabled) noexcept {
    if (!(enabled && s > -300.0f)) return {15.0f, 22.5f};
    return {std::fmaf(s, -0.008333333767950535f, 12.500000953674316f),
            std::fmaf(s, -0.007499999366700649f, 15.0f)};
}

float smoothEqScale(int sourceIndex, int bandField, float s, bool enabled) noexcept {
    if (bandField < 0) return 0.0f;
    const SmoothEqFactors f = smoothEqFactors(s, enabled);
    return (sourceIndex | bandField) != 0 ? f.main : f.second;
}

void ParametricEq::configure(const std::vector<EqDescriptor>& input) {
    constexpr int kRank[7] = {0, 0, 1, 2, 2, 2, 2};  // [DISASM] table near 0x7DA30
    const std::size_t count = std::min(input.size(), kMaxBands);
    const std::vector<Band> previous = std::move(bands_);
    bands_.clear();
    bands_.reserve(count);
    for (std::size_t i = 0; i < count; ++i) {
        const EqDescriptor& d = input[i];
        // [CHOICE] an invalid band is dropped; what MBS does with the rest is not recovered.
        if (d.rawType < 0 || d.rawType >= 7 || !(d.q > 0.0f && d.q <= 12.0f)) continue;
        Band band;
        band.d = d;
        band.source = i;
        for (const Band& old : previous) {
            if (old.source == i && old.d.filter == d.filter && old.d.mode == d.mode) {
                band.left = old.left;
                band.right = old.right;
            }
        }
        bands_.push_back(band);
    }
    // Native qsort leaves equal keys unordered; stable_sort keeps their input order.
    std::stable_sort(bands_.begin(), bands_.end(), [&](const Band& a, const Band& b) {
        if (kRank[a.d.rawType] != kRank[b.d.rawType]) return kRank[a.d.rawType] < kRank[b.d.rawType];
        return a.d.sortKey < b.d.sortKey;
    });
    for (Band& band : bands_) recompute(band);
}

void ParametricEq::recompute(Band& band) noexcept {
    const float scale = smoothEqScale(static_cast<int>(band.source), band.d.bandField, sumMb_, border_);
    band.gainDb = std::max(-1.0f, std::min(band.d.gain, 1.0f)) * scale;
    band.active = band.d.mode >= 0 && band.d.mode <= 2 &&
                  eqKernel(sampleRate_, band.d.frequencyHz, band.d.filter, band.d.q, band.gainDb, band.c);
}

void ParametricEq::setBorder(float sumMb, bool enabled) noexcept {
    if (sumMb == sumMb_ && enabled == border_) return;
    sumMb_ = sumMb;
    border_ = enabled;
    for (Band& band : bands_) recompute(band);
}

// [CHOICE] transposed direct form II in double; MBS's per-sample recurrence is not recovered.
void ParametricEq::process(float* x, std::size_t frames) noexcept {
    if (x == nullptr) return;
    for (Band& band : bands_) {
        if (!band.active) continue;
        for (std::size_t i = 0; i < frames; ++i) {
            if (band.d.mode != 2) x[2 * i] = static_cast<float>(band.left.process(x[2 * i], band.c));
            if (band.d.mode != 1) x[2 * i + 1] = static_cast<float>(band.right.process(x[2 * i + 1], band.c));
        }
    }
}

// ---------------------------------------------------------------- limiter

float Limiter::step(float peak, float ceiling, float attack, float release) noexcept {
    if (peak > ceiling) {
        const float t = ceiling / peak;
        if (t < envelope_) envelope_ = t;
    } else if (envelope_ < 1.0f) {
        envelope_ += release;
        if (!(envelope_ < 1.0f)) envelope_ = 1.0f;
    }
    if (envelope_ < applied_) {
        applied_ -= attack;
        if (!(applied_ >= envelope_)) applied_ = envelope_;
    } else if (applied_ < envelope_) {
        applied_ += release;
        if (!(applied_ <= envelope_)) applied_ = envelope_;
    }
    return applied_;
}

void Limiter::process(float* x, std::size_t frames, float ceiling) noexcept {
    if (x == nullptr) return;
    constexpr float kAttack = 1.0f / 256.0f, kRelease = 1.0f / 16384.0f;
    std::size_t frame = 0;
    for (; frame + 4 <= frames; frame += 4) {
        float peak = std::fabs(x[2 * frame]);
        for (std::size_t j = 1; j < 8; ++j) peak = std::fmax(peak, std::fabs(x[2 * frame + j]));
        const float g = step(peak, ceiling, 4.0f * kAttack, 4.0f * kRelease);
        if (g != 1.0f) for (std::size_t j = 0; j < 8; ++j) x[2 * frame + j] *= g;
    }
    for (; frame < frames; ++frame) {
        const float peak = std::fmax(std::fabs(x[2 * frame]), std::fabs(x[2 * frame + 1]));
        const float g = step(peak, ceiling, kAttack, kRelease);
        if (g != 1.0f) {
            x[2 * frame] *= g;
            x[2 * frame + 1] *= g;
        }
    }
}

// ---------------------------------------------------------------- plugins

bool PluginGraph::add(const Plugin& plugin) noexcept {
    if (count_ >= kMaxPlugins || plugin.process == nullptr) return false;
    const auto before = [](const Plugin& a, const Plugin& b) {
        if ((a.flags & 1u) != (b.flags & 1u)) return (a.flags & 1u) == 0u;
        return a.sortKey < b.sortKey;
    };
    std::size_t at = count_;
    while (at > 0 && before(plugin, plugins_[at - 1])) {
        plugins_[at] = plugins_[at - 1];
        --at;
    }
    plugins_[at] = plugin;
    ++count_;
    return true;
}

void PluginGraph::process(float* x, std::size_t frames) noexcept {
    for (std::size_t i = 0; i < count_; ++i) plugins_[i].process(plugins_[i].context, x, frames);
}

// ---------------------------------------------------------------- engine

void Engine::setReplayGain(int type, int source, int defaultGainMb, int preampMb) noexcept {
    replayGain_.configure(type, source, defaultGainMb, preampMb);
    for (int i = 0; i < TrackGain::kSlots; ++i) track_.setReplayGainMb(i, replayGain_.appliedMillibels(tags_[i]), false);
}

void Engine::setTrackTags(int slot, const auralis::ReplayGainMetadata& tags, bool instant) noexcept {
    if (slot < 0 || slot >= TrackGain::kSlots) return;
    tags_[slot] = tags;
    track_.setReplayGainMb(slot, replayGain_.appliedMillibels(tags), instant);
}

void Engine::setEqPreampMb(float mb) noexcept { track_.setEqPreampMb(mb); refreshBorder(); }
void Engine::setNoDvcMb(float mb) noexcept { track_.setNoDvcMb(mb); refreshBorder(); }
void Engine::setMasterMb(float mb, bool instant) noexcept { master_.setMillibels(mb, instant); refreshBorder(); }
void Engine::setBorderGain(bool enabled) noexcept { borderEnabled_ = enabled; refreshBorder(); }

void Engine::refreshBorder() noexcept {
    // [VERIFIED] excludes ReplayGain and track volume.
    eq_.setBorder(track_.eqPreampMb() + master_.millibels() + track_.noDvcMb(), borderEnabled_);
}

namespace {
// Low notes keep the width they were recorded with: the widener reaches half its boost (in dB) here.
constexpr double kWidenFromHz = 200.0;
constexpr double kCrossfeedCutoffHz = 700.0;
constexpr double kTwoPi = 6.283185307179586;
}  // namespace

// The widener boosts only the difference between the channels, through a high shelf: 1x for the low notes,
// the knob's full width above them. The sum of the channels is never touched.
void Engine::widen(const auralis::StereoWide& wide, SideState& state, float* x, std::size_t frames) const noexcept {
    if (!wide.active()) {
        state.shelf1 = state.shelf2 = 0.0f;
        return;
    }
    const double amp = std::sqrt(wide.sideGain());
    const double w = kTwoPi * std::min(kWidenFromHz, 0.45 * sampleRate_) / sampleRate_;
    const double cosw = std::cos(w);
    const double alpha = std::sin(w) / std::sqrt(2.0);
    const double slope = 2.0 * std::sqrt(amp) * alpha;
    const double a0 = (amp + 1.0) - (amp - 1.0) * cosw + slope;
    const float b0 = static_cast<float>(amp * ((amp + 1.0) + (amp - 1.0) * cosw + slope) / a0);
    const float b1 = static_cast<float>(-2.0 * amp * ((amp - 1.0) + (amp + 1.0) * cosw) / a0);
    const float b2 = static_cast<float>(amp * ((amp + 1.0) + (amp - 1.0) * cosw - slope) / a0);
    const float a1 = static_cast<float>(2.0 * ((amp - 1.0) - (amp + 1.0) * cosw) / a0);
    const float a2 = static_cast<float>(((amp + 1.0) - (amp - 1.0) * cosw - slope) / a0);
    for (std::size_t i = 0; i < frames; ++i) {
        const float l = x[2 * i], r = x[2 * i + 1];
        const float mid = (l + r) * 0.5f, side = (l - r) * 0.5f;
        const float out = b0 * side + state.shelf1;
        state.shelf1 = b1 * side - a1 * out + state.shelf2;
        state.shelf2 = b2 * side - a2 * out;
        x[2 * i] = mid + out;
        x[2 * i + 1] = mid - out;
    }
    if (std::fabs(state.shelf1) < 1e-20f) state.shelf1 = 0.0f;
    if (std::fabs(state.shelf2) < 1e-20f) state.shelf2 = 0.0f;
}

// L' = L - a*low(L) + a*low(R), and the mirror of it for R, with a first-order low-pass.
void Engine::crossfeed(const auralis::Crossfeed& feed, SideState& state, float* x, std::size_t frames) const noexcept {
    if (!feed.active()) {
        state.feed = 0.0f;
        return;
    }
    const float a = feed.amount();
    const float k = static_cast<float>(1.0 - std::exp(-kTwoPi * kCrossfeedCutoffHz / sampleRate_));
    for (std::size_t i = 0; i < frames; ++i) {
        const float difference = x[2 * i] - x[2 * i + 1];
        state.feed += k * (difference - state.feed);
        x[2 * i] -= a * state.feed;
        x[2 * i + 1] += a * state.feed;
    }
    if (std::fabs(state.feed) < 1e-20f) state.feed = 0.0f;
}

// Width, crossfeed, mono and balance would step the waveform and click if switched or dragged while music plays.
// A changed setting is blended in over one block; an unchanged one is applied as it stands.
void Engine::applySpatial(float* x, std::size_t frames) noexcept {
    std::size_t blended = 0;
    if (spatialHeard_ && !(wide_.sameAs(heardWide_) && feed_.sameAs(heardFeed_) && mono_.sameAs(heardMono_) &&
                           balance_.sameAs(heardBalance_))) {
        blended = std::min(frames, kBlendFrames);
        std::copy_n(x, blended * 2, blend_.data());
        SideState old = side_;
        widen(heardWide_, old, blend_.data(), blended);
        crossfeed(heardFeed_, old, blend_.data(), blended);
        heardMono_.process(blend_.data(), blended);
        heardBalance_.process(blend_.data(), blended);
    }
    widen(wide_, side_, x, frames);
    crossfeed(feed_, side_, x, frames);
    mono_.process(x, frames);
    balance_.process(x, frames);
    for (std::size_t i = 0; i < blended; ++i) {
        const float t = static_cast<float>(i + 1) / static_cast<float>(blended);
        for (std::size_t c = 0; c < 2; ++c) {
            float& s = x[2 * i + c];
            s = blend_[2 * i + c] + (s - blend_[2 * i + c]) * t;
        }
    }
    heardWide_ = wide_;
    heardFeed_ = feed_;
    heardMono_ = mono_;
    heardBalance_ = balance_;
    spatialHeard_ = true;
}

void Engine::process(float* x, std::size_t frames, float* incoming) noexcept {
    if (x == nullptr || frames == 0) return;
    if (!started_) {  // nothing has played yet, so there is nothing to ramp from
        track_.snap();
        master_.snap();
        started_ = true;
    }
    refreshBorder();
    track_.apply(0, x, frames);
    if (incoming != nullptr) {
        track_.apply(1, incoming, frames);
        for (std::size_t i = 0; i < frames * 2; ++i) x[i] += incoming[i];
    }
    eq_.process(x, frames);
    plugins_.process(x, frames);
    master_.apply(x, frames);
    applySpatial(x, frames);
    if (limiterMode_ != LimiterMode::Off) {
        limiter_.process(x, frames, limiterMode_ == LimiterMode::Hard ? 1.0f : master_.limiterCeiling());
    }
}

}  // namespace mbs
