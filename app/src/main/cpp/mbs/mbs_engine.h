#pragma once

// Engines that reproduce the MBS behaviour recovered from libmbscore.so.
// Separate from AuralisDsp on purpose: nothing here changes how the app sounds today.
// Every item is marked:
//   [VERIFIED]  compared against the native code by a probe
//   [DISASM]    read from the native instructions, not exhaustively probed
//   [CHOICE]    not recovered; a decision made so the engine can run
// Details and sources are in docs/MBS_ENGINES.md.

#include <array>
#include <cstddef>
#include <vector>

#include "audio_engine.h"  // StereoWide, Mono, Balance, ReplayGain, biquad types

namespace mbs {

constexpr float kMillibelToLog2 = 0.0016609641024842858f;  // [VERIFIED] bits 0x3AD9B4B5
float millibelsToGain(float millibels) noexcept;           // [VERIFIED] exp2f, Float32

// ---------------------------------------------------------------- gain ramp
// [VERIFIED] master ramp: one gain per four-frame group, scalar steps for the 1-3 frame tail,
// current == target afterwards. [CHOICE] delta = (target - current) / frames of the block.
struct GainRamp {
    float current = 1.0f;
    float delta = 0.0f;
    float target = 1.0f;
    void set(float value, bool instant) noexcept;
    void snap() noexcept { current = target; delta = 0.0f; }
    void apply(float* interleavedStereo, std::size_t frames) noexcept;
};

// ---------------------------------------------------------------- track gain (two slots)
class TrackGain {
public:
    static constexpr int kSlots = 2;
    TrackGain() noexcept { for (int i = 0; i < kSlots; ++i) update(i, true); }
    void snap() noexcept { for (Slot& s : slots_) s.ramp.snap(); }
    // [VERIFIED] accepts -2400..0 mB; anything else keeps the previous value.
    void setNoDvcMb(float millibels) noexcept;
    void setDvcActive(bool active) noexcept;  // [VERIFIED] active DVC forces No-DVC to 0
    void setEqPreampMb(float millibels) noexcept;
    void setReplayGainMb(int slot, float millibels, bool instant) noexcept;
    void setVolume(int slot, float linear, bool instant) noexcept;  // [VERIFIED] clamped to 0..1
    void apply(int slot, float* interleavedStereo, std::size_t frames) noexcept;
    float noDvcMb() const noexcept { return noDvcMb_; }
    float eqPreampMb() const noexcept { return preampMb_; }
    float baseGain(int slot) const noexcept;
    float targetGain(int slot) const noexcept;

private:
    struct Slot {
        GainRamp ramp{};
        float replayGainMb = 0.0f;
        float volume = 1.0f;
        float base = 1.0f;
    };
    void update(int slot, bool instant) noexcept;
    std::array<Slot, kSlots> slots_{};
    float noDvcMb_ = -600.0f;  // MBS's UI default
    float preampMb_ = 0.0f;
    bool dvcActive_ = false;
};

// ---------------------------------------------------------------- master volume
class MasterVolume {
public:
    // [VERIFIED] mute at <= -9600 mB. Range -20000..+1000 mB.
    // [CHOICE] values outside the range are ignored.
    void setMillibels(float millibels, bool instant) noexcept;
    void apply(float* interleavedStereo, std::size_t frames) noexcept { ramp_.apply(interleavedStereo, frames); }
    void snap() noexcept { ramp_.snap(); }
    float millibels() const noexcept { return mb_; }
    float target() const noexcept { return ramp_.target; }
    float limiterCeiling() const noexcept;  // [VERIFIED] depends on the master target only

private:
    float mb_ = 0.0f;
    GainRamp ramp_{};
};

// ---------------------------------------------------------------- EQ with Smooth EQ
// [VERIFIED] bit-identical coefficient kernel (for gain within +/-15 dB).
bool eqKernel(int sampleRate, int frequencyHz, auralis::EqFilterType type, float q, float gainDb,
              auralis::BiquadCoefficients& out) noexcept;

struct EqDescriptor {
    int rawType = 3;      // 0..6, used for validation and ordering [DISASM]
    int sortKey = 0;      // secondary ordering integer (+0x04) [DISASM]
    float q = 1.0f;       // validated 0 < q <= 12 [DISASM]; reading +0x08 as Q is a [CHOICE]
    int frequencyHz = 1000;
    auralis::EqFilterType filter = auralis::EqFilterType::Peaking;  // [CHOICE] raw type mapping unknown
    float gain = 0.0f;    // normalised -1..+1; dB = gain * selected factor [CHOICE]
    int bandField = 1;    // band-state +0x28 [DISASM]
    int mode = 0;         // 0 both, 1 first lane, 2 second lane, 3+ none [DISASM]; lane = L/R [CHOICE]
};

struct SmoothEqFactors {
    float main;
    float second;
};
SmoothEqFactors smoothEqFactors(float sumMb, bool borderGainEnabled) noexcept;  // [VERIFIED] main, [DISASM] second
float smoothEqScale(int sourceIndex, int bandField, float sumMb, bool borderGainEnabled) noexcept;  // [DISASM]

class ParametricEq {
public:
    static constexpr std::size_t kMaxBands = 1024;  // [DISASM]
    explicit ParametricEq(int sampleRate) noexcept : sampleRate_(sampleRate > 0 ? sampleRate : 44100) {}
    // Allocates: call from the setup thread, not while audio is running. A band keeps its filter
    // memory if the same input position keeps the same filter and mode.
    void configure(const std::vector<EqDescriptor>& bands);
    // S = EQ preamp + master + No-DVC [VERIFIED]. Recomputes without clearing filter memory.
    void setBorder(float sumMb, bool enabled) noexcept;
    void process(float* interleavedStereo, std::size_t frames) noexcept;
    std::size_t size() const noexcept { return bands_.size(); }
    const EqDescriptor& descriptor(std::size_t i) const noexcept { return bands_[i].d; }
    std::size_t sourceIndex(std::size_t i) const noexcept { return bands_[i].source; }
    float gainDb(std::size_t i) const noexcept { return bands_[i].gainDb; }

private:
    struct Band {
        EqDescriptor d;
        std::size_t source = 0;
        float gainDb = 0.0f;
        bool active = false;
        auralis::BiquadCoefficients c{};
        auralis::BiquadState left{}, right{};
    };
    void recompute(Band& band) noexcept;
    int sampleRate_;
    float sumMb_ = 0.0f;
    bool border_ = true;  // dsp_border_gain = true in audio_equ.xml
    std::vector<Band> bands_;
};

// ---------------------------------------------------------------- limiter
// Float32 linked-peak limiter. [VERIFIED] on the earlier MBS build (SHA c22a29d4...), not 1035.
class Limiter {
public:
    void reset() noexcept { applied_ = 1.0f; envelope_ = 1.0f; }
    void process(float* interleavedStereo, std::size_t frames, float ceiling) noexcept;

private:
    float step(float peak, float ceiling, float attack, float release) noexcept;
    float applied_ = 1.0f;
    float envelope_ = 1.0f;
};

enum class LimiterMode { Off, Hard, MasterCeiling };

// ---------------------------------------------------------------- registered DSP plugins
struct Plugin {
    int sortKey = 0;
    unsigned flags = 0;  // bit 0 clear runs before bit 0 set [DISASM]
    void (*process)(void* context, float* interleavedStereo, std::size_t frames) = nullptr;
    void* context = nullptr;
};

class PluginGraph {
public:
    static constexpr std::size_t kMaxPlugins = 16;
    bool add(const Plugin& plugin) noexcept;  // setup thread only
    void process(float* interleavedStereo, std::size_t frames) noexcept;
    std::size_t size() const noexcept { return count_; }

private:
    std::array<Plugin, kMaxPlugins> plugins_{};
    std::size_t count_ = 0;
};

// ---------------------------------------------------------------- the assembled engine
// Order: track gain -> EQ -> plugins -> master -> StereoWide -> Crossfeed -> Mono -> Balance -> Limiter.
// Plugins -> master -> DSPI stages is recovered; where track gain and EQ sit is a [CHOICE].
// Not thread safe: change settings between process() calls.
class Engine {
public:
    explicit Engine(int sampleRate) noexcept : eq_(sampleRate), sampleRate_(sampleRate > 0 ? sampleRate : 44100) {
        refreshBorder();
    }

    void setReplayGain(int type, int source, int defaultGainMb, int preampMb) noexcept;
    void setTrackTags(int slot, const auralis::ReplayGainMetadata& tags, bool instant) noexcept;
    void setTrackVolume(int slot, float linear, bool instant) noexcept { track_.setVolume(slot, linear, instant); }
    void setEqPreampMb(float millibels) noexcept;
    void setNoDvcMb(float millibels) noexcept;
    void setDvcActive(bool active) noexcept { track_.setDvcActive(active); }
    void setMasterMb(float millibels, bool instant = false) noexcept;
    void setEqBands(const std::vector<EqDescriptor>& bands) { eq_.configure(bands); }
    void setBorderGain(bool enabled) noexcept;
    void setLimiterMode(LimiterMode mode) noexcept { limiterMode_ = mode; }

    auralis::StereoWide& stereoWide() noexcept { return wide_; }
    auralis::Crossfeed& crossfeed() noexcept { return feed_; }
    auralis::Mono& mono() noexcept { return mono_; }
    auralis::Balance& balance() noexcept { return balance_; }
    PluginGraph& plugins() noexcept { return plugins_; }
    const TrackGain& trackGain() const noexcept { return track_; }
    const MasterVolume& master() const noexcept { return master_; }
    const ParametricEq& eq() const noexcept { return eq_; }

    // `audio` is slot 0 and receives the output. `incoming` (optional) is slot 1, mixed in
    // for a crossfade [CHOICE]; it is used as scratch and overwritten.
    void process(float* audio, std::size_t frames, float* incoming = nullptr) noexcept;

private:
    void refreshBorder() noexcept;
    void applySpatial(float* audio, std::size_t frames) noexcept;
    // Filter memory of the widener and the crossfeed, both of which work on the difference between the channels.
    struct SideState {
        float shelf1 = 0.0f, shelf2 = 0.0f, feed = 0.0f;
    };
    void widen(const auralis::StereoWide& wide, SideState& state, float* audio, std::size_t frames) const noexcept;
    void crossfeed(const auralis::Crossfeed& feed, SideState& state, float* audio, std::size_t frames) const noexcept;
    // The width, mono and balance settings the last block was heard with, and room to blend to new ones.
    static constexpr std::size_t kBlendFrames = 1024;
    auralis::StereoWide heardWide_{};
    auralis::Crossfeed heardFeed_{};
    auralis::Mono heardMono_{};
    auralis::Balance heardBalance_{};
    std::array<float, kBlendFrames * 2> blend_{};
    bool spatialHeard_ = false;
    TrackGain track_{};
    MasterVolume master_{};
    ParametricEq eq_;
    PluginGraph plugins_{};
    auralis::ReplayGain replayGain_{};  // [VERIFIED] applied-millibel policy
    auralis::StereoWide wide_{};
    auralis::Crossfeed feed_{};
    SideState side_{};
    int sampleRate_;
    auralis::Mono mono_{};
    auralis::Balance balance_{};
    Limiter limiter_{};
    // [CHOICE] Hard by default so output cannot exceed full scale. MBS's selection rule is unknown.
    LimiterMode limiterMode_ = LimiterMode::Hard;
    bool borderEnabled_ = true;
    bool started_ = false;
    std::array<auralis::ReplayGainMetadata, TrackGain::kSlots> tags_{};
};

}  // namespace mbs
