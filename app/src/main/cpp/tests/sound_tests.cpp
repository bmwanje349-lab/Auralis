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
        AudioPipeline pipeline(kRate);
        pipeline.setNoDvcMb(-600);
        // Half a second of a steady level, fed in chunks, so the look-ahead has settled.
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
        pipeline.flushTail();
        take();
        const std::size_t frames = all.size() / 2;
        const float settled = all[2 * (total - 2000)];
        check(frames == total && std::fabs(settled - 0.2506f) < 0.001f, "No-DVC headroom lowers the output by 6 dB", settled);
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
    {
        // Gain staging: an equalizer boost bigger than the headroom lowers everything by one fixed amount.
        const auto peakWith = [](double hz, float level, double bandDb) {
            AudioPipeline p(kRate);
            p.setAutoHeadroom(true);
            p.setNoDvcMb(-600);
            p.setEqBand(0, bandDb != 0.0, 3, 1000, 1.0, bandDb, 0);
            std::vector<float> in(2048), out(2048);
            double peak = 0.0;
            long n = 0;
            for (int block = 0; block < 120; ++block) {
                for (int i = 0; i < 1024; ++i, ++n) {
                    // Half a second of tone, half a second of quiet.
                    const bool on = (n / (kRate / 2)) % 2 == 0;
                    in[2 * i] = in[2 * i + 1] = on ? static_cast<float>(level * std::sin(2.0 * 3.14159265358979 * hz * n / kRate)) : 0.0f;
                }
                p.enqueueInput(in.data(), 1024);
                p.processOne();
                p.dequeueOutput(out.data(), 1024);
                if (n > kRate) for (float v : out) peak = std::max(peak, static_cast<double>(std::fabs(v)));
            }
            return peak;
        };
        const double boosted = peakWith(1000.0, 0.75f, 12.0);
        check(boosted < 1.0, "a 12 dB equalizer band stays under full scale with the default headroom", boosted);
        const double plain = peakWith(1000.0, 0.8f, 0.0);
        check(std::fabs(plain - 0.8 * std::pow(10.0, -6.0 / 20.0)) < 0.002, "with no effects the headroom is unchanged", plain);
    }
    return failures == 0 ? 0 : 1;
}
