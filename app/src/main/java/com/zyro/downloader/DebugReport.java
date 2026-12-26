package com.zyro.downloader;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local-only, credential-free diagnostics. Never uploads or reads cookie/header values. */
public final class DebugReport {
    private DebugReport() {}

    public static String create(Context context, String url, int formatCount,
            String formatSizes, String duration, String httpStatus, String errorClass,
            String outcome, String activeHandler, String pythonVersion,
            String ytDlpVersion, String curlCffiVersion, String jsRuntimeStatus) {
        JSONObject report = new JSONObject();
        try {
            report.put("schema_version", 1);
            report.put("created_utc", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(new Date()));
            report.put("app_version", context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName);
            report.put("android_api", Build.VERSION.SDK_INT);
            report.put("android_release", Build.VERSION.RELEASE == null ? "unknown" : Build.VERSION.RELEASE);
            report.put("abi", Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0]);
            report.put("platform", platform(url));
            report.put("sanitized_url", sanitizeUrl(url));
            report.put("yt_dlp_version", safe(ytDlpVersion));
            report.put("curl_cffi_version", safe(curlCffiVersion));
            report.put("active_request_handler", safe(activeHandler));
            report.put("python_version", safe(pythonVersion));
            report.put("js_runtime_status", safe(jsRuntimeStatus));
            report.put("format_count", formatCount < 0 ? "unknown" : formatCount);
            report.put("format_sizes", safe(formatSizes));
            report.put("duration_seconds", safe(duration));
            report.put("download_http_status", safe(httpStatus));
            report.put("error_class", safe(errorClass));
            report.put("outcome", safe(outcome));
            report.put("redaction", "No cookies, tokens, authorization headers, request headers, or URL query parameters are collected.");
        } catch (Exception ignored) { }
        return report.toString(2);
    }

    private static String safe(String value) {
        return value == null || value.trim().isEmpty() ? "unknown" : value.length() > 500 ? value.substring(0, 500) : value;
    }

    private static String platform(String value) {
        try {
            String host = new URI(value).getHost();
            if (host == null) return "unknown";
            host = host.toLowerCase(Locale.US);
            if (host.contains("youtube") || host.equals("youtu.be")) return "YouTube";
            if (host.contains("instagram")) return "Instagram";
            if (host.contains("tiktok")) return "TikTok";
            if (host.contains("facebook") || host.equals("fb.watch")) return "Facebook";
            if (host.contains("snapchat")) return "Snapchat";
            if (host.contains("threads")) return "Threads";
            if (host.contains("twitter") || host.equals("x.com")) return "X";
        } catch (Exception ignored) { }
        return "Other";
    }

    /** Keep a useful host/path identifier, but never preserve query, fragment, or token-like path segments. */
    public static String sanitizeUrl(String value) {
        try {
            URI uri = new URI(value);
            String host = uri.getHost();
            if (host == null) return "unavailable";
            StringBuilder path = new StringBuilder();
            String raw = uri.getPath();
            if (raw != null) {
                String[] parts = raw.split("/");
                int kept = 0;
                for (String part : parts) {
                    if (part.isEmpty()) continue;
                    if (part.length() > 48 || Pattern.matches("(?i).*(token|auth|session|secret|sig|key).*", part)) part = "[redacted]";
                    if (kept++ >= 5) break;
                    path.append('/').append(part.replaceAll("[^A-Za-z0-9._~-]", "_"));
                }
            }
            return (uri.getScheme() == null ? "https" : uri.getScheme()) + "://" + host.toLowerCase(Locale.US) + path;
        } catch (Exception ignored) {
            return "unavailable";
        }
    }

    public static Uri save(Context context, String json) throws Exception {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "zyro-debug-" + stamp + ".json";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Zyro/logs");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            ContentResolver resolver = context.getContentResolver();
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("Could not create report in Download/Zyro/logs.");
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("Could not open report output.");
                out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return uri;
        }
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File dir = new File(new File(downloads, "Zyro"), "logs");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Could not create private logs folder.");
        File file = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return Uri.fromFile(file);
    }
}
