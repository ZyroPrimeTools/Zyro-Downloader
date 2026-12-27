package com.zyro.downloader;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;
import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/** Local-only, credential-free diagnostics. Never uploads or reads cookie/header values. */
public final class DebugReport {
    private DebugReport() {}

    public static String create(Context context, String url, int formatCount,
            String formatSizes, String duration, String httpStatus, String errorClass,
            String outcome, String activeHandler, String pythonVersion,
            String ytDlpVersion, String curlCffiVersion, String jsRuntimeStatus) {
        JSONObject report = new JSONObject();
        try {
            report.put("schema_version", 2);
            report.put("runtime_self_check", RuntimeSelfCheck.collect(context));
            String timestamp = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(new Date());
            report.put("timestamp", timestamp);
            report.put("created_utc", timestamp);
            android.content.pm.PackageInfo packageInfo = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            report.put("app_version", packageInfo.versionName);
            report.put("versionCode", Build.VERSION.SDK_INT >= 28 ? packageInfo.getLongVersionCode() : packageInfo.versionCode);
            report.put("device_model", safe(Build.MANUFACTURER) + " " + safe(Build.MODEL));
            report.put("device", safe(Build.DEVICE));
            report.put("abi", Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0]);
            report.put("android_api", Build.VERSION.SDK_INT);
            report.put("android_release", Build.VERSION.RELEASE == null ? "unknown" : Build.VERSION.RELEASE);
            report.put("platform", platform(url));
            report.put("sanitized_url", sanitizeUrl(url));
            report.put("yt_dlp_version", safeVersion(ytDlpVersion));
            report.put("curl_cffi_version", safeVersion(curlCffiVersion));
            report.put("requested_request_handler", safe(YtDlpMediaEngine.lastRequestedHandler));
            report.put("actual_request_handler", safe(activeHandler));
            report.put("backend_enabled", new Prefs(context).useBackendWhenLocalFails());
            report.put("backend_configured", !new Prefs(context).backendUrl().trim().isEmpty());
            report.put("backend_status", safe(YtDlpMediaEngine.lastActiveHandler));
            report.put("active_request_handler", safe(activeHandler));
            report.put("provider_name", platform(url));
            report.put("direct_vs_ytdlp", safe(YtDlpMediaEngine.lastDirectVsYtdlp));
            // Export only the allow-listed format fields below.
            report.put("matched_format_id", safe(YtDlpMediaEngine.lastMatchedFormatId));
            report.put("fresh_url_resolved", YtDlpMediaEngine.lastFreshUrlResolved);
            report.put("extraction_stage", safe(YtDlpMediaEngine.lastExtractionStage));
            report.put("download_stage", safe(outcome));
            report.put("selected_format", selectedFormat());
            report.put("media_type", safe(YtDlpMediaEngine.lastMediaType));
            report.put("selected_format_descriptor", "redacted");
            report.put("sanitized_exact_error", safe(errorClass));
            report.put("error_class", safe(errorClass));
            report.put("output_filename", DiagnosticSanitizer.sanitize(YtDlpMediaEngine.lastOutputFilename));
            report.put("output_extension", safe(YtDlpMediaEngine.lastOutputExtension));
            report.put("downloaded_bytes", YtDlpMediaEngine.lastBytesWritten);
            report.put("bytes_written", YtDlpMediaEngine.lastBytesWritten);
            report.put("save_location", safe(YtDlpMediaEngine.lastSaveLocation));
            report.put("final_file_status", safe(YtDlpMediaEngine.lastFileStatus));
            report.put("file_exists", YtDlpMediaEngine.lastFileExists);
            report.put("file_size", YtDlpMediaEngine.lastFileSize);
            report.put("java_traceback_frames", tracebackFrames(YtDlpMediaEngine.lastTraceback, errorClass));
            report.put("provider_http_status", safe(
                !"unknown".equals(YtDlpMediaEngine.lastProviderHttpStatus)
                    ? YtDlpMediaEngine.lastProviderHttpStatus : httpStatus));
            report.put("fallback_attempts", new JSONArray());
            try {
                JSONObject pythonDiagnostics = new JSONObject(YtDlpMediaEngine.lastPythonDiagnosticsJson);
                report.put("extraction_stage", pythonDiagnostics.optString("extraction_stage", YtDlpMediaEngine.lastExtractionStage));
                String pythonFailure = pythonDiagnostics.optString("final_failure_reason", pythonDiagnostics.optString("message", ""));
                report.put("final_failure_reason", safe(
                    !"unknown".equals(YtDlpMediaEngine.lastFailureReason)
                        ? YtDlpMediaEngine.lastFailureReason : pythonFailure));
                JSONArray attempts = pythonDiagnostics.optJSONArray("fallback_attempts");
                if (attempts != null) report.put("fallback_attempts", attempts);
                JSONArray pythonFrames = pythonDiagnostics.optJSONArray("python_traceback_frames");
                report.put("python_traceback_frames", pythonFrames == null ? new JSONArray() : pythonFrames);
            } catch (Exception ignored) {
                report.put("python_traceback_frames", new JSONArray());
            }
            report.put("python_version", safeVersion(pythonVersion));
            report.put("js_runtime_status", safe(jsRuntimeStatus));
            report.put("format_count", formatCount < 0 ? "unknown" : formatCount);
            report.put("format_sizes", safe(formatSizes));
            report.put("duration_seconds", safe(duration));
            report.put("download_http_status", safe(
                !"unknown".equals(YtDlpMediaEngine.lastDownloadHttpStatus)
                    ? YtDlpMediaEngine.lastDownloadHttpStatus : httpStatus));
            report.put("error_class", safe(errorClass));
            report.put("traceback_frames", tracebackFrames(YtDlpMediaEngine.lastTraceback, errorClass));
            report.put("outcome", safe(outcome));
            report.put("redaction", "No cookies, tokens, authorization headers, request headers, or URL query parameters are collected.");
        } catch (Exception error) {
            throw new IllegalStateException("Debug report generation failed: "
                + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()), error);
        }
        return DiagnosticSanitizer.sanitize(report.toString());
    }

    private static JSONObject selectedFormat() {
        JSONObject selected = new JSONObject();
        try {
            JSONObject source = new JSONObject(YtDlpMediaEngine.lastSelectedFormatDescriptorJson);
            String[] keys = {"format_id", "container", "ext", "resolution", "quality", "height", "width",
                "vcodec", "acodec", "codec", "media_type"};
            for (String key : keys) {
                if (!source.has(key)) continue;
                Object value = source.opt(key);
                if (value instanceof Number || value instanceof Boolean) selected.put(key, value);
                else selected.put(key, safe(value == null ? "unknown" : String.valueOf(value)));
            }
        } catch (Exception ignored) { }
        try {
            String matched = YtDlpMediaEngine.lastMatchedFormatId;
            if (matched != null && !matched.trim().isEmpty() && !"unknown".equalsIgnoreCase(matched)) {
                selected.put("format_id", safe(matched));
            }
        } catch (Exception ignored) { }
        return selected;
    }

    private static String finalFileStatus(String outcome) {
        String value = outcome == null ? "" : outcome.toLowerCase(Locale.US);
        if (value.contains("cancel")) return "cancelled";
        if (value.contains("success") || value.contains("saved")) return "saved";
        if (value.contains("fail") || value.contains("error")) return "failed";
        return "unknown";
    }

    private static String safeVersion(String value) {
        if (value == null) return "unknown";
        String version = value.trim();
        return version.matches("[0-9][0-9A-Za-z.+_-]{0,79}") ? version : "unknown";
    }

    private static String safe(String value) {
        return value == null || value.trim().isEmpty() ? "unknown" : DiagnosticSanitizer.sanitize(value.length() > 500 ? value.substring(0, 500) : value);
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


    /** Extract only structural frame metadata; never include source lines, locals, or arguments. */
    private static JSONArray tracebackFrames(String trace, String errorClass) {
        JSONArray frames = new JSONArray();
        String type = safe(errorClass);
        String module = "unknown";
        int dot = type.lastIndexOf('.');
        if (dot > 0) module = type.substring(0, dot);
        Pattern javaFrame = Pattern.compile("at ([A-Za-z0-9_.$]+)\\(([^():]+):(\\d+)\\)");
        Pattern pythonFrame = Pattern.compile("File \\\"([^\\\"]+)\\\", line (\\d+), in ([^\\s]+)");
        String[] lines = (trace == null ? "" : trace).split("\\n");
        for (String line : lines) {
            Matcher jm = javaFrame.matcher(line);
            Matcher pm = pythonFrame.matcher(line);
            try {
                JSONObject frame = new JSONObject();
                if (jm.find()) {
                    String method = jm.group(1);
                    frame.put("file", jm.group(2));
                    frame.put("line", Integer.parseInt(jm.group(3)));
                    frame.put("func", method.substring(method.lastIndexOf('.') + 1));
                    frame.put("exception_type", type);
                    frame.put("exception_module", module);
                } else if (pm.find()) {
                    String path = pm.group(1).replace('\\', '/');
                    frame.put("file", path.substring(path.lastIndexOf('/') + 1));
                    frame.put("line", Integer.parseInt(pm.group(2)));
                    frame.put("func", pm.group(3));
                    frame.put("exception_type", type);
                    frame.put("exception_module", module);
                } else {
                    continue;
                }
                frames.put(frame);
                if (frames.length() >= 40) break;
            } catch (Exception ignored) { }
        }
        return frames;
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
