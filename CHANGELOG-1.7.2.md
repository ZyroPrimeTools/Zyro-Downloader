# Zyro Downloader v1.7.2

## Android compatibility and distribution

- Set Android minimum SDK to 24 (Android 7.0), target SDK 35 and compile SDK 35.
- Enable core-library desugaring for Android 7.x compatibility.
- Always sign the GitHub sideload APK with the exact v1.7.1 sideload certificate so existing users can update in place. This repository staging key is not a Google Play production key.
- Sign the AAB with the v1.7.1 sideload key when production credentials are absent, or with the protected production key when all four CI secrets are supplied. Partial production-key configuration fails closed.
- Build ARM64 APK and AAB artifacts and verify APK alignment, mandatory APK v2 signature (v3 optional), AAB signature and SHA-256 checksums.
- Explicitly mark release builds non-debuggable and non-test-only.

## Extractor transport and reliability

- Route Android metadata extraction through the embedded Python runner, aligning metadata transport with the actual yt-dlp download runner.
- Require curl_cffi Chrome 152 impersonation for supported social providers and YouTube URLs, with a desktop Chrome User-Agent and provider Referer headers.
- Replace the old Android Chrome 124 mobile fingerprint in URL redirect resolution and extractor requests.
- Add YouTube player-client selection excluding `android_sdkless` for metadata and download requests.
- Retry once after HTTP 400/403 or expired/signature-related download failures. Each attempt re-runs yt-dlp extraction against the original page URL instead of reusing a previously extracted signed CDN URL.
- Estimate DASH stream sizes using exact size, approximate size, then duration × bitrate; combine estimated video and audio sizes when both are known.
- Accept animated GIF media only when the extractor supplies actual audio/video codec metadata.

## Existing fallbacks retained

- Retain Instagram post and Facebook photo-share image fallbacks.
- Retain Facebook share/reel Open Graph video fallback and X legacy extractor fallback.
- Preserve sequential video-then-audio merging: an audio fetch is not started if the video fetch fails.

## Additional provider and diagnostics work

- Configure YouTube player clients to exclude android_sdkless and fall back across default, web_safari and iOS player APIs. QuickJS/Deno is not bundled; the app reports JS runtime availability rather than claiming challenge execution.
- Add curl_cffi-backed Open Graph video/image fallback for public Threads, Snapchat Spotlight and Facebook share pages. Video URLs are re-extracted at download tap time and fetched through Chrome-152 impersonation with the source-page Referer.
- Add local Debug Report actions in Settings: copy sanitized JSON or save under Download/Zyro/logs. Reports include the last captured attempt, device/runtime versions, format sizes, HTTP status, error class and outcome. URL query parameters and credential material are excluded; reports are never uploaded.
- Extend DASH size display to estimate video and audio components independently from bitrate and duration when exact or approximate sizes are missing.

## Verification and known limitations

- The release workflow must pass Java regression tests, Python syntax/unit tests, ARM64 package/ELF closure verification and signed artifact checks before publishing.
- No claim is made here that every live provider link succeeds. Provider access may depend on cookies, account state, region, rate limits, CDN expiry and upstream platform changes.
- Android device/emulator runtime testing is required to prove native curl_cffi loading and real Chrome 152 requests. CI packaging checks alone do not prove that runtime behavior.
- QuickJS/Deno-based YouTube EJS challenge execution and bespoke Snapchat/Threads media resolvers are not included in this release change; YouTube challenge behavior and unsupported provider routes remain subject to live verification.
