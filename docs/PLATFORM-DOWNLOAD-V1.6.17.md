# v1.6.18 Platform Download Fixes

## Scope

This release candidate focuses on URL resolution and truthful video/audio/image format handling. It does not claim that every social-network post is downloadable: platform access, authentication, regional rules, request fingerprinting and rate limits remain external constraints.

## Changes

- Resolve canonical same-platform URLs from public HTML `<link rel="canonical">` and Open Graph `og:url` metadata after short-link redirect handling. Cross-platform canonical targets are rejected.
- Use the exact recognized post URL (not only the platform home page) as Referer and its origin as Origin during metadata extraction and yt-dlp format downloads for TikTok, Instagram, Facebook, X and YouTube.
- Treat the extractor's root `thumbnail` only as preview art. An image download option now requires an actual image format entry; a video post with only a thumbnail is reported as having no exposed stream instead of being misrepresented as an image download.
- Read `requested_formats` when it is returned as either an object or an array.
- Offer audio extraction from a real muxed video+audio format only when the extractor exposes no dedicated audio-only format. The video stream is removed by FFmpeg during audio conversion.
- Classify generic HTTP 403 as a platform refusal, not an expired URL. Only explicit expiry signals such as HTTP 410 or an expired signed URL are automatically re-resolved.
- Classify TikTok status-code-0 failures and Instagram rate-limit wording without hammering the same request through automatic retries.
- Bump Android version to 1.6.17 / versionCode 30. Windows artifact names now follow the app version.

## Test status

The JVM suite covers canonical same-platform URL acceptance, cross-platform canonical rejection, HTTP 403 vs 410 classification, TikTok status-code-0 classification, and Instagram rate-limit wording. CI APK packaging and signing must pass before publishing.

## Known platform limits

The current free `yt-dlp-android:2.0.2` dependency embeds yt-dlp 2026.06.09 and does not include `curl-cffi` TLS impersonation. Consequently, TikTok/Instagram (and sometimes YouTube) may still reject requests even after these application-side fixes. Authenticated WebView cookie capture / browser-network sniffing is not yet integrated into the active v1 engine. Public links that require sign-in, CAPTCHA, a private session, or are region-blocked cannot be guaranteed to work.

## Required physical-device verification

Test each public sample on an ARM64 device after installing the v1.6.18 APK:

1. TikTok short link: confirm it resolves to the canonical video URL, then test formats and download.
2. YouTube watch/share link: test metadata, at least one video format, and audio-only output; record 403/429/expiry diagnostics.
3. Facebook public video/reel: confirm the Video tab exposes a real stream; the thumbnail must remain preview-only.
4. Instagram public Reel: test with an accessible public post; separately record login-required and rate-limit outcomes.
5. X public video post: confirm a real video/audio stream is exposed; no thumbnail-only success.
6. A genuine image post: confirm an actual image format is downloadable.

Do not mark platform coverage complete from compilation or metadata-only tests. Confirm successful media files open and have non-zero duration / dimensions as appropriate.


## v1.6.18 hardening
- Pass the exact public post URL as Referer on yt-dlp metadata and media requests. Previously the extractor used only the platform home page, which can be insufficient for post/CDN token validation.
- Unit tests verify TikTok/Facebook post path preservation, fragment stripping, and rejection of unrecognized hosts.
