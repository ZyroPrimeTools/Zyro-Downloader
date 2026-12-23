# Zyro Downloader 1.3.3 — source update

- Added an Image filter to the home-screen media filters.
- Updated the link field hint to include image links.
- Expanded recognized host names across social, hosted video, education, news and cloud services.
- Kept the existing direct HTTP/HTTPS, public HLS and public DASH download pipeline unchanged.
- No claim of dedicated extraction support for YouTube, Instagram, Facebook, TikTok or Snapchat. Those pages remain best-effort through public HTML metadata only.
- JVM tests: 75 passed, 0 failed after source changes.
- APK build was not performed in this environment because the Android SDK Build Tools 34.0.0 and API 34 android.jar are not installed here.
