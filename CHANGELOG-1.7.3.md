# Zyro Downloader v1.7.3

## Android distribution
- Bump Android app version to 1.7.3 (versionCode 36), retaining minSdk 24, targetSdk 35 and compileSdk 35.
- Keep the ARM64 sideload APK signed with the v1.7.1/v1.7.2-compatible certificate. APK v2 signature and independent certificate fingerprint comparison remain mandatory.
- Preserve strict ARM64 Python package and ELF dependency verification, including the native curl_cffi impersonation symbol.
- Keep production Play Store signing material outside the repository; protected CI secrets remain optional for AAB signing only.

## yt-dlp runtime regression fix
- Centralize all embedded YoutubeDL construction through a defensive options normalizer.
- Convert string impersonation values to yt_dlp.networking.impersonate.ImpersonateTarget objects before constructing yt-dlp; retain an already-typed object and fall back to a supported Chrome target when parsing fails.
- Validate http_headers, extractor_args and js_runtimes container shapes received through the Chaquopy bridge.
- Apply the same desktop Chrome 152 curl_cffi transport and provider Referer policy to metadata and actual downloads, including direct image/OG media requests.
- Extend YouTube player-client fallbacks to default (excluding android_sdkless), Android VR, web Safari and iOS.
- Add allowlisted TikTok hydration JSON and one-shot TikWM fallback for public HD video, MP3 audio and slideshow URLs; extract all Instagram carousel display_url images; add Snapchat embedded videoUrl and short-link fallback.
- Add domain-scoped Netscape cookie support to curl_cffi direct-media fallbacks and choose X GraphQL with imported cookies versus syndication without cookies.
- Add progressive MP4 fallback if DASH merging fails.
- Default yt-dlp retry counts to zero and use explicit integer retry settings.

## Download behavior and diagnostics
- Disable app-managed automatic retry loops; failed jobs now remain failed until the user explicitly taps Retry. The manual retry path starts from the original page URL so metadata and signed CDN URLs are refreshed.
- Add sanitized traceback frame metadata (file, line, function, exception type and module) to local Debug Reports. Raw traceback text, locals, cookies, tokens and authorization headers are not exported.
- Retain local-only Copy JSON / Save JSON behavior.
- Replace unlimited concurrent downloads with a validated positive integer limit (1–100); legacy unlimited preferences migrate to the finite maximum. Add pure JVM validation/migration tests.
- Update About attribution to Z - A - K.

## Verification and known limitations
- CI runs JVM regression tests, Python syntax/unit tests, ARM64 APK build, APK v2 signature verification, sideload certificate comparison, native ELF closure checks and artifact upload.
- Public provider smoke tests remain advisory because upstream anti-bot, account/session and region gates can block public test URLs independently of the app. The workflow uploads provider-specific smoke evidence.
- This release does not claim universal success for TikTok, X, Instagram private content, or YouTube JavaScript challenge cases. QuickJS/Deno availability is reported; device runtime and live provider download behavior must not be inferred from packaging tests alone.
- No physical ARM64 device/emulator run is part of the CI release gate.
