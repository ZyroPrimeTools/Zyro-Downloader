# Zyro Downloader 1.4.0

## Online Download Center
- Integrated yt-dlp Android 2.0.2 for public platform link extraction across its provider catalogue.
- Added real video quality selection and direct audio-only format selection.
- Audio-only jobs fetch audio streams directly; MP3/M4A/WAV/OPUS output is generated from the downloaded audio stream.
- Separate audio and video tasks from the same URL can be queued independently.
- Integrated extraction jobs with foreground queue, progress, pause/cancel, retry, history and MediaStore output. Platform extraction restarts from zero after pause.

## Offline Media Studio
- Added FFmpeg-backed audio extraction/conversion, local audio noise filtering and video compression.
- Added manual SRT cue editor and SRT/VTT export. Subtitle burn-in checks for the optional FFmpeg libass filter and reports clearly when it is absent.
- Existing video/audio editing and information tools remain available.

## UI and settings
- Default theme follows Android System light/dark mode; manual Dark/Light overrides remain.
- Reduced Settings control sizing and replaced the oversized Privacy Policy alert with a compact scrollable dialog.
- Updated user-facing product name to Zyro Downloader while retaining the legacy download folder.

## Known limitations
- Free yt-dlp Android has no TLS fingerprint impersonation; some major providers can still block extraction.
- No DRM/private/paywall bypass.
- 32-bit-only ABIs are unsupported by the extractor dependency.
- Automatic speech-to-text, AI stem separation and AI voice cleanup are not part of this version. Caption Studio is a manual subtitle editor/exporter; burn-in depends on FFmpeg libass availability.
- APK was not generated in the preparation environment because Gradle and Android SDK/build-tools were unavailable. The source regression tests and static checks passed.
