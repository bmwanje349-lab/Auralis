#include "bass_tone.h"

#include <algorithm>
#include <cmath>

namespace auralis {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr double kButterworthQ = 0.70710678118654752;
// Below this the setting counts as zero: nothing is audible and the stage can be skipped entirely.
constexpr double kSilentDb = 0.05;

struct Trig {
    double cw, alpha;
};

Trig trig(double fs, double hz, double q) noexcept {
    const double w0 = 2.0 * kPi * std::min(hz, fs * 0.45) / fs;
    return {std::cos(w0), std::sin(w0) / (2.0 * q)};
}

BassToneCoefficients highPass(double fs, double hz, double q) noexcept {
    const Trig t = trig(fs, hz, q);
    const double a0 = 1.0 + t.alpha;
    BassToneCoefficients c;
    c.b0 = ((1.0 + t.cw) * 0.5) / a0;
    c.b1 = (-(1.0 + t.cw)) / a0;
    c.b2 = c.b0;
    c.a1 = (-2.0 * t.cw) / a0;
    c.a2 = (1.0 - t.alpha) / a0;
    return c;
}

BassToneCoefficients lowShelf(double fs, double hz, double q, double gainDb) noexcept {
    const Trig t = trig(fs, hz, q);
    const double A = std::pow(10.0, gainDb / 40.0);
    const double beta = 2.0 * std::sqrt(A) * t.alpha;
    const double a0 = (A + 1.0) + (A - 1.0) * t.cw + beta;
    BassToneCoefficients c;
    c.b0 = (A * ((A + 1.0) - (A - 1.0) * t.cw + beta)) / a0;
    c.b1 = (2.0 * A * ((A - 1.0) - (A + 1.0) * t.cw)) / a0;
    c.b2 = (A * ((A + 1.0) - (A - 1.0) * t.cw - beta)) / a0;
    c.a1 = (-2.0 * ((A - 1.0) + (A + 1.0) * t.cw)) / a0;
    c.a2 = ((A + 1.0) + (A - 1.0) * t.cw - beta) / a0;
    return c;
}

BassToneCoefficients peaking(double fs, double hz, double q, double gainDb) noexcept {
    const Trig t = trig(fs, hz, q);
    const double A = std::pow(10.0, gainDb / 40.0);
    const double a0 = 1.0 + t.alpha / A;
    BassToneCoefficients c;
    c.b0 = (1.0 + t.alpha * A) / a0;
    c.b1 = (-2.0 * t.cw) / a0;
    c.b2 = (1.0 - t.alpha * A) / a0;
    c.a1 = c.b1;
    c.a2 = (1.0 - t.alpha / A) / a0;
    return c;
}

double magnitudeDb(const BassToneCoefficients& c, double hz, double fs) noexcept {
    const double w = 2.0 * kPi * hz / fs;
    const double cr = std::cos(w), ci = -std::sin(w);
    const double cr2 = std::cos(2.0 * w), ci2 = -std::sin(2.0 * w);
    const double nr = c.b0 + c.b1 * cr + c.b2 * cr2;
    const double ni = c.b1 * ci + c.b2 * ci2;
    const double dr = 1.0 + c.a1 * cr + c.a2 * cr2;
    const double di = c.a1 * ci + c.a2 * ci2;
    const double den = dr * dr + di * di;
    if (den <= 0.0) return 0.0;
    return 20.0 * std::log10(std::max(std::sqrt((nr * nr + ni * ni) / den), 1.0e-15));
}

} // namespace

void BassTone::prepare(int sampleRate) noexcept {
    sampleRate_ = static_cast<double>(std::max(8000, sampleRate));
    for (Stage& s : stages_) s = Stage{};
    anyActive_ = false;
    design();
}

void BassTone::configure(bool enabled, double gainDb) noexcept {
    enabled_ = enabled;
    requestedDb_ = std::isfinite(gainDb) ? std::clamp(gainDb, -kMaxDb, kMaxDb) : 0.0;
    design();
}

void BassTone::design() noexcept {
    double g = enabled_ ? requestedDb_ : 0.0;
    if (std::fabs(g) < kSilentDb) g = 0.0;
    gainDb_ = g;

    std::array<bool, kStageCount> want{};
    if (g > 0.0) {
        const double t = g / kMaxDb;
        stages_[kSubsonic].c = highPass(sampleRate_, kSubsonicLowHz + kSubsonicSpanHz * t, kButterworthQ);
        stages_[kBody].c = lowShelf(sampleRate_, kBodyHz, kBodyQ, kBodyShare * g);
        stages_[kThud].c = peaking(sampleRate_, kThudHz, kThudQ, kThudShare * g);
        stages_[kWeight].c = peaking(sampleRate_, kWeightHz, kWeightQ, kWeightShare * g);
        want = {true, true, true, true};
    } else if (g < 0.0) {
        // The conventional bass control: one shelf, the same corner and slope as the body of the boost.
        stages_[kBody].c = lowShelf(sampleRate_, kBodyHz, kBodyQ, g);
        want[kBody] = true;
    }
    // A stage that stays on keeps its memory while it is re-tuned, so turning the knob never clicks.
    // A stage that comes on starts from silence, and one that goes off is forgotten.
    anyActive_ = false;
    for (std::size_t i = 0; i < kStageCount; ++i) {
        Stage& s = stages_[i];
        if (want[i] != s.active) { s.lz1 = s.lz2 = s.rz1 = s.rz2 = 0.0; }
        s.active = want[i];
        anyActive_ = anyActive_ || s.active;
    }
}

void BassTone::process(float* x, std::size_t frames) noexcept {
    if (x == nullptr || frames == 0 || !anyActive_) return;
    for (std::size_t i = 0; i < frames; ++i) {
        double l = static_cast<double>(x[2 * i]);
        double r = static_cast<double>(x[2 * i + 1]);
        for (Stage& s : stages_) {
            if (!s.active) continue;
            const BassToneCoefficients& c = s.c;
            const double yl = c.b0 * l + s.lz1;
            s.lz1 = c.b1 * l - c.a1 * yl + s.lz2;
            s.lz2 = c.b2 * l - c.a2 * yl;
            l = yl;
            const double yr = c.b0 * r + s.rz1;
            s.rz1 = c.b1 * r - c.a1 * yr + s.rz2;
            s.rz2 = c.b2 * r - c.a2 * yr;
            r = yr;
        }
        x[2 * i] = static_cast<float>(l);
        x[2 * i + 1] = static_cast<float>(r);
    }
}

double BassTone::responseDb(double frequencyHz) const noexcept {
    double db = 0.0;
    for (const Stage& s : stages_) {
        if (s.active) db += magnitudeDb(s.c, frequencyHz, sampleRate_);
    }
    return db;
}

} // namespace auralis
