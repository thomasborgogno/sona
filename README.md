# Sóna

*"Sóna" means "play!" in the Trentino dialect.*

A personal Android app (tablet and phone) for practising the guitar parts of your bands' live repertoire.
You import stereo recordings of the live shows; Sóna separates the guitar, analyses tempo, key and song structure,
and lets you rehearse the setlist section by section, with the click in your ears, a metronome, loops and a show mode.

The full requirements and design decisions are in [`docs/REQUIREMENTS.md`](docs/REQUIREMENTS.md) (in Italian).
The app's user interface is in Italian.

## Features

- **Bands and setlists**: multiple bands, reorderable setlist with estimated show duration, configurable pause between
  songs, per-song transition note and custom pause.
- **Stem separation**, one song at a time:
  - **on-device** with Demucs (`htdemucs_6s`): a single guitar track, ~1.3 s of compute per second of audio on a
    Snapdragon 870 (a 5-minute song in about 7 minutes);
  - **MVSEP** (cloud service, requires an API token): separate lead and rhythm guitar, for bands with two guitarists.
- **Per-section roles**: guitars muted, the other guitarist's solo, my solo, both active. Choices are remembered per
  section, and by default all guitars are muted.
- **Analysis**: tempo map (beats and bars), BPM, key and automatically suggested sections, all editable.
- **In-ear tracks**: click and counter imported separately, with independent volumes and one shared offset. The
  offset is suggested automatically and can be fine-tuned (ms, beat, bar).
- **Practice**: count-in, metronome overlay, section and A-B loops, speed trainer, pre-roll, per-song speed and pitch
  (Signalsmith Stretch).
- **Modes**: single song, **full show** (the whole setlist with pauses and transition notes), **focus** (only the
  difficult sections of the whole setlist, with fades) and **smart review** (spaced repetition, mastery level per
  section).
- Built-in **tuner**.
- Screen kept on while practising, dark theme.

## Architecture

| Module | Contents |
|---|---|
| `:core` | Shared contracts: stems, PCM, codec, audio engine, separation, analysis, tuner |
| `:audioengine` | Native playback engine (C++, Oboe + Signalsmith Stretch): multiple synchronised tracks, per-section gain automation, loops, count-in, metronome |
| `:processing` | Opus decoding/encoding (MediaCodec), on-device Demucs (demucs.cpp + Eigen, multi-core optimised), MVSEP client |
| `:analysis` | Kotlin DSP: beat tracking, key detection, structure, click alignment, pitch detection (YIN) |
| `:app` | Jetpack Compose UI, Room, WorkManager (processing in a foreground service), Hilt |

Stems are stored as Opus (about 150 MB for 2 hours of repertoire) and decoded into a PCM cache for playback.

## Build

Requirements: a recent Android Studio, JDK 17+, Android SDK 37, NDK `29.0.14206865`, CMake `3.22.1`.

```
./gradlew :app:assembleDebug
./gradlew testDebugUnitTest
```

- `minSdk` 36 (Android 16), ABIs `arm64-v8a` and `x86_64`.
- The first time on-device separation runs, the app downloads the Demucs model (~55 MB) from Hugging Face.
- For MVSEP, enter your own API token in the app's Settings (it is never stored in the repository).
- Native Demucs benchmark: configure CMake with `-DSONA_DEMUCS_BENCH=ON` (see `processing/src/main/cpp/bench/`).

## Release

Pushing a version tag builds a signed, R8-optimised APK (arm64-v8a) on GitHub Actions and publishes it as a
GitHub release, with the list of commits since the previous tag as the changelog:

```
git tag v1.0.0
git push origin v1.0.0
```

A tag with a suffix (`v1.0.0-rc1`) becomes a pre-release. The version name comes from the tag and the version
code is derived from it (`1.2.3` → `10203`).

Required repository secrets: `KEYSTORE_BASE64` (the release keystore, base64-encoded), `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD`. Locally, the same values can go in a gitignored `keystore.properties`
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); without a keystore the release APK is left unsigned.

## Status

To do: cloud sync, sharing with the other guitarist, multitrack import, GPU inference for Demucs.

## Third-party licenses

Vendored code keeps its own license:

- [demucs.cpp](https://github.com/sevagh/demucs.cpp): MIT, with Sóna's multi-core patches
  (see [`processing/src/main/cpp/third_party/README.md`](processing/src/main/cpp/third_party/README.md));
- [Eigen](https://gitlab.com/libeigen/eigen): MPL2;
- [Signalsmith Stretch](https://github.com/Signalsmith-Audio/signalsmith-stretch) and signalsmith-linear: MIT;
- [Oboe](https://github.com/google/oboe): Apache 2.0, as a Gradle dependency.
