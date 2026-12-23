package com.zyro.downloader;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Conservative public-page adapter. It only follows media URLs explicitly exposed
 * in public HTML metadata/markup; it does not log in, execute site JavaScript,
 * scrape private APIs, defeat signatures, or bypass DRM/access controls.
 */
public final class ProviderResolver {
    public static final class Resolution {
        public final String provider;
        public final String mediaUrl;
        public final String title;
        public final String thumbnail;
        public final String reason;
        Resolution(String p, String u, String t, String image, String why) {
            provider=p; mediaUrl=u; title=t; thumbnail=image; reason=why;
        }
        public boolean found() { return mediaUrl != null && !mediaUrl.isEmpty(); }
    }
    private static final int MAX_HTML = 1024 * 1024;
    private static final Pattern META = Pattern.compile("(?is)<meta\\b([^>]+)>");
    private static final Pattern ATTR = Pattern.compile("(?is)([a-z_:][-a-z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    private static final Pattern VIDEO = Pattern.compile("(?is)<(?:video|source)\\b([^>]+)>");
    private static final Pattern JSON_CONTENT = Pattern.compile("(?is)[\"']contentUrl[\"']\\s*:\\s*[\"']([^\"']+)[\"']");
    private static final Pattern TITLE = Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title>");

    private ProviderResolver() {}

    public static Resolution resolve(String pageUrl, String provider) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(pageUrl).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(12000); c.setReadTimeout(15000);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 ZyroDownloader/1.2");
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return no(provider, "The platform page could not be opened (HTTP " + code + "). The link may have expired or the platform may be blocking automated access right now.");
            String ct = c.getContentType();
            if (ct != null && !ct.toLowerCase(Locale.US).contains("html") && !ct.toLowerCase(Locale.US).contains("xhtml")) {
                return no(provider, "The platform URL did not return a public media page.");
            }
            String html = readBounded(c.getInputStream(), MAX_HTML);
            return parse(pageUrl, provider, html);
        } catch (Exception e) {
            return no(provider, "The platform page could not be read right now. Check your connection and try again, or paste a direct media link.");
        } finally { if (c != null) c.disconnect(); }
    }

    public static Resolution parse(String pageUrl, String provider, String html) {
        String title = "";
        Matcher tm = TITLE.matcher(html);
        if (tm.find()) title = clean(tm.group(1));
        String thumbnail = "";
        List<String> candidates = new ArrayList<>();
        Set<String> typedCandidates = new LinkedHashSet<>();
        String declaredVideoType = "";
        Matcher mm = META.matcher(html);
        while (mm.find()) {
            java.util.Map<String,String> a = attrs(mm.group(1));
            String key = first(a, "property", "name", "itemprop").toLowerCase(Locale.US);
            String value = first(a, "content");
            if (value.isEmpty()) continue;
            if (key.equals("og:title") || key.equals("twitter:title")) { if (title.isEmpty()) title=clean(value); }
            if (key.equals("og:image") || key.equals("og:image:secure_url") || key.equals("twitter:image")) { if (thumbnail.isEmpty()) thumbnail=absolute(pageUrl, value); }
            if (key.equals("og:video:type") || key.equals("twitter:player:stream:content_type")) declaredVideoType = value.toLowerCase(Locale.US);
            if (key.equals("og:video:secure_url") || key.equals("og:video") || key.equals("twitter:player:stream") || key.equals("media:content") || key.equals("contenturl")) candidates.add(value);
        }
        Matcher vm = VIDEO.matcher(html);
        while (vm.find()) {
            java.util.Map<String,String> a = attrs(vm.group(1));
            String src = first(a, "src");
            String type = first(a, "type").toLowerCase(Locale.US);
            if (!src.isEmpty() && (type.startsWith("video/") || type.startsWith("audio/") || type.startsWith("application/vnd.apple.mpegurl") || looksLikeMedia(src))) {
                candidates.add(src);
                if (type.startsWith("video/") || type.startsWith("audio/") || type.startsWith("application/vnd.apple.mpegurl")) typedCandidates.add(src);
            }
        }
        Matcher jm = JSON_CONTENT.matcher(html);
        while (jm.find()) candidates.add(jm.group(1));
        boolean typedMeta = declaredVideoType.startsWith("video/") || declaredVideoType.startsWith("audio/")
            || declaredVideoType.startsWith("application/vnd.apple.mpegurl") || declaredVideoType.contains("dash+xml");
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : candidates) {
            String u = absolute(pageUrl, raw);
            if (u.isEmpty() || u.equals(pageUrl) || !safeHttp(u)
                    || (!looksLikeMedia(u) && !typedCandidates.contains(raw) && !typedMeta)) continue;
            unique.add(u);
        }
        if (!unique.isEmpty()) return new Resolution(provider, unique.iterator().next(), title, thumbnail, "");
        return new Resolution(provider, "", title, thumbnail,
            "No downloadable media was found on this page. The platform may not expose a public media link for this post, or it may need a fresh copy of the link. Try the platform extractor, or paste a direct media/HLS/DASH link.");
    }

    private static Resolution no(String p, String why) { return new Resolution(p, "", "", "", why); }
    private static String readBounded(InputStream in, int max) throws Exception {
        try (InputStream input=in; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192]; int n, total=0;
            while (total<max && (n=input.read(b, 0, Math.min(b.length, max-total)))!=-1) { total+=n; out.write(b,0,n); }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
    private static java.util.Map<String,String> attrs(String s) {
        java.util.Map<String,String> m=new java.util.HashMap<>(); Matcher a=ATTR.matcher(s);
        while(a.find()) m.put(a.group(1).toLowerCase(Locale.US), firstNonNull(a.group(2),a.group(3),a.group(4)));
        return m;
    }
    private static String first(java.util.Map<String,String> m, String... keys) { for(String k:keys){String v=m.get(k);if(v!=null&&!v.isEmpty())return v;}return ""; }
    private static String firstNonNull(String... s) { for(String v:s)if(v!=null)return v;return ""; }
    private static String absolute(String base, String raw) {
        String s=decode(clean(raw)).replace("\\/", "/").replace("&amp;", "&");
        if (s.startsWith("//")) s="https:"+s;
        try { return new URL(new URL(base), s).toString(); } catch(Exception e) { return ""; }
    }
    private static boolean safeHttp(String s) { try { String p=new URL(s).getProtocol(); return p.equalsIgnoreCase("http")||p.equalsIgnoreCase("https"); } catch(Exception e){return false;} }
    private static boolean looksLikeMedia(String s) {
        String x=s.toLowerCase(Locale.US); int q=x.indexOf('?'); if(q>=0)x=x.substring(0,q); int h=x.indexOf('#');if(h>=0)x=x.substring(0,h);
        return x.matches(".*\\.(mp4|m4v|mov|webm|mkv|mp3|m4a|aac|wav|flac|ogg|opus|m3u8|mpd|ts)(\\?.*)?$");
    }
    private static String clean(String s) { return decode(s==null?"":s.replaceAll("(?is)<[^>]+>", " ")).trim(); }
    private static String decode(String s) { return s.replace("&quot;","\"").replace("&#39;","'").replace("&apos;","'").replace("&amp;","&").replace("&lt;","<").replace("&gt;",">").replace("\\u0026","&").replace("\\u003d","=").replace("\\u002F","/"); }
}
