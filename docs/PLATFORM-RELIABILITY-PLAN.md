# Zyro Downloader — Platform Reliability Plan

Target: maximize successful downloads from lawful, public, user-accessible posts across supported providers. A percentage is an engineering target, not a promise: provider-side login, rate limits, regional restrictions, CAPTCHA, DRM, deleted/private posts and API changes can make a link unavailable.

## Required extraction pipeline

1. **URL intake and canonicalization**
   - Extract a single HTTP(S) URL from pasted/shared text.
   - Resolve redirect chains with bounded hops and timeouts.
   - Read same-provider `rel=canonical` and Open Graph `og:url` metadata from public HTML.
   - Reject cross-provider canonical targets, unsafe schemes, localhost/private-network redirects and malformed URLs.
   - Preserve original URL and resolved URL separately for diagnostics and Referer context.

2. **Provider-specific extractor**
   - Use yt-dlp's native extractor first, with provider-specific headers and the exact post URL as Referer.
   - Keep provider profiles separate: YouTube, TikTok, Instagram, Facebook, X, and generic direct media.
   - Never treat a preview thumbnail as a video or as a full-size image.
   - Parse only real extractor formats; support video-only + audio-only, muxed AV, audio-only, actual image formats, HLS, DASH, and playlists.

3. **Public-page fallback**
   - If the provider extractor returns no media, inspect bounded public HTML for typed `og:video`, Twitter stream metadata, video/source tags, JSON-LD `contentUrl`, and public media manifests.
   - Preserve the originating page URL and platform headers for CDN probes and downloads.
   - Reject `blob:`, `data:`, JavaScript URLs, tracking pixels and thumbnail-only candidates.
   - Probe candidate streams before presenting a download option; do not claim success based only on a URL string.

4. **Authenticated session fallback (future integration gate)**
   - Provide an explicit in-app WebView sign-in flow for providers that permit it.
   - Store cookies only after user consent, scoped per provider, encrypted at rest, and removable by the user.
   - Export valid Netscape cookies to yt-dlp's `--cookies` option; never log cookie values or include them in debug reports.
   - Do not scrape another app's private browser storage or silently collect credentials.
   - Retry extraction once with the provider's session only when the user has opted in.
   - This layer is NOT currently wired into the active v1 engine.

5. **Download and media validation**
   - Re-resolve signed URLs when explicitly expired; do not misclassify every HTTP 403 as expiry.
   - Retry transient timeouts, 408, 429 (with backoff/Retry-After) and 5xx with bounded attempts.
   - Do not hammer status-code-0, login-required, CAPTCHA, geo-blocked, DRM or rate-limited responses.
   - Preserve Referer/Origin and required request headers for CDN segment requests.
   - Verify non-zero output, file signature/container, and for media probe duration plus expected audio/video streams before marking complete.
   - Resume only when byte ranges and validators prove the partial file belongs to the same resource; otherwise restart safely.
   - Clean staging files after cancellation/failure and retain redacted diagnostics.

## Provider-specific acceptance matrix

| Provider | Link cases | Required proof |
|---|---|---|
| YouTube | youtu.be, watch, shorts, playlist | video, audio-only, muxed format, playlist item; test 403/429/expired URL |
| TikTok | vt short link, canonical video, photo carousel | canonical resolution, real video stream or actual photo items; status-code-0 diagnostics |
| Facebook | /watch, /reel, /videos, share links | real video stream; login/checkpoint classification; no thumbnail-as-video |
| Instagram | /reel, /p, /tv, short/share URL | real media stream; login/rate-limit separation; carousel image/video item handling |
| X | /status post with video, image-only post | real video variants and audio; image-only post exposes actual image; no preview-only success |
| Generic | MP4, MP3, HLS, DASH, image URL | redirects, query-signed URL, range/resume, MIME/signature mismatch |

## Release gate

- JVM regression tests pass.
- Android release build, alignment and signature checks pass.
- Each supported provider is tested on a physical ARM64 device using fresh public sample links.
- For each test, save redacted debug data and verify the downloaded file opens/plays and has expected streams/dimensions.
- A provider is not marked supported based solely on successful link parsing or metadata extraction.
- Report per-provider pass rate from a repeatable test set; never market 95% unless measured on that set.

## Current state

- Present: yt-dlp extractor, public HTML metadata fallback, HLS/DASH handling, URL canonicalization, real-format filtering, error classification, exact post Referer, and direct media download.
- Missing: authenticated WebView cookie capture/export, robust provider-specific photo-carousel extraction where yt-dlp does not expose items, automated cross-provider device test harness, and runtime yt-dlp updates outside the embedded AAR.
- The free `yt-dlp-android:2.0.2` package does not include curl-cffi TLS impersonation. The current bundled extractor is therefore not equivalent to a desktop browser request fingerprint.
