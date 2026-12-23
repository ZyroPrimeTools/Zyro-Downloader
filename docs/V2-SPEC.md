You are a Senior Android Systems Architect and Media Engineering Specialist. Design and implement a production-grade, universal media and playlist downloader application using **Kotlin, Jetpack Compose, Coroutines/Flow, Room DB, WorkManager, Foreground Service, OkHttp, Android WebView, FFmpeg, and an embedded extractor engine (`yt-dlp` via `youtubedl-android` or modular plugin architecture)**.

Follow Clean Architecture (MVVM/MVI + Repository + Engine Layer). Do not give high-level summaries or stubbed pseudocode—provide concrete data models, interfaces, state machines, and working core logic. Respect all DRM boundaries: never implement DRM decryption or bypass logic (Widevine/FairPlay); detect DRM-protected streams and surface a clear, non-crashing error state.

---

### 1. Input Parsing & URL Classification Engine
Build a robust input parser that handles messy real-world inputs:
- Extract all valid `http`/`https` URLs from raw shared text (e.g., `"Watch this https://vm.tiktok.com/... and https://youtu.be/..."`) using safe regex.
- Support **multi-URL batch paste** (newline/space separated).
- Resolve `301`/`302`/`307`/`308` redirects with timeouts and redirect-hop limits to reveal the final canonical domain.
- Strip tracking parameters (`utm_*`, `si`, `fbclid`, `igsh`, etc.) while preserving media-identifying parameters (`v`, `list`, `index`, `t`, `id`).
- Classify each normalized URL into one of: `DIRECT_MEDIA`, `SINGLE_PAGE`, `PLAYLIST_OR_COLLECTION`, `CHANNEL_OR_PROFILE`, or `MIX_RADIO` (apply an explicit cap prompt for infinite mixes).

---

### 2. Unified Data Schema
Normalize output from every extraction layer into a single set of Kotlin data classes so the UI and Download Manager behave identically regardless of source platform:
- `HeaderBundle`: `userAgent`, `referer`, `origin`, `cookies`, `customHeaders`.
- `MediaFormat`: `formatId`, `url`, `container` (`mp4`, `webm`, `m3u8`, `mpd`, `mp3`, `m4a`), `vCodec`, `aCodec`, `resolution`, `fps`, `bitrate`, `estimatedBytes`, `isVideoOnly`, `isAudioOnly`, `requiresMux`, `isDrmProtected`, `headers: HeaderBundle`, `expiresAtEpochMs`.
- `MediaItem`: `platform`, `mediaId`, `originalUrl`, `title`, `uploader`, `durationSec`, `thumbnailUrl`, `subtitles`, `formats`, `extractionLayer`.
- `PlaylistContainer`: `playlistId`, `title`, `uploader`, `totalCount`, `entries: List<PlaylistEntry>` (lightweight stubs), `nextCursor/pageToken`, `isLiveFeed`.
- `DownloadTask`: persistent Room entity storing `taskId`, `playlistId?`, `playlistIndex?`, `sourceUrl`, `platform`, `mediaId`, `targetFormatSpec`, `outputPath`, `status` (`QUEUED`, `RESOLVING`, `DOWNLOADING`, `MUXING`, `PAUSED`, `COMPLETED`, `FAILED`, `SKIPPED_DUPLICATE`), `bytesDownloaded`, `totalBytes`, `speedBps`, `retryCount`, `errorCode`, `errorMessage`, `createdAt`, `updatedAt`.

---

### 3. Five-Layer Waterfall Fallback Extraction Pipeline
Implement a chain-of-responsibility extractor executing layers in order of lowest cost to highest cost, stopping at the first valid non-DRM result:

1. **Layer 1 — Direct Media Probe (Fast Path):** Send `HEAD` (fallback to ranged `GET: bytes=0-0` if `HEAD` is blocked). Match `Content-Type` (`video/*`, `audio/*`, `application/vnd.apple.mpegurl`, `application/dash+xml`) or URL extension (`.mp4`, `.m3u8`, `.mpd`, `.mp3`, `.webm`, `.m4a`). Skip parsing and pass straight to downloader/FFmpeg.
2. **Layer 2 — Domain Router & Dedicated Extractor:** Route known domains to `yt-dlp` / platform extractors. Design a **runtime silent updater** mechanism so extractor definitions update independently of APK updates. Handle audio-only, video+audio split formats, subtitles, chapters, and cookies.
3. **Layer 3 — Generic HTML & Recursive Iframe Scanner:** For unknown sites/blogs, parse HTML safely to detect `<video>`, `<audio>`, `<source>`, OpenGraph (`og:video`), Twitter Cards, and JSON-LD (`VideoObject`). If an `<iframe>` embeds another player (e.g., Vimeo/YouTube/Dailymotion), recursively feed that iframe URL back into **Layer 2** with a strict recursion depth limit (e.g., max 2 hops).
4. **Layer 4 — Hidden WebView JS Sniffer + Header Capture:** When static parsing fails (JS-rendered players/SPAs), load the URL in a sandboxed, lifecycle-aware hidden `WebView` with strict timeout and domain-safe rules. Intercept network requests via `shouldInterceptRequest` to catch `.m3u8`, `.mpd`, `.mp4`, and media MIME responses. Capture and bind the full **`HeaderBundle`** (`Referer`, `Origin`, `User-Agent`, and `CookieManager` cookies) to every discovered stream—without headers, CDNs return `403 Forbidden`.
5. **Layer 5 — Authenticated Cookie Retry & Guardrails:** If Layers 2–4 return `401`/`403`/age-gate/login errors, allow retry using user-authorized session cookies stored encrypted in Android Keystore. Detect and immediately fail gracefully on Widevine/FairPlay DRM manifests (`#EXT-X-KEY` with DRM scheme / `ContentProtection`), CAPTCHAs, or hard paywalls with structured error codes.

---

### 4. Powerful Playlist, Channel & Batch Download Logic
This is the core differentiator—engineer it specifically to avoid timeouts, expired URLs, and partial failures:

- **Two-Phase Lazy Extraction (Flat Parsing):** Never resolve full streaming formats for all 500 items upfront.
  - *Phase A (Preview):* Run flat/metadata-only playlist extraction (`--flat-playlist` + chunked pagination/range slices like `1..50`) so the playlist renders in seconds with title, duration, thumbnail, and index.
  - *Phase B (Just-In-Time Resolution):* Resolve each item's actual CDN media URL **immediately before** its download slot starts (not when queued), eliminating `403` errors caused by expiring CDN tokens.
- **Interactive Selection & Filtering:**
  - Select All / Deselect All / Invert Selection / Range syntax (`1-20, 35, 50-60`) / Reverse Order.
  - Filters: skip Live streams, skip Shorts/duration under X seconds, skip already downloaded items, skip members-only/unavailable stubs.
- **Global Format Template with Smart Fallback:**
  - Let users pick one preset for the whole playlist (e.g., `"Best Video <= 1080p MP4"` or `"Audio Only M4A 192kbps"`).
  - If an item lacks 1080p, automatically step down to the best available quality below target rather than failing.
- **Duplicate Prevention & Playlist Sync (Download Archive):**
  - Maintain a Room DB `download_archive` table keyed by `(platform, mediaId)` + `qualityProfile`.
  - When re-pasting an existing playlist, offer **"Sync New Only"** to automatically mark previously downloaded items as `SKIPPED_DUPLICATE` and fetch only newly added items.
- **File Naming, Path Security & Organization:**
  - Support sanitized template variables: `{playlist_index:03d} - {title} [{id}].{ext}` inside a dedicated playlist subfolder.
  - Strictly sanitize filenames against illegal filesystem characters and path-traversal sequences (`../`, null bytes, excessive length).
  - Optionally embed cover art/ID3/MP4 metadata, save/embed subtitles, and generate a local **`.m3u` playlist file** pointing to downloaded files in correct index order.
- **Auto-Refresh for Expired Streams Mid-Download:** If an active download throws `403`/`410` mid-transfer, automatically re-run extraction once to fetch a fresh URL while preserving partial bytes if server supports byte ranges.

---

### 5. Resilient Download Queue, FFmpeg & Storage Manager
- **Persistent Queue & Service Lifecycle:** Store every task in Room DB and execute inside a foreground service (handling Android notification progress updates, per-item & aggregate playlist progress bars, and safe pause/resume across process death or network changes).
- **Concurrency & Rate-Limit Protection:** Configurable max parallel downloads (default 2–3), optional multi-threaded HTTP `Range` segmented downloads for direct files, per-domain rate throttling, and jittered exponential backoff retries on `429`/`5xx`/timeouts.
- **Failure Isolation:** One deleted, private, geo-blocked, or DRM-locked item in a 100-video playlist must log its exact error, move to `FAILED`, increment a retry summary, and **never block or cancel** remaining queued items. Provide a one-tap **"Retry Failed Items"** action.
- **FFmpeg Post-Processing Pipeline:** Handle HLS (`.m3u8`) / DASH (`.mpd`) segment downloading and stitching, muxing split video+audio streams into `.mp4`/`.mkv` (stream-copy `-c copy` whenever codecs are compatible to save battery/time; re-encode only when required), and audio extraction (`mp3`/`m4a`).
- **System Safety:** Pre-check free disk space before launching a batch (warn if estimated size exceeds available space), Wi-Fi-only toggle, and clean **Android Scoped Storage (`MediaStore` / SAF)** integration without legacy permissions hacks.

---

### 6. Output Requirements
Deliver the design and code in clear, structured phases (do not skip implementation details):
1. Complete package/module folder structure and Gradle dependency strategy (noting APK size trade-offs / ABI splits).
2. Unified Kotlin data models + Room entities/DAOs (including `download_archive`).
3. Full implementation skeleton of the **5-Layer Waterfall Extractor Pipeline** (including redirect resolver, recursive iframe guard, and `WebView` `shouldInterceptRequest` header capture).
4. Complete **Playlist Controller + Just-In-Time Queue Engine** (flat parsing, selection filter logic, duplicate archive check, retry/isolation state machine, `.m3u` export, filename sanitizer).
5. Structured **Error Matrix** mapping HTTP/extractor failures to user-friendly messages and automatic recovery actions.
6. Edge-case test checklist (expiring URLs, private playlist items, emoji/RTL titles, 500+ video playlists, network drop mid-mux, low storage, DRM streams).
