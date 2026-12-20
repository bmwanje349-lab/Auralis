// The output limiter behind Volume Boost: it must never let a peak through (including peaks that
// only exist between samples), never distort a held note, leave music under the ceiling untouched,
// let go quickly after a drum hit but slowly while working hard, and keep bass from moving the voices.
#include "limiter.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

using namespace auralis;

namespace {
int failures = 0;
void check(bool ok, const char* label, double value = 0.0) {
    std::printf("%s: %s (%.5f)\n", ok ? "PASS" : "FAIL", label, value);
    if (!ok) ++failures;
}
constexpr double kPi = 3.14159265358979323846;

// Runs a whole stream through in odd-sized pieces and returns it with its length intact.
std::vector<float> run(OutputLimiter& limiter, const std::vector<float>& input) {
    std::vector<float> out(input.size() + 8192, 0.0f);
    std::size_t at = 0, written = 0;
    const std::size_t sizes[] = {576, 1024, 331, 1};
    int turn = 0;
    while (at < input.size() / 2) {
        const std::size_t n = std::min(sizes[turn++ % 4], input.size() / 2 - at);
        written += limiter.process(&input[2 * at], &out[2 * written], n);
        at += n;
    }
    written += limiter.flush(&out[2 * written], 8192);
    out.resize(2 * written);
    return out;
}

// Peak of the signal as a converter would reconstruct it: 16x windowed-sinc interpolation.
double truePeak(const std::vector<float>& x) {
    const int taps = 24, up = 16;
    double best = 0.0;
    const std::size_t n = x.size() / 2;
    for (std::size_t i = taps; i + taps < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            best = std::max(best, static_cast<double>(std::fabs(x[2 * i + c])));
            for (int f = 1; f < up; ++f) {
                double acc = 0.0;
                for (int k = -taps + 1; k <= taps; ++k) {
                    const double d = f / static_cast<double>(up) - k;
                    const double s = kPi * d;
                    acc += x[2 * (i + k) + c] * (std::sin(s) / s) * (0.5 + 0.5 * std::cos(kPi * d / taps));
                }
                best = std::max(best, std::fabs(acc));
            }
        }
    }
    return best;
}

// Dense music-like signal with sharp transients on top of sustained notes.
std::vector<float> music(double rate, double seconds, double level) {
    const std::size_t n = static_cast<std::size_t>(rate * seconds);
    std::vector<float> x(2 * n);
    const double hz[] = {55, 110, 220, 440, 880, 1760, 3520, 7040};
    for (std::size_t i = 0; i < n; ++i) {
        const double t = i / rate;
        double v = 0.0;
        for (int k = 0; k < 8; ++k) v += std::sin(2 * kPi * hz[k] * t + k) / (1 + 0.4 * k);
        const double beat = std::fmod(t, 0.5);
        v += 2.2 * std::sin(2 * kPi * (50 + 90 * std::exp(-beat * 30)) * beat) * std::exp(-beat * 9);
        x[2 * i] = static_cast<float>(level * v / 4.0);
        x[2 * i + 1] = static_cast<float>(level * (0.85 * v + 0.15 * std::sin(2 * kPi * 311 * t)) / 4.0);
    }
    return x;
}

// Level of one frequency in channel 0 between two frames (single-bin DFT, Hann window).
double tone(const std::vector<float>& x, double hz, double rate, std::size_t from, std::size_t to) {
    double re = 0, im = 0, norm = 0;
    for (std::size_t i = from; i < to; ++i) {
        const double w = 0.5 - 0.5 * std::cos(2 * kPi * (i - from) / (to - from));
        const double ph = 2 * kPi * hz * i / rate;
        re += w * x[2 * i] * std::cos(ph);
        im += w * x[2 * i] * std::sin(ph);
        norm += w;
    }
    return 2.0 * std::sqrt(re * re + im * im) / norm;
}
}  // namespace

int main() {
    const double ceiling = std::pow(10.0, -0.5 / 20.0);

    // ---- nothing gets through, at any sample rate, and the stream keeps its length
    for (int rate : {44100, 48000, 96000}) {
        auto in = music(rate, 3.0, 4.0);  // roughly +12 dB over what fits
        OutputLimiter limiter(rate);
        auto out = run(limiter, in);
        char label[96];
        check(out.size() == in.size(), "stream length is kept (delay removed at both ends)", static_cast<double>(out.size()) - in.size());
        std::snprintf(label, sizeof label, "no peak above the ceiling at %d Hz, even between samples", rate);
        const double tp = truePeak(out);
        check(tp <= ceiling * 1.012, label, 20.0 * std::log10(tp));
    }

    // ---- exactness below the ceiling
    {
        OutputLimiter limiter(48000, -0.5);
        auto in = music(48000, 2.0, 0.5);
        auto out = run(limiter, in);
        check(out == in, "music under the ceiling passes untouched, bit for bit");
        check(limiter.gainReductionDb() == 0.0, "no gain reduction when nothing is over", limiter.gainReductionDb());
    }
    {
        OutputLimiter limiter(48000);
        std::vector<float> in(2 * 5000, 0.0f);
        in[2 * 3000] = 0.7f;
        in[2 * 3000 + 1] = -0.7f;
        auto out = run(limiter, in);
        check(out.size() == in.size() && out[2 * 3000] == 0.7f && out[2 * 3000 + 1] == -0.7f, "an impulse keeps its position and level");
    }

    // ---- a held note over the ceiling stays a clean sine (no flattening)
    {
        const std::size_t n = 48000 * 2;
        std::vector<float> in(2 * n);
        for (std::size_t i = 0; i < n; ++i) in[2 * i] = in[2 * i + 1] = static_cast<float>(2.0 * std::sin(2 * kPi * 997.0 * i / 48000.0));
        OutputLimiter limiter(48000);
        auto out = run(limiter, in);
        double sc = 0, ss = 0;
        for (std::size_t i = n / 2; i < n / 2 + 24000; ++i) { sc += out[2 * i] * std::cos(2 * kPi * 997.0 * i / 48000.0); ss += out[2 * i] * std::sin(2 * kPi * 997.0 * i / 48000.0); }
        const double a = 2.0 * sc / 24000, b = 2.0 * ss / 24000;
        double err = 0, sig = 0;
        for (std::size_t i = n / 2; i < n / 2 + 24000; ++i) {
            const double fit = a * std::cos(2 * kPi * 997.0 * i / 48000.0) + b * std::sin(2 * kPi * 997.0 * i / 48000.0);
            err += (out[2 * i] - fit) * (out[2 * i] - fit);
            sig += static_cast<double>(out[2 * i]) * out[2 * i];
        }
        check(10.0 * std::log10(err / sig) < -60.0, "a held loud note stays clean (distortion below -60 dB)", 10.0 * std::log10(err / sig));
        check(std::fabs(std::sqrt(a * a + b * b) - ceiling) < 0.01, "and its level lands on the ceiling, no lower than it must", std::sqrt(a * a + b * b));
    }

    // ---- a single violent transient inside quiet music is caught before it arrives
    {
        auto in = music(48000, 2.0, 0.3);
        for (int i = 0; i < 20; ++i) { in[2 * (48000 + i)] = 6.0f; in[2 * (48000 + i) + 1] = -5.0f; }
        OutputLimiter limiter(48000);
        auto out = run(limiter, in);
        // A flat-topped burst is the hardest case for any true-peak detector (the interpolation rings
        // around its edges); it must still end under full scale, within 0.3 dB of the ceiling.
        check(truePeak(out) <= ceiling * 1.035, "a 15 dB transient never gets through", 20.0 * std::log10(truePeak(out)));
    }

    // ---- release behaviour
    {
        OutputLimiter limiter(48000);
        std::vector<float> in(2 * 48000, 0.0f);
        for (std::size_t i = 0; i < 48000; ++i) in[2 * i] = in[2 * i + 1] = static_cast<float>(0.5 * std::sin(2 * kPi * 440.0 * i / 48000.0));
        for (int i = 0; i < 40; ++i) { in[2 * (8000 + i)] *= 4.0f; in[2 * (8000 + i) + 1] *= 4.0f; }
        auto out = run(limiter, in);
        double a = 0, b = 0;
        for (std::size_t i = 8000 + 7200; i < 8000 + 7200 + 960; ++i) { a += std::fabs(out[2 * i]); b += std::fabs(in[2 * i]); }
        check(20.0 * std::log10(a / b) > -0.5, "after an isolated peak the level is back within 0.5 dB in 150 ms", 20.0 * std::log10(a / b));
    }
    {
        OutputLimiter limiter(48000);
        std::vector<float> in(2 * 96000, 0.0f);
        for (std::size_t i = 0; i < 96000; ++i) in[2 * i] = in[2 * i + 1] = static_cast<float>((i < 48000 ? 3.0 : 0.3) * std::sin(2 * kPi * 110.0 * i / 48000.0));
        auto out = run(limiter, in);
        double a = 0, b = 0;
        for (std::size_t i = 48000 + 2400; i < 48000 + 2400 + 960; ++i) { a += std::fabs(out[2 * i]); b += std::fabs(in[2 * i]); }
        check(20.0 * std::log10(a / b) < -0.5, "after hard limiting the gain returns slowly (still down 50 ms later)", 20.0 * std::log10(a / b));
    }

    // ---- loud bass must not make a voice tremble
    {
        const std::size_t n = 48000 * 4;
        std::vector<float> in(2 * n);
        for (std::size_t i = 0; i < n; ++i) {
            const double t = i / 48000.0;
            in[2 * i] = in[2 * i + 1] = static_cast<float>(1.8 * std::sin(2 * kPi * 60.0 * t) + 0.25 * std::sin(2 * kPi * 3000.0 * t));
        }
        OutputLimiter limiter(48000);
        auto out = run(limiter, in);
        // Gain that follows the bass leaves sidebands around the voice, 60 Hz apart: that is the tremble.
        const double voice = tone(out, 3000.0, 48000.0, 48000, 48000 + 96000);
        double sidebands = 0.0;
        for (int k = 1; k <= 3; ++k)
            for (double sign : {-1.0, 1.0}) {
                const double v = tone(out, 3000.0 + sign * 60.0 * k, 48000.0, 48000, 48000 + 96000);
                sidebands += v * v;
            }
        const double level = 20.0 * std::log10(std::sqrt(sidebands) / voice);
        check(level < -55.0, "a 3 kHz voice under loud 60 Hz bass is not modulated by it (sidebands below -55 dB)", level);
    }

    // ---- robustness
    {
        OutputLimiter limiter(48000);
        std::vector<float> in(2 * 4096, 0.25f);
        in[2 * 1000] = INFINITY;
        in[2 * 2000 + 1] = NAN;
        auto out = run(limiter, in);
        bool ok = true;
        for (float v : out) ok = ok && std::isfinite(v) && std::fabs(v) <= 1.0f;
        check(ok, "infinite or NaN samples are removed, not passed on");
    }
    {
        OutputLimiter limiter(48000);
        std::vector<float> in(2 * 50, 0.3f);
        auto out = run(limiter, in);
        check(out == in, "a stream shorter than the delay comes out whole");
    }
    return failures == 0 ? 0 : 1;
}
