# Zyro Downloader

Android app for downloading supported files and media. Version **1.6.20** (English, NoAI, System Light/Dark, Functionality-First).

- Package: `com.zyro.downloader`
- minSdk 29 · targetSdk 34 · compileSdk 35
- Java 11 source · JDK 17+ to build · Gradle 8.9+ (wrapper included) · Android Gradle Plugin 8.7.3
- Dependencies: `dev.ffmpegkit-maintained:yt-dlp-android:2.0.2`, `dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.9`
- ABIs: `arm64-v8a`, `x86_64` (only ABIs published by the embedded yt-dlp / FFmpeg AARs)

## Quick start — build the APK

```bash
# Linux / macOS / GitHub Actions / Manus sandbox
./build-apk.sh

# Windows
build-apk.bat
```

Output: `dist/Zyro-Downloader-v<versionName>.apk` (currently `dist/Zyro-Downloader-v1.6.20-<abi>.apk`), verified with `zipalign` + `apksigner`.

Requirements: JDK 17+, Android SDK platform 35, Build Tools 35.0.0, network access for Maven artifacts on first build.

Manual Gradle build:

```bash
./gradlew clean :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

Run tests:

```bash
./run-tests.sh        # Linux/macOS
run-tests.bat         # Windows
```

## Repository layout

| Path | What it is |
|---|---|
| `app/src/main/java/com/zyro/downloader/` | All app source (single-module, plain Java, no Kotlin) |
| `app/src/main/res/` | Layouts, drawables, values (light/dark) |
| `app/build.gradle` | Version, SDK levels, signing, dependencies — **bump version here** |
| `build.gradle` / `settings.gradle` | Root build config, `rootProject.name = "Zyro Downloader"` |
| `signing/zyro-debug.keystore` | Debug signing key (alias `zyrodebug`, password `android`) used for release builds in this repo |
| `build-apk.sh` / `build-apk.bat` | One-command release APK build + verify |
| `run-tests.sh` / `run-tests.bat` | JVM unit tests (`tests/LinkLogicTest.java`) |
| `tests/` | Plain-Java tests, no Android framework needed |
| `branding/` | Icon generation script + logo sources |
| `Branding/` | Logos and UI previews |
| `.github/workflows/build-apk.yml` | Auto-build APK on push / manual run / version tag |
| `AI-INSTRUCTIONS.md` | **Read this first if you are an AI agent** (Manus, Copilot, ChatGPT, etc.) |
| `CHANGELOG-*.md`, `PRODUCT-SCOPE-1.6.0.md`, `SUPPORT-MATRIX.md`, `RELEASE-STATUS-1.6.0.md` | Product history and scope |
| `README-1.6.0-original.md` | Original v1.6.0 release README from the source zip |

Key source files: `MainActivity.java` (UI entry), `DownloadService.java`, `MediaTools.java`, `YtDlpMediaEngine.java`, `LinkLogic.java`, `Analyzer.java`, `ProviderResolver.java`, `Hls.java`, `Dash.java`, `Db.java`, `Prefs.java`, `Ui.java`, `SafStorage.java`, `VideoPlayerActivity.java`, `AudioPlayerActivity.java`, `AudioPlaybackService.java`.

## Updating the app (for humans and AI)

1. Edit code under `app/src/main/java/com/zyro/downloader/`.
2. Bump `versionCode` (+1) and `versionName` in `app/build.gradle`.
3. Add a `CHANGELOG-<version>.md` entry (copy the format of `CHANGELOG-1.6.0.md`).
4. Run `./run-tests.sh`, then `./build-apk.sh`.
5. Commit and push. GitHub Actions will rebuild the APK automatically.
6. To publish a release APK: push a tag like `v1.6.1` — the workflow attaches the APK to a GitHub Release.

See `AI-INSTRUCTIONS.md` for the full step-by-step workflow.

## Signing note

Release builds in this repository are signed with the included **debug** keystore (`signing/zyro-debug.keystore`, passwords `android`/`android`) so anyone can build a consistent APK. This is fine for personal/testing distribution. For Play Store distribution you must create your own upload keystore, keep it secret, and point `signingConfigs` in `app/build.gradle` at it — never commit a real release keystore with real passwords.

## License / notices

See `THIRD-PARTY-NOTICES.md` and `PRIVACY.md`.
