#include "bass_tone.h"

#include <algorithm>
#include <cmath>

namespace auralis {

namespace {

constexpr double kPi = 3.14159265358979323846;
// Below this the slider counts as zero: nothing is audible and the stage can be skipped entirely.
constexpr double kSilentAmount = 0.001;

BassToneCoefficients peaking(double fs, double hz, double q, double gainDb) noexcept {
    const double w0 = 2.0 * kPi * std::min(hz, fs * 0.45) / fs;
    const double cw = std::cos(w0);
    const double alpha = std::sin(w0) / (2.0 * q);
    const double A = std::pow(10.0, gainDb / 40.0);
    const double a0 = 1.0 + alpha / A;
    BassToneCoefficients c;
    c.b0 = (1.0 + alpha * A) / a0;
    c.b1 = (-2.0 * cw) / a0;
    c.b2 = (1.0 - alpha * A) / a0;
    c.a1 = c.b1;
    c.a2 = (1.0 - alpha / A) / a0;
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

void BassTone::configure(bool enabled, double amount) noexcept {
    enabled_ = enabled;
    requestedAmount_ = std::isfinite(amount) ? std::clamp(amount, 0.0, 1.0) : 0.0;
    design();
}

void BassTone::design() noexcept {
    double a = enabled_ ? requestedAmount_ : 0.0;
    if (a < kSilentAmount) a = 0.0;
    amount_ = a;

    for (std::size_t i = 0; i < kBandCount; ++i) {
        // The slider scales every band linearly, each towards its own maximum.
        const double g = std::min(a * kBandMaxDb[i], kMaxBandDb);
        bandDb_[i] = g;
        if (a > 0.0) stages_[i].c = peaking(sampleRate_, kBandHz[i], kBandQ, g);
    }
    // A stage that stays on keeps its memory while it is re-tuned, so turning the knob never clicks.
    // A stage that comes on starts from silence, and one that goes off is forgotten.
    const bool want = a > 0.0;
    anyActive_ = want;
    for (Stage& s : stages_) {
        if (want != s.active) { s.lz1 = s.lz2 = s.rz1 = s.rz2 = 0.0; }
        s.active = want;
    }
}

void BassTone::process(float* x, std::size_t frames) noexcept {
    if (x == nullptr || frames == 0 || !anyActive_) return;
    for (std::size_t i = 0; i < frames; ++i) {
        double l = static_cast<double>(x[2 * i]);
        double r = static_cast<double>(x[2 * i + 1]);
        for (Stage& s : stages_) {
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
    if (!anyActive_) return 0.0;
    double db = 0.0;
    for (const Stage& s : stages_) db += magnitudeDb(s.c, frequencyHz, sampleRate_);
    return db;
}

} // namespace auralis
