# Zyro Downloader v2 — Kotlin core

Production-grade rewrite track (spec: [`docs/V2-SPEC.md`](../docs/V2-SPEC.md)).
The shipped **v1.6.0 Java app at the repo root is untouched** — v2 grows
beside it and replaces it module by module.

## Status

| Phase | Spec § | Status |
|---|---|---|
| 1. URL parsing & classification | §1 | ✅ `parser/UrlParser.kt` (extract, normalize/tracking-strip, classify, platform detect) |
| 2. Unified data schema | §2 | ✅ `model/Models.kt` (HeaderBundle, MediaFormat, MediaItem, PlaylistContainer, DownloadTask, structured errors) + Room entities/DAOs in `android/.../download/Entities.kt` |
| 3. Five-layer waterfall extractor | §3 | ✅ `engine/ExtractorEngine.kt` (L1 direct probe incl. DRM sniff, L2 yt-dlp hook, L3 HTML/iframe scan, L4 WebView hook, L5 cookie retry) + `engine/WebViewSniffer.kt` (Android, header capture) |
| 4. Playlist controller + JIT queue | §4 | ✅ `playlist/PlaylistEngine.kt` (range selection, filters, archive check, preset fallback, filename template/sanitizer, .m3u export) |
| 5. Resilient queue / FFmpeg / storage | §5 | ✅ `download/QueueEngine.kt` (semaphore concurrency, JIT resolve, failure isolation, jittered backoff, 403 auto-refresh, storage pre-check, retry-failed) |
| 6. Error matrix + edge-case tests | §6 | ✅ structured `ExtractError` codes; JVM tests in `src/test/` |

## Run the core (no Android SDK needed)

```bash
cd v2
gradle run      # smoke demo: parse messy shared text, classify, render a filename
gradle test     # parser / playlist / sanitizer unit tests
```

Pure-JVM module: `parser`, `model`, `playlist`, `download/QueueEngine` and
`engine/ExtractorEngine` have zero Android imports. Android-only files
(`WebViewSniffer`, Room entities) are compiled in the future app module.

## Next steps (app module)

1. Android app module: Jetpack Compose UI (MVVM/MVI) over this core.
2. Foreground `DownloadService` bound to `QueueEngine` + Room (`download_tasks`, `download_archive`).
3. Wire `ytDlpExtractor` to the maintained yt-dlp Android AAR + silent extractor updater.
4. Wire `webViewSniffer` into `ExtractorEngine` (already signature-compatible).
5. FFmpeg mux/HLS stitching via the existing v1 `MediaTools` patterns; SAF/MediaStore output.

## Hard rules (from spec)

- Never decrypt/bypass DRM (Widevine/FairPlay). DRM streams fail cleanly with `DRM_PROTECTED`.
- Resolve CDN URLs just-in-time, immediately before download — never upfront for a whole playlist.
- One failed playlist item never blocks the rest; use "Retry Failed Items".
- Sanitize every filename; no path traversal, no null bytes.
