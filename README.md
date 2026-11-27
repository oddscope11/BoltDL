# BoltDL

Copy a video link, open BoltDL, and the download starts immediately.

BoltDL is a minimal, zero-dependency Android video downloader powered by embedded CPython 3.14 and stock [yt-dlp](https://github.com/yt-dlp/yt-dlp). No format pickers, no popups — just open the app (or share a link to it) and the video is saved straight to `Download/`.

## Features

- **One-step downloads**: Reads the first `http(s)` URL from your clipboard on open, or accepts links via Android's Share sheet.
- **Auto-learning fast path**: Starts with TikTok and X fast-pathed (loading only their extractors instead of scanning all 1,700+), resolves TikTok short links in Java while Python boots, and automatically learns any other site you download from so future downloads from it take the fast path too. Only your top 3 most-used modules are preloaded at startup.
- **Direct multi-connection downloads**: Streams directly into Android `MediaStore.Downloads` (no temp file) over up to 4 parallel HTTP Range connections.
- **Self-updating `yt-dlp`**: Open Settings (gear icon or long-press the app icon) to update `yt-dlp` from `yt-dlp-nightly-builds` with SHA-256 verification and automatic bytecode compilation. Settings runs in its own `:settings` process so it never slows down the download screen.
- **Tiny & dependency-free**: ~800 lines of Java, C, and Python with no third-party Android/Gradle libraries.

## Limitations

- **Progressive HTTP(S) only**: Downloads single-file video streams (`best[protocol^=http][vcodec!=none]/best[protocol^=http]`). There is no `ffmpeg` or HLS/DASH merging.
- **Android 11+ (`minSdk 30`), `arm64-v8a` only** (matching CPython's official `aarch64-linux-android` build).
- **Foreground downloads**: Downloads run in the Activity process, so switching away mid-download on a very large file may let Android stop the process.

## Building from source

### Prerequisites

- **Python 3.14** on the host (minor version must match the embedded CPython in `third_party/fetch.sh`, since `tools/pack.py` precompiles `.pyc` bytecode on the host)
- **JDK 17+** (`JAVA_HOME`)
- **Android SDK** (`ANDROID_HOME` or `ANDROID_SDK_ROOT`) with:
  - Platform 35 (`compileSdk = 35`)
  - NDK `30.0.16248370`
  - CMake `4.1.2`

### Build & install

```sh
sh third_party/fetch.sh   # downloads CPython 3.14 (aarch64-linux-android) and yt-dlp once
./m build                 # compiles bytecode into app/gen and builds the release APK
./m install               # installs onto a connected device via adb
```

The built APK is written to `app/build/outputs/apk/release/boltdl-release.apk`.

Run `./m help` for additional development helpers (`run`, `settings`, `log`, `clean`, `fresh`).

### Release signing

By default, release builds fall back to Android's debug keystore for easy local builds. To sign with a release keystore, either set environment variables:

```sh
export BOLTDL_KEYSTORE=/path/to/release.jks
export BOLTDL_KEYSTORE_PASSWORD=...
export BOLTDL_KEY_ALIAS=...
export BOLTDL_KEY_PASSWORD=...
```

or create a gitignored `keystore.properties` file at the repository root:

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## Architecture

- `app/src/main/java/dev/boltdl/`
  - `Main.java` — single-screen download UI, clipboard/share handling, progress updates
  - `Fetch.java` — parallel HTTP Range downloader streaming straight to `MediaStore.Downloads`
  - `Short.java` — Java-side TikTok short-link resolver (runs while Python boots)
  - `Py.java` — background Python thread, one-time `py.zip` + system CA cert unpacking
  - `Settings.java` / `Yt.java` — isolated `:settings` process for `yt-dlp` nightly updates and version selection
- `app/src/main/cpp/py.c` — minimal JNI bridge to `libpython3.14.so`
- `app/src/main/python/boltdl.py` — `yt-dlp` fast-path + fallback extractor wrapper
- `app/src/main/python/update.py` — `.pyc` compiler and import smoke-tester (shared by host `tools/pack.py` and on-device updater)
- `tools/pack.py` — packages stripped stdlib + `yt-dlp` bytecode into `app/gen/assets/py.zip` and native libs into `app/gen/jniLibs/arm64-v8a/`

## Third-party components

BoltDL embeds or fetches at build time:

- [CPython](https://www.python.org/) (PSF License 2.0), bundled with OpenSSL and SQLite
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) (The Unlicense)

## License

[MIT](LICENSE)
