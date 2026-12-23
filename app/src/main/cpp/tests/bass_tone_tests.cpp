// The Bass knob of the equalizer page is Muso's Bass Booster. These checks state what that means: Muso's curve,
// its FIR filter (compared with a plain sample-by-sample version of the same formulas), no shift in
// time, an exact pass-through at zero, and Muso's limiter behind it.
#include "audio_engine.h"
#include "bass_tone.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

using namespace auralis;

namespace {

constexpr double kPi = 3.14159265358979323846;
int failures = 0;

void check(bool ok, const char* label, double value = 0.0) {
    std::printf("%s: %s (%.6f)\n", ok ? "PASS" : "FAIL", label, value);
    if (!ok) ++failures;
}

std::vector<float> sine(double hz, double amplitude, std::size_t frames, int rate = 48000) {
    std::vector<float> x(frames * 2);
    for (std::size_t i = 0; i < frames; ++i) {
        const float v = static_cast<float>(amplitude * std::sin(2.0 * kPi * hz * static_cast<double>(i) / rate));
        x[2 * i] = v;
        x[2 * i + 1] = v;
    }
    return x;
}

// Different noise on the two sides.
std::vector<float> noise(std::size_t frames, float amplitude) {
    std::vector<float> x(frames * 2);
    unsigned seed = 12345u;
    for (float& v : x) {
        seed = seed * 1103515245u + 12345u;
        v = amplitude * (static_cast<float>((seed >> 16) & 0x7FFF) / 16384.0f - 1.0f);
    }
    return x;
}

void drain(BassTone& t, std::vector<float>& out) {
    std::vector<float> chunk(1024 * 2);
    for (;;) {
        const std::size_t n = t.pull(chunk.data(), 1024);
        if (n == 0) break;
        out.insert(out.end(), chunk.begin(), chunk.begin() + static_cast<std::ptrdiff_t>(2 * n));
    }
}

// Runs a whole stream through the stage; turn(frame) may move the knob before each chunk.
template <class Turn>
std::vector<float> stream(BassTone& t, const std::vector<float>& x, std::size_t chunk, Turn turn) {
    std::vector<float> out;
    const std::size_t frames = x.size() / 2;
    for (std::size_t at = 0; at < frames; at += chunk) {
        turn(at);
        t.push(x.data() + 2 * at, std::min(chunk, frames - at));
        drain(t, out);
    }
    t.finish();
    drain(t, out);
    return out;
}

std::vector<float> stream(int rate, double amount, const std::vector<float>& x, std::size_t chunk = 1024) {
    BassTone t;
    t.prepare(rate);
    t.configure(true, amount);
    return stream(t, x, chunk, [](std::size_t) {});
}

// Muso's taps written out directly from the formulas.
std::vector<double> referenceTaps(int rate, double amount) {
    const std::size_t n = 4096;
    std::vector<double> a(n / 2 + 1), h(n), sine2n(2 * n);
    const auto gain = [&](double hz) { return std::pow(10.0, BassTone::curveDb(hz, amount) / 20.0); };
    for (std::size_t k = 0; k <= n / 2; ++k) {
        const double f = static_cast<double>(k) * rate / n;
        a[k] = 0.5 * (gain(f) + gain(f + 48000.0 / 4096.0));
    }
    // A quarter turn makes each cosine a sine: sin(pi k (2i - n + 1) / n), which repeats every 2n.
    for (std::size_t j = 0; j < 2 * n; ++j) sine2n[j] = std::sin(kPi * static_cast<double>(j) / n);
    for (std::size_t i = 0; i < n; ++i) {
        double sum = (i % 2 == 0) ? a[n / 2] : -a[n / 2];
        for (std::size_t k = 1; k < n / 2; ++k) {
            const long long turns = static_cast<long long>(k) * (2 * static_cast<long long>(i) - static_cast<long long>(n) + 1);
            const long long m = static_cast<long long>(2 * n);
            sum += 2.0 * a[k] * sine2n[static_cast<std::size_t>(((turns % m) + m) % m)];
        }
        h[i] = sum / n;
    }
    return h;
}

double responseDb(const std::vector<double>& h, double hz, int rate) {
    double re = 0.0, im = 0.0;
    for (std::size_t i = 0; i < h.size(); ++i) {
        re += h[i] * std::cos(2.0 * kPi * hz * static_cast<double>(i) / rate);
        im -= h[i] * std::sin(2.0 * kPi * hz * static_cast<double>(i) / rate);
    }
    return 10.0 * std::log10(re * re + im * im);
}

double rms(const std::vector<float>& x, std::size_t from, std::size_t to) {
    double sum = 0.0;
    for (std::size_t i = from; i < to; ++i) sum += static_cast<double>(x[2 * i]) * x[2 * i];
    return std::sqrt(sum / static_cast<double>(to - from));
}

double largestStep(const std::vector<float>& x) {
    double worst = 0.0;
    for (std::size_t i = 2; i < x.size(); ++i) worst = std::max(worst, static_cast<double>(std::fabs(x[i] - x[i - 2])));
    return worst;
}

std::vector<float> throughPipeline(AudioPipeline& p, const std::vector<float>& x) {
    std::vector<float> out, chunk(1024 * 2);
    const auto take = [&] {
        for (;;) {
            const std::size_t n = p.dequeueOutput(chunk.data(), 1024);
            if (n == 0) break;
            out.insert(out.end(), chunk.begin(), chunk.begin() + static_cast<std::ptrdiff_t>(2 * n));
        }
    };
    const std::size_t frames = x.size() / 2;
    for (std::size_t at = 0; at < frames; at += 1024) {
        p.enqueueInput(x.data() + 2 * at, std::min<std::size_t>(1024, frames - at));
        while (p.processOne() > 0) take();
    }
    while (p.flushTail() < 0) take();
    take();
    return out;
}

} // namespace

int main() {
    // Zero is zero: every way of saying "off" passes the audio bit for bit.
    {
        const std::vector<float> x = noise(6000, 0.9f);
        const double off[4] = {0.0, 0.0004, -0.5, std::nan("")};
        for (const double a : off) check(stream(48000, a, x) == x, "amount zero in any spelling: bit-exact", a);
        BassTone t;
        t.prepare(48000);
        t.configure(false, 1.0);
        check(stream(t, x, 1024, [](std::size_t) {}) == x, "disabled: bit-exact");
    }

    // Muso's curve.
    {
        const double hz[4] = {32.0, 64.0, 128.0, 256.0}, db[4] = {5.0, 12.0, 9.0, 3.0};
        const double edge = std::exp(-1.0 / (2.0 * 0.40 * 0.40));
        const double side[4] = {edge * 12.0, edge * 14.0, edge * 15.0, edge * 9.0};
        for (int i = 0; i < 4; ++i)
            check(std::fabs(BassTone::curveDb(hz[i], 1.0) - db[i] - side[i]) < 1.0e-6, "band gain at its centre", BassTone::curveDb(hz[i], 1.0));
        check(std::fabs(BassTone::curveDb(64.0, 0.5) - 0.5 * BassTone::curveDb(64.0, 1.0)) < 1.0e-9, "the knob scales the curve in dB");
        const double between = std::exp(-0.25 / (2.0 * 0.40 * 0.40)) * 17.0;
        check(std::fabs(BassTone::curveDb(32.0 * std::sqrt(2.0), 1.0) - between) < 1.0e-6, "Muso's dip between 32 and 64 Hz", between);
        check(BassTone::curveDb(1000.0, 1.0) == 0.0 && BassTone::curveDb(8000.0, 1.0) == 0.0, "nothing from 1 kHz up");
    }

    const std::vector<double> taps = referenceTaps(48000, 1.0);
    {
        const double hz[7] = {31.0, 45.0, 63.0, 90.0, 125.0, 180.0, 1000.0}, want[7] = {6.24, 9.82, 12.04, 9.51, 9.11, 5.22, 0.0};
        for (int i = 0; i < 7; ++i)
            check(std::fabs(responseDb(taps, hz[i], 48000) - want[i]) < 0.05, "filter response in dB", responseDb(taps, hz[i], 48000));
    }

    // The running filter is that filter, and output frame n is input frame n, whatever the chunk size.
    for (const std::size_t chunk : {std::size_t{1}, std::size_t{480}, std::size_t{1024}, std::size_t{4096}}) {
        const std::vector<float> x = noise(9000, 0.2f);
        const std::vector<float> y = stream(48000, 1.0, x, chunk);
        double worst = 0.0;
        for (std::size_t n = 0; y.size() == x.size() && n < 9000; n += 7) {
            for (int c = 0; c < 2; ++c) {
                double sum = 0.0;
                for (std::size_t i = 0; i < taps.size(); ++i) {
                    const long long at = static_cast<long long>(n) + 2047 - static_cast<long long>(i);
                    if (at >= 0 && at < 9000) sum += taps[i] * x[2 * static_cast<std::size_t>(at) + static_cast<std::size_t>(c)];
                }
                worst = std::max(worst, std::fabs(sum - y[2 * n + static_cast<std::size_t>(c)]));
            }
        }
        check(y.size() == x.size(), "as many frames out as in", static_cast<double>(chunk));
        check(worst < 1.0e-5, "matches the direct filter, left and right", worst);
    }
    for (const std::size_t frames : {std::size_t{1}, std::size_t{100}, std::size_t{2047}, std::size_t{2560}}) {
        const std::vector<float> x = noise(frames, 0.2f);
        check(stream(48000, 1.0, x).size() == x.size(), "a very short stream keeps its length", static_cast<double>(frames));
    }

    // Turning the knob up from zero, moving it and turning it off while a tone plays: in time, and no click.
    {
        const std::vector<float> x = sine(63.0, 0.1, 96000);
        BassTone t;
        t.prepare(48000);
        const std::vector<float> y = stream(t, x, 1024, [&](std::size_t at) {
            if (at == 20 * 1024) t.configure(true, 1.0);
            if (at == 40 * 1024) t.configure(true, 0.3);
            if (at == 60 * 1024) t.configure(false, 0.3);
        });
        check(y.size() == x.size(), "knob moves neither add nor lose frames", static_cast<double>(y.size()));
        check(std::equal(x.begin(), x.begin() + 2 * 17000, y.begin()), "before the knob moves: bit-exact");
        check(std::equal(x.begin() + 2 * 70000, x.end(), y.begin() + 2 * 70000), "after it returns to zero: bit-exact");
        check(largestStep(y) < 0.01, "no click anywhere", largestStep(y));
        const double up = 20.0 * std::log10(rms(y, 32000, 38000) / rms(x, 32000, 38000));
        check(std::fabs(up - 12.04) < 0.1, "turned up mid-song: the full lift arrives", up);
        double worst = 0.0;  // Muso's quarter turn (and half a sample), but no shift in time otherwise
        for (std::size_t i = 32000; i < 38000; ++i) worst = std::max(worst, std::fabs(y[2 * i] - 0.1 * std::pow(10.0, up / 20.0) *
                             std::sin(2.0 * kPi * 63.0 * (static_cast<double>(i) - 0.5) / 48000.0 - kPi / 2.0)));
        check(worst < 0.01, "and keeps its timing, a quarter turn behind", worst);
    }

    // Muso's limiter.
    {
        check(MusoLimiter::gainForLevel(30000.0f) == 1.0f, "limiter: nothing below the knee");
        check(std::fabs(MusoLimiter::gainForLevel(36766.4f) - 32768.0f / 36766.4f) < 1.0e-6f, "limiter: full scale at the top");
        check(std::fabs(MusoLimiter::gainForLevel(33819.5f) - 0.956f) < 0.005f, "limiter: inside the curve", MusoLimiter::gainForLevel(33819.5f));
        MusoLimiter lim;
        lim.prepare(48000);
        lim.setEnabled(true);
        std::vector<float> quiet = sine(63.0, 0.8, 48000), loud = sine(63.0, 2.5, 48000);
        const std::vector<float> original = quiet;
        for (std::size_t at = 0; at < 48000; at += 1024) lim.process(quiet.data() + 2 * at, std::min<std::size_t>(1024, 48000 - at));
        check(quiet == original, "limiter: quiet sound untouched");
        for (std::size_t at = 0; at < 48000; at += 1024) lim.process(loud.data() + 2 * at, std::min<std::size_t>(1024, 48000 - at));
        double peak = 0.0;
        for (const float v : loud) peak = std::max(peak, static_cast<double>(std::fabs(v)));
        check(peak <= 32768.0 / 32767.0 + 1.0e-6, "limiter: nothing past full scale", peak);
        check(rms(loud, 24000, 48000) > 0.6, "limiter: still loud", rms(loud, 24000, 48000));
    }

    // In the app's pipeline.
    for (const int rate : {22050, 44100, 48000, 96000, 192000}) {
        AudioPipeline plain(rate), bass(rate);
        bass.setBassTone(true, 1.0);
        const std::vector<float> x = sine(64.0, 0.05, static_cast<std::size_t>(rate), rate);
        const std::vector<float> a = throughPipeline(plain, x), b = throughPipeline(bass, x);
        check(a.size() == x.size() && b.size() == x.size(), "every frame comes out, end of song included", rate);
        if (b.size() != x.size()) continue;
        const double lift = 20.0 * std::log10(rms(b, x.size() / 8, x.size() * 3 / 8) / rms(a, x.size() / 8, x.size() * 3 / 8));
        check(std::fabs(lift - 12.1) < 0.4, "about 12 dB at 64 Hz at every sample rate", lift);
    }
    {
        AudioPipeline bass(48000);
        bass.setBassTone(true, 1.0);
        const std::vector<float> out = throughPipeline(bass, sine(63.0, 0.9, 48000));
        double peak = 0.0;
        for (const float v : out) peak = std::max(peak, static_cast<double>(std::fabs(v)));
        check(peak <= 32768.0 / 32767.0 + 1.0e-6, "full bass on loud music stays within full scale", peak);
    }

    // The bass control only boosts, so volume match never turns the music down because of it.
    {
        AuralisDsp boost(48000);
        boost.setEqVolumeMatch(true);
        boost.setBassTone(true, 1.0);
        std::vector<float> a = sine(100.0, 0.1, 4800);
        boost.process(a.data(), a.size() / 2);
        check(boost.eqMatchGainDb() == 0.0, "a bass boost is never turned down by volume match", boost.eqMatchGainDb());
    }

    if (failures != 0) {
        std::printf("%d bass tone check(s) failed\n", failures);
        return 1;
    }
    std::printf("all bass tone checks passed\n");
    return 0;
}
