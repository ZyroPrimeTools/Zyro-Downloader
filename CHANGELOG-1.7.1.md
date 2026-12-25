# Zyro Downloader v1.7.1

## Android extractor runtime

- Pin the embedded Chaquopy runtime to Python 3.14.
- Make `cffi==2.1.1` and `curl-cffi==0.17.1` mandatory for ARM64 Android builds, using the Flet Android wheel index for cffi and the PyPI Android ARM64 wheel for curl-cffi.
- Publish ARM64-only for v1.7.1 because no compatible CPython 3.14 Android x86_64 curl-cffi 0.17.1 wheel is available. TikTok and Instagram Reel impersonation is mandatory and does not silently fall back to urllib when the native handler is unavailable.
- Force yt-dlp's registered curl_cffi request handler with the Chrome 152 impersonation target for TikTok and Instagram URLs on supported ARM64 builds. Runtime diagnostics report curl_cffi version, handler registration, active handler selection, and impersonation target parsing.
- Make APK verification fail the build unless the ARM64 APK contains curl_cffi, cffi, the CFFI extension, native curl libraries, the expected ELF architecture, resolved shared-library dependencies, and the curl impersonation symbol.
- Preserve Facebook share-video/image metadata fallbacks, Instagram image-only fallback, X cookie/session classification, and Snapchat 403 diagnostics.
- Keep the release version at versionCode 34 / versionName 1.7.1. Main-branch release publishing is guarded by semantic version validation, changelog presence, remote-tag checks, and the strict APK verification gate.

## Verification requirements

A successful Gradle build is not proof that native libraries load on Android. CI must inspect the packaged ARM64 ELF payload and fail closed on missing packages, wrong architecture, unresolved `DT_NEEDED` entries, or a missing `curl_easy_impersonate` symbol. Runtime and live-provider behavior must only be described as verified when the corresponding emulator/device or provider test actually passes.

This release does not include an x86_64 APK. Public provider availability, authentication, geo restrictions, and rate limits can affect live extraction tests.
