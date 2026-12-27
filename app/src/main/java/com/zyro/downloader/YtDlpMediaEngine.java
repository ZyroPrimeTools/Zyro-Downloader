package com.zyro.downloader;

import android.content.Context;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import dev.ffmpegkit_maintained.ytdlp.YtDlp;
import dev.ffmpegkit_maintained.ytdlp.YtDlpException;
import dev.ffmpegkit_maintained.ytdlp.LogCallback;
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest;
import dev.ffmpegkit_maintained.ytdlp.YtDlpResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;

/**
 * Online platform extractor backed by yt-dlp-android.  It reports only real
 * formats returned by the extractor; it never invents qualities or sizes.
 * Audio-only jobs select an audio-only source format and never fetch a video
 * format. FFmpegKit supplies the Android DASH merge backend and local
 * remux/transcode without requiring a standalone ffmpeg executable.
 */
public final class YtDlpMediaEngine {
    private static volatile boolean initialized;
    private static final Object INIT_LOCK = new Object();
    private static final String PREFIX = "ytdlp:";
    private static final String PLATFORM_COOKIES_FILE = "platform-cookies.txt";

    // Last in-process attempt only; values are sanitized before export by DebugReport.
    public static volatile String lastAttemptUrl = "";
    public static volatile int lastFormatCount = -1;
    public static volatile String lastFormatSizes = "unknown";
    public static volatile String lastDuration = "unknown";
    public static volatile String lastHttpStatus = "unknown";
    public static volatile String lastProviderHttpStatus = "unknown";
    public static volatile String lastDownloadHttpStatus = "unknown";
    public static volatile String lastFailureReason = "unknown";
    public static volatile String lastErrorClass = "unknown";
    public static volatile String lastTraceback = "";
    public static volatile String lastPythonDiagnosticsJson = "{}";
    public static volatile String lastRequestedHandler = "curl_cffi";
    public static volatile String lastOutcome = "not captured";
    public static volatile String lastSelectedFormatDescriptorJson = "{}";
    public static volatile String lastMatchedFormatId = "unknown";
    public static volatile String lastDirectVsYtdlp = "unknown";
    public static volatile boolean lastFreshUrlResolved;
    public static volatile long lastBytesWritten;
    public static volatile String lastOutputFilename = "unknown";
    public static volatile String lastOutputExtension = "unknown";
    public static volatile String lastSaveLocation = "unknown";
    public static volatile boolean lastFileExists;
    public static volatile long lastFileSize;
    public static volatile String lastFileStatus = "unknown";
    public static volatile String lastExtractionStage = "unknown";
    public static volatile String lastMediaType = "unknown";
    public static volatile String lastActiveHandler = "unknown";
    public static volatile String lastPythonVersion = "unknown";
    public static volatile String lastYtDlpVersion = "unknown";
    public static volatile String lastCurlCffiVersion = "unknown";
    public static volatile String lastJsRuntimeStatus = "not configured";

    /** Returns a private Netscape jar assembled from encrypted WebView sessions and optional legacy cookies.txt. */
    public static File platformCookiesFile(Context context) {
        File legacy = new File(context.getFilesDir(), PLATFORM_COOKIES_FILE);
        return PlatformSessionManager.materializeCookieFile(context,
            legacy.isFile() && legacy.length() > 0 ? legacy : null);
    }

    public static boolean hasPlatformCookies(Context context) {
        File legacy = new File(context.getFilesDir(), PLATFORM_COOKIES_FILE);
        return (legacy.isFile() && legacy.length() > 0) || PlatformSessionManager.hasAnySession(context);
    }

    public static void clearPlatformCookies(Context context) {
        File file = new File(context.getFilesDir(), PLATFORM_COOKIES_FILE);
        if (file.exists()) file.delete();
        PlatformSessionManager.clear(context);
    }

    /** Startup/support probe. Returns package/runtime versions without exporting session material. */
    public static String runtimeDiagnostics(Context context) throws YtDlpException {
        ensureInitialized(context);
        String json = YtDlp.runtimeDiagnostics();
        try {
            JSONObject runtime = new JSONObject(json);
            lastPythonVersion = runtime.optString("python_version", "unknown");
            lastYtDlpVersion = runtime.optString("yt_dlp_version", "unknown");
            lastCurlCffiVersion = runtime.optString("curl_cffi_version", "unknown");
            lastRequestedHandler = runtime.optString("requested_request_handler", "curl_cffi");
            lastActiveHandler = runtime.optString("actual_request_handler",
                runtime.optString("active_request_handler", "unknown"));
            lastJsRuntimeStatus = runtime.optString("js_runtime", "unavailable")
                + " • qjs=" + runtime.optString("qjs_path", "not found")
                + " • yt-dlp-ejs " + runtime.optString("yt_dlp_ejs_version", "unknown");
        } catch (Exception ignored) { }
        return json;
    }


    private YtDlpMediaEngine() { }

    public static final class VideoOption {
        public String formatId = "";
        public String source = "yt_dlp";
        public String provider = "";
        public String qualityLabel = "";
        public String audioFormatId = "";
        public String directUrl = "";
        public String ext = "mp4";
        public String label = "";
        public String videoCodec = "";
        public String audioCodec = "";
        public boolean noWatermark;
        public boolean hd;
        public String videoExtractorProfile = "";
        public String audioExtractorProfile = "";
        public int height;
        public int width;
        public double fps;
        public double bitrate;
        public long durationSeconds;
        public long size = -1;
        public boolean combined;
    }

    public static final class AudioOption {
        public String formatId = "";
        public String source = "yt_dlp";
        public String provider = "";
        public String qualityLabel = "";
        public boolean noWatermark;
        public boolean hd;
        public String directUrl = "";
        public String ext = "";
        public String label = "";
        public String extractorProfile = "";
        public double bitrate;
        public long durationSeconds;
        public long size = -1;
        /** True when the selected source format is muxed video+audio; FFmpeg must strip video for audio-only output. */
        public boolean sourceHasVideo;
    }

    /** One image extracted from a page/post link (highest resolution first). */
    public static final class ImageOption {
        public String url = "";
        public String ext = "";
        public String formatId = "";
        public String provider = "";
        public String label = "";
        public int width;
        public int height;
        public int imageIndex;
        public long size = -1;
    }

    /** One item inside a detected playlist, with its own format choices. */
    public static final class PlaylistEntry {
        public String id = "";
        public String title = "";
        public String url = "";
        public String thumbnail = "";
        public long duration;
        public final List<VideoOption> videos = new ArrayList<>();
        public final List<AudioOption> audios = new ArrayList<>();
        public final List<ImageOption> images = new ArrayList<>();
    }

    public static final class Info {
        public boolean ok;
        public String url = "";
        public String title = "";
        public String provider = "";
        public String thumbnail = "";
        public String message = "";
        public DebugInfo debug;
        public long duration;
        public boolean isPlaylist;
        public String playlistTitle = "";
        public int playlistCount;
        public boolean isImage;
        public final List<PlaylistEntry> entries = new ArrayList<>();
        public final List<ImageOption> images = new ArrayList<>();
        public final List<VideoOption> videos = new ArrayList<>();
        public final List<AudioOption> audios = new ArrayList<>();
    }

    public interface ProgressListener {
        void onProgress(int percent, String rawLine);
        void onFuture(Future<?> future);
    }

    /** Diagnostic bundle attached to failures so the UI can show a collapsed "Debug details" box. */
    public static final class DebugInfo {
        public String inputUrl = "";
        public String resolvedUrl = "";
        public String ytDlpVersion = "";
        public String stagingDir = "";
        public String httpStatus = "";
        public String rawStderr = "";
        public String loginRedirect = "";
        public String networkState = "";
    }

    /** Thrown for extractor/download failures; carries raw stderr for the Debug details box. */
    public static final class DownloadFailure extends IOException {
        public final DebugInfo debug = new DebugInfo();
        public final String kind;
        public DownloadFailure(String message, String kind, DebugInfo debug) {
            super(message);
            this.kind = kind;
            if (debug != null) {
                this.debug.inputUrl = debug.inputUrl;
                this.debug.resolvedUrl = debug.resolvedUrl;
                this.debug.ytDlpVersion = debug.ytDlpVersion;
                this.debug.stagingDir = debug.stagingDir;
                this.debug.httpStatus = debug.httpStatus;
                this.debug.rawStderr = debug.rawStderr;
                this.debug.loginRedirect = debug.loginRedirect;
                this.debug.networkState = debug.networkState;
            }
        }
    }

    public static DebugInfo lastDebug;

    /** Guaranteed-writable staging dir: cacheDir/zyro_stage (never "/" or the process cwd). */
    public static File stagingDir(Context context) {
        File dir = new File(context.getCacheDir(), "zyro_stage");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Guaranteed-writable temp dir: cacheDir/zyro_tmp (never "/" or the process cwd). */
    public static File tempDir(Context context) {
        File dir = new File(context.getCacheDir(), "zyro_tmp");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static void verifyWritable(File dir, String what) throws IOException {
        if (dir == null || !dir.isDirectory() || !dir.canWrite()) {
            throw new IOException("Could not prepare the " + what + " folder on this device.");
        }
        if (dir.getUsableSpace() <= 0) {
            throw new IOException("Not enough free space on this device. Please free up space and try again.");
        }
    }

    /** Clear all per-attempt diagnostics so a new link cannot inherit the previous file's state. */
    private static void resetAttemptState(String url, String stage) {
        lastAttemptUrl = url == null ? "" : url;
        lastFormatCount = -1; lastFormatSizes = "unknown"; lastDuration = "unknown";
        lastHttpStatus = "unknown"; lastProviderHttpStatus = "unknown"; lastDownloadHttpStatus = "unknown";
        lastFailureReason = "unknown"; lastErrorClass = "unknown"; lastTraceback = "";
        lastPythonDiagnosticsJson = "{}"; lastOutcome = stage == null ? "started" : stage;
        lastSelectedFormatDescriptorJson = "{}"; lastMatchedFormatId = "unknown";
        lastDirectVsYtdlp = "unknown"; lastFreshUrlResolved = false; lastBytesWritten = 0;
        lastOutputFilename = "unknown"; lastOutputExtension = "unknown"; lastSaveLocation = "not_saved";
        lastFileExists = false; lastFileSize = 0; lastFileStatus = "unknown";
        lastExtractionStage = stage == null ? "unknown" : stage; lastMediaType = "unknown";
        lastActiveHandler = "unknown"; lastPythonVersion = "unknown"; lastYtDlpVersion = "unknown";
        lastCurlCffiVersion = "unknown"; lastJsRuntimeStatus = "not configured"; lastDebug = null;
    }
    public static Info inspect(Context context, String url) {
        resetAttemptState(url, "metadata_extraction_started");
        lastAttemptUrl = url == null ? "" : url;
        lastTraceback = "";
        lastPythonDiagnosticsJson = "{}";
        lastFormatCount = -1;
        lastFormatSizes = "unknown";
        lastDuration = "unknown";
        lastHttpStatus = "unknown";
        lastProviderHttpStatus = "unknown";
        lastDownloadHttpStatus = "unknown";
        lastFailureReason = "unknown";
        lastErrorClass = "unknown";
        lastOutcome = "metadata extraction started";
        lastExtractionStage = "metadata_extraction";
        Info info = new Info();
        info.url = url;
        info.provider = LinkLogic.platformName(url);
        if (info.provider == null) {
            try {
                String host = new URL(url).getHost().replaceFirst("^www\\.", "");
                info.provider = host.isEmpty() ? "Platform" : host;
            } catch (Exception ignored) { info.provider = "Platform"; }
        }
        try {
            ensureInitialized(context);
            if (UrlNormalizer.isFacebookProfileUrl(url)) {
                info.message = "This looks like a profile link, not a video or reel. Please paste a specific public video, reel, or post link.";
                info.debug = buildDebug(context, url, url, stagingDir(context).getAbsolutePath(), info.message);
                return info;
            }
            String cleanUrl = UrlNormalizer.normalizeForExtractor(url);
            if (UrlNormalizer.isFacebookLoginUrl(url) || UrlNormalizer.isFacebookLoginUrl(cleanUrl)) {
                String next = UrlNormalizer.facebookNextUrl(cleanUrl);
                if (next.isEmpty()) next = UrlNormalizer.facebookNextUrl(url);
                if (next.isEmpty() || UrlNormalizer.isFacebookLoginUrl(next)) {
                    info.message = "This platform requires sign-in to open this link.";
                    info.debug = buildDebug(context, url, cleanUrl, stagingDir(context).getAbsolutePath(), info.message);
                    info.debug.loginRedirect = "yes (Facebook login/checkpoint redirect detected)";
                    return info;
                }
                cleanUrl = UrlNormalizer.stripTracking(next);
            }
            String output = extractMetadataJson(context, cleanUrl, false);
            if (output == null || output.trim().isEmpty()) {
                info.message = "The platform returned no readable media details.";
                info.debug = buildDebug(context, url, cleanUrl, stagingDir(context).getAbsolutePath(), info.message);
                return info;
            }
            JSONObject root = lastJsonObject(output);
            if (root == null) {
                info.message = "The platform returned metadata that Zyro Downloader could not read.";
                info.debug = buildDebug(context, url, cleanUrl, stagingDir(context).getAbsolutePath(), output);
                return info;
            }
            if (root.has("entries") && root.optJSONArray("entries") != null) {
                return inspectPlaylist(context, url, cleanUrl, root, info);
            }
            info.title = root.optString("title", "").trim();
            info.thumbnail = root.optString("thumbnail", "");
            info.duration = Math.max(0, root.optLong("duration", 0));
            lastDuration = String.valueOf(info.duration);
            JSONArray rawFormats = root.optJSONArray("formats");
            lastFormatCount = rawFormats == null ? 0 : rawFormats.length();
            fillFormatsAndImages(root, info.videos, info.audios, info.images);
            StringBuilder sizeSummary = new StringBuilder();
            for (VideoOption option : info.videos) {
                if (sizeSummary.length() > 0) sizeSummary.append(", ");
                sizeSummary.append(option.label).append("=")
                    .append(option.size > 0 ? LinkLogic.formatSize(option.size) : "unknown");
            }
            lastFormatSizes = sizeSummary.length() == 0 ? "no video sizes exposed" : sizeSummary.toString();
            if (info.videos.isEmpty() && info.audios.isEmpty() && info.images.isEmpty()
                    && "Facebook".equalsIgnoreCase(LinkLogic.platformName(cleanUrl))
                    && cleanUrl.toLowerCase(Locale.US).contains("/share/r/")) {
                String directVideo = UrlNormalizer.facebookOpenGraphVideo(cleanUrl);
                if (!directVideo.isEmpty()) {
                    try {
                        JSONObject videoRoot = lastJsonObject(extractMetadataJson(context, directVideo, true));
                        if (videoRoot != null) {
                            fillFormatsAndImages(videoRoot, info.videos, info.audios, info.images);
                            if (info.title.isEmpty()) info.title = videoRoot.optString("title", "");
                        }
                    } catch (Exception ignored) {
                        // Preserve the original share-page diagnostics if the direct stream is inaccessible.
                    }
                }
            }
            if (info.videos.isEmpty() && info.audios.isEmpty() && info.images.isEmpty()) {
                addImageOnlyFallback(url, cleanUrl, root, info.images);
            }
            info.isImage = !info.images.isEmpty() && info.videos.isEmpty() && info.audios.isEmpty();
            info.ok = !info.videos.isEmpty() || !info.audios.isEmpty() || !info.images.isEmpty();
            lastOutcome = info.ok ? "metadata_success" : "no_downloadable_formats";
            if (!info.ok) {
                info.message = !info.thumbnail.isEmpty()
                    ? "The platform returned only a preview thumbnail. No downloadable video, audio, or full-size image stream was exposed for this post."
                    : "No downloadable video, audio or image stream was exposed for this link.";
                int formatCount = root.optJSONArray("formats") == null ? 0 : root.optJSONArray("formats").length();
                info.debug = buildDebug(context, url, cleanUrl, stagingDir(context).getAbsolutePath(),
                    "Extractor returned no downloadable media formats (format_count=" + formatCount
                        + ", preview_thumbnail=" + (!info.thumbnail.isEmpty()) + ").");
            }
            return info;
        } catch (Exception e) {
            lastErrorClass = e.getClass().getName();
            lastTraceback = (lastTraceback == null ? "" : lastTraceback + "\n") + android.util.Log.getStackTraceString(e);
            lastHttpStatus = httpStatusFrom(e.getMessage());
            lastOutcome = "metadata_failed";
            addImageOnlyFallback(url, UrlNormalizer.normalizeForExtractor(url), new JSONObject(), info.images);
            if (!info.images.isEmpty()) {
                info.isImage = true;
                info.ok = true;
                info.title = info.title.isEmpty() ? "Image post" : info.title;
                info.message = "Video extraction was unavailable; showing the best available post image fallback.";
                info.debug = buildDebug(context, url, UrlNormalizer.normalizeForExtractor(url),
                    stagingDir(context).getAbsolutePath(), e.getMessage());
                return info;
            }
            String state = NetworkDiagnostics.label(NetworkDiagnostics.state(context));
            DownloadErrorMapper.Mapped mapped = DownloadErrorMapper.map(e.getMessage(), state);
            info.message = mapped.userMessage;
            info.debug = buildDebug(context, url, stagingDir(context).getAbsolutePath(), e.getMessage());
            return info;
        }
    }

    /**
     * Image-only post fallback. yt-dlp may correctly report "There is no video
     * in this post" while still exposing a best-available thumbnail or an
     * Open Graph image. These are explicitly labelled as fallback images.
     */
    private static void addImageOnlyFallback(String originalUrl, String cleanUrl,
                                             JSONObject root, List<ImageOption> images) {
        String platform = LinkLogic.platformName(cleanUrl);
        String path = "";
        try { path = new java.net.URL(cleanUrl).getPath().toLowerCase(Locale.US); }
        catch (Exception ignored) { }
        boolean instagram = "Instagram".equalsIgnoreCase(platform)
            && (path.contains("/p/") || path.contains("/share/"));
        boolean facebookPhotoShare = "Facebook".equalsIgnoreCase(platform)
            && cleanUrl.toLowerCase(Locale.US).contains("/share/p/");
        if (!instagram && !facebookPhotoShare) return;

        String candidate = "";
        if (facebookPhotoShare) {
            candidate = UrlNormalizer.facebookOpenGraphImage(cleanUrl);
        }
        if (candidate.isEmpty() && instagram) {
            JSONArray thumbnails = root.optJSONArray("thumbnails");
            JSONObject best = null;
            long bestArea = -1;
            if (thumbnails != null) {
                for (int i = 0; i < thumbnails.length(); i++) {
                    JSONObject item = thumbnails.optJSONObject(i);
                    if (item == null) continue;
                    String u = item.optString("url", "");
                    if (!u.startsWith("https://")) continue;
                    long area = (long) item.optInt("width", 0) * item.optInt("height", 0);
                    if (area >= bestArea) {
                        bestArea = area;
                        best = item;
                    }
                }
            }
            if (best != null) candidate = best.optString("url", "");
        }
        if (candidate.isEmpty() && instagram) {
            candidate = root.optString("display_url", "");
        }
        if (candidate.isEmpty() && instagram) {
            candidate = UrlNormalizer.instagramOpenGraphImage(cleanUrl);
        }
        if (!candidate.startsWith("https://")) return;

        ImageOption image = new ImageOption();
        image.url = candidate;
        image.ext = extensionOfUrl(candidate);
        if (!isImageExtension(image.ext)) image.ext = "jpg";
        image.width = root.optInt("width", 0);
        image.height = root.optInt("height", 0);
        image.size = -1;
        image.label = instagram
            ? "Best available post image (fallback; original resolution not guaranteed)"
            : "Facebook post image (Open Graph fallback)";
        images.add(image);
    }


    private static final class FormatRow {
        String id, ext, videoCodec, audioCodec, note, extractorProfile, directUrl, provider;
        boolean video, audio, noWatermark;
        int height, width;
        double fps, tbr, abr;
        long durationSeconds;
        long size;
    }

    private static boolean hasCodec(String codec) {
        return codec != null && !codec.trim().isEmpty() && !"none".equalsIgnoreCase(codec)
            && !"null".equalsIgnoreCase(codec);
    }

    /** Cap for per-entry single inspects so a huge playlist cannot freeze the phone. */
    private static final int MAX_PLAYLIST_EXPAND = 50;

    private static Info inspectPlaylist(Context context, String originalUrl, String cleanUrl,
                                        JSONObject root, Info info) {
        info.isPlaylist = true;
        info.playlistTitle = root.optString("title", "").trim();
        info.title = info.playlistTitle;
        info.thumbnail = root.optString("thumbnail", "");
        info.playlistCount = root.optInt("playlist_count", 0);
        JSONArray entries = root.optJSONArray("entries");
        if (entries == null) entries = new JSONArray();
        if (info.playlistCount <= 0) info.playlistCount = entries.length();
        int expand = Math.min(entries.length(), MAX_PLAYLIST_EXPAND);
        for (int i = 0; i < expand; i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            PlaylistEntry entry = new PlaylistEntry();
            entry.id = e.optString("id", "");
            entry.title = e.optString("title", "").trim();
            entry.thumbnail = e.optString("thumbnail", "");
            entry.duration = Math.max(0, e.optLong("duration", 0));
            String entryUrl = e.optString("url", "");
            String webpageUrl = e.optString("webpage_url", "");
            entry.url = !webpageUrl.isEmpty() ? webpageUrl : entryUrl;
            // Flat entries may only carry a bare id; build a watch URL then.
            if ((entry.url == null || entry.url.trim().isEmpty()) && !entry.id.isEmpty()) {
                entry.url = "https://www.youtube.com/watch?v=" + entry.id;
            }
            if (entry.url == null || entry.url.trim().isEmpty()) continue;
            Info single = inspectSingle(context, entry.url);
            if (single != null) {
                entry.videos.addAll(single.videos);
                entry.audios.addAll(single.audios);
                entry.images.addAll(single.images);
                if (entry.title.isEmpty()) entry.title = single.title;
                if (entry.thumbnail.isEmpty()) entry.thumbnail = single.thumbnail;
                if (entry.duration <= 0) entry.duration = single.duration;
            }
            info.entries.add(entry);
        }
        info.ok = !info.entries.isEmpty();
        if (!info.ok) info.message = "This playlist did not expose any downloadable items.";
        else if (entries.length() > expand) {
            info.message = "Showing the first " + expand + " of " + entries.length()
                + " items. Very large playlists are capped to protect the device.";
        }
        return info;
    }

    /** Single-video inspect without playlist expansion (used per playlist entry). */
    private static Info inspectSingle(Context context, String url) {
        try {
            ensureInitialized(context);
            String cleanUrl = UrlNormalizer.normalizeForExtractor(url);
            String output = extractMetadataJson(context, cleanUrl, true);
            JSONObject root = lastJsonObject(output);
            if (root == null) return null;
            Info single = new Info();
            single.url = url;
            single.title = root.optString("title", "").trim();
            single.thumbnail = root.optString("thumbnail", "");
            single.duration = Math.max(0, root.optLong("duration", 0));
            fillFormatsAndImages(root, single.videos, single.audios, single.images);
            single.ok = !single.videos.isEmpty() || !single.audios.isEmpty() || !single.images.isEmpty();
            return single.ok ? single : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Builds video/audio/image choices from one extractor JSON object.
     * Only real platform-returned formats are listed; nothing is invented.
     * Images are sorted highest resolution first (best one first).
     */
    private static void fillFormatsAndImages(JSONObject root,
                                             List<VideoOption> videos,
                                             List<AudioOption> audios,
                                             List<ImageOption> images) {
        JSONArray formats = root.optJSONArray("formats");
        if (formats == null || formats.length() == 0) {
            JSONArray requestedArray = root.optJSONArray("requested_formats");
            if (requestedArray != null && requestedArray.length() > 0) {
                formats = requestedArray;
            } else {
                JSONObject requested = root.optJSONObject("requested_formats");
                if (requested != null) {
                    JSONArray one = new JSONArray();
                    one.put(requested);
                    formats = one;
                }
            }
        }
        List<FormatRow> rows = new ArrayList<>();
        List<ImageOption> foundImages = new ArrayList<>();
        if (formats != null) {
            for (int i = 0; i < formats.length(); i++) {
                JSONObject f = formats.optJSONObject(i);
                if (f == null) continue;
                String ext = f.optString("ext", "").toLowerCase(Locale.US);
                if (isImageExtension(ext)) {
                    String imgUrl = f.optString("url", "");
                    if (!imgUrl.isEmpty()) {
                        ImageOption img = new ImageOption();
                        img.url = imgUrl;
                        img.ext = ext;
                        img.formatId = f.optString("format_id", "image-" + i);
                        img.provider = root.optString("_zyro_provider", root.optString("_zyro_fallback", ""));
                        img.imageIndex = i;
                        img.width = f.optInt("width", 0);
                        img.height = f.optInt("height", 0);
                        img.size = f.optLong("filesize", f.optLong("filesize_approx", -1));
                        img.label = imageLabel(img);
                        foundImages.add(img);
                    }
                    continue;
                }
                String id = f.optString("format_id", "").trim();
                if (id.isEmpty() || "null".equals(id)) continue;
                String vc = f.optString("vcodec", "none");
                String ac = f.optString("acodec", "none");
                boolean video = hasCodec(vc);
                boolean audio = hasCodec(ac);
                if (!video && !audio) continue;
                FormatRow row = new FormatRow();
                row.id = id;
                String fallbackType = root.optString("_zyro_fallback", "");
                row.provider = root.optString("_zyro_provider", "");
                if (row.provider.isEmpty()) row.provider = fallbackType;
                row.directUrl = !fallbackType.isEmpty() ? f.optString("url", "") : "";
                row.ext = safeMediaExtension(ext, audio && !video ? "m4a" : "mp4");
                row.extractorProfile = root.optString("_zyro_extractor_profile", "");
                row.video = video;
                row.audio = audio;
                row.noWatermark = f.optBoolean("no_watermark", false);
                row.videoCodec = vc;
                row.audioCodec = ac;
                row.height = f.optInt("height", 0);
                row.width = f.optInt("width", 0);
                row.fps = f.optDouble("fps", 0);
                row.tbr = f.optDouble("tbr", 0);
                row.abr = f.optDouble("abr", 0);
                row.durationSeconds = Math.max(0, f.optLong("duration", root.optLong("duration", 0)));
                row.size = estimatedSize(f, row.durationSeconds, row.tbr > 0 ? row.tbr : row.abr);
                row.note = f.optString("format_note", "");
                rows.add(row);
            }
        }
        // root.thumbnail is preview artwork, not a downloadable image format.
        // Only explicit image entries in formats[] may become image download jobs.
        Collections.sort(foundImages, (a, b) -> {
            long pa = (long) a.width * a.height;
            long pb = (long) b.width * b.height;
            if (pb != pa) return Long.compare(pb, pa);
            return Long.compare(b.size, a.size);
        });
        images.addAll(foundImages);
        buildAudioOptionsInto(audios, rows);
        buildVideoOptionsInto(videos, rows);
    }

    private static long estimatedSize(JSONObject format, long durationSeconds, double bitrateKbps) {
        return MediaSizeEstimator.estimateBytes(
            format.optLong("filesize", -1),
            format.optLong("filesize_approx", -1),
            durationSeconds,
            bitrateKbps
        );
    }

    private static String imageLabel(ImageOption img) {
        String res = (img.width > 0 && img.height > 0) ? img.width + "x" + img.height : "Highest resolution";
        String size = img.size > 0 ? "  •  " + LinkLogic.formatSize(img.size) : "";
        return res + size + "  •  " + (img.ext == null ? "" : img.ext.toUpperCase(Locale.US));
    }

    private static boolean isImageExtension(String ext) {
        if (ext == null) return false;
        String e = ext.toLowerCase(Locale.US);
        return "jpg".equals(e) || "jpeg".equals(e) || "png".equals(e) || "gif".equals(e)
            || "webp".equals(e) || "bmp".equals(e) || "svg".equals(e) || "heic".equals(e)
            || "heif".equals(e) || "avif".equals(e) || "tiff".equals(e) || "tif".equals(e);
    }

    private static String extensionOfUrl(String url) {
        if (url == null) return "";
        String clean = url;
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int dot = clean.lastIndexOf('.');
        int slash = clean.lastIndexOf('/');
        if (dot > slash && dot >= 0 && dot < clean.length() - 1) {
            return clean.substring(dot + 1).toLowerCase(Locale.US);
        }
        return "";
    }

    private static void buildAudioOptionsInto(List<AudioOption> out, List<FormatRow> rows) {
        List<FormatRow> audioRows = new ArrayList<>();
        boolean hasDedicatedAudio = false;
        for (FormatRow row : rows) {
            if (row.audio && !row.video) {
                audioRows.add(row);
                hasDedicatedAudio = true;
            }
        }
        // Some providers expose only a muxed video+audio stream. Offer audio
        // extraction from that real format only when no dedicated audio stream exists.
        if (!hasDedicatedAudio) {
            for (FormatRow row : rows) if (row.audio && row.video) audioRows.add(row);
        }
        Collections.sort(audioRows, (a, b) -> Double.compare(score(b), score(a)));
        int count = Math.min(5, audioRows.size());
        for (int i = 0; i < count; i++) {
            FormatRow row = audioRows.get(i);
            AudioOption option = new AudioOption();
            option.formatId = row.id;
            option.source = row.directUrl.isEmpty() ? "yt_dlp" : "fallback_adapter";
            option.provider = row.provider;
            option.noWatermark = row.noWatermark;
            option.hd = row.height >= 720;
            option.qualityLabel = row.height > 0 ? row.height + "p" : row.note;
            option.directUrl = row.directUrl;
            option.ext = row.ext;
            option.bitrate = row.abr > 0 ? row.abr : row.tbr;
            option.durationSeconds = row.durationSeconds;
            option.size = row.size;
            option.sourceHasVideo = row.video;
            option.extractorProfile = row.extractorProfile;
            String rate = option.bitrate > 0 ? "  •  " + Math.round(option.bitrate) + " kbps" : "";
            option.label = (i == 0 ? "Best audio" : "Audio") + rate + "  •  " + row.ext.toUpperCase(Locale.US);
            out.add(option);
        }
    }

    private static void buildVideoOptionsInto(List<VideoOption> out, List<FormatRow> rows) {
        String bestAudioId = "";
        FormatRow bestAudio = null;
        for (FormatRow row : rows) {
            if (row.audio && !row.video && (bestAudio == null || score(row) > score(bestAudio))) bestAudio = row;
        }
        if (bestAudio != null) bestAudioId = bestAudio.id;

        Map<String, FormatRow> bestByQuality = new HashMap<>();
        for (FormatRow row : rows) {
            if (!row.video) continue;
            if (!row.audio && bestAudioId.isEmpty()) continue;
            String key = row.height > 0 ? String.valueOf(row.height) : "source-" + row.id;
            FormatRow old = bestByQuality.get(key);
            if (old == null || score(row) > score(old)) bestByQuality.put(key, row);
        }
        List<FormatRow> selected = new ArrayList<>(bestByQuality.values());
        Collections.sort(selected, (a, b) -> {
            // Prefer a verified clean source before resolution; within that tier keep highest quality first.
            int clean = Boolean.compare(b.noWatermark, a.noWatermark);
            if (clean != 0) return clean;
            int h = Integer.compare(b.height, a.height);
            return h != 0 ? h : Double.compare(score(b), score(a));
        });
        for (FormatRow row : selected) {
            VideoOption option = new VideoOption();
            option.formatId = row.id;
            option.source = row.directUrl.isEmpty() ? "yt_dlp" : "fallback_adapter";
            option.provider = row.provider;
            option.qualityLabel = row.height > 0 ? row.height + "p" : row.note;
            option.directUrl = row.directUrl;
            option.audioFormatId = row.audio ? "" : bestAudioId;
            option.videoExtractorProfile = row.extractorProfile;
            option.audioExtractorProfile = row.audio ? row.extractorProfile
                : (bestAudio == null ? "" : bestAudio.extractorProfile);
            option.ext = row.ext;
            option.videoCodec = row.videoCodec;
            option.audioCodec = row.audio ? row.audioCodec : (bestAudio == null ? "" : bestAudio.audioCodec);
            option.height = row.height;
            option.width = row.width;
            option.fps = row.fps;
            option.bitrate = row.tbr;
            option.durationSeconds = row.durationSeconds;
            long videoSize = row.size;
            long audioSize = row.audio ? 0 : (bestAudio == null ? 0 : bestAudio.size);
            // Re-estimate each DASH component independently when the extractor
            // omits filesize/filesize_approx but exposes bitrate and duration.
            if (!row.audio && videoSize <= 0 && row.durationSeconds > 0 && row.tbr > 0) {
                videoSize = MediaSizeEstimator.estimateBytes(-1, -1, row.durationSeconds, row.tbr);
            }
            if (!row.audio && bestAudio != null && audioSize <= 0
                    && row.durationSeconds > 0 && score(bestAudio) > 0) {
                audioSize = MediaSizeEstimator.estimateBytes(-1, -1, row.durationSeconds, score(bestAudio));
            }
            option.size = videoSize > 0
                ? videoSize + audioSize
                : (row.audio ? row.size : -1);
            option.combined = row.audio;
            String resolution = row.height > 0 ? row.height + "p" : "Original";
            String fps = row.fps > 0 ? "  •  " + Math.round(row.fps) + " fps" : "";
            String rate = row.tbr > 0 ? "  •  " + String.format(Locale.US, "%.1f Mbps", row.tbr / 1000.0) : "";
            String mode = row.audio ? "" : "  •  Separate audio included";
            option.label = resolution + fps + rate + mode + (row.noWatermark ? "  •  No Watermark" : "") + "  •  " + row.ext.toUpperCase(Locale.US);
            out.add(option);
        }
    }

    private static double score(FormatRow row) {
        return row.tbr > 0 ? row.tbr : row.abr;
    }

    public static String videoOutputExtension(VideoOption option) {
        if (option == null) return "mp4";
        if (option.audioFormatId == null || option.audioFormatId.isEmpty()) return safeExtension(option.ext);
        return chooseMuxExtension(option.ext, option.videoCodec, option.audioCodec);
    }

    private static String extensionOfFile(File file) {
        String name = file == null ? "" : file.getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.US) : "";
    }

    public static String videoExtra(VideoOption option) {
        JSONObject json = new JSONObject();
        try {
            json.put("mode", "video");
            json.put("formatId", option.formatId);
            JSONObject descriptor = new JSONObject();
            descriptor.put("source", option.source);
            descriptor.put("provider", option.provider);
            descriptor.put("format_id", option.formatId);
            descriptor.put("media_type", "video");
            descriptor.put("height", option.height);
            descriptor.put("width", option.width);
            descriptor.put("quality_label", option.qualityLabel);
            descriptor.put("container", option.ext);
            descriptor.put("vcodec", option.videoCodec);
            descriptor.put("acodec", option.audioCodec);
            descriptor.put("bitrate", option.bitrate);
            descriptor.put("no_watermark", option.noWatermark);
            descriptor.put("hd", option.hd);
            descriptor.put("extra_selector", option.audioFormatId.isEmpty() ? option.formatId : option.formatId + "+" + option.audioFormatId);
            json.put("selectedFormatDescriptor", descriptor);
            json.put("directUrl", option.directUrl == null ? "" : option.directUrl);
            json.put("audioId", option.audioFormatId);
            json.put("ext", option.ext);
            json.put("combined", option.combined);
            json.put("height", option.height);
            json.put("videoCodec", option.videoCodec);
            json.put("audioCodec", option.audioCodec);
            json.put("videoExtractorProfile", option.videoExtractorProfile);
            json.put("audioExtractorProfile", option.audioExtractorProfile);
        } catch (Exception ignored) { }
        return PREFIX + json;
    }

    public static String audioExtra(AudioOption option, String outputFormat) {
        JSONObject json = new JSONObject();
        try {
            json.put("mode", "audio");
            json.put("formatId", option.formatId);
            JSONObject descriptor = new JSONObject();
            descriptor.put("source", option.source);
            descriptor.put("provider", option.provider);
            descriptor.put("format_id", option.formatId);
            descriptor.put("media_type", "audio");
            descriptor.put("height", 0);
            descriptor.put("width", 0);
            descriptor.put("quality_label", option.qualityLabel);
            descriptor.put("container", option.ext);
            descriptor.put("vcodec", option.sourceHasVideo ? "present" : "none");
            descriptor.put("acodec", "present");
            descriptor.put("bitrate", option.bitrate);
            descriptor.put("no_watermark", option.noWatermark);
            descriptor.put("hd", option.hd);
            descriptor.put("extra_selector", option.formatId);
            json.put("selectedFormatDescriptor", descriptor);
            json.put("directUrl", option.directUrl == null ? "" : option.directUrl);
            json.put("output", normalizeAudioFormat(outputFormat));
            json.put("sourceExt", option.ext);
            json.put("sourceHasVideo", option.sourceHasVideo);
            json.put("extractorProfile", option.extractorProfile);
        } catch (Exception ignored) { }
        return PREFIX + json;
    }

    /** Image job persists a format descriptor so Download/Retry can refresh the URL. */
    public static String imageExtra(ImageOption option) {
        return imageExtra(option, "");
    }

    /** Persist a batch identifier so independently retryable slide rows remain grouped. */
    public static String imageExtra(ImageOption option, String batchId) {
        JSONObject json = new JSONObject();
        try {
            json.put("mode", "image");
            if (batchId != null && !batchId.isEmpty()) json.put("image_batch_id", batchId);
            JSONObject descriptor = new JSONObject();
            descriptor.put("source", option.provider.isEmpty() ? "yt_dlp" : "fallback_adapter");
            descriptor.put("provider", option.provider);
            descriptor.put("format_id", option.formatId);
            descriptor.put("media_type", "image");
            descriptor.put("image_index", option.imageIndex);
            descriptor.put("slide_index", option.imageIndex);
            descriptor.put("width", option.width);
            descriptor.put("height", option.height);
            descriptor.put("quality_label", option.width > 0 ? option.width + "x" + option.height : option.label);
            descriptor.put("container", option.ext);
            descriptor.put("extra_selector", option.formatId);
            json.put("selectedFormatDescriptor", descriptor);
            json.put("imageUrl", option.url);
            json.put("ext", option.ext);
            json.put("width", option.width);
            json.put("height", option.height);
        } catch (Exception ignored) { }
        return PREFIX + json;
    }

    public static boolean isRequest(String extra) {
        return extra != null && extra.startsWith(PREFIX);
    }

    public static File download(Context context, long itemId, String url, String filename,
                                String extra, ProgressListener listener) throws Exception {
        resetAttemptState(url, "download_started");
        ensureInitialized(context);
        JSONObject spec = parseSpec(extra);
        String mode = spec.optString("mode", "");
        if (!"video".equals(mode) && !"audio".equals(mode) && !"image".equals(mode)) throw new IOException("The platform download settings are invalid.");
        // Explicit writable staging/temp dirs: yt-dlp must never write to "/"
        // or the process working directory ([Errno 30] Read-only file system).
        File staging = stagingDir(context);
        File temp = tempDir(context);
        verifyWritable(staging, "download");
        verifyWritable(temp, "temporary");
        File root = new File(staging, "job-" + itemId);
        deleteTree(root);
        if (!root.mkdirs() && !root.isDirectory()) throw new IOException("Could not prepare the temporary download folder.");
        lastAttemptUrl = url == null ? "" : url;
        lastOutcome = "download_started";
        lastExtractionStage = "format_selected";
        lastMediaType = spec.optString("mode", "unknown");
        lastOutputFilename = "unknown"; lastOutputExtension = "unknown"; lastSaveLocation = "not_saved";
        lastFileExists = false; lastFileSize = 0; lastFileStatus = "failed";
        lastSelectedFormatDescriptorJson = "{}";
        lastMatchedFormatId = "unknown";
        lastDirectVsYtdlp = "unknown";
        lastFreshUrlResolved = false;
        lastBytesWritten = 0;
        lastHttpStatus = "unknown";
        lastProviderHttpStatus = "unknown";
        lastDownloadHttpStatus = "unknown";
        lastFailureReason = "unknown";
        lastErrorClass = "unknown";
        try {
            String safeBase = LinkLogic.sanitizeFileName(filename == null ? "zyro-download" : filename);
            int dot = safeBase.lastIndexOf('.');
            if (dot > 0) safeBase = safeBase.substring(0, dot);
            if (safeBase.isEmpty()) safeBase = "zyro-download";

            if ("image".equals(mode)) {
                JSONObject descriptor = spec.optJSONObject("selectedFormatDescriptor");
                lastSelectedFormatDescriptorJson = descriptor == null ? "{}" : descriptor.toString();
                String imageUrl = spec.optString("imageUrl", "");
                JSONObject headers = null;
                if (descriptor != null && "fallback_adapter".equals(descriptor.optString("source", ""))) {
                    JSONObject resolved = resolveFreshDirectMedia(url, descriptor);
                    imageUrl = resolved.optString("fresh_url", "");
                    headers = resolved.optJSONObject("headers");
                }
                if (imageUrl.isEmpty()) throw new IOException("FORMAT_NO_LONGER_AVAILABLE: selected image is no longer available.");
                String ext = spec.optString("ext", "").toLowerCase(Locale.US);
                if (!isImageExtension(ext)) ext = extensionOfUrl(imageUrl);
                if (!isImageExtension(ext)) ext = "jpg";
                lastOutputExtension = "." + ext;
                lastOutputFilename = safeBase + "." + ext;
                File target = new File(root, safeBase + "." + ext);
                downloadDirectImage(context, imageUrl, target, url, listener, headers);
                lastOutcome = "download_success";
                return requireOutput(target);
            }

            if ("audio".equals(mode)) {
                String id = spec.optString("formatId", "");
                String output = normalizeAudioFormat(spec.optString("output", "mp3"));
                lastOutputExtension = "." + output;
                lastOutputFilename = safeBase + "." + output;
                String extractorProfile = spec.optString("extractorProfile", "");
                JSONObject descriptor = spec.optJSONObject("selectedFormatDescriptor");
                lastSelectedFormatDescriptorJson = descriptor == null ? "{}" : descriptor.toString();
                String sourceKind = descriptor == null ? "yt_dlp" : descriptor.optString("source", "yt_dlp");
                File source;
                boolean sourceHasVideo = spec.optBoolean("sourceHasVideo", false);
                if ("fallback_adapter".equals(sourceKind)) {
                    JSONObject resolved = resolveFreshDirectMedia(url, descriptor);
                    String freshUrl = resolved.optString("fresh_url", "");
                    if (freshUrl.isEmpty()) throw new IOException(resolved.optString("message", "FORMAT_NO_LONGER_AVAILABLE"));
                    String freshExt = safeMediaExtension(resolved.optString("container", spec.optString("sourceExt", "mp4")), "mp4");
                    source = new File(root, "audio-source." + freshExt);
                    downloadDirectMedia(context, freshUrl, url, source, id, listener, resolved.optJSONObject("headers"));
                    sourceHasVideo = sourceHasVideo || resolved.optBoolean("extract_audio_from_video", false);
                } else {
                    source = fetchFormat(context, url, id, extractorProfile, root, temp, "audio", listener);
                }
                String sourceExt = spec.optString("sourceExt", "").toLowerCase(Locale.US);
                File target = new File(root, safeBase + "." + output);
                if (output.equals(sourceExt) && !sourceHasVideo) {
                    moveOrCopy(source, target); // preserve original audio without a needless generation loss
                } else {
                    transcodeAudio(source, target, output);
                    source.delete();
                }
                lastOutcome = "download_success";
                return requireOutput(target);
            }

            String videoId = spec.optString("formatId", "");
            String audioId = spec.optString("audioId", "");
            String sourceExt = safeExtension(spec.optString("ext", "mp4"));
            lastOutputExtension = "." + sourceExt;
            lastOutputFilename = safeBase + "." + sourceExt;
            JSONObject descriptor = spec.optJSONObject("selectedFormatDescriptor");
            lastSelectedFormatDescriptorJson = descriptor == null ? "{}" : descriptor.toString();
            String sourceKind = descriptor == null ? "yt_dlp" : descriptor.optString("source", "yt_dlp");
            if ("fallback_adapter".equals(sourceKind)) {
                JSONObject resolved = resolveFreshDirectMedia(url, descriptor);
                String freshUrl = resolved.optString("fresh_url", "");
                if (freshUrl.isEmpty()) throw new IOException(resolved.optString("message", "FORMAT_NO_LONGER_AVAILABLE"));
                String freshExt = safeExtension(resolved.optString("container", sourceExt));
                File target = new File(root, safeBase + "." + freshExt);
                downloadDirectMedia(context, freshUrl, url, target, videoId, listener, resolved.optJSONObject("headers"));
                lastOutcome = "download_success";
                return requireOutput(target);
            }
            String videoProfile = spec.optString("videoExtractorProfile", "");
            String audioProfile = spec.optString("audioExtractorProfile", videoProfile);
            // One yt-dlp invocation selects both DASH IDs and requests an MP4 merge.
            if (!audioId.isEmpty()) {
                String pairSelector = videoId + "+" + audioId;
                File merged;
                try {
                    merged = fetchFormat(context, url, pairSelector, videoProfile, root, temp, "video", listener);
                } catch (Exception pairFailure) {
                    boolean youtube = url.toLowerCase(Locale.US).contains("youtube.com/")
                        || url.toLowerCase(Locale.US).contains("youtu.be/");
                    if (!youtube) throw pairFailure;
                    cleanupPartFiles(root, "video");
                    String progressive = "best[protocol^=http][vcodec!=none][acodec!=none]/best[protocol^=http]";
                    merged = fetchFormat(context, url, progressive, videoProfile, root, temp,
                        "video-progressive", listener);
                }
                File target = new File(root, safeBase + ".mp4");
                try {
                    runFfmpeg("-y -i " + quote(merged.getAbsolutePath())
                        + " -map 0:v:0? -map 0:a:0? -c copy -movflags +faststart "
                        + quote(target.getAbsolutePath()),
                        "The selected DASH streams were downloaded, but FFmpeg could not remux them into MP4.");
                } catch (IOException copyFailure) {
                    if (target.exists()) target.delete();
                    runFfmpeg("-y -i " + quote(merged.getAbsolutePath())
                        + " -map 0:v:0? -map 0:a:0? -c:v libx264 -preset ultrafast -crf 23 "
                        + "-c:a aac -b:a 192k -movflags +faststart "
                        + quote(target.getAbsolutePath()),
                        "The selected DASH streams could not be converted into a playable MP4.");
                }
                merged.delete();
                lastOutcome = "download_success_ffmpeg_merged";
                return requireOutput(target);
            }
            File video = fetchFormat(context, url, videoId, videoProfile, root, temp, "video", listener);
                File audio;
                try {
                    audio = fetchFormat(context, url, audioId, audioProfile, root, temp, "audio", listener);
                } catch (Exception audioFailure) {
                    // If YouTube's audio-only DASH representation is challenge-blocked,
                    // try extracting an embedded audio track from the progressive fallback.
                    audio = new File(root, "audio-from-progressive.m4a");
                    runFfmpeg("-y -i " + quote(video.getAbsolutePath())
                        + " -vn -c:a aac -b:a 192k " + quote(audio.getAbsolutePath()),
                        "The selected audio stream failed and the video fallback contains no extractable audio track.");
                }
                File mergedTarget = new File(root, safeBase + ".mp4");
                try {
                    runFfmpeg("-y -i " + quote(video.getAbsolutePath()) + " -i " + quote(audio.getAbsolutePath())
                        + " -map 0:v:0 -map 1:a:0 -c copy -movflags +faststart "
                        + quote(mergedTarget.getAbsolutePath()),
                        "The selected video and audio streams downloaded, but FFmpeg could not merge them.");
                } catch (IOException copyFailure) {
                    // Keep the result playable as MP4 when source codecs cannot be stream-copied.
                    if (mergedTarget.exists()) mergedTarget.delete();
                    runFfmpeg("-y -i " + quote(video.getAbsolutePath()) + " -i " + quote(audio.getAbsolutePath())
                        + " -map 0:v:0 -map 1:a:0 -c:v libx264 -preset ultrafast -crf 23 "
                        + "-c:a aac -b:a 192k -movflags +faststart "
                        + quote(mergedTarget.getAbsolutePath()),
                        "The selected video and audio streams could not be converted into a playable MP4.");
                }
                video.delete();
                audio.delete();
                lastOutcome = "download_success_ffmpeg_merged";
                return requireOutput(mergedTarget);
            }
            File video = fetchFormat(context, url, videoId, videoProfile, root, temp, "video", listener);
            File target = new File(root, safeBase + "." + sourceExt);
            String actualExt = extensionOfFile(video);
            if (sourceExt.equals(actualExt)) {
                moveOrCopy(video, target);
            } else {
                runFfmpeg("-y -i " + quote(video.getAbsolutePath()) + " -c copy " + quote(target.getAbsolutePath()),
                    "The selected video container could not be remuxed.");
                video.delete();
            }
            lastOutcome = "download_success";
            return requireOutput(target);

        } catch (Exception e) {
            lastErrorClass = e.getClass().getSimpleName();
            lastTraceback = android.util.Log.getStackTraceString(e);
            if (e instanceof DownloadFailure && ((DownloadFailure) e).debug != null
                    && !((DownloadFailure) e).debug.httpStatus.isEmpty()) {
                lastHttpStatus = ((DownloadFailure) e).debug.httpStatus;
            } else {
                lastHttpStatus = httpStatusFrom(e.getMessage());
            }
            if (lastFailureReason == null || lastFailureReason.trim().isEmpty() || "unknown".equals(lastFailureReason)) {
                lastFailureReason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            lastOutcome = "download_failed";
            lastFileStatus = "failed"; lastFileExists = false;
            throw e;
        } finally {
            // Remove orphan .part/.ytdl fragments on failure and success;
            // finished files stay for DownloadService to copy to MediaStore,
            // which then calls cleanup() to delete the whole job dir.
            if ("download_failed".equals(lastOutcome)) deleteTree(root);
            else cleanupOrphans(root);
        }
    }

    private static JSONObject resolveFreshDirectMedia(String originalUrl, JSONObject descriptor) throws Exception {
        if (descriptor == null) throw new IOException("FORMAT_NO_LONGER_AVAILABLE: selected format descriptor missing.");
        String platform = LinkLogic.platformName(originalUrl);
        try {
            String json = Python.getInstance().getModule("ytdlp_runner")
                .callAttr("resolve_fresh_download", platform, originalUrl, descriptor.toString())
                .toJava(String.class);
            JSONObject result = new JSONObject(json == null ? "{}" : json);
            lastFreshUrlResolved = result.optBoolean("ok", false) && !result.optString("fresh_url", "").isEmpty();
            lastMatchedFormatId = result.optString("matched_format_id", "unknown");
            lastDirectVsYtdlp = "direct_fallback";
            lastProviderHttpStatus = result.optString("provider_http_status", "unknown");
            if (!result.optBoolean("ok", false)
                    || !"fallback_adapter".equals(result.optString("source", ""))) {
                capturePythonDiagnosticsFromBridge(null);
                String detail = result.optString("message", "The provider could not refresh the selected media URL.");
                lastFailureReason = detail;
                throw new IOException(result.optString("error", "FORMAT_NO_LONGER_AVAILABLE") + ": " + detail);
            }
            if (!"curl_cffi".equals(result.optString("actual_request_handler", ""))) {
                lastFailureReason = "Required CurlCFFIRH request handler was not selected.";
                throw new IOException(lastFailureReason);
            }
            return result;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            capturePythonDiagnosticsFromBridge(e);
            lastFailureReason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new IOException("Fresh media URL resolution failed: " + lastFailureReason, e);
        }
    }

    private static void capturePythonDiagnosticsFromBridge(Exception bridgeError) {
        try {
            PyObject runner = Python.getInstance().getModule("ytdlp_runner");
            PyObject diagnostics = runner.callAttr("last_error_diagnostics_json");
            String json = diagnostics == null ? "{}" : diagnostics.toJava(String.class);
            if (json != null && !json.trim().isEmpty()) {
                lastPythonDiagnosticsJson = json;
                JSONObject data = new JSONObject(json);
                String status = data.optString("provider_http_status", data.optString("http_status", "unknown"));
                if (!status.isEmpty() && !"unknown".equals(status)) {
                    lastProviderHttpStatus = status;
                    lastHttpStatus = status;
                    if (data.optString("download_stage", "").contains("download")) lastDownloadHttpStatus = status;
                }
                String reason = data.optString("final_failure_reason", data.optString("message", ""));
                if (!reason.isEmpty()) lastFailureReason = reason;
            }
            PyObject trace = runner.callAttr("last_error_traceback");
            String pythonTrace = trace == null ? "" : trace.toJava(String.class);
            if (pythonTrace != null && !pythonTrace.trim().isEmpty()) {
                lastTraceback = (lastTraceback == null ? "" : lastTraceback + "\\n") + pythonTrace;
            }
        } catch (Exception diagnosticsError) {
            if (bridgeError != null) lastFailureReason =
                bridgeError.getMessage() == null ? bridgeError.getClass().getSimpleName() : bridgeError.getMessage();
        }
    }

    private static void downloadDirectMedia(Context context, String directUrl, String pageUrl, File target,
                                             String selectedFormatId, ProgressListener listener) throws Exception {
        // Use the exact fallback URL selected from metadata; do not re-extract the page.
        String freshUrl = directUrl == null ? "" : directUrl.trim();
        if (freshUrl.isEmpty()) {
            throw new IOException("The selected direct media URL is missing. Analyze the post again.");
        }
        if (freshUrl.isEmpty() || !freshUrl.startsWith("https://")) {
            throw new IOException("The platform did not return a fresh secure media URL.");
        }
        if (listener != null) listener.onProgress(0, "Connecting to media CDN…");
        PyObject result = Python.getInstance().getModule("ytdlp_runner")
            .callAttr("download_direct_media", freshUrl, target.getAbsolutePath(), pageUrl,
                platformCookiesFile(context) == null ? "" : platformCookiesFile(context).getAbsolutePath());
        long bytes = result == null ? 0 : result.toJava(Long.class);
        if (bytes <= 0 || !target.isFile() || target.length() <= 0) {
            throw new IOException("The direct media endpoint returned no media bytes.");
        }
        if (listener != null) listener.onProgress(100, "Downloaded " + LinkLogic.formatSize(bytes));
    }

    private static void downloadDirectMedia(Context context, String directUrl, String pageUrl, File target,
                                             String selectedFormatId, ProgressListener listener,
                                             JSONObject requestHeaders) throws Exception {
        String headersJson = requestHeaders == null ? "{}" : requestHeaders.toString();
        if (listener != null) listener.onProgress(0, "Connecting to refreshed provider media…");
        long bytes;
        try {
            PyObject result = Python.getInstance().getModule("ytdlp_runner")
                .callAttr("download_direct_media", directUrl, target.getAbsolutePath(), pageUrl,
                    platformCookiesFile(context) == null ? "" : platformCookiesFile(context).getAbsolutePath(),
                    headersJson);
            bytes = result == null ? 0 : result.toJava(Long.class);
        } catch (Exception bridgeError) {
            capturePythonDiagnosticsFromBridge(bridgeError);
            String detail = lastFailureReason == null || "unknown".equals(lastFailureReason)
                ? bridgeError.getMessage() : lastFailureReason;
            throw new IOException("Direct media download failed: " + detail, bridgeError);
        }
        if (bytes <= 0 || !target.isFile() || target.length() <= 0) {
            throw new IOException("The refreshed direct media endpoint returned no media bytes.");
        }
        lastBytesWritten = bytes;
        lastDownloadHttpStatus = "200";
        if (listener != null) listener.onProgress(100, "Downloaded " + LinkLogic.formatSize(bytes));
    }

    private static File fetchFormat(Context context, String url, String formatId, String extractorProfile,
                                    File dir, File temp, String prefix,
                                    ProgressListener listener) throws Exception {
        if (formatId == null || formatId.trim().isEmpty()) throw new IOException("The selected media format is no longer available.");
        String cleanUrl = UrlNormalizer.normalizeForExtractor(url);
        String template = new File(dir, prefix + "-%(id)s.%(ext)s").getAbsolutePath();
        // First attempt uses the absolute ID-only template. If it still fails
        // with a filesystem error, retry once with an explicit -o template so
        // yt-dlp can never fall back to its title-based default in the
        // read-only process working directory ([Errno 30]).
        try {
            return fetchFormatOnce(context, url, cleanUrl, formatId, extractorProfile, dir, temp, prefix, template, false, listener);
        } catch (DownloadFailure failure) {
            String raw = failure.debug.rawStderr == null ? "" : failure.debug.rawStderr.toLowerCase(Locale.US);
            boolean fsError = raw.contains("errno 30") || raw.contains("read-only file system")
                || raw.contains("read only file system") || raw.contains("permission denied");
            if (fsError) {
                cleanupPartFiles(dir, prefix);
                return fetchFormatOnce(context, url, cleanUrl, formatId, extractorProfile, dir, temp, prefix, template, true, listener);
            }
            boolean youtube = cleanUrl.toLowerCase(Locale.US).contains("youtube.com/")
                || cleanUrl.toLowerCase(Locale.US).contains("youtu.be/");
            boolean challengeFailure = raw.contains("signature") || raw.contains("nsig")
                || raw.contains("javascript") || raw.contains("ejs") || raw.contains("challenge")
                || raw.contains("http error 403");
            if (youtube && challengeFailure) {
                cleanupPartFiles(dir, prefix);
                String fallbackSelector = "audio".equals(prefix)
                    ? "bestaudio[protocol^=http]/best[protocol^=http]"
                    : "best[protocol^=http][vcodec!=none][acodec!=none]/best[protocol^=http]";
                String fallbackTemplate = new File(dir, prefix + "-progressive-%(id)s.%(ext)s").getAbsolutePath();
                return fetchFormatOnce(context, url, cleanUrl, fallbackSelector, extractorProfile,
                    dir, temp, prefix + "-progressive", fallbackTemplate, true, listener);
            }
            throw failure;
        }
    }


    private static String ffmpegExecutablePath() {
        try {
            PyObject value = Python.getInstance().getModule("ytdlp_runner")
                .callAttr("ffmpeg_executable_path");
            String path = value == null ? "" : value.toString();
            File executable = path.isEmpty() ? null : new File(path);
            return executable != null && executable.isFile() && executable.canExecute() ? path : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static File fetchFormatOnce(Context context, String url, String cleanUrl, String formatId,
                                        String extractorProfile, File dir, File temp,
                                        String prefix, String template, boolean explicitOutput,
                                        ProgressListener listener) throws Exception {
        YtDlpRequest request = new YtDlpRequest(cleanUrl);
        // Safe ID-only filename during download: titles with |, middle-dot,
        // emojis or long text can never break filesystem writes.
        // The bundled Python runner only sets outtmpl when this is non-null; always set
        // it so yt-dlp never uses its title-based default template.
        request.setOutputTemplate(template);
        if (explicitOutput) request.addOption("-o", template);
        request.addOption("--restrict-filenames");
        File cookies = platformCookiesFile(context);
        if (cookies != null) request.addOption("--cookies", cookies.getAbsolutePath());
        request.addOption("--user-agent", BROWSER_UA);
        request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9");
        // Use the resolved canonical post URL, not a short/share wrapper, as
        // the media request's Referer and Origin context.
        String referer = UrlNormalizer.platformReferer(cleanUrl);
        if (!referer.isEmpty()) {
            request.addOption("--add-header", "Referer:" + referer);
            request.addOption("--add-header", "Origin:" + platformOrigin(cleanUrl));
        }
        request.addOption("--no-playlist");
        request.addOption("--newline");
        request.addOption("--retries", "0");
        request.addOption("--fragment-retries", "0");
        request.addOption("--extractor-retries", "0");
        if (cleanUrl.toLowerCase(Locale.US).contains("youtube.com/")
                || cleanUrl.toLowerCase(Locale.US).contains("youtu.be/")) {
            request.addOption("--extractor-args", "youtube:player_client=default,-android_sdkless,android_vr,web_safari,ios");
        }
        if ("X".equalsIgnoreCase(LinkLogic.platformName(cleanUrl))) {
            String twitterApi = "twitter_legacy".equals(extractorProfile)
                ? "legacy" : cookies != null ? "graphql" : "syndication";
            request.addOption("--extractor-args", "twitter:api=" + twitterApi);
        }
        request.addOption("-f", formatId);
        if (formatId.contains("+")) {
            request.addOption("--merge-output-format", "mp4");
            String ffmpegLocation = ffmpegExecutablePath();
            if (!ffmpegLocation.isEmpty()) request.addOption("--ffmpeg-location", ffmpegLocation);
        }
        YtDlpOptionPolicy.validate(request.getOptions());
        StringBuilder errorLog = new StringBuilder();
        Future<YtDlpResponse> future = YtDlp.executeDebug(request, (level, message) -> {
            if ("ERROR".equalsIgnoreCase(level) && message != null) {
                synchronized (errorLog) {
                    if (errorLog.length() < 4000) errorLog.append(message).append('\n');
                }
            }
        }, (progress, eta, line) -> {
            if (listener != null) listener.onProgress(Math.max(0, Math.min(100, Math.round(progress))), line == null ? "" : line);
        });
        if (listener != null) listener.onFuture(future);
        YtDlpResponse response;
        try {
            response = future.get();
        } catch (CancellationException e) {
            throw e;
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            capturePythonDiagnosticsFromBridge(cause instanceof Exception ? (Exception) cause : e);
            String rawDetail = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
            synchronized (errorLog) {
                if (errorLog.length() > 0) rawDetail = errorLog.toString().trim();
            }
            cleanupPartFiles(dir, prefix);
            String networkState = NetworkDiagnostics.label(NetworkDiagnostics.state(context));
            DownloadErrorMapper.Mapped mapped = DownloadErrorMapper.map(rawDetail, networkState);
            DebugInfo debug = buildDebug(context, url, cleanUrl, dir.getAbsolutePath(), rawDetail);
            lastDebug = debug;
            throw new DownloadFailure(mapped.userMessage, mapped.kind.name(), debug);
        } finally {
            if (listener != null) listener.onFuture(null);
        }
        if (response == null || !response.isSuccess()) {
            String rawDetail = response == null ? "The extractor stopped without a result."
                : response.getErrorOutput();
            synchronized (errorLog) {
                if (errorLog.length() > 0) rawDetail = errorLog.toString().trim();
            }
            cleanupPartFiles(dir, prefix);
            if (UrlNormalizer.isFacebookLoginUrl(rawDetail) || UrlNormalizer.isFacebookLoginUrl(cleanUrl)) {
                DebugInfo debug = buildDebug(context, url, cleanUrl, dir.getAbsolutePath(), rawDetail);
                debug.loginRedirect = "yes (Facebook login/checkpoint redirect detected)";
                lastDebug = debug;
                throw new DownloadFailure("This platform requires sign-in to open this link.", "LOGIN_REQUIRED", debug);
            }
            String networkState = NetworkDiagnostics.label(NetworkDiagnostics.state(context));
            DownloadErrorMapper.Mapped mapped = DownloadErrorMapper.map(rawDetail, networkState);
            DebugInfo debug = buildDebug(context, url, cleanUrl, dir.getAbsolutePath(), rawDetail);
            lastDebug = debug;
            throw new DownloadFailure(mapped.userMessage, mapped.kind.name(), debug);
        }
        File file = findOutput(dir, prefix);
        if (file == null) throw new IOException("The platform did not produce a downloadable media file.");
        return file;
    }

    private static void transcodeAudio(File source, File target, String format) throws Exception {
        String codec;
        switch (format) {
            case "mp3": codec = "-c:a libmp3lame -q:a 2"; break;
            case "wav": codec = "-c:a pcm_s16le"; break;
            case "opus": codec = "-c:a libopus -b:a 160k"; break;
            case "m4a": default: codec = "-c:a aac -b:a 192k"; break;
        }
        runFfmpeg("-y -i " + quote(source.getAbsolutePath()) + " -vn " + codec
            + " -map_metadata 0 " + quote(target.getAbsolutePath()),
            "The audio track downloaded, but the selected output format could not be created.");
    }

    /** Plain HTTP(S) download for an extracted image URL (public, as returned by the platform). */
    private static void downloadDirectImage(Context context, String imageUrl, File target,
                                            String sourcePageUrl, ProgressListener listener) throws Exception {
        downloadDirectImage(context, imageUrl, target, sourcePageUrl, listener, null);
    }

    private static void downloadDirectImage(Context context, String imageUrl, File target,
                                            String sourcePageUrl, ProgressListener listener,
                                            JSONObject requestHeaders) throws Exception {
        if (listener != null) listener.onProgress(0, "Connecting to image CDN…");
        File cookies = platformCookiesFile(context);
        PyObject result = Python.getInstance().getModule("ytdlp_runner")
            .callAttr("download_direct_media", imageUrl, target.getAbsolutePath(), sourcePageUrl,
                cookies == null ? "" : cookies.getAbsolutePath(),
                requestHeaders == null ? "{}" : requestHeaders.toString());
        long bytes = result == null ? 0 : result.toJava(Long.class);
        if (bytes <= 0 || !target.isFile() || target.length() <= 0) {
            throw new IOException("The image endpoint returned no media bytes.");
        }
        if (listener != null) listener.onProgress(100, "Downloaded " + LinkLogic.formatSize(bytes));
    }

    private static void runFfmpeg(String command, String message) throws Exception {
        FFmpegSession session = FFmpegKit.execute(command);
        if (session == null || !ReturnCode.isSuccess(session.getReturnCode())) {
            String detail = session == null ? "" : session.getOutput();
            throw new IOException(message + (detail == null || detail.trim().isEmpty() ? "" : "\n" + tail(detail, 500)));
        }
    }

    private static File requireOutput(File target) throws IOException {
        if (target == null || !target.isFile() || target.length() <= 0) throw new IOException("The selected media file was not created.");
        lastOutputFilename = target.getName();
        int dot = target.getName().lastIndexOf('.');
        lastOutputExtension = dot >= 0 ? target.getName().substring(dot).toLowerCase(Locale.US) : "unknown";
        lastBytesWritten = target.length();
        lastFileSize = target.length();
        lastFileExists = true;
        lastFileStatus = "staged";
        lastOutputExtension = extensionOfFile(target);
        lastSaveLocation = target.getAbsolutePath();
        return target;
    }

    private static File findOutput(File dir, String prefix) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File file : files) {
            String name = file.getName();
            if (file.isFile() && name.startsWith(prefix) && !name.endsWith(".part") && file.length() > 0) return file;
        }
        return null;
    }

    private static JSONObject parseSpec(String extra) throws IOException {
        if (!isRequest(extra)) throw new IOException("This is not a platform-extractor job.");
        try { return new JSONObject(extra.substring(PREFIX.length())); }
        catch (Exception e) { throw new IOException("The platform download options are damaged."); }
    }

    public static void cleanup(Context context, long itemId) {
        // Explicit writable staging dir: yt-dlp must never write to "/" or the
        // process working directory ([Errno 30] Read-only file system fix).
        File root = new File(stagingDir(context), "job-" + itemId);
        deleteTree(root);
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        try { file.delete(); } catch (Exception ignored) { }
    }

    /** Removes leftover .part/.ytdl fragments inside one job dir (keeps finished files). */
    private static void cleanupOrphans(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (f.isFile() && (n.endsWith(".part") || n.endsWith(".ytdl") || n.contains(".part-Frag"))) {
                try { f.delete(); } catch (Exception ignored) { }
            }
        }
    }

    private static DebugInfo buildDebug(Context context, String inputUrl, String resolvedUrl, String stagingPath, String raw) {
        DebugInfo d = new DebugInfo();
        d.inputUrl = inputUrl == null ? "" : inputUrl;
        d.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
        d.stagingDir = stagingPath == null ? "" : stagingPath;
        d.rawStderr = raw == null ? "" : raw.trim();
        d.networkState = NetworkDiagnostics.label(NetworkDiagnostics.state(context));
        if (UrlNormalizer.isFacebookLoginUrl(d.resolvedUrl) || UrlNormalizer.isFacebookLoginUrl(d.rawStderr)) {
            d.loginRedirect = "yes (Facebook login/checkpoint redirect detected)";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("http[ /]?([0-9]{3})")
            .matcher(d.rawStderr.toLowerCase(Locale.US));
        if (m.find()) d.httpStatus = m.group(1);
        d.ytDlpVersion = cachedVersion();
        if (d.httpStatus.isEmpty()) d.httpStatus = "N/A";
        return d;
    }

    private static DebugInfo buildDebug(Context context, String resolvedUrl, String stagingPath, String raw) {
        return buildDebug(context, resolvedUrl, resolvedUrl, stagingPath, raw);
    }

    public static String debugText(DebugInfo d) {
        if (d == null) return "";
        StringBuilder sb = new StringBuilder();
        if (!d.inputUrl.isEmpty()) sb.append("Input URL: ").append(d.inputUrl).append('\n');
        if (!d.resolvedUrl.isEmpty()) sb.append("Resolved URL: ").append(d.resolvedUrl).append('\n');
        if (!d.loginRedirect.isEmpty()) sb.append("Login redirect: ").append(d.loginRedirect).append('\n');
        if (!d.ytDlpVersion.isEmpty()) sb.append("yt-dlp version: ").append(d.ytDlpVersion).append('\n');
        if (!d.networkState.isEmpty()) sb.append("Network state: ").append(d.networkState).append('\n');
        if (!d.stagingDir.isEmpty()) sb.append("Staging dir: ").append(d.stagingDir).append('\n');
        if (!d.httpStatus.isEmpty()) sb.append("HTTP status: ").append(d.httpStatus).append('\n');
        if (!d.rawStderr.isEmpty()) {
            String raw = d.rawStderr.length() > 4000 ? d.rawStderr.substring(0, 4000) : d.rawStderr;
            sb.append("Raw error: ").append(raw);
        }
        return sb.toString().trim();
    }

    private static JSONObject lastJsonObject(String output) {
        if (output == null) return null;
        int start = output.indexOf('{');
        while (start >= 0) {
            int depth = 0;
            boolean quoted = false, escaped = false;
            for (int i = start; i < output.length(); i++) {
                char c = output.charAt(i);
                if (quoted) {
                    if (escaped) escaped = false;
                    else if (c == '\\') escaped = true;
                    else if (c == '"') quoted = false;
                } else {
                    if (c == '"') quoted = true;
                    else if (c == '{') depth++;
                    else if (c == '}' && --depth == 0) {
                        try { return new JSONObject(output.substring(start, i + 1)); }
                        catch (Exception ignored) { break; }
                    }
                }
            }
            start = output.indexOf('{', start + 1);
        }
        return null;
    }

    private static String chooseMuxExtension(String videoExt, String videoCodec, String audioCodec) {
        String v = videoCodec == null ? "" : videoCodec.toLowerCase(Locale.US);
        String a = audioCodec == null ? "" : audioCodec.toLowerCase(Locale.US);
        if ("mp4".equals(videoExt) && (v.contains("avc") || v.contains("h264") || v.contains("hev") || v.contains("av01"))
                && (a.contains("mp4a") || a.contains("aac"))) return "mp4";
        if ("webm".equals(videoExt) && (v.contains("vp8") || v.contains("vp9") || v.contains("av01"))
                && (a.contains("opus") || a.contains("vorbis"))) return "webm";
        // Codec metadata can be incomplete; prefer MP4 and transcode only if stream-copy is incompatible.
        return "mp4";
    }

    private static String safeExtension(String ext) {
        String value = safeMediaExtension(ext, "mp4");
        return ("mp4".equals(value) || "m4v".equals(value) || "webm".equals(value)) ? value : "mp4";
    }

    private static String safeMediaExtension(String ext, String fallback) {
        if (ext == null) return fallback;
        String value = ext.trim().toLowerCase(Locale.US).replaceFirst("^\\\\.", "");
        return ("mp4".equals(value) || "m4v".equals(value) || "mov".equals(value)
            || "webm".equals(value) || "mkv".equals(value) || "m4a".equals(value)
            || "mp3".equals(value) || "aac".equals(value) || "ogg".equals(value)
            || "opus".equals(value) || "wav".equals(value) || "jpg".equals(value)
            || "jpeg".equals(value) || "png".equals(value) || "webp".equals(value)
            || "gif".equals(value) || "avif".equals(value) || "heic".equals(value)) ? value : fallback;
    }

    private static String normalizeAudioFormat(String format) {
        String f = format == null ? "mp3" : format.trim().toLowerCase(Locale.US);
        return ("m4a".equals(f) || "wav".equals(f) || "opus".equals(f)) ? f : "mp3";
    }

    private static String quote(String path) {
        return "'" + path.replace("'", "'\\''") + "'";
    }



    private static String platformOrigin(String url) {
        String referer = UrlNormalizer.platformReferer(url);
        if (referer.isEmpty()) return "";
        try { return new URL(referer).getProtocol() + "://" + new URL(referer).getHost(); }
        catch (Exception ignored) { return ""; }
    }

    private static final String BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36";

    /** Best-effort removal of orphan fragment/part files for one job prefix. */
    private static void cleanupPartFiles(File dir, String prefix) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith(prefix) && (n.endsWith(".part") || n.endsWith(".ytdl")
                    || n.contains(".part-Frag"))) {
                try { f.delete(); } catch (Exception ignored) { }
            }
        }
    }

    private static volatile String cachedVersion;
    private static volatile String versionError = "";

    /**
     * Provider-aware metadata extraction. X gets one bounded legacy API fallback
     * only when the default extractor fails or exposes no real downloadable stream.
     * The selected profile is tagged into sanitized metadata and carried into the
     * subsequent format download, so IDs are never mixed across extractor modes.
     */
    private static String extractMetadataJson(Context context, String url, boolean singleVideo) {
        boolean isX = "X".equalsIgnoreCase(LinkLogic.platformName(url));
        String primary = "";
        RuntimeException primaryError = null;
        try {
            primary = extractMetadataJsonOnce(context, url, singleVideo, false);
        } catch (RuntimeException e) {
            primaryError = e;
        }
        if (!isX || (primaryError == null && hasPlayableMedia(primary))) {
            if (primaryError != null) throw primaryError;
            return primary;
        }
        try {
            String legacy = extractMetadataJsonOnce(context, url, singleVideo, true);
            if (hasPlayableMedia(legacy)) {
                JSONObject root = lastJsonObject(legacy);
                if (root != null) {
                    root.put("_zyro_extractor_profile", "twitter_legacy");
                    return root.toString();
                }
            }
        } catch (Exception ignored) {
            // Keep the primary result/error; do not hide the original failure.
        }
        if (primaryError != null) throw primaryError;
        return primary;
    }

    private static boolean hasPlayableMedia(String json) {
        JSONObject root = lastJsonObject(json);
        if (root == null) return false;
        JSONArray formats = root.optJSONArray("formats");
        if (formats == null || formats.length() == 0) {
            JSONArray requested = root.optJSONArray("requested_formats");
            if (requested != null) formats = requested;
        }
        if (formats == null) return false;
        for (int i = 0; i < formats.length(); i++) {
            JSONObject f = formats.optJSONObject(i);
            if (f == null) continue;
            String ext = f.optString("ext", "");
            if (PlayableMediaPolicy.isPlayableAudioVideo(
                    f.optString("url", ""), ext,
                    f.optString("vcodec", "none"), f.optString("acodec", "none"))) return true;
        }
        return false;
    }

    private static volatile boolean runtimeDiagnosticsLogged;

    private static String extractMetadataJsonOnce(Context context, String url, boolean singleVideo, boolean twitterLegacy) {
        Python python = Python.getInstance();
        if (!runtimeDiagnosticsLogged) {
            synchronized (YtDlpMediaEngine.class) {
                if (!runtimeDiagnosticsLogged) {
                    try {
                        String diagnostics = YtDlp.runtimeDiagnostics();
                        android.util.Log.i("ZyroYtDlpRuntime", diagnostics);
                        JSONObject runtime = new JSONObject(diagnostics);
                        lastActiveHandler = runtime.optString("actual_request_handler", runtime.optString("active_request_handler", "unknown"));
                        lastRequestedHandler = runtime.optString("requested_request_handler", "curl_cffi");
                        lastPythonVersion = runtime.optString("python_version", "unknown");
                        lastYtDlpVersion = runtime.optString("yt_dlp_version", "unknown");
                        lastCurlCffiVersion = runtime.optString("curl_cffi_version", "unknown");
                        lastJsRuntimeStatus = runtime.optString("js_runtime", "not configured") + " • yt-dlp-ejs " + runtime.optString("yt_dlp_ejs_version", "unknown");
                    } catch (Exception diagnosticError) {
                        android.util.Log.w("ZyroYtDlpRuntime",
                            "Runtime diagnostics unavailable: " + diagnosticError.getClass().getSimpleName());
                    }
                    runtimeDiagnosticsLogged = true;
                }
            }
        }
        PyObject options = python.getBuiltins().callAttr("dict");
        setPythonItem(options, "quiet", Boolean.TRUE);
        setPythonItem(options, "no_warnings", Boolean.TRUE);
        setPythonItem(options, "skip_download", Boolean.TRUE);
        setPythonItem(options, "restrictfilenames", Boolean.TRUE);
        if (singleVideo) setPythonItem(options, "noplaylist", Boolean.TRUE);
        File cookies = platformCookiesFile(context);
        if (cookies != null) setPythonItem(options, "cookiefile", cookies.getAbsolutePath());
        else setPythonItem(options, "extract_flat", "in_playlist");
        if ("X".equalsIgnoreCase(LinkLogic.platformName(url))) {
            PyObject extractorArgs = python.getBuiltins().callAttr("dict");
            PyObject twitterArgs = python.getBuiltins().callAttr("dict");
            PyObject apiValues = python.getBuiltins().callAttr("list");
            String api = twitterLegacy ? "legacy" : cookies != null ? "graphql" : "syndication";
            apiValues.callAttr("append", api);
            setPythonItem(twitterArgs, "api", apiValues);
            setPythonItem(extractorArgs, "twitter", twitterArgs);
            setPythonItem(options, "extractor_args", extractorArgs);
        }
        PyObject headers = python.getBuiltins().callAttr("dict");
        setPythonItem(headers, "User-Agent", BROWSER_UA);
        setPythonItem(headers, "Accept-Language", "en-US,en;q=0.9");
        String referer = UrlNormalizer.platformReferer(url);
        if (!referer.isEmpty()) {
            setPythonItem(headers, "Referer", referer);
            setPythonItem(headers, "Origin", platformOrigin(url));
        }
        setPythonItem(options, "http_headers", headers);

        // Route metadata through the same Python policy layer as real downloads.
        // The old direct YoutubeDL call bypassed curl_cffi impersonation on Android.
        PyObject runner = python.getModule("ytdlp_runner");
        try {
            PyObject result = runner.callAttr("extract_metadata_json", url, options);
            return result == null ? "" : result.toJava(String.class);
        } catch (Exception extractionError) {
            try {
                PyObject pythonJson = runner.callAttr("last_error_diagnostics_json");
                String diagnosticsJson = pythonJson == null ? "{}" : pythonJson.toJava(String.class);
                if (diagnosticsJson != null && !diagnosticsJson.trim().isEmpty()) {
                    lastPythonDiagnosticsJson = diagnosticsJson;
                }
                PyObject pythonTrace = runner.callAttr("last_error_traceback");
                String sanitized = pythonTrace == null ? "" : pythonTrace.toJava(String.class);
                if (sanitized != null && !sanitized.trim().isEmpty()) lastTraceback = sanitized;
            } catch (Exception ignored) { }
            throw extractionError;
        }
    }

    private static String httpStatusFrom(String message) {
        if (message == null) return "unknown";
        java.util.regex.Matcher matcher = java.util.regex.Pattern
            .compile("(?i)(?:http error|error)\\s*(?:code\\s*)?(400|401|403|404|429|500|502|503)")
            .matcher(message);
        return matcher.find() ? matcher.group(1) : "unknown";
    }

    private static void setPythonItem(PyObject dict, String key, Object value) {
        dict.callAttr("__setitem__", key, value);
    }

    /** Actual bundled version; this is local package metadata and requires no network request. */
    public static synchronized String cachedVersion() {
        String v = cachedVersion;
        if (v != null && !v.isEmpty()) return v;
        try {
            PyObject version = Python.getInstance().getModule("yt_dlp.version").get("__version__");
            v = version == null ? "" : version.toJava(String.class).trim();
            if (v.isEmpty()) throw new IllegalStateException("Bundled yt-dlp version metadata is empty.");
            cachedVersion = v;
            versionError = "";
            return v;
        } catch (Exception e) {
            versionError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return "Unavailable (version initialization failed)";
        }
    }

    /** Actual runtime yt-dlp version for the Settings "Extractor version" row. */
    public static String extractorVersion(Context context) {
        try {
            ensureInitialized(context);
            return cachedVersion();
        } catch (Exception e) {
            versionError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return "Unavailable (Python runtime initialization failed)";
        }
    }

    public static String extractorVersionError() { return versionError; }

    private static String tail(String value, int max) {
        if (value == null) return "";
        String s = value.trim();
        if (s.length() <= max) return s;
        return "…" + s.substring(s.length() - max);
    }

    private static void moveOrCopy(File from, File to) throws IOException {
        if (to.exists()) to.delete();
        if (from.renameTo(to)) return;
        try (java.io.InputStream in = new java.io.FileInputStream(from);
             java.io.OutputStream out = new java.io.FileOutputStream(to)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
        from.delete();
    }

    private static void ensureInitialized(Context context) throws YtDlpException {
        if (initialized) return;
        synchronized (INIT_LOCK) {
            if (!initialized) {
                File qjs = PlatformRuntimeAssets.installQuickJs(context.getApplicationContext());
                YtDlp.init(context.getApplicationContext());
                if (qjs != null) {
                    try {
                        Python.getInstance().getModule("ytdlp_runner")
                            .callAttr("configure_runtime_paths", qjs.getAbsolutePath());
                    } catch (Exception ignored) { }
                }
                initialized = true;
            }
        }
    }
}
