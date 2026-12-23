package com.zyro.downloader;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Public, unencrypted HLS (.m3u8) support.
 * Parses master playlists into genuine quality choices and media playlists
 * into segment lists. Encrypted / DRM playlists are rejected, never bypassed.
 */
public final class Hls {
    public static final class Variant {
        public String url = "";
        public String label = "Original";
        public String codecs = "";
        public long bandwidth = 0;
        public int width = 0, height = 0;
        public boolean audio = false;
        public long estimatedSize = -1;
        public double durationSec = 0;
        public String segmentExt = "ts";
        public boolean encrypted = false;
        public boolean live = false;
        public int segmentCount = 0;
    }

    public static final class Segment {
        public String url = "";
        public String byteRange = null; // "start-end" for Range header
    }

    public static final class MediaPlaylist {
        public final List<Segment> segments = new ArrayList<>();
        public String initUrl = null;
        public double durationSec = 0;
        public boolean encrypted = false;
        public boolean live = true;
        public String segmentExt = "ts";
    }

    public static final class Master {
        public final List<Variant> video = new ArrayList<>();
        public final List<Variant> audio = new ArrayList<>();
        public boolean isMaster = false;
    }

    private Hls() {}

    public static boolean isHlsUrl(String url) {
        String u = url.toLowerCase(Locale.US);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return u.endsWith(".m3u8");
    }

    public static boolean isHlsMime(String mime) {
        if (mime == null) return false;
        String m = mime.toLowerCase(Locale.US);
        return m.contains("mpegurl") || m.contains("x-mpegurl");
    }

    public static String fetchText(String url) throws Exception {
        HttpURLConnection conn = Analyzer.open(url, "GET", null);
        try {
            int code = conn.getResponseCode();
            if (code >= 400) throw new java.io.IOException("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream();
                 BufferedReader br = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 4_000_000) break;
                }
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static String attr(String line, String name) {
        // Handles KEY=value and KEY="quoted value"
        String upper = line.toUpperCase(Locale.US);
        int i = upper.indexOf(name + "=");
        if (i < 0) return null;
        int start = i + name.length() + 1;
        if (start < line.length() && line.charAt(start) == '"') {
            int end = line.indexOf('"', start + 1);
            return end > start ? line.substring(start + 1, end) : null;
        }
        int end = line.indexOf(',', start);
        return (end < 0 ? line.substring(start) : line.substring(start, end)).trim();
    }

    private static String resolve(String base, String ref) {
        try {
            return new URL(new URL(base), ref.trim()).toString();
        } catch (Exception e) {
            return ref.trim();
        }
    }

    public static Master parseMaster(String text, String baseUrl) {
        Master m = new Master();
        String[] lines = text.split("\n");
        Variant pending = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                m.isMaster = true;
                pending = new Variant();
                String bw = attr(line, "BANDWIDTH");
                if (bw != null) { try { pending.bandwidth = Long.parseLong(bw); } catch (Exception ignored) { } }
                String res = attr(line, "RESOLUTION");
                if (res != null && res.contains("x")) {
                    try {
                        pending.width = Integer.parseInt(res.split("x")[0]);
                        pending.height = Integer.parseInt(res.split("x")[1]);
                    } catch (Exception ignored) { }
                }
                String codecs = attr(line, "CODECS");
                if (codecs != null) pending.codecs = codecs;
            } else if (line.startsWith("#EXT-X-MEDIA")) {
                String type = attr(line, "TYPE");
                String uri = attr(line, "URI");
                if (type != null && type.equalsIgnoreCase("AUDIO") && uri != null) {
                    m.isMaster = true;
                    Variant v = new Variant();
                    v.audio = true;
                    v.url = resolve(baseUrl, uri);
                    String name = attr(line, "NAME");
                    String lang = attr(line, "LANGUAGE");
                    v.label = name != null ? name : "Audio";
                    if (lang != null && !lang.isEmpty()) v.label += " (" + lang + ")";
                    m.audio.add(v);
                }
            } else if (!line.isEmpty() && !line.startsWith("#") && pending != null) {
                pending.url = resolve(baseUrl, line);
                if (pending.height > 0) pending.label = pending.height + "p";
                else if (pending.bandwidth > 0) pending.label = "Original";
                m.video.add(pending);
                pending = null;
            }
        }
        // Highest genuine quality first.
        m.video.sort((a, b) -> {
            if (a.height != b.height) return Integer.compare(b.height, a.height);
            return Long.compare(b.bandwidth, a.bandwidth);
        });
        return m;
    }

    public static MediaPlaylist parseMedia(String text, String baseUrl) {
        MediaPlaylist p = new MediaPlaylist();
        String[] lines = text.split("\n");
        String pendingRange = null;
        long rangeOffset = 0;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-KEY")) {
                String method = attr(line, "METHOD");
                if (method != null && !method.equalsIgnoreCase("NONE")) p.encrypted = true;
            } else if (line.startsWith("#EXT-X-MAP")) {
                String uri = attr(line, "URI");
                if (uri != null) p.initUrl = resolve(baseUrl, uri);
            } else if (line.startsWith("#EXTINF")) {
                String v = line.substring(line.indexOf(':') + 1);
                int comma = v.indexOf(',');
                if (comma >= 0) v = v.substring(0, comma);
                try { p.durationSec += Double.parseDouble(v.trim()); } catch (Exception ignored) { }
            } else if (line.startsWith("#EXT-X-BYTERANGE")) {
                String v = line.substring(line.indexOf(':') + 1).trim();
                try {
                    if (v.contains("@")) {
                        long len = Long.parseLong(v.split("@")[0]);
                        long off = Long.parseLong(v.split("@")[1]);
                        pendingRange = off + "-" + (off + len - 1);
                        rangeOffset = off + len;
                    } else {
                        long len = Long.parseLong(v);
                        pendingRange = rangeOffset + "-" + (rangeOffset + len - 1);
                        rangeOffset += len;
                    }
                } catch (Exception ignored) { pendingRange = null; }
            } else if (line.startsWith("#EXT-X-ENDLIST")) {
                p.live = false;
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                Segment s = new Segment();
                s.url = resolve(baseUrl, line);
                s.byteRange = pendingRange;
                pendingRange = null;
                p.segments.add(s);
                String ext = LinkLogic.extensionOf(s.url);
                if (!ext.isEmpty()) p.segmentExt = ext;
            }
        }
        if (p.initUrl != null) p.segmentExt = "mp4";
        return p;
    }

    /** Fills a variant with genuine facts from its media playlist. */
    public static void enrich(Variant v) {
        try {
            String text = fetchText(v.url);
            MediaPlaylist p = parseMedia(text, v.url);
            v.encrypted = p.encrypted;
            v.live = p.live;
            v.durationSec = p.durationSec;
            v.segmentCount = p.segments.size();
            v.segmentExt = p.segmentExt;
            if (v.bandwidth > 0 && p.durationSec > 0) {
                v.estimatedSize = (long) (v.bandwidth * p.durationSec / 8.0);
            }
        } catch (Exception ignored) {
            // Keep master-playlist facts only; never invent the rest.
        }
    }
}
