# Zyro Downloader 1.6.0 — source package status

This is an Android Studio source project package, not an APK.

## Build setup included
- Pinned Gradle 8.9 bootstrap launchers (`Source/gradlew`, `Source/gradlew.bat`).
- Windows and POSIX release build scripts.
- Windows and POSIX selected JVM regression test scripts.
- Android Gradle Plugin 8.7.3, compileSdk 35, Java 11 source compatibility, minSdk 29.
- Build guide: `Source/README.md`.

First build requires internet access to download Gradle 8.9 and Maven artifacts, plus JDK 17+, Android SDK Platform 35 and Build-Tools 35.0.0. Open the `Source/` folder in Android Studio.

## Verified here
- Source archive integrity before packaging: pass.
- Shell syntax checks for POSIX launch/build/test scripts: pass.
- Selected pure-JVM regression tests: 75 passed, 0 failed.

## Not verified here
- Gradle distribution bootstrap: not run (network DNS unavailable in this environment).
- Android Gradle build: not run (Android SDK unavailable).
- APK alignment/signature/install: not run (no APK built).
- Physical-device download, player, SAF, background-service behavior: not tested.

## Functional limitations still present
- Full interactive playlist manager (enumeration, item selection and batch queue).
- Complete category-specific folder automation for all requested categories.
- Byte-range resume for yt-dlp extractor jobs (extractor jobs may restart from zero).
- Advanced player gesture/track controls.

AI features are intentionally excluded from the product scope. The app UI should remain in simple English. There is no APK size cap. Keep required native yt-dlp/CPython and FFmpeg dependencies if needed for working features; do not sacrifice functionality to reduce size. Do not describe unfinished features as implemented. A complete buildable project setup is not the same as a completed implementation of every requested product feature. Do not call the project build-verified until the Android Gradle build succeeds; do not call device behavior verified until physical-device tests pass.
