# Zyro Downloader v1.6.16

## Settings and update reliability
- Separate Android Doze optimization exemption status from the manufacturer's Unrestricted battery setting. The app no longer incorrectly labels the OEM setting as disabled when Android does not expose that state through a portable API.
- Add direct navigation to Zyro's Android App Info page so users can review the device-specific Battery setting, then refresh Settings when they return.
- Improve update-download start diagnostics and Android DownloadManager failure messages.
- Prevent starting a second, different update while another update task is still being tracked.
- Recover cleanly if Android DownloadManager loses a persisted update task.

## Compatibility
- Keep package name `com.zyro.downloader`.
- Keep the existing release signing configuration.
- Version code: 28.
- Version name: 1.6.16.

## Verification notes
- CI build, JVM tests, APK alignment and signing verification are required before release.
- OEM battery status and in-place update installation still require physical-device verification.
