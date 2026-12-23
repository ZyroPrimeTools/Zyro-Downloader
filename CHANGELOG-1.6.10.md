# Zyro Downloader v1.6.10

## Crash fix: app closing on its own around the update flow

Hardened every update-related path so a failure can no longer close the app:

- The system installer launch (`installApk` / `installDownloadedApk`) is now fully guarded — a missing file, a FileProvider problem, or a device with no installer now shows a short message instead of crashing.
- The "Update available" sheet, the silent background update check, and the download progress/completion listener are all wrapped so any unexpected error is swallowed silently instead of killing the app.
- Returning from the "install unknown apps" settings page no longer risks a crash when resuming the installer.
- The Settings extractor-version lookup is guarded and falls back to "Unknown" on any error.

Note: the app in the report was still on v1.6.4 (the dialog itself came from v1.6.4's updater). This fix is included in v1.6.10 and later; updating through the in-app updater (or installing this APK) resolves it.

Version: 1.6.10 (versionCode 22)
