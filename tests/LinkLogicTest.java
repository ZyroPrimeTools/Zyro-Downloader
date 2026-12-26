import com.zyro.downloader.Analyzer;
import com.zyro.downloader.Dash;
import com.zyro.downloader.Hls;
import com.zyro.downloader.LinkLogic;
import com.zyro.downloader.UrlNormalizer;
import com.zyro.downloader.ProviderResolver;
import com.zyro.downloader.DownloadErrorMapper;
import com.zyro.downloader.DownloadLimitPolicy;
import com.zyro.downloader.YtDlpOptionPolicy;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Plain-JVM tests for the pure link logic. Run: bash run-tests.sh */
public class LinkLogicTest {
    static int passed = 0, failed = 0;

    static void check(String name, Object actual, Object expected) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + name + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws Exception {
        check("valid https", LinkLogic.isValidHttpUrl("https://example.com/a.mp4"), true);
        check("invalid text", LinkLogic.isValidHttpUrl("hello"), false);
        check("invalid ftp", LinkLogic.isValidHttpUrl("ftp://example.com/a.mp4"), false);
        check("clean shared text",
            LinkLogic.cleanUrl("Watch this https://example.com/a.mp4 now"),
            "https://example.com/a.mp4");
        check("extract first valid shared URL",
            LinkLogic.extractFirstHttpUrl("note http://not-a-valid host then (https://youtu.be/abc?si=x)."),
            "https://youtu.be/abc?si=x");
        check("extract URL trims prose punctuation",
            LinkLogic.extractFirstHttpUrl("Download: https://example.com/file.mp4, thanks"),
            "https://example.com/file.mp4");
        check("extract URL rejects non-http text",
            LinkLogic.extractFirstHttpUrl("ftp://example.com/file.mp4 or not a link"), "");
        check("youtube platform", LinkLogic.platformName("https://www.youtube.com/watch?v=x"), "YouTube");
        check("youtu.be platform", LinkLogic.platformName("https://youtu.be/x"), "YouTube");
        check("instagram platform", LinkLogic.platformName("https://instagram.com/reel/x"), "Instagram");
        check("x platform", LinkLogic.platformName("https://x.com/user/status/1"), "X");
        check("X short URL platform", LinkLogic.platformName("https://t.co/abc123"), "X");
        check("Threads current domain", LinkLogic.platformName("https://www.threads.com/@user/post/123"), "Threads");
        check("LinkedIn platform", LinkLogic.platformName("https://www.linkedin.com/posts/user_post-123"), "LinkedIn");
        check("Pinterest short URL platform", LinkLogic.platformName("https://pin.it/abc123"), "Pinterest");
        check("Dailymotion short URL platform", LinkLogic.platformName("https://dai.ly/abc123"), "Dailymotion");
        check("TikTok Referer retains exact post URL",
            UrlNormalizer.platformReferer("https://www.tiktok.com/@creator/video/123?lang=en#fragment"),
            "https://www.tiktok.com/@creator/video/123?lang=en");
        check("Facebook Referer retains reel URL",
            UrlNormalizer.platformReferer("https://www.facebook.com/reel/123/"),
            "https://www.facebook.com/reel/123/");
        check("LinkedIn exact post URL is retained as Referer",
            UrlNormalizer.platformReferer("https://www.linkedin.com/posts/user_post-123?x=1#frag"),
            "https://www.linkedin.com/posts/user_post-123?x=1");
        check("unknown host cannot become platform Referer",
            UrlNormalizer.platformReferer("https://evil.example/post/1"), "");
        check("Facebook redirect remains on Facebook",
            UrlNormalizer.isSamePlatformRedirect(
                "https://www.facebook.com/share/v/123/",
                "https://m.facebook.com/watch/?v=123"), true);
        check("TikTok redirect cannot probe unrelated host",
            UrlNormalizer.isSamePlatformRedirect(
                "https://vm.tiktok.com/AbCd/",
                "http://127.0.0.1:8080/admin"), false);
        check("Facebook redirect cannot cross to Instagram",
            UrlNormalizer.isSamePlatformRedirect(
                "https://www.facebook.com/share/v/123/",
                "https://www.instagram.com/reel/123/"), false);

        check("Instagram share reel URL requires canonical redirect",
            UrlNormalizer.needsRedirectResolution("https://www.instagram.com/share/reel/AbCdEf/"), true);
        check("Instagram public reel URL does not need redirect preflight",
            UrlNormalizer.needsRedirectResolution("https://www.instagram.com/reel/AbCdEf/"), false);
        check("Instagram post URL does not need redirect preflight",
            UrlNormalizer.needsRedirectResolution("https://www.instagram.com/p/AbCdEf/"), false);
        check("Facebook share video URL is recognized",
            LinkLogic.platformName("https://www.facebook.com/share/v/AbCdEf/"), "Facebook");
        check("TikTok vm short URL is recognized",
            LinkLogic.platformName("https://vm.tiktok.com/ZM123/"), "TikTok");
        check("TikTok vt short URL is recognized",
            LinkLogic.platformName("https://vt.tiktok.com/ZM123/"), "TikTok");
        check("TikTok canonical video route is media URL",
            UrlNormalizer.isTikTokMediaUrl("https://www.tiktok.com/@creator/video/12345"), true);
        check("TikTok share video route is media URL",
            UrlNormalizer.isTikTokMediaUrl("https://www.tiktok.com/share/video/12345/"), true);
        check("TikTok short vm route is recognized as media route",
            UrlNormalizer.isTikTokMediaUrl("https://vm.tiktok.com/ZM123/"), true);
        check("TikTok short vt route is recognized as media route",
            UrlNormalizer.isTikTokMediaUrl("https://vt.tiktok.com/ZM123/"), true);
        check("TikTok mobile m short route is recognized as media route",
            UrlNormalizer.isTikTokMediaUrl("https://m.tiktok.com/ZM123/"), true);
        check("TikTok t subdomain short route is recognized as media route",
            UrlNormalizer.isTikTokMediaUrl("https://t.tiktok.com/ZM123/"), true);
        check("TikTok /t/ short route is recognized as media route",
            UrlNormalizer.isTikTokMediaUrl("https://www.tiktok.com/t/ZM123/"), true);
        check("TikTok home redirect is not a media URL",
            UrlNormalizer.isTikTokMediaUrl("https://www.tiktok.com/?_r=1"), false);
        check("Snapchat platform recognized",
            LinkLogic.platformName("https://www.snapchat.com/spotlight/abc"), "Snapchat");
        check("Snapchat short links require redirect resolution",
            UrlNormalizer.needsRedirectResolution("https://shortt.snapchat.com/abc"), true);
        check("Snapchat redirect stays on Snapchat",
            UrlNormalizer.isSamePlatformRedirect(
                "https://shortt.snapchat.com/abc",
                "https://www.snapchat.com/spotlight/abc"), true);

        DownloadErrorMapper.Mapped facebookBlocked = DownloadErrorMapper.map(
            "ERROR: [facebook] 123: No video found. This post may require logging in.");
        check("Facebook hidden stream is platform blocked", facebookBlocked.kindName(), "PLATFORM_BLOCKED");
        check("Facebook hidden stream is not automatically retried", facebookBlocked.retryable, false);
        DownloadErrorMapper.Mapped instagramEmpty = DownloadErrorMapper.map(
            "ERROR: [Instagram] abc: Instagram sent an empty media response.");
        check("Instagram empty media is platform blocked", instagramEmpty.kindName(), "PLATFORM_BLOCKED");
        check("Instagram empty media is not automatically retried", instagramEmpty.retryable, false);

        check("X broadcast URL is recognized",
            LinkLogic.platformName("https://x.com/i/broadcasts/123456"), "X");
        check("X status URL is recognized",
            LinkLogic.platformName("https://twitter.com/user/status/123456"), "X");
        check("X short URLs require canonical redirect",
            UrlNormalizer.needsRedirectResolution("https://t.co/abc123"), true);
        check("Pinterest short URLs require canonical redirect",
            UrlNormalizer.needsRedirectResolution("https://pin.it/abc123"), true);
        check("Dailymotion short URLs require canonical redirect",
            UrlNormalizer.needsRedirectResolution("https://dai.ly/abc123"), true);
        check("OneDrive short URLs require canonical redirect",
            UrlNormalizer.needsRedirectResolution("https://1drv.ms/v/s!abc"), true);
        check("lookalike Facebook host is not redirect-resolved",
            UrlNormalizer.needsRedirectResolution("https://facebook.com.evil.example/video"), false);
        check("lookalike TikTok host is not redirect-resolved",
            UrlNormalizer.needsRedirectResolution("https://tiktok.com.evil.example/video"), false);
        check("direct host not platform", LinkLogic.platformName("https://example.com/a.mp4"), null);
        check("fake youtube subdomain trick",
            LinkLogic.platformName("https://youtube.com.evil.com/a.mp4"), null);
        ProviderResolver.Resolution publicPage = ProviderResolver.parse(
            "https://social.example/post/1", "ExampleSocial",
            "<html><head><title>Public clip</title>"
            + "<meta property=\"og:video\" content=\"https://cdn.example/clip.mp4?token=abc&amp;x=1\">"
            + "<meta property=\"og:image\" content=\"https://cdn.example/poster.jpg\">"
            + "</head></html>");
        check("public provider media resolved", publicPage.found(), true);
        check("provider media query preserved", publicPage.mediaUrl,
            "https://cdn.example/clip.mp4?token=abc&x=1");
        check("provider title metadata", publicPage.title, "Public clip");
        check("provider thumbnail metadata", publicPage.thumbnail, "https://cdn.example/poster.jpg");
        ProviderResolver.Resolution blockedPage = ProviderResolver.parse(
            "https://social.example/post/2", "ExampleSocial",
            "<html><meta property=\"og:video\" content=\"blob:https://social.example/id\"></html>");
        check("blob URL is not treated as downloadable", blockedPage.found(), false);
        check("ext mp4", LinkLogic.extensionOf("https://e.com/a.MP4?x=1"), "mp4");
        check("kind video", LinkLogic.kindForExtension("mkv"), LinkLogic.VIDEO);
        check("kind audio", LinkLogic.kindForExtension("flac"), LinkLogic.AUDIO);
        check("kind image", LinkLogic.kindForExtension("webp"), LinkLogic.IMAGE);
        check("kind doc", LinkLogic.kindForExtension("pdf"), LinkLogic.DOCUMENT);
        check("kind mime video", LinkLogic.kindForMime("video/mp4; codecs=x"), LinkLogic.VIDEO);
        check("kind mime html", LinkLogic.kindForMime("text/html"), LinkLogic.OTHER);
        check("filename url", LinkLogic.fileNameFromUrl("https://e.com/files/My%20Song.mp3"),
            "My Song.mp3");
        check("filename disposition",
            LinkLogic.fileNameFromDisposition("attachment; filename=\"report.pdf\""), "report.pdf");
        check("filename disposition star",
            LinkLogic.fileNameFromDisposition("attachment; filename*=UTF-8''my%20file.mp4"),
            "my file.mp4");
        check("sanitize", LinkLogic.sanitizeFileName("a/b:c*.mp4"), "a_b_c_.mp4");
        Set<String> taken = new HashSet<>();
        taken.add("song.mp3");
        taken.add("song (1).mp3");
        check("unique name", LinkLogic.uniqueName("song.mp3", taken), "song (2).mp3");
        check("unique free", LinkLogic.uniqueName("new.mp3", taken), "new.mp3");
        check("format size mb", LinkLogic.formatSize(5_242_880), "5.0 MB");
        check("format size unknown", LinkLogic.formatSize(-1), "Unknown size");
        check("format duration", LinkLogic.formatDuration(125_000), "2:05");
        check("download limit validates positive lower bound", DownloadLimitPolicy.validate(1), 1);
        check("download limit validates upper bound", DownloadLimitPolicy.validate(100), 100);
        check("legacy unlimited preference migrates to finite maximum",
            DownloadLimitPolicy.migrate(-1, -1), 100);
        check("invalid persisted zero limit migrates to safe default",
            DownloadLimitPolicy.migrate(0, -1), 2);
        boolean invalidLimitRejected = false;
        try { DownloadLimitPolicy.validate(0); }
        catch (IllegalArgumentException expected) { invalidLimitRejected = true; }
        check("zero download limit rejected", invalidLimitRejected, true);
        invalidLimitRejected = false;
        try { DownloadLimitPolicy.validate(101); }
        catch (IllegalArgumentException expected) { invalidLimitRejected = true; }
        check("over-limit download concurrency rejected", invalidLimitRejected, true);
        check("folder video", LinkLogic.folderForKind(LinkLogic.VIDEO), "Download/Zyro/Videos");
        check("folder audio", LinkLogic.folderForKind(LinkLogic.AUDIO), "Download/Zyro/Audio");

        // HLS parsing
        String master = "#EXTM3U\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",LANGUAGE=\"en\",URI=\"audio/en.m3u8\"\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS=\"avc1.4d401f,mp4a.40.2\"\n"
            + "360/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\"\n"
            + "1080/index.m3u8\n";
        Hls.Master m = Hls.parseMaster(master, "https://cdn.example.com/v/master.m3u8");
        check("hls is master", m.isMaster, true);
        check("hls variant count", m.video.size(), 2);
        check("hls best first", m.video.get(0).label, "1080p");
        check("hls best url", m.video.get(0).url, "https://cdn.example.com/v/1080/index.m3u8");
        check("hls audio count", m.audio.size(), 1);
        check("hls audio label", m.audio.get(0).label, "English (en)");

        String media = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n"
            + "#EXTINF:6.0,\nseg1.ts\n#EXTINF:5.5,\nseg2.ts\n#EXT-X-ENDLIST\n";
        Hls.MediaPlaylist mp = Hls.parseMedia(media, "https://cdn.example.com/v/1080/index.m3u8");
        check("hls segments", mp.segments.size(), 2);
        check("hls duration", Math.round(mp.durationSec * 10), 115L);
        check("hls not live", mp.live, false);
        check("hls not encrypted", mp.encrypted, false);
        check("hls segment ext", mp.segmentExt, "ts");

        String encrypted = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
            + "#EXTINF:6.0,\nseg1.ts\n#EXT-X-ENDLIST\n";
        check("hls encrypted detected",
            Hls.parseMedia(encrypted, "https://e.com/a.m3u8").encrypted, true);
        String clear = "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:6.0,\nseg1.ts\n#EXT-X-ENDLIST\n";
        check("hls method none ok",
            Hls.parseMedia(clear, "https://e.com/a.m3u8").encrypted, false);
        check("hls live detected",
            Hls.parseMedia("#EXTM3U\n#EXTINF:6.0,\nseg1.ts\n", "https://e.com/a.m3u8").live, true);
        check("hls url detect", Hls.isHlsUrl("https://e.com/a.m3u8?token=x"), true);
        check("hls url reject mp4", Hls.isHlsUrl("https://e.com/a.mp4"), false);


        // DASH parsing: SegmentTemplate with $Number%05d$, best quality first
        String mpd = "<?xml version=\"1.0\"?>"
            + "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\""
            + " mediaPresentationDuration=\"PT0H0M24.000S\">"
            + "<Period><AdaptationSet mimeType=\"video/mp4\" codecs=\"avc1.640028\">"
            + "<SegmentTemplate timescale=\"1\" duration=\"6\" startNumber=\"1\""
            + " initialization=\"init-$RepresentationID$.m4s\""
            + " media=\"seg-$RepresentationID$-$Number%05d$.m4s\"/>"
            + "<Representation id=\"v360\" bandwidth=\"800000\" width=\"640\" height=\"360\"/>"
            + "<Representation id=\"v1080\" bandwidth=\"5000000\" width=\"1920\" height=\"1080\"/>"
            + "</AdaptationSet>"
            + "<AdaptationSet mimeType=\"audio/mp4\" lang=\"en\">"
            + "<SegmentTemplate timescale=\"1\" duration=\"6\""
            + " initialization=\"init-$RepresentationID$.m4s\""
            + " media=\"seg-$RepresentationID$-$Number$.m4s\"/>"
            + "<Representation id=\"a128\" bandwidth=\"128000\" codecs=\"mp4a.40.2\"/>"
            + "</AdaptationSet></Period></MPD>";
        Dash.Manifest dm = Dash.parse(mpd, "https://cdn.example.com/movie/manifest.mpd");
        check("dash not drm", dm.drm, false);
        check("dash not dynamic", dm.dynamic, false);
        check("dash duration", Math.round(dm.durationSec), 24L);
        check("dash video count", dm.video.size(), 2);
        check("dash best first", dm.video.get(0).label, "1080p");
        check("dash segment count", dm.video.get(0).segmentUrls.size(), 4);
        check("dash init url", dm.video.get(0).initUrl,
            "https://cdn.example.com/movie/init-v1080.m4s");
        check("dash seg url padded", dm.video.get(0).segmentUrls.get(1),
            "https://cdn.example.com/movie/seg-v1080-00002.m4s");
        check("dash audio count", dm.audio.size(), 1);
        check("dash audio label", dm.audio.get(0).label, "128 kbps");
        check("dash audio ext", dm.audio.get(0).segmentExt, "m4a");
        check("dash estimated size", dm.video.get(0).estimatedSize, 15_000_000L);

        // DASH SegmentTimeline with $Time$ and r=-1
        String timeline = "<MPD type=\"static\" mediaPresentationDuration=\"PT12S\"><Period>"
            + "<AdaptationSet mimeType=\"video/mp4\">"
            + "<SegmentTemplate timescale=\"90000\" initialization=\"i.mp4\""
            + " media=\"s-$Time$.m4s\"><SegmentTimeline>"
            + "<S t=\"0\" d=\"540000\" r=\"-1\"/></SegmentTimeline></SegmentTemplate>"
            + "<Representation id=\"v1\" bandwidth=\"1000000\" width=\"1280\" height=\"720\"/>"
            + "</AdaptationSet></Period></MPD>";
        Dash.Manifest tm = Dash.parse(timeline, "https://e.com/a/m.mpd");
        check("dash timeline segments", tm.video.get(0).segmentUrls.size(), 2);
        check("dash timeline time url", tm.video.get(0).segmentUrls.get(1),
            "https://e.com/a/s-540000.m4s");

        // DASH SegmentList + BaseURL chain
        String list = "<MPD type=\"static\" mediaPresentationDuration=\"PT10S\">"
            + "<BaseURL>https://cdn.example.com/root/</BaseURL><Period>"
            + "<AdaptationSet mimeType=\"audio/mp4\"><SegmentList>"
            + "<Initialization sourceURL=\"init.m4s\"/>"
            + "<SegmentURL media=\"a1.m4s\"/><SegmentURL media=\"a2.m4s\"/>"
            + "</SegmentList>"
            + "<Representation id=\"a1\" bandwidth=\"96000\"/>"
            + "</AdaptationSet></Period></MPD>";
        Dash.Manifest lm = Dash.parse(list, "https://e.com/m.mpd");
        check("dash list segments", lm.audio.get(0).segmentUrls.size(), 2);
        check("dash list baseurl", lm.audio.get(0).segmentUrls.get(0),
            "https://cdn.example.com/root/a1.m4s");

        // DASH DRM / dynamic / multi-period detection
        String drm = mpd.replace("<Period>", "<Period><AdaptationSet mimeType=\"video/mp4\">"
            + "<ContentProtection schemeIdUri=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"/>"
            + "</AdaptationSet>");
        check("dash drm detected",
            Dash.parse(drm, "https://e.com/m.mpd").drm, true);
        check("dash dynamic detected",
            Dash.parse(mpd.replace("static", "dynamic"), "https://e.com/m.mpd").dynamic, true);
        String multi = "<MPD type=\"static\"><Period/><Period/></MPD>";
        check("dash multi-period detected",
            Dash.parse(multi, "https://e.com/m.mpd").multiPeriod, true);
        check("dash url detect", Dash.isDashUrl("https://e.com/a.mpd?token=x"), true);
        check("dash url reject", Dash.isDashUrl("https://e.com/a.mp4"), false);
        check("dash mime detect", Dash.isDashMime("application/dash+xml"), true);
        check("dash duration parse", Math.round(Dash.parseDuration("PT1H2M3.5S")), 3724L);

        String encodedReferer = Analyzer.attachReferer("Original", "https://www.facebook.com/reel/123/");
        check("queue preserves original platform Referer",
            Analyzer.refererFromExtra(encodedReferer), "https://www.facebook.com/reel/123/");
        check("non-platform queue extras have no Referer",
            Analyzer.refererFromExtra("Original"), "");

        // Canonical URL recovery from short-link landing pages.
        check("TikTok canonical URL recovered",
            UrlNormalizer.canonicalFromHtml("https://vt.tiktok.com/ZStJ2gD1t/",
                "<link rel=\"canonical\" href=\"https://www.tiktok.com/@creator/video/123?utm_source=share\">"),
            "https://www.tiktok.com/@creator/video/123");
        check("cross-platform canonical URL rejected",
            UrlNormalizer.canonicalFromHtml("https://vt.tiktok.com/ZStJ2gD1t/",
                "<meta property=\"og:url\" content=\"https://youtube.com/watch?v=123\">"), "");

        check("X t.co canonical URL accepted",
            UrlNormalizer.canonicalFromHtml("https://t.co/abc123",
                "<link rel=\"canonical\" href=\"https://x.com/user/status/123\">"),
            "https://x.com/user/status/123");

        // Extra direct-link handling
        check("ext query string", LinkLogic.extensionOf("https://e.com/dl?id=9&f=song.mp3"), "");
        check("kind m4a", LinkLogic.kindForExtension("m4a"), LinkLogic.AUDIO);
        check("filename disposition plain",
            LinkLogic.fileNameFromDisposition("attachment; filename=movie.mp4"), "movie.mp4");

        DownloadErrorMapper.Mapped route = DownloadErrorMapper.map(
            "DownloadError: [Errno 101] Network is unreachable", "INTERNET_VALIDATED");
        check("network route failure classified", route.kind, DownloadErrorMapper.Kind.NETWORK_UNREACHABLE);
        check("network route is retryable", route.retryable, true);
        check("network route message is honest", route.userMessage.contains("cannot repair the phone's network route"), true);
        check("no active network classified",
            DownloadErrorMapper.map("Connection failed", "NO_ACTIVE_NETWORK").kind,
            DownloadErrorMapper.Kind.NO_ACTIVE_NETWORK);
        check("unvalidated internet classified",
            DownloadErrorMapper.map("Connection failed", "INTERNET_UNVALIDATED").kind,
            DownloadErrorMapper.Kind.NETWORK_UNVALIDATED);
        check("DNS failure classified",
            DownloadErrorMapper.map("Temporary failure in name resolution").kind,
            DownloadErrorMapper.Kind.DNS_FAILURE);
        check("connection timeout classified",
            DownloadErrorMapper.map("socket timed out").kind,
            DownloadErrorMapper.Kind.NETWORK_TIMEOUT);
        check("HTTP server error classified",
            DownloadErrorMapper.map("HTTP Error 503: Service Unavailable").kind,
            DownloadErrorMapper.Kind.HTTP_ERROR);
        check("HTTP 5xx can retry",
            DownloadErrorMapper.map("HTTP Error 503: Service Unavailable").retryable, true);
        check("HTTP 4xx does not auto retry",
            DownloadErrorMapper.map("HTTP Error 401: Unauthorized").retryable, false);
        DownloadErrorMapper.Mapped forbidden = DownloadErrorMapper.map("ERROR: unable to download video data: HTTP Error 403: Forbidden");
        check("HTTP 403 is not mislabeled expired", forbidden.kind, DownloadErrorMapper.Kind.REQUEST_FORBIDDEN);
        check("HTTP 403 does not auto retry", forbidden.retryable, false);
        check("explicit HTTP 410 is expired",
            DownloadErrorMapper.map("HTTP Error 410: Gone").kind, DownloadErrorMapper.Kind.EXPIRED_URL);
        DownloadErrorMapper.Mapped tikTokBlocked = DownloadErrorMapper.map(
            "ERROR: [TikTok] 7714731020175559958: Video not available, status code 0");
        check("TikTok status 0 is platform-blocked",
            tikTokBlocked.kind, DownloadErrorMapper.Kind.PLATFORM_BLOCKED);
        check("TikTok status 0 is not blindly retried", tikTokBlocked.retryable, false);
        DownloadErrorMapper.Mapped instagramLimited = DownloadErrorMapper.map(
            "[Instagram] Requested content is not available, rate-limit reached or login required");
        check("Instagram rate-limit wording is recognized",
            instagramLimited.kind, DownloadErrorMapper.Kind.RATE_LIMITED);
        check("ambiguous Instagram rate-limit is not hammered",
            instagramLimited.retryable, false);
        check("bot check is not a network retry",
            DownloadErrorMapper.map("Sign in to confirm you're not a bot").retryable, false);

        YtDlpOptionPolicy.validate(Arrays.asList("-f", "18", "--no-playlist",
            "--user-agent", "Zyro", "--add-header", "Accept-Language:en-US", "--newline"));
        check("supported 2.0.2 option contract", true, true);
        boolean rejected = false;
        try { YtDlpOptionPolicy.validate(Arrays.asList("--dump-single-json")); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check("unsupported option rejected", rejected, true);
        YtDlpOptionPolicy.validate(Arrays.asList("--extractor-args", "twitter:api=legacy"));
        check("validated X legacy extractor option", true, true);


        System.out.println("Tests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
