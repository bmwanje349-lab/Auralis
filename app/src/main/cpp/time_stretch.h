#pragma once

#include <cstddef>
#include <vector>

namespace auralis {

/**
 * Plays stereo sound faster or slower at its own pitch (waveform-similarity overlap-add), all in float.
 *
 * Every 20 ms of output crossfades from the natural continuation of what was just heard into the piece of the input,
 * near the wanted place, that looks most like it. Nothing is clipped or converted, so peaks past full scale come out as
 * they are. At normal speed the input passes through untouched, and going back to normal hands out what was held and
 * carries on sample for sample. Output thread only.
 */
class TimeStretch {
public:
    explicit TimeStretch(int sampleRate);
    // Takes `frames` of input and writes at most `capacity` frames of output; returns how many were written.
    // With speed 1 and no input it hands out everything still held.
    std::size_t process(const float* in, std::size_t frames, double speed, float* out, std::size_t capacity);
    // How far into all the input ever given the output has got, in input frames.
    long long sourcePosition() const noexcept;
    std::size_t hop() const noexcept { return hop_; }

private:
    std::size_t best(long long wanted) const noexcept;

    std::size_t hop_;
    long long search_;
    std::vector<float> data_;  // input not finished with, starting at input frame base_
    long long base_ = 0;
    long long total_ = 0;      // input frames ever given
    long long next_ = 0;       // natural continuation of the last output (input frame)
    double wanted_ = 0.0;      // where the next piece should ideally start
    bool engaged_ = false;
};

}  // namespace auralis
