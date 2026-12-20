// The Bass knob of the equalizer page, voiced like Muso's Bass Booster. These checks state what that means:
// four EQ bands (31, 63, 125 and 250 Hz) whose gains scale together with one slider from 0 to 1, reaching
// +5, +12, +9 and +3 dB, nothing added above 250 Hz, no cut side at all, and an exact pass-through at zero.
#include "audio_engine.h"
#include "bass_tone.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

using namespace auralis;

namespace {

constexpr int kRate = 48000;
constexpr double kPi = 3.14159265358979323846;
int failures = 0;

void check(bool ok, const char* label, double value = 0.0) {
    std::printf("%s: %s (%.4f)\n", ok ? "PASS" : "FAIL", label, value);
    if (!ok) ++failures;
}

BassTone make(int rate, bool enabled, double amount) {
    BassTone t;
    t.prepare(rate);
    t.configure(enabled, amount);
    return t;
}

std::vector<float> sine(double hz, double amplitude, double seconds, int rate = kRate) {
    const std::size_t frames = static_cast<std::size_t>(seconds * rate);
    std::vector<float> x(frames * 2);
    for (std::size_t i = 0; i < frames; ++i) {
        const float v = static_cast<float>(amplitude * std::sin(2.0 * kPi * hz * static_cast<double>(i) / rate));
        x[2 * i] = v;
        x[2 * i + 1] = v;
    }
    return x;
}

void run(BassTone& t, std::vector<float>& x) {
    const std::size_t frames = x.size() / 2;
    for (std::size_t at = 0; at < frames; at += 1024)
        t.process(x.data() + 2 * at, std::min<std::size_t>(1024, frames - at));
}

double tailRms(const std::vector<float>& x, double seconds) {
    const std::size_t frames = x.size() / 2;
    const std::size_t n = static_cast<std::size_t>(seconds * kRate);
    double sum = 0.0;
    for (std::size_t i = frames - n; i < frames; ++i) sum += static_cast<double>(x[2 * i]) * x[2 * i];
    return std::sqrt(sum / static_cast<double>(n));
}

// What the stage really does to a steady tone, in dB.
double measuredDb(double hz, double amount) {
    BassTone t = make(kRate, true, amount);
    std::vector<float> x = sine(hz, 0.05, 3.0);
    const double before = tailRms(x, 1.0);
    run(t, x);
    return 20.0 * std::log10(tailRms(x, 1.0) / before);
}

bool identical(const std::vector<float>& a, const std::vector<float>& b) { return a == b; }

} // namespace

int main() {
    // Zero is zero: disabled, amount 0, a hair above 0, a negative amount and not-a-number all pass the audio bit for bit.
    {
        const std::vector<float> original = sine(60.0, 0.4, 0.5);
        std::vector<float> a = original, b = original, c = original, d = original, e = original;
        BassTone off = make(kRate, false, 1.0);
        BassTone zero = make(kRate, true, 0.0);
        BassTone hair = make(kRate, true, 0.0004);
        BassTone negative = make(kRate, true, -0.5);
        BassTone nan = make(kRate, true, std::nan(""));
        run(off, a); run(zero, b); run(hair, c); run(negative, d); run(nan, e);
        check(identical(a, original), "disabled: bit-exact pass-through");
        check(identical(b, original), "amount 0: bit-exact pass-through");
        check(identical(c, original), "a hair above 0: bit-exact pass-through");
        check(identical(d, original) && !negative.active(), "no negative side: a negative amount is held at 0");
        check(identical(e, original) && !nan.active(), "an amount that is not a number counts as 0");
    }

    // The recovered gains, exactly: each band is the slider times its own maximum.
    {
        const double expectFull[4] = {5.0, 12.0, 9.0, 3.0};
        const double expectHalf[4] = {2.5, 6.0, 4.5, 1.5};
        BassTone full = make(kRate, true, 1.0), half = make(kRate, true, 0.5);
        for (std::size_t i = 0; i < 4; ++i) {
            char label[96];
            std::snprintf(label, sizeof label, "%g Hz: full slider is +%g dB", BassTone::kBandHz[i], expectFull[i]);
            check(std::fabs(full.bandGainDb(i) - expectFull[i]) < 1.0e-9, label, full.bandGainDb(i));
            std::snprintf(label, sizeof label, "%g Hz: half slider is +%g dB", BassTone::kBandHz[i], expectHalf[i]);
            check(std::fabs(half.bandGainDb(i) - expectHalf[i]) < 1.0e-9, label, half.bandGainDb(i));
        }
        bool linear = true;
        for (double s = 0.0; s <= 1.0001; s += 0.05) {
            BassTone t = make(kRate, true, s);
            for (std::size_t i = 0; i < 4; ++i)
                if (std::fabs(t.bandGainDb(i) - s * expectFull[i]) > 1.0e-9 && s >= 0.001) linear = false;
        }
        check(linear, "every band scales linearly with the slider from 0 to 1");
        BassTone over = make(kRate, true, 7.0);
        check(std::fabs(over.amount() - 1.0) < 1.0e-12 && std::fabs(over.bandGainDb(1) - 12.0) < 1.0e-9,
              "a slider past 1 is held at 1", over.amount());
        check(BassTone::kBandHz[0] == 31.0 && BassTone::kBandHz[1] == 63.0 && BassTone::kBandHz[2] == 125.0 &&
              BassTone::kBandHz[3] == 250.0, "the four bands sit at 31, 63, 125 and 250 Hz");
    }

    // Only a boost, ever: at no amount does any frequency go below 0 dB.
    {
        double lowest = 1.0e9;
        for (double s = 0.0; s <= 1.0001; s += 0.05) {
            BassTone t = make(kRate, true, s);
            for (double f = 15.0; f <= 20000.0; f *= 1.03) lowest = std::min(lowest, t.responseDb(f));
        }
        check(lowest > -0.01, "no negative side: nothing is ever cut, at any slider position", lowest);
    }

    // The shape: strongest at 63 Hz, big at 125, moderate at 31, little at 250, nothing above.
    {
        BassTone t = make(kRate, true, 1.0);
        double best = -1.0e9, at = 0.0;
        for (double f = 15.0; f <= 400.0; f += 0.25) {
            const double r = t.responseDb(f);
            if (r > best) { best = r; at = f; }
        }
        check(at > 50.0 && at < 80.0, "the strongest boost is around 63 Hz", at);
        check(best > 12.0 && best < 15.5, "full boost peaks between 12 and 15.5 dB (12 dB band plus its neighbours)", best);
        check(t.responseDb(125.0) > 9.0 && t.responseDb(125.0) < 13.5, "significant reinforcement at 125 Hz", t.responseDb(125.0));
        check(t.responseDb(31.0) > 4.0 && t.responseDb(31.0) < 9.0, "moderate sub-bass reinforcement at 31 Hz", t.responseDb(31.0));
        check(t.responseDb(250.0) > 2.0 && t.responseDb(250.0) < 6.5, "reduced boost at 250 Hz", t.responseDb(250.0));
        check(t.responseDb(63.0) > t.responseDb(125.0) && t.responseDb(125.0) > t.responseDb(31.0) &&
              t.responseDb(31.0) > t.responseDb(250.0), "order of strength: 63, then 125, then 31, then 250 Hz");
        check(t.responseDb(1000.0) < 0.5, "vocals nearly untouched: 1 kHz under 0.5 dB", t.responseDb(1000.0));
        check(std::fabs(t.responseDb(4000.0)) < 0.05, "treble untouched: 4 kHz within 0.05 dB", t.responseDb(4000.0));
        check(std::fabs(t.responseDb(10000.0)) < 0.01, "treble untouched: 10 kHz within 0.01 dB", t.responseDb(10000.0));
        BassTone half = make(kRate, true, 0.5);
        check(half.responseDb(63.0) > 5.5 && half.responseDb(63.0) < 8.0, "half slider: about half the boost at 63 Hz", half.responseDb(63.0));
    }

    // What the audio really gets is what the design says, on a real signal.
    {
        struct Case { double hz; double amount; };
        const Case cases[] = {{31, 1.0}, {63, 1.0}, {125, 1.0}, {250, 1.0}, {1000, 1.0}, {63, 0.5}, {125, 0.25}};
        for (const Case& c : cases) {
            BassTone t = make(kRate, true, c.amount);
            const double measured = measuredDb(c.hz, c.amount);
            char label[96];
            std::snprintf(label, sizeof label, "%g Hz at slider %.2f: processing matches the design within 0.15 dB", c.hz, c.amount);
            check(std::fabs(measured - t.responseDb(c.hz)) < 0.15, label, measured - t.responseDb(c.hz));
        }
    }

    // Stable and finite at every slider position and sample rate.
    {
        bool allStable = true;
        double worstTail = 0.0;
        for (const int rate : {22050, 44100, 48000, 96000}) {
            for (double s = 0.0; s <= 1.0001; s += 0.05) {
                BassTone t = make(rate, true, s);
                std::vector<float> x(static_cast<std::size_t>(rate) * 2, 0.0f);
                x[0] = 1.0f; x[1] = 1.0f;
                run(t, x);
                double tail = 0.0;
                for (std::size_t i = x.size() / 2 + x.size() / 4; i < x.size(); ++i) {
                    if (!std::isfinite(x[i])) allStable = false;
                    tail = std::max(tail, static_cast<double>(std::fabs(x[i])));
                }
                worstTail = std::max(worstTail, tail);
            }
        }
        check(allStable && worstTail < 1.0e-5, "every slider position is stable at 22, 44.1, 48 and 96 kHz", worstTail);
    }

    // Turning the knob while music plays does not click.
    {
        BassTone t = make(kRate, true, 0.0);
        std::vector<float> x = sine(63.0, 0.1, 3.0);
        double maxStep = 0.0;
        float previous = 0.0f;
        double s = 0.0;
        for (std::size_t at = 0; at < x.size() / 2; at += 256) {
            s = std::min(1.0, s + 0.02);
            t.configure(true, s);
            const std::size_t n = std::min<std::size_t>(256, x.size() / 2 - at);
            t.process(x.data() + 2 * at, n);
            for (std::size_t i = 0; i < n; ++i) {
                const float v = x[2 * (at + i)];
                if (at + i > 0) maxStep = std::max(maxStep, static_cast<double>(std::fabs(v - previous)));
                previous = v;
            }
        }
        // A clean 63 Hz sine at the loudest this can get (0.1 x 5.5) moves at most about 0.01 per sample.
        check(maxStep < 0.03, "sweeping the knob from 0 to full while a tone plays has no click", maxStep);
        check(std::isfinite(previous), "and the output stays finite");
    }

    // Inside the engine: the knob really is in the signal path, and it works the same through the command queue.
    {
        const double expected = make(kRate, true, 1.0).responseDb(63.0);
        AuralisDsp plain(kRate), loud(kRate);
        loud.setBassTone(true, 1.0);
        std::vector<float> a = sine(63.0, 0.05, 3.0), b = a;
        for (std::size_t at = 0; at < a.size() / 2; at += 1024) {
            const std::size_t n = std::min<std::size_t>(1024, a.size() / 2 - at);
            plain.process(a.data() + 2 * at, n);
            loud.process(b.data() + 2 * at, n);
        }
        const double gain = 20.0 * std::log10(tailRms(b, 1.0) / tailRms(a, 1.0));
        check(std::fabs(gain - expected) < 0.4, "in the engine, full slider lifts 63 Hz as designed", gain);
    }
    {
        const double expected = make(kRate, true, 1.0).responseDb(63.0);
        AudioPipeline plain(kRate), loud(kRate);
        loud.setBassTone(true, 1.0);
        std::vector<float> in = sine(63.0, 0.05, 3.0);
        std::vector<float> outPlain, outLoud;
        std::vector<float> chunk(1024 * 2);
        for (std::size_t at = 0; at < in.size() / 2; at += 1024) {
            const std::size_t n = std::min<std::size_t>(1024, in.size() / 2 - at);
            for (AudioPipeline* p : {&plain, &loud}) {
                p->enqueueInput(in.data() + 2 * at, n);
                p->processOne();
                const std::size_t got = p->dequeueOutput(chunk.data(), 1024);
                std::vector<float>& dst = (p == &plain) ? outPlain : outLoud;
                dst.insert(dst.end(), chunk.begin(), chunk.begin() + static_cast<std::ptrdiff_t>(got * 2));
            }
        }
        const double gain = 20.0 * std::log10(tailRms(outLoud, 1.0) / tailRms(outPlain, 1.0));
        check(outLoud.size() == in.size() && std::fabs(gain - expected) < 0.4,
              "through the command queue, full slider lifts 63 Hz as designed", gain);
    }

    // The bass control only boosts, so volume match never turns the music down because of it.
    {
        AuralisDsp boost(kRate), negative(kRate);
        boost.setEqVolumeMatch(true); boost.setBassTone(true, 1.0);
        negative.setEqVolumeMatch(true); negative.setBassTone(true, -1.0);
        std::vector<float> a = sine(100.0, 0.1, 0.1), b = a;
        boost.process(a.data(), a.size() / 2);
        negative.process(b.data(), b.size() / 2);
        check(boost.eqMatchGainDb() == 0.0, "a bass boost is never turned down by volume match", boost.eqMatchGainDb());
        check(negative.eqMatchGainDb() == 0.0, "a negative knob value asks for no make-up gain", negative.eqMatchGainDb());
    }

    if (failures != 0) {
        std::printf("%d bass tone check(s) failed\n", failures);
        return 1;
    }
    std::printf("all bass tone checks passed\n");
    return 0;
}
