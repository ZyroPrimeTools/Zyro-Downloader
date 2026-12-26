# Zyro Downloader v1.7.5

## Reliability and Android UI

- Pass the exact selected direct fallback media URL from metadata into the download worker; do not re-extract the page or silently substitute another fallback format during Download.
- Preserve sanitized Python traceback frames and download-stage/provider/HTTP/exception diagnostics for direct-media transfer failures.
- Remove browser impersonation from the Microlink JSON API request.
- Apply status-bar, display-cutout and navigation-bar safe insets to the Android root view.
- Keep extractor-backed yt-dlp format IDs and FFmpeg DASH merging; direct fallback MP4/MP3 remains a single direct transfer.
- Retain manual Retry only, zero automatic retry counts, ARM64 runtime checks and the existing sideload signing identity.

## Verification

CI regression tests cover direct URL handoff, Microlink request options and safe-area inset wiring. Provider live availability remains subject to upstream platform changes.
