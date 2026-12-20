#pragma once

#include <array>
#include <cstddef>

namespace auralis {

/** One second-order section in transposed direct form II. Left and right share the numbers, not the memory. */
struct BassToneCoefficients {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
};

/**
 * Auralis bass tone control: the Bass knob of the equalizer page.
 *
 * It is a plain filter cascade, with no virtual bass, no harmonics and no level-dependent behaviour. What makes
 * the low end thick comes from where the filters sit, not from an effect laid on top:
 *
 *  - Boost (gain above 0 dB) is four stages. A subsonic guard (second-order high-pass, 14 to 24 Hz) keeps the
 *    inaudible rumble out of the boost, because a plain shelf lifts everything down to 0 Hz and that rumble
 *    only eats headroom, moves the cone and blurs the kick. A broad low shelf (110 Hz) gives the body. A wide
 *    bell at 52 Hz (Q 0.9) gives the depth: wide enough that the note is a thud and not a hum, and with its
 *    own gain pulling its poles towards the unit circle as the boost grows, so the thud lengthens by itself
 *    the more you turn it up. A bell at 140 Hz adds weight, so a kick or an 808 is thick and not only deep.
 *  - The three boosting stages take 0.48, 0.52 and 0.26 of the setting. Those shares are chosen so that the whole
 *    curve peaks at exactly the setting: 15 dB, at about 52 Hz, when the knob is full.
 *  - Cut (gain below 0 dB) is the conventional bass control: one low shelf at 110 Hz.
 *  - At 0 dB, or when disabled, the stage does nothing and the audio passes bit for bit.
 *
 * Nothing limits the result. At full boost loud music can clip; that is expected and wanted.
 * Stages are minimum phase, so the boost adds no pre-ringing and no delay. Call every method from the DSP thread.
 */
class BassTone {
public:
    // The most the setting can lift or cut the low end, in dB. Equals the peak of the full-boost curve.
    static constexpr double kMaxDb = 15.0;

    // The voicing. Public so the checks can state the design rather than repeat numbers.
    static constexpr double kSubsonicLowHz = 14.0;   // high-pass corner at the smallest boost
    static constexpr double kSubsonicSpanHz = 10.0;  // and how much higher it moves by full boost
    static constexpr double kBodyHz = 110.0;
    static constexpr double kBodyQ = 0.7;
    static constexpr double kBodyShare = 0.48;
    static constexpr double kThudHz = 52.0;
    static constexpr double kThudQ = 0.9;
    static constexpr double kThudShare = 0.52;
    static constexpr double kWeightHz = 140.0;
    static constexpr double kWeightQ = 1.0;
    static constexpr double kWeightShare = 0.26;

    void prepare(int sampleRate) noexcept;
    // gainDb: -15..+15. Not finite counts as 0. enabled=false is the same as 0 dB.
    void configure(bool enabled, double gainDb) noexcept;
    void process(float* interleavedStereo, std::size_t frames) noexcept;

    bool active() const noexcept { return anyActive_; }
    // The gain being applied (0 when disabled), in dB.
    double gainDb() const noexcept { return gainDb_; }
    // Magnitude of the whole cascade at one frequency, in dB. 0 when the stage is not active.
    double responseDb(double frequencyHz) const noexcept;

private:
    enum Slot : std::size_t { kSubsonic = 0, kBody = 1, kThud = 2, kWeight = 3, kStageCount = 4 };

    struct Stage {
        BassToneCoefficients c{};
        double lz1 = 0.0, lz2 = 0.0, rz1 = 0.0, rz2 = 0.0;
        bool active = false;
    };

    void design() noexcept;

    double sampleRate_ = 48000.0;
    bool enabled_ = false;
    double requestedDb_ = 0.0;
    double gainDb_ = 0.0;
    bool anyActive_ = false;
    std::array<Stage, kStageCount> stages_{};
};

} // namespace auralis
