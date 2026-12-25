# Zyro Downloader v1.6.20

## URL and provider hardening
- Recognize current Threads and LinkedIn hostnames and the X short-link host `t.co`.
- Resolve public short/share links for X, Pinterest, Dailymotion and OneDrive with bounded redirect handling.
- Reject short-link redirects that unexpectedly change from one recognized platform to another.
- Use domain-boundary matching for Facebook and TikTok redirect hosts to avoid treating lookalike domains as official short-link hosts.
- Preserve the original public post URL as Referer and its origin as Origin for direct image CDN downloads. Add an image-oriented Accept header to those requests.

## Compatibility
- Version name: 1.6.20
- Version code: 32
- Application ID: `com.zyro.downloader`
- Existing package, storage folders, ABI splits and signing configuration are unchanged.
- No paid dependency or AI component added.

## Verification boundary
- JVM regression tests cover URL host recognition, short-link policy, same-platform canonical URLs, and lookalike-host rejection.
- CI must pass the JVM tests and both ABI Android release builds before publication.
- The existing free `yt-dlp-android:2.0.2` dependency remains pinned and does not include curl-cffi TLS fingerprint impersonation. The embedded yt-dlp runtime has no new PO Token provider in this release. Therefore this release does **not** claim that the previously reported YouTube HTTP 403 is fixed, or that every platform URL will download.
- Live metadata and full media downloads from YouTube, Facebook, Instagram, TikTok, X, Vimeo, Threads and LinkedIn still require fresh public test links and physical ARM64 device verification. Link recognition and metadata extraction alone do not count as successful download tests.
- Private, login-only, paywalled, DRM-protected or region-restricted content is not bypassed.
