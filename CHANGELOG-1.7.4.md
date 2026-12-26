# Zyro Downloader v1.7.4

## Version and distribution
- Bump versionName to 1.7.4 and versionCode to 37.
- Retain Android minSdk 24, targetSdk 35, compileSdk 35, ARM64-only native packaging and the v1.7.1-compatible sideload signing identity.
- Preserve strict APK v2 signature, certificate fingerprint, checksum and ARM64 ELF verification gates.

## Transport selection
- Install an explicit yt-dlp request-handler preference so CurlCFFIRH wins whenever a request carries a validated impersonation target.
- Convert the Chrome 152 target to ImpersonateTarget before YoutubeDL construction.
- Report requested_request_handler separately from actual_request_handler; the latter is derived from yt-dlp RequestDirector handler validation rather than library-import presence.
- Keep social-provider transport fail-closed when curl_cffi or the required impersonation target is unavailable.

## Provider fallback adapters
- Add session-scoped SSSTik HTMX token flow and HTML/slide payload parsing.
- Add SnapTik packed-response HTML parsing, SaveTT AJAX response parsing, and Facebook FDown/SnapSave/SnapWC HTML parsers.
- Add structured parsers for Snapchat Next.js/OG metadata, X syndication JSON, Threads embedded JSON/carousels, and Instagram progressive/photo metadata.
- Keep provider responses fixture-testable without depending on CI runner access to third-party websites; network fallback requests use curl_cffi Chrome 152 and fail independently without exposing tokens or cookies.
- Provider parsers accept only HTTPS media URLs from the configured media/CDN host allowlist.

## Python diagnostics
- Capture sanitized Python traceback frame metadata at the Python exception boundary before exceptions cross Chaquopy.
- Expose compact sanitized traceback details to the Android diagnostic layer without source lines, locals, cookies, tokens, or authorization headers.
- Preserve single-attempt retry policy and manual Retry behavior.

## Verification status
- CI must confirm real yt-dlp 2026.12.12 request-handler selection is curl_cffi for an impersonated social-provider request.
- CI must run JVM and Python regression suites, ARM64 APK build, APK v2 signature and certificate comparison, and native ELF dependency verification.
- Provider access remains subject to platform availability, account/session requirements and upstream anti-bot restrictions. No provider is considered fixed without successful media extraction and download evidence.
- No physical Android device test is claimed by CI.
