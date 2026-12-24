#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>
#include "bass_boost.h"
#include "bass_tone.h"
#include "room_reverb.h"

namespace mbs { class Engine; }

namespace auralis {

// Ten equalizer bands, then bass and treble, then the listener's own Fine tuning bands.
constexpr int kReservedEqBands = 12;
constexpr int kMaxCustomEqBands = 64;
constexpr int kMaxEqBands = kReservedEqBands + kMaxCustomEqBands;
constexpr int kChunkFrames = 1024;
constexpr int kQueueSlots = 8;
// The queue behind the DSP holds audio that already has its effects, so every block in it delays a slider change.
constexpr int kOutputQueueSlots = 2;
// The queue in front of the DSP holds decoded audio that has not been processed yet, so it can be deep without
// delaying any change of sound setting (the equalizer is applied after it). Over a second of decoded music waits
// here, so a stall in decoding (the phone busy with another app or the network) is covered without a gap.
constexpr int kInputQueueSlots = 48;

enum class EqFilterType : int { LowPass = 0, HighPass = 1, BandPass = 2, Peaking = 3, LowShelf = 4, HighShelf = 5 };


enum class ResamplerMode : int { Fast = 0x11, Balanced = 0x1F };

enum class DitherMode : int {
    None = 1, Rectangular = 2, Triangular = 3, TriangularHighPass = 4,
    NoiseShapingFWeighted = 5, ModifiedEWeighted = 6, ImprovedEWeighted = 7,
    Shibata = 8, LowShibata = 9
};

struct BiquadCoefficients {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
};

struct BiquadState {
    double z1 = 0.0, z2 = 0.0;
    double process(double x, const BiquadCoefficients& c) noexcept;
    void reset() noexcept { z1 = 0.0; z2 = 0.0; }
};

bool calculateBiquad(int sampleRate, int frequencyHz, EqFilterType type,
                     double q, double gainDb, BiquadCoefficients& out) noexcept;
double evaluateBiquadMagnitudeDb(const BiquadCoefficients& c, double frequencyHz,
                                  double sampleRate) noexcept;

struct EqBand {
    bool enabled = false;
    EqFilterType type = EqFilterType::Peaking;
    int frequencyHz = 1000;
    double q = 1.0;
    double gainDb = 0.0;
    int channel = 0; // Auralis-local: 0=both, 1=left, 2=right; MBS's numeric mapping is not established
    BiquadCoefficients coefficients{};
    BiquadState left{}, right{};
};

struct ReplayGainMetadata {
    bool albumAvailable = false;
    bool trackAvailable = false;
    double albumGainDb = 0.0;
    double albumPeakLinear = 0.0;
    double trackGainDb = 0.0;
    double trackPeakLinear = 0.0;
};

class ReplayGain {
public:
    // Recovered preference values: type 0=None, 1=Apply, 2=Apply Peak; source 0=Album, 1=Track.
    void configure(int type, int source, int defaultGainMb, int preampMb) noexcept;
    double linearGain(const ReplayGainMetadata& metadata) const noexcept;
    // MBS slot-gain routine 0x320348: the applied gain in millibels, computed in Float32.
    float appliedMillibels(const ReplayGainMetadata& metadata) const noexcept;
    static double dbToLinear(double db) noexcept;
    static double millibelsToLinear(double millibels) noexcept;
private:
    int type_ = 0;
    int source_ = 0;
    int defaultGainMb_ = 0;
    int preampMb_ = 0;
};

class StereoWide {
public:
    void configure(bool enabled, double sliderPercent) noexcept;
    void process(float* interleavedStereo, std::size_t frames) const noexcept;
    void process(double* interleavedStereo, std::size_t frames) const noexcept;
    // MBS stores the normalized width gain in its native Float32 context.
    // Return double for the public diagnostic API without changing that storage precision.
    double sideGain() const noexcept { return static_cast<double>(sideGain_); }
    bool active() const noexcept { return enabled_ && widthActive_; }
    bool sameAs(const StereoWide& o) const noexcept {
        const bool on = enabled_ && widthActive_, otherOn = o.enabled_ && o.widthActive_;
        return on == otherOn && (!on || sideGain_ == o.sideGain_);
    }
private:
    bool enabled_ = false;
    // MBS's parameter handler sets DSPI flag 0x04 only when the clamped
    // normalized width is not exactly zero, even if g = fma(2,p,1) rounds to 1.0f.
    bool widthActive_ = false;
    float sideGain_ = 1.0f;
};

// Headphone crossfeed: a little of each side's low notes reaches the other ear, as with speakers in a room.
// Only the difference between the channels is touched, so anything in the centre passes unchanged.
class Crossfeed {
public:
    void configure(bool enabled, double sliderPercent) noexcept;
    bool active() const noexcept { return amount_ > 0.0f; }
    float amount() const noexcept { return amount_; }
    bool sameAs(const Crossfeed& o) const noexcept { return amount_ == o.amount_; }
private:
    float amount_ = 0.0f;  // share of the opposite channel's low notes, 0 when off
};

// Native DSPI Balance: positive values attenuate left, negative values attenuate right.
class Balance {
public:
    void configure(bool enabled, double normalized) noexcept;
    void process(float* interleavedStereo, std::size_t frames) const noexcept;
    double normalized() const noexcept { return balance_; }
    double leftGain() const noexcept { return leftGain_; }
    double rightGain() const noexcept { return rightGain_; }
    bool sameAs(const Balance& o) const noexcept {
        const double l = enabled_ ? leftGain_ : 1.0, r = enabled_ ? rightGain_ : 1.0;
        return l == (o.enabled_ ? o.leftGain_ : 1.0) && r == (o.enabled_ ? o.rightGain_ : 1.0);
    }
private:
    bool enabled_ = false;
    double balance_ = 0.0;
    double leftGain_ = 1.0;
    double rightGain_ = 1.0;
};

// Native DSPI Mono uses (L+R)/2 for both output channels.
class Mono {
public:
    void configure(bool enabled) noexcept { enabled_ = enabled; }
    void process(float* interleavedStereo, std::size_t frames) const noexcept;
    bool enabled() const noexcept { return enabled_; }
    bool sameAs(const Mono& o) const noexcept { return enabled_ == o.enabled_; }
private:
    bool enabled_ = false;
};

class AuralisDsp {
public:
    explicit AuralisDsp(int sampleRate);
    ~AuralisDsp();
    void setNoDvcMb(int millibels) noexcept;
    void setLimiter(bool enabled) noexcept;
    void setStereoWide(bool enabled, double sliderPercent) noexcept;
    void setCrossfeed(bool enabled, double sliderPercent) noexcept;
    void setBalance(bool enabled, double normalized) noexcept;
    void setMono(bool enabled) noexcept;
    void setBassBoost(bool enabled, double amount) noexcept;
    // The Bass knob of the equalizer page, 0..1. The filter itself (BassTone) sits in front of this chain, in
    // AudioPipeline. Here the knob switches on Muso's limiter and counts as part of the equalizer curve.
    void setBassTone(bool enabled, double amount) noexcept;
    void setReverbEnabled(bool enabled) noexcept;
    void setReverbParameter(int index, double value) noexcept;
    bool setEqBand(int index, bool enabled, int type, int frequencyHz, double q,
                   double gainDb, int channel) noexcept;
    void setReplayGain(int type, int source, int defaultGainMb, int preampMb) noexcept;
    void setReplayGainMetadata(const ReplayGainMetadata& metadata) noexcept;
    void setEqPreampDb(double db) noexcept;
    // Volume match: when the equalizer curve would make music quieter, add back what it removed.
    void setEqVolumeMatch(bool enabled) noexcept;
    // Extra loudness applied after the equalizer; AudioPipeline limits the peaks at the output.
    void setVolumeBoostDb(double db) noexcept;
    double volumeBoostDb() const noexcept { return volumeBoostDb_; }
    double eqMatchGainDb() const noexcept;
    void setMasterGainDb(double db) noexcept;
    void process(float* interleavedStereo, std::size_t frames) noexcept;
    double stereoSideGain() const noexcept;
    double balanceLeftGain() const noexcept;
    double balanceRightGain() const noexcept;
private:
    static void insertStage(void* self, float* x, std::size_t frames);
    void insert(float* x, std::size_t frames) noexcept;
    std::unique_ptr<mbs::Engine> engine_;
    int sampleRate_;
    std::array<EqBand, kMaxEqBands> bands_{};
    // A band that was changed while music plays: how it sounded before, still running while the new one fades in.
    static constexpr std::size_t kEqFadeFrames = 512;
    std::array<EqBand, kMaxEqBands> fadingFrom_{};
    std::array<std::size_t, kMaxEqBands> fadeLeft_{};
    BassBoost bassBoost_{};
    MusoLimiter bassLimiter_{};
    double bassAmount_ = 0.0;
    RoomReverb reverb_;
    bool eqVolumeMatch_ = false;
    bool eqMatchDirty_ = false;
    double eqMatchDb_ = 0.0;
    double volumeBoostDb_ = 0.0;
    double postGain_ = 1.0;
    bool processedOnce_ = false;
    void updateEqMatch() noexcept;
};

// Gives back the No-DVC headroom whenever the sound does not need it. Everything before this runs exactly as it did,
// with the headroom taken off; here the level is raised by the same amount again, except around peaks that would then
// go over the ceiling. So nothing is ever quieter than with the fixed headroom, and music with room to spare is at
// full level. The ceiling rises with the Volume boost: what the boost pushes over full scale still goes on.
class HeadroomReturn {
public:
    void prepare(int sampleRate) noexcept;
    void process(float* interleavedStereo, std::size_t frames, float mostGain, float ceiling) noexcept;
private:
    std::array<float, kChunkFrames> wanted_{};
    double sampleRate_ = 48000.0;
    double release_ = 0.0;
    float gain_ = 1.0e9f;
    int held_ = 0;
};

// Lock-free single-producer/single-consumer queue. Storage is allocated once during engine setup.
class AudioRing {
public:
    explicit AudioRing(std::uint32_t slots = static_cast<std::uint32_t>(kQueueSlots));
    bool push(const float* interleaved, std::size_t frames) noexcept;
    std::size_t pop(float* interleaved, std::size_t capacityFrames) noexcept;
    bool empty() const noexcept;
    bool full() const noexcept;
private:
    struct Slot {
        std::array<float, kChunkFrames * 2> samples{};
        std::uint32_t frames = 0;
        std::uint32_t readOffsetFrames = 0;
    };
    std::uint32_t capacity_;
    std::vector<Slot> slots_;
    alignas(64) std::atomic<std::uint32_t> head_{0};
    alignas(64) std::atomic<std::uint32_t> tail_{0};
};

class AudioPipeline {
public:
    // Only the Bass knob brings a limiter with it (Muso's, right after the equalizer). The Volume boost and the
    // effects can push peaks past full scale and those peaks go on as they are.
    explicit AudioPipeline(int sampleRate);
    bool enqueueInput(const float* interleaved, std::size_t frames) noexcept;
    // Returns frames processed; 0 means no input is available; -1 means output queue is full.
    // While the Bass knob is up its filter needs input ahead of what it hands on, so a call can take frames in
    // and put none out; frame n of the output is still frame n of the input.
    int processOne() noexcept;
    // Call after the last input has been processed, and again while it returns -1: hands on the frames the bass
    // filter was still holding. Returns 0 when nothing is left.
    int flushTail() noexcept;
    std::size_t dequeueOutput(float* interleaved, std::size_t capacityFrames) noexcept;
    bool inputEmpty() const noexcept { return input_.empty(); }
    // UI/configuration thread publishes commands; the DSP thread applies them between blocks.
    void setStereoWide(bool enabled, double percent) noexcept;
    void setCrossfeed(bool enabled, double percent) noexcept;
    void setBalance(bool enabled, double normalized) noexcept;
    void setMono(bool enabled) noexcept;
    void setBassBoost(bool enabled, double amount) noexcept;
    void setBassTone(bool enabled, double amount) noexcept;
    void setReverbEnabled(bool enabled) noexcept;
    void setReverbParameter(int index, double value) noexcept;
    bool setEqBand(int index, bool enabled, int type, int frequencyHz, double q, double gainDb, int channel) noexcept;
    void setReplayGain(int type, int source, int defaultGainMb, int preampMb) noexcept;
    void setReplayGainMetadata(const ReplayGainMetadata& metadata) noexcept;
    void setMasterGainDb(double db) noexcept;
    void setEqVolumeMatch(bool enabled) noexcept;
    void setVolumeBoostDb(double db) noexcept;
    void setNoDvcMb(int millibels) noexcept;
private:
    struct ControlCommand {
        int kind=0, i0=0, i1=0, i2=0, i3=0;
        double d0=0.0, d1=0.0, d2=0.0, d3=0.0;
        bool b0=false, b1=false;
    };
    bool publish(const ControlCommand& command) noexcept;
    void applyPendingControls() noexcept;
    std::array<ControlCommand, 1024> controls_{};
    alignas(64) std::atomic<std::uint32_t> controlHead_{0};
    alignas(64) std::atomic<std::uint32_t> controlTail_{0};
    AudioRing input_;
    AudioRing output_;
    BassTone bassTone_{};
    AuralisDsp dsp_;
    int handOn(std::size_t frames) noexcept;
    HeadroomReturn headroom_{};
    int noDvcMb_ = 0;
    std::array<float, kChunkFrames * 2> scratch_{};
};

// Recovered configuration data which can be represented exactly without claiming an unknown kernel.
constexpr int kDefaultResamplerCutoffPercent = 97;
constexpr std::array<int, 5> kP2dResamplerR = {8, 16, 32, 64, 128};
constexpr std::array<int, 2> kP2dResamplerN = {3, 4};
constexpr std::array<double, 6> kDsd64Coefficients = {
    0.000037487688268165004, 0.000037487688264928030, 0.001318843318019954700,
    0.021512542988272119000, 0.166867293178567580000, 0.648930895686424810000
};
constexpr std::array<double, 6> kDsd128Coefficients = {
    0.000014693280767999990, 0.000014693280774056924, 0.000680244479988591400,
    0.012597119999973313000, 0.116639999999997970000, 0.540000000000002260000
};


struct DsdRatePair { int dsd64Hz; int dsd128Hz; int dsd256Hz; int dsd512Hz; int dsd1024Hz; };
constexpr DsdRatePair kDsd44Family{2822400, 5644800, 11289600, 22579200, 45158400};
constexpr DsdRatePair kDsd48Family{3072000, 6144000, 12288000, 24576000, 49152000};

// Tempo's recovered user-facing bounds; this does not implement an unrecovered time-stretch kernel.
double clampRecoveredTempo(double factor) noexcept;
// Resampler cutoff preference bounds/default are recovered; the exact SoX/P2D kernel is not part of this model.
int clampRecoveredResamplerCutoff(int cutoffPercent) noexcept;
constexpr int kDefaultNoDvcHeadroomMb = -600;
constexpr int kMinimumNoDvcHeadroomMb = -1000;
constexpr int kMaximumNoDvcHeadroomMb = 0;
constexpr int kNoDvcHeadroomStepMb = 50;
constexpr int kBorderGainThresholdMb = -298;
int recoveredNoDvcHeadroomMb(int valueMb) noexcept;
double recoveredBorderGainCeilingDb(double s) noexcept;

double recoveredBalanceAttenuation(double normalizedMagnitude) noexcept;
double recoveredDsdCutoff(double ratio) noexcept;

} // namespace auralis
