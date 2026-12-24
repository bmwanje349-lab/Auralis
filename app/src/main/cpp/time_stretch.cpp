#include "time_stretch.h"

#include <algorithm>
#include <cmath>

namespace auralis {
namespace {
constexpr double kPi = 3.141592653589793;
}

TimeStretch::TimeStretch(int sampleRate)
    : hop_(static_cast<std::size_t>(std::clamp(sampleRate, 8000, 384000) / 50)),
      search_(std::clamp(sampleRate, 8000, 384000) * 12 / 1000) {
    data_.reserve(hop_ * 24);
}

long long TimeStretch::sourcePosition() const noexcept {
    return engaged_ ? std::min(static_cast<long long>(wanted_), total_) : next_;
}

// The start near `wanted` whose next hop looks most like the natural continuation: a coarse pass, then a fine one.
std::size_t TimeStretch::best(long long wanted) const noexcept {
    const float* now = data_.data() + 2 * (next_ - base_);
    const long long low = std::max(base_, wanted - search_), high = wanted + search_;
    const auto score = [&](long long at, std::size_t stride) {
        const float* then = data_.data() + 2 * (at - base_);
        double dot = 0.0, power = 1e-12;
        for (std::size_t i = 0; i < hop_; i += stride) {
            const float a = now[2 * i] + now[2 * i + 1], b = then[2 * i] + then[2 * i + 1];
            dot += static_cast<double>(a) * b;
            power += static_cast<double>(b) * b;
        }
        return dot / std::sqrt(power);
    };
    const long long step = std::max<long long>(1, static_cast<long long>(hop_) / 240);
    long long found = std::clamp(wanted, low, high);
    double most = score(found, 4);
    for (long long at = low; at <= high; at += step) {
        const double s = score(at, 4);
        if (s > most) { most = s; found = at; }
    }
    const long long from = std::max(low, found - step), to = std::min(high, found + step);
    most = score(found, 1);
    for (long long at = from; at <= to; ++at) {
        const double s = score(at, 1);
        if (s > most) { most = s; found = at; }
    }
    // The continuation itself, when it is within reach, wins a tie: nothing is then changed at all.
    if (next_ >= low && next_ <= high && score(next_, 1) >= most) found = next_;
    return static_cast<std::size_t>(found - base_);
}

std::size_t TimeStretch::process(const float* in, std::size_t frames, double speed, float* out, std::size_t capacity) {
    if (in != nullptr && frames > 0) {
        data_.insert(data_.end(), in, in + 2 * frames);
        total_ += static_cast<long long>(frames);
    }
    if (!std::isfinite(speed)) speed = 1.0;
    speed = std::clamp(speed, 0.25, 4.0);
    std::size_t made = 0;
    if (std::fabs(speed - 1.0) < 1e-3) {
        engaged_ = false;
        made = std::min(capacity, static_cast<std::size_t>(total_ - next_));
        std::copy_n(data_.data() + 2 * (next_ - base_), 2 * made, out);
        next_ += static_cast<long long>(made);
    } else {
        if (!engaged_) {
            engaged_ = true;
            wanted_ = static_cast<double>(next_);
        }
        const long long hop = static_cast<long long>(hop_);
        while (made + hop_ <= capacity) {
            const long long wanted = static_cast<long long>(wanted_);
            if (std::max(wanted + search_, next_) + hop > total_) break;
            const std::size_t from = 2 * best(wanted), old = static_cast<std::size_t>(2 * (next_ - base_));
            for (std::size_t i = 0; i < hop_; ++i) {
                const float w = static_cast<float>(0.5 - 0.5 * std::cos(kPi * (i + 0.5) / hop_));
                for (std::size_t c = 0; c < 2; ++c) {
                    const float a = data_[old + 2 * i + c], b = data_[from + 2 * i + c];
                    out[2 * (made + i) + c] = a + (b - a) * w;
                }
            }
            made += hop_;
            next_ = base_ + static_cast<long long>(from / 2) + hop;
            wanted_ += hop * speed;
        }
    }
    // Forget what can no longer be asked for.
    long long keep = next_;
    if (engaged_) keep = std::min(keep, static_cast<long long>(wanted_) - search_);
    keep = std::clamp(keep, base_, total_);
    if (keep - base_ > static_cast<long long>(hop_) * 8) {
        data_.erase(data_.begin(), data_.begin() + 2 * (keep - base_));
        base_ = keep;
    }
    return made;
}

}  // namespace auralis
