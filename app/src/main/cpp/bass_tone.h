#pragma once

#include <array>
#include <cstddef>

namespace auralis {

/** One second-order section in transposed direct form II. Left and right share the numbers, not the memory. */
struct BassToneCoefficients {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
};

/**
 * Auralis Bass knob of the equalizer page, voiced like Muso's Bass Booster.
 *
 * Muso does not synthesize bass. Its slider is a one-sided amount, 0.0 to 1.0, that scales the gain of four
 * equalizer bands in step, and nothing above 250 Hz is touched. This stage does exactly that:
 *
 *      31 Hz  up to +5 dB      63 Hz  up to +12 dB
 *     125 Hz  up to +9 dB     250 Hz  up to +3 dB      (each band = amount * its maximum)
 *
 * Each band is a peaking filter. The bands are an octave apart, so each one is one octave wide. There is no
 * cut side: the knob starts at 0 and only adds bass. There is no virtual bass, no harmonics and no level-dependent
 * behaviour, and no subsonic guard (Muso has none). At amount 0, or when disabled, the audio passes bit for bit.
 *
 * Every band's own gain stays inside the +/-15 dB the equalizer kernel is verified for. Nothing limits the result.
 * Stages are minimum phase and add no delay. Call every method from the DSP thread.
 */
class BassTone {
public:
    static constexpr std::size_t kBandCount = 4;
    // The voicing: centre frequencies and the gain each band reaches when the amount is 1.0.
    static constexpr std::array<double, kBandCount> kBandHz{31.0, 63.0, 125.0, 250.0};
    static constexpr std::array<double, kBandCount> kBandMaxDb{5.0, 12.0, 9.0, 3.0};
    // One octave wide (Q = sqrt(2)), so neighbouring bands, an octave apart, blend into one smooth curve.
    static constexpr double kBandQ = 1.41421356237309505;
    // Muso clamps combined equalizer gain to this; each band here is already below it.
    static constexpr double kMaxBandDb = 15.0;

    void prepare(int sampleRate) noexcept;
    // amount: 0.0..1.0, the slider. Not finite counts as 0. enabled=false is the same as 0.
    void configure(bool enabled, double amount) noexcept;
    void process(float* interleavedStereo, std::size_t frames) noexcept;

    bool active() const noexcept { return anyActive_; }
    // The slider position being applied (0 when disabled).
    double amount() const noexcept { return amount_; }
    // The gain of one band right now, in dB.
    double bandGainDb(std::size_t band) const noexcept { return band < kBandCount ? bandDb_[band] : 0.0; }
    // Magnitude of the whole cascade at one frequency, in dB. 0 when the stage is not active.
    double responseDb(double frequencyHz) const noexcept;

private:
    struct Stage {
        BassToneCoefficients c{};
        double lz1 = 0.0, lz2 = 0.0, rz1 = 0.0, rz2 = 0.0;
        bool active = false;
    };

    void design() noexcept;

    double sampleRate_ = 48000.0;
    bool enabled_ = false;
    double requestedAmount_ = 0.0;
    double amount_ = 0.0;
    bool anyActive_ = false;
    std::array<double, kBandCount> bandDb_{};
    std::array<Stage, kBandCount> stages_{};
};

} // namespace auralis
