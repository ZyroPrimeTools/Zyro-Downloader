# Zyro Downloader 1.5.0

## Implemented in this source update
- Bumped Android versionName to 1.5.0 and versionCode to 11.
- Expanded simultaneous-download setting to 1, 2, 3, 5, 10 and Custom (1–10).
- Expanded the background worker pool to ten workers while retaining the user-configured active-transfer slot limit.
- Fixed automatic recovery policy at three retries for retryable transient failures, with the existing exponential backoff.
- Preserved manual Pause and Cancel as user-controlled states; they are excluded from automatic retry.
- Updated build output and documentation names to v1.5.0.

## Verification limits
- Pure JVM regression tests are run with `bash run-tests.sh`.
- Android APK build/device testing requires Gradle 8.9+, Android SDK platform 35 and Android Build Tools. This environment currently has no Gradle installation or Android SDK configured, so no APK build or device-level validation is claimed.
