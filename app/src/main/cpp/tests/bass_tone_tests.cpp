// The Bass knob of the equalizer page. These checks state what the voicing is for: a thick, deep, slow thud
// that comes from the filters themselves, a peak at exactly the setting, no rumble wasted below the audible
// bass, a note that does not ring on like a hum, and an exact pass-through when the knob is at zero.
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

BassTone make(int rate, bool enabled, double db) {
    BassTone t;
    t.prepare(rate);
    t.configure(enabled, db);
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
double measuredDb(double hz, bool enabled, double db) {
    BassTone t = make(kRate, enabled, db);
    std::vector<float> x = sine(hz, 0.05, 3.0);
    const double before = tailRms(x, 1.0);
    run(t, x);
    return 20.0 * std::log10(tailRms(x, 1.0) / before);
}

double peakDb(const BassTone& t, double from = 20.0, double to = 300.0, double* at = nullptr) {
    double best = -1.0e9;
    for (double f = from; f <= to; f += 0.25) {
        const double r = t.responseDb(f);
        if (r > best) { best = r; if (at) *at = f; }
    }
    return best;
}

bool identical(const std::vector<float>& a, const std::vector<float>& b) { return a == b; }

} // namespace

int main() {
    // Zero is zero: disabled, 0 dB and a hair above 0 dB all pass the audio bit for bit.
    {
        const std::vector<float> original = sine(60.0, 0.4, 0.5);
        std::vector<float> a = original, b = original, c = original, d = original;
        BassTone off = make(kRate, false, 12.0);
        BassTone zero = make(kRate, true, 0.0);
        BassTone hair = make(kRate, true, 0.01);
        BassTone nan = make(kRate, true, std::nan(""));
        run(off, a); run(zero, b); run(hair, c); run(nan, d);
        check(identical(a, original), "disabled: bit-exact pass-through");
        check(identical(b, original), "0 dB: bit-exact pass-through");
        check(identical(c, original), "a hair above 0 dB: bit-exact pass-through");
        check(identical(d, original) && !nan.active(), "a setting that is not a number counts as 0 dB");
    }

    // The curve peaks at exactly the setting, and a full knob is 15 dB.
    {
        for (const double g : {3.0, 7.5, 11.0, 15.0}) {
            BassTone t = make(kRate, true, g);
            double at = 0.0;
            const double pk = peakDb(t, 20.0, 300.0, &at);
            char label[96];
            std::snprintf(label, sizeof label, "boost %.1f dB peaks within 0.2 dB of the setting", g);
            check(std::fabs(pk - g) < 0.2, label, pk);
            check(at > 45.0 && at < 62.0, "and the peak sits in the thud region (45 to 62 Hz)", at);
        }
        BassTone over = make(kRate, true, 40.0);
        check(std::fabs(over.gainDb() - 15.0) < 1.0e-9, "a setting past 15 dB is held at 15 dB", over.gainDb());
        BassTone under = make(kRate, true, -40.0);
        check(std::fabs(under.gainDb() + 15.0) < 1.0e-9, "a cut past 15 dB is held at 15 dB", under.gainDb());
    }

    // The shape of full boost: deep, thick, then out of the way.
    {
        BassTone t = make(kRate, true, 15.0);
        check(t.responseDb(45.0) > 13.5, "deep: 45 Hz is lifted by more than 13.5 dB", t.responseDb(45.0));
        check(t.responseDb(100.0) > 9.0, "thick: 100 Hz is still lifted by more than 9 dB", t.responseDb(100.0));
        check(t.responseDb(150.0) > 5.5 && t.responseDb(150.0) < 8.5, "weight: 150 Hz carries 5.5 to 8.5 dB", t.responseDb(150.0));
        check(t.responseDb(250.0) < 3.5, "clear of the low mids: 250 Hz gets less than 3.5 dB", t.responseDb(250.0));
        check(std::fabs(t.responseDb(1000.0)) < 0.3, "vocals untouched: 1 kHz within 0.3 dB", t.responseDb(1000.0));
        check(std::fabs(t.responseDb(10000.0)) < 0.1, "treble untouched: 10 kHz within 0.1 dB", t.responseDb(10000.0));
        check(t.responseDb(10.0) < -3.0, "no rumble: 10 Hz is not lifted, it is cut", t.responseDb(10.0));
        check(t.responseDb(30.0) < t.responseDb(52.0) - 3.0, "headroom goes to audible bass: 30 Hz gets 3 dB less than 52 Hz",
              t.responseDb(30.0) - t.responseDb(52.0));
        // Every stage stays inside the +/-15 dB the equalizer kernel is verified for.
        check(BassTone::kBodyShare <= 1.0 && BassTone::kThudShare <= 1.0 && BassTone::kWeightShare <= 1.0,
              "each stage takes no more than the whole setting");
    }

    // The conventional cut: one low shelf, nothing else touched.
    {
        BassTone t = make(kRate, true, -15.0);
        check(t.responseDb(30.0) < -13.0, "full cut: 30 Hz is down by more than 13 dB", t.responseDb(30.0));
        check(std::fabs(t.responseDb(1000.0)) < 0.3, "full cut: 1 kHz within 0.3 dB", t.responseDb(1000.0));
        check(std::fabs(t.responseDb(52.0) - (-15.0)) < 3.0, "cut stays a shelf, not a hole around 52 Hz", t.responseDb(52.0));
        double worst = 0.0;
        for (double f = 20.0; f <= 400.0; f += 1.0) worst = std::max(worst, t.responseDb(f));
        check(worst <= 0.01, "a cut never lifts anything", worst);
    }

    // What the audio really gets is what the design says, on a real signal.
    {
        struct Case { double hz; bool on; double db; };
        const Case cases[] = {{30, true, 15}, {52, true, 15}, {100, true, 15}, {1000, true, 15}, {40, true, -9}, {200, true, -9},
                              {52, true, 7}};
        for (const Case& c : cases) {
            BassTone t = make(kRate, c.on, c.db);
            const double measured = measuredDb(c.hz, c.on, c.db);
            char label[96];
            std::snprintf(label, sizeof label, "%g Hz at %+g dB: processing matches the design within 0.15 dB", c.hz, c.db);
            check(std::fabs(measured - t.responseDb(c.hz)) < 0.15, label, measured - t.responseDb(c.hz));
        }
    }

    // The thud. A short 52 Hz burst, the way a kick lands: it grows a lot, it is held a little longer, and it dies away.
    // It must not ring on like a hum (that is what a narrow, resonant bell does).
    {
        const std::size_t total = 24000;
        std::vector<float> dry(total * 2, 0.0f);
        const std::size_t start = 1000, len = static_cast<std::size_t>(0.030 * kRate);
        for (std::size_t i = 0; i < len; ++i) {
            const double w = 0.5 - 0.5 * std::cos(2.0 * kPi * static_cast<double>(i) / static_cast<double>(len - 1));
            const float v = static_cast<float>(0.2 * w * std::sin(2.0 * kPi * 52.0 * static_cast<double>(i) / kRate));
            dry[2 * (start + i)] = v;
            dry[2 * (start + i) + 1] = v;
        }
        std::vector<float> wet = dry;
        BassTone t = make(kRate, true, 15.0);
        run(t, wet);
        double drySum = 0.0, wetSum = 0.0;
        float peakDry = 0.0f, peakWet = 0.0f;
        std::size_t peakAt = 0;
        for (std::size_t i = 0; i < total; ++i) {
            drySum += static_cast<double>(dry[2 * i]) * dry[2 * i];
            wetSum += static_cast<double>(wet[2 * i]) * wet[2 * i];
            peakDry = std::max(peakDry, std::fabs(dry[2 * i]));
            if (std::fabs(wet[2 * i]) > peakWet) { peakWet = std::fabs(wet[2 * i]); peakAt = i; }
        }
        const double thr = peakWet * std::pow(10.0, -30.0 / 20.0);
        std::size_t last = peakAt;
        for (std::size_t i = peakAt; i < total; ++i) if (std::fabs(wet[2 * i]) >= thr) last = i;
        const double fallMs = 1000.0 * static_cast<double>(last - peakAt) / kRate;
        float lateMax = 0.0f;
        for (std::size_t i = start + len + static_cast<std::size_t>(0.25 * kRate); i < total; ++i)
            lateMax = std::max(lateMax, std::fabs(wet[2 * i]));
        check(peakWet / peakDry > 3.3, "thud: the hit lands more than 3.3 times as hard", peakWet / peakDry);
        check(10.0 * std::log10(wetSum / drySum) > 11.0, "thud: more than 11 dB of energy in the hit", 10.0 * std::log10(wetSum / drySum));
        check(fallMs > 20.0 && fallMs < 80.0, "thud: held for 20 to 80 ms after its peak, then gone", fallMs);
        check(lateMax < peakWet * 1.0e-3f, "no hum: a quarter second later it has died to under 0.1 percent", lateMax / peakWet);
    }

    // Stable and finite at every setting and sample rate.
    {
        bool allStable = true;
        double worstTail = 0.0;
        for (const int rate : {22050, 44100, 48000, 96000}) {
            for (double g = -15.0; g <= 15.0; g += 0.5) {
                BassTone t = make(rate, true, g);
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
        check(allStable && worstTail < 1.0e-5, "every setting from -15 to +15 dB is stable at 22, 44.1, 48 and 96 kHz", worstTail);
    }

    // Turning the knob while music plays does not click.
    {
        BassTone t = make(kRate, true, 0.0);
        std::vector<float> x = sine(52.0, 0.1, 3.0);
        double maxStep = 0.0;
        float previous = 0.0f;
        double g = 0.0;
        for (std::size_t at = 0; at < x.size() / 2; at += 256) {
            g = std::min(15.0, g + 0.25);
            t.configure(true, g);
            const std::size_t n = std::min<std::size_t>(256, x.size() / 2 - at);
            t.process(x.data() + 2 * at, n);
            for (std::size_t i = 0; i < n; ++i) {
                const float v = x[2 * (at + i)];
                if (at + i > 0) maxStep = std::max(maxStep, static_cast<double>(std::fabs(v - previous)));
                previous = v;
            }
        }
        // A clean 52 Hz sine at the loudest this can get (0.1 x 5.6) moves at most about 0.01 per sample.
        check(maxStep < 0.03, "sweeping the knob from 0 to full while a tone plays has no click", maxStep);
        check(std::isfinite(previous), "and the output stays finite");
    }

    // Inside the engine: the knob really is in the signal path, and it works the same through the command queue.
    {
        AuralisDsp plain(kRate), loud(kRate);
        loud.setBassTone(true, 15.0);
        std::vector<float> a = sine(52.0, 0.05, 3.0), b = a;
        for (std::size_t at = 0; at < a.size() / 2; at += 1024) {
            const std::size_t n = std::min<std::size_t>(1024, a.size() / 2 - at);
            plain.process(a.data() + 2 * at, n);
            loud.process(b.data() + 2 * at, n);
        }
        const double gain = 20.0 * std::log10(tailRms(b, 1.0) / tailRms(a, 1.0));
        check(gain > 14.6 && gain < 15.4, "in the engine, full boost lifts 52 Hz by 15 dB", gain);
    }
    {
        AudioPipeline plain(kRate), loud(kRate);
        loud.setBassTone(true, 15.0);
        std::vector<float> in = sine(52.0, 0.05, 3.0);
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
        check(outLoud.size() == in.size() && gain > 14.6 && gain < 15.4, "through the command queue, full boost lifts 52 Hz by 15 dB", gain);
    }

    // The bass control is part of the equalizer curve: volume match makes up a cut, and leaves a boost as drawn.
    {
        AuralisDsp cut(kRate), boost(kRate);
        cut.setEqVolumeMatch(true); cut.setBassTone(true, -9.0);
        boost.setEqVolumeMatch(true); boost.setBassTone(true, 15.0);
        std::vector<float> a = sine(100.0, 0.1, 0.1), b = a;
        cut.process(a.data(), a.size() / 2);
        boost.process(b.data(), b.size() / 2);
        check(cut.eqMatchGainDb() > 0.3, "a bass cut is made up by volume match", cut.eqMatchGainDb());
        check(boost.eqMatchGainDb() == 0.0, "a bass boost is never turned down by volume match", boost.eqMatchGainDb());
    }

    if (failures != 0) {
        std::printf("%d bass tone check(s) failed\n", failures);
        return 1;
    }
    std::printf("all bass tone checks passed\n");
    return 0;
}
