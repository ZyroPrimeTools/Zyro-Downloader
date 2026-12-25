# AI Instructions — Zyro Downloader

**Audience:** Any AI agent (Manus, GitHub Copilot, ChatGPT, Claude, Cursor, etc.) asked to update, fix, or build this app. Read this file before touching code.

## 1. Project facts (do not guess, verify in repo)

- Android app with a plain **Java** application module (`:app`) plus a local Chaquopy-backed yt-dlp library module (`:ytdlp`); app package `com.zyro.downloader`.
- Root build files: `build.gradle` (AGP 8.7.3), `settings.gradle` (`rootProject.name = "Zyro Downloader"`, includes `:app` and `:ytdlp`).
- App module: `app/build.gradle` — `compileSdk 35`, `minSdk 29`, `targetSdk 34`. Verify the current `versionName` and `versionCode` directly in this file; do not rely on stale version numbers in docs.
- Native dependency: `dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.9`. yt-dlp is built from the local `:ytdlp` module, which pins `yt-dlp==2026.12.12` and `certifi==2026.11.20` on Python 3.13. Do not reintroduce the older `yt-dlp-android:2.0.2` AAR.
- ABI filters: `arm64-v8a`, `x86_64` only. Do not add other ABIs.
- Signing: release uses `signingConfigs.debug` → `signing/zyro-debug.keystore` (alias `zyrodebug`, store/key password `android`). Keep this unless the owner explicitly provides a release keystore. Never invent or commit a real release keystore/password.
- Gradle wrapper is committed (`gradlew`, `gradle/wrapper/`). JDK 17+ required.

## 2. Where things live

- UI / entry: `app/src/main/java/com/zyro/downloader/MainActivity.java` (large file — search before editing).
- Download engine: `DownloadService.java`, `MediaTools.java`, `YtDlpMediaEngine.java`.
- Bundled extractor bridge: `ytdlp/src/main/java/dev/ffmpegkit_maintained/ytdlp/` and `ytdlp/src/main/python/ytdlp_runner.py`.
- Link parsing / resolution: `LinkLogic.java`, `Analyzer.java`, `ProviderResolver.java`, `Hls.java`, `Dash.java`.
- Storage / prefs: `Db.java`, `Prefs.java`, `SafStorage.java`.
- Players: `VideoPlayerActivity.java`, `AudioPlayerActivity.java`, `AudioPlaybackService.java`.
- Shared UI helpers: `Ui.java`.
- Resources: `app/src/main/res/` (note System Light/Dark theme support — check `values` and `values-night` before changing colours).
- Tests: plain JVM Java tests under `tests/` run via `run-tests.sh`, plus Python runner-option tests under `ytdlp/tests/`.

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
10. **Release/tag gate.** Bump `versionCode` and `versionName` on every release. After a tested change is merged to `main`, `.github/workflows/build-apk.yml` builds both ABI APKs, verifies alignment/signatures and checksums, then creates the matching `v<versionName>` GitHub Release from `CHANGELOG-<versionName>.md`. The tag workflow rebuilds and reattaches assets; confirm that the Release exists and both APK assets plus `checksums.txt` are present before telling the owner it is live. Do not manually re-use an existing tag. The in-app updater (`UpdateManager`) reads `https://api.github.com/repos/ZyroPrimeTools/Zyro-Downloader/releases/latest`, so users receive the update only after a tagged release exists.

If Android SDK / JDK / Python 3.13 is unavailable in your sandbox, still push code only if the change is statically reviewed, state clearly that the APK was built by GitHub Actions instead, and give the Actions run link. Do not claim a build passed without inspecting the workflow logs and artifacts. Do not claim an APK exists if you did not build or verify it.

## 4. Build requirements

- JDK 17+, Python 3.13, Android SDK platform 35, Build Tools 35.0.0, network on first build (Maven/Gradle/Python package downloads).
- Env: `ANDROID_SDK_ROOT` or `ANDROID_HOME` pointing at the SDK.
- Local build entry points: `./build-apk.sh` (Linux/macOS/CI), `build-apk.bat` (Windows), or `./gradlew clean :app:assembleRelease` (also builds the local `:ytdlp` dependency).

## 5. Hard rules

- **Never** commit `local.properties`, `dist/*.apk`, `**/build/`, `.gradle/`, IDE files, or real keystore passwords. They are in `.gitignore`.
- **Never** change `applicationId`, ABI filters, or the signing config without asking the owner.
- Do not add paid extractor dependencies or TLS-impersonation packages without explicit owner approval. Keep the vendored `:ytdlp` module and Python 3.13 runtime reproducible.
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
