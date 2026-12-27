package com.zyro.downloader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.File;

/** Safe startup and support diagnostics for the Android media runtime. */
public final class RuntimeSelfCheck {
    public interface Listener { void onComplete(String reportJson); }

    private static volatile String lastReport = "";

    private RuntimeSelfCheck() { }

    public static void runAtStartup(Context context) {
        runAsync(context, null);
    }

    public static void runAsync(Context context, Listener listener) {
        Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            String report = collect(app).toString();
            lastReport = report;
            if (listener != null) {
                new Handler(Looper.getMainLooper()).post(() -> listener.onComplete(report));
            }
        }, "zyro-runtime-selfcheck");
        worker.setDaemon(true);
        worker.start();
    }

    public static String lastReport() { return lastReport; }

    public static String summary() { return summaryText(lastReport); }

    public static String componentDetailsText(String json) {
        if (json == null || json.trim().isEmpty()) return "Component details pending";
        try {
            JSONObject report = new JSONObject(json);
            JSONObject components = report.optJSONObject("components");
            if (components == null) return "Component details unavailable";
            StringBuilder out = new StringBuilder();
            java.util.Iterator<String> keys = components.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject item = components.optJSONObject(key);
                if (item == null) continue;
                if (out.length() > 0) out.append('\n');
                out.append(key).append("  •  ")
                    .append(item.optString("status", "UNKNOWN"))
                    .append("  •  ").append(item.optString("detail", ""));
            }
            return out.length() == 0 ? "No runtime components reported" : out.toString();
        } catch (Exception ignored) {
            return "Component details unavailable";
        }
    }

    public static String componentDetails() { return componentDetailsText(lastReport); }


    public static String summaryText(String json) {
        if (json == null || json.trim().isEmpty()) return "Runtime self-check pending";
        try {
            JSONObject report = new JSONObject(json);
            return report.optString("overall", "UNKNOWN") + "  •  "
                + report.optInt("pass_count", 0) + " PASS  •  "
                + report.optInt("fail_count", 0) + " FAIL  •  "
                + report.optInt("optional_count", 0) + " OPTIONAL";
        } catch (Exception ignored) {
            return "Runtime self-check unavailable";
        }
    }

    public static JSONObject collect(Context context) {
        JSONObject report = new JSONObject();
        JSONObject checks = new JSONObject();
        JSONObject runtime = new JSONObject();
        try {
            String runtimeJson = YtDlpMediaEngine.runtimeDiagnostics(context);
            runtime = new JSONObject(runtimeJson == null ? "{}" : runtimeJson);
        } catch (Exception error) {
            put(checks, "python", "FAIL", error.getClass().getSimpleName());
            put(checks, "yt_dlp", "FAIL", "Python runtime did not initialize");
            put(checks, "curl_cffi", "FAIL", "Python runtime did not initialize");
            put(checks, "qjs", "FAIL", "qjs runtime diagnostics unavailable");
        }

        if (!checks.has("python")) {
            String python = runtime.optString("python_version", "");
            put(checks, "python", python.isEmpty() ? "FAIL" : "PASS",
                python.isEmpty() ? "Python version unavailable" : python);
        }
        if (!checks.has("yt_dlp")) {
            String version = runtime.optString("yt_dlp_version", "");
            boolean ok = !version.isEmpty() && !version.startsWith("unavailable");
            put(checks, "yt_dlp", ok ? "PASS" : "FAIL", ok ? version : "yt-dlp version unavailable");
        }
        if (!checks.has("curl_cffi")) {
            boolean ok = runtime.optBoolean("curl_cffi_available")
                && runtime.optBoolean("curl_cffi_native_loaded")
                && runtime.optBoolean("curl_cffi_handler_registered")
                && "curl_cffi".equals(runtime.optString("actual_request_handler"));
            put(checks, "curl_cffi", ok ? "PASS" : "FAIL",
                ok ? runtime.optString("curl_cffi_version", "loaded") : "Native handler/transport unavailable");
        }

        String qjsPath = runtime.optString("qjs_path", "");
        File qjsFile = qjsPath.isEmpty() ? null : new File(qjsPath);
        boolean qjsReady = runtime.optBoolean("qjs_smoke_test")
            && qjsFile != null && qjsFile.isFile() && qjsFile.canExecute();
        String qjsDetail = qjsReady
            ? "QuickJS executable verified • " + runtime.optString("qjs_version", "QuickJS CLI verified")
                + " • " + qjsPath
            : runtime.optString("qjs_smoke_error", "");
        if (!qjsReady && !runtime.optString("qjs_install_error", "").isEmpty()) {
            qjsDetail = "QuickJS install failed: " + runtime.optString("qjs_install_error");
        }
        if (qjsDetail.isEmpty()) {
            qjsDetail = qjsPath.isEmpty() ? "qjs executable not found"
                : (!qjsFile.isFile() || !qjsFile.canExecute()
                    ? "qjs executable is missing or not executable"
                    : "qjs --version failed (exit "
                        + runtime.optInt("qjs_smoke_exit_code", -1) + ")");
        }
        if (!checks.has("qjs")) put(checks, "qjs", qjsReady ? "PASS" : "FAIL", qjsDetail);

        boolean ffmpeg = classAvailable("com.arthenica.ffmpegkit.FFmpegKit");
        boolean ffprobe = classAvailable("com.arthenica.ffmpegkit.FFprobeKit");
        put(checks, "ffmpeg", ffmpeg ? "PASS" : "FAIL",
            ffmpeg ? "FFmpegKit bundled" : "FFmpegKit class unavailable");
        put(checks, "ffprobe", ffprobe ? "PASS" : "FAIL",
            ffprobe ? "FFprobeKit bundled" : "FFprobeKit class unavailable");
        boolean dashMerge = ffmpeg && "ffmpegkit".equals(runtime.optString("ffmpeg_merge_backend"));
        put(checks, "dash_merge", dashMerge ? "PASS" : "FAIL",
            dashMerge ? "yt-dlp DASH merger bridged to FFmpegKit" :
                runtime.optString("ffmpeg_merge_backend_error", "FFmpegKit merger bridge unavailable"));

        String aria2 = runtime.optString("aria2c_path", "");
        put(checks, "aria2c", aria2.isEmpty() ? "NOT_USED" : "PASS",
            aria2.isEmpty() ? "External aria2c downloader is not configured" : "External aria2c available");

        boolean storage = context.getFilesDir().canWrite() && context.getCacheDir().canWrite();
        put(checks, "storage", storage ? "PASS" : "FAIL",
            storage ? "Private files/cache directories writable" : "Private app storage is not writable");

        File stage = YtDlpMediaEngine.stagingDir(context);
        File temp = YtDlpMediaEngine.tempDir(context);
        boolean workReady = stage.isDirectory() && stage.canWrite()
            && temp.isDirectory() && temp.canWrite();
        put(checks, "working_directory", workReady ? "PASS" : "FAIL",
            workReady ? "Private staging/temp directories writable"
                : "Private staging/temp directory unavailable or not writable");

        if (android.os.Build.VERSION.SDK_INT >= 29) {
            put(checks, "public_storage", "PASS",
                "Scoped Downloads MediaStore available; Download/Zyro/<type>");
        } else {
            boolean granted = context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
            put(checks, "public_storage", granted ? "PASS" : "OPTIONAL",
                granted ? "Legacy public Downloads permission granted"
                    : "Android 7–9 requests WRITE_EXTERNAL_STORAGE before first save");
        }

        File legacy = new File(context.getFilesDir(), "platform-cookies.txt");
        boolean hasSession = PlatformSessionManager.hasAnySession(context)
            || (legacy.isFile() && legacy.length() > 0);
        put(checks, "cookies_session", hasSession ? "PASS" : "OPTIONAL",
            hasSession ? "Private platform session available" : "Anonymous public-link mode; no private session saved");

        File database = context.getDatabasePath("zyro.db");
        File parent = database.getParentFile();
        boolean queueStorage = parent != null && parent.canWrite();
        put(checks, "sqlite_queue", queueStorage ? "PASS" : "FAIL",
            queueStorage ? "SQLite queue storage writable" : "SQLite queue storage unavailable");

        int pass = 0, fail = 0, optional = 0;
        java.util.Iterator<String> keys = checks.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            String status = checks.optJSONObject(key).optString("status", "FAIL");
            if ("PASS".equals(status)) pass++;
            else if ("FAIL".equals(status)) fail++;
            else optional++;
        }
        try {
            report.put("schema_version", 1);
            report.put("checked_at_ms", System.currentTimeMillis());
            report.put("overall", fail == 0 ? "PASS" : "DEGRADED");
            report.put("pass_count", pass);
            report.put("fail_count", fail);
            report.put("optional_count", optional);
            report.put("components", checks);
            JSONObject versions = new JSONObject();
            versions.put("python", runtime.optString("python_version", "unknown"));
            versions.put("yt_dlp", runtime.optString("yt_dlp_version", "unknown"));
            versions.put("curl_cffi", runtime.optString("curl_cffi_version", "unknown"));
            versions.put("yt_dlp_ejs", runtime.optString("yt_dlp_ejs_version", "unknown"));
            versions.put("js_runtime", runtime.optString("js_runtime", "unavailable"));
            versions.put("qjs_smoke_test", runtime.optBoolean("qjs_smoke_test"));
            versions.put("storage_api", android.os.Build.VERSION.SDK_INT >= 29
                ? "MediaStore scoped storage" : "Legacy public Downloads");
            report.put("versions", versions);
        } catch (Exception ignored) { }
        return report;
    }

    private static void put(JSONObject target, String name, String status, String detail) {
        try {
            JSONObject item = new JSONObject();
            item.put("status", status);
            item.put("detail", detail == null ? "" : detail);
            target.put(name, item);
        } catch (Exception ignored) { }
    }

    private static boolean classAvailable(String name) {
        try { Class.forName(name); return true; }
        catch (Throwable ignored) { return false; }
    }
}
