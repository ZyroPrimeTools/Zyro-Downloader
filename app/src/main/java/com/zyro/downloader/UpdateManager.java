package com.zyro.downloader;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * In-app update checker / downloader / installer for direct APK distribution
 * outside Google Play. Feed: GitHub Releases API of this repository.
 *
 * Signing note: release APKs published to GitHub Releases MUST be signed with
 * the same keystore certificate as the installed app (this project uses
 * signing/zyro-debug.keystore for release builds), otherwise Android will
 * refuse the update with a signature-mismatch error.
 */
public final class UpdateManager {
    /** Single clean feed constant: latest GitHub Release of this repo. */
    public static final String UPDATE_FEED_URL =
        "https://api.github.com/repos/ZyroPrimeTools/Zyro-Downloader/releases/latest";
    private static final String PREFS = "zyro_update";
    private static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    public static final String AUTHORITY = "com.zyro.downloader.fileprovider";

    private UpdateManager() { }

    public static final class Release {
        public String versionName = "";
        public int versionCode = -1;
        public String apkUrl = "";
        public String sha256 = "";
        public long sizeBytes = -1;
        public String releaseNotes = "";
        public String htmlUrl = "";
    }

    public interface Callback {
        void onResult(Release release, boolean updateAvailable, String error);
    }

    public interface Progress {
        void onProgress(int percent, long downloaded, long total);
        void onDone(File apk, String error);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isOnline(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    public static int currentVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    public static String currentVersionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** True when an automatic (silent) check is due: max once every 6 hours. */
    public static boolean autoCheckDue(Context ctx) {
        long last = prefs(ctx).getLong("last_check", 0L);
        return System.currentTimeMillis() - last >= CHECK_INTERVAL_MS;
    }

    /** Clean up old downloaded update APKs (call on launch). */
    public static void cleanupOldUpdates(Context ctx) {
        try {
            File dir = updatesDir(ctx);
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f.isFile() && f.getName().startsWith("zyro_update_")) {
                    try { f.delete(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
    }

    public static File updatesDir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /**
     * Fetch the latest release from GitHub (background thread only).
     * Numeric versionCode comparison decides availability; the tag name
     * (vX.Y.Z) is parsed as a fallback when no version code is published.
     */
    public static Release fetchLatest(Context ctx) throws Exception {
        prefs(ctx).edit().putLong("last_check", System.currentTimeMillis()).apply();
        if (!isOnline(ctx)) throw new Exception("No internet connection.");
        HttpURLConnection conn = (HttpURLConnection) new URL(UPDATE_FEED_URL).openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("User-Agent", "ZyroDownloader-Android");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("Update server returned HTTP " + code + ".");
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) sb.append(new String(buf, 0, n, "UTF-8"));
            }
            JSONObject root = new JSONObject(sb.toString());
            Release rel = new Release();
            rel.htmlUrl = root.optString("html_url", "");
            String tag = root.optString("tag_name", "").trim();
            rel.versionName = tag.startsWith("v") || tag.startsWith("V") ? tag.substring(1) : tag;
            rel.releaseNotes = root.optString("body", "");
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "").toLowerCase(Locale.US);
                    if (!name.endsWith(".apk")) continue;
                    rel.apkUrl = a.optString("browser_download_url", "");
                    rel.sizeBytes = a.optLong("size", -1);
                    // Prefer a checksums asset when the release ships one.
                    if (name.contains("sha256") || name.contains("checksum")) continue;
                    break;
                }
                // Optional checksums.txt asset: "<sha256>  <filename>".
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "").toLowerCase(Locale.US);
                    if (!name.contains("sha256") && !name.contains("checksum")) continue;
                    String sum = readSmallText(a.optString("browser_download_url", ""));
                    if (!sum.isEmpty()) {
                        String first = sum.trim().split("\\s+")[0];
                        if (first.matches("[a-fA-F0-9]{64}")) rel.sha256 = first.toLowerCase(Locale.US);
                    }
                    break;
                }
            }
            rel.versionCode = versionCodeOf(rel.versionName);
            return rel;
        } finally {
            conn.disconnect();
        }
    }

    private static String readSmallText(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(10_000);
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return "";
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[4096];
                int n, total = 0;
                while (total < 65536 && (n = in.read(buf)) != -1) { total += n; sb.append(new String(buf, 0, n, "UTF-8")); }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** v1.6.2 -> 10602 style numeric code for tag-based comparison. */
    static int versionCodeOf(String versionName) {
        if (versionName == null) return -1;
        try {
            String[] p = versionName.trim().replaceAll("[^0-9.]", "").split("\\.");
            if (p.length == 0) return -1;
            int major = p.length > 0 ? Integer.parseInt(p[0]) : 0;
            int minor = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            int patch = p.length > 2 ? Integer.parseInt(p[2]) : 0;
            return major * 10000 + minor * 100 + patch;
        } catch (Exception e) {
            return -1;
        }
    }

    public static boolean isNewer(Context ctx, Release rel) {
        if (rel == null) return false;
        int cur = currentVersionCode(ctx);
        if (rel.versionCode > 0 && cur > 0) {
            // Our real versionCodes (13, 14, ...) and tag-derived codes live in
            // different scales; compare tag-derived codes on both sides so the
            // comparison stays numeric and consistent.
            int curTag = versionCodeOf(currentVersionName(ctx));
            if (curTag > 0) return rel.versionCode > curTag;
            return rel.versionCode > cur;
        }
        return false;
    }

    /** Silent background check used on launch; never throws to the UI. */
    public static void checkSilently(final Context ctx, final Callback callback) {
        new Thread(() -> {
            try {
                if (!isOnline(ctx)) { if (callback != null) callback.onResult(null, false, ""); return; }
                Release rel = fetchLatest(ctx);
                boolean newer = isNewer(ctx, rel);
                if (callback != null) callback.onResult(rel, newer, "");
            } catch (Exception e) {
                if (callback != null) callback.onResult(null, false, "");
            }
        }).start();
    }

    /**
     * Download the APK over HTTPS into cacheDir/updates/zyro_update_<version>.apk
     * with progress + cancellation, then verify size / SHA-256 / package.
     * Background thread only. Cancelling deletes the partial file.
     */
    public static File downloadApk(Context ctx, Release rel, final Progress progress,
                                   final java.util.concurrent.atomic.AtomicBoolean cancelled) throws Exception {
        if (rel == null || rel.apkUrl == null || !rel.apkUrl.toLowerCase(Locale.US).startsWith("https://")) {
            throw new Exception("Update download link is not secure (HTTPS required).");
        }
        File dir = updatesDir(ctx);
        String ver = rel.versionName.isEmpty() ? "latest" : rel.versionName;
        File out = new File(dir, "zyro_update_" + ver + ".apk");
        if (out.exists()) out.delete();
        HttpURLConnection conn = (HttpURLConnection) new URL(rel.apkUrl).openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", "ZyroDownloader-Android");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("Download failed (HTTP " + code + ").");
            long total = conn.getContentLengthLong();
            if (total <= 0 && rel.sizeBytes > 0) total = rel.sizeBytes;
            long done = 0;
            try (InputStream in = conn.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        try { os.close(); } catch (Exception ignored) { }
                        out.delete();
                        throw new Exception("cancelled");
                    }
                    os.write(buf, 0, n);
                    done += n;
                    if (progress != null) {
                        int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : -1;
                        progress.onProgress(pct, done, total);
                    }
                }
                os.flush();
            }
        } finally {
            conn.disconnect();
        }
        // Verify: exists, non-empty, expected size.
        if (!out.isFile() || out.length() <= 0) throw new Exception("Downloaded update file is empty.");
        if (rel.sizeBytes > 0 && out.length() != rel.sizeBytes) {
            out.delete();
            throw new Exception("Downloaded update size does not match. Please try again.");
        }
        // Verify SHA-256 when the release provides one.
        if (rel.sha256 != null && rel.sha256.matches("[a-fA-F0-9]{64}")) {
            String actual = sha256Hex(out);
            if (!rel.sha256.equalsIgnoreCase(actual)) {
                out.delete();
                throw new Exception("Update file failed its security check (SHA-256 mismatch). It was deleted.");
            }
        }
        // Verify package name + newer version inside the APK.
        PackageInfo info = ctx.getPackageManager().getPackageArchiveInfo(out.getAbsolutePath(), 0);
        if (info == null || info.packageName == null || !info.packageName.equals(ctx.getPackageName())) {
            out.delete();
            throw new Exception("Downloaded file is not a Zyro Downloader update. It was deleted.");
        }
        int apkTag = versionCodeOf(info.versionName);
        int curTag = versionCodeOf(currentVersionName(ctx));
        if (apkTag > 0 && curTag > 0 && apkTag <= curTag) {
            out.delete();
            throw new Exception("Downloaded version is not newer than the installed app.");
        }
        return out;
    }

    private static String sha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    /** True when this app may request package installs (Android 8+). */
    public static boolean canInstall(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            return ctx.getPackageManager().canRequestPackageInstalls();
        } catch (Exception e) {
            return true;
        }
    }

    /** Open the system "install unknown apps" page for this app. */
    public static void openInstallPermission(Context ctx) {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + ctx.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(fallback);
            } catch (Exception ignored) { }
        }
    }

    /** Launch the system installer for a verified APK via FileProvider. */
    public static void installApk(Context ctx, File apk) {
        Uri uri = FileProvider.getUriForFile(ctx, AUTHORITY, apk);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(intent);
    }
}
