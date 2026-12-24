#include "room_reverb.h"
#include "time_stretch.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

using auralis::RoomReverb;
using auralis::TimeStretch;

namespace {
int failures = 0;
void check(bool ok, const char* what, double value = 0.0) {
    std::printf("%s %s (%g)\n", ok ? "ok  " : "FAIL", what, value);
    if (!ok) ++failures;
}
constexpr int kRate = 48000;

std::vector<float> tone(double hz, double level, std::size_t frames) {
    std::vector<float> x(2 * frames);
    for (std::size_t i = 0; i < frames; ++i)
        x[2 * i] = x[2 * i + 1] = static_cast<float>(level * std::sin(2.0 * 3.141592653589793 * hz * i / kRate));
    return x;
}

// Feeds `in` in blocks of 1024, at `speed` up to `change` frames and at normal speed after, then lets everything out.
std::vector<float> run(TimeStretch& t, const std::vector<float>& in, double speed, std::size_t change) {
    std::vector<float> all, out(2 * 16384);
    const std::size_t frames = in.size() / 2;
    for (std::size_t at = 0; at < frames; at += 1024) {
        const std::size_t n = std::min<std::size_t>(1024, frames - at);
        const std::size_t made = t.process(in.data() + 2 * at, n, at < change ? speed : 1.0, out.data(), 16384);
        all.insert(all.end(), out.begin(), out.begin() + 2 * made);
    }
    const std::size_t made = t.process(nullptr, 0, 1.0, out.data(), 16384);
    all.insert(all.end(), out.begin(), out.begin() + 2 * made);
    return all;
}

void stretching() {
    const auto in = tone(440, 1.5, 4 * kRate);
    {
        TimeStretch t(kRate);
        check(run(t, in, 1.0, in.size()) == in, "normal speed changes nothing");
    }
    for (double speed : {0.5, 0.75, 1.25, 2.0}) {
        TimeStretch t(kRate);
        std::vector<float> out(2 * 16384), all;
        for (std::size_t at = 0; at + 1024 <= in.size() / 2; at += 1024) {
            const std::size_t made = t.process(in.data() + 2 * at, 1024, speed, out.data(), 16384);
            all.insert(all.end(), out.begin(), out.begin() + 2 * made);
        }
        const double frames = all.size() / 2.0, ratio = 4.0 * kRate / frames;
        check(std::fabs(ratio / speed - 1.0) < 0.04, "plays at the speed asked for", ratio);
        check(std::fabs(t.sourcePosition() / frames / speed - 1.0) < 0.02, "says where in the song it is");
        int crossings = 0;
        double top = 0.0, jump = 0.0;
        for (std::size_t i = 1; i < all.size() / 2; ++i) {
            if (all[2 * i - 2] < 0.0f && all[2 * i] >= 0.0f) ++crossings;
            top = std::max(top, static_cast<double>(std::fabs(all[2 * i])));
            jump = std::max(jump, static_cast<double>(std::fabs(all[2 * i] - all[2 * i - 2])));
        }
        check(std::fabs(crossings / (frames / kRate) - 440.0) < 5.0, "keeps the pitch", crossings / (frames / kRate));
        check(top > 1.4 && top < 1.51, "peaks past full scale come through unclipped", top);
        check(jump < 0.1, "has no clicks", jump);
    }
    {
        TimeStretch t(kRate);
        const auto all = run(t, in, 1.5, 2 * kRate);
        double jump = 0.0;
        for (std::size_t i = 1; i < all.size() / 2; ++i)
            jump = std::max(jump, static_cast<double>(std::fabs(all[2 * i] - all[2 * i - 2])));
        check(jump < 0.1, "going back to normal speed does not click", jump);
        check(std::equal(in.end() - 2 * kRate, in.end(), all.end() - 2 * kRate), "and is exact again, to the last sample");
    }
}

// The wet part alone, after a short burst.
std::vector<float> tail(float size, double hz) {
    RoomReverb room(kRate);
    room.setParameter(0, size);
    room.setParameter(2, 1.0);
    room.setEnabled(true);
    std::vector<float> warm(2 * kRate / 2, 0.0f);
    room.process(warm.data(), kRate / 2);
    auto x = tone(hz, 0.5, 9600);
    for (std::size_t i = 0; i < 9600; ++i) {  // faded in and out, so the burst is only its own note
        const float w = static_cast<float>(0.5 - 0.5 * std::cos(2.0 * 3.141592653589793 * i / 9600));
        x[2 * i] *= w;
        x[2 * i + 1] *= w;
    }
    x.resize(2 * 4 * kRate, 0.0f);
    room.process(x.data(), 4 * kRate);
    return x;
}
double energy(const std::vector<float>& x, double from, double to) {
    double sum = 0.0;
    for (std::size_t i = static_cast<std::size_t>(from * kRate); i < static_cast<std::size_t>(to * kRate); ++i)
        sum += static_cast<double>(x[2 * i]) * x[2 * i] + static_cast<double>(x[2 * i + 1]) * x[2 * i + 1];
    return std::sqrt(sum / ((to - from) * kRate));
}

void reverberating() {
    const auto room = tail(0.2f, 800), hall = tail(0.7f, 800), arena = tail(1.0f, 800), bass = tail(0.7f, 40);
    const double r = energy(room, 1.0, 1.5), h = energy(hall, 1.0, 1.5), a = energy(arena, 1.0, 1.5);
    check(h > 4.0 * r && a > 1.3 * h, "bigger places ring longer", h / r);
    check(energy(arena, 3.5, 4.0) < 0.1 * energy(arena, 0.1, 0.6), "even the arena dies away");
    check(energy(bass, 0.2, 0.7) < 0.35 * energy(hall, 0.2, 0.7), "deep bass mostly stays dry", energy(bass, 0.2, 0.7) / energy(hall, 0.2, 0.7));
    double both = 0.0, left = 0.0, right = 0.0;
    for (std::size_t i = kRate / 5; i < kRate; ++i) {
        both += static_cast<double>(hall[2 * i]) * hall[2 * i + 1];
        left += static_cast<double>(hall[2 * i]) * hall[2 * i];
        right += static_cast<double>(hall[2 * i + 1]) * hall[2 * i + 1];
    }
    check(std::fabs(both / std::sqrt(left * right)) < 0.4, "the two ears hear different rooms", both / std::sqrt(left * right));

    // Level on steady noise, against the music going in.
    RoomReverb loud(kRate);
    loud.setParameter(0, 0.7);
    loud.setParameter(2, 1.0);
    loud.setEnabled(true);
    std::vector<float> x(2 * 3 * kRate);
    unsigned seed = 1;
    for (std::size_t i = 0; i < x.size() / 2; ++i) {
        seed = seed * 1664525u + 1013904223u;
        x[2 * i] = x[2 * i + 1] = (static_cast<float>(seed >> 8) / 8388608.0f - 1.0f) * 0.3f;
    }
    auto wet = x;
    loud.process(wet.data(), wet.size() / 2);
    for (std::size_t i = 0; i < x.size(); ++i) wet[i] -= x[i];
    const double level = energy(wet, 1.0, 3.0) / energy(x, 1.0, 3.0);
    check(level > 0.4 && level < 1.2, "full amount is clearly heard without drowning the music", level);
}
}  // namespace

int main() {
    stretching();
    reverberating();
    return failures == 0 ? 0 : 1;
}
