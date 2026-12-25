# Zyro Downloader v1.7.0

## Focused social-platform reliability update

- Bundle upstream yt-dlp **2026.12.12** in the app's local :ytdlp Android library module (Python 3.13 / Chaquopy), instead of shipping the older published yt-dlp Android AAR unchanged.
- Keep platform work scoped to Facebook, Instagram, TikTok, and Twitter/X.
- Resolve Instagram /share/... landing pages before extractor metadata requests.
- Add a bounded Twitter/X legacy API fallback when the default extractor fails or exposes no real downloadable stream. Preserve the selected extractor profile through format selection and the actual download request.
- Make the embedded runner reject unknown CLI-style options instead of silently ignoring them; explicitly map the supported --extractor-args form used by the X fallback.
- Separate **Resume** (paused jobs) from **Retry download** (failed/cancelled jobs).
- Respect HTTP Retry-After for eligible direct HTTP transfers, with a bounded delay and the existing exponential retry policy. Extractor-managed social-media transfers retain error-classified bounded retries; their response headers are not currently exposed to this Retry-After parser.
- Add regression tests for platform URL forms, Retry-After timing, and strict Python runner option validation.

## Scope and verification notes

The app only reports formats actually exposed by yt-dlp; a preview thumbnail is not treated as a downloadable stream. Public, accessible posts are the supported target. Login-required/private, removed, geo-blocked, DRM-protected, or platform-challenge content cannot be guaranteed.

A successful Android build and unit tests do not by themselves prove live extraction or media downloads on all four services. Release approval still requires real public-link metadata, video/audio transfer, file integrity/playback checks, and an ARM64 device test. These checks must be reported individually for Facebook, Instagram, TikTok, and X.
