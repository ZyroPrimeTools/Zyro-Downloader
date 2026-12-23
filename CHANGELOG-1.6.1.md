# Zyro Downloader v1.6.1

## Fixed
- `[Errno 30] Read-only file system` on Facebook Reels: yt-dlp now always gets an explicit writable temp/home directory (`cacheDir/ytdlp_tmp/job-<id>`, created with `mkdirs()`), `-P temp:` / `-P home:` paths, and orphan `.part`/`.ytdl` fragment cleanup on failure.
- Filename sanitization: blocks `..` traversal, replaces `|`, `·`, `/`, `\`, `:`, `*`, `?`, `"`, `<`, `>`, emojis and control characters; caps the base name at 80 chars while keeping ` [id].ext` suffixes.
- Error classification: new `DownloadErrorMapper` shows short honest English (storage, extractor-outdated, network, expired-403 auto-retry, login-required only on real auth signals, DRM, removed). Raw yt-dlp output — including github issue-report clutter — is kept only in collapsed Technical details.
- URL normalization before extraction: share-link redirect resolution (fb.watch, facebook.com/share, vt/vm.tiktok.com, youtu.be) with timeouts + browser UA, tracking-parameter stripping (`si`, `pp`, `feature`, `utm_*`, `igsh`, `fbclid`) while preserving `v`, `list`, `index`, `t`.
- YouTube sign-in misclassification removed: login/private is shown only when the extractor actually reports sign-in/private/age-gate content.
- Browser User-Agent + `Accept-Language` headers on extractor requests (Facebook/TikTok).

## Changed (UI polish, no feature changes)
- Home: clean link icon (no heavy boxed glyph), middle-ellipsizing single-line input, single "Paste & Download" / "Download" pill button, one calm helper line.
- Studio: status-bar inset on the top bar (no clipping), all raw unicode tile symbols replaced with clean labels, including removal of the Chinese `字幕` text above Caption Studio.
- Settings: tight Background performance section, compact battery row reflecting real state ("Enabled" badge when unrestricted), new "Extractor version" row with manual Update action.

## Notes
- All existing features, Studio tools, Settings and the `Download/Zyro/*` storage structure are preserved.
- Project-wide CJK scan (`[\u4E00-\u9FFF\u3400-\u4DBF\u3000-\u303F\uFF00-\uFFEF]`): zero matches in source/resources.
