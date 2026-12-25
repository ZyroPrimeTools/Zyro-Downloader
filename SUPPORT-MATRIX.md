# Zyro Downloader 1.6.20 support matrix

| Source / feature | 1.6.20 implementation | Guarantee / limitation |
|---|---|---|
| Direct HTTP/HTTPS files | Existing Analyzer + native download engine | Supported when public server permits direct access. |
| Public platform pages | yt-dlp Android 2.0.2 extractor | Broad provider catalogue; not every post is guaranteed. Site changes, TLS blocks, geo restrictions, rate limits and signed links can fail. |
| Video quality selection | Real format IDs returned by the extractor; separate video/audio streams merged locally when needed | Only qualities present in returned metadata are shown. |
| Audio-only selection | Selects and downloads an audio-only source format; does not fetch the video stream | Available audio tracks depend on provider/extractor metadata. Output MP3/M4A/WAV/OPUS. |
| Same URL, separate jobs | Video and Audio jobs use independent format metadata and duplicate checks | They can be queued independently. |
| Public HLS | Existing HLS parser/downloader | Unencrypted finished streams only. |
| Public DASH | Existing DASH parser/downloader | Supported static, unencrypted manifests only. |
| Private/login-only/paywalled content | Not bypassed | Unsupported unless a public, authorized source can be extracted without bypassing access controls. |
| DRM/encrypted streams | Refused | No DRM or access-control bypass. |
| Offline local media tools | FFmpegKit-based extract, convert, denoise filter, compress, caption editing and optional subtitle burn-in | Processed on-device after app/dependencies are installed. Burn-in requires the libass/subtitles filter; specific codecs depend on the bundled FFmpeg build. |
| Caption Studio | Manual SRT editor and SRT/VTT export; conditional burn-in | No automatic offline speech recognition in 1.4.0. Burn-in needs optional libass/subtitles filter and may be unavailable in LGPL Full build. |
| AI stems / vocal removal | Not included | Requires additional on-device models and device-level validation. |
| Device ABI | arm64-v8a, x86_64 | 32-bit-only ABI unsupported by selected yt-dlp AAR. |

## Platform extraction notes

The app uses yt-dlp Android 2.0.2. The upstream library documents support for 1000+ extractors but its free version does not include curl-cffi TLS fingerprint impersonation. Some providers that actively block ordinary HTTP TLS clients may still fail. The app reports extraction errors rather than marking a failed platform as supported. See `Source/README.md` and the upstream dependency notes.

## URL recognition and source-page context (1.6.20)

The URL resolver recognizes YouTube, Facebook, Instagram, TikTok, X/Twitter (including `t.co`), Threads (`threads.net` and `threads.com`), LinkedIn, Vimeo, Dailymotion (including `dai.ly`), Pinterest (including `pin.it`), Reddit, Twitch, Snapchat, Spotify, SoundCloud, and the additional providers listed in `LinkLogic.PLATFORM_HOSTS`.

Short-link redirects are bounded and now include X, Pinterest, Dailymotion, and OneDrive short domains. Redirects that change from one recognized platform to another are rejected rather than silently changing the source. Direct image CDN requests now carry the originating recognized post URL as `Referer` and its origin as `Origin`, when available.

**Support status:** host recognition and URL normalization are not proof of successful media extraction. A provider is only confirmed after metadata, actual media transfer, final file validation, and playback have passed on a real device. Public-only extraction remains subject to provider access controls, account requirements, region, rate limits, anti-bot systems and extractor updates. DRM and private/login-only content are not bypassed.
