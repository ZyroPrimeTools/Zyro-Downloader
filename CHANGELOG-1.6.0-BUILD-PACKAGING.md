# v1.6.0 build packaging update

- Added pinned Gradle 8.9 bootstrap launchers for Windows and POSIX shells. The first run downloads the official Gradle distribution into the user's Gradle cache.
- Added Windows release build and JVM test scripts.
- Added Gradle properties and ignored local/compiled build artifacts.
- Rewrote the source build guide with exact Android Studio folder, SDK, JDK and build steps.
- Kept the release feature limitations explicit; packaging changes do not claim to implement the remaining playlist, extractor resume, advanced player or advanced player controls.

Verification in this preparation environment: shell syntax checks passed; selected pure-JVM suite passed (75/75). Android Gradle build and physical-device testing remain unverified because Android SDK and Gradle distribution were unavailable here.

- Product scope clarified: simple English UI, no AI features, and a 30 MB maximum APK size target (not yet verified).
