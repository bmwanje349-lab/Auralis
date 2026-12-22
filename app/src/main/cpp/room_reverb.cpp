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
    settle();
}

void RoomReverb::configure() noexcept {
    const double perMs = sampleRate_ / 1000.0;
    const double scale = 0.6 + 0.8 * size_;
    const auto resize = [](Line& line, double wanted) {
        line.previous = line.length;
        line.length = std::clamp<std::size_t>(static_cast<std::size_t>(wanted), 1, line.data.size());
    };
    for (int c = 0; c < 2; ++c) {
        const double spread = c == 0 ? 0.0 : kStereoSpreadMs;
        for (int i = 0; i < kCombs; ++i) resize(channels_[c].comb[i], (kCombMs[i] + spread) * scale * perMs);
        for (int i = 0; i < kAllpasses; ++i) resize(channels_[c].allpass[i], (kAllpassMs[i] + spread) * perMs);
    }
    feedbackTarget_ = 0.68f + 0.22f * size_;
    // Keeps the tail level roughly the same for every size.
    inputGainTarget_ = std::sqrt((1.0f - feedbackTarget_ * feedbackTarget_) / static_cast<float>(kCombs));
    fade_ = 0.0f;
    resizePending_ = false;
}

// Nothing is ringing, so there is nothing to fade from.
void RoomReverb::settle() noexcept {
    feedback_ = feedbackTarget_;
    inputGain_ = inputGainTarget_;
    fade_ = 1.0f;
}

void RoomReverb::clear() noexcept {
    for (Channel& channel : channels_) {
        for (Line& line : channel.comb) { std::fill(line.data.begin(), line.data.end(), 0.0f); line.store = 0.0f; line.pos = 0; }
        for (Line& line : channel.allpass) { std::fill(line.data.begin(), line.data.end(), 0.0f); line.pos = 0; }
    }
    std::fill(preDelay_.begin(), preDelay_.end(), 0.0f);
    preDelayPos_ = 0;
    dirty_ = false;
    if (resizePending_) configure();
    settle();
}

void RoomReverb::setEnabled(bool enabled) noexcept { enabled_ = enabled; }

void RoomReverb::setParameter(int index, double value) noexcept {
    if (!std::isfinite(value)) return;
    const float v = static_cast<float>(std::clamp(value, 0.0, 1.0));
    if (index == 0) {
        if (std::fabs(v - size_) < 1.0e-4f) return;
        size_ = v;
        // The tail that is already ringing carries on; wiping it would cut the sound while the knob is dragged.
        if (dirty_ && fade_ < 1.0f) resizePending_ = true;
        else {
            configure();
            if (!dirty_) settle();
        }
    } else if (index == 1) {
        damping_ = v;
    } else if (index == 2) {
        amount_ = v;
    }
}

// The sample written `length` frames ago; during a size change, a blend of the old and new delay.
template <typename Line>
static float read(const Line& line, float fade) noexcept {
    const std::size_t size = line.data.size();
    const float now = line.data[(line.pos + size - line.length) % size];
    if (fade >= 1.0f) return now;
    const float before = line.data[(line.pos + size - line.previous) % size];
    return before + (now - before) * fade;
}

float RoomReverb::tick(Channel& channel, float input) noexcept {
    const float damp = 0.05f + 0.75f * damping_;
    float sum = 0.0f;
    for (Line& line : channel.comb) {
        const float out = read(line, fade_);
        line.store = flush(out * (1.0f - damp) + line.store * damp);
        line.data[line.pos] = input + line.store * feedback_;
        if (++line.pos >= line.data.size()) line.pos = 0;
        sum += out;
    }
    for (Line& line : channel.allpass) {
        const float delayed = read(line, fade_);
        const float out = delayed - kAllpassGain * sum;
        line.data[line.pos] = flush(sum + kAllpassGain * out);
        if (++line.pos >= line.data.size()) line.pos = 0;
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
    const float fadeStep = static_cast<float>(1.0 / (0.05 * sampleRate_));
    for (std::size_t i = 0; i < frames; ++i) {
        wet_ += (target - wet_) * smooth;
        feedback_ += (feedbackTarget_ - feedback_) * smooth;
        inputGain_ += (inputGainTarget_ - inputGain_) * smooth;
        if (fade_ < 1.0f) fade_ = std::min(1.0f, fade_ + fadeStep);
        else if (resizePending_) configure();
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
