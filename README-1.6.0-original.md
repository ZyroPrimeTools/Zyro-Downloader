# Zyro Downloader v1.6.0 — Android source project

**Package:** `com.zyro.downloader`  
**Version:** `1.6.0` (versionCode 12)  
**Minimum Android:** Android 10 / API 29  
**Target / Compile SDK:** API 34 / API 35  
**Project module:** this `Source/` directory

This is an Android Studio project, not an APK. Open this directory (the one containing `settings.gradle`) in Android Studio. Allow Gradle sync and dependency downloads to finish, then select **Build → Build Bundle(s) / APK(s) → Build APK(s)**. For the scripted release build, use `build-apk.bat` on Windows or `bash build-apk.sh` on Linux/macOS.

## Build requirements

- JDK 17 or newer (Android Studio's embedded JDK 17+ is suitable).
- Android SDK Platform 35.
- Android SDK Build-Tools 35.0.0.
- Internet access on first Gradle run to fetch the pinned Gradle 8.9 distribution, Android Gradle Plugin and Maven dependencies.
- Supported native ABIs: `arm64-v8a` and `x86_64` (32-bit-only devices are not supported by the bundled native dependencies).

The included `gradlew` / `gradlew.bat` are pinned bootstrap launchers. They download the official Gradle 8.9 binary distribution into the normal Gradle user cache on first use; no separately installed Gradle is needed. They do not bundle Gradle itself, Android SDK components, or Maven dependencies. The Android Studio project import can also manage Gradle sync.

### Windows build

1. Install Android Studio and open this `Source` folder.
2. In **Tools → SDK Manager**, install **Android SDK Platform 35** and **Android SDK Build-Tools 35.0.0**.
3. Ensure Android Studio uses JDK 17 or newer (Settings → Build Tools → Gradle → Gradle JDK).
4. Wait for project sync to complete.
5. Run `build-apk.bat` from this folder, or build the APK from Android Studio.

### Linux / macOS build

Set `ANDROID_SDK_ROOT` to the SDK directory, then run:

```sh
chmod +x gradlew build-apk.sh run-tests.sh
./run-tests.sh
./build-apk.sh
```

The release APK output is `dist/Zyro-Downloader-v1.6.0.apk`. The release variant currently uses the included workshop/debug keystore for local installation. Replace it with your own private release key before public distribution; never publish the included debug keystore as a production signing identity.

## Included functionality (source-level)

- Native Android UI, download queue/history and configurable concurrency.
- Direct HTTP downloads and public unencrypted HLS handling.
- yt-dlp Android integration for public media pages where the current extractor can access media and report actual formats.
- Separate audio-only format selection; video/audio muxing and local FFmpeg media tools.
- SAF custom folder selection and scoped-storage output.
- Foreground download and audio playback services.
- Local video/audio player activities and basic offline media tools.
- Three automatic retries for eligible transient failures; manual pause/cancel are not auto-retried.

Platform support is conditional, not guaranteed for every post or URL. Login-only/private content, DRM/encrypted streams, CAPTCHA, rate limits, region restrictions and platform-side changes may prevent a download. This app does not bypass those controls. Only save content you are authorized to download.

## Known limitations — not represented as completed

This source does **not** yet provide every feature from the full product wishlist. In particular, a full interactive playlist manager (playlist enumeration, item selection and batch queue), complete category-specific folder automation for every requested category, byte-range resume for yt-dlp extractor jobs, and advanced gesture/track controls in the players are not complete. The app must not advertise these as implemented. Extractor jobs may restart from the beginning after interruption; direct HTTP/HLS behavior depends on server support.

## Product scope and APK size target

- All user-facing screens, buttons, messages and settings must use clear, simple English.
- AI features are intentionally out of scope. Do not add AI model downloads, speech recognition, AI transcription or AI stem separation.
- Target installed APK size: **no fixed APK size limit**. This is a target, not a verified result. The current yt-dlp/CPython and FFmpeg native dependencies may exceed it. A real release build must record the APK size; meeting the target requires measuring ABI-specific APKs and, if needed, moving optional media-processing components out of the base APK without breaking core downloads.

## Tests and verification

- `run-tests.sh` / `run-tests.bat` run the pure-JVM regression tests for selected parser/link logic classes only.
- `build-apk.sh` / `build-apk.bat` perform a real Android Gradle release build, then check APK alignment and signature.
- A passing JVM test suite is not proof that Android UI, foreground services, platform extraction or device playback work. Mark a release as build-verified only after a successful Android Gradle build; mark device behavior verified only after installing and testing on physical devices.

See `../SUPPORT-MATRIX.md`, `../RELEASE-STATUS-1.6.0.md`, `PRIVACY.md` and `THIRD-PARTY-NOTICES.md` before distribution.


### Appearance modes
Open Settings → Appearance and choose System, Dark, or Light. System follows your Android device appearance; Dark and Light are saved overrides. The existing Zyro green-accent design and layout are retained.
