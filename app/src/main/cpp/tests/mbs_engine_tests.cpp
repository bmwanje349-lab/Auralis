// Checks the MBS engines against the numbers measured from the native library.
#include "mbs/mbs_engine.h"

#include <algorithm>
#include <cmath>
#include <utility>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <limits>
#include <random>
#include <vector>

using namespace mbs;
using auralis::EqFilterType;

static int failures = 0;
#define CHECK(x) do { if (!(x)) { std::printf("FAIL line %d: %s\n", __LINE__, #x); ++failures; } } while (0)

// The report prints Float32 values to 9 significant digits.
static bool same(float a, double expected) {
    return std::fabs(static_cast<double>(a) - expected) <= std::fabs(expected) * 6.0e-8;
}

static void constants() {
    const float k = kMillibelToLog2;
    std::uint32_t bits = 0;
    std::memcpy(&bits, &k, 4);
    CHECK(bits == 0x3AD9B4B5u);
}

static void master() {
    MasterVolume m;
    const struct { float mb; double target; double ceiling; } rows[] = {
        {-9601, 0.0, 999.999939}, {-9600, 0.0, 999.999939}, {-9599, 0.0000158671883, 999.999939},
        {-6000, 0.000999999465, 999.999939}, {-5999, 0.00100115163, 998.84967},
        {-600, 0.501187205, 1.99526238}, {0, 1.0, 1.0}, {1000, 3.16227794, 0.316227734}};
    for (const auto& r : rows) {
        m.setMillibels(r.mb, true);
        CHECK(same(m.target(), r.target));
        CHECK(same(m.limiterCeiling(), r.ceiling));
    }
    m.setMillibels(1001, true);
    CHECK(m.millibels() == 1000.0f);
}

static void ramp() {
    std::vector<float> x(32, 1.0f);
    GainRamp r;
    r.set(0.5f, true);
    r.set(1.0f, false);
    r.apply(x.data(), 16);
    const float expected[4] = {0.5f, 0.625f, 0.75f, 0.875f};
    for (int i = 0; i < 16; ++i) CHECK(x[2 * i] == expected[i / 4] && x[2 * i + 1] == expected[i / 4]);
    CHECK(r.current == 1.0f);
    for (int frames : {1, 2, 3, 4, 5, 7, 8, 16, 31}) {
        std::vector<float> y(static_cast<std::size_t>(frames) * 2, 1.0f);
        r.set(0.25f, true);
        r.set(0.9f, false);
        r.apply(y.data(), static_cast<std::size_t>(frames));
        const float d = (0.9f - 0.25f) / static_cast<float>(frames);
        const int grouped = frames / 4 * 4;
        for (int i = 0; i < frames; ++i) {
            const int step = i < grouped ? i / 4 * 4 : i;
            CHECK(std::fabs(y[2 * i] - (0.25f + static_cast<float>(step) * d)) < 2.0e-7f);
        }
        CHECK(r.current == 0.9f);
    }
}

static void track() {
    TrackGain t;
    CHECK(t.targetGain(0) == millibelsToGain(-600.0f));  // UI default applies from the start
    t.setNoDvcMb(0);
    const float in[6] = {-0.2f, 0.0f, 0.25f, 0.5f, 1.0f, 1.2f};
    const float out[6] = {0.0f, 0.0f, 0.25f, 0.5f, 1.0f, 1.0f};
    for (int i = 0; i < 6; ++i) {
        t.setVolume(0, in[i], true);
        CHECK(t.targetGain(0) == out[i]);
    }
    // No-DVC: out-of-range values keep the previous one.
    for (float v : {-2400.0f, -1000.0f, -705.0f, -704.0f, -600.0f, -50.0f, 0.0f}) {
        t.setNoDvcMb(v);
        CHECK(t.noDvcMb() == v);
    }
    t.setNoDvcMb(-600);
    t.setNoDvcMb(-2401);
    t.setNoDvcMb(1);
    CHECK(t.noDvcMb() == -600.0f);
    t.setVolume(0, 1.0f, true);
    t.setEqPreampMb(-300);
    t.setReplayGainMb(0, -700, true);
    CHECK(t.targetGain(0) == millibelsToGain(-1600.0f));
    t.setDvcActive(true);
    CHECK(t.targetGain(0) == millibelsToGain(-1000.0f));
    CHECK(t.targetGain(1) == millibelsToGain(-300.0f));  // second slot is independent
}

static void smoothEq() {
    CHECK(same(smoothEqFactors(-299, true).main, 14.99166775));
    CHECK(smoothEqFactors(-300, true).main == 15.0f);
    CHECK(smoothEqFactors(-301, true).main == 15.0f);
    CHECK(smoothEqFactors(-299, false).main == 15.0f);
    CHECK(same(smoothEqFactors(300, true).main, 10.00000095));
    CHECK(smoothEqFactors(-300, true).second == 22.5f);
    CHECK(smoothEqScale(3, -1, 0, true) == 0.0f);
    CHECK(smoothEqScale(1, 0, 0, true) == smoothEqFactors(0, true).main);
    CHECK(smoothEqScale(0, 2, 0, true) == smoothEqFactors(0, true).main);
    CHECK(smoothEqScale(0, 0, 0, true) == smoothEqFactors(0, true).second);
    CHECK(smoothEqScale(0, 0, -300, true) == 22.5f);
}

static void kernelParity() {
    // The report's grid: 34,398 cases against the kernel already proven bit-identical.
    long cases = 0, mismatches = 0;
    for (int type = 0; type < 6; ++type)
        for (int sr : {8000, 22050, 44100, 48000, 88200, 96000, 192000})
            for (int f : {1, 20, 31, 63, 100, 250, 1000, 4000, 10000, 16000, 20000, 22000, 24000})
                for (double q : {0.1, 0.5, 0.707, 1.0, 2.0, 4.5, 12.0})
                    for (double g : {-15.0, -12.3, -6.0, -1.0, 0.0, 0.5, 3.0, 9.9, 15.0}) {
                        auralis::BiquadCoefficients a{}, b{};
                        const auto t = static_cast<EqFilterType>(type);
                        const bool okA = auralis::calculateBiquad(sr, f, t, q, g, a);
                        const bool okB = eqKernel(sr, f, t, static_cast<float>(q), static_cast<float>(g), b);
                        ++cases;
                        if (okA != okB || std::memcmp(&a, &b, sizeof a) != 0) ++mismatches;
                    }
    CHECK(cases == 34398 * 1);
    CHECK(mismatches == 0);
}

static void eqOrderAndModes() {
    ParametricEq eq(48000);
    auto band = [](int raw, int key) {
        EqDescriptor d;
        d.rawType = raw;
        d.sortKey = key;
        return d;
    };
    eq.configure({band(3, 5), band(2, 9), band(1, 7), band(0, 8), band(6, 1), band(7, 0)});
    CHECK(eq.size() == 5);  // raw type 7 rejected
    const int order[5] = {1, 0, 2, 6, 3};
    for (std::size_t i = 0; i < 5; ++i) CHECK(eq.descriptor(i).rawType == order[i]);

    EqDescriptor bad;
    bad.q = 12.5f;
    eq.configure({bad});
    CHECK(eq.size() == 0);
    eq.configure(std::vector<EqDescriptor>(2000));
    CHECK(eq.size() == 1024);

    for (int mode = 0; mode < 4; ++mode) {
        ParametricEq one(48000);
        EqDescriptor d;
        d.gain = 1.0f;
        d.mode = mode;
        one.configure({d});
        std::vector<float> x(128, 0.1f);
        one.process(x.data(), 64);
        CHECK((x[0] != 0.1f) == (mode == 0 || mode == 1));
        CHECK((x[1] != 0.1f) == (mode == 0 || mode == 2));
    }
}

static void replayGainPolicy() {
    Engine e(48000);
    e.setNoDvcMb(0);
    auralis::ReplayGainMetadata tags{};
    e.setReplayGain(0, 0, -500, 200);
    tags.trackAvailable = true;
    tags.trackGainDb = -6.0;
    e.setTrackTags(0, tags, true);
    CHECK(e.trackGain().targetGain(0) == 1.0f);                        // type None
    e.setReplayGain(1, 0, -500, 200);
    e.setTrackTags(0, {}, true);
    CHECK(e.trackGain().targetGain(0) == millibelsToGain(-500.0f));    // no tags: default, no preamp
    e.setTrackTags(0, tags, true);
    CHECK(e.trackGain().targetGain(0) == millibelsToGain(-400.0f));    // album source, track fallback
    e.setReplayGain(2, 1, 0, 1600);
    tags.trackPeakLinear = 1.0;
    e.setTrackTags(0, tags, true);
    CHECK(e.trackGain().targetGain(0) == 1.0f);                        // +1000 mB capped by peak 1.0
    tags.trackPeakLinear = std::numeric_limits<double>::infinity();
    e.setTrackTags(0, tags, true);
    CHECK(e.trackGain().targetGain(0) == 0.0f);                        // native caps to -infinity
    e.setReplayGain(0, 0, 0, 0);
    CHECK(e.trackGain().targetGain(0) == 1.0f);                        // settings re-apply to loaded tags
}

struct Order { std::vector<int>* log; int id; };
static void record(void* c, float*, std::size_t) {
    auto* o = static_cast<Order*>(c);
    o->log->push_back(o->id);
}

static void pluginOrder() {
    std::vector<int> log;
    Order a{&log, 1}, b{&log, 2}, c{&log, 3}, d{&log, 4};
    PluginGraph g;
    CHECK(g.add({5, 1u, record, &a}));
    CHECK(g.add({9, 0u, record, &b}));
    CHECK(g.add({-3, 1u, record, &c}));
    CHECK(g.add({2, 0u, record, &d}));
    float x[2] = {};
    g.process(x, 1);
    CHECK((log == std::vector<int>{4, 2, 3, 1}));
}

static void wholeEngine() {
    Engine e(48000);
    e.setNoDvcMb(0);
    std::vector<float> x(2048), ref;
    std::mt19937 rng(1);
    std::uniform_real_distribution<float> u(-0.9f, 0.9f);
    for (float& v : x) v = u(rng);
    ref = x;
    e.process(x.data(), 1024);
    CHECK(x == ref);  // everything neutral: bit exact

    Engine defaults(48000);  // untouched engine plays 6 dB down, like MBS without DVC
    std::vector<float> quiet = ref;
    defaults.process(quiet.data(), 1024);
    for (std::size_t i = 0; i < quiet.size(); ++i) CHECK(quiet[i] == ref[i] * millibelsToGain(-600.0f));

    // Master sits before StereoWide and the hard limiter keeps the output in range.
    e.setMasterMb(1000, true);
    e.stereoWide().configure(true, 100);
    for (int block = 0; block < 20; ++block) {
        x = ref;
        e.process(x.data(), 1024);
        for (float v : x) CHECK(std::isfinite(v));
    }
    float peak = 0.0f;
    for (float v : x) peak = std::max(peak, std::fabs(v));
    CHECK(peak <= 1.01f);

    // Crossfade: two slots at half volume add back to the original.
    Engine two(48000);
    two.setNoDvcMb(0);
    two.setTrackVolume(0, 0.5f, true);
    two.setTrackVolume(1, 0.5f, true);
    x = ref;
    std::vector<float> incoming = ref;
    two.process(x.data(), 1024, incoming.data());
    CHECK(x == ref);
}

// A steady tone on the left and `rightShare` of it on the right; returns each channel's level once settled.
std::pair<double, double> levels(Engine& e, double hz, double rightShare) {
    std::vector<float> x(2 * 1024);
    double left = 0.0, right = 0.0;
    for (int block = 0; block < 40; ++block) {
        for (int i = 0; i < 1024; ++i) {
            const double v = 0.25 * std::sin(2.0 * 3.14159265358979 * hz * (block * 1024 + i) / 48000.0);
            x[2 * i] = static_cast<float>(v);
            x[2 * i + 1] = static_cast<float>(v * rightShare);
        }
        e.process(x.data(), 1024);
        if (block < 20) continue;
        for (int i = 0; i < 1024; ++i) {
            left = std::max(left, static_cast<double>(std::fabs(x[2 * i])));
            right = std::max(right, static_cast<double>(std::fabs(x[2 * i + 1])));
        }
    }
    return {left / 0.25, right / 0.25};
}

void widenerAndCrossfeed() {
    auto engine = [](bool wide, bool feed) {
        Engine e(48000);
        e.setNoDvcMb(0);
        e.stereoWide().configure(wide, 100);
        e.crossfeed().configure(feed, 100);
        return e;
    };
    // Full width is 3x the difference between the channels: -L/+L measures it directly.
    Engine low = engine(true, false), mid = engine(true, false), high = engine(true, false);
    const double at40 = levels(low, 40, -1).first, at200 = levels(mid, 200, -1).first, at2k = levels(high, 2000, -1).first;
    std::printf("widener side gain: 40 Hz %.3f, 200 Hz %.3f, 2 kHz %.3f\n", at40, at200, at2k);
    CHECK(at40 < 1.06);
    CHECK(at200 > 1.5 && at200 < 2.0);
    CHECK(at2k > 2.95 && at2k < 3.05);
    Engine centre = engine(true, true);
    CHECK(std::fabs(levels(centre, 60, 1).first - 1.0) < 1e-5);  // the centre passes unchanged

    Engine bass = engine(false, true), treble = engine(false, true);
    const auto lowPair = levels(bass, 60, 0), highPair = levels(treble, 7300, 0);
    std::printf("crossfeed, left only: 60 Hz L %.3f R %.3f, 7.3 kHz L %.3f R %.3f\n", lowPair.first, lowPair.second,
                highPair.first, highPair.second);
    CHECK(lowPair.second > 0.33 && lowPair.second < 0.37 && lowPair.first > 0.63 && lowPair.first < 0.67);
    CHECK(highPair.second < 0.05 && highPair.first > 0.95);
}

int main() {
    widenerAndCrossfeed();
    constants();
    master();
    ramp();
    track();
    smoothEq();
    kernelParity();
    eqOrderAndModes();
    replayGainPolicy();
    pluginOrder();
    wholeEngine();
    std::printf(failures == 0 ? "mbs engines: all checks passed\n" : "mbs engines: %d failures\n", failures);
    return failures == 0 ? 0 : 1;
}
