package com.zyro.downloader;

import java.io.UnsupportedEncodingException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure link logic. No Android imports, so it can be unit tested on a desktop JVM. */
public final class LinkLogic {
    public static final String VIDEO = "VIDEO";
    public static final String AUDIO = "AUDIO";
    public static final String IMAGE = "IMAGE";
    public static final String DOCUMENT = "DOCUMENT";
    public static final String OTHER = "OTHER";

    private static final String[] PLATFORM_HOSTS = {
        "youtube.com", "youtu.be", "instagram.com", "facebook.com", "fb.watch",
        "tiktok.com", "twitter.com", "x.com", "t.co", "reddit.com", "redd.it",
        "pinterest.com", "pin.it", "vimeo.com", "dailymotion.com", "dai.ly",
        "twitch.tv", "snapchat.com", "threads.net", "threads.com", "linkedin.com", "spotify.com", "soundcloud.com",
        "streamable.com", "rumble.com", "kick.com", "bilibili.com", "loom.com",
        "odysee.com", "peertube.tv", "mixcloud.com", "bandcamp.com", "archive.org",
        "tumblr.com", "vk.com", "vk.ru", "ok.ru", "likee.video", "kwai.com",
        "sharechat.com", "mojapp.in", "triller.co", "gettr.com", "bitchute.com",
        "veoh.com", "rutube.ru", "coub.com", "niconico.jp", "nicovideo.jp",
        "wistia.com", "brightcove.com", "jwplayer.com", "kaltura.com", "vidyard.com",
        "ted.com", "coursera.org", "udemy.com", "edx.org", "khanacademy.org",
        "skillshare.com", "futurelearn.com", "pluralsight.com", "moodle.org",
        "open.edu", "ocw.mit.edu", "bbc.com", "bbc.co.uk", "cnn.com", "reuters.com",
        "aljazeera.com", "dw.com", "cnbc.com", "bloomberg.com", "theguardian.com",
        "apnews.com", "france24.com", "trovo.live", "medal.tv", "drive.google.com",
        "dropbox.com", "onedrive.live.com", "1drv.ms", "box.com", "nextcloud.com",
        "owncloud.com"
    };

    private static final Map<String, String> EXT_KIND = new HashMap<>();
    private static final Map<String, String> EXT_MIME = new HashMap<>();
    private static final Pattern HTTP_URL = Pattern.compile("https?://[^\\s<>\"']+", Pattern.CASE_INSENSITIVE);
    static {
        String[][] rows = {
            {"mp4", VIDEO, "video/mp4"}, {"webm", VIDEO, "video/webm"},
            {"mkv", VIDEO, "video/x-matroska"}, {"mov", VIDEO, "video/quicktime"},
            {"m4v", VIDEO, "video/x-m4v"}, {"avi", VIDEO, "video/x-msvideo"},
            {"3gp", VIDEO, "video/3gpp"}, {"ts", VIDEO, "video/mp2t"},
            {"mp3", AUDIO, "audio/mpeg"}, {"m4a", AUDIO, "audio/mp4"},
            {"aac", AUDIO, "audio/aac"}, {"wav", AUDIO, "audio/wav"},
            {"flac", AUDIO, "audio/flac"}, {"opus", AUDIO, "audio/opus"},
            {"ogg", AUDIO, "audio/ogg"}, {"oga", AUDIO, "audio/ogg"},
            {"jpg", IMAGE, "image/jpeg"}, {"jpeg", IMAGE, "image/jpeg"},
            {"png", IMAGE, "image/png"}, {"gif", IMAGE, "image/gif"},
            {"webp", IMAGE, "image/webp"}, {"bmp", IMAGE, "image/bmp"},
            {"svg", IMAGE, "image/svg+xml"},
            {"pdf", DOCUMENT, "application/pdf"}, {"doc", DOCUMENT, "application/msword"},
            {"docx", DOCUMENT, "application/vnd.openxmlformats-officedocument.wordprocessingml.document"},
            {"xls", DOCUMENT, "application/vnd.ms-excel"},
            {"xlsx", DOCUMENT, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"},
            {"ppt", DOCUMENT, "application/vnd.ms-powerpoint"},
            {"pptx", DOCUMENT, "application/vnd.openxmlformats-officedocument.presentationml.presentation"},
            {"txt", DOCUMENT, "text/plain"}, {"zip", OTHER, "application/zip"},
            {"wmv", VIDEO, "video/x-ms-wmv"}, {"flv", VIDEO, "video/x-flv"},
            {"mpg", VIDEO, "video/mpeg"}, {"mpeg", VIDEO, "video/mpeg"},
            {"amr", AUDIO, "audio/amr"}, {"aif", AUDIO, "audio/aiff"},
            {"aiff", AUDIO, "audio/aiff"}, {"wma", AUDIO, "audio/x-ms-wma"},
            {"heic", IMAGE, "image/heic"}, {"heif", IMAGE, "image/heif"},
            {"avif", IMAGE, "image/avif"}, {"tiff", IMAGE, "image/tiff"},
            {"epub", DOCUMENT, "application/epub+zip"}, {"csv", DOCUMENT, "text/csv"},
            {"rtf", DOCUMENT, "application/rtf"}, {"odt", DOCUMENT, "application/vnd.oasis.opendocument.text"},
            {"rar", OTHER, "application/vnd.rar"}, {"7z", OTHER, "application/x-7z-compressed"},
            {"tar", OTHER, "application/x-tar"}, {"gz", OTHER, "application/gzip"},
            {"iso", OTHER, "application/x-iso9660-image"},
            {"apk", OTHER, "application/vnd.android.package-archive"}
        };
        for (String[] r : rows) { EXT_KIND.put(r[0], r[1]); EXT_MIME.put(r[0], r[2]); }
    }

    private LinkLogic() {}

    /** Extract the first valid HTTP(S) URL from pasted or shared text. */
    public static String extractFirstHttpUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        Matcher matcher = HTTP_URL.matcher(raw);
        while (matcher.find()) {
            String candidate = trimUrlPunctuation(matcher.group());
            if (isValidHttpUrl(candidate)) return candidate;
        }
        return "";
    }

    public static String cleanUrl(String raw) {
        if (raw == null) return "";
        String extracted = extractFirstHttpUrl(raw);
        if (!extracted.isEmpty()) return extracted;
        String s = raw.trim();
        // Shared text often wraps the link in words; take the first http(s) token.
        int i = s.toLowerCase(Locale.US).indexOf("http");
        if (i > 0) s = s.substring(i);
        int end = s.length();
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (Character.isWhitespace(c) || c == '"' || c == '<' || c == '>') { end = k; break; }
        }
        return trimUrlPunctuation(s.substring(0, end).trim());
    }

    private static String trimUrlPunctuation(String value) {
        String s = value == null ? "" : value.trim();
        while (!s.isEmpty() && ".,!?;:".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        while (s.endsWith(")") && count(s, '(') < count(s, ')')) s = s.substring(0, s.length() - 1);
        while (s.endsWith("]") && count(s, '[') < count(s, ']')) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static int count(String value, char needle) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) == needle) count++;
        return count;
    }

    public static boolean isValidHttpUrl(String s) {
        try {
            URL u = new URL(s);
            String p = u.getProtocol().toLowerCase(Locale.US);
            return (p.equals("http") || p.equals("https")) && u.getHost() != null && u.getHost().contains(".");
        } catch (Exception e) {
            return false;
        }
    }

    public static String hostOf(String s) {
        try {
            String h = new URL(s).getHost().toLowerCase(Locale.US);
            return h.startsWith("www.") ? h.substring(4) : h;
        } catch (Exception e) {
            return "";
        }
    }

    /** Returns the platform name when the host is a known media platform, else null. */
    public static String platformName(String url) {
        String host = hostOf(url);
        for (String p : PLATFORM_HOSTS) {
            if (host.equals(p) || host.endsWith("." + p)) {
                if (p.contains("youtube") || p.equals("youtu.be")) return "YouTube";
                if (p.contains("instagram")) return "Instagram";
                if (p.contains("facebook") || p.equals("fb.watch")) return "Facebook";
                if (p.contains("tiktok")) return "TikTok";
                if (p.equals("x.com") || p.equals("t.co") || p.contains("twitter")) return "X";
                if (p.contains("reddit") || p.equals("redd.it")) return "Reddit";
                if (p.contains("pinterest") || p.equals("pin.it")) return "Pinterest";
                if (p.contains("vimeo")) return "Vimeo";
                if (p.contains("dailymotion") || p.equals("dai.ly")) return "Dailymotion";
                if (p.contains("twitch")) return "Twitch";
                if (p.contains("snapchat")) return "Snapchat";
                if (p.contains("threads")) return "Threads";
                if (p.contains("spotify")) return "Spotify";
                if (p.contains("soundcloud")) return "SoundCloud";
                if (p.contains("streamable")) return "Streamable";
                if (p.contains("rumble")) return "Rumble";
                if (p.contains("kick")) return "Kick";
                if (p.contains("bilibili")) return "Bilibili";
                if (p.contains("loom")) return "Loom";
                if (p.contains("odysee")) return "Odysee";
                if (p.contains("peertube")) return "PeerTube";
                if (p.contains("mixcloud")) return "Mixcloud";
                if (p.contains("bandcamp")) return "Bandcamp";
                if (p.contains("archive")) return "Internet Archive";
                if (p.contains("tumblr")) return "Tumblr";
                if (p.equals("vk.com") || p.equals("vk.ru")) return "VK";
                if (p.equals("ok.ru")) return "OK.ru";
                if (p.contains("likee")) return "Likee";
                if (p.contains("kwai")) return "Kwai";
                if (p.contains("sharechat")) return "ShareChat";
                if (p.contains("mojapp")) return "Moj";
                if (p.contains("triller")) return "Triller";
                if (p.contains("gettr")) return "GETTR";
                if (p.contains("bitchute")) return "BitChute";
                if (p.contains("veoh")) return "Veoh";
                if (p.contains("rutube")) return "Rutube";
                if (p.contains("coub")) return "Coub";
                if (p.contains("niconico") || p.contains("nicovideo")) return "Niconico";
                if (p.contains("wistia")) return "Wistia";
                if (p.contains("brightcove")) return "Brightcove";
                if (p.contains("jwplayer")) return "JW Player";
                if (p.contains("kaltura")) return "Kaltura";
                if (p.contains("vidyard")) return "Vidyard";
                if (p.equals("ted.com")) return "TED";
                if (p.contains("coursera")) return "Coursera";
                if (p.contains("udemy")) return "Udemy";
                if (p.contains("edx")) return "edX";
                if (p.contains("khanacademy")) return "Khan Academy";
                if (p.contains("skillshare")) return "Skillshare";
                if (p.contains("linkedin")) return "LinkedIn";
                if (p.contains("futurelearn")) return "FutureLearn";
                if (p.contains("pluralsight")) return "Pluralsight";
                if (p.contains("moodle")) return "Moodle";
                if (p.contains("open.edu")) return "OpenLearn";
                if (p.contains("ocw.mit.edu")) return "MIT OpenCourseWare";
                if (p.contains("bbc.")) return "BBC";
                if (p.contains("cnn")) return "CNN";
                if (p.contains("reuters")) return "Reuters";
                if (p.contains("aljazeera")) return "Al Jazeera";
                if (p.equals("dw.com")) return "DW";
                if (p.contains("cnbc")) return "CNBC";
                if (p.contains("bloomberg")) return "Bloomberg";
                if (p.contains("theguardian")) return "The Guardian";
                if (p.contains("apnews")) return "Associated Press";
                if (p.contains("france24")) return "France 24";
                if (p.contains("trovo")) return "Trovo";
                if (p.contains("medal")) return "Medal.tv";
                if (p.contains("drive.google")) return "Google Drive";
                if (p.contains("dropbox")) return "Dropbox";
                if (p.contains("onedrive") || p.equals("1drv.ms")) return "OneDrive";
                if (p.contains("box.com")) return "Box";
                if (p.contains("nextcloud")) return "Nextcloud";
                if (p.contains("owncloud")) return "ownCloud";
                return "This platform";
            }
        }
        return null;
    }

    public static String extensionOf(String nameOrUrl) {
        if (nameOrUrl == null) return "";
        String s = nameOrUrl;
        int q = s.indexOf('?'); if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#'); if (h >= 0) s = s.substring(0, h);
        int slash = s.lastIndexOf('/');
        String last = slash >= 0 ? s.substring(slash + 1) : s;
        int dot = last.lastIndexOf('.');
        if (dot < 0 || dot == last.length() - 1) return "";
        String ext = last.substring(dot + 1).toLowerCase(Locale.US);
        return ext.length() <= 5 ? ext : "";
    }

    public static String kindForExtension(String ext) {
        String k = EXT_KIND.get(ext == null ? "" : ext.toLowerCase(Locale.US));
        return k == null ? OTHER : k;
    }

    public static String mimeForExtension(String ext) {
        String m = EXT_MIME.get(ext == null ? "" : ext.toLowerCase(Locale.US));
        return m == null ? "application/octet-stream" : m;
    }

    public static String kindForMime(String mime) {
        if (mime == null) return OTHER;
        String m = mime.toLowerCase(Locale.US);
        int semi = m.indexOf(';'); if (semi >= 0) m = m.substring(0, semi).trim();
        if (m.equals("text/html") || m.equals("application/xhtml+xml")) return OTHER;
        if (m.startsWith("video/")) return VIDEO;
        if (m.startsWith("audio/")) return AUDIO;
        if (m.startsWith("image/")) return IMAGE;
        if (m.equals("application/pdf") || m.startsWith("text/")
                || m.contains("msword") || m.contains("officedocument")
                || m.contains("ms-excel") || m.contains("ms-powerpoint")) return DOCUMENT;
        return OTHER;
    }

    public static String extensionForMime(String mime) {
        if (mime == null) return "";
        String m = mime.toLowerCase(Locale.US);
        int semi = m.indexOf(';'); if (semi >= 0) m = m.substring(0, semi).trim();
        for (Map.Entry<String, String> e : EXT_MIME.entrySet()) {
            if (e.getValue().equals(m)) return e.getKey();
        }
        if (m.startsWith("video/")) return "mp4";
        if (m.startsWith("audio/")) return "mp3";
        if (m.startsWith("image/")) return "jpg";
        return "";
    }

    public static String fileNameFromUrl(String url) {
        try {
            String path = new URL(url).getPath();
            int slash = path.lastIndexOf('/');
            String last = slash >= 0 ? path.substring(slash + 1) : path;
            last = URLDecoder.decode(last, "UTF-8");
            return sanitizeFileName(last);
        } catch (Exception e) {
            return "";
        }
    }

    public static String fileNameFromDisposition(String disposition) {
        if (disposition == null) return "";
        String d = disposition;
        int star = d.toLowerCase(Locale.US).indexOf("filename*=");
        if (star >= 0) {
            String v = d.substring(star + 10).trim();
            int semi = v.indexOf(';'); if (semi >= 0) v = v.substring(0, semi);
            int tick = v.lastIndexOf('\'');
            if (tick >= 0) v = v.substring(tick + 1);
            try { return sanitizeFileName(URLDecoder.decode(v.replace("\"", ""), "UTF-8")); }
            catch (UnsupportedEncodingException e) { return sanitizeFileName(v); }
        }
        int i = d.toLowerCase(Locale.US).indexOf("filename=");
        if (i >= 0) {
            String v = d.substring(i + 9).trim();
            int semi = v.indexOf(';'); if (semi >= 0) v = v.substring(0, semi);
            return sanitizeFileName(v.replace("\"", "").trim());
        }
        return "";
    }

    public static String sanitizeFileName(String name) {
        if (name == null) return "";
        // Block path traversal first, then replace every problematic char:
        // illegal FS chars, middle-dot and other symbols, emojis, controls.
        String s = name.replace("..", ".")
            .replaceAll("[\\/:*?\"<>|\\p{Cntrl}]", "_")
            .replaceAll("[\\u00B7\\u2022\\u2026\\u2013\\u2014\\u2018\\u2019\\u201C\\u201D]", "-")
            .replaceAll("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0F]", "")
            .replaceAll("\\s+", " ")
            .trim();
        while (s.startsWith(".") || s.startsWith(" ")) s = s.substring(1).trim();
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1).trim();
        if (s.isEmpty()) s = "media";
        // Cap the base at 80 chars; keep " [id].ext" style suffixes intact.
        String ext = extensionOf(s);
        String base = ext.isEmpty() ? s : s.substring(0, s.length() - ext.length() - 1);
        if (base.length() > 80) {
            String suffix = "";
            int bracket = base.lastIndexOf('[');
            if (bracket > 40) { suffix = base.substring(bracket); base = base.substring(0, bracket); }
            int keep = Math.max(10, 80 - suffix.length());
            if (base.length() > keep) base = base.substring(0, keep).trim();
            s = base + suffix + (ext.isEmpty() ? "" : "." + ext);
        }
        return s;
    }

    /** Adds " (1)", " (2)" ... before the extension until the name is free. */
    public static String uniqueName(String name, java.util.Set<String> taken) {
        if (!taken.contains(name.toLowerCase(Locale.US))) return name;
        String ext = extensionOf(name);
        String base = ext.isEmpty() ? name : name.substring(0, name.length() - ext.length() - 1);
        for (int i = 1; i < 1000; i++) {
            String cand = base + " (" + i + ")" + (ext.isEmpty() ? "" : "." + ext);
            if (!taken.contains(cand.toLowerCase(Locale.US))) return cand;
        }
        return base + " (" + System.currentTimeMillis() + ")" + (ext.isEmpty() ? "" : "." + ext);
    }

    public static String formatSize(long bytes) {
        if (bytes < 0) return "Unknown size";
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int u = -1;
        while (v >= 1024 && u < units.length - 1) { v /= 1024; u++; }
        return String.format(Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, units[u]);
    }

    public static String formatDuration(long ms) {
        if (ms < 0) return "--:--";
        long sec = ms / 1000;
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    public static String kindLabel(String kind) {
        if (VIDEO.equals(kind)) return "Video";
        if (AUDIO.equals(kind)) return "Audio";
        if (IMAGE.equals(kind)) return "Image";
        if (DOCUMENT.equals(kind)) return "Document";
        return "File";
    }

    /** SQL ORDER BY fragment for a sort key. Pure, so it is unit tested. */
    public static String sortOrderSql(String sort) {
        if ("oldest".equals(sort)) return "id ASC";
        if ("name".equals(sort)) return "filename COLLATE NOCASE ASC, id DESC";
        if ("size_desc".equals(sort)) return "total DESC, id DESC";
        if ("size_asc".equals(sort)) return "total ASC, id DESC";
        return "id DESC"; // newest
    }

    public static String sortLabel(String sort) {
        if ("oldest".equals(sort)) return "Oldest first";
        if ("name".equals(sort)) return "Name A-Z";
        if ("size_desc".equals(sort)) return "Largest first";
        if ("size_asc".equals(sort)) return "Smallest first";
        return "Newest first";
    }

    /** Parses "90", "1:30" or "1:02:03" into seconds. Returns -1 when invalid. */
    public static long parseTimeToSeconds(String raw) {
        if (raw == null) return -1;
        String s = raw.trim();
        if (s.isEmpty()) return -1;
        try {
            if (!s.contains(":")) {
                double v = Double.parseDouble(s);
                return v < 0 ? -1 : Math.round(v);
            }
            String[] parts = s.split(":");
            if (parts.length > 3) return -1;
            long total = 0;
            for (String part : parts) {
                long v = Long.parseLong(part.trim());
                if (v < 0) return -1;
                total = total * 60 + v;
            }
            return total;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Subfolder name inside a custom folder, e.g. Videos / Audio. */
    public static String subfolderForKind(String kind) {
        if (VIDEO.equals(kind)) return "Videos";
        if (AUDIO.equals(kind)) return "Audio";
        if (IMAGE.equals(kind)) return "Images";
        if (DOCUMENT.equals(kind)) return "Documents";
        return "Other";
    }

    public static String folderForKind(String kind) {
        if (VIDEO.equals(kind)) return "Download/Zyro/Videos";
        if (AUDIO.equals(kind)) return "Download/Zyro/Audio";
        if (IMAGE.equals(kind)) return "Download/Zyro/Images";
        if (DOCUMENT.equals(kind)) return "Download/Zyro/Documents";
        return "Download/Zyro/Other";
    }
}
