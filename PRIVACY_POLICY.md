# Zyro Downloader Privacy Policy

**Effective date:** 26 December 2026

Zyro Downloader is a direct-download utility. This policy explains what the Android application processes when you use it.

## Information you provide

- **Media links:** URLs pasted or shared into the app are sent to the linked media platform and its content-delivery services so the app can inspect and download the requested media.
- **Optional platform cookies:** If you explicitly import a Netscape-format cookies file, it is stored in the app's private internal files directory and supplied to the extractor for authenticated requests. You can clear the imported cookies from the app's cookie settings. Do not import a cookies file from a device or account you do not control.
- **Downloaded media:** Media is staged in the app's private cache before being saved to the device's selected download/media destination.

## Network requests and third parties

The app contacts the media platform named by the link, its CDN/hosting domains, and GitHub release endpoints used by the in-app update checker/downloader. Those services receive ordinary network request information such as IP address, request headers, requested URL and any cookies you chose to provide. Their own privacy policies govern their handling of that information.

The app embeds yt-dlp, curl_cffi and FFmpeg components to inspect and process media. These components do not make the app a proxy or guarantee that a platform permits a particular download.

## Storage and retention

- Imported cookies are stored in app-private storage until cleared or the app's data is removed.
- Temporary media and processing files are stored in the app cache and are cleaned up after completed or failed jobs where possible.
- Completed downloads remain in the destination you selected until you delete them.
- The app does not require you to create a Zyro account.

## Permissions

Depending on Android version and enabled features, the app may request network access, notifications for download status, foreground-service operation for ongoing downloads, storage/media access required by the Android version, and permission to hand an explicitly downloaded update APK to the Android package installer. The installer permission is used for direct distribution updates; users must confirm installation through Android.

## Security

Imported cookies are kept in app-private storage and are not intended to be shared. The app offers a local Debug Report that can be copied to the clipboard or saved as JSON under Download/Zyro/logs. It strips URL query parameters and does not collect cookies, tokens, or authorization headers. Reports are not uploaded automatically. Network traffic to third-party media platforms is subject to those platforms' security and privacy controls.

## Children

The app is not designed for children under 13 and does not knowingly collect personal information from children.

## Changes and contact

This policy may be updated when app behavior changes. For privacy questions or requests, contact the developer through the support channel listed on the Zyro Downloader project page.
