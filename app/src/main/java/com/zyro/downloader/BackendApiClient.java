package com.zyro.downloader;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Optional user-configured Tier-2 backend. Requests are sent only to an
 * explicitly configured public HTTP(S) origin. Redirects are disabled so a
 * backend cannot redirect the app to localhost, private networks or metadata
 * endpoints. The returned media is staged locally; DownloadService owns the
 * existing MediaStore completion path.
 */
public final class BackendApiClient {
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 60000;
    private static final int MAX_INFO_BYTES = 1024 * 1024;
    private static final long MAX_MEDIA_BYTES = 2L * 1024L * 1024L * 1024L;

    public static final class Result {
        public final File file;
        public final String extension;
        public final String mimeType;
        public final int httpStatus;
        Result(File file, String extension, String mimeType, int httpStatus) {
            this.file=file; this.extension=extension; this.mimeType=mimeType; this.httpStatus=httpStatus;
        }
    }

    private BackendApiClient() {}

    public static URI validateBaseUrl(String value) throws Exception {
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException("Backend API URL is empty.");
        URI uri = new URI(value.trim());
        String scheme = uri.getScheme();
        if (!("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme)))
            throw new IllegalArgumentException("Backend URL must use HTTP or HTTPS.");
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("Backend URL must be an origin or base path without credentials, query or fragment.");
        if (uri.getPort() < -1 || uri.getPort() > 65535) throw new IllegalArgumentException("Backend URL port is invalid.");
        rejectPrivateHost(uri.getHost());
        String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
        return new URI(scheme.toLowerCase(Locale.ROOT), null, uri.getHost(), uri.getPort(), path, null, null);
    }

    private static void rejectPrivateHost(String host) throws Exception {
        String h = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(h) || h.endsWith(".localhost") || h.endsWith(".local")
                || h.endsWith(".internal") || h.endsWith(".test") || h.equals("metadata.google.internal"))
            throw new IllegalArgumentException("Backend host resolves to a local or reserved name.");
        InetAddress[] addresses = InetAddress.getAllByName(host);
        if (addresses.length == 0) throw new IllegalArgumentException("Backend host did not resolve.");
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isMulticastAddress())
                throw new IllegalArgumentException("Backend host resolves to a private, loopback or reserved address.");
            byte[] raw = address.getAddress();
            if (raw.length == 16) {
                // Reject IPv6 unique-local fc00::/7 and IPv4-mapped private addresses.
                int first = raw[0] & 0xff;
                if ((first & 0xfe) == 0xfc) throw new IllegalArgumentException("Backend host resolves to a private IPv6 address.");
            }
        }
    }

    public static JSONObject info(String baseUrl, String mediaUrl, String apiKey) throws Exception {
        URI base = validateBaseUrl(baseUrl);
        if (mediaUrl == null || !mediaUrl.matches("(?i)^https?://.+"))
            throw new IllegalArgumentException("Media URL must use HTTP or HTTPS.");
        byte[] body = new JSONObject().put("url", mediaUrl).toString().getBytes(StandardCharsets.UTF_8);
        IOExceptionState last = new IOExceptionState();
        for (int attempt=0; attempt<2; attempt++) {
            HttpURLConnection connection = null;
            try {
                URL endpoint = base.resolve("api/info").toURL();
                connection = open(endpoint);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                addApiKey(connection, apiKey);
                connection.setFixedLengthStreamingMode(body.length);
                connection.getOutputStream().write(body);
                int status = connection.getResponseCode();
                if (status >= 500 && attempt == 0) continue;
                if (status < 200 || status >= 300) throw new java.io.IOException("Backend /api/info returned HTTP " + status + ".");
                try (InputStream in = connection.getInputStream()) {
                    byte[] bytes = readBounded(in, MAX_INFO_BYTES);
                    return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                }
            } catch (java.io.IOException error) {
                last.error = error;
                if (attempt == 1) throw error;
            } finally { if (connection != null) connection.disconnect(); }
        }
        throw last.error == null ? new java.io.IOException("Backend info request failed.") : last.error;
    }

    public static Result download(Context context, String baseUrl, String mediaUrl,
            String type, String quality, String apiKey, String suggestedName) throws Exception {
        if (!"video".equals(type) && !"audio".equals(type))
            throw new IllegalArgumentException("Backend media type must be video or audio.");
        URI base = validateBaseUrl(baseUrl);
        if (mediaUrl == null || !mediaUrl.matches("(?i)^https?://.+"))
            throw new IllegalArgumentException("Media URL must use HTTP or HTTPS.");
        String query = "url=" + enc(mediaUrl) + "&type=" + enc(type)
            + "&quality=" + enc(quality == null ? "" : quality);
        URL endpoint = base.resolve("api/download?" + query).toURL();
        File stage = YtDlpMediaEngine.stagingDir(context);
        String safe = LinkLogic.sanitizeFileName(suggestedName == null ? "zyro-backend-media" : suggestedName);
        if (safe.length() > 100) safe = safe.substring(0, 100);
        java.io.IOException last = null;
        for (int attempt=0; attempt<2; attempt++) {
            HttpURLConnection connection = null;
            File partial = new File(stage, "backend-" + System.nanoTime() + ".part");
            try {
                connection = open(endpoint);
                connection.setRequestMethod("GET");
                addApiKey(connection, apiKey);
                int status = connection.getResponseCode();
                if (status >= 500 && attempt == 0) continue;
                if (status < 200 || status >= 300)
                    throw new java.io.IOException("Backend /api/download returned HTTP " + status + ".");
                String mime = connection.getContentType();
                String ext = extensionFromResponse(connection, mime, type);
                long total = connection.getContentLengthLong();
                if (total > MAX_MEDIA_BYTES) throw new java.io.IOException("Backend media response exceeds the 2 GiB safety limit.");
                long written = 0;
                try (InputStream in = connection.getInputStream(); FileOutputStream out = new FileOutputStream(partial)) {
                    byte[] buffer = new byte[65536];
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        written += count;
                        if (written > MAX_MEDIA_BYTES) throw new java.io.IOException("Backend media response exceeded the 2 GiB safety limit.");
                        out.write(buffer, 0, count);
                    }
                    out.getFD().sync();
                }
                if (written <= 0 || !partial.isFile() || partial.length() <= 0)
                    throw new java.io.IOException("Backend returned an empty media response.");
                String outputName = safe;
                int dot = outputName.lastIndexOf('.');
                if (dot > 0) outputName = outputName.substring(0, dot);
                File finalFile = new File(stage, outputName + "." + ext);
                if (finalFile.exists()) finalFile = new File(stage, outputName + "-" + System.currentTimeMillis() + "." + ext);
                if (!partial.renameTo(finalFile)) throw new java.io.IOException("Could not finalize staged backend media.");
                return new Result(finalFile, ext, mime == null ? mimeFor(ext) : mime, status);
            } catch (java.io.IOException error) {
                last = error;
                if (attempt == 1) throw error;
            } finally {
                if (connection != null) connection.disconnect();
                if (partial.exists()) partial.delete();
            }
        }
        throw last == null ? new java.io.IOException("Backend media request failed.") : last;
    }

    private static HttpURLConnection open(URL url) throws Exception {
        // Revalidate on every request to reduce DNS-rebinding exposure.
        URI checked = validateBaseUrl(url.getProtocol() + "://" + url.getAuthority());
        rejectPrivateHost(checked.getHost());
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "*/*");
        connection.setRequestProperty("User-Agent", "ZyroDownloader/1.7.6-test9");
        return connection;
    }

    private static void addApiKey(HttpURLConnection connection, String apiKey) {
        if (apiKey != null && !apiKey.trim().isEmpty())
            connection.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
    }

    private static String extensionFromResponse(HttpURLConnection connection, String mime, String type) {
        String disposition = connection.getHeaderField("Content-Disposition");
        if (disposition != null) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(?i)filename\*?=(?:UTF-8''|\\\")?([^;\\\"]+)").matcher(disposition);
            if (matcher.find()) {
                String name = matcher.group(1).trim();
                int dot = name.lastIndexOf('.');
                if (dot >= 0) {
                    String ext = name.substring(dot + 1).replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
                    if (allowed(ext, type)) return ext;
                }
            }
        }
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (m.contains("webm")) return "webm";
        if (m.contains("matroska")) return "mkv";
        if (m.contains("mpeg")) return type.equals("audio") ? "mp3" : "mpg";
        if (m.contains("mp4") || m.contains("m4a")) return type.equals("audio") ? "m4a" : "mp4";
        if (m.contains("ogg")) return "ogg";
        if (m.contains("wav")) return "wav";
        return type.equals("audio") ? "m4a" : "mp4";
    }

    private static boolean allowed(String ext, String type) {
        return type.equals("audio")
            ? ("mp3".equals(ext)||"m4a".equals(ext)||"aac".equals(ext)||"ogg".equals(ext)||"opus".equals(ext)||"wav".equals(ext))
            : ("mp4".equals(ext)||"m4v".equals(ext)||"webm".equals(ext)||"mkv".equals(ext)||"mov".equals(ext)||"mpg".equals(ext));
    }

    private static String mimeFor(String ext) {
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("m4a".equals(ext)) return "audio/mp4";
        if ("webm".equals(ext)) return "video/webm";
        if ("mkv".equals(ext)) return "video/x-matroska";
        if ("ogg".equals(ext)||"opus".equals(ext)) return "audio/ogg";
        if ("wav".equals(ext)) return "audio/wav";
        return "video/mp4";
    }

    private static byte[] readBounded(InputStream input, int max) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count, total=0;
        while ((count=input.read(buffer))!=-1) {
            total += count;
            if (total > max) throw new java.io.IOException("Backend response exceeded the JSON size limit.");
            out.write(buffer,0,count);
        }
        return out.toByteArray();
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static final class IOExceptionState { java.io.IOException error; }
}
