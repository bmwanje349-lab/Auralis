# Poweramp engines

`app/src/main/cpp/poweramp/` implements the behaviour recovered from Poweramp's `libpowerampcore.so`
(build 1035009, SHA-256 `86adaa99...064d0`). The code is built and tested, but **used by the app**
(track gain, No-DVC, master, StereoWide, Mono, Balance, Limiter). The EQ, Bass Boost, volume boost and reverb
are Auralis's own and run as a plugin inside the engine. Smooth EQ is not enabled.

Signal order: `track gain (2 slots) -> EQ -> registered plugins -> master -> StereoWide -> Mono -> Balance -> Limiter`.

| Engine | What it does | Evidence |
|---|---|---|
| `TrackGain` | ReplayGain + EQ preamp + No-DVC in mB, Float32 `exp2f`, volume 0..1, two slots | Report, build 1035 |
| `auralis::ReplayGain` (reused) | Applied-millibel policy | Report: 2,015 cases, build 1035 |
| `MasterVolume` | Separate stage, -96 dB mute, limiter ceiling from master only | Report, build 1035 |
| `GainRamp` | Four-frame groups with scalar tail | Report, build 1035 (master only) |
| `ParametricEq` | Coefficient kernel, band validation, 1024 cap, type-rank sort, Smooth EQ factors, mode paths | Kernel verified; rest from disassembly |
| `PluginGraph` | Sorted by flag bit 0, then signed key | Report, disassembly |
| `Limiter` | Float32 linked-peak limiter | Verified on build `c22a29d4...`, **not 1035** |
| StereoWide, Mono, Balance (reused) | As in Auralis | Verified on build `c22a29d4...`, **not 1035** |

## Not included

- **Reverb.** The late network's mathematics has not been recovered. A reverb can be attached through
  `PluginGraph`. `main` still holds a captured response that is valid for one preset only.
- Tempo, resampler, dither, DSD, compressor, and the conditional protection paths after Balance.
- Execution order among Reverb, Tempo and Milk DSP: their sort keys are unknown.

## Choices made where nothing was recovered

- Placement of track gain and EQ ahead of the plugins.
- Ramp length is one processing block; slot ramps reuse the master ramp shape.
- Slot 1 is mixed into slot 0, as for a crossfade.
- EQ sample recurrence: transposed direct form II in double.
- Band dB = normalised gain x Smooth EQ factor; `+0x08` read as Q; lanes 0/1 read as left/right.
- Raw band types 0..2 use a scalar path in Poweramp that is not recovered. Raw type only affects ordering here.
- Invalid EQ bands and out-of-range master values are ignored.
- Limiter defaults to the hard 1.0 ceiling. `LimiterMode::MasterCeiling` gives the master-derived one, which
  lets samples above full scale through when master is below 0 dB.
- The kernel is only verified for gain within +/-15 dB; Smooth EQ's second factor can reach 22.5 dB.

## One disagreement to re-probe

The report's text says that with **track source and only album tags**, Poweramp uses the default gain. The
Auralis class that the same report found identical over 2,015 cases returns **0 mB** there, and an earlier
native probe says the same. The engine returns 0 mB.

## Before wiring into the app

- Poweramp's No-DVC default is -600 mB, so playback is 6 dB quieter than Auralis is now unless it is set to 0.
- There is no volume match or volume boost; Bass Boost is not part of this chain.
- `Engine` is not thread safe: apply settings between `process()` calls, as `AudioPipeline` does with its queue.

## Test

```sh
cmake -S app/src/main/cpp -B build && cmake --build build && ctest --test-dir build
```
