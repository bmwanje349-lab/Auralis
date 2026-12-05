# Auralis

An offline Android music player with its own C++ sound engine. No account, no ads code, no internet permission.

## Features

- Home, Library, Search and Sound tabs, a floating mini player and a full-screen player coloured from each cover
- Songs, albums, artists, playlists, folders and genres; sorting, fast scrolling and multi-selection
- Favourites, your own playlists (with reordering), Recently played, Most played and Just added
- Queue with drag-to-reorder, play next, shuffle and repeat
- Ten-band equalizer with presets you can save, bass and treble dials, parametric bands
- The equalizer keeps the volume steady: it moves after the bass boost, adds back any loudness it takes away and relies on the true-peak safety limiter instead of turning everything down
- Bass boost, stereo widener, volume boost, room effect, balance, mono and ReplayGain levelling
- Crossfade, soft pause and seek, playback speed, sleep timer
- Song-shape seek bar, visualizer, synced lyrics (embedded or imported .lrc)
- Home-screen widget, notification and lock-screen controls, headphone handling
- Light, dark, black and match-phone themes with six colours
- Share, set as ringtone, song details and delete

## Build

Requirements: JDK 17, Android SDK platform 35, build-tools 35.0.0, NDK 27.2.12479018 and CMake 3.22.1.

```bash
gradle assembleDebug
```

The debug APK is produced at `app/build/outputs/apk/debug/app-debug.apk`. For a signed release build see [`docs/RELEASING.md`](docs/RELEASING.md).

The application ID is `com.auralis.player`, so it installs beside older `com.auralis` builds.

## Native verification

```bash
cmake -S app/src/main/cpp -B build-native -DCMAKE_BUILD_TYPE=Release
cmake --build build-native -j2
ctest --test-dir build-native --output-on-failure
```

## Sound engine notes

Parts of the engine (stereo widener, filter families, limiter, transitions) follow behaviour recovered from a third-party player; see [`docs/POWERAMP_REFERENCE_FIDELITY.md`](docs/POWERAMP_REFERENCE_FIDELITY.md). Get legal advice about this before distributing the app commercially. The room effect is an original algorithm. That document's reverb section describes the earlier captured response, which has been removed.

## Third-party assets

Plus Jakarta Sans, SIL Open Font License 1.1 ([licence](docs/licenses/PlusJakartaSans-OFL.txt)).
