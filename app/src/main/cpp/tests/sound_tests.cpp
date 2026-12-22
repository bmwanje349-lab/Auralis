// Listener-facing guarantees: the equalizer never turns music down, bass boost and stereo widening
// are unaffected by it, and the room effect is safe.
#include "audio_engine.h"
#include "bass_boost.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

using namespace auralis;

namespace {
constexpr int kRate = 48000;
int failures = 0;
void check(bool ok, const char* label, double value = 0.0) {
    std::printf("%s: %s (%.4f)\n", ok ? "PASS" : "FAIL", label, value);
    if (!ok) ++failures;
}

// A loud, dense, music-like signal: tones spread across the spectrum, peaking near full scale.
std::vector<float> music(double peak, double seconds = 3.0) {
    const double hz[] = {55, 90, 150, 260, 420, 700, 1100, 1800, 2900, 4600, 7300, 11000};
    const double amp[] = {1.0, 0.9, 0.7, 0.6, 0.55, 0.5, 0.4, 0.35, 0.28, 0.22, 0.17, 0.12};
    const std::size_t frames = static_cast<std::size_t>(seconds * kRate);
    std::vector<float> x(frames * 2);
    double top = 0.0;
    std::vector<double> mono(frames);
    for (std::size_t i = 0; i < frames; ++i) {
        double v = 0.0;
        for (int k = 0; k < 12; ++k) v += amp[k] * std::sin(2.0 * 3.14159265358979 * hz[k] * i / kRate + k * 1.7);
        mono[i] = v;
        top = std::max(top, std::fabs(v));
    }
    for (std::size_t i = 0; i < frames; ++i) {
        x[2 * i] = static_cast<float>(mono[i] / top * peak);
        x[2 * i + 1] = static_cast<float>(mono[i] / top * peak * 0.8);
    }
    return x;
}

void run(AuralisDsp& dsp, std::vector<float>& x) {
    for (std::size_t at = 0; at < x.size() / 2; at += 1024)
        dsp.process(x.data() + 2 * at, std::min<std::size_t>(1024, x.size() / 2 - at));
}

double rms(const std::vector<float>& x) {
    double sum = 0.0;
    for (std::size_t i = x.size() / 2; i < x.size(); ++i) sum += static_cast<double>(x[i]) * x[i];
    return std::sqrt(sum / (x.size() / 2));
}

void setCurve(AuralisDsp& dsp, const float* gains) {
    const int freq[10] = {32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    for (int i = 0; i < 10; ++i) {
        const int type = i == 0 ? 4 : (i == 9 ? 5 : 3);
        dsp.setEqBand(i, true, type, freq[i], (i == 0 || i == 9) ? 0.7 : 1.3, gains[i], 0);
    }
}

double loudness(const float* gains, double peak) {
    AuralisDsp dsp(kRate);
    dsp.setEqVolumeMatch(true);
    if (gains) setCurve(dsp, gains);
    auto x = music(peak);
    run(dsp, x);
    return rms(x);
}
}  // namespace

int main() {
    const float curves[][10] = {
        {6, 5, 4, 2, 0, 0, 0, 0, 0, 0},       {0, 0, 0, 0, 0, 1, 2, 4, 5, 6},
        {-2, -2, -1, 1, 3, 4, 3, 1, 0, -1},   {5, 4, 3, 1, -1, -1, 1, 3, 4, 5},
        {-1, 1, 3, 4, 3, 0, -1, -1, 1, 2},    {6, 5, 2, 3, -1, -1, 1, -1, 2, 3},
        {5, 4, 1, 0, -2, 2, 1, 2, 4, 5},      {3, 2, 1, 2, -2, -2, 0, 1, 2, 3},
        {3, 2, 1, 0, -1, -1, 0, 1, 2, 3},     {5, 3, 0, 0, -1, 0, 0, 1, 3, 5},
        {-6, -6, -6, -6, -6, -6, -6, -6, -6, -6}, {0, 0, -8, -8, -8, -8, -8, 0, 0, 0},
    };
    // Quiet-to-moderate material (headroom available) and a hot modern master.
    for (double peak : {0.3, 0.7, 0.98}) {
        const double flat = loudness(nullptr, peak);
        double worst = 100.0;
        for (const auto& curve : curves) worst = std::min(worst, 20.0 * std::log10(loudness(curve, peak) / flat));
        std::printf("peak %.2f: quietest curve relative to flat = %+.2f dB\n", peak, worst);
        check(worst > (peak < 0.9 ? -0.8 : -1.6), "no equalizer curve makes the music noticeably quieter", worst);
    }
    {
        AuralisDsp dsp(kRate);
        dsp.setEqVolumeMatch(true);
        const float up[10] = {6, 6, 6, 6, 6, 6, 6, 6, 6, 6};
        setCurve(dsp, up);
        auto x = music(0.2);
        run(dsp, x);
        check(dsp.eqMatchGainDb() == 0.0, "a boosting curve is never turned down or up by volume match", dsp.eqMatchGainDb());
        auto ref = music(0.2);
        check(20.0 * std::log10(rms(x) / rms(ref)) > 3.0, "a boosting curve is audibly louder", 20.0 * std::log10(rms(x) / rms(ref)));
    }
    {
        // Disabled equalizer bands must leave bass boost + widening bit-exact.
        AuralisDsp a(kRate), b(kRate);
        for (AuralisDsp* d : {&a, &b}) { d->setBassBoost(true, 0.65); d->setStereoWide(true, 60.0); }
        b.setEqVolumeMatch(true);
        for (int i = 0; i < 10; ++i) b.setEqBand(i, false, 3, 1000, 1.0, 6.0, 0);
        auto x = music(0.8), y = music(0.8);
        run(a, x);
        run(b, y);
        check(x == y, "bass boost and widener are untouched when the equalizer is off");
    }
    {
        // PROTECTED: Bass Boost must hear exactly what it heard before the redesign, i.e. the
        // signal AFTER the equalizer (original chain: preamp -> EQ -> Bass Boost -> ...). Its
        // voicing is non-linear, so running it before the EQ would change how it sounds.
        // Reference = the equalizer stage alone, then a standalone BassBoost on its output.
        const float mixed[10] = {5, 4, 2, 0, -3, -2, 1, 3, 4, 5};
        const float cuts[10] = {-6, -6, -4, -2, 0, 0, -2, -4, -6, -6};
        for (int scenario = 0; scenario < 2; ++scenario) {
            const float* curve = scenario == 0 ? mixed : cuts;
            const bool match = scenario == 1;
            AuralisDsp eqOnly(kRate), live(kRate);
            setCurve(eqOnly, curve);
            setCurve(live, curve);
            live.setBassBoost(true, 0.65);
            live.setEqVolumeMatch(match);
            auto expected = music(0.35), actual = expected;
            run(eqOnly, expected);
            BassBoost bass;
            bass.prepare(kRate);
            bass.configure(true, 0.65);
            for (std::size_t at = 0; at < expected.size() / 2; at += 1024)
                bass.process(expected.data() + 2 * at, std::min<std::size_t>(1024, expected.size() / 2 - at));
            run(live, actual);
            if (match) {
                const double g = std::pow(10.0, live.eqMatchGainDb() / 20.0);
                for (float& v : expected) v = static_cast<float>(v * g);
            }
            double worst = 0.0;
            for (std::size_t i = 0; i < actual.size(); ++i)
                worst = std::max(worst, static_cast<double>(std::fabs(actual[i] - expected[i])));
            check(worst < 1.0e-5, scenario == 0 ? "bass boost hears the equalized signal (original order, EQ on)"
                                                 : "bass boost order holds with volume match (match gain after it)",
                  worst);
        }
    }
    {
        AuralisDsp dsp(kRate);
        auto x = music(0.5), original = x;
        dsp.setReverbEnabled(false);
        run(dsp, x);
        check(x == original, "room effect off is bit-exact");
        dsp.setReverbParameter(0, 1.0);
        dsp.setReverbParameter(2, 1.0);
        dsp.setReverbEnabled(true);
        double top = 0.0;
        bool finite = true;
        for (int round = 0; round < 8; ++round) {
            auto y = music(0.9);
            run(dsp, y);
            for (float v : y) { finite = finite && std::isfinite(v); top = std::max(top, static_cast<double>(std::fabs(v))); }
        }
        check(finite && top < 4.0, "room effect stays stable at maximum", top);
        std::vector<float> silence(kRate, 0.0f);
        run(dsp, silence);
        double tail = 0.0;
        for (std::size_t i = 0; i < 4000; ++i) tail = std::max(tail, static_cast<double>(std::fabs(silence[i])));
        check(tail > 1.0e-3, "room effect leaves an audible tail", tail);
        dsp.setReverbEnabled(false);
        std::vector<float> drain(kRate * 2, 0.0f);
        run(dsp, drain);
        check(std::fabs(drain.back()) == 0.0f, "room effect fades fully out when switched off");
    }
    {
        // No output limiter: a boost comes out exactly as big as its gain says, peaks past full scale included, and
        // nothing is held back, so the stream keeps its length without a tail.
        const double boosts[] = {9.0, 15.0};
        for (double boost : boosts) {
            AudioPipeline pipeline(kRate);
            pipeline.setVolumeBoostDb(boost);
            const std::size_t total = kRate / 2;
            std::vector<float> in(2 * 1024), got(2 * 1024);
            std::vector<float> all;
            const auto take = [&]() { for (std::size_t n; (n = pipeline.dequeueOutput(got.data(), 1024)) > 0;) all.insert(all.end(), got.begin(), got.begin() + 2 * n); };
            for (std::size_t at = 0; at < total; at += 1024) {
                const std::size_t n = std::min<std::size_t>(1024, total - at);
                for (std::size_t i = 0; i < n; ++i) { in[2 * i] = 0.5f; in[2 * i + 1] = -0.5f; }
                pipeline.enqueueInput(in.data(), n);
                pipeline.processOne();
                take();
            }
            check(pipeline.flushTail() == 0, "nothing is held back at the end of a stream");
            take();
            const double expected = 0.5 * std::pow(10.0, boost / 20.0);
            const double settled = all[2 * (total - 2000)];
            check(all.size() / 2 == total, "the boosted stream keeps its length", static_cast<double>(all.size() / 2));
            check(std::fabs(settled - expected) < 0.002, boost == 9.0 ? "a 9 dB boost is exactly 9 dB" : "a 15 dB boost is exactly 15 dB", settled);
            if (boost == 15.0) check(settled > 1.0, "peaks past full scale are passed on, not limited", settled);
        }
    }
    {
        // The most boost there is: asking for more than 15 dB gives 15 dB.
        AudioPipeline pipeline(kRate);
        pipeline.setVolumeBoostDb(40.0);
        const std::size_t total = kRate / 2;
        std::vector<float> in(2 * 1024), got(2 * 1024);
        std::vector<float> all;
        const auto take = [&]() { for (std::size_t n; (n = pipeline.dequeueOutput(got.data(), 1024)) > 0;) all.insert(all.end(), got.begin(), got.begin() + 2 * n); };
        for (std::size_t at = 0; at < total; at += 1024) {
            const std::size_t n = std::min<std::size_t>(1024, total - at);
            for (std::size_t i = 0; i < n; ++i) { in[2 * i] = 0.1f; in[2 * i + 1] = -0.1f; }
            pipeline.enqueueInput(in.data(), n);
            pipeline.processOne();
            take();
        }
        const double settled = all[2 * (total - 2000)];
        check(std::fabs(settled - 0.1 * std::pow(10.0, 15.0 / 20.0)) < 0.001, "the Volume boost stops at 15 dB", settled);
    }
    {
        // Purity: with everything off the headroom setting must not touch a single sample, loud peaks included.
        AudioPipeline pipeline(kRate);
        pipeline.setNoDvcMb(-600);
        pipeline.setEqVolumeMatch(false);
        pipeline.setVolumeBoostDb(0.0);
        auto in = music(0.99);
        std::vector<float> got(2 * 1024), all;
        const std::size_t total = in.size() / 2;
        for (std::size_t at = 0; at < total; at += 1024) {
            pipeline.enqueueInput(in.data() + 2 * at, std::min<std::size_t>(1024, total - at));
            pipeline.processOne();
            for (std::size_t n; (n = pipeline.dequeueOutput(got.data(), 1024)) > 0;) all.insert(all.end(), got.begin(), got.begin() + 2 * n);
        }
        check(all == in, "with everything off the output is the input, bit for bit");
    }
    {
        const auto headroom = [](auto&& set) {
            AuralisDsp dsp(kRate);
            dsp.setNoDvcMb(-600);
            set(dsp);
            auto x = music(0.2);
            run(dsp, x);
            return dsp.headroomDb();
        };
        double h = headroom([](AuralisDsp& d) { for (int i = 0; i < 10; ++i) d.setEqBand(i, true, 3, 100 << (i % 7), 1.0, 0.0, 0); });
        check(h == 0.0, "a flat equalizer reserves nothing", h);
        h = headroom([](AuralisDsp& d) { d.setEqBand(5, true, 3, 1000, 1.0, 3.0, 0); });
        check(std::fabs(h - 3.0) < 0.05, "a 3 dB boost reserves 3 dB", h);
        h = headroom([](AuralisDsp& d) { d.setEqBand(5, true, 3, 1000, 1.0, 12.0, 0); });
        check(h == 6.0, "a big boost reserves no more than the listener's headroom", h);
        h = headroom([](AuralisDsp& d) { d.setEqBand(5, true, 3, 1000, 1.0, -6.0, 0); });
        check(h == 0.0, "a cut reserves nothing", h);
        h = headroom([](AuralisDsp& d) { d.setBassBoost(true, 0.2); });
        check(h == 6.0, "bass boost hears the same level as before", h);
        h = headroom([](AuralisDsp& d) { d.setBassTone(true, 0.2); });
        check(h == 6.0, "the Bass knob hears the same level as before", h);
        // The Volume boost only ever gets louder, starts from the untouched level and ends where it did (15 - 6 dB).
        double last = 0.0;
        bool rising = true;
        for (int step = 0; step <= 30; ++step) {
            const double boost = 0.5 * step;
            const double net = boost - headroom([boost](AuralisDsp& d) { d.setVolumeBoostDb(boost); });
            rising = rising && (step == 0 ? net == 0.0 : net > last);
            last = net;
        }
        check(rising, "the Volume boost rises steadily from the untouched level", last);
        check(std::fabs(last - 9.0) < 1.0e-9, "full Volume boost is as loud as it was", last);
    }
    {
        // Fine tuning: 64 bands of the listener's own, after the ten equalizer bands, bass and treble.
        AuralisDsp dsp(kRate);
        bool allTaken = true;
        for (int i = 0; i < kMaxCustomEqBands; ++i)
            allTaken = dsp.setEqBand(kReservedEqBands + i, true, 3, 200 + 100 * i, 1.0, 3.0, 0) && allTaken;
        check(allTaken, "Fine tuning takes 64 bands of its own");
        check(!dsp.setEqBand(kMaxEqBands, true, 3, 1000, 1.0, 3.0, 0), "no band past the last one is accepted");
    }
    {
        // Everything the equalizer holds can be sent in one go without a command being dropped.
        AudioPipeline pipeline(kRate);
        bool allQueued = true;
        for (int i = 0; i < kMaxEqBands; ++i)
            allQueued = pipeline.setEqBand(i, true, 3, 200 + 50 * i, 1.0, 3.0, 0) && allQueued;
        check(allQueued, "a full equalizer with 64 fine-tuning bands can be sent at once");
    }
    return failures == 0 ? 0 : 1;
}
