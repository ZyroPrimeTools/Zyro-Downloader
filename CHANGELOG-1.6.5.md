# Zyro Downloader v1.6.5

## Facebook Reel download fix ([Errno 30] Read-only file system)

Reported debug bundle for `https://www.facebook.com/share/r/1D4SeoRUxM/`:

```
Raw error: DownloadError: ERROR: unable to open for writing: [Errno 30] Read-only file system: 'Hafiz_Mobail_on_Reels_Facebook_1-[1D4SeoRUxM-1].mp4.part'
```

The failing filename is title-based (`Hafiz_Mobail_on_Reels_Facebook_1-...`), which is yt-dlp's default template — not the ID-only template (`video-%(id)s.%(ext)s` / `audio-%(id)s.%(ext)s`) that the current engine sets. That means the failed job ran without an output template, so yt-dlp wrote into the process working directory, which is read-only on Android.

Fixes in `YtDlpMediaEngine`:

- Every platform download now always sends the absolute ID-only output template (`cacheDir/zyro_stage/job-<id>/video-%(id)s.%(ext)s`), so yt-dlp can never fall back to its title-based default.
- If a filesystem error (`Errno 30` / read-only / permission denied) still occurs, the download cleans partial files and retries once with an explicit `-o` template pointing at the same writable job folder.
- The runtime yt-dlp version query now passes `--version` as an option instead of as the URL (the AAR runner treats the request URL as the video URL, so the old query always failed and showed "Unknown"). Settings and Debug details now show the real version.

Existing failed/queued items created by older builds keep their old behaviour — delete the failed Facebook item and download the link again after updating so it runs with the guaranteed template.

Version: 1.6.5 (versionCode 17)
