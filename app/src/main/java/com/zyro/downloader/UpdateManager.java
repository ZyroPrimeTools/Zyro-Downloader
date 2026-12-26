package com.zyro.downloader;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * In-app update checker / installer for direct APK distribution outside
 * Google Play. Feed: GitHub Releases API of this repository.
 *
 * Downloads run through the Android system DownloadManager: they continue in
 * the background while the user uses other apps, show in the system download
 * notification and the system Downloads app, and land in
 * Download/Zyro/Updates/ so the APK can also be installed offline later.
 * Completion is verified (size, SHA-256 when published, package + version)
 * before anything is handed to the system installer.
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
    /** Public folder that keeps downloaded update APKs for offline install. */
    public static final String UPDATE_RELATIVE_DIR = Environment.DIRECTORY_DOWNLOADS + "/Zyro/Updates";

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

    /** Download lifecycle events for the in-app update status area. */
    public interface Listener {
        void onStarted(String versionName);
        void onProgress(int percent, long downloaded, long total);
        void onComplete(String versionName, Uri apkUri);
        void onFailed(String versionName, String message);
    }

    private static volatile Listener listener;
    private static volatile long activeDownloadId = -1;
    private static volatile String activeVersion = "";
    private static volatile String activeApkUrl = "";
    private static volatile long activeExpectedSize = -1;
    private static volatile String activeSha256 = "";
    private static volatile String lastStartError = "";
    private static BroadcastReceiver completionReceiver;
    private static ScheduledExecutorService poller;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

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

    /** File name used for the downloaded update APK in Download/Zyro/Updates. */
    public static String apkFileName(String versionName) {
        String ver = versionName == null || versionName.trim().isEmpty()
            ? "latest" : versionName.trim().replaceAll("[^0-9A-Za-z._-]", "_");
        return "Zyro-Downloader-v" + ver + ".apk";
    }

    public static DownloadManager downloadManager(Context ctx) {
        return (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
    }

    /** Id of the currently tracked update download, or -1 when idle. */
    public static long activeDownloadId() { return activeDownloadId; }

    /** Version of the update being downloaded, or "" when idle. */
    public static String activeVersion() { return activeVersion == null ? "" : activeVersion; }

    /** Last actionable reason an update download could not be queued. */
    public static String lastStartError() { return lastStartError == null ? "" : lastStartError; }

    /** Attach (or replace) the UI listener for download events. */
    public static void setListener(Listener l) { listener = l; }

    private static void notifyStarted(final String ver) {
        final Listener l = listener;
        if (l != null) mainHandler.post(() -> l.onStarted(ver));
    }

    private static void notifyProgress(final int pct, final long done, final long total) {
        final Listener l = listener;
        if (l != null) mainHandler.post(() -> l.onProgress(pct, done, total));
    }

    private static void notifyComplete(final String ver, final Uri uri) {
        final Listener l = listener;
        if (l != null) mainHandler.post(() -> l.onComplete(ver, uri));
    }

    private static void notifyFailed(final String ver, final String msg) {
        final Listener l = listener;
        if (l != null) mainHandler.post(() -> l.onFailed(ver, msg));
    }

    /**
     * Start (or resume tracking) the system DownloadManager download of the
     * release APK into Download/Zyro/Updates/. Returns the download id, or
     * -1 when the link is not HTTPS. Safe to call again for the same version:
     * an existing running/failed download is resumed instead of duplicated.
     */
    public static long startDownload(Context ctx, Release rel) {
        lastStartError = "";
        if (rel == null || rel.apkUrl == null
                || !rel.apkUrl.toLowerCase(Locale.US).startsWith("https://")) {
            lastStartError = "The update link is missing or is not a secure HTTPS link.";
            return -1;
        }
        try {
            DownloadManager dm = downloadManager(ctx);
            if (dm == null) {
                lastStartError = "Android Download Manager is unavailable. Enable it in system apps, then try again.";
                return -1;
            }
            String ver = rel.versionName == null ? "" : rel.versionName.trim();
            // Already running for this version? Just re-attach tracking.
            if (activeDownloadId > 0 && ver.equals(activeVersion)) {
                ensureTracking(ctx);
                notifyStarted(ver);
                pollNow(ctx);
                return activeDownloadId;
            }
            if (activeDownloadId > 0 && !ver.equals(activeVersion)) {
                lastStartError = "Another Zyro update download is already being tracked. Cancel or finish it before starting a different version.";
                return -1;
            }
            String fileName = apkFileName(ver);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(rel.apkUrl));
            req.setTitle("Zyro Downloader v" + ver);
            req.setDescription("App update download");
            req.setMimeType("application/vnd.android.package-archive");
            // GitHub release asset API redirects to a signed binary URL when
            // requested as octet-stream. Avoid the browser download endpoint.
            req.addRequestHeader("Accept", "application/octet-stream");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setAllowedOverMetered(true);
            req.setAllowedOverRoaming(true);
            // The first argument is a standard Environment directory type, not a relative path.
            // Passing "Download/Zyro/Updates" here can throw on Android 10+ and crash the app.
            if (Build.VERSION.SDK_INT < 29) {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "Zyro/Updates");
                if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
                    lastStartError = "Could not create Download/Zyro/Updates. Check available storage and folder access.";
                    return -1;
                }
            }
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                "Zyro/Updates/" + fileName);
            long id = dm.enqueue(req);
            activeDownloadId = id;
            activeVersion = ver;
            activeApkUrl = rel.apkUrl;
            activeExpectedSize = rel.sizeBytes;
            activeSha256 = rel.sha256 == null ? "" : rel.sha256;
            prefs(ctx.getApplicationContext()).edit()
                .putLong("dl_id", id)
                .putString("dl_version", ver)
                .putString("dl_url", rel.apkUrl)
                .putLong("dl_size", rel.sizeBytes)
                .putString("dl_sha256", activeSha256)
                .apply();
            ensureTracking(ctx);
            notifyStarted(ver);
            pollNow(ctx);
            return id;
        } catch (Exception e) {
            lastStartError = "Could not start the update download: " + safeMessage(e);
            return -1;
        }
    }

    private static String safeMessage(Exception e) {
        String message = e == null ? null : e.getMessage();
        if (message == null || message.trim().isEmpty()) return e == null ? "unknown system error" : e.getClass().getSimpleName();
        return message.length() > 140 ? message.substring(0, 140) : message;
    }

    /** Re-attach to a download persisted from a previous app session. */
    public static void resumeTrackedDownload(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx.getApplicationContext());
            long id = p.getLong("dl_id", -1);
            if (id <= 0) return;
            activeDownloadId = id;
            activeVersion = p.getString("dl_version", "");
            activeApkUrl = p.getString("dl_url", "");
            activeExpectedSize = p.getLong("dl_size", -1);
            activeSha256 = p.getString("dl_sha256", "");
            ensureTracking(ctx);
            pollNow(ctx);
        } catch (Exception ignored) { }
    }

    /** Cancel the tracked download in DownloadManager and forget it. */
    public static void cancelDownload(Context ctx) {
        try {
            if (activeDownloadId > 0) {
                DownloadManager dm = downloadManager(ctx);
                if (dm != null) dm.remove(activeDownloadId);
            }
        } catch (Exception ignored) { }
        String ver = activeVersion;
        clearActive(ctx);
        notifyFailed(ver, "cancelled");
    }

    private static void clearActive(Context ctx) {
        activeDownloadId = -1;
        activeVersion = "";
        activeApkUrl = "";
        activeExpectedSize = -1;
        activeSha256 = "";
        stopTracking(ctx);
        try {
            prefs(ctx.getApplicationContext()).edit()
                .remove("dl_id").remove("dl_version").remove("dl_url")
                .remove("dl_size").remove("dl_sha256").apply();
        } catch (Exception ignored) { }
    }

    private static void ensureTracking(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (completionReceiver == null) {
            completionReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    try {
                        long doneId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                        if (doneId > 0 && doneId == activeDownloadId) pollNow(app);
                    } catch (Exception ignored) { }
                }
            };
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    app.registerReceiver(completionReceiver,
                        new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                        Context.RECEIVER_NOT_EXPORTED);
                } else {
                    app.registerReceiver(completionReceiver,
                        new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
                }
            } catch (Exception ignored) { }
        }
        if (poller == null) {
            try {
                poller = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "zyro-update-poll");
                    t.setDaemon(true);
                    return t;
                });
                poller.scheduleWithFixedDelay(() -> pollNow(app), 2, 2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                if (poller != null) {
                    poller.shutdownNow();
                    poller = null;
                }
            }
        }
    }

    private static void stopTracking(Context ctx) {
        try {
            if (completionReceiver != null) {
                ctx.getApplicationContext().unregisterReceiver(completionReceiver);
                completionReceiver = null;
            }
        } catch (Exception ignored) { }
        try {
            if (poller != null) { poller.shutdownNow(); poller = null; }
        } catch (Exception ignored) { }
    }

    /** One-shot status read; safe from any thread. */
    private static void pollNow(Context ctx) {
        long id = activeDownloadId;
        if (id <= 0) return;
        DownloadManager dm = downloadManager(ctx);
        if (dm == null) return;
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c == null || !c.moveToFirst()) {
                String ver = activeVersion;
                clearActive(ctx);
                notifyFailed(ver, "Android Download Manager no longer has this update task. Start the update download again.");
                return;
            }
            int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            String uriStr = null;
            int uriIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
            if (uriIdx >= 0) uriStr = c.getString(uriIdx);
            int reason = 0;
            if (status == DownloadManager.STATUS_FAILED) {
                int rIdx = c.getColumnIndex(DownloadManager.COLUMN_REASON);
                if (rIdx >= 0) reason = c.getInt(rIdx);
            }
            handleStatus(ctx, id, status, done, total, uriStr, reason);
        } catch (Exception ignored) {
            // Transient query failures are retried by the next poll.
        } finally {
            if (c != null) c.close();
        }
    }

    private static String updateFailureMessage(int reason) {
        switch (reason) {
            case DownloadManager.ERROR_CANNOT_RESUME:
                return "The update connection was interrupted and could not resume. Tap Download update to try again.";
            case DownloadManager.ERROR_INSUFFICIENT_SPACE:
                return "Not enough free storage for the update. Free some space, then try again.";
            case DownloadManager.ERROR_DEVICE_NOT_FOUND:
                return "The download storage is unavailable. Check your phone storage and try again.";
            case DownloadManager.ERROR_FILE_ALREADY_EXISTS:
                return "An update file with this name already exists. Remove the older update file and try again.";
            case DownloadManager.ERROR_UNHANDLED_HTTP_CODE:
                return "The update server returned an unsupported response. Try again later.";
            case DownloadManager.ERROR_HTTP_DATA_ERROR:
                return "The update data was interrupted or incomplete. Check your connection and retry.";
            case DownloadManager.ERROR_TOO_MANY_REDIRECTS:
                return "The update link redirected too many times. Try again later.";
            case DownloadManager.ERROR_FILE_ERROR:
                return "Android could not write the update file. Check storage access and free space.";
            case DownloadManager.ERROR_UNKNOWN:
            default:
                return "Update download failed (system error " + reason + "). Check your connection and storage, then retry.";
        }
    }

    private static void handleStatus(Context ctx, long id, int status,
                                     long done, long total, String uriStr, int reason) {
        if (id != activeDownloadId) return;
        String ver = activeVersion;
        if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PAUSED) {
            long tot = total > 0 ? total : activeExpectedSize;
            int pct = tot > 0 ? (int) Math.min(100, done * 100 / tot) : -1;
            notifyProgress(pct, done, tot);
            return;
        }
        if (status == DownloadManager.STATUS_PENDING) {
            notifyProgress(-1, done, total);
            return;
        }
        if (status == DownloadManager.STATUS_FAILED) {
            String msg = updateFailureMessage(reason);
            clearActive(ctx);
            notifyFailed(ver, msg);
            return;
        }
        if (status == DownloadManager.STATUS_SUCCESSFUL) {
            Uri uri = uriStr == null || uriStr.isEmpty() ? null : Uri.parse(uriStr);
            if (uri == null) {
                clearActive(ctx);
                notifyFailed(ver, "Downloaded update file was not found. Please try again.");
                return;
            }
            String fileName = apkFileName(ver);
            // Verify off the polling thread; the file already sits in the
            // public Downloads folder, so a mismatch only blocks install.
            final Context app = ctx.getApplicationContext();
            final String fVer = ver;
            final Uri fUri = uri;
            final String fName = fileName;
            final long fExpected = activeExpectedSize;
            final String fSha = activeSha256;
            final long fId = id;
            clearActive(app);
            new Thread(() -> verifyAndNotify(app, fId, fVer, fUri, fName, fExpected, fSha),
                "zyro-update-verify").start();
        }
    }

    private static void verifyAndNotify(Context ctx, long id, String ver, Uri uri,
                                        String fileName, long expectedSize, String sha256) {
        String error = verifyDownloadedApk(ctx, uri, fileName, expectedSize, sha256);
        if (error == null) {
            notifyComplete(ver, uri);
        } else {
            notifyFailed(ver, error);
        }
    }

    /**
     * Verify a DownloadManager-produced APK: exists in Download/Zyro/Updates,
     * expected size (when known), SHA-256 (when published), package name and
     * newer version. Returns null when valid, otherwise a user message.
     * The public file is never deleted here; it stays available offline and
     * the installer simply refuses a bad file.
     */
    public static String verifyDownloadedApk(Context ctx, Uri uri, String fileName,
                                             long expectedSize, String sha256) {
        try {
            File file = fileForPublicUri(ctx, uri, fileName);
            if (file == null || !file.isFile() || file.length() <= 0) {
                return "Downloaded update file was not found. Please try again.";
            }
            if (expectedSize > 0 && file.length() != expectedSize) {
                return "Downloaded update size does not match. Please try again.";
            }
            if (sha256 != null && sha256.matches("[a-fA-F0-9]{64}")) {
                String actual = sha256Hex(file);
                if (!sha256.equalsIgnoreCase(actual)) {
                    return "Update file failed its security check (SHA-256 mismatch). Please download it again.";
                }
            }
            int archiveFlags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageInfo info = ctx.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), archiveFlags);
            if (info == null || info.packageName == null || !info.packageName.equals(ctx.getPackageName())) {
                return "Downloaded file is not a Zyro Downloader update. Please download it again.";
            }
            PackageInfo installed = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), archiveFlags);
            if (info.versionCode <= installed.versionCode) {
                return "This downloaded version is not newer than the installed app. You can delete it from Downloads.";
            }
            if (!sameSigningCertificate(installed, info)) {
                return "This update was signed by a different certificate and cannot replace the installed app.";
            }
            return null;
        } catch (Exception e) {
            return "Could not verify the downloaded update. Please try again.";
        }
    }

    /** Require the downloaded APK to retain the installed app signing identity. */
    private static boolean sameSigningCertificate(PackageInfo installed, PackageInfo archive) {
        try {
            Signature[] current;
            Signature[] candidate;
            if (Build.VERSION.SDK_INT >= 28) {
                if (installed.signingInfo == null || archive.signingInfo == null) return false;
                current = installed.signingInfo.hasMultipleSigners()
                    ? installed.signingInfo.getApkContentsSigners()
                    : installed.signingInfo.getSigningCertificateHistory();
                candidate = archive.signingInfo.hasMultipleSigners()
                    ? archive.signingInfo.getApkContentsSigners()
                    : archive.signingInfo.getSigningCertificateHistory();
            } else {
                current = installed.signatures;
                candidate = archive.signatures;
            }
            if (current == null || candidate == null || current.length == 0 || candidate.length == 0) return false;
            String expected = certificateDigest(current[0]);
            for (Signature signature : candidate) {
                if (expected.equals(certificateDigest(signature))) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private static String certificateDigest(Signature signature) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = digest.digest(signature.toByteArray());
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b));
        return out.toString();
    }

    /** Map a DownloadManager local URI to a readable local file. Content URIs are staged in cache. */
    public static File fileForPublicUri(Context ctx, Uri uri, String fileName) {
        try {
            if (uri != null && "file".equals(uri.getScheme())) {
                File f = new File(uri.getPath());
                if (f.isFile()) return f;
            }
        } catch (Exception ignored) { }
        try {
            if (uri != null && "content".equals(uri.getScheme())) {
                File staged = stageUriForVerification(ctx, uri, fileName);
                if (staged != null && staged.isFile()) return staged;
            }
        } catch (Exception ignored) { }
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "Zyro/Updates");
            File f = new File(dir, fileName);
            if (f.isFile()) return f;
        } catch (Exception ignored) { }
        return null;
    }

    /** Content URI for opening/sharing a downloaded update APK from Downloads. */
    public static Uri mediaStoreUriFor(Context ctx, String fileName) {
        Cursor c = null;
        try {
            Uri collection = MediaStore.Files.getContentUri("external");
            c = ctx.getContentResolver().query(collection,
                new String[]{MediaStore.Files.FileColumns._ID},
                MediaStore.Files.FileColumns.DISPLAY_NAME + "=? AND "
                    + MediaStore.Files.FileColumns.RELATIVE_PATH + " LIKE ?",
                new String[]{fileName, "%" + UPDATE_RELATIVE_DIR + "%"},
                null);
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                return Uri.withAppendedPath(collection, String.valueOf(id));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    /** True when a previously downloaded update APK waits in Download/Zyro/Updates. */
    public static boolean hasDownloadedUpdate(Context ctx, String versionName) {
        try {
            File f = fileForPublicUri(ctx, null, apkFileName(versionName));
            return f != null && f.isFile() && f.length() > 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Fetch the latest release from GitHub (background thread only).
     * Numeric versionCode comparison decides availability; the tag name
     * (vX.Y.Z) is parsed as a fallback when no version code is published.
     */
    public static Release fetchLatest(Context ctx) throws Exception {
        if (!isOnline(ctx)) throw new Exception("No internet connection.");

        // GitHub's release API can temporarily return gateway errors. Retry
        // transient 5xx responses and I/O timeouts with bounded backoff.
        JSONObject root = null;
        Exception lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            HttpURLConnection conn = null;
            int code = -1;
            try {
                conn = (HttpURLConnection) new URL(UPDATE_FEED_URL).openConnection();
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(25_000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "ZyroDownloader-Android");
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    lastError = new Exception("Update server returned HTTP " + code + ".");
                    if (code != 500 && code != 502 && code != 503 && code != 504) throw lastError;
                } else {
                    StringBuilder sb = new StringBuilder();
                    try (InputStream in = conn.getInputStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            sb.append(new String(buf, 0, n, "UTF-8"));
                        }
                    }
                    root = new JSONObject(sb.toString());
                    break;
                }
            } catch (java.io.IOException e) {
                lastError = e;
            } catch (org.json.JSONException e) {
                throw new Exception("The update server returned invalid release data.", e);
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (attempt < 3) {
                try {
                    Thread.sleep(1000L << attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new Exception("Update check was interrupted.", interrupted);
                }
            }
        }
        if (root == null) {
            if (lastError != null) throw lastError;
            throw new Exception("Update server is temporarily unavailable. Please try again.");
        }

        Release rel = new Release();
        rel.htmlUrl = root.optString("html_url", "");
        String tag = root.optString("tag_name", "").trim();
        rel.versionName = tag.startsWith("v") || tag.startsWith("V") ? tag.substring(1) : tag;
        rel.releaseNotes = root.optString("body", "");
        JSONArray assets = root.optJSONArray("assets");
        if (assets != null) {
            String selectedApkName = "";
            String[] supportedAbis = Build.SUPPORTED_ABIS;
            for (String abi : supportedAbis) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    String lower = name.toLowerCase(Locale.US);
                    if (!lower.endsWith(".apk") || !lower.contains(abi.toLowerCase(Locale.US))) continue;
                    rel.apkUrl = a.optString("url", "");
                    rel.sizeBytes = a.optLong("size", -1);
                    selectedApkName = name;
                    break;
                }
                if (!rel.apkUrl.isEmpty()) break;
            }
            // Backward compatibility for old releases with a single universal APK.
            if (rel.apkUrl.isEmpty()) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    String lower = name.toLowerCase(Locale.US);
                    if (!lower.endsWith(".apk") || lower.contains("arm64-v8a") || lower.contains("x86_64")) continue;
                    rel.apkUrl = a.optString("url", "");
                    rel.sizeBytes = a.optLong("size", -1);
                    selectedApkName = name;
                    break;
                }
            }
            if (!selectedApkName.isEmpty()) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "").toLowerCase(Locale.US);
                    if (!name.contains("sha256") && !name.contains("checksum")) continue;
                    String manifest = readSmallText(a.optString("browser_download_url", ""));
                    rel.sha256 = UpdateChecksum.findSha256(manifest, selectedApkName);
                    break;
                }
            }
        }
        rel.versionCode = versionCodeOf(rel.versionName);
        if (rel.versionName.isEmpty() || rel.versionCode <= 0) {
            throw new Exception("The latest release has an invalid version tag.");
        }
        if (rel.apkUrl.isEmpty() || !rel.apkUrl.startsWith("https://")) {
            throw new Exception("The latest release does not contain an APK for this device architecture.");
        }
        // Only successful, validated checks advance the automatic-check timer.
        prefs(ctx.getApplicationContext()).edit()
            .putLong("last_check", System.currentTimeMillis()).apply();
        return rel;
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
            // The 1.7.x direct-distribution line uses real Android versionCodes:
            // 1.7.1=34, 1.7.2=35, 1.7.3=36. Compare these consistently
            // against the installed package's versionName rather than mixing scales.
            if (major == 1 && minor == 7 && patch >= 1 && patch <= 3) return 33 + patch;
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

    /**
     * Launch the system installer for a verified APK via FileProvider.
     * Returns false instead of crashing when the file is missing, the
     * FileProvider authority is unavailable, or no installer can handle the
     * intent (ActivityNotFoundException must never kill the app).
     */
    public static boolean installApk(Context ctx, File apk) {
        try {
            if (ctx == null || apk == null || !apk.isFile() || apk.length() <= 0) return false;
            Uri uri = FileProvider.getUriForFile(ctx, AUTHORITY, apk);
            if (uri == null) return false;
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (intent.resolveActivity(ctx.getPackageManager()) == null) return false;
            ctx.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Launch the system installer for an APK already in Download/Zyro/Updates. */
    public static boolean installDownloadedApk(Context ctx, Uri apkUri) {
        try {
            if (ctx == null || apkUri == null) return false;
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (intent.resolveActivity(ctx.getPackageManager()) == null) return false;
            ctx.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Copy a public Downloads APK into cacheDir/updates for FileProvider install. */
    public static File copyToCacheForInstall(Context ctx, Uri apkUri) throws Exception {
        File dir = updatesDir(ctx);
        String name = "zyro_update_install.apk";
        File out = new File(dir, name);
        if (out.exists()) out.delete();
        try (InputStream in = openUriInputStream(ctx, apkUri);
             java.io.OutputStream os = new java.io.FileOutputStream(out)) {
            if (in == null) throw new Exception("Downloaded update file could not be opened.");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
        }
        if (!out.isFile() || out.length() <= 0) throw new Exception("Downloaded update file was empty.");
        return out;
    }

    /** Stage a content:// APK into private cache so PackageManager can inspect its archive path. */
    private static File stageUriForVerification(Context ctx, Uri apkUri, String fileName) throws Exception {
        File dir = updatesDir(ctx);
        String safe = fileName == null ? "latest.apk" : fileName.replaceAll("[^0-9A-Za-z._-]", "_");
        File out = new File(dir, "verify_" + safe);
        if (out.exists()) out.delete();
        try (InputStream in = openUriInputStream(ctx, apkUri);
             java.io.OutputStream os = new java.io.FileOutputStream(out)) {
            if (in == null) throw new Exception("Downloaded update file could not be opened.");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
        }
        if (!out.isFile() || out.length() <= 0) throw new Exception("Downloaded update file was empty.");
        return out;
    }

    private static InputStream openUriInputStream(Context ctx, Uri uri) throws Exception {
        if (uri == null) throw new Exception("Downloaded update URI was empty.");
        if ("file".equals(uri.getScheme())) return new java.io.FileInputStream(new File(uri.getPath()));
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("Downloaded update file could not be opened.");
        return in;
    }
}
