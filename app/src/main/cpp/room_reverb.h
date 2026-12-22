#pragma once

#include <array>
#include <cstddef>
#include <vector>

namespace auralis {

/**
 * Auralis Room: an original algorithmic reverb (damped parallel combs into series all-passes).
 *
 * The dry signal always stays at unity gain, so switching the effect on never makes the music
 * quieter; the room is added on top. Disabled (and fully faded out) it is a bit-exact
 * pass-through. All memory is allocated in the constructor.
 */
class RoomReverb {
public:
    explicit RoomReverb(int sampleRate);
    void setEnabled(bool enabled) noexcept;
    // index 0 = size, 1 = damping, 2 = amount. Values are clamped to 0..1.
    void setParameter(int index, double value) noexcept;
    void process(float* interleavedStereo, std::size_t frames) noexcept;
    bool enabled() const noexcept { return enabled_; }

private:
    static constexpr int kCombs = 6;
    static constexpr int kAllpasses = 2;
    struct Line {
        std::vector<float> data;
        std::size_t length = 1;
        std::size_t previous = 1;  // the delay being faded out after a size change
        std::size_t pos = 0;
        float store = 0.0f;
    };
    struct Channel {
        std::array<Line, kCombs> comb;
        std::array<Line, kAllpasses> allpass;
    };
    void configure() noexcept;
    void settle() noexcept;
    void clear() noexcept;
    float tick(Channel& channel, float input) noexcept;

    int sampleRate_;
    bool enabled_ = false;
    bool dirty_ = false;
    float size_ = 0.5f;
    float damping_ = 0.5f;
    float amount_ = 0.35f;
    float wet_ = 0.0f;
    float feedback_ = 0.8f;
    float inputGain_ = 0.2f;
    float feedbackTarget_ = 0.8f;
    float inputGainTarget_ = 0.2f;
    float fade_ = 1.0f;          // 0 = old delays, 1 = new delays
    bool resizePending_ = false;  // the size moved again while a fade was still running
    std::array<Channel, 2> channels_{};
    std::vector<float> preDelay_;
    std::size_t preDelayPos_ = 0;
};

}  // namespace auralis
