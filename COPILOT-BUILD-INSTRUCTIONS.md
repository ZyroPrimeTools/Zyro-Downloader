# Zyro Downloader 1.4.0 — build instructions

This repository is the v1.4.0 Android source. Keep the existing Zyro Downloader UI/branding and database compatibility unless a feature request explicitly requires a change. Preserve `com.zyro.downloader`, existing `Download/Zyro/` folders, and the 1.4.0 version metadata (versionCode 9).

## Build requirements
- JDK 17+
- Gradle 8.9+
- Android SDK platform 35 and current Build Tools
- Maven Central access for pinned Android AAR dependencies

## Local build
From `Source/` run:

```bash
bash run-tests.sh
bash build-apk.sh
```

The release APK is copied to `Source/dist/Zyro-Downloader-v1.4.0.apk`. The release build uses the included workshop/debug keystore; do not treat it as a Play Store signing key.

## CI
The GitHub Actions workflow `.github/workflows/android-apk.yml` builds the release APK and uploads it as `Zyro-Downloader-v1.4.0-release-apk`.

## Integration constraints
- Online audio selection must fetch an audio-only source format; it must not download a video first.
- Online video selection must use actual format metadata, and merge separate audio streams where required.
- Never claim universal support for every platform; report actual extractor errors. Do not bypass DRM, private content or access controls.
- Media Studio tools process local files offline. Do not add cloud uploads for user media without explicit approval.
- Keep all dependency licenses and notices with redistributed builds.
