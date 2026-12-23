# Zyro Downloader 1.6.0

## Release engineering and build reliability
- Bumped Android versionName to 1.6.0 and versionCode to 12.
- Pinned the CI build to JDK 17, Gradle 8.9, Android SDK platform 35 and Build Tools 35.0.0.
- Added explicit build preflight checks for Java, Gradle, Android SDK, build-tools and signing keystore.
- Added release APK verification using zipalign and apksigner before reporting build success.
- Updated CI artifact name and output path for v1.6.0.
- Preserved applicationId, existing database, current UI and existing download folders for upgrade compatibility.

## Existing application capabilities retained
- yt-dlp Android extractor for supported public URLs, subject to provider restrictions.
- Native direct HTTP/HTTPS downloads, queue, foreground service and current retry behavior.
- Existing HLS/DASH handling and local FFmpeg-based media tools.
- Existing native video/audio playback and SAF destination support.

## Explicit limitations — not represented as completed
- Full YouTube playlist selection/queue workflow is not implemented; current extractor requests `--no-playlist`.
- Platform extractor pause/resume is not byte-range resume; interrupted extractor jobs may restart.
- Category-specific automatic folder routing and independent per-category destinations are incomplete.
- Advanced gesture-rich player features and full playlist/music queue controls are incomplete.
- Offline speech recognition and AI stem separation are not included.
- No 100 GB or universal platform-download guarantee is made.

## Verification status for this source archive
- Pure-JVM regression suite: 75 passed, 0 failed (run on the source environment).
- ZIP integrity, manifest/resource XML parsing and Java source syntax checks should be run before release.
- An Android APK build and device-level validation are not claimed by this archive unless the CI workflow completes successfully and the resulting artifact is downloaded and tested.

## Product scope clarification
- User interface language: simple English only.
- AI features and AI model packs are intentionally excluded.
- APK size target: no fixed APK size limit; not yet measured or verified.


### Appearance consistency update
- Kept System / Dark / Light appearance choices in Settings.
- Applied the selected Android theme before player activity creation.
- Matched status/navigation bars and player surfaces to the selected palette.
- Preserved the existing green accent and screen layout.
- System mode follows the Android device appearance; explicit Dark/Light choices remain saved.
