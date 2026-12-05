#include "room_reverb.h"

#include <algorithm>
#include <cmath>

namespace auralis {
namespace {
constexpr double kCombMs[6] = {29.7, 33.9, 37.1, 41.1, 43.7, 47.9};
constexpr double kAllpassMs[2] = {5.0, 1.7};
constexpr double kStereoSpreadMs = 0.53;
constexpr double kPreDelayMs = 12.0;
constexpr double kMaxScale = 1.4;
constexpr float kAllpassGain = 0.6f;
constexpr float kMaxWet = 0.9f;
inline float flush(float v) noexcept { return std::fabs(v) < 1.0e-18f ? 0.0f : v; }
}  // namespace

RoomReverb::RoomReverb(int sampleRate) : sampleRate_(std::clamp(sampleRate, 8000, 384000)) {
    const double perMs = sampleRate_ / 1000.0;
    for (int c = 0; c < 2; ++c) {
        for (int i = 0; i < kCombs; ++i) {
            channels_[c].comb[i].data.assign(
                static_cast<std::size_t>((kCombMs[i] + kStereoSpreadMs) * kMaxScale * perMs) + 2, 0.0f);
        }
        for (int i = 0; i < kAllpasses; ++i) {
            channels_[c].allpass[i].data.assign(
                static_cast<std::size_t>((kAllpassMs[i] + kStereoSpreadMs) * perMs) + 2, 0.0f);
        }
    }
    preDelay_.assign(static_cast<std::size_t>(kPreDelayMs * perMs) + 1, 0.0f);
    configure();
}

void RoomReverb::configure() noexcept {
    const double perMs = sampleRate_ / 1000.0;
    const double scale = 0.6 + 0.8 * size_;
    for (int c = 0; c < 2; ++c) {
        const double spread = c == 0 ? 0.0 : kStereoSpreadMs;
        for (int i = 0; i < kCombs; ++i) {
            Line& line = channels_[c].comb[i];
            line.length = std::clamp<std::size_t>(
                static_cast<std::size_t>((kCombMs[i] + spread) * scale * perMs), 1, line.data.size());
            line.pos %= line.length;
        }
        for (int i = 0; i < kAllpasses; ++i) {
            Line& line = channels_[c].allpass[i];
            line.length = std::clamp<std::size_t>(
                static_cast<std::size_t>((kAllpassMs[i] + spread) * perMs), 1, line.data.size());
            line.pos %= line.length;
        }
    }
    feedback_ = 0.68f + 0.22f * size_;
    // Keeps the tail level roughly the same for every size.
    inputGain_ = std::sqrt((1.0f - feedback_ * feedback_) / static_cast<float>(kCombs));
}

void RoomReverb::clear() noexcept {
    for (Channel& channel : channels_) {
        for (Line& line : channel.comb) { std::fill(line.data.begin(), line.data.end(), 0.0f); line.store = 0.0f; line.pos = 0; }
        for (Line& line : channel.allpass) { std::fill(line.data.begin(), line.data.end(), 0.0f); line.pos = 0; }
    }
    std::fill(preDelay_.begin(), preDelay_.end(), 0.0f);
    preDelayPos_ = 0;
    dirty_ = false;
}

void RoomReverb::setEnabled(bool enabled) noexcept { enabled_ = enabled; }

void RoomReverb::setParameter(int index, double value) noexcept {
    if (!std::isfinite(value)) return;
    const float v = static_cast<float>(std::clamp(value, 0.0, 1.0));
    if (index == 0) {
        if (std::fabs(v - size_) < 1.0e-4f) return;
        size_ = v;
        configure();
        if (dirty_) clear();
    } else if (index == 1) {
        damping_ = v;
    } else if (index == 2) {
        amount_ = v;
    }
}

float RoomReverb::tick(Channel& channel, float input) noexcept {
    const float damp = 0.05f + 0.75f * damping_;
    float sum = 0.0f;
    for (Line& line : channel.comb) {
        const float out = line.data[line.pos];
        line.store = flush(out * (1.0f - damp) + line.store * damp);
        line.data[line.pos] = input + line.store * feedback_;
        if (++line.pos >= line.length) line.pos = 0;
        sum += out;
    }
    for (Line& line : channel.allpass) {
        const float delayed = line.data[line.pos];
        const float out = delayed - kAllpassGain * sum;
        line.data[line.pos] = flush(sum + kAllpassGain * out);
        if (++line.pos >= line.length) line.pos = 0;
        sum = out;
    }
    return sum;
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
    for (std::size_t i = 0; i < frames; ++i) {
        wet_ += (target - wet_) * smooth;
        if (std::fabs(target - wet_) < 1.0e-5f) wet_ = target;
        const float l = x[2 * i], r = x[2 * i + 1];
        const float mono = preDelay_[preDelayPos_];
        preDelay_[preDelayPos_] = std::isfinite(l + r) ? (l + r) * 0.5f : 0.0f;
        if (++preDelayPos_ >= preDelay_.size()) preDelayPos_ = 0;
        const float input = mono * inputGain_;
        const float wl = tick(channels_[0], input);
        const float wr = tick(channels_[1], input);
        x[2 * i] = l + wl * wet_;
        x[2 * i + 1] = r + wr * wet_;
    }
}

}  // namespace auralis
