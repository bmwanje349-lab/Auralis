#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace auralis {

/**
 * The output limiter behind Volume Boost: look-ahead, true-peak, with a release that follows the music.
 *
 * Adding gain to loud music pushes peaks past full scale and something has to bring them back. A
 * limiter that reacts after the peak has arrived, or simply cuts the top off, leaves flat-topped waves:
 * the harsh, grainy sound of a boost that is "loud but not clear". This one never lets a peak through
 * and never cuts anything off; it turns the music down a little, early, along a smooth curve.
 *
 *  - True-peak detection: every channel is checked at 4x oversampling (the ITU-R BS.1770 method, with
 *    a longer kernel for accuracy), so peaks that exist only between samples, and would clip in the
 *    converter or the phone's own mixer, are caught too.
 *  - Look-ahead: the audio is held back a few milliseconds. The gain is the smallest the coming
 *    milliseconds need, smoothed by two moving averages, so it is already down when the peak arrives.
 *  - Hold: the gain stays down for a few milliseconds after the peak, long enough to bridge the gaps
 *    between the waves of a deep bass note. Without it the gain wobbles at the bass frequency and every
 *    bass note makes voices and cymbals tremble (intermodulation); with it the gain holds steady.
 *  - Release that listens: after isolated peaks (a drum hit) the gain comes back quickly so the music
 *    stays lively; when the limiter has been working hard for a while it comes back slowly, so loud
 *    sustained passages do not pump. The blend follows how much limiting there has been recently.
 *  - Both channels share one gain, so the stereo image does not move.
 *
 * With nothing above the ceiling the output is the input, exactly, delayed by latencyFrames(). The
 * delay is removed at both ends: the first latencyFrames() output frames are not emitted and flush()
 * returns the held-back tail, so a stream keeps its length.
 */
class OutputLimiter {
public:
    /** ceilingDb is the true-peak ceiling relative to full scale (0 or negative). */
    explicit OutputLimiter(int sampleRate, double ceilingDb = -0.5);
    void reset() noexcept;

    /** Frames of delay between a sample going in and coming out. */
    std::size_t latencyFrames() const noexcept { return latency_; }

    /**
     * Processes interleaved stereo frames. `in` and `out` may be the same buffer. Returns the number of
     * frames written to `out`: `frames`, except for the first calls, which are short by latencyFrames()
     * in total.
     */
    std::size_t process(const float* in, float* out, std::size_t frames) noexcept;

    /** Writes up to maxFrames of the held-back tail; 0 means nothing is left. Call after the last input. */
    std::size_t flush(float* out, std::size_t maxFrames) noexcept;

    /** Gain reduction being applied right now, in dB (0 or negative). */
    double gainReductionDb() const noexcept;

private:
    static constexpr int kTaps = 24;
    static constexpr int kPhases = 3;

    // One detection step for a new frame; returns the gain for the frame leaving the delay line.
    float step(float left, float right) noexcept;
    float slidingMinimum(float required) noexcept;
    float releaseEnvelope(float minimum) noexcept;
    float smooth(float value) noexcept;
    void clearAverages() noexcept;

    float ceiling_;
    std::size_t lookahead_;  // frames the gain ramps down over, ahead of a peak
    std::size_t window_;     // lookahead_ plus the hold
    std::size_t latency_;    // lookahead_ plus the reach of the true-peak interpolator

    // Audio delay line (interleaved stereo).
    std::vector<float> delay_;
    std::size_t delayPos_ = 0, skip_ = 0, held_ = 0;

    // True-peak detection: a history per channel stored twice so a window is contiguous.
    float history_[2][2 * kTaps] = {};
    int historyPos_ = 0;
    float phase_[kPhases][kTaps] = {};

    // Sliding minimum (monotonic queue over absolute frame numbers).
    std::vector<std::uint64_t> queueIndex_;
    std::vector<float> queueValue_;
    std::size_t queueHead_ = 0, queueTail_ = 0;
    std::uint64_t frame_ = 0;

    // Release envelope and the slow measure of how hard the limiter has been working.
    float envelope_ = 1.0f;
    float busy_ = 0.0f;
    float alphaFast_ = 0.0f, alphaSlow_ = 0.0f, alphaBusy_ = 0.0f;
    std::size_t quiet_ = 0;

    // Two cascaded moving averages shape the gain's descent; their reach is exactly lookahead_ + 1.
    std::vector<float> ring1_, ring2_;
    std::size_t pos1_ = 0, pos2_ = 0;
    double sum1_ = 0.0, sum2_ = 0.0;
    float gain_ = 1.0f;
};

}  // namespace auralis
