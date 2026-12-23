# Zyro Downloader v1.6.8

## Advanced media extraction (public/allowed access only)

- **All real formats listed:** platform links now show every video quality the platform actually returns (e.g. 1080p, 4K, 8K when offered) with codec, fps and bitrate, plus the real audio-only streams. Nothing is invented — only formats the extractor returns are shown, and separate audio is merged when needed.
- **Highest-resolution image extraction:** image formats and thumbnails returned by a platform link are collected, sorted by resolution (largest first), and the best one is offered first. Images save to `Download/Zyro/Images`.
- **Playlist support:** when a playlist link is detected, the app lists every item (capped at the first 50 items for very large playlists, to protect the device). Each item has its own Formats sheet (video qualities, audio-only, images), plus bulk actions: "Download all (best video)" and "Download all (audio only)" queue every item through the normal download queue, respecting the user's simultaneous-download limit.
- **Privacy Policy guidance:** a short responsible-use note was added — users are responsible for using the app lawfully and only downloading content they own or have permission for; the developer is not responsible for misuse by users. The previously removed DRM paragraph was not restored.

DRM decryption, encryption bypass and platform-restriction bypass are not included; protected content still shows a clear message instead of downloading.

Version: 1.6.8 (versionCode 20)
