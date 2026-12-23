# Zyro Downloader v1.6.7

## Privacy Policy cleanup

Removed the closing DRM/paywall paragraph from the in-app Privacy Policy ("Only download files you have the right to download. Zyro Downloader detects DRM-protected or paywalled content … it does not decrypt DRM or bypass paywalls. Private content is only accessible …"). Nothing was added in its place — the policy now ends with the Offline Studio paragraph. The same text was verified absent from the whole repo source and from inside the built APK. Functional DRM stream detection messages (for example "This content is DRM-protected or paywalled and cannot be downloaded.") are unchanged, as they are error messages rather than policy text.

Version: 1.6.7 (versionCode 19)
