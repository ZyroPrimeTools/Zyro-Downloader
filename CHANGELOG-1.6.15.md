# Zyro Downloader 1.6.15

## APK size optimization
- Build separate APKs for arm64-v8a and x86_64 instead of bundling both native ABI payloads in one universal APK.
- Keep both ABIs supported; users receive the APK matching their device architecture.
- Update the in-app updater to select the matching ABI asset.
- Preserve compatibility with older releases that publish a single universal APK.

## Version
- Version name: 1.6.15
- Version code: 27
- Application ID: `com.zyro.downloader`

## Verification
- CI must build, align, and verify both APKs before release.
- Compare the resulting APK sizes against v1.6.14 before claiming a reduction.
