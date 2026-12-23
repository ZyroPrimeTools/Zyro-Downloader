# AI Instructions — Zyro Downloader

**Audience:** Any AI agent (Manus, GitHub Copilot, ChatGPT, Claude, Cursor, etc.) asked to update, fix, or build this app. Read this file before touching code.

## 1. Project facts (do not guess, verify in repo)

- Single-module Android app, plain **Java** (no Kotlin), package `com.zyro.downloader`.
- Root build files: `build.gradle` (AGP 8.7.3), `settings.gradle` (`rootProject.name = "Zyro Downloader"`, includes `:app`).
- App module: `app/build.gradle` — `compileSdk 35`, `minSdk 29`, `targetSdk 34`. Verify the current `versionName` and `versionCode` directly in this file; do not rely on stale version numbers in docs.
- Key native dependencies: `dev.ffmpegkit-maintained:yt-dlp-android:2.0.2` and `dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.9`. Check the Gradle file for the complete dependency list.
- ABI filters: `arm64-v8a`, `x86_64` only. Do not add other ABIs.
- Signing: release uses `signingConfigs.debug` → `signing/zyro-debug.keystore` (alias `zyrodebug`, store/key password `android`). Keep this unless the owner explicitly provides a release keystore. Never invent or commit a real release keystore/password.
- Gradle wrapper is committed (`gradlew`, `gradle/wrapper/`). JDK 17+ required.

## 2. Where things live

- UI / entry: `app/src/main/java/com/zyro/downloader/MainActivity.java` (large file — search before editing).
- Download engine: `DownloadService.java`, `MediaTools.java`, `YtDlpMediaEngine.java`.
- Link parsing / resolution: `LinkLogic.java`, `Analyzer.java`, `ProviderResolver.java`, `Hls.java`, `Dash.java`.
- Storage / prefs: `Db.java`, `Prefs.java`, `SafStorage.java`.
- Players: `VideoPlayerActivity.java`, `AudioPlayerActivity.java`, `AudioPlaybackService.java`.
- Shared UI helpers: `Ui.java`.
- Resources: `app/src/main/res/` (note System Light/Dark theme support — check `values` and `values-night` before changing colours).
- Tests: `tests/LinkLogicTest.java`, run via `run-tests.sh` / `run-tests.bat`. Tests are plain JVM Java — no emulator needed.

## 3. Standard update workflow (follow exactly)

When the owner asks to "update / fix / push" something:

1. `git pull` (or clone fresh: `gh repo clone ZyroPrimeTools/Zyro-Downloader`).
2. Make the code change. Keep it minimal and focused; do not refactor unrelated files.
3. If behaviour changes, update/add tests in `tests/` where possible.
4. Bump version in `app/build.gradle`: `versionCode` +1, `versionName` to the new `x.y.z`.
5. Add `CHANGELOG-<newVersion>.md` following the format of `CHANGELOG-1.6.0.md`, and note the change there.
6. Run tests: `./run-tests.sh`.
7. Build APK: `./build-apk.sh` (produces `dist/Zyro-Downloader-v<versionName>.apk`).
8. Verify APK exists and is non-trivial in size; report its path + SHA-256 (script prints it).
9. Commit with a clear message, e.g. `feat: ...` / `fix: ...` + version bump, then `git push`.
10. **Always push tag `v<versionName>` with every update — small or big (owner rule, 2026-12-23).** Never push code-only updates. The tag triggers GitHub Actions (`.github/workflows/build-apk.yml`), which rebuilds the APK and attaches it to a GitHub Release. The in-app updater (`UpdateManager`) reads `https://api.github.com/repos/ZyroPrimeTools/Zyro-Downloader/releases/latest`, so users only receive the update inside the app when a tagged release exists. Steps: `git tag v<versionName>` then `git push origin v<versionName>`, then wait for the Actions run to succeed and confirm the Release asset (`Zyro-Downloader-v<versionName>.apk`) is attached before telling the owner the update is live. Also attach the locally built APK if asked.

If Android SDK / JDK is unavailable in your sandbox, still commit and push the code change, state clearly that the APK was built by GitHub Actions instead, and give the Actions run link. Do not claim an APK exists if you did not build or verify it.

## 4. Build requirements

- JDK 17+, Android SDK platform 35, Build Tools 35.0.0, network on first build (Maven/Gradle downloads).
- Env: `ANDROID_SDK_ROOT` or `ANDROID_HOME` pointing at the SDK.
- Local build entry points: `./build-apk.sh` (Linux/macOS/CI), `build-apk.bat` (Windows), or `./gradlew clean :app:assembleRelease`.

## 5. Hard rules

- **Never** commit `local.properties`, `dist/*.apk`, `**/build/`, `.gradle/`, IDE files, or real keystore passwords. They are in `.gitignore`.
- **Never** change `applicationId`, ABI filters, or the signing config without asking the owner.
- **Never** add heavy new dependencies without asking — the app intentionally depends only on yt-dlp-android + ffmpeg-kit.
- Preserve System Light/Dark behaviour and the "NoAI / Functionality-First" scope in `PRODUCT-SCOPE-1.6.0.md` unless the owner asks otherwise.
- English UI strings only (this is the English edition).
- After pushing, tell the owner exactly: what changed, new version, commit hash, and where the APK is (local `dist/` path and/or GitHub Release / Actions artifact link).

## 6. Quick commands cheat sheet

```bash
./run-tests.sh
./build-apk.sh
./gradlew clean :app:assembleRelease
gh repo clone ZyroPrimeTools/Zyro-Downloader
gh release create v1.6.1 dist/Zyro-Downloader-v1.6.1.apk --title "Zyro Downloader v1.6.1" --notes-file CHANGELOG-1.6.1.md
```
