#pragma once

#include <array>
#include <cstddef>
#include <vector>

namespace auralis {

/**
 * Auralis Room: pre-delay, stereo early reflections, a diffuser and an eight-line feedback delay network with its own
 * decay time and high damping, its delays slowly moving so the tail does not ring metallic.
 *
 * The dry signal always stays at unity gain; the room is added on top. Deep bass is kept out of the room so it stays
 * tight. Disabled (and fully faded out) it is a bit-exact pass-through. All memory is allocated in the constructor.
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
    static constexpr int kLines = 8;
    static constexpr int kDiffusers = 4;
    static constexpr int kTaps = 6;
    struct Delay {
        std::vector<float> data;
        std::size_t pos = 0;
        void prepare(std::size_t size);
        float at(float delay) const noexcept;  // `delay` frames ago, between samples
        void push(float value) noexcept;
        void clear() noexcept;
    };
    struct Shape {  // everything that follows the size
        float preDelay = 1.0f;
        std::array<float, kLines> length{};
        std::array<float, kLines> gain{};
        std::array<std::array<float, kTaps>, 2> tap{};
    };
    Shape shapeFor(float size) const noexcept;
    void resize() noexcept;
    void clear() noexcept;

    int sampleRate_;
    bool enabled_ = false;
    bool dirty_ = false;
    float size_ = 0.5f;
    float damping_ = 0.5f;
    float amount_ = 0.35f;
    float wet_ = 0.0f;
    float fade_ = 1.0f;  // 0 = old shape, 1 = new shape
    bool resizePending_ = false;
    Shape now_{}, before_{};
    Delay input_;
    std::array<Delay, kDiffusers> diffuser_{};
    std::array<float, kDiffusers> diffuserLength_{};
    std::array<Delay, kLines> line_{};
    std::array<float, kLines> store_{};
    float low_ = 0.0f, lower_ = 0.0f, high_ = 0.0f;
    double phase_ = 0.0;
};

}  // namespace auralis
