You are a Senior Android Engineer fixing **Zyro Downloader**. Your top priority is to fix all platform download errors, remove every non-English/Chinese character, and polish the UI into a **simple, premium** experience **WITHOUT breaking any existing working features, Studio tools, Settings, or storage structure**.

Before editing anything, inspect the repository to locate: the download engine (`yt-dlp` / `youtubedl-android` or backend), URL resolver, error mapper, storage path helper, Home screen, Studio screen, and Settings screen. Make minimal, targeted, well-tested changes—do NOT rewrite unrelated working modules.

---

### PRIORITY 1: Fix All Platform Download Errors (Root Causes)

#### 1. Fix `[Errno 30] Read-only file system` & Filename Sanitization (CRITICAL)
In our logs, Facebook Reel extraction actually **succeeded** (`50K views · 1.3K reactions | Hafiz Mobail on Reels [1739046151151774].mp4.part`) and only crashed on write because `yt-dlp` had no explicit writable temp/output path.
- Always pass explicit writable paths to the download engine:
  - Temp/working/fragment directory (`-P temp:<path>`): `context.cacheDir/ytdlp_tmp` (ensure `mkdirs()` exists and is writable).
  - Final output directory (`-P home:<path>`): app-writable directory or scoped storage staging dir, then publish cleanly via **Android `MediaStore`** to the existing user folders (`Download/Zyro/Videos`, `Download/Zyro/Audio`, `Download/Zyro/Images`). Never let `yt-dlp` write to `/` or the process working directory.
- Add strict filename sanitization before saving:
  - Strip or replace illegal/problematic characters (`|`, `·`, `/`, `\`, `:`, `*`, `?`, `"`, `<`, `>`, emojis/control chars).
  - Limit filename length (e.g., max 80 chars + ` [id].ext`) and prefer `--restrict-filenames` or a custom sanitized template (`%(title).80s [%(id)s].%(ext)s`).
- Never leave orphan `.part` files behind on failure (clean them up safely or resume intentionally).

#### 2. Update `yt-dlp`, Add Silent Runtime Updater & URL Normalization
- Upgrade the bundled extractor engine (`yt-dlp` / `youtubedl-android`) to the latest stable version available for the project.
- Implement a safe, non-blocking **auto-updater** (with manual `"Check for extractor updates"` option in Settings) so `yt-dlp` updates automatically at runtime when outdated (`--update` / `YoutubeDL.getInstance().updateYoutubeDL(...)`) without needing a full APK rebuild.
- Before calling any extractor, build a **URL Normalizer**:
  - Extract the first valid `http`/`https` URL if pasted with extra share text.
  - Follow `301`/`302`/`307`/`308` HTTP redirects (with proper timeout & User-Agent) to resolve shortened share links:
    - Facebook: `facebook.com/share/p/...`, `facebook.com/share/r/...`, `fb.watch/...` → resolve to canonical post/reel/video URL.
    - TikTok: `vt.tiktok.com/...`, `vm.tiktok.com/...` → resolve to canonical `tiktok.com/@user/video/...` URL.
    - YouTube: `youtu.be/...`, `youtube.com/shorts/...`, `youtube.com/watch?...` → strip share tracking params (`si`, `pp`, `feature`, `utm_*`, `igsh`, `fbclid`) while preserving `v`, `list`, `index`, `t`.

#### 3. Fix Facebook, TikTok & YouTube Extraction Pipelines
Implement a reliable **Waterfall Fallback Pipeline** (keep all DRM protections respected—never decrypt Widevine/FairPlay; fail cleanly if DRM is detected):
- **Facebook (`/share/p/`, `/share/r/`, Reels, Watch):**
  - Fix `Cannot parse data` by resolving redirects first, ensuring latest `yt-dlp`, and passing realistic browser `User-Agent`, `Accept-Language`, and headers.
  - If `yt-dlp` still fails with `Cannot parse data`, fall back to a hidden sandboxed `WebView` sniffer (or mobile page HTML OpenGraph/`<video>`/JSON parser) that captures the public stream URL **plus `Referer`, `Origin`, `User-Agent`, and `Cookie` headers**, and passes them to the downloader/FFmpeg.
- **TikTok (`vt.tiktok.com`, `vm.tiktok.com`):**
  - Fix `Unexpected response from webpage request` by resolving redirects first, using updated `yt-dlp` extractor args/headers, and sending valid session/browser headers (and impersonation if supported by the current runtime).
  - Add fallback extraction via sandboxed `WebView` network interception (`shouldInterceptRequest` for `.mp4`/`.m3u8` + `CookieManager` headers) when `yt-dlp` returns an unexpected HTML/challenge response.
- **YouTube (`youtu.be`, `watch`, `shorts`, playlists):**
  - Inspect why public YouTube URLs are immediately hitting the `"This media requires sign-in or private access"` message. **Remove any overly aggressive pre-check, hardcoded URL block, or catch-all error override** that mislabels normal public extraction failures as login-only errors.
  - Ensure `yt-dlp` uses the latest version, proper JS runtime / solver compatibility supported by the embedded build, and resilient client fallback configuration for public streams.
  - Support optional user-authorized cookie/session attachment **only** when a user explicitly signs in via an in-app browser for their own account/age-restricted/private videos (never bypass access controls automatically).
- **Generic Sites & Playlists:** Keep direct media detection (`HEAD`/ranged `GET` for `.mp4`, `.m3u8`, `.mpd`, `video/*`, `audio/*`), HTML `<video>`/`og:video` scanning, and lazy two-phase playlist resolution working cleanly.

#### 4. Fix Accurate Error Classification & Stop Showing Raw `yt-dlp` Errors
Right now, `[Errno 30] Read-only file system` and `Cannot parse data` are BOTH showing `"Platform link unavailable"` + `"The public page returned HTTP 400"`, and raw `github.com/yt-dlp/yt-dlp/issues` text is dumped to users.
Create a dedicated `DownloadErrorMapper` that classifies errors accurately in **simple, honest English**:
- `READ_ONLY_STORAGE` / `PERMISSION_DENIED` / `NO_SPACE` → `"Storage error: Unable to save file to device storage. Please check storage permissions or free space."`
- `EXTRACTOR_OUTDATED` / `Cannot parse data` / `Unexpected response` → `"Could not read this link with the current extractor. Try updating the extractor or retry with Browser Fallback."` (plus a **"Update & Retry"** button).
- `NETWORK_TIMEOUT` / `DNS` / `CONNECTION` → `"Connection failed. Check your internet connection and retry."`
- `HTTP_403_EXPIRED` → Automatically refresh the stream link once and retry before failing.
- `LOGIN_REQUIRED` / `PRIVATE` → `"This post is private or requires sign-in."` (show this **only** when the actual error indicates auth/login/private content—never as a catch-all).
- `DRM_PROTECTED` → `"This content is DRM-protected and cannot be downloaded."`
- `REMOVED_OR_404` → `"This link is deleted or no longer available."`
- Put raw technical logs strictly inside a collapsed `"Technical details"` toggle (and strip `please report this issue on github.com/...` clutter from the primary message).

---

### PRIORITY 2: Remove ALL Chinese / Non-English Characters (100% Simple English)
- Run a project-wide search for **all CJK / Chinese / Japanese / Korean Unicode characters** (`[\u4E00-\u9FFF\u3400-\u4DBF\u3000-\u303F\uFF00-\uFFEF]`) across Kotlin/Java, XML, strings, assets, and Compose files.
- Specifically remove **`字幕`** above **`Caption Studio`** in **Zyro Downloader Studio** and replace it with a clean vector subtitle icon.
- Ensure every single label, button, tooltip, toast, error modal, placeholder, and studio tile uses **clear, simple English only**.

---

### PRIORITY 3: Simple, Premium UI Cleanup (No Regressions)
Keep Zyro Downloader's clean **emerald-teal accent** and full **Dark & Light theme** support—simplify clutter, fix layout bugs, and preserve all working screens/features:

1. **Home Screen:**
   - Simplify the top link input card into one clean, balanced, compact card:
     - Clean link icon on the left (remove the heavy boxed `↗` square inside the field), smooth horizontal scrolling / clean ellipsizing for pasted URLs so they don't clip awkwardly, and a clear `×` button.
     - Single primary pill button: **"Paste & Download"** when empty (reads clipboard cleanly), **"Download"** when a link is entered.
     - Remove the cluttered multi-line wrapping caption (`⚡ Paste a link · Choose video or audio · Downloads continue in background`). If any helper line is kept, make it a single calm, crisp line with proper contrast and no awkward word wrapping.
   - Keep `All | Video | Audio | Image` filter chips, search, and sort clean and aligned.
   - Style download queue/completed cards cleanly: square thumbnail with small platform badge, readable title + resolution/format/size/status, crisp progress bar + speed while downloading, pause/cancel/check actions.

2. **Zyro Downloader Studio Screen:**
   - Fix **top bar clipping / system inset padding** (`statusBarsPadding()` / `WindowInsets.safeDrawing`) so **`← Zyro Downloader Studio`** has proper breathing room and is never cut off by the status bar.
   - Replace ALL raw Unicode/text symbols (`♪`, `□`, `✂`, `∅`, `⇄`, `▤`, `⊕`, `♫`, and **`字幕`**) on Studio cards with consistent, crisp **Material Rounded vector icons**.
   - Keep the 2-column grid evenly spaced with uniform card heights, subtle borders, and clean typography.

3. **Settings Screen:**
   - In **Background performance**: remove redundant/wordy subtitle text (`"Do not pause when the app is minimized"`) and make the section tight and clean.
   - Replace the oversized full-width green **`"Allow unrestricted battery usage"`** button with a sleek, compact **outlined/tonal button or settings action row** (and reflect the real state: show a subtle `"Enabled"` badge when already unrestricted instead of always shouting a giant primary CTA).
   - Add a clean `"Extractor version"` row with a manual `"Update"` button so users can verify/refresh `yt-dlp` easily.

---

### PRIORITY 4: Verification & Output Requirements
Before finishing, verify and report:
1. Root cause found for each error (`[Errno 30]` Facebook Reel, Facebook `/share/p/` parse error, TikTok `vt.tiktok.com` unexpected response, YouTube misclassified sign-in error).
2. Exact list of modified files with concise explanation of each change.
3. Confirmation of zero remaining CJK characters from the project-wide regex scan.
4. Build verification (`./gradlew assembleDebug` or equivalent) succeeds with no errors.
5. Manual test checklist covering: Facebook `/share/p/` & `/share/r/`, TikTok `vt.tiktok.com`, YouTube `youtu.be` with `?si=`, direct `.mp4`/`.m3u8`, playlist link, filenames containing `|` and `·` and emojis, Dark & Light themes, Studio header inset, and Settings battery status row.
