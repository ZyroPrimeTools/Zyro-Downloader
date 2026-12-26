package com.zyro.downloader;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * URL normalization before any extractor call (PRIORITY 1 §2):
 * extract the first valid URL from shared text, resolve short/share
 * redirects (301/302/307/308) to the canonical page, and strip tracking
 * parameters while preserving media ids (v, list, index, t, id).
 *
 * Pure JVM logic except {@link #resolveRedirects(String)} which performs
 * bounded HEAD/GET requests — call it from a background thread only.
 */
public final class UrlNormalizer {

    private static final String DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36";

    private UrlNormalizer() { }

    /** True when a URL points at a Facebook login/checkpoint wall instead of media. */
    public static boolean isFacebookLoginUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(Locale.US);
        String h = hostOf(url).toLowerCase(Locale.US);
        boolean fbHost = h.equals("facebook.com") || h.endsWith(".facebook.com") || h.equals("fb.watch");
        if (!fbHost) return false;
        return u.contains("/login") || u.contains("/checkpoint/") || u.contains("login.php");
    }

    /** True when a URL is a Facebook profile page rather than a video/reel/post/watch link. */
    public static boolean isFacebookProfileUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(Locale.US);
        String h = hostOf(url).toLowerCase(Locale.US);
        boolean fbHost = h.equals("facebook.com") || h.endsWith(".facebook.com");
        if (!fbHost) return false;
        if (u.contains("fb://profile/")) return true;
        String path = "";
        try { path = new URL(url).getPath().toLowerCase(Locale.US); } catch (Exception ignored) { }
        if (path.contains("/watch") || path.contains("/reel") || path.contains("/reels")
                || path.contains("/share/r/") || path.contains("/share/v/") || path.contains("/share/p/")
                || path.contains("/video") || path.contains("/posts/") || path.contains("/photo")) return false;
        return path.startsWith("/profile.php") || path.startsWith("/people/") || path.startsWith("/profile/");
    }

    /** Extract the unescaped next= target from a Facebook login redirect, if present. */
    public static String facebookNextUrl(String loginUrl) {
        if (loginUrl == null) return "";
        int q = loginUrl.indexOf('?');
        if (q < 0) return "";
        for (String part : loginUrl.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equalsIgnoreCase("next")) {
                String v = part.substring(eq + 1);
                try { v = java.net.URLDecoder.decode(v, "UTF-8"); } catch (Exception ignored) { }
                return v;
            }
        }
        return "";
    }

    /**
     * A usable TikTok URL must identify an individual video or a supported
     * short/share route. Homepage redirects such as /?_r=1 are not media URLs.
     */
    public static boolean isTikTokMediaUrl(String url) {
        if (url == null || !"TikTok".equalsIgnoreCase(LinkLogic.platformName(url))) return false;
        try {
            URL parsed = new URL(url);
            String host = parsed.getHost().toLowerCase(Locale.US);
            String path = parsed.getPath().toLowerCase(Locale.US);
            if ((host.equals("vm.tiktok.com") || host.equals("vt.tiktok.com"))
                    && path.matches("/[a-z0-9]+/?")) return true;
            return path.matches("/@[^/]+/video/\\d+/?")
                || path.matches("/share/video/\\d+/?")
                || path.matches("/t/[a-z0-9]+/?")
                || path.matches("/(?:embed|v)/\\d+/?");
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True for hosts whose short/share URLs must be redirect-resolved first. */
    public static boolean needsRedirectResolution(String url) {
        if (url == null) return false;
        String h = hostOf(url).toLowerCase(Locale.US);
        if (isHostOrSubdomain(h, "instagram.com")) {
            String path = "";
            try { path = new URL(url).getPath().toLowerCase(Locale.US); }
            catch (Exception ignored) { }
            // Instagram share links are intermediate landing pages; resolve
            // them to the canonical reel/post before extraction.
            if (path.startsWith("/share/")) return true;
        }
        return h.equals("fb.watch") || isHostOrSubdomain(h, "facebook.com")
            || isHostOrSubdomain(h, "tiktok.com") || h.equals("youtu.be")
            || h.equals("t.co") || h.equals("pin.it") || h.equals("dai.ly")
            || h.equals("1drv.ms") || isHostOrSubdomain(h, "threads.net")
            || isHostOrSubdomain(h, "threads.com");
    }

    private static boolean isHostOrSubdomain(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    /**
     * Strip tracking params (utm_*, si, pp, feature, igsh, fbclid, ...) and
     * drop the fragment. Media-identifying params are preserved.
     */
    public static String stripTracking(String url) {
        if (url == null) return "";
        String u = url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        int q = u.indexOf('?');
        if (q < 0) return u;
        String base = u.substring(0, q);
        String query = u.substring(q + 1);
        Map<String, String> kept = new LinkedHashMap<>();
        for (String part : query.split("&")) {
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String key = eq >= 0 ? part.substring(0, eq) : part;
            String val = eq >= 0 ? part.substring(eq + 1) : "";
            String lk = key.toLowerCase(Locale.US);
            if (lk.startsWith("utm_") || lk.equals("si") || lk.equals("pp") || lk.equals("feature")
                    || lk.equals("igsh") || lk.equals("igshid") || lk.equals("fbclid")
                    || lk.equals("gclid") || lk.equals("msclkid") || lk.equals("ref")) {
                continue;
            }
            kept.put(key, val);
        }
        if (kept.isEmpty()) return base;
        StringBuilder sb = new StringBuilder(base).append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : kept.entrySet()) {
            if (!first) sb.append('&');
            first = false;
            sb.append(e.getKey());
            if (!e.getValue().isEmpty()) sb.append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /**
     * Allow redirect hops only when both URLs resolve to the same known provider.
     * This prevents a social short-link preflight from probing arbitrary hosts
     * (including private/local network destinations) before the final URL check.
     */
    public static boolean isSamePlatformRedirect(String sourceUrl, String targetUrl) {
        if (!isSafeHttpUrl(sourceUrl) || !isSafeHttpUrl(targetUrl)) return false;
        String sourcePlatform = LinkLogic.platformName(sourceUrl);
        String targetPlatform = LinkLogic.platformName(targetUrl);
        return sourcePlatform != null && targetPlatform != null
            && sourcePlatform.equalsIgnoreCase(targetPlatform);
    }

    /**
     * Follow redirects (max [maxHops]) with timeouts + browser UA and return
     * the final canonical URL. On any failure the input URL is returned
     * unchanged so extraction can still be attempted by the engine.
     * Must be called off the main thread.
     */
    public static String resolveRedirects(String url) {
        return resolveRedirects(url, 5);
    }

    public static String resolveRedirects(String url, int maxHops) {
        if (url == null || url.trim().isEmpty()) return url == null ? "" : url;
        String current = url.trim();
        for (int hop = 0; hop < maxHops; hop++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(10_000);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", DESKTOP_UA);
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) break;
                    String next = new URL(new URL(current), loc).toString();
                    if (next.equals(current) || !isSamePlatformRedirect(url, next)) break;
                    current = next;
                    continue;
                }
                if (code >= 200 && code < 300) {
                    String contentType = conn.getContentType();
                    if (contentType != null && contentType.toLowerCase(Locale.US).contains("html")) {
                        String canonical = canonicalFromHtml(current,
                            readBounded(conn.getInputStream(), 512 * 1024));
                        if (!canonical.isEmpty() && !canonical.equals(current)) {
                            current = canonical;
                            continue;
                        }
                    }
                }
                break;
            } catch (Exception e) {
                break;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return current;
    }

    /** Resolve canonical metadata on a public HTML page without crossing platforms. */
    public static String canonicalFromHtml(String sourceUrl, String html) {
        if (sourceUrl == null || html == null || html.isEmpty()) return "";
        String sourcePlatform = LinkLogic.platformName(sourceUrl);
        if (sourcePlatform == null) return "";
        java.util.regex.Matcher tags = java.util.regex.Pattern
            .compile("(?is)<link\\b[^>]*>|<meta\\b[^>]*>").matcher(html);
        while (tags.find()) {
            String tag = tags.group();
            String rel = htmlAttribute(tag, "rel").toLowerCase(Locale.US);
            String property = htmlAttribute(tag, "property").toLowerCase(Locale.US);
            String name = htmlAttribute(tag, "name").toLowerCase(Locale.US);
            String candidate = "";
            if (tag.regionMatches(true, 0, "<link", 0, 5) && rel.contains("canonical")) {
                candidate = htmlAttribute(tag, "href");
            } else if (tag.regionMatches(true, 0, "<meta", 0, 5)
                    && (property.equals("og:url") || name.equals("og:url"))) {
                candidate = htmlAttribute(tag, "content");
            }
            if (candidate.isEmpty()) continue;
            candidate = decodeHtml(candidate);
            try {
                String absolute = new URL(new URL(sourceUrl), candidate).toString();
                if (!isSafeHttpUrl(absolute)) continue;
                String targetPlatform = LinkLogic.platformName(absolute);
                if (sourcePlatform.equalsIgnoreCase(targetPlatform)) return stripTracking(absolute);
            } catch (Exception ignored) { }
        }
        return "";
    }

    /** Best-effort direct video stream URL exposed by a public Facebook share page. */
    public static String facebookOpenGraphVideo(String pageUrl) {
        if (pageUrl == null) return "";
        String host = hostOf(pageUrl).toLowerCase(Locale.US);
        if (!isHostOrSubdomain(host, "facebook.com") && !host.equals("fb.watch")) return "";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(pageUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", DESKTOP_UA);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) return "";
            String type = conn.getContentType();
            if (type == null || !type.toLowerCase(Locale.US).contains("html")) return "";
            String html = readBounded(conn.getInputStream(), 512 * 1024);
            java.util.regex.Matcher tags = java.util.regex.Pattern
                .compile("(?is)<meta\\b[^>]*>").matcher(html);
            while (tags.find()) {
                String tag = tags.group();
                String property = htmlAttribute(tag, "property").toLowerCase(Locale.US);
                String name = htmlAttribute(tag, "name").toLowerCase(Locale.US);
                if (!property.equals("og:video") && !property.equals("og:video:url")
                        && !property.equals("og:video:secure_url")
                        && !name.equals("twitter:player:stream")) continue;
                String candidate = decodeHtml(htmlAttribute(tag, "content"));
                if (candidate.isEmpty()) continue;
                URL absolute = new URL(new URL(pageUrl), candidate);
                String mediaHost = absolute.getHost().toLowerCase(Locale.US);
                if ("https".equalsIgnoreCase(absolute.getProtocol())
                        && (isHostOrSubdomain(mediaHost, "fbcdn.net")
                            || isHostOrSubdomain(mediaHost, "facebook.com"))) {
                    return absolute.toString();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    /** Best-effort HTTPS Open Graph image for a public Instagram post page. */
    public static String instagramOpenGraphImage(String pageUrl) {
        if (pageUrl == null) return "";
        String host = hostOf(pageUrl).toLowerCase(Locale.US);
        if (!isHostOrSubdomain(host, "instagram.com")) return "";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(pageUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", DESKTOP_UA);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) return "";
            String type = conn.getContentType();
            if (type == null || !type.toLowerCase(Locale.US).contains("html")) return "";
            String html = readBounded(conn.getInputStream(), 512 * 1024);
            java.util.regex.Matcher tags = java.util.regex.Pattern
                .compile("(?is)<meta\\b[^>]*>").matcher(html);
            while (tags.find()) {
                String tag = tags.group();
                String property = htmlAttribute(tag, "property").toLowerCase(Locale.US);
                String name = htmlAttribute(tag, "name").toLowerCase(Locale.US);
                if (!property.equals("og:image") && !name.equals("og:image")
                        && !property.equals("og:image:url")) continue;
                String candidate = decodeHtml(htmlAttribute(tag, "content"));
                if (candidate.isEmpty()) continue;
                URL absolute = new URL(new URL(pageUrl), candidate);
                String mediaHost = absolute.getHost().toLowerCase(Locale.US);
                if ("https".equalsIgnoreCase(absolute.getProtocol())
                        && (isHostOrSubdomain(mediaHost, "cdninstagram.com")
                            || isHostOrSubdomain(mediaHost, "fbcdn.net"))) {
                    return absolute.toString();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    /**
     * Best-effort public Facebook photo URL from a share page. Only HTTPS
     * Facebook-owned/CDN media hosts are returned; this never follows an
     * arbitrary meta-refresh or external URL.
     */
    public static String facebookOpenGraphImage(String pageUrl) {
        if (pageUrl == null) return "";
        String host = hostOf(pageUrl).toLowerCase(Locale.US);
        if (!isHostOrSubdomain(host, "facebook.com") && !host.equals("fb.watch")) return "";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(pageUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", DESKTOP_UA);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) return "";
            String type = conn.getContentType();
            if (type == null || !type.toLowerCase(Locale.US).contains("html")) return "";
            String html = readBounded(conn.getInputStream(), 512 * 1024);
            java.util.regex.Matcher tags = java.util.regex.Pattern
                .compile("(?is)<meta\\b[^>]*>").matcher(html);
            while (tags.find()) {
                String tag = tags.group();
                String property = htmlAttribute(tag, "property").toLowerCase(Locale.US);
                String name = htmlAttribute(tag, "name").toLowerCase(Locale.US);
                if (!property.equals("og:image") && !name.equals("og:image")
                        && !property.equals("og:image:url")) continue;
                String candidate = decodeHtml(htmlAttribute(tag, "content"));
                if (candidate.isEmpty()) continue;
                URL absolute = new URL(new URL(pageUrl), candidate);
                String protocol = absolute.getProtocol().toLowerCase(Locale.US);
                String mediaHost = absolute.getHost().toLowerCase(Locale.US);
                if (!"https".equals(protocol)) continue;
                if (isHostOrSubdomain(mediaHost, "fbcdn.net")
                        || isHostOrSubdomain(mediaHost, "facebook.com")) {
                    return absolute.toString();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    private static String htmlAttribute(String tag, String name) {
        java.util.regex.Matcher quoted = java.util.regex.Pattern
            .compile("(?is)\\b" + java.util.regex.Pattern.quote(name) + "\\s*=\\s*(['\\\"])(.*?)\\1")
            .matcher(tag);
        if (quoted.find()) return quoted.group(2).trim();
        java.util.regex.Matcher bare = java.util.regex.Pattern
            .compile("(?is)\\b" + java.util.regex.Pattern.quote(name) + "\\s*=\\s*([^\\s>]+)")
            .matcher(tag);
        return bare.find() ? bare.group(1).trim() : "";
    }

    private static String decodeHtml(String value) {
        return value.replace("&amp;", "&").replace("&quot;", "\"");
    }

    private static boolean isSafeHttpUrl(String value) {
        try {
            String protocol = new URL(value).getProtocol();
            return "http".equalsIgnoreCase(protocol) || "https".equalsIgnoreCase(protocol);
        } catch (Exception e) { return false; }
    }

    private static String readBounded(InputStream input, int maxBytes) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0, count;
            while (total < maxBytes && (count = in.read(buffer, 0, Math.min(buffer.length, maxBytes - total))) != -1) {
                out.write(buffer, 0, count);
                total += count;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Return the exact recognized public post URL as Referer, not just the platform home page.
     * CDN media URLs can validate the originating post path and query context.
     */
    public static String platformReferer(String url) {
        if (url == null || LinkLogic.platformName(url) == null
                || !LinkLogic.isValidHttpUrl(url)) return "";
        String value = url.trim();
        int fragment = value.indexOf('#');
        return fragment >= 0 ? value.substring(0, fragment) : value;
    }

    /** Full pipeline: extract first URL → redirect-resolve → canonical-page resolve → strip tracking. */
    public static String normalizeForExtractor(String rawInput) {
        String first = LinkLogic.cleanUrl(rawInput == null ? "" : rawInput);
        if (first.isEmpty()) return first;
        if (isFacebookProfileUrl(first)) return first;
        String resolved = needsRedirectResolution(first) ? resolveRedirects(first) : first;
        String sourcePlatform = LinkLogic.platformName(first);
        String resolvedPlatform = LinkLogic.platformName(resolved);
        if (sourcePlatform != null && resolvedPlatform != null
                && !sourcePlatform.equalsIgnoreCase(resolvedPlatform)) {
            return first;
        }
        // Short-link anti-bot redirects sometimes land on the TikTok homepage
        // with tracking query parameters. Keep the original vm/vt link so yt-dlp's
        // dedicated TikTokVMIE can perform its own canonical resolution.
        if ("TikTok".equalsIgnoreCase(sourcePlatform)
                && !isTikTokMediaUrl(resolved)) {
            return first;
        }
        if (isFacebookLoginUrl(resolved)) {
            String next = facebookNextUrl(resolved);
            if (!next.isEmpty() && !isFacebookLoginUrl(next) && !isFacebookProfileUrl(next)) {
                return stripTracking(next);
            }
            return first;
        }
        return stripTracking(resolved);
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "";
        }
    }
}
