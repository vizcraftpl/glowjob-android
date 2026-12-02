# GlowJob for Android

**On-device AI photo relighting, new backgrounds, cut-outs and upscaling.** Everything runs on the phone: on the
Snapdragon NPU where GlowJob has programs for the chip, on the CPU everywhere else. Photos never leave the phone.

- **Relight** – put new, virtual 3-D light on a photo; colours and background stay.
- **New background** – the subject as shot, on an AI-generated scene or on your own picture.
- **Relight + new background** – AI scene, subject relit to match it (IC-Light).
- **Cut-out** – transparent PNG, optionally upscaled.
- **Upscale** – Real-ESRGAN, 2× or 4×.
- **Portrait** – background lens blur that grows with distance, round bokeh, subject sharp.
- **Motion blur** – panning streaks (any direction) or a zoom burst behind a sharp subject.
- **Colour pop** – subject stays in colour, the background turns black-and-white.
- **Tilt-shift** – miniature-world look: a sharp band, blur above and below that follows depth.

How to use the app: **[User guide](docs/USER_GUIDE.md)**.

## Phones

GlowJob needs Android 10 or newer (64-bit). What it runs on depends on the phone's chip, not the phone model:

| Chip | Example phones | AI backgrounds | Download |
|---|---|---|---|
| Snapdragon 8 Gen 5 (SM8845) | Motorola Signature | NPU, under a minute | 2.8 GB |
| Snapdragon 8 Gen 3 (SM8650) | Samsung Galaxy S24, Z Flip 6 | NPU, under a minute | 2.8 GB |
| Snapdragon 7 Gen 4 (SM7750) | OPPO CPH2825 | NPU, int8 (Detail 512 only; cut-out on CPU) | 2.0 GB |
| Any other chip, Android 11 or older | – | CPU, several minutes (Detail 512) | 1.9 GB |

Cut-out, Relight and Upscale are quick on every phone. On a Snapdragon without NPU programs the app offers to
request them for your chip (a pre-filled GitHub issue, [label `npu-request`](https://github.com/vizcraftpl/glowjob-android/issues?q=label%3Anpu-request)).

## Install

1. On the phone, download the APK from the [latest release](https://github.com/vizcraftpl/glowjob-android/releases/latest)
   and open it (allow installing from your browser if Android asks). Updates install over it and keep the models.
2. Open GlowJob and agree to the model use terms.
3. The AI models download by themselves over Wi-Fi (about 2.8 GB on NPU phones). The download continues in the
   background and resumes after a dropped connection; "Use mobile data too" in Setup allows mobile data.

Without internet: copy the GlowJob install package (built by `make_packages.ps1` in
[vizcraftpl/glowjob](https://github.com/vizcraftpl/glowjob)) to the phone and use **Setup › Import models…**, or
connect the phone by USB and run `Install on phone (USB).cmd` from the package on a Windows PC.

## Models

The models are hosted at [huggingface.co/vizcraft/glowjob-models](https://huggingface.co/vizcraft/glowjob-models).
`manifest.json` there lists every file with its size, SHA-256 and set:

```
models/                    shared: cut-out, depth, text encoder, tokenizer, LICENSES/
models/npu/<SoC>/          NPU programs for one chip (weight-shared across the four canvas sizes)
models/cpu/                CPU set: 8-bit IC-Light UNet, VAE, Real-ESRGAN
```

A phone downloads the shared files plus its chip's NPU programs, or the CPU set if there are none. Each app
release is pinned to one upload (`ModelSource.DEFAULT_URL` in `ModelDownload.kt`), so new uploads never change what
an installed version downloads. The models are exported and compiled by the scripts in
[vizcraftpl/glowjob](https://github.com/vizcraftpl/glowjob).

## Build

Requirements: JDK 17, Android SDK (compile SDK 37.2), arm64 phone.

The colours, shapes, neon button and wordmark come from the [GlowJob theme](https://github.com/vizcraftpl/glowjob-theme)
repository, a git submodule in `theme/` (its `compose/GlowTheme.kt` is compiled into the app). Clone with it:

```
git clone --recursive https://github.com/vizcraftpl/glowjob-android.git
# or, in an existing clone:  git submodule update --init
```

To take a newer theme: `git -C theme pull origin main`, then commit the updated `theme` pointer. Then:

```
gradlew assembleRelease        # or assembleDebug
gradlew testDebugUnitTest
```

On Windows, keep the SDK, Gradle home and the checkout on a path without non-ASCII characters (Gradle and
`sdkmanager` break on them).

**Signing.** Without `signing/keystore.properties` both build types are signed with Android's standard debug key.
Official builds use the GlowJob release key, which is not in this repository; an APK signed with a different key
can't be installed over the official app (uninstall it first, which deletes its downloaded models).

**Releases.** Every commit on `main` becomes a release: the version is `1.3.<commit count>`, and a git hook
(`.githooks/post-commit` → `tools/release.ps1`) builds the signed APK on the build PC, pushes, and publishes
release `v1.3.<count>` with `GlowJob-1.3.<count>.apk`. Enable the hook once per checkout with
`git config core.hooksPath .githooks`; it skips itself without the release key, off `main`, or with
`GLOWJOB_NO_RELEASE=1`.

**Test hooks (debug builds only).** The app can be driven from adb, e.g.:

```
adb shell am start -n pl.vizcraft.glowjob/.MainActivity --es test process \
    --es input /sdcard/Android/data/pl.vizcraft.glowjob/files/test.jpg --es mode relight_bg --ei detail 768
```

Extras: `test` (process, preview, variations, compile), `input`, `mode`, `look`, `dir`, `scene`, `subject`,
`bg`, `detail`, `scale`, `seed`. The app logs to logcat with the tag `GlowJob`.

**Testing the model download** without uploading: serve a package's `models` folder with
`serve_models.py` (in [vizcraftpl/glowjob](https://github.com/vizcraftpl/glowjob)), then

```
adb reverse tcp:8765 tcp:8765
adb shell "echo http://127.0.0.1:8765/manifest.json > /sdcard/Android/data/pl.vizcraft.glowjob/files/models_url.txt"
```

## Code

| File | What |
|---|---|
| `MainActivity.kt` | App shell, Setup screen, download panel |
| `MainScreen.kt` | Editing screen: photo, Mode / Light / Scene / Output tabs, actions |
| `AppState.kt` | State, jobs, import, looks |
| `Pipeline.kt`, `Diffusion.kt`, `Compositing.kt` | Cut-out, depth, IC-Light diffusion, 3-D light, compositing, upscaling |
| `Models.kt` | Model files, chip detection, ONNX Runtime sessions (CPU / QNN NPU) |
| `ModelDownload.kt` | Manifest, background download (WorkManager), cleanup |
| `ClipTokenizer.kt` | CLIP tokenizer |
| `Licences.kt`, `NpuRequest.kt` | Terms, licences screen, NPU request |

## Licence

GlowJob is Copyright 2026 Vizcraft.pl Jacek Jabłonowski, licensed under the [Apache License 2.0](LICENSE); see
[NOTICE](NOTICE). The AI models are not covered by it: each has its own licence, and the AI background models
(IC-Light, Realistic Vision 5.1) come with the CreativeML OpenRAIL-M use restrictions – see
[MODEL_NOTICES.txt](app/src/main/assets/licenses/MODEL_NOTICES.txt). The Qualcomm QNN runtime is proprietary and
included only as part of the app.
