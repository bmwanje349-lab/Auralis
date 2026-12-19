#include "virtual_bass.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <string>
#include <vector>

using auralis::VirtualBass;

namespace {

constexpr double kPi = 3.14159265358979323846;
int failures = 0;

void check(bool ok, const std::string& label) {
    if (!ok) {
        std::cerr << "FAIL: " << label << '\n';
        ++failures;
    } else {
        std::cout << "PASS: " << label << '\n';
    }
}

double dbOf(double ratio) { return 20.0 * std::log10(std::max(ratio, 1.0e-12)); }

std::vector<float> sine(int rate, double hz, double amplitude, double seconds) {
    const std::size_t frames = static_cast<std::size_t>(seconds * rate);
    std::vector<float> buffer(frames * 2);
    for (std::size_t i = 0; i < frames; ++i) {
        const float v = static_cast<float>(amplitude * std::sin(2.0 * kPi * hz * static_cast<double>(i) / rate));
        buffer[2 * i] = v;
        buffer[2 * i + 1] = v;
    }
    return buffer;
}

void run(VirtualBass& stage, std::vector<float>& buffer, std::size_t block = 1024) {
    const std::size_t frames = buffer.size() / 2;
    for (std::size_t at = 0; at < frames; at += block) {
        stage.process(buffer.data() + at * 2, std::min(block, frames - at));
    }
}

// Magnitude of one frequency in the last `seconds` of the left channel (Goertzel).
double tailTone(const std::vector<float>& buffer, int rate, double hz, double seconds) {
    const std::size_t frames = buffer.size() / 2;
    const std::size_t count = static_cast<std::size_t>(seconds * rate);
    const double w = 2.0 * kPi * hz / rate;
    const double coeff = 2.0 * std::cos(w);
    double s1 = 0.0, s2 = 0.0;
    for (std::size_t i = frames - count; i < frames; ++i) {
        const double s = static_cast<double>(buffer[2 * i]) + coeff * s1 - s2;
        s2 = s1;
        s1 = s;
    }
    const double power = s1 * s1 + s2 * s2 - coeff * s1 * s2;
    return 2.0 * std::sqrt(std::max(0.0, power)) / static_cast<double>(count);
}

struct Spectrum {
    double fundamentalDb;  // change of the original tone, in dB
    double secondDb;       // 2nd harmonic relative to the input tone
    double thirdDb;        // 3rd harmonic relative to the input tone
    double fifthDb;
    double oddTotalDb;     // 3rd + 5th + 7th + 9th together, relative to the input tone
};

// A steady tone through the stage; the tail is analysed once it has settled. `hz` is chosen so the analysed
// half second holds whole cycles.
Spectrum measure(int rate, double hz, double amplitude, double amount) {
    VirtualBass stage;
    stage.prepare(rate);
    stage.configure(true, amount);
    std::vector<float> buffer = sine(rate, hz, amplitude, 3.0);
    run(stage, buffer);
    const double h3 = tailTone(buffer, rate, 3.0 * hz, 0.5);
    const double h5 = tailTone(buffer, rate, 5.0 * hz, 0.5);
    const double h7 = tailTone(buffer, rate, 7.0 * hz, 0.5);
    const double h9 = tailTone(buffer, rate, 9.0 * hz, 0.5);
    Spectrum s{};
    s.fundamentalDb = dbOf(tailTone(buffer, rate, hz, 0.5) / amplitude);
    s.secondDb = dbOf(tailTone(buffer, rate, 2.0 * hz, 0.5) / amplitude);
    s.thirdDb = dbOf(h3 / amplitude);
    s.fifthDb = dbOf(h5 / amplitude);
    s.oddTotalDb = dbOf(std::sqrt(h3 * h3 + h5 * h5 + h7 * h7 + h9 * h9) / amplitude);
    return s;
}

// Change of a steady tone's level through the stage at full strength, in dB.
double toneChangeDb(double hz, double amplitude) {
    VirtualBass stage;
    stage.prepare(48000);
    stage.configure(true, 1.0);
    std::vector<float> buffer = sine(48000, hz, amplitude, 2.5);
    run(stage, buffer);
    return dbOf(tailTone(buffer, 48000, hz, 0.5) / amplitude);
}

} // namespace

int main() {
    constexpr int kRate = 48000;

    // Disabled: bit-exact pass-through.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(false, 1.0);
        std::vector<float> buffer = sine(kRate, 60.0, 0.5, 0.5);
        const std::vector<float> original = buffer;
        run(stage, buffer);
        check(buffer == original, "disabled stage is bit-exact pass-through");
    }

    // The Rock Maximum: odd harmonics of a bass note, about 3 dB under the note, led by the third.
    const Spectrum rock = measure(kRate, 60.0, 0.1, 1.0);
    std::cout << "60 Hz at -20 dBFS, full strength: fundamental " << rock.fundamentalDb << " dB, 2nd " << rock.secondDb
              << ", 3rd " << rock.thirdDb << ", 5th " << rock.fifthDb << ", odd total " << rock.oddTotalDb << " dB\n";
    check(rock.oddTotalDb > -4.0 && rock.oddTotalDb < -2.0, "full strength adds harmonics about 3 dB under the bass note");
    check(rock.thirdDb > rock.fifthDb + 6.0, "the third harmonic leads and the rest decay smoothly");
    check(rock.secondDb < rock.thirdDb - 35.0, "the Exp1 device makes odd harmonics only");

    // SVBS adds overtones; it does not lift the bass itself.
    {
        double worst = 0.0;
        for (double hz : {40.0, 60.0, 80.0, 100.0, 120.0, 200.0}) {
            worst = std::max(worst, std::fabs(toneChangeDb(hz, 0.1)));
        }
        std::cout << "largest change of the original bass between 40 and 200 Hz: " << worst << " dB\n";
        check(worst < 0.4, "the original bass is neither lifted nor cancelled");
    }

    // Everything above the harmonic band is left alone.
    {
        double worst = 0.0;
        for (double hz : {500.0, 1000.0, 3000.0, 10000.0}) {
            worst = std::max(worst, std::fabs(toneChangeDb(hz, 0.1)));
        }
        check(worst < 0.1, "500 Hz to 10 kHz are not changed");
    }

    // Same harmonic mix at every loudness: level-normalised, then scaled back by the bass level.
    {
        const double quiet = measure(kRate, 60.0, 0.01, 1.0).oddTotalDb;
        const double middle = measure(kRate, 60.0, 0.1, 1.0).oddTotalDb;
        const double loud = measure(kRate, 60.0, 0.6, 1.0).oddTotalDb;
        std::cout << "odd total at -40 / -20 / -4 dBFS: " << quiet << " / " << middle << " / " << loud << " dB\n";
        check(std::max({quiet, middle, loud}) - std::min({quiet, middle, loud}) < 1.0,
              "harmonics follow the bass level, quiet or loud");
    }

    // The strength control: 1.0 is the Rock Maximum, lower values scale the harmonics down, 0 adds none.
    {
        const double full = measure(kRate, 60.0, 0.1, 1.0).oddTotalDb;
        const double medium = measure(kRate, 60.0, 0.1, 0.65).oddTotalDb;
        const double low = measure(kRate, 60.0, 0.1, 0.35).oddTotalDb;
        const double none = measure(kRate, 60.0, 0.1, 0.0).oddTotalDb;
        std::cout << "odd total at strength 1.0 / 0.65 / 0.35 / 0: " << full << " / " << medium << " / " << low
                  << " / " << none << " dB\n";
        check(medium < full - 4.5 && medium > full - 6.8, "strength 0.65 is about 5.6 dB under the maximum");
        check(low < medium - 3.0, "strength 0.35 is lower still");
        check(none < -70.0, "strength 0 adds no harmonics");
    }

    // The same result at the common sample rates, with the original delayed by about the same time.
    for (int rate : {44100, 48000, 96000}) {
        VirtualBass probe;
        probe.prepare(rate);
        const double ms = 1000.0 * probe.latencyFrames() / rate;
        const double total = measure(rate, 60.0, 0.1, 1.0).oddTotalDb;
        std::cout << rate << " Hz: odd total " << total << " dB, latency " << ms << " ms\n";
        check(total > -4.0 && total < -2.0, std::to_string(rate) + " Hz: harmonics at the same level");
        check(ms > 8.0 && ms < 13.0, std::to_string(rate) + " Hz: original delayed by about 10 ms");
    }

    // The original path is only delayed, never altered: a tone outside the bass bands comes out as a copy.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(true, 1.0);
        const std::vector<float> original = sine(kRate, 1000.0, 0.3, 2.0);
        std::vector<float> buffer = original;
        run(stage, buffer);
        const std::size_t delay = static_cast<std::size_t>(stage.latencyFrames());
        double worst = 0.0;
        for (std::size_t i = original.size() / 2 - static_cast<std::size_t>(0.2 * kRate); i < original.size() / 2; ++i) {
            worst = std::max(worst, static_cast<double>(std::fabs(buffer[2 * i] - original[2 * (i - delay)])));
        }
        std::cout << "largest difference from the delayed original: " << worst << "\n";
        check(worst < 1.0e-4, "the original path is an exact delayed copy");
    }

    // Bass stays in the centre: the harmonics are identical in both channels, so the side signal is untouched.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(true, 1.0);
        std::vector<float> original(static_cast<std::size_t>(2.5 * kRate) * 2, 0.0f);
        const std::vector<float> mono = sine(kRate, 60.0, 0.3, 2.5);
        for (std::size_t i = 0; i < original.size() / 2; ++i) original[2 * i] = mono[2 * i];  // left only
        std::vector<float> buffer = original;
        run(stage, buffer);
        const std::size_t delay = static_cast<std::size_t>(stage.latencyFrames());
        double worst = 0.0;
        for (std::size_t i = original.size() / 2 - static_cast<std::size_t>(0.2 * kRate); i < original.size() / 2; ++i) {
            const double side = static_cast<double>(buffer[2 * i]) - static_cast<double>(buffer[2 * i + 1]);
            const double expected = static_cast<double>(original[2 * (i - delay)]) - static_cast<double>(original[2 * (i - delay) + 1]);
            worst = std::max(worst, std::fabs(side - expected));
        }
        check(worst < 1.0e-4, "bass harmonics land equally in both channels (side signal untouched)");
    }

    // No aliasing: the bass band is narrow, so nothing lands in the treble however hard it is driven.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(true, 1.0);
        std::vector<float> buffer = sine(kRate, 90.0, 0.5, 3.0);
        run(stage, buffer);
        double worst = -300.0;
        for (double hz : {3300.0, 7100.0, 12300.0, 17900.0}) worst = std::max(worst, dbOf(tailTone(buffer, kRate, hz, 0.5) / 0.5));
        std::cout << "strongest treble component from a 90 Hz tone: " << worst << " dB\n";
        check(worst < -90.0, "no aliasing into the treble");
    }

    // Starting with a bass-heavy full-scale signal, the output stays finite and bounded.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(true, 1.0);
        std::vector<float> buffer(static_cast<std::size_t>(3.0 * kRate) * 2);
        std::srand(12345);
        for (std::size_t i = 0; i < buffer.size() / 2; ++i) {
            const double t = static_cast<double>(i) / kRate;
            const double kick = 0.7 * std::sin(2.0 * kPi * 55.0 * t) + 0.25 * std::sin(2.0 * kPi * 90.0 * t);
            const double noise = (static_cast<double>(std::rand()) / RAND_MAX - 0.5) * 0.1;
            const float v = static_cast<float>(std::clamp(kick + noise, -1.0, 1.0));
            buffer[2 * i] = v;
            buffer[2 * i + 1] = v;
        }
        run(stage, buffer);
        double peak = 0.0;
        bool finite = true;
        for (float v : buffer) {
            if (!std::isfinite(v)) finite = false;
            peak = std::max(peak, static_cast<double>(std::fabs(v)));
        }
        std::cout << "peak with a bass-heavy full-scale signal: " << peak << "\n";
        check(finite, "output stays finite");
        check(peak < 2.0, "harmonics stay in proportion to the bass (the output limiter does the rest)");
    }

    // A bad sample in the input does not poison the filters.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(true, 1.0);
        std::vector<float> buffer = sine(kRate, 60.0, 0.1, 3.0);
        const std::size_t bad = static_cast<std::size_t>(0.5 * kRate);
        for (std::size_t i = bad; i < bad + 3; ++i) buffer[2 * i] = std::nanf("");
        run(stage, buffer);
        bool recovered = true;
        for (std::size_t i = bad + 3 + static_cast<std::size_t>(stage.latencyFrames()) + 10; i < buffer.size() / 2; ++i) {
            if (!std::isfinite(buffer[2 * i]) || !std::isfinite(buffer[2 * i + 1])) recovered = false;
        }
        check(recovered, "a NaN in the input does not poison the bass path");
        check(tailTone(buffer, kRate, 180.0, 0.5) > 0.01, "harmonics keep coming after a bad sample");
    }

    // Digital silence ends in silence.
    {
        VirtualBass stage;
        stage.prepare(kRate);
        stage.configure(true, 1.0);
        std::vector<float> buffer = sine(kRate, 60.0, 0.3, 1.0);
        buffer.resize(buffer.size() + static_cast<std::size_t>(4.0 * kRate) * 2, 0.0f);
        run(stage, buffer);
        double tail = 0.0;
        for (std::size_t i = buffer.size() - static_cast<std::size_t>(0.5 * kRate) * 2; i < buffer.size(); ++i) {
            tail = std::max(tail, static_cast<double>(std::fabs(buffer[i])));
        }
        check(tail < 1.0e-6, "silence in, silence out");
    }

    // The result does not depend on how the audio is cut into blocks.
    {
        std::vector<float> source(static_cast<std::size_t>(1.5 * kRate) * 2);
        std::srand(777);
        for (std::size_t i = 0; i < source.size() / 2; ++i) {
            const double t = static_cast<double>(i) / kRate;
            const double v = 0.4 * std::sin(2.0 * kPi * 52.0 * t) * (0.6 + 0.4 * std::sin(2.0 * kPi * 2.0 * t))
                           + (static_cast<double>(std::rand()) / RAND_MAX - 0.5) * 0.2;
            source[2 * i] = static_cast<float>(v);
            source[2 * i + 1] = static_cast<float>(0.8 * v);
        }
        std::vector<float> reference = source;
        VirtualBass first;
        first.prepare(kRate);
        first.configure(true, 0.8);
        run(first, reference, 1024);
        bool same = true;
        for (std::size_t block : {std::size_t{1}, std::size_t{7}, std::size_t{64}, std::size_t{4096}}) {
            std::vector<float> other = source;
            VirtualBass stage;
            stage.prepare(kRate);
            stage.configure(true, 0.8);
            run(stage, other, block);
            if (other != reference) same = false;
        }
        check(same, "the output is identical for every block size");
    }

    // Switching on or off mid-note does not click. The yardstick is the largest step of the fully enabled output
    // itself, since the harmonics are steeper than the bass note they come from. The switch happens a quarter of a
    // cycle into the note, where the signal is at its largest.
    {
        constexpr double kHz = 80.0;
        constexpr double kAmp = 0.5;
        const std::size_t quarterCycle = static_cast<std::size_t>(kRate / kHz / 4.0);
        const auto largestStep = [](const std::vector<float>& b, std::size_t from) {
            double step = 0.0;
            for (std::size_t i = from + 1; i < b.size() / 2; ++i) {
                step = std::max(step, static_cast<double>(std::fabs(b[2 * i] - b[2 * (i - 1)])));
            }
            return step;
        };

        VirtualBass steady;
        steady.prepare(kRate);
        steady.configure(true, 1.0);
        std::vector<float> settled = sine(kRate, kHz, kAmp, 1.5);
        run(steady, settled);
        const double steadyStep = largestStep(settled, static_cast<std::size_t>(1.0 * kRate));

        // On: off for a while, then enabled a quarter cycle into a note.
        VirtualBass on;
        on.prepare(kRate);
        on.configure(false, 1.0);
        std::vector<float> whole = sine(kRate, kHz, kAmp, 1.0);
        const std::size_t switchAt = static_cast<std::size_t>(0.25 * kRate) + quarterCycle;
        std::vector<float> before(whole.begin(), whole.begin() + static_cast<long>(switchAt * 2));
        std::vector<float> after(whole.begin() + static_cast<long>(switchAt * 2), whole.end());
        run(on, before);
        on.configure(true, 1.0);
        run(on, after);
        before.insert(before.end(), after.begin(), after.end());
        const double onStep = largestStep(before, 1);
        std::cout << "largest step enabling mid-note " << onStep << " vs steady output " << steadyStep << "\n";
        check(onStep < steadyStep * 1.25, "enabling mid-note is click-free");

        // Off: enabled and settled, then disabled a quarter cycle into a note.
        VirtualBass off;
        off.prepare(kRate);
        off.configure(true, 1.0);
        std::vector<float> lead = sine(kRate, kHz, kAmp, 1.0);
        run(off, lead);
        off.configure(false, 1.0);
        std::vector<float> fadeOut = sine(kRate, kHz, kAmp, 1.0);
        std::vector<float> fadeFirst(fadeOut.begin(), fadeOut.begin() + static_cast<long>(quarterCycle * 2));
        std::vector<float> fadeRest(fadeOut.begin() + static_cast<long>(quarterCycle * 2), fadeOut.end());
        run(off, fadeFirst);
        run(off, fadeRest);
        fadeFirst.insert(fadeFirst.end(), fadeRest.begin(), fadeRest.end());
        const double offStep = largestStep(fadeFirst, 1);
        check(offStep < steadyStep * 1.25, "disabling mid-note is click-free");

        // And it ends in exact pass-through, using no processing.
        std::vector<float> tail = sine(kRate, kHz, kAmp, 0.2);
        const std::vector<float> expected = tail;
        run(off, tail);
        check(tail == expected, "after switching off the stage returns to bit-exact pass-through");
    }

    if (failures != 0) {
        std::cerr << failures << " virtual bass check(s) failed\n";
        return 1;
    }
    std::cout << "all virtual bass checks passed\n";
    return 0;
}
