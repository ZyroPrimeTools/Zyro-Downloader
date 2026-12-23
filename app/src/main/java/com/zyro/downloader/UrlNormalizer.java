package com.zyro.downloader;

import java.net.HttpURLConnection;
import java.net.URL;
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
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";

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

    /** True for hosts whose short/share URLs must be redirect-resolved first. */
    public static boolean needsRedirectResolution(String url) {
        if (url == null) return false;
        String h = hostOf(url).toLowerCase(Locale.US);
        return h.equals("fb.watch") || h.endsWith("facebook.com")
            || h.equals("vt.tiktok.com") || h.equals("vm.tiktok.com") || h.endsWith("tiktok.com")
            || h.equals("youtu.be");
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
                    if (next.equals(current)) break;
                    current = next;
                    continue;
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

    /** Full pipeline: extract first URL → (optional) redirect-resolve → strip tracking. */
    public static String normalizeForExtractor(String rawInput) {
        String first = LinkLogic.cleanUrl(rawInput == null ? "" : rawInput);
        if (first.isEmpty()) return first;
        if (isFacebookProfileUrl(first)) return first;
        String resolved = needsRedirectResolution(first) ? resolveRedirects(first) : first;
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
