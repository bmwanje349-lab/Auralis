#pragma once

#include <array>
#include <complex>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace auralis {

/**
 * The Bass knob of the equalizer page: a reproduction of Muso's Bass Booster.
 *
 * Muso's slider (0.0 to 1.0) scales a ten-band gain list, +5, +12, +9 and +3 dB at 31, 63, 125 and 250 Hz and
 * nothing above. Those ten numbers are not ten filters. Muso draws one curve from them: every frequency takes
 * the bands within one octave of it, weighted by a narrow Gaussian (sigma 0.40 octave), and the weighted
 * decibels are added. The curve becomes one FIR filter with linear phase and a quarter-turn (-90 degree) shift, of 4096 taps (8192 or 16384 at high sample
 * rates, to keep the same resolution in hertz). This class builds that filter and runs it.
 *
 * A linear-phase filter is late by half its length. That delay is taken out here: output frame n is always
 * input frame n, so the song position, the lyrics and gapless joins stay where they were. The price is that the
 * stage needs some input ahead of what it hands out, which is why it takes frames with push() and gives them
 * with pull(). At amount 0 the frames pass straight through, bit for bit.
 *
 * Call push() with at most a few thousand frames and then pull() until it returns 0. DSP thread only.
 */
class BassTone {
public:
    static constexpr std::size_t kBandCount = 10;
    static constexpr std::array<double, kBandCount> kBandMaxDb{5.0, 12.0, 9.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0};
    static constexpr double kSigma = 0.40;
    static constexpr double kMaxBandDb = 15.0;
    static constexpr std::size_t kBlock = 512;
    // Length of the blend between plain and filtered sound when the knob leaves or reaches zero.
    static constexpr std::size_t kFadeFrames = 960;

    // The slider as it is applied: 0 when disabled, not a number or a hair above zero, else held to 0..1.
    static double sanitize(bool enabled, double amount) noexcept;
    // Muso's curve: the gain asked for at one frequency, in dB.
    static double curveDb(double frequencyHz, double amount) noexcept;

    void prepare(int sampleRate);
    void configure(bool enabled, double amount) noexcept;
    void push(const float* interleavedStereo, std::size_t frames) noexcept;
    std::size_t pull(float* interleavedStereo, std::size_t capacityFrames) noexcept;
    // No more input is coming: pull() may now hand out the last frames.
    void finish() noexcept { finished_ = true; }

    bool active() const noexcept { return amount_ > 0.0; }
    double amount() const noexcept { return amount_; }
    std::size_t tapCount() const noexcept { return taps_; }
    std::size_t delayFrames() const noexcept { return delay_; }

private:
    using Complex = std::complex<double>;
    enum class State { Off, On, Releasing };

    void design(std::vector<Complex>& spectra) noexcept;
    void fft(Complex* a, std::size_t n, bool inverse) const noexcept;
    void convolve(const std::vector<Complex>& spectra, std::vector<Complex>& out) noexcept;
    void processBlock() noexcept;
    void restart() noexcept;

    double sampleRate_ = 48000.0;
    double amount_ = 0.0;
    double mix_ = 0.0;
    State state_ = State::Off;
    bool finished_ = false;
    bool kernelPending_ = false;
    std::size_t taps_ = 4096;
    std::size_t parts_ = 8;
    std::size_t delay_ = 2047;
    std::size_t slot_ = 0;
    std::uint64_t inCount_ = 0;   // frames taken in
    std::uint64_t outCount_ = 0;  // frames handed out
    std::uint64_t fed_ = 0;       // next input frame the filter has to take
    std::vector<float> dry_, wet_;
    std::vector<Complex> twiddle_, design_, current_, next_, history_, previous_, block_, outA_, outB_;
};

/**
 * The limiter that follows Muso's equalizer: the WebRTC AGC2 limiter, one per channel. Below -0.75 dBFS it does
 * nothing; above that it turns the peaks down so that they stop at full scale. Instant attack, slow release.
 * It only works while the Bass knob is up.
 */
class MusoLimiter {
public:
    void prepare(int sampleRate) noexcept;
    void setEnabled(bool enabled) noexcept { enabled_ = enabled; }
    void process(float* interleavedStereo, std::size_t frames) noexcept;
    // The gain for a peak level on the 16-bit scale (32768 is full scale).
    static float gainForLevel(float level) noexcept;

private:
    static constexpr std::size_t kSubFrames = 20;
    void processFrame(float* x, std::size_t frames, int channel) noexcept;

    bool enabled_ = false;
    std::size_t subFrame_ = 24;
    float decay_ = 0.9971259f;
    float level_[2] = {0.0f, 0.0f};
    float gain_[2] = {1.0f, 1.0f};
};

} // namespace auralis
