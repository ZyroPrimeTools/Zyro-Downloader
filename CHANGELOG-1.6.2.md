# Zyro Downloader v1.6.2

## Storage / download deep fix
- yt-dlp now writes only to guaranteed-writable internal dirs: `cacheDir/zyro_stage` (home) and `cacheDir/zyro_tmp` (temp), verified writable with free-space check before every download. Never `/`, never the process working directory, never raw `/storage/emulated/0/...` paths.
- Every yt-dlp call (inspect + download) passes `-P home:...`, `-P temp:...`, `--no-cache-dir`, `--restrict-filenames`.
- Downloads use a safe ID-only template (`prefix-%(id)s.%(ext)s`); the human-readable name is applied later by MediaStore with the existing sanitizer (80-char cap, illegal chars stripped).
- Orphan `.part`/`.ytdl` fragments are cleaned in a `finally` block and on failure.
- Finished files still publish to `Download/Zyro/Videos|Audio|Images` via MediaStore `IS_PENDING 1 -> copy -> 0` (unchanged).
- Errors are classified by real cause (READ_ONLY_STORAGE, NO_SPACE, EXTRACTOR_OUTDATED, NETWORK_TIMEOUT, HTTP_403_EXPIRED, LOGIN_REQUIRED, DRM_PROTECTED, REMOVED_OR_404) and stored with a collapsed "Debug details" box (resolved URL, yt-dlp version, staging dir, HTTP status, raw stderr) + Copy button. Removed the misleading "Platform link unavailable" / "does not expose a directly downloadable..." masks.
- URL normalizer (redirect resolve + tracking strip) now runs before both inspect and download.

## In-app updater (direct APK distribution)
- GitHub Releases feed for ZyroPrimeTools/Zyro-Downloader, automatic silent check on launch (max once per 6 hours), manual "Check for updates" in About.
- HTTPS download to `cacheDir/updates/zyro_update_<version>.apk` with progress + cancel, size/SHA-256/package/version verification, FileProvider installer, unknown-sources permission flow with resume.
- Release APKs must be signed with the same keystore as the installed app (project uses signing/zyro-debug.keystore).

## About / UI polish
- Exact developer credit under About: `Dev : Zahid Ali Achakzai`.
- Main Download / Paste & Download and Update now buttons get the lighter-green liquid style (dark #1E9E6B -> #28B47B, light #1B8F61 -> #24A873, white text, soft top sheen + rim, 0.98 press). All other screens unchanged.
- Zero CJK characters; Studio header inset kept.

## Versions
- App: 1.6.1 (13) -> 1.6.2 (14). Library: dev.ffmpegkit-maintained:yt-dlp-android:2.0.2 (latest on Maven; bundled yt-dlp 2026.6.9, Python 3.13). No junkfood02 migration (different API; current API verified working). JS runtime/EJS: none bundled in this AAR; YouTube player challenges surface as EXTRACTOR_OUTDATED with debug details.
