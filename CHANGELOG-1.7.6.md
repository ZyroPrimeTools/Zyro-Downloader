# Zyro Downloader v1.7.6

- Fix: downloads with separate video and audio streams no longer fail. Both are fetched and merged with FFmpegKit.
- Fix: X fallback is reachable again and skips playlist (m3u8) variants.
- Fix: escaped characters in fallback media URLs (Instagram and others).
- Fix: Threads embed fallback for shared links with a query string.
- Fix: TikTok fallback video is no longer marked as silent.
