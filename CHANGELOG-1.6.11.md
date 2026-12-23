# Zyro Downloader v1.6.11

## Reliability upgrade

- Added explicit first-valid HTTP/HTTPS URL extraction for the user-triggered Paste & Download action, including surrounding-text and punctuation handling.
- Preserved the frozen UI and existing share-to-Zyro flow.
- Fixed zero-free-space checks in the yt-dlp staging directories so storage failures are reported instead of being swallowed.
- Kept platform downloads in app-private writable staging and cleaned failed temporary fragments.
- Hardened update verification with the APK's actual package versionCode and matching signing certificate before installation.
- Added JVM coverage for clipboard/shared URL extraction.

Version: 1.6.11 (versionCode 23)
