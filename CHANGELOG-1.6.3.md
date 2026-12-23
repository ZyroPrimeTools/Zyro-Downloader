# Zyro Downloader v1.6.3

- Settings Appearance: 14dp clean spacing between the system-theme description and the Dark/Light/System row.
- Extractor version now shows the real runtime yt-dlp version (cached `--version` query) in Settings and in every Debug details report; "Bundled" placeholder removed. Update extractor honestly reports that this build cannot update yt-dlp separately from the app (it refreshes and shows the real version).
- Facebook: profile links are detected early with a clear message; login/checkpoint redirects classify as LOGIN_REQUIRED ("This platform requires sign-in to open this link."), never HTTP 400 / Unsupported URL; when a login redirect contains a valid next= media URL, that canonical URL is used instead of feeding m.facebook.com/login to yt-dlp.
- Debug details now include Input URL, Resolved URL, login-redirect flag, exact yt-dlp version, staging dir, HTTP status (actual code or N/A) and fuller raw stderr.
- DRM/paywall wording unified: "This content is DRM-protected or paywalled and cannot be downloaded." Privacy policy line updated accordingly (old "Private, paywalled or DRM-protected content is not supported." removed). DRM decryption/paywall bypass is NOT added.
- Versions: app 1.6.2 (14) -> 1.6.3 (15); library dev.ffmpegkit-maintained:yt-dlp-android:2.0.2 (latest on Maven), bundled yt-dlp 2026.6.9. No JS runtime/EJS bundled in this AAR.
