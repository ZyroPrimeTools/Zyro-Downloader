# Zyro Downloader v1.7.1

## Android extractor runtime proof of concept

- Upgrade the embedded Chaquopy runtime to 17.2.0 and Python 3.15.
- Add an opt-in Chaquopy ARM64 `curl-cffi` 0.17.1 packaging probe. CI has identified that the required `cffi>=2.1.1` Android wheel is currently unavailable from the configured Chaquopy Python 3.15 index, so normal APK builds keep curl-cffi disabled and use yt-dlp's default urllib backend on both ABIs until that dependency is supplied.
- Expose embedded Python, yt-dlp, curl_cffi import/version, and impersonation API diagnostics through the Android yt-dlp bridge.
- Keep the APK build workflow artifact-only; release publishing is moved to the guarded release workflow.

## Verification status

This is an implementation/proof-of-concept release candidate. CI must establish whether Chaquopy resolves and packages the ARM64 wheel. A successful Gradle build alone does not prove native linker loading, TLS verification, handler registration, impersonated requests, or provider extraction on a physical device.

Facebook Open Graph fallbacks require the public share page to expose same-platform media metadata. Instagram fallback uses the best available image/thumbnail and does not guarantee original resolution. Snapchat HTTP 403 is now classified separately, but its underlying cause remains unverified.
