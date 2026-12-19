#pragma once

#include <array>
#include <cstddef>

namespace auralis {

/**
 * Auralis Virtual Bass: Smart Virtual Bass Synthesis (SVBS) after Hoffmann and Kostek, Journal of the
 * Audio Engineering Society 63(12), 980-989 (2015), DOI 10.17743/jaes.2015.0087.
 *
 * Instead of lifting the low notes (which small drivers and earphones cannot reproduce, and which only
 * eats headroom), the stage rebuilds them as harmonics the ear can hear. The brain hears the pitch of a
 * bass note from its overtones even when the note itself is missing (the "missing fundamental"), so the
 * bass is felt on a phone speaker as well as on a good pair of headphones.
 *
 * The three paths of the paper's design:
 *  - Bass modification: band-pass -> nonlinear device (NLD) -> band-pass -> amplifier.
 *    The NLD is the paper's Exp1 function, y = sign(x) (1 - e^-|x|) / (1 - e^-1): odd-symmetric, so it
 *    makes odd harmonics only (3f, 5f, 7f), which decay smoothly. The input is divided by its own
 *    envelope before the NLD, so the harmonic mix is the same for quiet and loud notes, and the amplifier
 *    scales the result back with that same envelope (the "reference level" the controller supplies).
 *    The NLD's own copy of the fundamental is subtracted, so what leaves it is harmonics only and the
 *    original bass is neither lifted nor partly cancelled where the two band-passes meet.
 *  - Original: the untouched stereo signal, delayed by the group delay of the bass path so the harmonics
 *    land on the beat they belong to instead of after it.
 *  - Combiner: the harmonics, identical in both channels so the bass stays in the centre, are added to the
 *    delayed original.
 *
 * Fixed Rock setting: the paper's genre recogniser and fuzzy controller choose a different strength per
 * genre, and listeners preferred the Maximum enhancement (Rock) most. Auralis uses that one setting for all
 * music, so the genre classifier is not built. amount = 1 is that Rock Maximum.
 *
 * Disabled, the stage is bit-exact pass-through and uses no CPU. Enabling, disabling and changing the amount
 * are smoothed, so there are no clicks. Processing is sample by sample, so the result does not depend on
 * the block size. Call all methods from the DSP thread.
 */
class VirtualBass {
public:
    // Capacity of the delay line for the original path, in frames (a power of two).
    static constexpr int kRingFrames = 2048;

    void prepare(int sampleRate) noexcept;
    // amount: 0..1 strength of the synthesized harmonics. 1.0 is the Rock "Maximum" setting.
    void configure(bool enabled, double amount) noexcept;
    void process(float* interleavedStereo, std::size_t frames) noexcept;

    bool enabled() const noexcept { return enabled_; }
    // Frames by which the original is delayed while the stage is active (for tests and diagnostics).
    int latencyFrames() const noexcept { return delayFrames_; }

private:
    struct Biquad {
        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
        double z1 = 0.0, z2 = 0.0;
        double process(double x) noexcept {
            const double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
        void reset() noexcept { z1 = 0.0; z2 = 0.0; }
        void lowPass(double sampleRate, double hz, double q) noexcept;
        void highPass(double sampleRate, double hz, double q) noexcept;
        // Group delay of this section at one frequency, in samples.
        double delaySamples(double sampleRate, double hz) const noexcept;
    };

    // Fourth-order Butterworth: two sections (the paper recommends third or fourth order IIR filters).
    struct Filter4 {
        Biquad first{};
        Biquad second{};
        double process(double x) noexcept { return second.process(first.process(x)); }
        void reset() noexcept { first.reset(); second.reset(); }
        void lowPass(double sampleRate, double hz) noexcept;
        void highPass(double sampleRate, double hz) noexcept;
        double delaySamples(double sampleRate, double hz) const noexcept {
            return first.delaySamples(sampleRate, hz) + second.delaySamples(sampleRate, hz);
        }
    };

    void resetState() noexcept;

    double sampleRate_ = 48000.0;
    bool enabled_ = false;
    bool running_ = false;
    double amountTarget_ = 0.0;
    double amount_ = 0.0;
    double mix_ = 0.0;
    double env_ = 0.0;
    int delayFrames_ = 1;
    // Gain of the NLD at the fundamental for a unit-level sine, so it can be taken out and only harmonics remain.
    double fundamentalGain_ = 0.0;

    double smoothCoeff_ = 0.0;
    double attackCoeff_ = 0.0;
    double releaseCoeff_ = 0.0;

    Filter4 analysisHigh_{};
    Filter4 analysisLow_{};
    Filter4 synthesisHigh_{};
    Filter4 synthesisLow_{};

    std::array<float, 2 * kRingFrames> ring_{};
    std::size_t writeIndex_ = 0;
};

} // namespace auralis
