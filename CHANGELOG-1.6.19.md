# Zyro Downloader v1.6.19

## Update reliability
- Retry transient GitHub Release API gateway failures (HTTP 500/502/503/504 and I/O timeouts) with bounded backoff.
- Use the GitHub release-asset API endpoint for APK downloads, requesting binary content to avoid the browser-download redirect path.
- Validate release version metadata and require an HTTPS APK asset compatible with the device ABI.
- Update-check cooldown advances only after valid release metadata and a matching APK asset are found.

## Release integrity
- Version name: 1.6.19
- Version code: 31
- Application ID: `com.zyro.downloader`
- Separate `arm64-v8a` and `x86_64` APKs.
- Build script verifies APK alignment, signature, package/version metadata, and generates per-APK SHA-256 checksums.

## Verification status
- Automated JVM tests and release APK build are required by CI.
- Actual install/update and network-fetch testing on physical Android devices remains a separate release verification step.
