package com.zyro.downloader;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Analyzes a direct public media link with HEAD (falling back to a 1-byte
 * Range GET). Only genuinely detected facts are reported. Platform links are
 * recognized and reported as not downloadable in-app; nothing is scraped.
 */
public final class Analyzer {
    public static final class Result {
        public boolean ok = false;
        public String message = "";
        public String url = "", filename = "", kind = LinkLogic.OTHER, mime = "";
        public long size = -1;
        public boolean resumable = false;
        public boolean isHls = false;
        public boolean isDash = false;
        public String source = "";
        /** Original platform page URL, retained for CDN Referer/Origin headers. */
        public String referer = "";
        public String title = "";
        public String thumbnail = "";
        public boolean providerResolved = false;
        public double durationSec = 0;
        public java.util.List<Hls.Variant> videoVariants = new java.util.ArrayList<>();
        public java.util.List<Hls.Variant> audioVariants = new java.util.ArrayList<>();
        public java.util.List<Dash.Representation> dashVideo = new java.util.ArrayList<>();
        public java.util.List<Dash.Representation> dashAudio = new java.util.ArrayList<>();
    }

    private Analyzer() {}

    /** Appends a safely encoded source-page Referer to an existing queue extra field. */
    public static String attachReferer(String extra, String referer) {
        if (referer == null || referer.trim().isEmpty()) return extra == null ? "" : extra;
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(referer.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String base = extra == null ? "" : extra;
        return base + "|zyro-ref=" + encoded;
    }

    /** Reads the Referer suffix without disturbing existing HLS/DASH/audio metadata. */
    public static String refererFromExtra(String extra) {
        if (extra == null) return "";
        String marker = "|zyro-ref=";
        int at = extra.lastIndexOf(marker);
        if (at < 0) return "";
        try {
            byte[] data = java.util.Base64.getUrlDecoder().decode(extra.substring(at + marker.length()));
            return new String(data, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) { return ""; }
    }

    public static Result analyze(String rawUrl) {
        Result r = new Result();
        String url = LinkLogic.cleanUrl(rawUrl);
        r.url = url;
        if (!LinkLogic.isValidHttpUrl(url)) {
            r.message = "This link is not valid. Paste a full link starting with https://";
            return r;
        }
        String platform = LinkLogic.platformName(url);
        String ext = LinkLogic.extensionOf(url);
        boolean directMedia = LinkLogic.kindForExtension(ext).equals(LinkLogic.VIDEO)
            || LinkLogic.kindForExtension(ext).equals(LinkLogic.AUDIO)
            || Hls.isHlsUrl(url) || Dash.isDashUrl(url);
        if (platform != null && !directMedia) {
            ProviderResolver.Resolution resolved = ProviderResolver.resolve(url, platform);
            if (!resolved.found()) {
                r.source = platform;
                r.title = resolved.title;
                r.thumbnail = resolved.thumbnail;
                r.message = resolved.reason;
                return r;
            }
            Result media = analyzeDirect(resolved.mediaUrl, false, url);
            if (media.ok) {
                media.source = platform + " (public media link)";
                media.referer = url;
                media.title = resolved.title;
                media.thumbnail = resolved.thumbnail;
                media.providerResolved = true;
            }
            return media;
        }
        return analyzeDirect(url, true, "");
    }

    /** followPage is false for a media link taken from a page, so two pages cannot loop. */
    private static Result analyzeDirect(String url, boolean followPage, String referer) {
        Result r = new Result();
        r.url = url;
        r.source = LinkLogic.hostOf(url);
        if (Hls.isHlsUrl(url)) {
            Result stream = analyzeHls(url);
            stream.referer = referer == null ? "" : referer;
            return stream;
        }
        if (Dash.isDashUrl(url)) {
            Result stream = analyzeDash(url);
            stream.referer = referer == null ? "" : referer;
            return stream;
        }
        HttpURLConnection conn = null;
        try {
            conn = open(url, "HEAD", null, referer);
            int code = conn.getResponseCode();
            if (code == 405 || code == 403 || code == 501) {
                conn.disconnect();
                conn = open(url, "GET", "bytes=0-0", referer);
                code = conn.getResponseCode();
            }
            if (code >= 400) {
                r.message = "The server refused this link (error " + code + ").";
                return r;
            }
            String finalUrl = conn.getURL().toString();
            String mime = conn.getContentType();
            if (mime != null) {
                int semi = mime.indexOf(';');
                if (semi >= 0) mime = mime.substring(0, semi).trim();
                mime = mime.toLowerCase(java.util.Locale.US);
            }
            long size = conn.getContentLengthLong();
            String range = conn.getHeaderField("Content-Range");
            if (range != null && range.contains("/")) {
                try { size = Long.parseLong(range.substring(range.indexOf('/') + 1).trim()); }
                catch (Exception ignored) { }
            }
            String acceptRanges = conn.getHeaderField("Accept-Ranges");
            r.resumable = acceptRanges != null && acceptRanges.toLowerCase(java.util.Locale.US).contains("bytes")
                || code == 206;

            String name = LinkLogic.fileNameFromDisposition(conn.getHeaderField("Content-Disposition"));
            if (name.isEmpty()) name = LinkLogic.fileNameFromUrl(finalUrl);
            String ext = LinkLogic.extensionOf(name);
            String kindByExt = LinkLogic.kindForExtension(ext);
            String kindByMime = LinkLogic.kindForMime(mime);

            if (Hls.isHlsMime(mime)) {
                conn.disconnect();
                return analyzeHls(finalUrl);
            }
            if (Dash.isDashMime(mime)) {
                conn.disconnect();
                return analyzeDash(finalUrl);
            }
            if ("text/html".equals(mime) || "application/xhtml+xml".equals(mime)) {
                conn.disconnect();
                if (!followPage) {
                    r.message = "The media link on that page leads to another web page, not a file.";
                    return r;
                }
                String provider = LinkLogic.platformName(finalUrl);
                if (provider == null || provider.equals("This platform")) provider = LinkLogic.hostOf(finalUrl);
                ProviderResolver.Resolution resolved = ProviderResolver.resolve(finalUrl, provider);
                if (resolved.found()) {
                    Result media = analyzeDirect(resolved.mediaUrl, false, finalUrl);
                    if (media.ok) {
                        media.source = provider + " (public media link)";
                        media.referer = finalUrl;
                        media.title = resolved.title;
                        media.thumbnail = resolved.thumbnail;
                        media.providerResolved = true;
                    }
                    return media;
                }
                r.source = provider;
                r.title = resolved.title;
                r.thumbnail = resolved.thumbnail;
                r.message = resolved.reason;
                return r;
            }
            r.kind = kindByMime != LinkLogic.OTHER ? kindByMime : kindByExt;
            r.mime = (mime != null && !mime.isEmpty() && !"application/octet-stream".equals(mime))
                ? mime : LinkLogic.mimeForExtension(ext);
            if (name.isEmpty() || LinkLogic.extensionOf(name).isEmpty()) {
                String e = LinkLogic.extensionForMime(r.mime);
                String base = name.isEmpty() ? "zyro-file" : name;
                name = e.isEmpty() ? base : base + "." + e;
            }
            r.filename = LinkLogic.sanitizeFileName(name);
            r.size = size;
            r.url = finalUrl;
            r.referer = referer == null ? "" : referer;
            r.ok = true;
            return r;
        } catch (java.net.UnknownHostException e) {
            r.message = "No connection to this site. Check your internet and try again.";
            return r;
        } catch (java.net.SocketTimeoutException e) {
            r.message = "This link took too long to answer. Try again.";
            return r;
        } catch (Exception e) {
            r.message = "This link could not be checked. Try again.";
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Public unencrypted HLS: real variant quality choices, highest first. */
    public static Result analyzeHls(String url) {
        Result r = new Result();
        r.url = url;
        r.source = LinkLogic.hostOf(url);
        r.isHls = true;
        try {
            String text = Hls.fetchText(url);
            if (!text.contains("#EXTM3U")) {
                r.message = "This link is not supported yet.\n\nIt is not a valid stream playlist.";
                return r;
            }
            Hls.Master master = Hls.parseMaster(text, url);
            String base = LinkLogic.fileNameFromUrl(url);
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            if (base.isEmpty()) base = "zyro-stream";
            r.filename = base;
            r.kind = LinkLogic.VIDEO;
            r.mime = "application/vnd.apple.mpegurl";
            r.resumable = true;
            if (!master.isMaster) {
                Hls.Variant v = new Hls.Variant();
                v.url = url;
                v.label = "Original";
                Hls.enrich(v);
                if (v.encrypted) {
                    r.message = "This stream is encrypted. Zyro Downloader cannot download encrypted or DRM streams.";
                    return r;
                }
                if (v.live) {
                    r.message = "This is a live stream. Zyro Downloader downloads finished videos and audio, not live streams.";
                    return r;
                }
                r.videoVariants.add(v);
            } else {
                int checked = 0;
                for (Hls.Variant v : master.video) {
                    if (checked++ < 12) Hls.enrich(v);
                }
                for (Hls.Variant v : master.audio) Hls.enrich(v);
                boolean anyUsable = false;
                for (Hls.Variant v : master.video) if (!v.encrypted && !v.live) anyUsable = true;
                if (!master.video.isEmpty() && !anyUsable) {
                    boolean enc = false;
                    for (Hls.Variant v : master.video) if (v.encrypted) enc = true;
                    r.message = enc
                        ? "This stream is encrypted. Zyro Downloader cannot download encrypted or DRM streams."
                        : "This is a live stream. Zyro Downloader downloads finished videos and audio, not live streams.";
                    return r;
                }
                r.videoVariants = master.video;
                r.audioVariants = master.audio;
            }
            if (!r.videoVariants.isEmpty()) {
                Hls.Variant best = r.videoVariants.get(0);
                r.size = best.estimatedSize;
            }
            r.ok = true;
            return r;
        } catch (Exception e) {
            r.message = "This stream link could not be checked. Try again.";
            return r;
        }
    }

    /** Public unencrypted static DASH: real representation choices, highest first. */
    public static Result analyzeDash(String url) {
        Result r = new Result();
        r.url = url;
        r.source = LinkLogic.hostOf(url);
        r.isDash = true;
        try {
            String text = Hls.fetchText(url);
            if (!text.contains("<MPD")) {
                r.message = "This link is not supported yet.\n\nIt is not a valid DASH stream file.";
                return r;
            }
            Dash.Manifest m = Dash.parse(text, url);
            if (m.drm) {
                r.message = "This stream is protected (DRM). Zyro Downloader cannot download DRM streams.";
                return r;
            }
            if (m.dynamic) {
                r.message = "This is a live stream. Zyro Downloader downloads finished videos and audio, not live streams.";
                return r;
            }
            if (m.multiPeriod) {
                r.message = "This stream has many parts (multi-period DASH) and is not supported yet.";
                return r;
            }
            String base = LinkLogic.fileNameFromUrl(url);
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            if (base.isEmpty()) base = "zyro-stream";
            r.filename = base;
            r.kind = LinkLogic.VIDEO;
            r.mime = "application/dash+xml";
            r.resumable = true;
            r.durationSec = m.durationSec;
            r.dashVideo = m.video;
            r.dashAudio = m.audio;
            boolean anyUsable = false;
            for (Dash.Representation rep : m.video) if (!rep.unsupported) anyUsable = true;
            for (Dash.Representation rep : m.audio) if (!rep.unsupported) anyUsable = true;
            if (!anyUsable) {
                r.message = "This stream is not supported yet.\n\n"
                    + "Zyro Downloader could not find a downloadable quality in it.";
                return r;
            }
            if (!m.video.isEmpty()) r.size = m.video.get(0).estimatedSize;
            r.ok = true;
            return r;
        } catch (Exception e) {
            r.message = "This stream link could not be checked. Try again.";
            return r;
        }
    }

    static HttpURLConnection open(String url, String method, String range) throws Exception {
        return open(url, method, range, "");
    }

    static HttpURLConnection open(String url, String method, String range, String referer) throws Exception {
        String current = url;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", "ZyroDownloader/1.1 (Android)");
            if (referer != null && !referer.trim().isEmpty()) {
                c.setRequestProperty("Referer", referer);
                try {
                    URL page = new URL(referer);
                    c.setRequestProperty("Origin", page.getProtocol() + "://" + page.getHost());
                } catch (Exception ignored) { }
            }
            if (range != null) c.setRequestProperty("Range", range);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new java.io.IOException("Redirect without location");
                current = new URL(new URL(current), loc).toString();
                if (code == 303) method = "GET";
                continue;
            }
            return c;
        }
        throw new java.io.IOException("Too many redirects");
    }
}
