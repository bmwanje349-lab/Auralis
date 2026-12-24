#include "room_reverb.h"

#include <algorithm>
#include <cmath>

namespace auralis {
namespace {
constexpr double kPi = 3.141592653589793;
constexpr double kLineMs[8] = {29.7, 34.3, 39.1, 44.9, 51.7, 58.3, 66.1, 73.9};
constexpr double kDiffuserMs[4] = {4.77, 3.59, 12.73, 9.31};
constexpr float kDiffuserGain[4] = {0.72f, 0.72f, 0.62f, 0.62f};
constexpr double kTapMs[2][6] = {{4.3, 11.9, 17.1, 23.3, 31.7, 41.9}, {6.1, 9.7, 19.9, 27.1, 35.3, 45.7}};
constexpr float kTapGain[6] = {0.80f, 0.62f, -0.52f, 0.42f, -0.33f, 0.26f};
constexpr double kModMs = 0.22;
constexpr float kMaxWet = 0.9f;
constexpr float kEarlyLevel = 0.42f;
constexpr float kLateLevel = 0.68f;
inline float flush(float v) noexcept { return std::fabs(v) < 1.0e-18f ? 0.0f : v; }
}  // namespace

void RoomReverb::Delay::prepare(std::size_t size) { data.assign(size + 4, 0.0f); pos = 0; }
float RoomReverb::Delay::at(float delay) const noexcept {
    const std::size_t size = data.size();
    const std::size_t whole = static_cast<std::size_t>(delay);
    const float part = delay - static_cast<float>(whole);
    std::size_t i = pos + size - whole;
    if (i >= size) i -= size;
    const float a = data[i], b = data[i == 0 ? size - 1 : i - 1];
    return a + (b - a) * part;
}
void RoomReverb::Delay::push(float value) noexcept {
    data[pos] = value;
    if (++pos >= data.size()) pos = 0;
}
void RoomReverb::Delay::clear() noexcept { std::fill(data.begin(), data.end(), 0.0f); pos = 0; }

RoomReverb::RoomReverb(int sampleRate) : sampleRate_(std::clamp(sampleRate, 8000, 384000)) {
    const double perMs = sampleRate_ / 1000.0;
    input_.prepare(static_cast<std::size_t>(100.0 * perMs));
    for (int i = 0; i < kDiffusers; ++i) {
        diffuserLength_[i] = static_cast<float>(std::floor(kDiffuserMs[i] * perMs));
        diffuser_[i].prepare(static_cast<std::size_t>(diffuserLength_[i]));
    }
    for (int i = 0; i < kLines; ++i) line_[i].prepare(static_cast<std::size_t>((kLineMs[i] * 1.35 + 1.0) * perMs));
    now_ = before_ = shapeFor(size_);
}

RoomReverb::Shape RoomReverb::shapeFor(float size) const noexcept {
    const double perMs = sampleRate_ / 1000.0;
    const double scale = 0.55 + 0.75 * size;
    // Seconds for the tail to fall by 60 dB: about 0.6 for a room, 2 for a hall, 3.4 for an arena.
    const double decay = 0.4 + 3.0 * std::pow(static_cast<double>(size), 1.6);
    Shape s;
    s.preDelay = static_cast<float>((6.0 + 24.0 * size) * perMs);
    for (int i = 0; i < kLines; ++i) {
        const double ms = kLineMs[i] * scale;
        s.length[i] = static_cast<float>(std::floor(ms * perMs));
        s.gain[i] = static_cast<float>(std::pow(10.0, -3.0 * (ms / 1000.0) / decay));
    }
    for (int c = 0; c < 2; ++c)
        for (int i = 0; i < kTaps; ++i) s.tap[c][i] = static_cast<float>(kTapMs[c][i] * scale * perMs);
    return s;
}

// The old and new delays are crossfaded, so the tail that is ringing carries on while the knob is dragged.
void RoomReverb::resize() noexcept {
    if (dirty_ && fade_ < 1.0f) { resizePending_ = true; return; }
    before_ = now_;
    now_ = shapeFor(size_);
    fade_ = dirty_ ? 0.0f : 1.0f;
    resizePending_ = false;
}

void RoomReverb::clear() noexcept {
    input_.clear();
    for (Delay& d : diffuser_) d.clear();
    for (Delay& d : line_) d.clear();
    store_.fill(0.0f);
    low_ = lower_ = high_ = 0.0f;
    phase_ = 0.0;
    dirty_ = false;
    resize();
}

void RoomReverb::setEnabled(bool enabled) noexcept { enabled_ = enabled; }

void RoomReverb::setParameter(int index, double value) noexcept {
    if (!std::isfinite(value)) return;
    const float v = static_cast<float>(std::clamp(value, 0.0, 1.0));
    if (index == 0) {
        if (std::fabs(v - size_) < 1.0e-4f) return;
        size_ = v;
        resize();
    } else if (index == 1) {
        damping_ = v;
    } else if (index == 2) {
        amount_ = v;
    }
}

void RoomReverb::process(float* x, std::size_t frames) noexcept {
    if (x == nullptr || frames == 0) return;
    const float target = enabled_ ? amount_ * kMaxWet : 0.0f;
    if (!enabled_ && wet_ == 0.0f) {
        if (dirty_) clear();
        return;
    }
    dirty_ = true;
    const float smooth = static_cast<float>(1.0 - std::exp(-1.0 / (0.03 * sampleRate_)));
    const float fadeStep = static_cast<float>(1.0 / (0.05 * sampleRate_));
    // Damping sets how fast the highs die: the tail's low-pass goes from about 12 kHz down to 2 kHz.
    const double cutoff = std::min(12000.0 - 10000.0 * damping_, 0.45 * sampleRate_);
    const float keep = static_cast<float>(1.0 - std::exp(-2.0 * kPi * cutoff / sampleRate_));
    const float lowCut = static_cast<float>(1.0 - std::exp(-2.0 * kPi * 160.0 / sampleRate_));
    const float highCut = static_cast<float>(1.0 - std::exp(-2.0 * kPi * std::min(9000.0, 0.45 * sampleRate_) / sampleRate_));
    const float depth = static_cast<float>(kModMs * sampleRate_ / 1000.0);
    const double turn = 2.0 * kPi * 0.43 / sampleRate_;
    for (std::size_t n = 0; n < frames; ++n) {
        wet_ += (target - wet_) * smooth;
        if (std::fabs(target - wet_) < 1.0e-5f) wet_ = target;
        if (fade_ < 1.0f) fade_ = std::min(1.0f, fade_ + fadeStep);
        else if (resizePending_) resize();
        const float l = x[2 * n], r = x[2 * n + 1];
        const float mono = std::isfinite(l + r) ? (l + r) * 0.5f : 0.0f;
        low_ = flush(low_ + lowCut * (mono - low_));
        const float once = mono - low_;
        lower_ = flush(lower_ + lowCut * (once - lower_));
        high_ = flush(high_ + highCut * (once - lower_ - high_));
        input_.push(high_);
        const bool fading = fade_ < 1.0f;
        const auto blend = [&](const Delay& d, float a, float b) noexcept {
            const float fresh = d.at(b);
            if (!fading) return fresh;
            const float old = d.at(a);
            return old + (fresh - old) * fade_;
        };
        float early[2] = {0.0f, 0.0f};
        for (int c = 0; c < 2; ++c)
            for (int i = 0; i < kTaps; ++i) early[c] += kTapGain[i] * blend(input_, before_.tap[c][i], now_.tap[c][i]);

        float in = blend(input_, before_.preDelay, now_.preDelay);
        for (int i = 0; i < kDiffusers; ++i) {
            const float delayed = diffuser_[i].at(diffuserLength_[i]);
            const float out = delayed - kDiffuserGain[i] * in;
            diffuser_[i].push(flush(in + kDiffuserGain[i] * out));
            in = out;
        }

        phase_ += turn;
        if (phase_ > 2.0 * kPi) phase_ -= 2.0 * kPi;
        const float s = static_cast<float>(std::sin(phase_)) * depth, c = static_cast<float>(std::cos(phase_)) * depth;
        const float wobble[kLines] = {s, c, -s, -c, 0.7f * c, -0.7f * s, -0.7f * c, 0.7f * s};
        std::array<float, kLines> v;
        for (int i = 0; i < kLines; ++i) {
            const float out = blend(line_[i], before_.length[i] + wobble[i], now_.length[i] + wobble[i]);
            store_[i] = flush(store_[i] + keep * (out - store_[i]));
            const float gain = fading ? before_.gain[i] + (now_.gain[i] - before_.gain[i]) * fade_ : now_.gain[i];
            v[i] = store_[i] * gain;
        }
        const float wl = v[0] - v[1] + v[2] - v[3] + v[4] - v[5] + v[6] - v[7];
        const float wr = v[0] + v[1] - v[2] - v[3] + v[4] + v[5] - v[6] - v[7];
        // Hadamard mixing: every line feeds every other, without gaining or losing energy.
        for (int half = 1; half < kLines; half *= 2)
            for (int i = 0; i < kLines; i += 2 * half)
                for (int j = i; j < i + half; ++j) {
                    const float a = v[j], b = v[j + half];
                    v[j] = a + b;
                    v[j + half] = a - b;
                }
        for (int i = 0; i < kLines; ++i) line_[i].push(flush(in * 0.5f + v[i] * 0.35355339f));

        x[2 * n] = l + (early[0] * kEarlyLevel + wl * kLateLevel) * wet_;
        x[2 * n + 1] = r + (early[1] * kEarlyLevel + wr * kLateLevel) * wet_;
    }
}

}  // namespace auralis
