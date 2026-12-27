package com.zyro.downloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real download engine: HTTP Range resume, pause/cancel/retry, queue with a
 * user-set concurrency limit, foreground notification, and final save into
 * Download/Zyro/... through MediaStore (scoped storage).
 */
public class DownloadService extends Service {
    public static final String ACTION_START = "com.zyro.downloader.START";
    public static final String ACTION_PAUSE = "com.zyro.downloader.PAUSE";
    public static final String ACTION_CANCEL = "com.zyro.downloader.CANCEL";
    private static final String CHANNEL = "zyro_downloads";
    private static final int FG_ID = 1001;

    private static final class Control {
        volatile boolean pause = false;
        volatile boolean cancel = false;
        volatile boolean retryable = false;
        volatile boolean waitForNetwork = false;
        volatile long retryDelayMs = 0;
        volatile HttpURLConnection conn = null;
        volatile Future<?> extractionFuture = null;
        volatile Future<?> retryFuture = null;
    }

    private static final ThreadLocal<Control> CURRENT = new ThreadLocal<>();

    private static final ConcurrentHashMap<Long, Control> CONTROLS = new ConcurrentHashMap<>();
    // Cached pool: the old fixed pool of 10 threads silently capped even
    // "unlimited" mode at 10 running downloads. A cached pool grows on
    // demand, so the user's concurrency setting is the only gate.
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final AtomicInteger running = new AtomicInteger(0);
    private final Object slotLock = new Object();
    private volatile long foregroundId = -1;
    private volatile long lastNotify = 0;

    /** Marks a download whose video is turned into an M4A when it finishes. */
    static final String AUDIO_ONLY = "audio-only";

    static boolean idle() { return CONTROLS.isEmpty(); }

    public static void start(Context ctx, long id) {
        if (id <= 0) throw new IllegalArgumentException("A valid persistent download ID is required.");
        Db db = Db.get(ctx);
        Db.Item item = db.getItem(id);
        if (item == null) throw new IllegalStateException("Persistent download record " + id + " was not found.");
        Intent i = new Intent(ctx, DownloadService.class);
        i.setAction(ACTION_START);
        i.putExtra("id", id);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (RuntimeException error) {
            item.status = Db.FAILED;
            item.error = "Android could not start the download service: "
                + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            db.update(item);
            throw error;
        }
    }

    public static void pause(Context ctx, long id) {
        Control c = CONTROLS.get(id);
        if (c != null) {
            c.pause = true;
            HttpURLConnection conn = c.conn;
            if (conn != null) conn.disconnect();
            Future<?> future = c.extractionFuture;
            if (future != null) future.cancel(true);
            Future<?> retry = c.retryFuture;
            if (retry != null) retry.cancel(true);
        } else {
            Db db = Db.get(ctx);
            Db.Item it = db.getItem(id);
            if (it != null && it.isActive()) {
                it.status = Db.PAUSED; it.speed = 0; db.update(it);
            }
        }
    }

    public static void cancel(Context ctx, long id) {
        Control c = CONTROLS.get(id);
        if (c != null) {
            c.cancel = true;
            HttpURLConnection conn = c.conn;
            if (conn != null) conn.disconnect();
            Future<?> future = c.extractionFuture;
            if (future != null) future.cancel(true);
            Future<?> retry = c.retryFuture;
            if (retry != null) retry.cancel(true);
        } else {
            Db db = Db.get(ctx);
            Db.Item it = db.getItem(id);
            if (it != null) {
                it.status = Db.CANCELLED; it.speed = 0; db.update(it);
                partialFile(ctx, id).delete();
                new File(partialFile(ctx, id).getAbsolutePath() + ".meta").delete();
                if (YtDlpMediaEngine.isRequest(it.extra)) YtDlpMediaEngine.cleanup(ctx, id);
            }
        }
    }

    static File partialFile(Context ctx, long id) {
        File dir = new File(ctx.getExternalFilesDir(null), "partial");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, id + ".part");
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        String action = intent.getAction();
        long id = intent.getLongExtra("id", -1);
        if (ACTION_PAUSE.equals(action)) { pause(this, id); return START_STICKY; }
        if (ACTION_CANCEL.equals(action)) { cancel(this, id); return START_STICKY; }
        if (id <= 0) { stopSelf(); return START_NOT_STICKY; }

        // Promote immediately, before SQLite reads or queue setup, to satisfy the
        // Android foreground-service start deadline on API 26+.
        try {
            Notification startup = buildStartupNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(FG_ID, startup, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(FG_ID, startup);
            }
        } catch (RuntimeException error) {
            Db db = Db.get(this);
            Db.Item failed = db.getItem(id);
            if (failed != null) {
                failed.status = Db.FAILED;
                failed.error = "Android could not promote the download service to foreground: "
                    + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
                db.update(failed);
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        foregroundId = id;
        Db.Item it = Db.get(this).getItem(id);
        if (it == null) { stopForeground(true); stopSelf(); return START_NOT_STICKY; }
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(FG_ID, buildNotification(it, "Preparing download"));
        if (CONTROLS.containsKey(id)) return START_STICKY;
        Control control = new Control();
        CONTROLS.put(id, control);
        pool.execute(() -> runDownload(id, control));
        return START_STICKY;
    }

    private void runDownload(long id, Control control) {
        runDownloadAttempt(id, control, 0, false);
    }

    private void runDownloadAttempt(long id, Control control, int attempt, boolean slotAlready) {
        CURRENT.set(control);
        control.retryable = false;
        control.waitForNetwork = false;
        control.retryDelayMs = 0;
        Db db = Db.get(this);
        boolean slotTaken = slotAlready;
        try {
            // Queue: wait for a free slot under the user's concurrency limit.
            while (!slotTaken && !control.cancel && !control.pause) {
                synchronized (slotLock) {
                    Prefs prefs = new Prefs(this);
                    int limit = prefs.concurrentLimit();
                    // Corrupt/legacy preference values must never create a zero-slot dead queue.
                    if (limit != Prefs.LIMIT_UNLIMITED && limit < 1) limit = DownloadLimitPolicy.DEFAULT_LIMIT;
                    if (limit == Prefs.LIMIT_UNLIMITED || running.get() < limit) {
                        running.incrementAndGet();
                        slotTaken = true;
                        break;
                    }
                }
                Db.Item waiting = db.getItem(id);
                if (waiting != null && !Db.QUEUED.equals(waiting.status)) {
                    waiting.status = Db.QUEUED; db.update(waiting);
                }
                Thread.sleep(600);
            }
            if (control.cancel || control.pause) { finishStopped(id, control); return; }

            Db.Item it = db.getItem(id);
            if (it == null) return;

            // Wi-Fi preference.
            while (new Prefs(this).wifiOnly() && !isOnWifi() && !control.cancel && !control.pause) {
                it.status = Db.QUEUED;
                it.error = "Waiting for Wi-Fi";
                db.update(it);
                notifyProgress(it, "Waiting for Wi-Fi", true);
                Thread.sleep(4000);
            }
            if (control.cancel || control.pause) { finishStopped(id, control); return; }
            it.error = "";

            // Resume preference: off means a resumed download starts from zero.
            if (attempt == 0 && !new Prefs(this).resumeDownloads() && it.downloaded > 0) {
                File p0 = partialFile(this, id);
                p0.delete();
                new File(p0.getAbsolutePath() + ".meta").delete();
                it.downloaded = 0;
                db.update(it);
            }

            if (YtDlpMediaEngine.isRequest(it.extra)) {
                downloadPlatform(it, control);
                return;
            }

            if (Dash.isDashUrl(it.url) || Dash.isDashMime(it.mime)
                    || (it.extra != null && it.extra.startsWith("dash:"))) {
                downloadDash(it, control);
                return;
            }
            if (Hls.isHlsUrl(it.url) || Hls.isHlsMime(it.mime)) {
                downloadHls(it, control);
                return;
            }

            File partial = partialFile(this, id);
            long offset = partial.exists() ? partial.length() : 0;
            if (it.total > 0 && offset > it.total) { partial.delete(); offset = 0; }

            // Free-space check when the size is known.
            if (it.total > 0) {
                long free = partial.getParentFile().getUsableSpace();
                if (free < (it.total - offset) + 5_000_000L) {
                    fail(it, "Not enough free space on this phone.", false);
                    return;
                }
            }

            it.status = Db.DOWNLOADING;
            it.downloaded = offset;
            db.update(it);
            notifyProgress(it, "Downloading", true);

            HttpURLConnection conn = Analyzer.open(it.url, "GET",
                offset > 0 ? "bytes=" + offset + "-" : null,
                Analyzer.refererFromExtra(it.extra));
            control.conn = conn;
            int code = conn.getResponseCode();
            if (code == 416 && it.total > 0 && offset >= it.total) {
                conn.disconnect();
                complete(it, partial);
                return;
            }
            if (code >= 400) {
                if (code == 429 || code >= 500) {
                    control.retryDelayMs = DownloadRetryPolicy.parseRetryAfterMillis(
                        conn.getHeaderField("Retry-After"), System.currentTimeMillis());
                }
                conn.disconnect();
                fail(it, "The server refused this download (error " + code + ").",
                    code == 408 || code == 429 || code >= 500);
                return;
            }
            boolean append = offset > 0 && code == 206;
            if (!append) offset = 0;
            String range = conn.getHeaderField("Content-Range");
            if (range != null && range.contains("/")) {
                try { it.total = Long.parseLong(range.substring(range.indexOf('/') + 1).trim()); }
                catch (Exception ignored) { }
            } else if (conn.getContentLengthLong() > 0) {
                it.total = offset + conn.getContentLengthLong();
            }

            long downloaded = offset;
            long lastBytes = downloaded;
            long lastTime = System.currentTimeMillis();
            long lastDb = 0;
            byte[] buf = new byte[65536];
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partial, append)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (control.cancel || control.pause) break;
                    out.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (now - lastTime >= 700) {
                        long inst = (downloaded - lastBytes) * 1000 / Math.max(1, now - lastTime);
                        it.speed = it.speed == 0 ? inst : (it.speed * 2 + inst) / 3;
                        lastBytes = downloaded;
                        lastTime = now;
                    }
                    if (now - lastDb >= 600) {
                        lastDb = now;
                        it.downloaded = downloaded;
                        db.update(it);
                        notifyProgress(it, "Downloading", false);
                    }
                }
                out.flush();
            } finally {
                control.conn = null;
                conn.disconnect();
            }
            it.downloaded = downloaded;
            it.speed = 0;

            if (control.cancel) {
                partial.delete();
                it.status = Db.CANCELLED;
                it.downloaded = 0;
                db.update(it);
                return;
            }
            if (control.pause) {
                it.status = Db.PAUSED;
                db.update(it);
                return;
            }
            if (it.total > 0 && downloaded > it.total) {
                partial.delete();
                it.downloaded = 0;
                fail(it, "The file size did not match the server. Tap Retry to download it again.", true);
                return;
            }
            if (it.total > 0 && downloaded < it.total) {
                fail(it, "Connection stopped early. Tap Retry to continue.", true);
                return;
            }
            if (it.total < 0) it.total = downloaded;
            complete(it, partial);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Db.Item it = db.getItem(id);
            if (it != null) {
                if (YtDlpMediaEngine.isRequest(it.extra)) YtDlpMediaEngine.cleanup(this, id);
                if (control.cancel) {
                    partialFile(this, id).delete();
                    it.status = Db.CANCELLED; it.downloaded = 0; it.speed = 0;
                    db.update(it);
                } else if (control.pause) {
                    it.status = Db.PAUSED; it.speed = 0;
                    if (YtDlpMediaEngine.isRequest(it.extra)) {
                        it.downloaded = 0;
                        it.error = "Paused. Platform streams restart from the beginning when resumed.";
                    } else {
                        File p = partialFile(this, id);
                        if (p.exists()) it.downloaded = p.length();
                    }
                    db.update(it);
                } else {
                    String message = e.getMessage();
                    if (YtDlpMediaEngine.isRequest(it.extra) && message != null && !message.trim().isEmpty()) {
                        // Honest English classification; raw yt-dlp text stays in
                        // the collapsed Technical details, never the primary message.
                        String networkState = NetworkDiagnostics.label(NetworkDiagnostics.state(this));
                        DownloadErrorMapper.Mapped mapped = DownloadErrorMapper.map(message, networkState);
                        String userMessage = mapped.userMessage;
                        if (e instanceof YtDlpMediaEngine.DownloadFailure) {
                            YtDlpMediaEngine.DownloadFailure failure = (YtDlpMediaEngine.DownloadFailure) e;
                            mapped = DownloadErrorMapper.map(failure.debug.rawStderr, failure.debug.networkState);
                            userMessage = failure.getMessage();
                            it.debug = "Kind: " + failure.kind + "\n" + YtDlpMediaEngine.debugText(failure.debug);
                        } else if (YtDlpMediaEngine.lastDebug != null) {
                            it.debug = "Kind: " + mapped.kindName() + "\n" + YtDlpMediaEngine.debugText(YtDlpMediaEngine.lastDebug);
                        }
                        control.waitForNetwork = mapped.kind == DownloadErrorMapper.Kind.NETWORK
                            || mapped.kind == DownloadErrorMapper.Kind.NO_ACTIVE_NETWORK
                            || mapped.kind == DownloadErrorMapper.Kind.NETWORK_UNVALIDATED
                            || mapped.kind == DownloadErrorMapper.Kind.NETWORK_UNREACHABLE
                            || mapped.kind == DownloadErrorMapper.Kind.DNS_FAILURE
                            || mapped.kind == DownloadErrorMapper.Kind.NETWORK_TIMEOUT;
                        fail(it, userMessage, mapped.retryable);
                    } else fail(it, "Download failed. Check your connection and tap Retry.", true);
                }
            }
        } finally {
            CURRENT.remove();
            Db.Item cur = null;
            try { cur = db.getItem(id); } catch (Exception ignored) { }
            if (cur != null && Db.FAILED.equals(cur.status)) {
                alert(cur, "Download failed", cur.filename);
            } else if (cur != null && Db.PAUSED.equals(cur.status)) {
                alert(cur, "Download paused", cur.filename);
            }
            // A failed job is terminal until the user explicitly taps Retry.
            CONTROLS.remove(id);
            if (slotTaken) running.decrementAndGet();
            if (CONTROLS.isEmpty()) {
                stopForeground(true);
                stopSelf();
            }
        }
    }

    /** Online platform download: audio-only uses the selected audio source format directly. */
    private void downloadPlatform(Db.Item it, Control control) throws Exception {
        Db db = Db.get(this);
        it.status = Db.DOWNLOADING;
        it.total = -1;
        it.downloaded = 0;
        it.speed = 0;
        it.error = "Preparing platform stream...";
        db.update(it);
        notifyProgress(it, "Connecting to platform", true);
        final long[] lastUpdate = {0};
        File result;
        try {
            result = YtDlpMediaEngine.download(this, it.id, it.url, it.filename, it.extra,
                new YtDlpMediaEngine.ProgressListener() {
                    @Override public void onProgress(int percent, String rawLine) {
                        if (control.pause || control.cancel) return;
                        long now = System.currentTimeMillis();
                        if (now - lastUpdate[0] < 500 && percent < 100) return;
                        lastUpdate[0] = now;
                        Db.Item current = db.getItem(it.id);
                        if (current == null || control.pause || control.cancel) return;
                        current.status = Db.DOWNLOADING;
                        current.downloaded = Math.max(0, Math.min(100, percent));
                        current.total = -1;
                        current.speed = 0;
                        current.error = "";
                        db.update(current);
                        notifyProgress(current, "Downloading from platform", false);
                    }
                    @Override public void onFuture(Future<?> future) {
                        control.extractionFuture = future;
                        if (control.pause || control.cancel) {
                            if (future != null) future.cancel(true);
                        }
                    }
                });
        } catch (java.util.concurrent.CancellationException e) {
            throw e;
        } catch (Exception localFailure) {
            Prefs backendPrefs = new Prefs(this);
            String backendBase = backendPrefs.backendUrl();
            if (!backendPrefs.useBackendWhenLocalFails() || backendBase == null || backendBase.trim().isEmpty()) {
                throw localFailure;
            }
            String mediaType = LinkLogic.AUDIO.equals(it.kind) ? "audio" : "video";
            String quality = "";
            try {
                org.json.JSONObject spec = new org.json.JSONObject(it.extra.substring("ytdlp:".length()));
                org.json.JSONObject descriptor = spec.optJSONObject("selectedFormatDescriptor");
                if (descriptor != null) {
                    quality = descriptor.optString("quality", "");
                    if (quality.isEmpty() && descriptor.optInt("height", 0) > 0)
                        quality = descriptor.optInt("height") + "p";
                }
            } catch (Exception ignored) { }
            BackendApiClient.info(backendBase, it.url, backendPrefs.backendApiKey(this));
            BackendApiClient.Result fallback = BackendApiClient.download(this, backendBase, it.url,
                mediaType, quality, backendPrefs.backendApiKey(this), it.filename);
            result = fallback.file;
            String baseName = it.filename == null ? "Zyro-Downloader" : it.filename;
            int dot = baseName.lastIndexOf('.');
            if (dot > 0) baseName = baseName.substring(0, dot);
            it.filename = LinkLogic.sanitizeFileName(baseName) + "." + fallback.extension;
            it.mime = fallback.mimeType;
            YtDlpMediaEngine.lastActiveHandler = "backend_api";
            YtDlpMediaEngine.lastOutcome = "backend_fallback_staged";
            YtDlpMediaEngine.lastSaveLocation = result.getAbsolutePath();
            YtDlpMediaEngine.lastFileSize = result.length();
            YtDlpMediaEngine.lastBytesWritten = result.length();
            YtDlpMediaEngine.lastFileExists = result.length() > 0;
            YtDlpMediaEngine.lastFileStatus = "staged";
        } finally {
            control.extractionFuture = null;
        }
        if (control.cancel || control.pause) {
            if (result != null) result.delete();
            YtDlpMediaEngine.cleanup(this, it.id);
            finishStopped(it.id, control);
            return;
        }
        if (result == null || !result.isFile() || result.length() <= 0)
            throw new java.io.IOException("The platform did not produce a media file.");
        Db.Item fresh = db.getItem(it.id);
        if (fresh == null) throw new java.io.IOException("The download record was removed.");
        fresh.total = result.length();
        fresh.downloaded = result.length();
        fresh.speed = 0;
        fresh.error = "";
        db.update(fresh);
        complete(fresh, result);
        YtDlpMediaEngine.cleanup(this, it.id);
    }

    /**
     * Downloads a public unencrypted HLS stream: fetches the media playlist
     * (choosing the highest-bandwidth variant if given a master playlist),
     * then appends segments in order. Pause/resume continues from the next
     * segment using a small sidecar file. Encrypted/live streams are refused.
     */
    private void downloadHls(Db.Item it, Control control) {
        Db db = Db.get(this);
        File partial = partialFile(this, it.id);
        File meta = new File(partial.getAbsolutePath() + ".meta");
        try {
            String text = Hls.fetchText(it.url);
            Hls.Master master = Hls.parseMaster(text, it.url);
            String mediaUrl = it.url;
            if (master.isMaster && !master.video.isEmpty()) {
                // Highest genuine quality by default.
                mediaUrl = master.video.get(0).url;
                text = Hls.fetchText(mediaUrl);
            }
            Hls.MediaPlaylist playlist = Hls.parseMedia(text, mediaUrl);
            if (playlist.encrypted) {
                fail(it, "This stream is encrypted. Zyro Downloader cannot download encrypted or DRM streams.", false);
                return;
            }
            if (playlist.live) {
                fail(it, "This is a live stream. Zyro Downloader downloads finished videos and audio, not live streams.", false);
                return;
            }
            if (playlist.segments.isEmpty()) {
                fail(it, "This stream has no downloadable parts.", false);
                return;
            }

            int startIndex = 0;
            long completedBytes = 0;
            if (partial.exists() && meta.exists()) {
                try {
                    java.util.Properties props = new java.util.Properties();
                    try (FileInputStream fis = new FileInputStream(meta)) { props.load(fis); }
                    startIndex = Integer.parseInt(props.getProperty("index", "0"));
                    completedBytes = Long.parseLong(props.getProperty("bytes", "0"));
                    if (startIndex < 0 || startIndex > playlist.segments.size()
                            || completedBytes > partial.length()) {
                        startIndex = 0; completedBytes = 0;
                    }
                } catch (Exception ignored) { startIndex = 0; completedBytes = 0; }
            }
            if (startIndex == 0) {
                completedBytes = 0;
                if (partial.exists()) partial.delete();
            } else {
                // Drop any half-written segment from a pause.
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(partial, "rw")) {
                    raf.setLength(completedBytes);
                }
            }

            it.status = Db.DOWNLOADING;
            it.downloaded = completedBytes;
            db.update(it);
            notifyProgress(it, "Downloading", true);

            long lastBytes = completedBytes;
            long lastTime = System.currentTimeMillis();
            try (FileOutputStream out = new FileOutputStream(partial, true)) {
                if (startIndex == 0 && playlist.initUrl != null) {
                    completedBytes += fetchSegment(playlist.initUrl, null, out, control, it, completedBytes);
                    writeMeta(meta, 0, completedBytes);
                }
                for (int i = startIndex; i < playlist.segments.size(); i++) {
                    if (control.cancel || control.pause) break;
                    Hls.Segment seg = playlist.segments.get(i);
                    long segStart = completedBytes;
                    long written = fetchSegment(seg.url, seg.byteRange, out, control, it, segStart);
                    if (control.cancel || control.pause) {
                        // Roll back the partial segment; resume re-fetches it whole.
                        out.flush();
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(partial, "rw")) {
                            raf.setLength(segStart);
                        }
                        completedBytes = segStart;
                        writeMeta(meta, i, completedBytes);
                        break;
                    }
                    completedBytes += written;
                    writeMeta(meta, i + 1, completedBytes);
                    it.downloaded = completedBytes;
                    long now = System.currentTimeMillis();
                    if (now - lastTime >= 700) {
                        long inst = (completedBytes - lastBytes) * 1000 / Math.max(1, now - lastTime);
                        it.speed = it.speed == 0 ? inst : (it.speed * 2 + inst) / 3;
                        lastBytes = completedBytes;
                        lastTime = now;
                    }
                    db.update(it);
                    notifyProgress(it, "Downloading", false);
                }
                out.flush();
            }

            it.downloaded = completedBytes;
            it.speed = 0;
            if (control.cancel) {
                partial.delete();
                meta.delete();
                it.status = Db.CANCELLED;
                it.downloaded = 0;
                db.update(it);
                return;
            }
            if (control.pause) {
                it.status = Db.PAUSED;
                db.update(it);
                return;
            }
            meta.delete();
            it.total = completedBytes;
            complete(it, partial);
        } catch (Exception e) {
            if (control.cancel) {
                partial.delete();
                meta.delete();
                it.status = Db.CANCELLED; it.downloaded = 0; it.speed = 0;
                db.update(it);
            } else if (control.pause) {
                it.status = Db.PAUSED; it.speed = 0;
                db.update(it);
            } else {
                fail(it, "Stream download failed. Check your connection and tap Retry.", true);
            }
        }
    }


    /**
     * Downloads a public unencrypted static DASH stream: parses the .mpd,
     * picks the representation the user chose (stored in Item.extra as
     * "dash:<representationId>|<quality label>"), then appends the init
     * segment and media segments in order with segment-level pause/resume.
     * DRM (ContentProtection) and live/dynamic manifests are refused.
     * Video and audio representations stay separate, exactly as offered.
     */
    private void downloadDash(Db.Item it, Control control) {
        Db db = Db.get(this);
        File partial = partialFile(this, it.id);
        File meta = new File(partial.getAbsolutePath() + ".meta");
        try {
            String text = Hls.fetchText(it.url);
            Dash.Manifest m = Dash.parse(text, it.url);
            if (m.drm) {
                fail(it, "This stream is protected (DRM). Zyro Downloader cannot download DRM streams.", false);
                return;
            }
            if (m.dynamic) {
                fail(it, "This is a live stream. Zyro Downloader downloads finished videos and audio, not live streams.", false);
                return;
            }
            if (m.multiPeriod) {
                fail(it, "This stream has many parts (multi-period DASH) and is not supported yet.", false);
                return;
            }
            String wantId = "";
            if (it.extra != null && it.extra.startsWith("dash:")) {
                String rest = it.extra.substring(5);
                int bar = rest.indexOf('|');
                wantId = bar >= 0 ? rest.substring(0, bar) : rest;
            }
            java.util.List<Dash.Representation> reps =
                LinkLogic.AUDIO.equals(it.kind) ? m.audio : m.video;
            Dash.Representation rep = null;
            for (Dash.Representation r : reps) {
                if (!wantId.isEmpty() && wantId.equals(r.id)) { rep = r; break; }
            }
            if (rep == null && !reps.isEmpty()) rep = reps.get(0); // highest genuine quality
            if (rep == null) {
                fail(it, "This stream has no downloadable quality.", false);
                return;
            }
            if (rep.unsupported) {
                fail(it, rep.unsupportedReason == null || rep.unsupportedReason.isEmpty()
                    ? "This stream quality is not supported yet." : rep.unsupportedReason, false);
                return;
            }
            if (rep.segmentUrls.isEmpty()) {
                fail(it, "This stream has no downloadable parts.", false);
                return;
            }

            int startIndex = 0;
            long completedBytes = 0;
            if (partial.exists() && meta.exists()) {
                try {
                    java.util.Properties props = new java.util.Properties();
                    try (FileInputStream fis = new FileInputStream(meta)) { props.load(fis); }
                    startIndex = Integer.parseInt(props.getProperty("index", "0"));
                    completedBytes = Long.parseLong(props.getProperty("bytes", "0"));
                    if (startIndex < 0 || startIndex > rep.segmentUrls.size()
                            || completedBytes > partial.length()) {
                        startIndex = 0; completedBytes = 0;
                    }
                } catch (Exception ignored) { startIndex = 0; completedBytes = 0; }
            }
            if (startIndex == 0) {
                completedBytes = 0;
                if (partial.exists()) partial.delete();
            } else {
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(partial, "rw")) {
                    raf.setLength(completedBytes);
                }
            }

            it.status = Db.DOWNLOADING;
            it.downloaded = completedBytes;
            if (rep.estimatedSize > 0) it.total = rep.estimatedSize;
            db.update(it);
            notifyProgress(it, "Downloading", true);

            long lastBytes = completedBytes;
            long lastTime = System.currentTimeMillis();
            try (FileOutputStream out = new FileOutputStream(partial, true)) {
                if (startIndex == 0 && rep.initUrl != null) {
                    long initWritten = fetchSegment(rep.initUrl, null, out, control, it, 0);
                    if (control.cancel || control.pause) {
                        out.flush();
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(partial, "rw")) {
                            raf.setLength(0);
                        }
                        writeMeta(meta, 0, 0);
                        completedBytes = 0;
                    } else {
                        completedBytes += initWritten;
                        writeMeta(meta, 0, completedBytes);
                    }
                }
                for (int i = startIndex; i < rep.segmentUrls.size(); i++) {
                    if (control.cancel || control.pause) break;
                    long segStart = completedBytes;
                    long written = fetchSegment(rep.segmentUrls.get(i), null, out, control, it, segStart);
                    if (control.cancel || control.pause) {
                        out.flush();
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(partial, "rw")) {
                            raf.setLength(segStart);
                        }
                        completedBytes = segStart;
                        writeMeta(meta, i, completedBytes);
                        break;
                    }
                    completedBytes += written;
                    writeMeta(meta, i + 1, completedBytes);
                    it.downloaded = completedBytes;
                    long now = System.currentTimeMillis();
                    if (now - lastTime >= 700) {
                        long inst = (completedBytes - lastBytes) * 1000 / Math.max(1, now - lastTime);
                        it.speed = it.speed == 0 ? inst : (it.speed * 2 + inst) / 3;
                        lastBytes = completedBytes;
                        lastTime = now;
                    }
                    db.update(it);
                    notifyProgress(it, "Downloading", false);
                }
                out.flush();
            }

            it.downloaded = completedBytes;
            it.speed = 0;
            if (control.cancel) {
                partial.delete();
                meta.delete();
                it.status = Db.CANCELLED;
                it.downloaded = 0;
                db.update(it);
                return;
            }
            if (control.pause) {
                it.status = Db.PAUSED;
                db.update(it);
                return;
            }
            meta.delete();
            it.total = completedBytes;
            complete(it, partial);
        } catch (Exception e) {
            if (control.cancel) {
                partial.delete();
                meta.delete();
                it.status = Db.CANCELLED; it.downloaded = 0; it.speed = 0;
                db.update(it);
            } else if (control.pause) {
                it.status = Db.PAUSED; it.speed = 0;
                db.update(it);
            } else {
                fail(it, "Stream download failed. Check your connection and tap Retry.", true);
            }
        }
    }

    private void writeMeta(File meta, int index, long bytes) {
        try {
            java.util.Properties props = new java.util.Properties();
            props.setProperty("index", String.valueOf(index));
            props.setProperty("bytes", String.valueOf(bytes));
            try (FileOutputStream fos = new FileOutputStream(meta)) {
                props.store(fos, "zyro hls resume");
            }
        } catch (Exception ignored) { }
    }

    private long fetchSegment(String url, String byteRange, OutputStream out,
                              Control control, Db.Item it, long baseBytes) throws Exception {
        HttpURLConnection conn = Analyzer.open(url, "GET",
            byteRange != null ? "bytes=" + byteRange : null,
            Analyzer.refererFromExtra(it.extra));
        control.conn = conn;
        try {
            int code = conn.getResponseCode();
            if (code >= 400) throw new java.io.IOException("HTTP " + code);
            long expected = conn.getContentLengthLong();
            long written = 0;
            byte[] buf = new byte[65536];
            try (InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (control.cancel || control.pause) break;
                    out.write(buf, 0, n);
                    written += n;
                }
            }
            if (!control.cancel && !control.pause && expected > 0 && written < expected) {
                throw new java.io.IOException("Segment stopped early");
            }
            return written;
        } finally {
            control.conn = null;
            conn.disconnect();
        }
    }

    private void finishStopped(long id, Control control) {
        Db db = Db.get(this);
        Db.Item it = db.getItem(id);
        if (it == null) return;
        if (YtDlpMediaEngine.isRequest(it.extra)) {
            YtDlpMediaEngine.cleanup(this, id);
            it.total = -1;
            it.downloaded = 0;
        }
        if (control.cancel) {
            partialFile(this, id).delete();
            it.status = Db.CANCELLED; it.downloaded = 0;
        } else {
            it.status = Db.PAUSED;
            if (YtDlpMediaEngine.isRequest(it.extra))
                it.error = "Paused. Platform streams restart from the beginning when resumed.";
        }
        it.speed = 0;
        if (!YtDlpMediaEngine.isRequest(it.extra)) it.error = "";
        db.update(it);
    }

    private void fail(Db.Item it, String message, boolean retryable) {
        Control c = CURRENT.get();
        if (c != null) c.retryable = retryable;
        it.status = Db.FAILED;
        YtDlpMediaEngine.lastFileStatus = "failed";
        YtDlpMediaEngine.lastFileExists = false;
        it.error = message;
        it.speed = 0;
        Db.get(this).update(it);
        // Failure is terminal here; the user explicitly starts any subsequent retry.
    }

    /** Copies the finished file into the custom folder, or Download/Zyro/... via MediaStore. */
    private void complete(Db.Item it, File partial) throws Exception {
        String note = "";
        if (it.extra != null && it.extra.startsWith(AUDIO_ONLY)) {
            File audio = new File(partial.getAbsolutePath() + ".m4a");
            if (MediaTools.copyAudioTrack(partial, audio)) {
                partial.delete();
                partial = audio;
                int dot = it.filename.lastIndexOf('.');
                it.filename = (dot > 0 ? it.filename.substring(0, dot) : it.filename) + ".m4a";
                it.kind = LinkLogic.AUDIO;
                it.mime = "audio/mp4";
                it.total = audio.length();
            } else {
                audio.delete();
                note = "Sound could not be separated, so the video was saved.";
            }
        }
        String mime = it.mime == null || it.mime.isEmpty() ? "application/octet-stream" : it.mime;
        Uri custom = SafStorage.copyToCustomFolder(this, partial, it.filename, mime, it.kind);
        if (custom != null) {
            String shown = MediaTools.displayName(this, custom);
            if (shown != null && !shown.isEmpty()) it.filename = shown;
            it.uri = custom.toString();
            recordFinalFile(custom, it.filename, "Custom folder");
            if (!YtDlpMediaEngine.lastFileExists || YtDlpMediaEngine.lastFileSize <= 0
                    || !validOutputExtension(YtDlpMediaEngine.lastOutputFilename, it.kind)) {
                try { getContentResolver().delete(custom, null, null); } catch (Exception ignored) { }
                throw new java.io.IOException("SAF save verification failed (missing, zero bytes, or invalid extension).");
            }
            partial.delete();
            it.total = YtDlpMediaEngine.lastFileSize;
            it.downloaded = YtDlpMediaEngine.lastFileSize;
            YtDlpMediaEngine.lastSaveLocation = "Custom folder";
            it.status = Db.COMPLETED;
            it.downloaded = it.total;
            it.speed = 0;
            it.error = note;
            Db.get(this).update(it);
            alert(it, "Download complete", it.filename);
            return;
        }
        boolean customWanted = !new Prefs(this).customFolderUri().isEmpty();
        String folder = LinkLogic.folderForKind(it.kind);
        if (android.os.Build.VERSION.SDK_INT < 29) {
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                throw new java.io.IOException("Storage permission is required on Android 7–9. Grant it, then retry this download.");
            }
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File targetDir = new File(downloads, folder.replaceFirst("^Download/", ""));
            if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
                throw new java.io.IOException("Could not create " + targetDir.getAbsolutePath());
            }
            Set<String> taken = new HashSet<>();
            File[] existing = targetDir.listFiles();
            if (existing != null) for (File file : existing) taken.add(file.getName().toLowerCase(Locale.US));
            String finalName = LinkLogic.uniqueName(it.filename, taken);
            File target = new File(targetDir, finalName);
            try (InputStream in = new FileInputStream(partial);
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[65536]; int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                out.getFD().sync();
            }
            if (!target.isFile() || target.length() <= 0 || !validOutputExtension(finalName, it.kind)) {
                target.delete();
                throw new java.io.IOException("Saved file verification failed (missing, zero bytes, or invalid extension).");
            }
            partial.delete();
            it.filename = finalName;
            it.uri = Uri.fromFile(target).toString();
            it.total = target.length(); it.downloaded = target.length();
            it.status = Db.COMPLETED; it.speed = 0; it.debug = ""; it.error = note;
            YtDlpMediaEngine.lastFileStatus = "saved";
            YtDlpMediaEngine.lastOutputFilename = finalName;
            YtDlpMediaEngine.lastOutputExtension = finalName.contains(".")
                ? finalName.substring(finalName.lastIndexOf('.')).toLowerCase(Locale.US) : "unknown";
            YtDlpMediaEngine.lastSaveLocation = target.getAbsolutePath();
            YtDlpMediaEngine.lastFileExists = true;
            YtDlpMediaEngine.lastFileSize = target.length();
            YtDlpMediaEngine.lastBytesWritten = target.length();
            Db.get(this).update(it);
            alert(it, "Download complete", finalName);
            return;
        }
        Set<String> taken = new HashSet<>();
        try (android.database.Cursor c = getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String rp = c.getString(1);
                    if (rp != null && rp.replaceAll("/$", "").equals(folder)) {
                        taken.add(c.getString(0).toLowerCase(Locale.US));
                    }
                }
            }
        } catch (Exception ignored) { }
        String finalName = LinkLogic.uniqueName(it.filename, taken);

        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, finalName);
        v.put(MediaStore.MediaColumns.MIME_TYPE,
            it.mime == null || it.mime.isEmpty() ? "application/octet-stream" : it.mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new java.io.IOException("Could not create file");
        try {
            try (InputStream in = new FileInputStream(partial);
                 OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException("Could not open file");
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            }
            recordFinalFile(uri, finalName, folder);
            if (!YtDlpMediaEngine.lastFileExists || YtDlpMediaEngine.lastFileSize <= 0
                    || !validOutputExtension(YtDlpMediaEngine.lastOutputFilename, it.kind)) {
                throw new java.io.IOException("MediaStore save verification failed (missing, zero bytes, or invalid extension).");
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (getContentResolver().update(uri, done, null, null) <= 0) {
                throw new java.io.IOException("MediaStore could not publish the verified file.");
            }
        } catch (Exception saveError) {
            try { getContentResolver().delete(uri, null, null); } catch (Exception ignored) { }
            YtDlpMediaEngine.lastFileStatus = "failed";
            YtDlpMediaEngine.lastFileExists = false;
            throw saveError;
        }
        partial.delete();

        it.filename = finalName;
        it.uri = uri.toString();
        YtDlpMediaEngine.lastSaveLocation = folder;
        it.total = YtDlpMediaEngine.lastFileSize;
        it.downloaded = YtDlpMediaEngine.lastFileSize;
        it.status = Db.COMPLETED;
        it.downloaded = it.total;
        it.speed = 0;
        it.debug = "";
        it.error = customWanted
            ? "Custom folder was not available, so the file was saved in Download/Zyro."
            : note;
        Db.get(this).update(it);
        alert(it, "Download complete", finalName);
    }

    private static boolean validOutputExtension(String filename, String kind) {
        if (filename == null) return false;
        int dot = filename.lastIndexOf('.');
        if (dot < 1 || dot == filename.length() - 1) return false;
        String ext = filename.substring(dot + 1).toLowerCase(Locale.US);
        String type = kind == null ? "" : kind.toLowerCase(Locale.US);
        if (type.contains("image")) return java.util.Arrays.asList("jpg", "jpeg", "png", "webp", "gif", "avif").contains(ext);
        if (type.contains("audio")) return java.util.Arrays.asList("m4a", "mp3", "aac", "ogg", "opus", "wav").contains(ext);
        return java.util.Arrays.asList("mp4", "m4v", "mov", "webm").contains(ext);
    }

    private void recordFinalFile(Uri uri, String fallbackName, String fallbackFolder) {
        YtDlpMediaEngine.lastFileStatus = "saved";
        YtDlpMediaEngine.lastOutputFilename = fallbackName == null ? "unknown" : fallbackName;
        YtDlpMediaEngine.lastSaveLocation = fallbackFolder == null ? "unknown" : fallbackFolder;
        YtDlpMediaEngine.lastFileExists = false;
        YtDlpMediaEngine.lastFileSize = 0;
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME,
                    android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) YtDlpMediaEngine.lastOutputFilename = name;
                int sizeColumn = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                    YtDlpMediaEngine.lastFileSize = cursor.getLong(sizeColumn);
                }
                YtDlpMediaEngine.lastFileExists = YtDlpMediaEngine.lastFileSize > 0;
            }
        } catch (Exception ignored) { }
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.RELATIVE_PATH}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String path = cursor.getString(0);
                if (path != null && !path.isEmpty()) YtDlpMediaEngine.lastSaveLocation = path.replaceAll("/$", "");
            }
        } catch (Exception ignored) { }
        int dot = YtDlpMediaEngine.lastOutputFilename.lastIndexOf('.');
        YtDlpMediaEngine.lastOutputExtension = dot >= 0
            ? YtDlpMediaEngine.lastOutputFilename.substring(dot).toLowerCase(Locale.US) : "unknown";
        YtDlpMediaEngine.lastBytesWritten = YtDlpMediaEngine.lastFileSize;
    }

    private boolean isOnWifi() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Exception e) {
            return false;
        }
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Zyro Downloader download progress");
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent serviceIntent(String action, long id, int req) {
        Intent i = new Intent(this, DownloadService.class);
        i.setAction(action);
        i.putExtra("id", id);
        return PendingIntent.getService(this, req, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildStartupNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("tab", 1);
        PendingIntent openPi = PendingIntent.getActivity(this, 7, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_zyro)
            .setContentTitle("Zyro Downloader")
            .setContentText("Starting queued download…")
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build();
    }

    private Notification buildNotification(Db.Item it, String title) {
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("tab", 1);
        PendingIntent openPi = PendingIntent.getActivity(this, 7, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_zyro)
            .setContentTitle(title)
            .setContentText(it.filename + (it.percent() >= 0 ? "  •  " + it.percent() + "%" : "")
                + (it.speed > 0 ? "  •  " + LinkLogic.formatSize(it.speed) + "/s" : ""))
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true);
        int pct = it.percent();
        if (pct >= 0) b.setProgress(100, pct, false);
        else b.setProgress(0, 0, true);
        if (Db.PAUSED.equals(it.status)) {
            Intent resume = new Intent(this, DownloadService.class);
            resume.setAction(ACTION_START);
            resume.putExtra("id", it.id);
            PendingIntent resumePi = PendingIntent.getForegroundService(this, 11, resume,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(null, "Resume", resumePi).build());
        } else {
            b.addAction(new Notification.Action.Builder(null, "Pause",
                serviceIntent(ACTION_PAUSE, it.id, 12)).build());
        }
        b.addAction(new Notification.Action.Builder(null, "Cancel",
            serviceIntent(ACTION_CANCEL, it.id, 13)).build());
        return b.build();
    }

    private void notifyProgress(Db.Item it, String title, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastNotify < 1000) return;
        lastNotify = now;
        if (foregroundId == it.id || foregroundId == -1) {
            foregroundId = it.id;
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(FG_ID, buildNotification(it, title));
        }
    }

    private void alert(Db.Item it, String title, String text) {
        Prefs prefs = new Prefs(this);
        boolean complete = "Download complete".equals(title);
        boolean failed = "Download failed".equals(title);
        boolean paused = "Download paused".equals(title);
        if (complete && !prefs.completionAlerts()) return;
        if (failed && !prefs.failureAlerts()) return;
        if (paused && !prefs.pausedAlerts()) return;
        createChannel();
        PendingIntent pi;
        String actionLabel = null;
        PendingIntent actionPi = null;
        if (complete && it.uri != null && !it.uri.isEmpty()) {
            Intent open = new Intent(Intent.ACTION_VIEW);
            open.setDataAndType(Uri.parse(it.uri),
                it.mime == null || it.mime.isEmpty() ? "*/*" : it.mime);
            open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            pi = PendingIntent.getActivity(this, 21, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            actionLabel = "Open";
            actionPi = pi;
        } else if (failed || paused) {
            Intent main = new Intent(this, MainActivity.class);
            main.putExtra("tab", 1);
            pi = PendingIntent.getActivity(this, 21, main,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent retry = new Intent(this, DownloadService.class);
            retry.setAction(ACTION_START);
            retry.putExtra("id", it.id);
            actionPi = PendingIntent.getForegroundService(this, 22, retry,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            actionLabel = failed ? "Retry" : "Resume";
        } else {
            Intent main = new Intent(this, MainActivity.class);
            main.putExtra("tab", 1);
            pi = PendingIntent.getActivity(this, 21, main,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_zyro)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true);
        if (actionLabel != null && actionPi != null) {
            b.addAction(new Notification.Action.Builder(null, actionLabel, actionPi).build());
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(2000 + (int) (it.id % 10000), b.build());
    }

    @Override public void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }
}
