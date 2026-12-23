#include "bass_tone.h"

#include <algorithm>
#include <cmath>

namespace auralis {

namespace {

constexpr double kPi = 3.14159265358979323846;
// Below this the slider counts as zero: nothing is audible and the stage can be skipped entirely.
constexpr double kSilentAmount = 0.001;
// The bin spacing of Muso's filter, which runs at 48 kHz with 4096 bins.
constexpr double kMusoBinHz = 48000.0 / 4096.0;
constexpr std::size_t kFftSize = 2 * BassTone::kBlock;
// Frames remembered by the stage. More than the longest filter, its delay and a few chunks together.
constexpr std::size_t kRing = 1u << 16;

#include "muso_limiter_table.inc"

constexpr float kSaturationLevel = 36766.300710566735f;
constexpr float kFullScale = 32767.0f;

} // namespace

double BassTone::sanitize(bool enabled, double amount) noexcept {
    if (!enabled || !std::isfinite(amount)) return 0.0;
    const double a = std::clamp(amount, 0.0, 1.0);
    return a < kSilentAmount ? 0.0 : a;
}

double BassTone::curveDb(double frequencyHz, double amount) noexcept {
    if (!(frequencyHz > 0.0)) return 0.0;
    // Muso's frequency coordinate: 32 Hz is band 1, then one band per octave; squeezed below 32 Hz.
    const double u = std::log2(frequencyHz);
    const double x = u < 5.0 ? u / 5.0 : u - 4.0;
    double db = 0.0;
    for (std::size_t j = 0; j < kBandCount; ++j) {
        const double d = x - static_cast<double>(j + 1);
        if (std::fabs(d) > 1.0) continue;
        const double gain = std::clamp(amount * kBandMaxDb[j], -kMaxBandDb, kMaxBandDb);
        db += std::exp(-(d * d) / (2.0 * kSigma * kSigma)) * gain;
    }
    return db;
}

void BassTone::prepare(int sampleRate) {
    const int rate = std::max(8000, sampleRate);
    sampleRate_ = static_cast<double>(rate);
    taps_ = rate > 128000 ? 16384 : (rate > 64000 ? 8192 : 4096);
    parts_ = taps_ / kBlock;
    delay_ = taps_ / 2 - 1;  // the filter's delay is half a frame more than this

    const std::size_t largest = std::max(taps_, kFftSize);
    twiddle_.resize(largest / 2);
    for (std::size_t i = 0; i < twiddle_.size(); ++i) {
        const double a = -2.0 * kPi * static_cast<double>(i) / static_cast<double>(largest);
        twiddle_[i] = Complex(std::cos(a), std::sin(a));
    }
    design_.assign(taps_, Complex());
    current_.assign(parts_ * kFftSize, Complex());
    next_.assign(parts_ * kFftSize, Complex());
    history_.assign(parts_ * kFftSize, Complex());
    previous_.assign(kBlock, Complex());
    block_.assign(kFftSize, Complex());
    outA_.assign(kFftSize, Complex());
    outB_.assign(kFftSize, Complex());
    dry_.assign(kRing * 2, 0.0f);
    wet_.assign(kRing * 2, 0.0f);

    amount_ = 0.0;
    mix_ = 0.0;
    state_ = State::Off;
    finished_ = false;
    kernelPending_ = false;
    inCount_ = outCount_ = fed_ = 0;
    slot_ = 0;
}

// Radix-2, in place. n is a power of two no larger than the twiddle table. The inverse is not scaled.
void BassTone::fft(Complex* a, std::size_t n, bool inverse) const noexcept {
    for (std::size_t i = 1, j = 0; i < n; ++i) {
        std::size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (std::size_t len = 2; len <= n; len <<= 1) {
        const std::size_t stride = 2 * twiddle_.size() / len;
        for (std::size_t start = 0; start < n; start += len) {
            for (std::size_t k = 0; k < len / 2; ++k) {
                const double wr = twiddle_[k * stride].real();
                const double wi = inverse ? -twiddle_[k * stride].imag() : twiddle_[k * stride].imag();
                const Complex u = a[start + k];
                const Complex t = a[start + k + len / 2];
                const Complex v(t.real() * wr - t.imag() * wi, t.real() * wi + t.imag() * wr);
                a[start + k] = u + v;
                a[start + k + len / 2] = u - v;
            }
        }
    }
}

// Muso's recipe: each bin takes the mean of the curve's gain there and one Muso bin (48000 / 4096 Hz) higher,
// with a phase of -pi k (N-1)/N - pi/2, then an inverse FFT.
// The taps are then cut into blocks and each block is transformed, ready for the running convolution.
void BassTone::design(std::vector<Complex>& spectra) noexcept {
    const std::size_t n = taps_;
    for (std::size_t k = 0; k <= n / 2; ++k) {
        const double f = static_cast<double>(k) * sampleRate_ / static_cast<double>(n);
        const double magnitude = 0.5 * (std::pow(10.0, curveDb(f, amount_) / 20.0) +
                                        std::pow(10.0, curveDb(f + kMusoBinHz, amount_) / 20.0));
        const double phase = -kPi * static_cast<double>(k) * static_cast<double>(n - 1) / static_cast<double>(n) - kPi / 2.0;
        design_[k] = Complex(magnitude * std::cos(phase), magnitude * std::sin(phase));
    }
    design_[n / 2] = Complex(design_[n / 2].real(), 0.0);
    for (std::size_t k = 1; k < n / 2; ++k) design_[n - k] = std::conj(design_[k]);
    fft(design_.data(), n, true);

    for (std::size_t p = 0; p < parts_; ++p) {
        Complex* part = spectra.data() + p * kFftSize;
        for (std::size_t i = 0; i < kFftSize; ++i)
            part[i] = i < kBlock ? Complex(design_[p * kBlock + i].real() / static_cast<double>(n), 0.0) : Complex();
        fft(part, kFftSize, false);
    }
}

// Makes the filter take the input again from far enough back that everything not yet handed out comes out right.
void BassTone::restart() noexcept {
    fed_ = outCount_ > taps_ ? outCount_ - taps_ : 0;
    slot_ = 0;
    std::fill(history_.begin(), history_.end(), Complex());
    std::fill(previous_.begin(), previous_.end(), Complex());
    // The frames just before the starting point, so that even the first block is computed on real sound.
    for (std::size_t i = 0; i < kBlock; ++i) {
        if (fed_ + i < kBlock) continue;
        const std::size_t at = static_cast<std::size_t>((fed_ + i - kBlock) % kRing);
        previous_[i] = Complex(dry_[2 * at], dry_[2 * at + 1]);
    }
}

void BassTone::configure(bool enabled, double amount) noexcept {
    const double a = sanitize(enabled, amount);
    if (a == amount_ || current_.empty()) return;
    amount_ = a;
    if (a == 0.0) {
        // Nothing filtered has been heard yet: simply drop the stage. Otherwise blend back to the plain sound.
        if (state_ == State::On) state_ = (outCount_ == 0 || mix_ == 0.0) ? State::Off : State::Releasing;
        kernelPending_ = false;
        return;
    }
    if (state_ == State::Off) {
        design(current_);
        kernelPending_ = false;
        restart();
        mix_ = outCount_ == 0 ? 1.0 : 0.0;  // a new song starts filtered; a playing one blends in
    } else {
        design(next_);
        kernelPending_ = true;
    }
    state_ = State::On;
}

void BassTone::push(const float* x, std::size_t frames) noexcept {
    if (x == nullptr || dry_.empty()) return;
    if (finished_) {
        finished_ = false;
        if (state_ != State::Off) restart();
    }
    for (std::size_t i = 0; i < frames; ++i) {
        const std::size_t at = static_cast<std::size_t>(inCount_ % kRing);
        dry_[2 * at] = x[2 * i];
        dry_[2 * at + 1] = x[2 * i + 1];
        ++inCount_;
    }
}

// The filter is real, so left and right can share one complex transform: left in, left out; right in, right out.
void BassTone::convolve(const std::vector<Complex>& spectra, std::vector<Complex>& out) noexcept {
    std::fill(out.begin(), out.end(), Complex());
    for (std::size_t p = 0; p < parts_; ++p) {
        const Complex* x = history_.data() + ((slot_ + parts_ - p) % parts_) * kFftSize;
        const Complex* h = spectra.data() + p * kFftSize;
        for (std::size_t i = 0; i < kFftSize; ++i) {
            out[i] += Complex(x[i].real() * h[i].real() - x[i].imag() * h[i].imag(),
                              x[i].real() * h[i].imag() + x[i].imag() * h[i].real());
        }
    }
    fft(out.data(), kFftSize, true);
}

// Overlap-save: the second half of each inverse transform is exact output.
void BassTone::processBlock() noexcept {
    for (std::size_t i = 0; i < kBlock; ++i) {
        Complex in;
        if (fed_ + i < inCount_) {
            const std::size_t at = static_cast<std::size_t>((fed_ + i) % kRing);
            in = Complex(dry_[2 * at], dry_[2 * at + 1]);
        }
        block_[i] = previous_[i];
        block_[kBlock + i] = in;
        previous_[i] = in;
    }
    fft(block_.data(), kFftSize, false);
    std::copy(block_.begin(), block_.end(), history_.begin() + static_cast<std::ptrdiff_t>(slot_ * kFftSize));
    convolve(current_, outA_);
    const bool change = kernelPending_;
    if (change) convolve(next_, outB_);
    const double scale = 1.0 / static_cast<double>(kFftSize);
    for (std::size_t i = 0; i < kBlock; ++i) {
        Complex y = outA_[kBlock + i];
        // A moved knob blends from the old curve to the new one over one block, so it never clicks.
        if (change) y += (outB_[kBlock + i] - y) * (static_cast<double>(i + 1) / static_cast<double>(kBlock));
        const std::size_t at = static_cast<std::size_t>((fed_ + i) % kRing);
        wet_[2 * at] = static_cast<float>(y.real() * scale);
        wet_[2 * at + 1] = static_cast<float>(y.imag() * scale);
    }
    if (change) {
        current_.swap(next_);
        kernelPending_ = false;
    }
    slot_ = (slot_ + 1) % parts_;
    fed_ += kBlock;
}

std::size_t BassTone::pull(float* x, std::size_t capacity) noexcept {
    if (x == nullptr || capacity == 0 || dry_.empty()) return 0;
    std::uint64_t end = inCount_;
    if (state_ != State::Off) {
        while (fed_ + kBlock <= inCount_) processBlock();
        if (finished_) while (fed_ < inCount_ + delay_) processBlock();
        end = fed_ > delay_ ? std::min<std::uint64_t>(inCount_, fed_ - delay_) : 0;
    }
    if (end <= outCount_) return 0;
    const std::size_t n = static_cast<std::size_t>(std::min<std::uint64_t>(capacity, end - outCount_));
    const double step = 1.0 / static_cast<double>(kFadeFrames);
    for (std::size_t i = 0; i < n; ++i) {
        const std::size_t at = static_cast<std::size_t>(outCount_ % kRing);
        float l = dry_[2 * at], r = dry_[2 * at + 1];
        if (state_ != State::Off) {
            mix_ = state_ == State::On ? std::min(1.0, mix_ + step) : std::max(0.0, mix_ - step);
            const std::size_t w = static_cast<std::size_t>((outCount_ + delay_) % kRing);
            l = static_cast<float>(l + mix_ * (static_cast<double>(wet_[2 * w]) - l));
            r = static_cast<float>(r + mix_ * (static_cast<double>(wet_[2 * w + 1]) - r));
            if (state_ == State::Releasing && mix_ == 0.0) state_ = State::Off;
        }
        x[2 * i] = l;
        x[2 * i + 1] = r;
        ++outCount_;
    }
    return n;
}

void MusoLimiter::prepare(int sampleRate) noexcept {
    const double rate = static_cast<double>(std::max(8000, sampleRate));
    // Muso runs it on 10 ms frames of twenty 0.5 ms parts; other sample rates keep the same times.
    subFrame_ = static_cast<std::size_t>(std::llround(rate * 0.0005));
    decay_ = static_cast<float>(std::pow(0.9971259, static_cast<double>(subFrame_) / rate / 0.0005));
    level_[0] = level_[1] = 0.0f;
    gain_[0] = gain_[1] = 1.0f;
}

float MusoLimiter::gainForLevel(float level) noexcept {
    if (level <= kCurveX[0]) return 1.0f;
    if (level >= kSaturationLevel) return 32768.0f / level;
    const std::size_t i = static_cast<std::size_t>(std::lower_bound(kCurveX, kCurveX + 32, level) - kCurveX) - 1;
    return kCurveM[i] * level + kCurveQ[i];
}

void MusoLimiter::processFrame(float* x, std::size_t frames, int channel) noexcept {
    const std::size_t parts = (frames + subFrame_ - 1) / subFrame_;
    float envelope[kSubFrames] = {};
    for (std::size_t i = 0; i < frames; ++i) {
        float& e = envelope[i / subFrame_];
        e = std::max(e, std::fabs(x[2 * i + channel]) * kFullScale);
    }
    // A rise is seen one part early, so the gain is already down when the peak arrives.
    for (std::size_t p = 0; p + 1 < parts; ++p) envelope[p] = std::max(envelope[p], envelope[p + 1]);
    float gains[kSubFrames + 1];
    gains[0] = gain_[channel];
    float level = level_[channel];
    for (std::size_t p = 0; p < parts; ++p) {
        level = envelope[p] > level ? envelope[p] : envelope[p] * (1.0f - decay_) + level * decay_;
        gains[p + 1] = enabled_ ? gainForLevel(level) : 1.0f;
    }
    level_[channel] = enabled_ ? level : 0.0f;
    gain_[channel] = gains[parts];

    for (std::size_t p = 0; p < parts; ++p) {
        const std::size_t start = p * subFrame_;
        const std::size_t length = std::min(subFrame_, frames - start);
        const float from = gains[p], to = gains[p + 1];
        for (std::size_t j = 0; j < length; ++j) {
            const float t = static_cast<float>(j) / static_cast<float>(length);
            // A fall in the first part has had no early warning, so it drops fast instead of in a straight line.
            const float g = (p == 0 && from > to) ? std::pow(1.0f - t, 8.0f) * (from - to) + to
                                                  : from + (to - from) * t;
            float& s = x[2 * (start + j) + channel];
            if (g == 1.0f && std::fabs(s) <= 1.0f) continue;
            float v = s * g;
            if (enabled_) v = std::clamp(v * kFullScale, -32768.0f, 32767.0f) / kFullScale;
            s = v;
        }
    }
}

void MusoLimiter::process(float* x, std::size_t frames) noexcept {
    if (x == nullptr) return;
    // Switched off and already back at full volume: leave the sound exactly as it is.
    if (!enabled_ && gain_[0] == 1.0f && gain_[1] == 1.0f) {
        level_[0] = level_[1] = 0.0f;
        return;
    }
    const std::size_t frame = subFrame_ * kSubFrames;
    for (std::size_t at = 0; at < frames; at += frame) {
        const std::size_t n = std::min(frame, frames - at);
        processFrame(x + 2 * at, n, 0);
        processFrame(x + 2 * at, n, 1);
    }
}

} // namespace auralis
