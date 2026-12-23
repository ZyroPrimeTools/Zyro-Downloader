# Zyro Downloader 1.6.13

## Extractor and network reliability
- Read the bundled yt-dlp version directly from `yt_dlp.version.__version__`; version display no longer attempts a YouTube request.
- Run metadata inspection through `YoutubeDL.extract_info(url, download=False)` and JSON-safe sanitization instead of relying on unsupported CLI flags or a wrapper that does not return stdout.
- Validate every option sent to yt-dlp-android 2.0.2 and remove flags the runner silently ignored.
- Capture extractor error log lines and distinguish unavailable routes, unvalidated internet, DNS failures, timeouts, HTTP errors, and platform sign-in/bot checks.
- Automatically wait for Android's validated-network callback before retrying connectivity failures; users can pause or cancel while waiting.
- Keep platform download execution, progress callbacks, cancellation, and app-level retry behavior separate from metadata inspection.

## Settings polish
- Simplify the Settings hierarchy and spacing while preserving all existing controls and saved preference keys.
- Split Background and Engine into concise sections and remove the misleading standalone extractor-update action.
- Keep battery optimization access optional and preserve the existing Light/Dark/System theme behavior.

## Version and verification
- Version name: 1.6.13
- Version code: 25
- Application ID: `com.zyro.downloader`
- JVM regression tests include network error classification and the yt-dlp-android 2.0.2 option contract.
- Android build, APK signature/alignment, and device/network integration tests must pass before this version is tagged or published.
