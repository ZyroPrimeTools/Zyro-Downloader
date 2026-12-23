# Zyro Downloader 1.6.0 — product scope

## User interface
- Use simple, clear English throughout the app.
- Keep the existing Zyro green/black visual design.
- Avoid unnecessary decorative UI and technical wording in customer-facing screens.

## Explicit exclusions
- No AI features.
- No AI model packs or model downloads.
- No speech recognition or AI transcription.
- No AI vocal/instrumental separation.

## APK size
- No fixed APK size limit. Functionality, reliability, and complete platform/dependency support take priority over minimizing the APK.
- Do not remove required native components or working features solely to reduce APK size.
- Measure and report the actual release APK size after a successful build.

## Platform support policy
- A platform is supported only when its real extractor path works for the tested URL type.
- Do not claim universal support based only on a hostname catalogue.
- Private, login-gated, DRM-protected, CAPTCHA-blocked or otherwise inaccessible media must not be represented as supported.
- Record tested platforms, URL types, date, app version and result in SUPPORT-MATRIX.md.


## Appearance
- Three appearance modes: System, Dark, and Light.
- System follows the Android device's current light/dark setting.
- Dark and Light are explicit user overrides and persist until changed.
- Main screen, settings, audio player, video player, system bars, and controls use the selected palette.
- Preserve the existing Zyro green accent, spacing, card shapes, navigation, and home-screen layout; theme changes only recolor surfaces and text.
- No AI features or AI model downloads.
- APK size is not capped; preserve required functionality and dependencies.
