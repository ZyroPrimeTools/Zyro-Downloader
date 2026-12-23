# Zyro Downloader v1.6.4

## Background update downloads (DownloadManager)
- Update downloads now run through the Android system DownloadManager instead of an in-app blocking sheet.
- Download starts on "Update now" / "Download update" tap, then the sheet closes — the user can leave the screen and keep using Facebook or any other app.
- Progress shows in the system download notification and in the system Downloads app.
- The APK is saved to `Download/Zyro/Updates/Zyro-Downloader-v<version>.apk` so it can also be installed later, even offline.
- A persistent status area in Settings > About shows live progress, "Cancel update download" while running, and "Install downloaded update" once finished.
- If an update APK already sits in `Download/Zyro/Updates`, the app offers offline install instead of re-downloading.
- Tracked downloads survive app restarts (download id + version persisted); completion is verified (size, SHA-256 when published, package name, newer version) before install is offered.

## Fixes
- Removed the old manual in-app downloader whose strict size check aborted otherwise-complete downloads and blocked the whole screen during the ~109 MB transfer.
- Size/SHA-256 checks now only gate installation; a mismatch no longer deletes the public file — it stays in Downloads for inspection/re-download.

Version: 1.6.4 (versionCode 16)
