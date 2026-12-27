package com.zyro.downloader;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Zyro Downloader: downloads, offline media studio and settings. */
public class MainActivity extends Activity {
    private static final int HOME = 0, STUDIO = 1, SETTINGS = 2;
    private static final int T_EXTRACT = 1, T_PHOTO = 2, T_TRIM_VIDEO = 3, T_MUTE = 4,
        T_SOUND = 5, T_TRIM_AUDIO = 6, T_JOIN = 7, T_RING = 8, T_INFO = 9,
        T_COMPRESS_VIDEO = 10, T_AUDIO_CLEAN = 11, T_CAPTIONS = 12, T_AUDIO_CONVERT = 13;

    private static final int PICK_FILE = 42;
    private static final int PICK_COOKIES = 43;

    private Ui ui;
    private Prefs prefs;
    private Db db;
    private FrameLayout content;
    private LinearLayout listBox;
    private String listSignature = "";
    private Dialog sheet;
    private int screen = HOME;
    private final Handler handler = new Handler();
    private final ExecutorService bg = Executors.newFixedThreadPool(2);

    private String urlText = "";
    private boolean analyzing = false;
    private Button goButton;
    private String filter = null;
    private String search = "";
    private boolean searchOpen = false;
    private boolean selectMode = false;
    private final java.util.Set<Long> selectedIds = new java.util.HashSet<>();

    private String toolsResult = "";
    private int pendingTool = 0;
    private Uri firstUri = null;
    private Uri studioUri = null;
    private String studioName = "";
    private String studioKind = "";
    private boolean suppressBackgroundPause = false;
    private java.io.File pendingUpdateApk;
    private Uri pendingUpdateUri;
    private String pendingUpdateVersion = "";
    private UpdateManager.Release latestRelease;
    private TextView updateStatusView;
    private Button updateActionButton;
    private boolean startupRequirementsActive;
    private boolean waitingForBatterySettings;
    private boolean refreshSettingsOnResume;
    private final UpdateManager.Listener updateListener = new UpdateManager.Listener() {
        @Override public void onStarted(String versionName) {
            try {
                setUpdateStatus("Downloading v" + versionName + "… You can leave this screen — it continues in the background.");
                if (updateActionButton != null) updateActionButton.setText("Cancel update download");
            } catch (Exception ignored) { }
        }
        @Override public void onProgress(int percent, long downloaded, long total) {
            try {
                String text = percent >= 0
                    ? "Downloading update… " + percent + "%  •  " + LinkLogic.formatSize(downloaded)
                        + (total > 0 ? " of " + LinkLogic.formatSize(total) : "")
                    : "Downloading update…  " + LinkLogic.formatSize(downloaded);
                setUpdateStatus(text);
            } catch (Exception ignored) { }
        }
        @Override public void onComplete(String versionName, Uri apkUri) {
            try {
                pendingUpdateUri = apkUri;
                pendingUpdateVersion = versionName;
                setUpdateStatus("Update v" + versionName + " downloaded to Download/Zyro/Updates. Tap Install to update.");
                if (updateActionButton != null) {
                    updateActionButton.setText("Install downloaded update");
                    updateActionButton.setEnabled(true);
                }
                toast("Update v" + versionName + " downloaded. Tap Install when ready.");
            } catch (Exception ignored) { }
        }
        @Override public void onFailed(String versionName, String message) {
            try {
                if (message != null && message.equals("cancelled")) {
                    setUpdateStatus("Update download cancelled.");
                } else {
                    setUpdateStatus(message == null || message.isEmpty()
                        ? "Update download failed. Please try again."
                        : message);
                }
                refreshUpdateButton();
            } catch (Exception ignored) { }
        }
    };

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            if (screen == HOME) refreshList(false);
            handler.postDelayed(this, 1200);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        prefs = new Prefs(this);
        setTheme(prefs.isDark(this) ? R.style.Theme_Zyro_Dark : R.style.Theme_Zyro_Light);
        super.onCreate(saved);
        ui = new Ui(prefs.isDark(this));
        db = Db.get(this);
        if (saved == null) db.recoverInterruptedIfIdle(this);
        RuntimeSelfCheck.runAtStartup(getApplicationContext());
        getWindow().setStatusBarColor(ui.bg);
        getWindow().setNavigationBarColor(ui.bg);
        if (!ui.dark) {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        if (saved != null) {
            screen = saved.getInt("screen", HOME);
            urlText = saved.getString("url", "");
            filter = saved.getString("filter");
            pendingTool = saved.getInt("tool", 0);
            String first = saved.getString("first");
            if (first != null) firstUri = Uri.parse(first);
        }
        content = new FrameLayout(this);
        content.setBackgroundColor(ui.bg);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars()
                    | WindowInsetsCompat.Type.displayCutout()
                    | WindowInsetsCompat.Type.navigationBars());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return windowInsets;
        });
        setContentView(content);
        ViewCompat.requestApplyInsets(content);
        show(screen);
        handler.postDelayed(refresher, 1200);
        UpdateManager.cleanupOldUpdates(this);
        UpdateManager.setListener(updateListener);
        UpdateManager.resumeTrackedDownload(this);
        maybeAutoUpdateCheck();
        if (saved == null) handleShare(getIntent());
        handler.post(this::showStartupRequirements);
    }

    @Override protected void onResume() {
        super.onResume();
        if (waitingForBatterySettings) {
            waitingForBatterySettings = false;
            showStorageReadyDialog();
        }
        if (refreshSettingsOnResume && screen == SETTINGS) {
            refreshSettingsOnResume = false;
            show(SETTINGS);
        }
        // Returning from "install unknown apps" settings: resume the installer.
        try {
            if (pendingUpdateApk != null && pendingUpdateApk.isFile() && UpdateManager.canInstall(this)) {
                java.io.File apk = pendingUpdateApk;
                pendingUpdateApk = null;
                UpdateManager.installApk(this, apk);
            }
        } catch (Exception ignored) {
            pendingUpdateApk = null;
        }
        maybeAutoUpdateCheck();
    }

    /**
     * Show first-launch operational requirements before the user starts downloads.
     * Android 10+ scoped storage is already available through MediaStore and does
     * not need the deprecated broad storage permission.
     */
    private void showStartupRequirements() {
        if (startupRequirementsActive || isFinishing() || isDestroyed()) return;
        boolean notificationsReady = Build.VERSION.SDK_INT < 33
            || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean batteryReady = Build.VERSION.SDK_INT < 23 || isBatteryUnrestricted();
        boolean storageAcknowledged = getSharedPreferences("zyro_startup", MODE_PRIVATE)
            .getBoolean("storage_ack", false);
        if (storageAcknowledged && notificationsReady && batteryReady) {
            return;
        }
        startupRequirementsActive = true;
        if (!notificationsReady) {
            new AlertDialog.Builder(this)
                .setTitle("Allow notifications")
                .setMessage("Allow notifications so download progress, completed downloads, and update status can be shown reliably in the background.")
                .setCancelable(false)
                .setPositiveButton("Allow", (dialog, which) -> requestPermissions(
                    new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 5))
                .setNegativeButton("Not now", (dialog, which) -> continueStartupRequirements())
                .show();
            return;
        }
        continueStartupRequirements();
    }

    private void continueStartupRequirements() {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28
                && !getSharedPreferences("zyro_startup", MODE_PRIVATE).getBoolean("legacy_storage_denied", false)
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 6);
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && !isBatteryUnrestricted()) {
            new AlertDialog.Builder(this)
                .setTitle("Allow background downloads")
                .setMessage("Set Zyro Downloader battery usage to Unrestricted so downloads can continue when the screen is off or you leave the app.")
                .setCancelable(false)
                .setPositiveButton("Open battery settings", (dialog, which) -> {
                    waitingForBatterySettings = requestUnrestrictedBattery();
                    if (!waitingForBatterySettings) showStorageReadyDialog();
                })
                .setNegativeButton("Not now", (dialog, which) -> showStorageReadyDialog())
                .show();
            return;
        }
        showStorageReadyDialog();
    }

    private void showStorageReadyDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (getSharedPreferences("zyro_startup", MODE_PRIVATE)
                .getBoolean("storage_ack", false)) {
            startupRequirementsActive = false;
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Storage is ready")
            .setMessage(Build.VERSION.SDK_INT <= 28
                ? "Android 7–9 uses the legacy Download/Zyro folder. If storage permission was denied, enable Files and media access in Android App settings before saving."
                : "This Android version uses protected scoped storage. Zyro Downloader saves downloads safely to Download/Zyro through MediaStore.")
            .setCancelable(false)
            .setPositiveButton("Continue", (dialog, which) -> {
                getSharedPreferences("zyro_startup", MODE_PRIVATE).edit()
                    .putBoolean("storage_ack", true).apply();
                startupRequirementsActive = false;
            })
            .show();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 5) continueStartupRequirements();
        else if (requestCode == 6) {
            boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            getSharedPreferences("zyro_startup", MODE_PRIVATE).edit()
                .putBoolean("legacy_storage_denied", !granted).apply();
            if (!granted) toast("Legacy Downloads access was denied. Saving to Download/Zyro will require this permission.");
            continueStartupRequirements();
        }
        else if (requestCode == REQUEST_DEBUG_REPORT_STORAGE) {
            String report = pendingDebugReport;
            pendingDebugReport = null;
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && report != null) {
                writeLocalDebugReport(report);
            } else toast("Storage permission was not granted; report was not saved.");
        }
    }

    /** Silent background update check (throttled to once every 6 hours). */
    private void maybeAutoUpdateCheck() {
        try {
            if (!UpdateManager.autoCheckDue(this)) return;
            UpdateManager.checkSilently(this, (release, newer, error) -> {
                if (newer && release != null) {
                    try { runOnUiThread(() -> showUpdateSheet(release)); } catch (Exception ignored) { }
                }
            });
        } catch (Exception ignored) { }
    }

    private void manualUpdateCheck(TextView status, Button button) {
        button.setEnabled(false);
        status.setText("Checking…");
        bg.execute(() -> {
            String message;
            UpdateManager.Release release = null;
            boolean newer = false;
            try {
                release = UpdateManager.fetchLatest(this);
                newer = UpdateManager.isNewer(this, release);
                message = newer ? "" : "You're up to date (v" + versionName() + ")";
            } catch (Exception e) {
                message = e.getMessage() == null || e.getMessage().isEmpty()
                    ? "Could not check for updates right now." : e.getMessage();
            }
            final UpdateManager.Release found = release;
            final boolean available = newer;
            final String text = message;
            runOnUiThread(() -> {
                if (found != null) latestRelease = found;
                button.setEnabled(true);
                status.setText(text);
                if (available && found != null) showUpdateSheet(found);
                else refreshUpdateButton();
            });
        });
    }

    private void showUpdateSheet(UpdateManager.Release release) {
        try {
            if (release == null) return;
            latestRelease = release;
            // Already downloaded earlier? Offer offline install instead of re-download.
            if (UpdateManager.hasDownloadedUpdate(this, release.versionName)) {
                Uri uri = UpdateManager.mediaStoreUriFor(this, UpdateManager.apkFileName(release.versionName));
                pendingUpdateUri = uri;
                pendingUpdateVersion = release.versionName;
                setUpdateStatus("Update v" + release.versionName
                    + " is already in Download/Zyro/Updates. Tap Install to update offline.");
                refreshUpdateButton();
                if (screen == SETTINGS) refreshUpdateArea();
                return;
            }
            if (UpdateManager.activeDownloadId() > 0) {
                setUpdateStatus("Downloading v" + UpdateManager.activeVersion()
                    + "… in the background (system Downloads). You can keep using the app.");
                refreshUpdateButton();
                if (screen == SETTINGS) refreshUpdateArea();
                return;
            }
            if (isFinishing() || isDestroyed()) return;
            LinearLayout box = openSheet("Update available");
            String size = release.sizeBytes > 0 ? "  •  " + LinkLogic.formatSize(release.sizeBytes) : "";
            box.addView(ui.text(this,
                "v" + versionName() + "  ->  v" + release.versionName + size, 14, ui.accent, true));
            if (release.releaseNotes != null && !release.releaseNotes.trim().isEmpty()) {
                box.addView(ui.spacer(this, 8));
                box.addView(ui.text(this, release.releaseNotes.trim(), 13, ui.muted, false));
            }
            box.addView(ui.spacer(this, 8));
            box.addView(ui.text(this,
                "Download runs in the background (system Downloads notification) and saves to Download/Zyro/Updates — you can leave this screen and use other apps.",
                13, ui.muted, false));
            box.addView(ui.spacer(this, 14));
            Button updateNow = ui.liquidButton(this, "Update now");
            updateNow.setMinHeight(dp(52));
            ui.pressEffect(updateNow);
            updateNow.setOnClickListener(v -> startUpdateDownload(release));
            box.addView(updateNow, ui.matchWrap());
            box.addView(ui.spacer(this, 8));
            Button later = ui.ghostButton(this, "Later");
            later.setOnClickListener(v -> dismissSheet());
            box.addView(later, ui.matchWrap());
            if (sheet != null && !isFinishing() && !isDestroyed()) sheet.show();
        } catch (Exception ignored) {
            // An update dialog must never crash or close the app.
        }
    }

    private void startUpdateDownload(UpdateManager.Release release) {
        try {
            dismissSheet();
            latestRelease = release;
            long id = UpdateManager.startDownload(this, release);
            if (id < 0) {
                String reason = UpdateManager.lastStartError();
                if (reason == null || reason.trim().isEmpty()) reason = "Could not start the update download. Please try again.";
                setUpdateStatus(reason);
                refreshUpdateButton();
                toast(reason);
                return;
            }
            setUpdateStatus("Downloading v" + release.versionName
                + "… in the background (system Downloads). You can keep using the app.");
            refreshUpdateButton();
            if (screen == SETTINGS) refreshUpdateArea();
            toast("Update downloading in the background — see the system Downloads notification.");
        } catch (Exception e) {
            String reason = e.getMessage();
            if (reason == null || reason.trim().isEmpty()) reason = "Unexpected error while starting the update download.";
            setUpdateStatus(reason);
            refreshUpdateButton();
            toast(reason);
        }
    }

    private void setUpdateStatus(String text) {
        if (updateStatusView != null) updateStatusView.setText(text == null ? "" : text);
    }

    private void refreshUpdateButton() {
        if (updateActionButton == null) return;
        boolean downloading = UpdateManager.activeDownloadId() > 0;
        boolean readyToInstall = pendingUpdateUri != null
            || (latestRelease != null && UpdateManager.hasDownloadedUpdate(this, latestRelease.versionName));
        if (downloading) {
            updateActionButton.setText("Cancel update download");
            updateActionButton.setEnabled(true);
        } else if (readyToInstall) {
            updateActionButton.setText("Install downloaded update");
            updateActionButton.setEnabled(true);
        } else if (latestRelease != null) {
            updateActionButton.setText("Download update v" + latestRelease.versionName);
            updateActionButton.setEnabled(true);
        } else {
            updateActionButton.setText("Check for updates");
            updateActionButton.setEnabled(true);
        }
    }

    private void refreshUpdateArea() {
        refreshUpdateButton();
        if (updateStatusView != null && UpdateManager.activeDownloadId() > 0) {
            String cur = updateStatusView.getText() == null ? "" : updateStatusView.getText().toString();
            if (cur.isEmpty()) {
                setUpdateStatus("Downloading v" + UpdateManager.activeVersion()
                    + "… in the background (system Downloads).");
            }
        }
    }

    private void onUpdateActionClicked() {
        if (UpdateManager.activeDownloadId() > 0) {
            UpdateManager.cancelDownload(this);
            return;
        }
        Uri uri = pendingUpdateUri;
        String ver = pendingUpdateVersion;
        if ((uri == null || ver == null || ver.isEmpty()) && latestRelease != null) {
            ver = latestRelease.versionName;
            uri = UpdateManager.mediaStoreUriFor(this, UpdateManager.apkFileName(ver));
            if (uri != null) {
                pendingUpdateUri = uri;
                pendingUpdateVersion = ver;
            }
        }
        if (uri != null) {
            installPendingUpdate(uri, ver);
            return;
        }
        if (latestRelease != null) {
            startUpdateDownload(latestRelease);
            return;
        }
        if (updateStatusView != null && updateActionButton != null) {
            manualUpdateCheck(updateStatusView, updateActionButton);
        }
    }

    private void installPendingUpdate(final Uri apkUri, final String versionName) {
        if (apkUri == null) {
            toast("Downloaded update not found. Please download it again.");
            return;
        }
        if (!UpdateManager.canInstall(this)) {
            pendingUpdateUri = apkUri;
            pendingUpdateVersion = versionName;
            toast("Allow installs for Zyro Downloader, then tap Install again.");
            UpdateManager.openInstallPermission(this);
            return;
        }
        // Verify first, then install via FileProvider copy (works for public Downloads files).
        bg.execute(() -> {
            String error;
            java.io.File apk = null;
            try {
                String fileName = UpdateManager.apkFileName(versionName);
                long expected = latestRelease != null && versionName != null
                    && versionName.equals(latestRelease.versionName) ? latestRelease.sizeBytes : -1;
                String sha = latestRelease != null && versionName != null
                    && versionName.equals(latestRelease.versionName) ? latestRelease.sha256 : "";
                error = UpdateManager.verifyDownloadedApk(this, apkUri, fileName, expected, sha);
                if (error == null) apk = UpdateManager.copyToCacheForInstall(this, apkUri);
            } catch (Exception e) {
                error = "Could not open the downloaded update. Please try again.";
            }
            final String fError = error;
            final java.io.File fApk = apk;
            runOnUiThread(() -> {
                if (fError != null) {
                    setUpdateStatus(fError);
                    toast(fError);
                    return;
                }
                try {
                    if (!UpdateManager.installApk(this, fApk)) {
                        toast("Could not open the installer. Please try again.");
                    }
                } catch (Exception e) {
                    toast("Could not open the installer. Please try again.");
                }
            });
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("screen", screen);
        out.putString("url", urlText);
        out.putString("filter", filter);
        out.putInt("tool", pendingTool);
        if (firstUri != null) out.putString("first", firstUri.toString());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!handleShare(intent)) show(HOME);
    }

    /** A link shared from another app is checked at once and opens the download sheet. */
    private boolean handleShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return false;
        String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (shared == null) return false;
        urlText = LinkLogic.cleanUrl(shared);
        show(HOME);
        analyze();
        return true;
    }

    @Override protected void onStop() {
        super.onStop();
        if (!suppressBackgroundPause && !prefs.backgroundDownloads() && !isChangingConfigurations()) {
            for (Db.Item it : db.activeItems()) DownloadService.pause(this, it.id);
        }
        suppressBackgroundPause = false;
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(refresher);
        dismissSheet();
        bg.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (selectMode) {
            selectMode = false;
            selectedIds.clear();
            show(HOME);
        } else if (screen != HOME) {
            studioUri = null;
            show(HOME);
        } else super.onBackPressed();
    }

    // ------------------------------------------------------------- Shell

    private void show(int target) {
        screen = target;
        listBox = null;
        goButton = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(10), dp(16), dp(16));
        scroll.addView(page);
        if (target == STUDIO) buildStudio(page);
        else if (target == SETTINGS) buildSettings(page);
        else buildHome(page);
        content.removeAllViews();
        content.addView(scroll);
    }

    private View titleBar(String title) {
        LinearLayout bar = ui.row(this);
        // Keep the header clear of the status bar (Studio top-bar clipping fix).
        bar.setPadding(0, dp(6), 0, 0);
        Button back = iconButton("←");
        back.setContentDescription("Back");
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView t = ui.text(this, title, 22, ui.text, true);
        t.setPadding(dp(10), 0, 0, 0);
        bar.addView(t, ui.weight(1f));
        bar.setPadding(0, 0, 0, dp(16));
        return bar;
    }

    // ------------------------------------------------------------- Home

    private void buildHome(LinearLayout page) {
        LinearLayout header = ui.row(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.zyro_logo);
        logo.setContentDescription("Zyro Downloader logo");
        header.addView(logo, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView name = ui.text(this, "Zyro Downloader", 19, ui.text, true);
        name.setMaxLines(1);
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.setAutoSizeTextTypeUniformWithConfiguration(13, 19, 1,
            android.util.TypedValue.COMPLEX_UNIT_SP);
        name.setPadding(dp(8), 0, dp(6), 0);
        header.addView(name, new LinearLayout.LayoutParams(0, dp(34), 1f));
        Button studio = chip("✦ Studio", false);
        studio.setOnClickListener(v -> { toolsResult = ""; studioUri = null; show(STUDIO); });
        header.addView(studio);
        Button account = iconButton(PlatformSessionManager.hasAnySession(this) ? "♙•" : "♙");
        account.setContentDescription("Platform login");
        account.setOnClickListener(v -> showPlatformChooser());
        header.addView(account, new LinearLayout.LayoutParams(dp(40), dp(40)));
        Button settings = iconButton("⚙");
        settings.setContentDescription("Settings");
        settings.setOnClickListener(v -> show(SETTINGS));
        header.addView(settings, new LinearLayout.LayoutParams(dp(42), dp(42)));
        page.addView(header);
        page.addView(ui.spacer(this, 18));

        // Redesigned link panel: one compact, premium surface; no extra modal/blocking step.
        LinearLayout card = ui.card(this);
        card.setPadding(dp(16), dp(15), dp(16), dp(14));
        LinearLayout inputRow = ui.row(this);
        TextView linkGlyph = ui.text(this, "🔗", 17, ui.accent, true);
        linkGlyph.setGravity(Gravity.CENTER);
        inputRow.addView(linkGlyph, new LinearLayout.LayoutParams(dp(30), dp(46)));
        EditText input = new EditText(this);
        input.setHint("Paste video, audio or image link");
        input.setHintTextColor(ui.muted);
        input.setTextColor(ui.text);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        input.setSelectAllOnFocus(false);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setPadding(dp(12), dp(8), dp(6), dp(8));
        input.setText(urlText);
        input.addTextChangedListener(watch(s -> urlText = s));
        inputRow.addView(input, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button clear = iconButton("✕");
        clear.setContentDescription("Clear link");
        clear.setOnClickListener(v -> input.setText(""));
        inputRow.addView(clear, new LinearLayout.LayoutParams(dp(38), dp(44)));
        card.addView(inputRow, ui.matchWrap());
        card.addView(ui.spacer(this, 12));
        goButton = ui.liquidButton(this, analyzing ? "Checking link…"
            : (urlText == null || urlText.trim().isEmpty() ? "Paste & Download" : "Download"));
        goButton.setTextSize(17);
        goButton.setMinHeight(dp(44));
        goButton.setPadding(dp(16), dp(6), dp(16), dp(6));
        goButton.setEnabled(!analyzing);
        ui.pressEffect(goButton);
        goButton.setOnClickListener(v -> {
            if (urlText.trim().isEmpty()) {
                String clip = clipboardText();
                if (clip == null || clip.trim().isEmpty()) {
                    toast("Copy a media link first.");
                    return;
                }
                String extracted = LinkLogic.extractFirstHttpUrl(clip);
                if (extracted.isEmpty()) {
                    toast("The clipboard does not contain a valid HTTP or HTTPS link.");
                    return;
                }
                input.setText(extracted);
            }
            analyze();
        });
        card.addView(goButton, ui.matchWrap());
        card.addView(ui.spacer(this, 9));
        TextView hint = ui.text(this, "Downloads continue in the background", 11, ui.muted, false);
        hint.setGravity(Gravity.CENTER);
        card.addView(hint, ui.matchWrap());
        page.addView(card);
        page.addView(ui.spacer(this, 12));

        LinearLayout chips = ui.row(this);
        addFilter(chips, "All", null);
        addFilter(chips, "Video", LinkLogic.VIDEO);
        addFilter(chips, "Audio", LinkLogic.AUDIO);
        addFilter(chips, "Image", LinkLogic.IMAGE);
        chips.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        Button find = iconButton("⌕");
        find.setContentDescription("Search files");
        find.setOnClickListener(v -> {
            searchOpen = !searchOpen;
            if (!searchOpen) search = "";
            show(HOME);
        });
        chips.addView(find, new LinearLayout.LayoutParams(dp(42), dp(42)));
        Button sort = iconButton("⇅");
        sort.setContentDescription("Sort files");
        sort.setOnClickListener(v -> showSortDialog());
        chips.addView(sort, new LinearLayout.LayoutParams(dp(42), dp(42)));
        page.addView(chips);
        page.addView(ui.spacer(this, 8));

        if (searchOpen) {
            EditText box = new EditText(this);
            box.setHint("Search files");
            box.setHintTextColor(ui.muted);
            box.setTextColor(ui.text);
            box.setSingleLine(true);
            box.setBackground(ui.rounded(ui.surface2, 14, this));
            box.setPadding(dp(14), dp(10), dp(14), dp(10));
            box.setText(search);
            box.setSelection(search.length());
            box.addTextChangedListener(watch(s -> { search = s; refreshList(true); }));
            page.addView(box, ui.matchWrap());
            page.addView(ui.spacer(this, 10));
        }

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        page.addView(listBox, ui.matchWrap());
        refreshList(true);
    }

    private void addFilter(LinearLayout row, String label, String value) {
        boolean sel = value == null ? filter == null : value.equals(filter);
        Button b = chip(label, sel);
        b.setOnClickListener(v -> { filter = value; show(HOME); });
        row.addView(b);
    }

    private void showSortDialog() {
        String[] labels = {"Newest", "Oldest", "Name A-Z", "Largest", "Smallest"};
        String[] values = {"newest", "oldest", "name", "size_desc", "size_asc"};
        int checked = java.util.Arrays.asList(values).indexOf(prefs.downloadSort());
        new AlertDialog.Builder(this)
            .setTitle("Sort files")
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                prefs.setDownloadSort(values[which]);
                d.dismiss();
                refreshList(true);
            })
            .show();
    }

    /** Rebuilds only the file list, and only when something changed, so typing is never lost. */
    private void refreshList(boolean force) {
        if (listBox == null) return;
        List<Db.Item> items = db.list(filter, search, false, 0, prefs.downloadSort());
        StringBuilder sig = new StringBuilder();
        for (Db.Item it : items) {
            sig.append(it.id).append(it.status).append(it.downloaded).append(it.filename)
                .append(it.error).append(';');
        }
        if (!force && sig.toString().equals(listSignature)) return;
        listSignature = sig.toString();
        listBox.removeAllViews();

        if (selectMode) listBox.addView(selectionBar());
        if (items.isEmpty()) {
            LinearLayout empty = ui.card(this);
            empty.addView(ui.text(this, search.isEmpty() ? "No files yet" : "Nothing found",
                16, ui.text, true));
            empty.addView(ui.spacer(this, 4));
            empty.addView(ui.text(this, search.isEmpty()
                ? "Copy a link and tap Paste and download." : "Try another name.",
                14, ui.muted, false));
            listBox.addView(empty);
            return;
        }
        for (Db.Item it : items) if (it.isActive()) listBox.addView(fileCard(it));
        for (Db.Item it : items) if (!it.isActive()) listBox.addView(fileCard(it));
    }

    private View selectionBar() {
        LinearLayout bar = ui.row(this);
        bar.addView(ui.text(this, selectedIds.size() + " selected", 15, ui.text, true), ui.weight(1f));
        Button del = chip("Delete", false);
        del.setTextColor(ui.danger);
        del.setOnClickListener(v -> confirmMultiDelete());
        bar.addView(del);
        Button cancel = chip("Cancel", false);
        cancel.setOnClickListener(v -> {
            selectMode = false;
            selectedIds.clear();
            refreshList(true);
        });
        bar.addView(cancel);
        bar.setPadding(0, 0, 0, dp(8));
        return bar;
    }

    private View fileCard(Db.Item it) {
        boolean picked = selectMode && selectedIds.contains(it.id);
        LinearLayout card = ui.card(this);
        card.setPadding(dp(14), dp(12), dp(6), dp(12));
        if (picked) {
            GradientDrawable g = ui.rounded(ui.surface2, 18, this);
            g.setStroke(dp(2), ui.accent);
            card.setBackground(g);
        }
        LinearLayout row = ui.row(this);
        TextView icon = ui.text(this, picked ? "✓"
            : LinkLogic.VIDEO.equals(it.kind) ? "▶" : LinkLogic.AUDIO.equals(it.kind) ? "♪"
            : LinkLogic.IMAGE.equals(it.kind) ? "▦" : "▤", 18, ui.accent, true);
        icon.setGravity(Gravity.CENTER);
        row.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, dp(6), 0);
        TextView name = ui.text(this, it.filename, 15, ui.text, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        texts.addView(ui.text(this, statusLine(it), 12, ui.muted, false));
        row.addView(texts, ui.weight(1f));
        if (!selectMode) {
            if (!Db.COMPLETED.equals(it.status)) {
                boolean running = Db.DOWNLOADING.equals(it.status) || Db.QUEUED.equals(it.status);
                boolean paused = Db.PAUSED.equals(it.status);
                String label = running ? "Pause" : paused ? "Resume" : "Retry";
                Button act = chip(label, false);
                act.setOnClickListener(v -> {
                    if (running) pauseItem(it);
                    else if (paused) resumeItem(it);
                    else retryItem(it);
                });
                row.addView(act);
            }
            Button more = iconButton("⋮");
            more.setContentDescription("More options for " + it.filename);
            more.setOnClickListener(v -> showFileMenu(it));
            row.addView(more, new LinearLayout.LayoutParams(dp(42), dp(42)));
        }
        card.addView(row);

        if (it.isActive()) {
            int pct = YtDlpMediaEngine.isRequest(it.extra)
                ? (int) Math.max(0, Math.min(100, it.downloaded)) : it.percent();
            ProgressBar bar = progressBar(Math.max(0, pct));
            bar.setIndeterminate(pct < 0 && Db.DOWNLOADING.equals(it.status));
            LinearLayout.LayoutParams blp = ui.matchWrap();
            blp.setMargins(0, dp(6), dp(8), 0);
            card.addView(bar, blp);
        }
        if (!it.error.isEmpty()) {
            card.addView(ui.spacer(this, 4));
            card.addView(ui.text(this, it.error, 12,
                Db.FAILED.equals(it.status) ? ui.danger : ui.accent, false));
        }

        card.setOnClickListener(v -> {
            if (selectMode) toggleSelected(it.id);
            else if (Db.COMPLETED.equals(it.status)) openItem(it);
        });
        card.setOnLongClickListener(v -> {
            selectMode = true;
            toggleSelected(it.id);
            return true;
        });
        return card;
    }

    private void toggleSelected(long id) {
        if (!selectedIds.remove(id)) selectedIds.add(id);
        refreshList(true);
    }

    private String statusLine(Db.Item it) {
        String label = LinkLogic.kindLabel(it.kind);
        switch (it.status) {
            case Db.DOWNLOADING: {
                int pct = YtDlpMediaEngine.isRequest(it.extra)
                    ? (int) Math.max(0, Math.min(100, it.downloaded)) : it.percent();
                return (pct >= 0 ? pct + "%" : LinkLogic.formatSize(it.downloaded))
                    + (it.speed > 0 ? "  •  " + LinkLogic.formatSize(it.speed) + "/s" : "");
            }
            case Db.QUEUED: return "Waiting";
            case Db.PAUSED: return YtDlpMediaEngine.isRequest(it.extra)
                ? "Paused · restarts from the beginning" : "Paused at " + LinkLogic.formatSize(it.downloaded);
            case Db.COMPLETED: return label + "  •  " + LinkLogic.formatSize(it.total);
            case Db.FAILED: return label + "  •  Failed";
            case Db.CANCELLED: return label + "  •  Cancelled";
            default: return label;
        }
    }

    private void pauseItem(Db.Item it) {
        DownloadService.pause(this, it.id);
        handler.postDelayed(() -> refreshList(true), 400);
    }

    private void resumeItem(Db.Item it) {
        Db.Item fresh = db.getItem(it.id);
        if (fresh == null || !Db.PAUSED.equals(fresh.status)) return;
        fresh.status = Db.QUEUED;
        fresh.error = "";
        db.update(fresh);
        DownloadService.start(this, fresh.id);
        refreshList(true);
    }

    /** Manual retry is distinct from pause/resume: failed/cancelled jobs start a fresh attempt. */
    private void retryItem(Db.Item it) {
        Db.Item fresh = db.getItem(it.id);
        if (fresh == null || Db.COMPLETED.equals(fresh.status)
                || Db.DOWNLOADING.equals(fresh.status) || Db.QUEUED.equals(fresh.status)) return;
        if (Db.CANCELLED.equals(fresh.status)) {
            fresh.downloaded = 0;
            fresh.total = -1;
        }
        fresh.status = Db.QUEUED;
        fresh.error = "";
        fresh.debug = "";
        fresh.speed = 0;
        db.update(fresh);
        DownloadService.start(this, fresh.id);
        refreshList(true);
    }

    private void showFileMenu(Db.Item it) {
        LinearLayout box = openSheet(it.filename);
        if (Db.COMPLETED.equals(it.status)) {
            boolean media = LinkLogic.VIDEO.equals(it.kind) || LinkLogic.AUDIO.equals(it.kind);
            sheetRow(box, media ? "Play" : "Open", false, () -> openItem(it));
            sheetRow(box, "Share", false, () -> shareItem(it));
            sheetRow(box, "Rename", false, () -> renameItem(it));
            if (media && !it.uri.isEmpty()) sheetRow(box, "Open in Studio", false, () -> {
                studioUri = Uri.parse(it.uri);
                studioName = it.filename;
                studioKind = it.kind;
                toolsResult = "";
                show(STUDIO);
            });
        } else if (Db.DOWNLOADING.equals(it.status) || Db.QUEUED.equals(it.status)) {
            sheetRow(box, "Pause", false, () -> pauseItem(it));
            sheetRow(box, "Cancel download", true, () -> confirmCancel(it));
        } else {
            if (Db.PAUSED.equals(it.status)) {
                sheetRow(box, "Resume", false, () -> resumeItem(it));
            } else {
                sheetRow(box, "Retry download", false, () -> retryItem(it));
            }
        }
        if (it.debug != null && !it.debug.trim().isEmpty()) {
            addDebugDetails(box, it.debug);
        }
        sheetRow(box, "Delete", true, () -> confirmDelete(it));
        sheet.show();
    }

    // ------------------------------------------------------------- Bottom sheet

    private LinearLayout openSheet(String title) {
        dismissSheet();
        sheet = new Dialog(this);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(18), dp(18), dp(22));
        GradientDrawable g = new GradientDrawable();
        g.setColor(ui.surface);
        float r = dp(24);
        g.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        scroll.setBackground(g);
        TextView t = ui.text(this, title, 16, ui.text, true);
        t.setMaxLines(3);
        box.addView(t);
        box.addView(ui.spacer(this, 8));
        scroll.addView(box);
        sheet.setContentView(scroll);
        Window w = sheet.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        return box;
    }

    private void sheetRow(LinearLayout box, String label, boolean danger, Runnable action) {
        Button b = ui.ghostButton(this, label);
        b.setTextSize(15);
        b.setTextColor(danger ? ui.danger : ui.text);
        b.setOnClickListener(v -> { dismissSheet(); action.run(); });
        LinearLayout.LayoutParams lp = ui.matchWrap();
        lp.setMargins(0, dp(8), 0, 0);
        box.addView(b, lp);
    }

    private void dismissSheet() {
        if (sheet != null && sheet.isShowing()) sheet.dismiss();
        sheet = null;
    }

    // ------------------------------------------------------------- Analyze and download

    private void analyze() {
        if (analyzing || bg.isShutdown()) return;
        analyzing = true;
        if (goButton != null) {
            goButton.setEnabled(false);
            goButton.setText("Checking link...");
        }
        final String url = urlText;
        bg.execute(() -> {
            YtDlpMediaEngine.Info platformInfo = null;
            String ext = LinkLogic.extensionOf(url);
            boolean direct = LinkLogic.VIDEO.equals(LinkLogic.kindForExtension(ext))
                || LinkLogic.AUDIO.equals(LinkLogic.kindForExtension(ext))
                || Hls.isHlsUrl(url) || Dash.isDashUrl(url);
            if (!direct && LinkLogic.isValidHttpUrl(url)) {
                platformInfo = YtDlpMediaEngine.inspect(getApplicationContext(), url);
            }
            Analyzer.Result r = null;
            if (platformInfo == null || !platformInfo.ok) r = Analyzer.analyze(url);
            final YtDlpMediaEngine.Info detected = platformInfo;
            final Analyzer.Result fallback = r;
            runOnUiThread(() -> {
                analyzing = false;
                if (isFinishing() || isDestroyed()) return;
                if (goButton != null) {
                    goButton.setEnabled(true);
                    goButton.setText("↓  Download");
                }
                if (detected != null && detected.ok && detected.isPlaylist) showPlaylistSheet(detected);
                else if (detected != null && detected.ok) showPlatformResultSheet(detected);
                else if (fallback != null && fallback.ok) showResultSheet(fallback);
                else if (detected != null && !detected.message.isEmpty()) {
                    LinearLayout box = openSheet("Could not open this link");
                    box.addView(ui.text(this, detected.message, 14, ui.muted, false));
                    if (fallback != null && !fallback.message.isEmpty()) {
                        box.addView(ui.spacer(this, 8));
                        box.addView(ui.text(this, fallback.message, 12, ui.muted, false));
                    }
                    addDebugDetails(box, detected.debug == null ? "" : YtDlpMediaEngine.debugText(detected.debug));
                    sheet.show();
                } else if (fallback != null) showResultSheet(fallback);
            });
        });
    }

    /** Collapsed "Debug details" box with a Copy button (never hides real diagnostics). */
    private void addDebugDetails(LinearLayout box, String debugText) {
        if (debugText == null || debugText.trim().isEmpty()) return;
        box.addView(ui.spacer(this, 12));
        LinearLayout debugBox = new LinearLayout(this);
        debugBox.setOrientation(LinearLayout.VERTICAL);
        debugBox.setBackground(ui.rounded(ui.surface2, 14, this));
        debugBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        Button toggle = ui.ghostButton(this, "Debug details  ▸");
        toggle.setTextSize(13);
        toggle.setMinHeight(dp(38)); toggle.setMinimumHeight(dp(38));
        TextView body = ui.text(this, debugText, 11, ui.muted, false);
        body.setVisibility(View.GONE);
        toggle.setOnClickListener(v -> {
            boolean show = body.getVisibility() != View.VISIBLE;
            body.setVisibility(show ? View.VISIBLE : View.GONE);
            toggle.setText(show ? "Debug details  ▾" : "Debug details  ▸");
        });
        debugBox.addView(toggle, ui.matchWrap());
        debugBox.addView(body, ui.matchWrap());
        Button copy = ui.ghostButton(this, "Copy debug details");
        copy.setTextSize(13);
        copy.setMinHeight(dp(38)); copy.setMinimumHeight(dp(38));
        LinearLayout.LayoutParams cp = ui.matchWrap();
        cp.setMargins(0, dp(8), 0, 0);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Zyro Downloader debug details", debugText));
                toast("Debug details copied.");
            }
        });
        debugBox.addView(copy, cp);
        box.addView(debugBox, ui.matchWrap());
    }

    private void showPlatformResultSheet(YtDlpMediaEngine.Info info) {
        String title = info.title == null || info.title.trim().isEmpty() ? info.provider : info.title;
        LinearLayout box = openSheet("Choose format");
        String source = info.provider == null || info.provider.trim().isEmpty() ? "Online platform" : info.provider;

        // Compact preview: thumbnail first, then title and source underneath.
        LinearLayout preview = ui.card(this);
        preview.setPadding(dp(12), dp(12), dp(12), dp(12));
        ImageView thumbnail = new ImageView(this);
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnail.setBackground(ui.cardBg(this));
        thumbnail.setClipToOutline(true);
        LinearLayout.LayoutParams imageLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(154));
        preview.addView(thumbnail, imageLp);
        loadPlatformThumbnail(info.thumbnail, thumbnail);
        preview.addView(ui.spacer(this, 9));
        TextView titleView = ui.text(this, title == null ? "Online media" : title, 15, ui.text, true);
        titleView.setMaxLines(2);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        preview.addView(titleView);
        preview.addView(ui.spacer(this, 3));
        preview.addView(ui.text(this, source, 12, ui.muted, false));
        preview.addView(ui.spacer(this, 3));
        String readyText = "Link ready" + (info.duration > 0
            ? "  •  " + LinkLogic.formatDuration(info.duration * 1000L) : "");
        preview.addView(ui.text(this, readyText, 12, ui.accent, true));
        box.addView(preview);
        box.addView(ui.spacer(this, 12));

        final int TAB_VIDEO = 0, TAB_AUDIO = 1, TAB_IMAGE = 2;
        final int[] selectedTab = { !info.videos.isEmpty() ? TAB_VIDEO
            : !info.audios.isEmpty() ? TAB_AUDIO : TAB_IMAGE };
        final int[] selectedVideo = {0};
        final int[] selectedAudio = {0};
        final int[] selectedImage = {0};
        final String[] audioFormats = {"mp3", "m4a", "wav", "opus"};
        final String[] audioNames = {"MP3", "M4A", "WAV", "OPUS"};
        final int[] selectedAudioFormat = {0};

        LinearLayout tabs = ui.row(this);
        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        String[] tabNames = {"Video", "Audio", "Image"};
        Button[] tabButtons = new Button[3];
        Runnable[] render = new Runnable[1];
        Button download = ui.liquidButton(this, "Download");

        render[0] = () -> {
            options.removeAllViews();
            int tab = selectedTab[0];
            for (int j = 0; j < 3; j++) {
                boolean available = j == TAB_VIDEO ? !info.videos.isEmpty()
                    : j == TAB_AUDIO ? !info.audios.isEmpty() : !info.images.isEmpty();
                tabButtons[j].setEnabled(available);
                tabButtons[j].setAlpha(available ? 1f : 0.42f);
                tabButtons[j].setBackground(j == tab ? ui.accentBg(this) : ui.rounded(ui.surface2, 16, this));
                tabButtons[j].setTextColor(j == tab ? ui.onAccent : ui.muted);
            }

            if (tab == TAB_VIDEO) {
                for (int i = 0; i < info.videos.size(); i++) {
                    final int index = i;
                    YtDlpMediaEngine.VideoOption option = info.videos.get(i);
                    String quality = option.height > 0 ? option.height + "p"
                        : (option.label == null || option.label.isEmpty() ? "Video" : option.label);
                    String note = i == 0 ? "Best quality" : i == 1 ? "Recommended" : "More compatible";
                    if (option.durationSeconds > 0) note += "  •  " + LinkLogic.formatDuration(option.durationSeconds * 1000L);
                    addFormatChoice(options, quality, formatNote(note, option.formatId, option.ext, option.videoCodec, option.audioCodec), MediaSizeEstimator.estimateDisplayBytes(option.size, -1, option.durationSeconds, option.bitrate, option.width, option.height, "video"), i == selectedVideo[0], () -> {
                        selectedVideo[0] = index;
                        render[0].run();
                    });
                }
            } else if (tab == TAB_AUDIO) {
                for (int i = 0; i < info.audios.size(); i++) {
                    final int index = i;
                    YtDlpMediaEngine.AudioOption option = info.audios.get(i);
                    String quality = option.bitrate > 0
                        ? Math.round(option.bitrate) + " kbps" : "Best available";
                    String note = i == 0 ? "Best audio" : "Standard";
                    if (option.durationSeconds > 0) note += "  •  " + LinkLogic.formatDuration(option.durationSeconds * 1000L);
                    addFormatChoice(options, quality, formatNote(note, option.formatId, option.ext, option.extractorProfile, ""), MediaSizeEstimator.estimateBytes(option.size, -1, option.durationSeconds, option.bitrate), i == selectedAudio[0], () -> {
                        selectedAudio[0] = index;
                        render[0].run();
                    });
                }
                options.addView(ui.spacer(this, 8));
                LinearLayout audioPills = ui.row(this);
                for (int i = 0; i < audioFormats.length; i++) {
                    final int index = i;
                    Button format = selectedAudioFormat[0] == i
                        ? ui.primaryButton(this, audioNames[i]) : ui.ghostButton(this, audioNames[i]);
                    format.setTextSize(11);
                    format.setMinWidth(0); format.setMinimumWidth(0);
                    format.setMinHeight(dp(36)); format.setMinimumHeight(dp(36));
                    format.setPadding(dp(5), dp(2), dp(5), dp(2));
                    format.setOnClickListener(v -> {
                        selectedAudioFormat[0] = index;
                        render[0].run();
                    });
                    audioPills.addView(format, new LinearLayout.LayoutParams(0, dp(36), 1f));
                    if (i < audioFormats.length - 1) audioPills.addView(gap(5));
                }
                options.addView(audioPills);
            } else {
                for (int i = 0; i < info.images.size(); i++) {
                    final int index = i;
                    YtDlpMediaEngine.ImageOption option = info.images.get(i);
                    String quality = option.width > 0 && option.height > 0
                        ? option.width + " × " + option.height : "Image";
                    String note = i == 0 ? "Highest quality" : "Alternative";
                    addFormatChoice(options, quality, note, option.size, i == selectedImage[0], () -> {
                        selectedImage[0] = index;
                        render[0].run();
                    });
                }
            }

            if (tab == TAB_VIDEO && !info.videos.isEmpty()) {
                YtDlpMediaEngine.VideoOption chosen = info.videos.get(selectedVideo[0]);
                String quality = chosen.height > 0 ? chosen.height + "p" : "Best quality";
                long estimated = MediaSizeEstimator.estimateDisplayBytes(chosen.size, -1,
                    chosen.durationSeconds, chosen.bitrate, chosen.width, chosen.height, "video");
                String size = "~" + LinkLogic.formatSize(estimated);
                String duration = chosen.durationSeconds > 0
                    ? " · " + LinkLogic.formatDuration(chosen.durationSeconds * 1000L) : "";
                download.setText("Download Video · " + quality + duration + " · " + size);
            } else if (tab == TAB_AUDIO && !info.audios.isEmpty()) {
                YtDlpMediaEngine.AudioOption chosen = info.audios.get(selectedAudio[0]);
                long estimated = MediaSizeEstimator.estimateDisplayBytes(chosen.size, -1,
                    chosen.durationSeconds, chosen.bitrate, 0, 0, "audio");
                String size = "~" + LinkLogic.formatSize(estimated);
                String duration = chosen.durationSeconds > 0
                    ? " · " + LinkLogic.formatDuration(chosen.durationSeconds * 1000L) : "";
                download.setText("Download Audio · " + audioNames[selectedAudioFormat[0]] + duration + " · " + size);
            } else if (tab == TAB_IMAGE && !info.images.isEmpty()) {
                YtDlpMediaEngine.ImageOption chosen = info.images.get(selectedImage[0]);
                String quality = chosen.width > 0 && chosen.height > 0
                    ? chosen.width + " × " + chosen.height : "Best image";
                long estimated = MediaSizeEstimator.estimateDisplayBytes(chosen.size, -1,
                    0, 0, chosen.width, chosen.height, "image");
                String size = "~" + LinkLogic.formatSize(estimated);
                download.setText("Download Image · " + quality + " · " + size);
            } else {
                download.setText("Download");
            }
        };

        for (int i = 0; i < 3; i++) {
            final int tab = i;
            Button b = ui.ghostButton(this, tabNames[i]);
            b.setTextSize(13);
            b.setMinWidth(0); b.setMinimumWidth(0);
            b.setMinHeight(dp(40)); b.setMinimumHeight(dp(40));
            b.setOnClickListener(v -> {
                selectedTab[0] = tab;
                render[0].run();
            });
            tabButtons[i] = b;
            tabs.addView(b, tabLp);
            if (i < 2) tabs.addView(gap(6));
        }
        box.addView(tabs);
        box.addView(ui.spacer(this, 10));
        box.addView(options);

        download.setTextSize(15);
        download.setMinHeight(dp(44));
        download.setOnClickListener(v -> {
            if (selectedTab[0] == TAB_VIDEO && !info.videos.isEmpty()) {
                startYtDlpDownload(info, info.videos.get(selectedVideo[0]), null, null);
            } else if (selectedTab[0] == TAB_AUDIO && !info.audios.isEmpty()) {
                startYtDlpDownload(info, null, info.audios.get(selectedAudio[0]), audioFormats[selectedAudioFormat[0]]);
            } else if (selectedTab[0] == TAB_IMAGE && !info.images.isEmpty()) {
                startImageDownload(info, info.images.get(selectedImage[0]));
            }
        });
        box.addView(ui.spacer(this, 10));
        box.addView(download, ui.matchWrap());

        render[0].run();
        if (sheet != null) sheet.show();
    }

    private String formatNote(String note, String formatId, String container, String videoCodec, String audioCodec) {
        StringBuilder value = new StringBuilder(note == null ? "" : note);
        String ext = container == null ? "" : container.trim().toLowerCase(java.util.Locale.US);
        String containerLabel = ("mp4".equals(ext) || "m4v".equals(ext) || "mov".equals(ext) || "mkv".equals(ext) || "webm".equals(ext))
            ? "MP4" : (("m4a".equals(ext) || "aac".equals(ext) || "wav".equals(ext) || "opus".equals(ext) || "ogg".equals(ext)) ? "M4A" : ("mp3".equals(ext) ? "MP3" : ""));
        if (!containerLabel.isEmpty()) value.append("  ·  ").append(containerLabel);
        String video = shortCodecName(videoCodec);
        String audio = shortCodecName(audioCodec);
        if (!video.isEmpty()) value.append("  ·  ").append(video);
        if (!audio.isEmpty() && !audio.equals(video)) value.append("  ·  ").append(audio);
        return value.toString();
    }

    private String shortCodecName(String raw) {
        if (raw == null) return "";
        String codec = raw.trim().toLowerCase(java.util.Locale.US);
        if (codec.isEmpty() || "none".equals(codec) || "unknown".equals(codec) || "null".equals(codec)) return "";
        if (codec.startsWith("av01") || codec.contains("av1")) return "AV1";
        if (codec.startsWith("avc") || codec.contains("h264") || codec.contains("h.264")) return "H.264";
        if (codec.startsWith("vp09") || codec.startsWith("vp9")) return "VP9";
        if (codec.startsWith("mp4a") || codec.contains("aac")) return "AAC";
        if (codec.contains("opus")) return "Opus";
        if (codec.contains("mp3")) return "MP3";
        return "";
    }

    private void addFormatChoice(LinearLayout parent, String quality, String note, long size,
                                 boolean selected, Runnable onClick) {
        LinearLayout row = ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(13), dp(10), dp(13), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(15));
        bg.setColor(selected ? (ui.dark ? 0x3320B981 : 0x1A059669) : ui.surface);
        bg.setStroke(dp(1), selected ? ui.accent : ui.border);
        row.setBackground(bg);
        LinearLayout textColumn = new LinearLayout(this);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        textColumn.addView(ui.text(this, quality, 14, ui.text, true));
        textColumn.addView(ui.spacer(this, 2));
        textColumn.addView(ui.text(this, note, 11, ui.muted, false));
        row.addView(textColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (size > 0) {
            String sizeText = "~" + LinkLogic.formatSize(size);
            row.addView(ui.text(this, sizeText, 12, selected ? ui.accent : ui.muted, true));
        }
        row.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = ui.matchWrap();
        lp.setMargins(0, 0, 0, dp(7));
        parent.addView(row, lp);
    }

    private void loadPlatformThumbnail(String url, ImageView target) {
        if (url == null || url.trim().isEmpty()) return;
        bg.execute(() -> {
            java.net.HttpURLConnection connection = null;
            try {
                java.net.URL imageUrl = new java.net.URL(url);
                connection = (java.net.HttpURLConnection) imageUrl.openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(10000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                connection.connect();
                if (connection.getResponseCode() >= 200 && connection.getResponseCode() < 300) {
                    java.io.InputStream stream = connection.getInputStream();
                    android.graphics.Bitmap bitmap;
                    try { bitmap = android.graphics.BitmapFactory.decodeStream(stream); }
                    finally { stream.close(); }
                    if (bitmap != null) runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) target.setImageBitmap(bitmap);
                    });
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void startYtDlpDownload(YtDlpMediaEngine.Info info,
                                    YtDlpMediaEngine.VideoOption video,
                                    YtDlpMediaEngine.AudioOption audio, String audioFormat) {
        String extra;
        Db.Item it = new Db.Item();
        it.url = info.url;
        if (video != null) {
            extra = YtDlpMediaEngine.videoExtra(video);
            String ext = YtDlpMediaEngine.videoOutputExtension(video);
            it.filename = LinkLogic.sanitizeFileName((info.title == null || info.title.trim().isEmpty()
                ? "Zyro-Downloader-video" : info.title) + (video.height > 0 ? "-" + video.height + "p" : "") + "." + ext);
            it.kind = LinkLogic.VIDEO;
            it.mime = "mp4".equals(ext) ? "video/mp4" : "m4v".equals(ext) ? "video/x-m4v"
                : "webm".equals(ext) ? "video/webm" : "video/x-matroska";
        } else {
            if (info.audios.isEmpty()) { toast("No audio-only format is available for this link."); return; }
            if (audio == null) { toast("The selected audio format is no longer available. Analyze the link again."); return; }
            extra = YtDlpMediaEngine.audioExtra(audio, audioFormat);
            String format = audioFormat == null ? "mp3" : audioFormat;
            it.filename = LinkLogic.sanitizeFileName((info.title == null || info.title.trim().isEmpty()
                ? "Zyro-Downloader-audio" : info.title) + "." + format);
            it.kind = LinkLogic.AUDIO;
            it.mime = "mp3".equals(format) ? "audio/mpeg" : "m4a".equals(format) ? "audio/mp4"
                : "wav".equals(format) ? "audio/wav" : "audio/ogg";
        }
        long expectedBytes = video != null ? video.size : (audio == null ? -1 : audio.size);
        java.io.File tempRoot = getExternalFilesDir(null);
        if (expectedBytes > 0 && tempRoot != null) {
            long free = tempRoot.getUsableSpace();
            // Keep 512 MiB headroom for muxing and metadata; no arbitrary file-size cap.
            if (expectedBytes > Math.max(0L, free - (512L * 1024L * 1024L))) {
                toast("Not enough free storage for this format. Free space or choose a smaller quality.");
                return;
            }
        }
        if (db.hasActiveUrl(it.url, extra)) {
            toast("This selected format is already downloading.");
            return;
        }
        it.extra = extra;
        it.total = -1;
        it.status = Db.QUEUED;
        enqueuePlatformDownload(it);
        afterQueued();
    }

    /** Persist and verify a selected platform format before waking the real service worker. */
    private void enqueuePlatformDownload(Db.Item item) {
        long id = -1;
        try {
            if (item == null || !YtDlpMediaEngine.isRequest(item.extra)) {
                throw new IllegalArgumentException("Selected platform format descriptor is missing.");
            }
            org.json.JSONObject spec = new org.json.JSONObject(item.extra.substring("ytdlp:".length()));
            if (spec.optJSONObject("selectedFormatDescriptor") == null) {
                throw new IllegalArgumentException("Selected format descriptor could not be persisted.");
            }
            id = db.insert(item);
            if (id <= 0) throw new IllegalStateException("SQLite did not create a persistent download record.");
            Db.Item persisted = db.getItem(id);
            if (persisted == null || !YtDlpMediaEngine.isRequest(persisted.extra)
                    || !persisted.extra.equals(item.extra)) {
                throw new IllegalStateException("Persistent queue verification failed for the selected format.");
            }
            DownloadService.start(this, id);
            toast("Download job #" + id + " added. Starting download…");
        } catch (Exception error) {
            if (id > 0) {
                try {
                    Db.Item failed = db.getItem(id);
                    if (failed != null) {
                        failed.status = Db.FAILED;
                        failed.error = "Could not start download: " + (error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage());
                        db.update(failed);
                    }
                } catch (Exception ignored) { }
            }
            String detail = error.getMessage();
            toast("Could not start download: " + (detail == null ? error.getClass().getSimpleName() : detail));
        }
    }

    /** Queue the single highest-resolution image (first in the sorted list). */
    private void startImageDownload(YtDlpMediaEngine.Info info, YtDlpMediaEngine.ImageOption img) {
        if (img == null || img.url == null || img.url.isEmpty()) {
            toast("No image is available for this link.");
            return;
        }
        String extra = YtDlpMediaEngine.imageExtra(img);
        if (db.hasActiveUrl(info.url, extra)) {
            toast("This image is already downloading.");
            return;
        }
        String ext = img.ext == null || img.ext.isEmpty() ? "jpg" : img.ext.toLowerCase(java.util.Locale.US);
        Db.Item it = new Db.Item();
        it.url = info.url;
        it.filename = LinkLogic.sanitizeFileName((info.title == null || info.title.trim().isEmpty()
            ? "Zyro-Downloader-image" : info.title) + "." + ext);
        it.kind = LinkLogic.IMAGE;
        it.mime = LinkLogic.mimeForExtension(ext);
        it.total = img.size > 0 ? img.size : -1;
        it.extra = extra;
        it.status = Db.QUEUED;
        db.insert(it);
        DownloadService.start(this, it.id);
        toast("Image added to queue. Saved to Download/Zyro/Images.");
        afterQueued();
    }

    /** Playlist screen: bulk best-video/audio download, plus per-item format choices. */
    private void showPlaylistSheet(YtDlpMediaEngine.Info info) {
        String title = info.playlistTitle == null || info.playlistTitle.trim().isEmpty()
            ? (info.title == null || info.title.trim().isEmpty() ? info.provider : info.title)
            : info.playlistTitle;
        LinearLayout box = openSheet(title);
        String meta = (info.provider == null || info.provider.isEmpty() ? "Online platform" : info.provider)
            + "  •  Playlist  •  " + info.playlistCount + " item(s)";
        box.addView(ui.text(this, meta, 12, ui.muted, false));
        if (info.message != null && !info.message.isEmpty()) {
            box.addView(ui.spacer(this, 4));
            box.addView(ui.text(this, info.message, 12, ui.accent, false));
        }
        box.addView(ui.spacer(this, 12));
        Button allVideo = ui.primaryButton(this, "Download all (best video)");
        allVideo.setOnClickListener(v -> queuePlaylistBulk(info, true));
        box.addView(allVideo, ui.matchWrap());
        Button allAudio = ui.ghostButton(this, "Download all (audio only)");
        allAudio.setOnClickListener(v -> queuePlaylistBulk(info, false));
        LinearLayout.LayoutParams aap = ui.matchWrap();
        aap.setMargins(0, dp(8), 0, 0);
        box.addView(allAudio, aap);
        box.addView(ui.spacer(this, 14));
        box.addView(ui.text(this, "ITEMS — tap Formats for each item's qualities:", 12, ui.muted, false));
        for (int i = 0; i < info.entries.size(); i++) {
            final YtDlpMediaEngine.PlaylistEntry entry = info.entries.get(i);
            final int number = i + 1;
            String label = number + ". " + (entry.title == null || entry.title.trim().isEmpty()
                ? "Item " + number : entry.title)
                + (entry.duration > 0 ? "  •  " + LinkLogic.formatDuration(entry.duration * 1000L) : "");
            box.addView(ui.spacer(this, 8));
            box.addView(ui.text(this, label, 13, ui.text, true));
            Button formats = ui.ghostButton(this, "Formats");
            formats.setTextSize(13);
            formats.setMinHeight(dp(40));
            formats.setOnClickListener(v -> showPlaylistEntrySheet(info, entry, number));
            LinearLayout.LayoutParams fp = ui.matchWrap();
            fp.setMargins(0, dp(4), 0, 0);
            box.addView(formats, fp);
        }
        sheet.show();
    }

    private void showPlaylistEntrySheet(YtDlpMediaEngine.Info playlist,
                                        YtDlpMediaEngine.PlaylistEntry entry, int number) {
        String title = entry.title == null || entry.title.trim().isEmpty()
            ? "Item " + number : entry.title;
        LinearLayout box = openSheet(title);
        YtDlpMediaEngine.Info single = new YtDlpMediaEngine.Info();
        single.url = entry.url;
        single.title = entry.title;
        single.provider = playlist.provider;
        single.videos.addAll(entry.videos);
        single.audios.addAll(entry.audios);
        single.images.addAll(entry.images);
        if (!single.videos.isEmpty()) {
            box.addView(ui.text(this, "VIDEO", 14, ui.accent, true));
            box.addView(ui.spacer(this, 6));
            for (int i = 0; i < single.videos.size(); i++) {
                YtDlpMediaEngine.VideoOption option = single.videos.get(i);
                Button b = i == 0 ? ui.primaryButton(this,
                    (i == 0 ? "Best quality  •  " : "") + option.label)
                    : ui.ghostButton(this, option.label);
                b.setTextSize(13);
                b.setMinHeight(dp(42));
                b.setOnClickListener(v -> startYtDlpDownload(single, option, null, null));
                LinearLayout.LayoutParams lp = ui.matchWrap();
                lp.setMargins(0, dp(6), 0, 0);
                box.addView(b, lp);
            }
            box.addView(ui.spacer(this, 12));
        }
        if (!single.audios.isEmpty()) {
            box.addView(ui.text(this, "AUDIO ONLY", 14, ui.accent, true));
            box.addView(ui.spacer(this, 5));
            box.addView(ui.text(this, single.audios.get(0).label, 12, ui.muted, false));
            LinearLayout formats = ui.row(this);
            String[] names = {"MP3", "M4A", "WAV", "OPUS"};
            String[] values = {"mp3", "m4a", "wav", "opus"};
            for (int i = 0; i < values.length; i++) {
                final String format = values[i];
                Button b = ui.ghostButton(this, names[i]);
                b.setTextSize(12);
                b.setMinWidth(0);
                b.setMinimumWidth(0);
                b.setMinHeight(dp(38));
                b.setPadding(dp(8), dp(2), dp(8), dp(2));
                b.setOnClickListener(v -> startYtDlpDownload(single, null, single.audios.isEmpty() ? null : single.audios.get(0), format));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
                lp.setMargins(dp(2), dp(8), dp(2), 0);
                formats.addView(b, lp);
            }
            box.addView(formats);
            box.addView(ui.spacer(this, 12));
        }
        if (!single.images.isEmpty()) {
            box.addView(ui.text(this, "IMAGES", 14, ui.accent, true));
            box.addView(ui.spacer(this, 5));
            for (int i = 0; i < single.images.size(); i++) {
                YtDlpMediaEngine.ImageOption img = single.images.get(i);
                Button b = i == 0 ? ui.primaryButton(this,
                    (i == 0 ? "Best image  •  " : "") + img.label)
                    : ui.ghostButton(this, img.label);
                b.setTextSize(13);
                b.setMinHeight(dp(42));
                b.setOnClickListener(v -> startImageDownload(single, img));
                LinearLayout.LayoutParams lp = ui.matchWrap();
                lp.setMargins(0, dp(6), 0, 0);
                box.addView(b, lp);
            }
        }
        if (single.videos.isEmpty() && single.audios.isEmpty() && single.images.isEmpty()) {
            box.addView(ui.text(this, "No downloadable formats were exposed for this item.", 13, ui.muted, false));
        }
        sheet.show();
    }

    /** Queue every playlist item at its best video (or best audio). Respects the concurrency limit. */
    private void queuePlaylistBulk(YtDlpMediaEngine.Info info, boolean video) {
        int queued = 0;
        int skipped = 0;
        for (YtDlpMediaEngine.PlaylistEntry entry : info.entries) {
            if (entry.url == null || entry.url.trim().isEmpty()) { skipped++; continue; }
            String base = entry.title == null || entry.title.trim().isEmpty()
                ? "Zyro-Downloader-playlist-item" : entry.title;
            if (video) {
                if (entry.videos.isEmpty()) { skipped++; continue; }
                YtDlpMediaEngine.VideoOption option = entry.videos.get(0);
                String extra = YtDlpMediaEngine.videoExtra(option);
                if (db.hasActiveUrl(entry.url, extra)) { skipped++; continue; }
                String ext = YtDlpMediaEngine.videoOutputExtension(option);
                Db.Item it = new Db.Item();
                it.url = entry.url;
                it.filename = LinkLogic.sanitizeFileName(base
                    + (option.height > 0 ? "-" + option.height + "p" : "") + "." + ext);
                it.kind = LinkLogic.VIDEO;
                it.mime = "mp4".equals(ext) ? "video/mp4" : "m4v".equals(ext) ? "video/x-m4v"
                    : "webm".equals(ext) ? "video/webm" : "video/x-matroska";
                it.total = -1;
                it.extra = extra;
                it.status = Db.QUEUED;
                db.insert(it);
                DownloadService.start(this, it.id);
                queued++;
            } else {
                if (entry.audios.isEmpty()) { skipped++; continue; }
                String extra = YtDlpMediaEngine.audioExtra(entry.audios.get(0), "mp3");
                if (db.hasActiveUrl(entry.url, extra)) { skipped++; continue; }
                Db.Item it = new Db.Item();
                it.url = entry.url;
                it.filename = LinkLogic.sanitizeFileName(base + ".mp3");
                it.kind = LinkLogic.AUDIO;
                it.mime = "audio/mpeg";
                it.total = -1;
                it.extra = extra;
                it.status = Db.QUEUED;
                db.insert(it);
                DownloadService.start(this, it.id);
                queued++;
            }
        }
        if (queued == 0) toast("No items could be queued from this playlist.");
        else toast(queued + " item(s) added to queue" + (skipped > 0 ? " (" + skipped + " skipped)" : "") + ".");
        if (queued > 0) afterQueued();
    }

    private void showResultSheet(Analyzer.Result r) {
        if (!r.ok) {
            LinearLayout box = openSheet("Cannot download this link");
            box.addView(ui.text(this, r.message, 14, ui.muted, false));
            sheet.show();
            return;
        }
        String title = r.title != null && !r.title.trim().isEmpty() ? r.title : r.filename;
        LinearLayout box = openSheet(title);
        String details = LinkLogic.kindLabel(r.kind)
            + (r.isHls || r.isDash ? "  •  Stream" : "  •  " + LinkLogic.formatSize(r.size))
            + (r.source == null || r.source.isEmpty() ? "" : "  •  " + r.source);
        box.addView(ui.text(this, details, 13, ui.muted, false));
        if (db.hasCompletedUrl(r.url)) {
            box.addView(ui.text(this, "Already downloaded once. This saves a new copy.", 13, ui.accent, false));
        }
        box.addView(ui.spacer(this, 12));
        if (r.isHls) {
            box.addView(hlsChoiceCard("Video", r, r.videoVariants, false));
            box.addView(hlsChoiceCard("Audio only", r, r.audioVariants, true));
        } else if (r.isDash) {
            box.addView(dashChoiceCard("Video", r, r.dashVideo, false));
            box.addView(dashChoiceCard("Audio only", r, r.dashAudio, true));
        } else {
            Button main = ui.primaryButton(this, "Download "
                + LinkLogic.kindLabel(r.kind).toLowerCase(java.util.Locale.US));
            main.setOnClickListener(v -> startDownload(r, false));
            box.addView(main, ui.matchWrap());
            String ext = LinkLogic.extensionOf(r.filename).toLowerCase(java.util.Locale.US);
            if (LinkLogic.VIDEO.equals(r.kind)
                    && (ext.equals("mp4") || ext.equals("m4v") || ext.equals("mov"))) {
                Button audio = ui.ghostButton(this, "Audio only (M4A)");
                audio.setOnClickListener(v -> startDownload(r, true));
                LinearLayout.LayoutParams lp = ui.matchWrap();
                lp.setMargins(0, dp(10), 0, 0);
                box.addView(audio, lp);
            }
        }
        sheet.show();
    }

    private void afterQueued() {
        dismissSheet();
        urlText = "";
        filter = null;
        show(HOME);
    }

    private void startDownload(Analyzer.Result r, boolean audioOnly) {
        if (db.hasActiveUrl(r.url)) {
            toast("This link is already downloading.");
            afterQueued();
            return;
        }
        Db.Item it = new Db.Item();
        it.url = r.url;
        it.filename = r.filename;
        it.kind = r.kind;
        it.mime = r.mime;
        it.total = r.size;
        it.extra = Analyzer.attachReferer(
            audioOnly ? DownloadService.AUDIO_ONLY + "|Original" : "Original", r.referer);
        it.status = Db.QUEUED;
        db.insert(it);
        DownloadService.start(this, it.id);
        toast(audioOnly ? "Downloading. The audio is saved when it finishes." : "Download started");
        afterQueued();
    }

    private View hlsChoiceCard(String title, Analyzer.Result r,
                               java.util.List<Hls.Variant> variants, boolean audio) {
        LinearLayout card = ui.card(this);
        TextView t = ui.text(this, title, 18, ui.text, true);
        t.setLetterSpacing(0.08f);
        card.addView(t);
        card.addView(ui.spacer(this, 6));
        if (variants.isEmpty()) {
            card.addView(ui.text(this, audio
                ? "This stream has no separate audio track. Download the video, then use "
                    + "Studio > Video to audio."
                : "No video quality is offered by this stream.",
                14, ui.muted, false));
            return card;
        }
        card.addView(ui.text(this, audio
            ? "Separate audio tracks offered by the source:"
            : "Choose a quality. Best quality is first:",
            14, ui.muted, false));
        boolean first = true;
        for (Hls.Variant v : variants) {
            card.addView(ui.spacer(this, 10));
            StringBuilder label = new StringBuilder();
            if (!audio && first) label.append("Best quality  •  ");
            label.append(v.label);
            if (v.width > 0 && v.height > 0) label.append("  (").append(v.width).append("x").append(v.height).append(")");
            if (v.bandwidth > 0) label.append("  •  ")
                .append(String.format(java.util.Locale.US, "%.1f Mbps", v.bandwidth / 1_000_000.0));
            if (v.estimatedSize > 0) label.append("  •  ~").append(LinkLogic.formatSize(v.estimatedSize));
            if (v.durationSec > 0) label.append("  •  ").append(LinkLogic.formatDuration((long) (v.durationSec * 1000)));
            if (v.codecs != null && !v.codecs.isEmpty()) label.append("\n").append(v.codecs);
            boolean usable = !v.encrypted && !v.live;
            Button b = first && usable ? ui.primaryButton(this, label.toString())
                : ui.ghostButton(this, label.toString());
            b.setTextSize(14);
            if (!usable) {
                b.setEnabled(false);
                b.setText(label + (v.encrypted ? "  (encrypted)" : "  (live)"));
            } else {
                ui.pressEffect(b);
                b.setOnClickListener(view -> startHlsDownload(r, v, audio));
            }
            card.addView(b, ui.matchWrap());
            first = false;
        }
        return card;
    }


    private View dashChoiceCard(String title, Analyzer.Result r,
                                java.util.List<Dash.Representation> reps, boolean audio) {
        LinearLayout card = ui.card(this);
        TextView t = ui.text(this, title, 18, ui.text, true);
        t.setLetterSpacing(0.08f);
        card.addView(t);
        card.addView(ui.spacer(this, 6));
        if (reps.isEmpty()) {
            card.addView(ui.text(this, audio
                ? "This stream has no separate audio track."
                : "No video quality is offered by this stream.",
                14, ui.muted, false));
            return card;
        }
        card.addView(ui.text(this, audio
            ? "Separate audio tracks offered by the source:"
            : "Choose a quality. Best quality is first. DASH video is the video track only; "
                + "sound is the separate audio below.",
            14, ui.muted, false));
        boolean first = true;
        for (Dash.Representation rep : reps) {
            card.addView(ui.spacer(this, 10));
            StringBuilder label = new StringBuilder();
            if (!audio && first) label.append("Best quality  •  ");
            label.append(rep.label);
            if (rep.width > 0 && rep.height > 0) {
                label.append("  (").append(rep.width).append("x").append(rep.height).append(")");
            }
            if (rep.frameRate > 0) {
                label.append("  •  ").append(Math.round(rep.frameRate)).append(" fps");
            }
            if (rep.bandwidth > 0) {
                label.append(audio
                    ? "  •  " + Math.round(rep.bandwidth / 1000.0) + " kbps"
                    : "  •  " + String.format(java.util.Locale.US, "%.1f Mbps", rep.bandwidth / 1_000_000.0));
            }
            if (rep.audioSamplingRate > 0) {
                label.append("  •  ").append(rep.audioSamplingRate).append(" Hz");
            }
            if (rep.lang != null && !rep.lang.isEmpty()) label.append("  •  ").append(rep.lang);
            if (rep.estimatedSize > 0) label.append("  •  ~").append(LinkLogic.formatSize(rep.estimatedSize));
            if (rep.codecs != null && !rep.codecs.isEmpty()) label.append("\n").append(rep.codecs);
            boolean usable = !rep.unsupported;
            Button b = first && usable ? ui.primaryButton(this, label.toString())
                : ui.ghostButton(this, label.toString());
            b.setTextSize(14);
            if (!usable) {
                b.setEnabled(false);
                b.setText(label + "\n(not supported)");
            } else {
                ui.pressEffect(b);
                b.setOnClickListener(view -> startDashDownload(r, rep, audio));
            }
            card.addView(b, ui.matchWrap());
            first = false;
        }
        return card;
    }

    private void startDashDownload(Analyzer.Result r, Dash.Representation rep, boolean audio) {
        if (db.hasActiveUrl(r.url)) {
            toast("This link is already downloading.");
            afterQueued();
            return;
        }
        Db.Item it = new Db.Item();
        it.url = r.url;
        String ext = rep.segmentExt == null || rep.segmentExt.isEmpty() ? "mp4" : rep.segmentExt;
        String suffix = audio ? "-audio" : (rep.height > 0 ? "-" + rep.height + "p" : "");
        it.filename = LinkLogic.sanitizeFileName(r.filename + suffix) + "." + ext;
        it.kind = audio ? LinkLogic.AUDIO : LinkLogic.VIDEO;
        it.mime = audio ? ("webm".equals(ext) ? "audio/webm" : "audio/mp4")
            : ("webm".equals(ext) ? "video/webm" : "video/mp4");
        it.total = rep.estimatedSize;
        it.extra = Analyzer.attachReferer("dash:" + rep.id + "|" + rep.label, r.referer);
        it.status = Db.QUEUED;
        db.insert(it);
        DownloadService.start(this, it.id);
        toast("Download started");
        afterQueued();
    }

    private void startHlsDownload(Analyzer.Result r, Hls.Variant v, boolean audio) {
        if (db.hasActiveUrl(v.url)) {
            toast("This link is already downloading.");
            afterQueued();
            return;
        }
        Db.Item it = new Db.Item();
        it.url = v.url;
        String ext = v.segmentExt == null || v.segmentExt.isEmpty() ? "ts" : v.segmentExt;
        String suffix = audio ? "-audio" : (v.height > 0 ? "-" + v.height + "p" : "");
        it.filename = LinkLogic.sanitizeFileName(r.filename + suffix) + "." + ext;
        it.kind = audio ? LinkLogic.AUDIO : LinkLogic.VIDEO;
        it.mime = "mp4".equals(ext) ? (audio ? "audio/mp4" : "video/mp4")
            : "aac".equals(ext) ? "audio/aac"
            : "mp3".equals(ext) ? "audio/mpeg"
            : "video/mp2t";
        it.total = v.estimatedSize;
        it.extra = Analyzer.attachReferer(v.label, r.referer);
        it.status = Db.QUEUED;
        db.insert(it);
        DownloadService.start(this, it.id);
        toast("Download started");
        afterQueued();
    }

    // ------------------------------------------------------------- File actions

    private void openItem(Db.Item it) {
        if (it.uri == null || it.uri.isEmpty()) { toast("File not found."); return; }
        suppressBackgroundPause = true;
        if (LinkLogic.VIDEO.equals(it.kind) || LinkLogic.AUDIO.equals(it.kind)) {
            Intent i = new Intent(this, LinkLogic.VIDEO.equals(it.kind)
                ? VideoPlayerActivity.class : AudioPlayerActivity.class);
            i.putExtra("uri", it.uri);
            i.putExtra("title", it.filename);
            startActivity(i);
        } else {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(it.uri), it.mime.isEmpty() ? "*/*" : it.mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { startActivity(i); }
            catch (Exception e) { toast("No app can open this file."); }
        }
    }

    private void shareItem(Db.Item it) {
        if (it.uri == null || it.uri.isEmpty()) { toast("File not found."); return; }
        suppressBackgroundPause = true;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType(it.mime.isEmpty() ? "*/*" : it.mime);
        i.putExtra(Intent.EXTRA_STREAM, Uri.parse(it.uri));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(i, "Share file")); }
        catch (Exception e) { toast("Sharing is not available."); }
    }

    private void renameItem(Db.Item it) {
        EditText input = new EditText(this);
        input.setText(it.filename);
        input.setSelection(it.filename.length());
        new AlertDialog.Builder(this)
            .setTitle("Rename file")
            .setView(input)
            .setPositiveButton("Rename", (d, w) -> {
                String name = LinkLogic.sanitizeFileName(input.getText().toString());
                if (name.isEmpty()) { toast("Name cannot be empty."); return; }
                String oldExt = LinkLogic.extensionOf(it.filename);
                if (LinkLogic.extensionOf(name).isEmpty() && !oldExt.isEmpty()) name = name + "." + oldExt;
                boolean ok = true;
                if (!it.uri.isEmpty()) {
                    Uri uri = Uri.parse(it.uri);
                    if (SafStorage.isSafDocument(uri)) {
                        ok = SafStorage.rename(this, uri, name);
                    } else {
                        try {
                            ContentValues v = new ContentValues();
                            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                            ok = getContentResolver().update(uri, v, null, null) > 0;
                        } catch (Exception e) { ok = false; }
                    }
                }
                if (ok) {
                    it.filename = name;
                    db.update(it);
                    toast("Renamed");
                } else toast("This file could not be renamed.");
                refreshList(true);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void confirmCancel(Db.Item it) {
        new AlertDialog.Builder(this)
            .setTitle("Cancel download?")
            .setMessage(it.filename)
            .setPositiveButton("Cancel download", (d, w) -> {
                DownloadService.cancel(this, it.id);
                handler.postDelayed(() -> refreshList(true), 400);
            })
            .setNegativeButton("Keep", null)
            .show();
    }

    private void confirmDelete(Db.Item it) {
        AlertDialog.Builder b = new AlertDialog.Builder(this)
            .setTitle("Delete?")
            .setMessage(it.filename)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(Db.COMPLETED.equals(it.status) ? "Delete file" : "Delete", (d, w) -> {
                deleteItem(it, true);
                refreshList(true);
            });
        if (Db.COMPLETED.equals(it.status)) {
            b.setNeutralButton("Only remove from list", (d, w) -> {
                deleteItem(it, false);
                refreshList(true);
            });
        }
        b.show();
    }

    private void confirmMultiDelete() {
        if (selectedIds.isEmpty()) { toast("Select a file first."); return; }
        new AlertDialog.Builder(this)
            .setTitle("Delete " + selectedIds.size() + " item(s)?")
            .setPositiveButton("Delete files", (d, w) -> deleteSelected(true))
            .setNeutralButton("Only remove from list", (d, w) -> deleteSelected(false))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void deleteSelected(boolean files) {
        for (Long id : new ArrayList<>(selectedIds)) {
            Db.Item it = db.getItem(id);
            if (it != null) deleteItem(it, files);
        }
        selectedIds.clear();
        selectMode = false;
        refreshList(true);
    }

    /** deleteFile=false removes only the list entry; the file stays. */
    private void deleteItem(Db.Item it, boolean deleteFile) {
        DownloadService.cancel(this, it.id);
        if (deleteFile && it.uri != null && !it.uri.isEmpty()) {
            Uri uri = Uri.parse(it.uri);
            boolean ok = SafStorage.isSafDocument(uri) && SafStorage.delete(this, uri);
            if (!ok) {
                try { getContentResolver().delete(uri, null, null); }
                catch (Exception ignored) { }
            }
        }
        DownloadService.partialFile(this, it.id).delete();
        new java.io.File(DownloadService.partialFile(this, it.id).getAbsolutePath() + ".meta").delete();
        db.delete(it.id);
    }

    // ------------------------------------------------------------- Zyro Downloader Studio

    private void buildStudio(LinearLayout page) {
        page.addView(titleBar("Zyro Downloader Studio"));
        if (studioUri != null) {
            LinearLayout sel = ui.card(this);
            sel.addView(ui.text(this, "Selected file", 13, ui.accent, true));
            sel.addView(ui.text(this, studioName, 15, ui.text, true));
            page.addView(sel);
        }
        if (!toolsResult.isEmpty()) {
            LinearLayout card = ui.card(this);
            card.addView(ui.text(this, toolsResult, 14, ui.text, false));
            page.addView(card);
        }
        section(page, "Video Studio  •  Offline");
        tiles(page, new String[]{"Video to audio", "Photo from video", "Trim video",
                "Mute video", "Change sound", "Compress video", "Caption Studio"},
            new int[]{T_EXTRACT, T_PHOTO, T_TRIM_VIDEO, T_MUTE, T_SOUND, T_COMPRESS_VIDEO, T_CAPTIONS});
        section(page, "Audio Studio  •  Offline");
        tiles(page, new String[]{"Trim audio", "Join audio", "Set ringtone", "Noise cleanup", "Audio converter"},
            new int[]{T_TRIM_AUDIO, T_JOIN, T_RING, T_AUDIO_CLEAN, T_AUDIO_CONVERT});
        section(page, "Info");
        tiles(page, new String[]{"File info"}, new int[]{T_INFO});
    }

    private void section(LinearLayout page, String title) {
        TextView t = ui.text(this, title, 14, ui.muted, true);
        t.setPadding(0, dp(6), 0, dp(8));
        page.addView(t);
    }

    private void tiles(LinearLayout page, String[] labels, int[] tools) {
        for (int i = 0; i < labels.length; i += 2) {
            LinearLayout row = ui.row(this);
            for (int k = i; k < i + 2; k++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(88), 1f);
                lp.setMargins(k == i ? 0 : dp(5), 0, k == i ? dp(5) : 0, dp(10));
                if (k >= labels.length) {
                    row.addView(new View(this), lp);
                    continue;
                }
                final int tool = tools[k];
                Button b = ui.ghostButton(this, labels[k]);
                b.setTextColor(ui.text);
                b.setOnClickListener(v -> startTool(tool));
                ui.pressEffect(b);
                row.addView(b, lp);
            }
            page.addView(row);
        }
    }

    private String kindFor(int tool) {
        if (tool == T_INFO) return "";
        if (tool == T_TRIM_AUDIO || tool == T_JOIN || tool == T_RING || tool == T_AUDIO_CLEAN
                || tool == T_AUDIO_CONVERT) return LinkLogic.AUDIO;
        return LinkLogic.VIDEO;
    }

    private void startTool(int tool) {
        if (tool == T_RING && !Settings.System.canWrite(this)) {
            new AlertDialog.Builder(this)
                .setTitle("Permission needed")
                .setMessage("To set a ringtone, allow Zyro Downloader to change system settings, then come back.")
                .setPositiveButton("Open settings", (d, w) -> {
                    suppressBackgroundPause = true;
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) { toast("Could not open settings."); }
                })
                .setNegativeButton("Cancel", null)
                .show();
            return;
        }
        pendingTool = tool;
        firstUri = null;
        String kind = kindFor(tool);
        if (studioUri != null && (kind.isEmpty() || kind.equals(studioKind))) onFirstFile(studioUri);
        else pickFile(kind);
    }

    private void pickFile(String kind) {
        suppressBackgroundPause = true;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (LinkLogic.VIDEO.equals(kind)) i.setType("video/*");
        else if (LinkLogic.AUDIO.equals(kind)) i.setType("audio/*");
        else {
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*"});
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(i, PICK_FILE); }
        catch (Exception e) { toast("No file picker found."); }
    }

    private void showPlatformChooser() {
        String[] labels = PlatformSessionManager.providerLabels();
        String[] ids = PlatformSessionManager.providerIds();
        new AlertDialog.Builder(this).setTitle("Choose platform")
            .setItems(labels, (dialog, which) -> PlatformSessionManager.showLoginDialog(
                this, ids[which], () -> {
                    toast("Platform session saved securely.");
                    if (screen == SETTINGS) show(SETTINGS);
                })).show();
    }

    private void pickPlatformCookies() {
        suppressBackgroundPause = true;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(i, PICK_COOKIES); }
        catch (Exception e) { toast("No file picker found."); }
    }

    private void importPlatformCookies(Uri uri) {
        bg.execute(() -> {
            File target = new File(getFilesDir(), "platform-cookies.txt");
            File temp = new File(getFilesDir(), "platform-cookies.txt.tmp");
            try (InputStream in = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                if (in == null) throw new java.io.IOException("Could not open the selected file.");
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (bytes.size() + n > 2 * 1024 * 1024) throw new java.io.IOException("Cookie file is too large (maximum 2 MB).");
                    bytes.write(buffer, 0, n);
                }
                String header = new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                if (!(header.startsWith("# Netscape HTTP Cookie File")
                        || header.startsWith("# HTTP Cookie File")
                        || header.startsWith("# Generated by")) || !header.contains("\t")) {
                    throw new java.io.IOException("Invalid cookie file. Export cookies in Netscape cookies.txt format.");
                }
                try (FileOutputStream out = new FileOutputStream(temp)) {
                    bytes.writeTo(out);
                    out.flush();
                    out.getFD().sync();
                }
                if (target.exists() && !target.delete()) throw new java.io.IOException("Could not replace the previous cookie file.");
                if (!temp.renameTo(target)) throw new java.io.IOException("Could not save cookies securely on this device.");
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        toast("Platform cookies imported. They stay on this device.");
                        show(SETTINGS);
                    }
                });
            } catch (Exception e) {
                try { temp.delete(); } catch (Exception ignored) { }
                String message = e.getMessage() == null ? "Cookie import failed." : e.getMessage();
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast(message); });
            }
        });
    }

    private void clearPlatformCookies() {
        YtDlpMediaEngine.clearPlatformCookies(this);
        toast("Saved platform cookies removed from this device.");
        show(SETTINGS);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_COOKIES) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) importPlatformCookies(data.getData());
            return;
        }
        if (requestCode != PICK_FILE) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            firstUri = null;
            return;
        }
        Uri uri = data.getData();
        if (firstUri == null) {
            onFirstFile(uri);
            return;
        }
        final Uri first = firstUri;
        final int tool = pendingTool;
        firstUri = null;
        if (tool == T_SOUND) runTool(() -> MediaTools.changeSound(this, first, uri));
        else if (tool == T_JOIN) runTool(() -> MediaTools.mergeAudio(this, first, uri));
    }

    private void onFirstFile(Uri uri) {
        switch (pendingTool) {
            case T_EXTRACT: runTool(() -> MediaTools.extractAudio(this, uri)); break;
            case T_PHOTO:
                askTimes("Photo from video", false, (start, end) ->
                    runTool(() -> MediaTools.saveThumbnail(this, uri, start)));
                break;
            case T_TRIM_VIDEO:
                askTimes("Trim video", true, (start, end) ->
                    runTool(() -> MediaTools.trimVideo(this, uri, start, end)));
                break;
            case T_MUTE: runTool(() -> MediaTools.muteVideo(this, uri)); break;
            case T_COMPRESS_VIDEO: runTool(() -> MediaTools.compressVideo(this, uri)); break;
            case T_AUDIO_CLEAN: runTool(() -> MediaTools.cleanAudio(this, uri)); break;
            case T_CAPTIONS: showCaptionEditor(uri); break;
            case T_AUDIO_CONVERT: showAudioConvertDialog(uri); break;
            case T_SOUND:
            case T_JOIN:
                firstUri = uri;
                toast(pendingTool == T_SOUND ? "Now choose the new audio (M4A)."
                    : "Now choose the second audio file.");
                pickFile(LinkLogic.AUDIO);
                break;
            case T_TRIM_AUDIO:
                askTimes("Trim audio", true, (start, end) ->
                    runTool(() -> MediaTools.trimAudio(this, uri, start, end)));
                break;
            case T_RING: runTool(() -> MediaTools.setRingtone(this, uri)); break;
            case T_INFO: runTool(() -> MediaTools.mediaInfo(this, uri)); break;
            default: break;
        }
    }

    private interface Times { void use(long start, long end); }
    private interface Job { String run(); }

    private void askTimes(String title, boolean range, Times use) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        EditText start = new EditText(this);
        start.setHint(range ? "Start time, like 0:30" : "Time, like 0:05");
        start.setText("0:00");
        box.addView(start);
        EditText end = new EditText(this);
        end.setHint("End time, like 1:30 (empty = to the end)");
        if (range) box.addView(end);
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK", (d, w) -> {
                long from = LinkLogic.parseTimeToSeconds(start.getText().toString());
                String endText = end.getText().toString().trim();
                long to = endText.isEmpty() ? 0 : LinkLogic.parseTimeToSeconds(endText);
                if (from < 0 || to < 0 || (to > 0 && to <= from)) {
                    toast("Check the times. Use minutes:seconds, like 1:30.");
                    return;
                }
                use.use(from, to);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showAudioConvertDialog(Uri uri) {
        String[] formats = {"MP3", "M4A / AAC", "WAV", "OPUS"};
        String[] values = {"mp3", "m4a", "wav", "opus"};
        new AlertDialog.Builder(this)
            .setTitle("Audio converter · Offline")
            .setItems(formats, (dialog, which) -> runTool(() -> MediaTools.convertAudio(this, uri, values[which])))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showCaptionEditor(Uri videoUri) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(14));
        root.setBackground(ui.cardBg(this));
        root.addView(ui.text(this, "Video Caption Studio", 18, ui.text, true));
        root.addView(ui.text(this,
            "Offline subtitle editor. Type or paste SRT cues, then export SRT/VTT or burn captions into the video.",
            12, ui.muted, false));
        EditText editor = new EditText(this);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextSize(13);
        editor.setTypeface(android.graphics.Typeface.MONOSPACE);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setSingleLine(false);
        editor.setMinLines(9);
        editor.setHint("1\n00:00:00,000 --> 00:00:03,000\nYour subtitle text\n\n2\n00:00:03,000 --> 00:00:06,000\nNext line");
        LinearLayout.LayoutParams ep = ui.matchWrap();
        ep.setMargins(0, dp(10), 0, dp(10));
        root.addView(editor, ep);
        Button saveSrt = ui.ghostButton(this, "Export SRT");
        Button saveVtt = ui.ghostButton(this, "Export VTT");
        Button burn = ui.primaryButton(this, "Burn captions into video");
        Button close = ui.ghostButton(this, "Close");
        for (Button b : new Button[]{saveSrt, saveVtt, burn, close}) {
            b.setTextSize(13); b.setMinHeight(dp(40)); b.setMinimumHeight(dp(40));
            LinearLayout.LayoutParams bp = ui.matchWrap(); bp.setMargins(0, dp(5), 0, 0); root.addView(b, bp);
        }
        saveSrt.setOnClickListener(v -> runTool(() -> MediaTools.saveSubtitle(this, videoUri,
            editor.getText().toString(), "srt")));
        saveVtt.setOnClickListener(v -> runTool(() -> MediaTools.saveSubtitle(this, videoUri,
            editor.getText().toString(), "vtt")));
        burn.setOnClickListener(v -> {
            String text = editor.getText().toString();
            if (text.trim().isEmpty()) { toast("Enter subtitle cues first."); return; }
            dialog.dismiss();
            runTool(() -> MediaTools.burnSubtitles(this, videoUri, text));
        });
        close.setOnClickListener(v -> dialog.dismiss());
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        dialog.setContentView(scroll);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(
            Math.min(getResources().getDisplayMetrics().widthPixels - dp(28), dp(460)),
            Math.min(getResources().getDisplayMetrics().heightPixels - dp(80), dp(680)));
        }
    }

    private void runTool(Job job) {
        toolsResult = "Working...";
        if (screen == STUDIO) show(STUDIO);
        bg.execute(() -> {
            String result = job.run();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                toolsResult = result;
                if (screen == STUDIO) show(STUDIO);
                else toast(result);
            });
        });
    }

    // ------------------------------------------------------------- Settings

    private void buildSettings(LinearLayout page) {
        page.addView(titleBar("Settings"));

        LinearLayout appearance = ui.card(this);
        appearance.addView(ui.text(this, "Appearance", 16, ui.text, true));
        appearance.addView(ui.spacer(this, 10));
        LinearLayout themeRow = ui.row(this);
        themeRow.addView(themeBtn("Dark", Prefs.THEME_DARK), ui.weight(1f));
        themeRow.addView(gap(8));
        themeRow.addView(themeBtn("Light", Prefs.THEME_LIGHT), ui.weight(1f));
        themeRow.addView(gap(8));
        themeRow.addView(themeBtn("System", Prefs.THEME_SYSTEM), ui.weight(1f));
        appearance.addView(ui.spacer(this, 4));
        appearance.addView(themeRow);
        page.addView(appearance);

        LinearLayout downloads = ui.card(this);
        downloads.addView(ui.text(this, "Downloads", 17, ui.text, true));
        downloads.addView(ui.spacer(this, 6));
        downloads.addView(ui.text(this, "Downloads at the same time", 14, ui.muted, false));
        downloads.addView(ui.spacer(this, 10));
        int selectedLimit = prefs.concurrentLimit();
        int[] commonLimits = new int[]{1, 2, 3, 5, 10};
        for (int rowIndex = 0; rowIndex < 2; rowIndex++) {
            LinearLayout limitRow = ui.row(this);
            int start = rowIndex == 0 ? 0 : 3;
            int end = rowIndex == 0 ? 3 : commonLimits.length;
            for (int i = start; i < end; i++) {
                final int val = commonLimits[i];
                Button b = selectedLimit == val ? ui.primaryButton(this, String.valueOf(val))
                    : ui.ghostButton(this, String.valueOf(val));
                b.setTextSize(13);
                b.setMinWidth(0); b.setMinimumWidth(0);
                b.setMinHeight(dp(36)); b.setMinimumHeight(dp(36));
                b.setPadding(dp(8), dp(2), dp(8), dp(2));
                b.setOnClickListener(v -> {
                    prefs.setConcurrentLimit(val);
                    show(SETTINGS);
                });
                limitRow.addView(b, new LinearLayout.LayoutParams(0, dp(36), 1f));
                if (i < end - 1) limitRow.addView(gap(8));
            }
            if (rowIndex == 1) {
                Button custom = ui.ghostButton(this, "Custom");
                custom.setTextSize(12);
                custom.setMinWidth(0); custom.setMinimumWidth(0);
                custom.setMinHeight(dp(48)); custom.setMinimumHeight(dp(48));
                custom.setPadding(dp(6), dp(2), dp(6), dp(2));
                custom.setOnClickListener(v -> chooseCustomConcurrency());
                limitRow.addView(gap(8));
                limitRow.addView(custom, new LinearLayout.LayoutParams(0, dp(48), 1f));
            }
            downloads.addView(limitRow);
            if (rowIndex == 0) downloads.addView(ui.spacer(this, 7));
        }
        downloads.addView(ui.spacer(this, 6));
        downloads.addView(ui.text(this,
            "Limit: " + prefs.concurrentLimitLabel() + " simultaneous download(s).",
            12, ui.muted, false));
        downloads.addView(ui.spacer(this, 10));
        downloads.addView(ui.text(this, "Manual retry only — failed downloads do not restart automatically", 12, ui.muted, false));
        downloads.addView(ui.spacer(this, 12));
        downloads.addView(switchRow("Wi-Fi only", "Wait for Wi-Fi before downloading",
            prefs.wifiOnly(), v -> prefs.setWifiOnly(v)));
        downloads.addView(ui.spacer(this, 10));
        downloads.addView(switchRow("Completion alerts", "Notify when a download finishes or fails",
            prefs.completionAlerts(), v -> prefs.setCompletionAlerts(v)));
        page.addView(downloads);

        LinearLayout background = ui.card(this);
        background.addView(ui.text(this, "Background", 17, ui.text, true));
        background.addView(ui.spacer(this, 8));
        background.addView(switchRow("Continue in background", "Keep downloading when the app is closed",
            prefs.backgroundDownloads(), v -> prefs.setBackgroundDownloads(v)));
        background.addView(ui.spacer(this, 8));
        background.addView(ui.text(this,
            "Battery controls differ by Android version and phone maker. Zyro checks Android's Doze exemption separately from the manufacturer's Unrestricted setting.",
            12, ui.muted, false));
        background.addView(ui.spacer(this, 10));
        LinearLayout dozeRow = ui.row(this);
        dozeRow.addView(ui.text(this, "Doze optimization exemption", 13, ui.text, true), ui.weight(1f));
        TextView dozeState = ui.text(this, isBatteryUnrestricted() ? "Granted" : "Not granted", 12,
            isBatteryUnrestricted() ? ui.accent : ui.muted, true);
        dozeRow.addView(dozeState);
        background.addView(dozeRow);
        background.addView(ui.spacer(this, 8));
        LinearLayout actions = ui.row(this);
        Button deviceBattery = ui.ghostButton(this, "Device battery settings");
        deviceBattery.setTextSize(12);
        deviceBattery.setMinHeight(dp(38)); deviceBattery.setMinimumHeight(dp(38));
        deviceBattery.setPadding(dp(10), dp(4), dp(10), dp(4));
        deviceBattery.setOnClickListener(v -> openDeviceBatterySettings());
        actions.addView(deviceBattery, new LinearLayout.LayoutParams(0, dp(40), 1f));
        actions.addView(gap(8));
        Button doze = ui.ghostButton(this, "Doze exemption");
        doze.setTextSize(12);
        doze.setMinHeight(dp(38)); doze.setMinimumHeight(dp(38));
        doze.setPadding(dp(10), dp(4), dp(10), dp(4));
        doze.setOnClickListener(v -> {
            refreshSettingsOnResume = true;
            requestUnrestrictedBattery();
        });
        actions.addView(doze, new LinearLayout.LayoutParams(0, dp(40), 1f));
        background.addView(actions);
        page.addView(background);

        LinearLayout engine = ui.card(this);
        engine.addView(ui.text(this, "Engine", 17, ui.text, true));
        engine.addView(ui.spacer(this, 8));
        LinearLayout extractorRow = ui.row(this);
        extractorRow.addView(ui.text(this, "yt-dlp", 14, ui.text, true), ui.weight(1f));
        TextView extractorVer = ui.text(this, "Checking…", 13, ui.muted, false);
        extractorRow.addView(extractorVer);
        engine.addView(extractorRow);
        engine.addView(ui.spacer(this, 4));
        engine.addView(ui.text(this, "Bundled with the app. Updates arrive with app updates.", 12, ui.muted, false));
        engine.addView(ui.spacer(this, 8));
        TextView runtimeStatus = ui.text(this, RuntimeSelfCheck.summary(), 12, ui.muted, true);
        engine.addView(runtimeStatus);
        engine.addView(ui.spacer(this, 6));
        TextView runtimeDetails = ui.text(this, RuntimeSelfCheck.componentDetails(), 11, ui.muted, false);
        runtimeDetails.setTextIsSelectable(true);
        engine.addView(runtimeDetails);
        engine.addView(ui.spacer(this, 6));
        Button runRuntimeCheck = ui.ghostButton(this, "Run runtime self-check");
        runRuntimeCheck.setMinHeight(dp(40)); runRuntimeCheck.setMinimumHeight(dp(40));
        runRuntimeCheck.setOnClickListener(v -> {
            runtimeStatus.setText("Checking Python, yt-dlp, transport, media tools and storage…");
            runtimeDetails.setText("Component details pending");
            RuntimeSelfCheck.runAsync(getApplicationContext(), result -> {
                runtimeStatus.setText(RuntimeSelfCheck.summaryText(result));
                runtimeDetails.setText(RuntimeSelfCheck.componentDetailsText(result));
            });
        });
        engine.addView(runRuntimeCheck, ui.matchWrap());
        page.addView(engine);

        LinearLayout backend = ui.card(this);
        backend.addView(ui.text(this, "Optional Backend API", 17, ui.text, true));
        backend.addView(ui.spacer(this, 6));
        backend.addView(ui.text(this, "Used only when the local platform engine fails. Configure a trusted backend you control.", 12, ui.muted, false));
        backend.addView(ui.spacer(this, 8));
        EditText backendUrl = new EditText(this);
        backendUrl.setSingleLine(true);
        backendUrl.setTextSize(13);
        backendUrl.setHint("Backend API URL (https://...)");
        backendUrl.setText(prefs.backendUrl());
        backend.addView(backendUrl, ui.matchWrap());
        backend.addView(ui.spacer(this, 6));
        EditText backendKey = new EditText(this);
        backendKey.setSingleLine(true);
        backendKey.setTextSize(13);
        backendKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        backendKey.setHint("Backend API Key (optional; encrypted on device)");
        backendKey.setText(prefs.backendApiKey(this));
        backend.addView(backendKey, ui.matchWrap());
        backend.addView(ui.spacer(this, 6));
        Switch backendEnabled = new Switch(this);
        backendEnabled.setText("Use backend when local fails");
        backendEnabled.setTextColor(ui.text);
        backendEnabled.setTextSize(13);
        backendEnabled.setChecked(prefs.useBackendWhenLocalFails());
        backend.addView(backendEnabled);
        backend.addView(ui.spacer(this, 8));
        Button saveBackend = ui.ghostButton(this, "Save backend settings");
        saveBackend.setMinHeight(dp(40)); saveBackend.setMinimumHeight(dp(40));
        saveBackend.setOnClickListener(v -> {
            String value = backendUrl.getText() == null ? "" : backendUrl.getText().toString().trim();
            try {
                if (!value.isEmpty()) BackendApiClient.validateBaseUrl(value);
                prefs.setBackendUrl(value);
                prefs.setBackendApiKey(this, backendKey.getText() == null ? "" : backendKey.getText().toString());
                prefs.setUseBackendWhenLocalFails(backendEnabled.isChecked());
                toast("Backend settings saved.");
            } catch (Exception error) {
                toast("Backend URL rejected: " + (error.getMessage() == null ? "invalid URL" : error.getMessage()));
            }
        });
        backend.addView(saveBackend, ui.matchWrap());
        page.addView(backend);

        LinearLayout platformAccess = ui.card(this);
        LinearLayout platformRow = ui.row(this);
        LinearLayout platformText = new LinearLayout(this);
        platformText.setOrientation(LinearLayout.VERTICAL);
        platformText.addView(ui.text(this, "Platform access", 15, ui.text, true));
        platformText.addView(ui.spacer(this, 2));
        boolean webSessionReady = PlatformSessionManager.hasAnySession(this);
        boolean legacyCookiesReady = new java.io.File(getFilesDir(), "platform-cookies.txt").isFile();
        platformText.addView(ui.text(this, webSessionReady ? "Signed in sessions available"
            : legacyCookiesReady ? "Imported cookies available" : "Anonymous public mode", 11, ui.muted, false));
        platformRow.addView(platformText, new LinearLayout.LayoutParams(0, -2, 1f));
        Button importCookies = ui.smallButton(this,
            new java.io.File(getFilesDir(), "platform-cookies.txt").isFile()
                ? "Replace cookies.txt (optional)" : "Import cookies.txt (optional)", false);
        importCookies.setTextSize(11);
        importCookies.setMinHeight(dp(38)); importCookies.setMinimumHeight(dp(38));
        importCookies.setOnClickListener(v -> pickPlatformCookies());
        platformRow.addView(importCookies);
        platformAccess.addView(platformRow);
        page.addView(platformAccess);

        bg.execute(() -> {
            String version = YtDlpMediaEngine.extractorVersion(this);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) extractorVer.setText(version);
            });
        });

        LinearLayout storage = ui.card(this);
        storage.addView(ui.text(this, "Storage", 17, ui.text, true));
        storage.addView(ui.spacer(this, 8));
        try {
            java.io.File storageRoot = getExternalFilesDir(null);
            StatFs fs = new StatFs((storageRoot == null ? Environment.getDataDirectory() : storageRoot).getPath());
            storage.addView(ui.text(this,
                LinkLogic.formatSize(fs.getAvailableBytes()) + " free of "
                    + LinkLogic.formatSize(fs.getTotalBytes()), 14, ui.muted, false));
        } catch (Exception ignored) { }
        storage.addView(ui.spacer(this, 8));
        storage.addView(ui.text(this,
            "Videos, audio, images, documents and other files are saved under Download/Zyro.",
            13, ui.muted, false));
        page.addView(storage);

        LinearLayout diagnostics = ui.card(this);
        diagnostics.addView(ui.text(this, "Debug Report", 17, ui.text, true));
        diagnostics.addView(ui.spacer(this, 6));
        diagnostics.addView(ui.text(this,
            "Create a local, sanitized JSON report for troubleshooting. It excludes cookies, tokens, authorization headers and URL query parameters. No report is uploaded.",
            12, ui.muted, false));
        diagnostics.addView(ui.spacer(this, 10));
        TextView diagnosticsStatus = ui.text(this, "  DIAGNOSTICS READY  ", 11,
            ui.dark ? 0xFF8DE5D4 : 0xFF087F70, true);
        GradientDrawable diagnosticsChip = new GradientDrawable();
        diagnosticsChip.setColor(ui.dark ? 0x3320BFA5 : 0x1A0B9B84);
        diagnosticsChip.setCornerRadius(dp(30));
        diagnosticsChip.setStroke(dp(1), ui.dark ? 0x664DD6C3 : 0x5580CFC2);
        diagnosticsStatus.setBackground(diagnosticsChip);
        diagnosticsStatus.setPadding(dp(8), dp(3), dp(8), dp(3));
        diagnosticsStatus.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        diagnostics.addView(diagnosticsStatus);
        diagnostics.addView(ui.spacer(this, 8));
        Button createReport = ui.primaryButton(this, "Create Debug Report");
        createReport.setMinHeight(dp(48)); createReport.setMinimumHeight(dp(48));
        createReport.setOnClickListener(v -> showLocalDebugReport());
        diagnostics.addView(createReport, ui.matchWrap());
        page.addView(diagnostics);

        LinearLayout about = ui.card(this);
        ImageView aboutLogo = new ImageView(this);
        aboutLogo.setImageResource(R.drawable.zyro_logo);
        aboutLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        aboutLogo.setAdjustViewBounds(true);
        int aboutPad = Ui.dp(this, 6);
        aboutLogo.setPadding(aboutPad, aboutPad, aboutPad, aboutPad);
        aboutLogo.setContentDescription("Zyro Downloader logo");
        about.addView(aboutLogo, new LinearLayout.LayoutParams(Ui.dp(this, 72), Ui.dp(this, 72)));
        about.addView(ui.spacer(this, 10));
        about.addView(ui.text(this, "About & Updates", 17, ui.text, true));
        about.addView(ui.spacer(this, 6));
        about.addView(ui.text(this,
            "Zyro Downloader\nVersion " + versionName() + "\nEverything. One Tap.\n\n"
                + "Developer : Z - A - K\n\n"
                + "Free to use. No login. No subscription.",
            14, ui.muted, false));
        about.addView(ui.spacer(this, 12));
        updateStatusView = ui.text(this, "", 12, ui.muted, false);
        Button checkUpdates = ui.ghostButton(this, "Check for updates");
        checkUpdates.setTextSize(13);
        checkUpdates.setMinHeight(dp(40));
        checkUpdates.setMinimumHeight(dp(40));
        updateActionButton = checkUpdates;
        checkUpdates.setOnClickListener(v -> onUpdateActionClicked());
        about.addView(updateStatusView);
        about.addView(ui.spacer(this, 8));
        about.addView(checkUpdates, ui.matchWrap());
        refreshUpdateArea();
        about.addView(ui.spacer(this, 12));
        Button privacy = ui.ghostButton(this, "Privacy policy");
        privacy.setTextSize(13);
        privacy.setMinHeight(dp(40));
        privacy.setMinimumHeight(dp(40));
        privacy.setOnClickListener(v -> showPrivacyDialog());
        about.addView(privacy, ui.matchWrap());
        page.addView(about);
    }

    private static final int REQUEST_DEBUG_REPORT_STORAGE = 44;
    private String pendingDebugReport;

    private void showLocalDebugReport() {
        final String report;
        try {
            String attemptUrl = YtDlpMediaEngine.lastAttemptUrl == null || YtDlpMediaEngine.lastAttemptUrl.isEmpty()
                ? urlText : YtDlpMediaEngine.lastAttemptUrl;
            report = DebugReport.create(this, attemptUrl, YtDlpMediaEngine.lastFormatCount,
                YtDlpMediaEngine.lastFormatSizes, YtDlpMediaEngine.lastDuration,
                YtDlpMediaEngine.lastHttpStatus, YtDlpMediaEngine.lastErrorClass,
                YtDlpMediaEngine.lastOutcome, YtDlpMediaEngine.lastActiveHandler,
                YtDlpMediaEngine.lastPythonVersion, YtDlpMediaEngine.lastYtDlpVersion,
                YtDlpMediaEngine.lastCurlCffiVersion, YtDlpMediaEngine.lastJsRuntimeStatus);
            if (report == null || report.trim().isEmpty()) {
                throw new IllegalStateException("Debug report generator returned an empty JSON document.");
            }
        } catch (Exception error) {
            String detail = error.getMessage();
            if (detail == null || detail.trim().isEmpty()) detail = error.toString();
            new AlertDialog.Builder(this).setTitle("Local Debug Report")
                .setMessage("Could not generate debug report:\n" + detail)
                .setPositiveButton("Close", null).show();
            return;
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(12));
        TextView description = ui.text(this,
            "Review this sanitized report before sharing. It remains on this device unless you choose to share it.",
            12, ui.muted, false);
        content.addView(description);
        content.addView(ui.spacer(this, 8));
        ScrollView previewScroll = new ScrollView(this);
        previewScroll.setFillViewport(false);
        TextView preview = ui.text(this, report, 11, ui.text, false);
        preview.setTextIsSelectable(true);
        preview.setTypeface(android.graphics.Typeface.MONOSPACE);
        preview.setPadding(dp(10), dp(10), dp(10), dp(10));
        preview.setBackground(ui.rounded(ui.surface2, 12, this));
        previewScroll.addView(preview, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(previewScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        Button copy = ui.ghostButton(this, "Copy JSON");
        Button save = ui.ghostButton(this, "Save JSON");
        Button share = ui.ghostButton(this, "Share Diagnostics");
        actions.addView(copy, ui.matchWrap());
        actions.addView(ui.spacer(this, 5));
        actions.addView(save, ui.matchWrap());
        actions.addView(ui.spacer(this, 5));
        actions.addView(share, ui.matchWrap());
        content.addView(ui.spacer(this, 10));
        content.addView(actions);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("Local Debug Report")
            .setView(content)
            .setNegativeButton("Close", null)
            .create();
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard == null) {
                toast("Clipboard service is unavailable.");
                return;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText("Zyro Debug Report", report));
            toast("Sanitized JSON copied to clipboard.");
        });
        save.setOnClickListener(v -> saveLocalDebugReport(report));
        share.setOnClickListener(v -> shareDebugReport(report));
        dialog.show();
        if (dialog.getWindow() != null) {
            int width = Math.min(dp(560), getResources().getDisplayMetrics().widthPixels - dp(32));
            dialog.getWindow().setLayout(Math.max(dp(280), width), dp(620));
        }
    }

    private void shareDebugReport(String report) {
        try {
            File directory = new File(getCacheDir(), "shared-diagnostics");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new java.io.IOException("Could not create diagnostics sharing folder.");
            }
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
            File file = new File(directory, "zyro-debug-" + stamp + ".json");
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(report.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                output.flush();
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/json");
            send.putExtra(Intent.EXTRA_SUBJECT, "Zyro Downloader diagnostics");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newUri(getContentResolver(), "Zyro diagnostics JSON", uri));
            startActivity(Intent.createChooser(send, "Share diagnostics"));
        } catch (Exception error) {
            String detail = error.getMessage();
            toast("Could not share diagnostics: " + (detail == null ? error.getClass().getSimpleName() : detail));
        }
    }

    private void saveLocalDebugReport(String report) {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingDebugReport = report;
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_DEBUG_REPORT_STORAGE);
            return;
        }
        writeLocalDebugReport(report);
    }

    private void writeLocalDebugReport(String report) {
        try {
            Uri savedUri = DebugReport.save(this, report);
            String savedName = "zyro-debug-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date()) + ".json";
            if (savedUri != null && "content".equals(savedUri.getScheme())) {
                try (android.database.Cursor cursor = getContentResolver().query(savedUri,
                        new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                        savedName = cursor.getString(0);
                    }
                }
                toast("Saved: Download/Zyro/logs/" + savedName);
            } else {
                toast("Saved: " + (savedUri == null ? savedName : savedUri.getPath()));
            }
        } catch (Exception e) {
            toast("Could not save report: " + e.getClass().getSimpleName());
        }
    }

    private boolean isBatteryUnrestricted() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(android.content.Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /** Open the OEM app-battery page; its Unrestricted toggle is not exposed by a portable Android API. */
    private void openDeviceBatterySettings() {
        refreshSettingsOnResume = true;
        try {
            Intent appInfo = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
            startActivity(appInfo);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception ignored) {
                toast("Open Android Settings → Apps → Zyro Downloader → Battery.");
            }
        }
    }

    private boolean requestUnrestrictedBattery() {
        if (Build.VERSION.SDK_INT < 23) {
            toast("Battery optimization controls are not available on this Android version.");
            return false;
        }
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        String pkg = getPackageName();
        if (pm != null && pm.isIgnoringBatteryOptimizations(pkg)) {
            toast("Zyro Downloader is already unrestricted.");
            return false;
        }
        try {
            Intent request = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            request.setData(Uri.parse("package:" + pkg));
            startActivity(request);
            return true;
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                return true;
            } catch (Exception ignored) {
                toast("Open Android Settings → Apps → Zyro Downloader → Battery → Unrestricted.");
                return false;
            }
        }
    }

    private void showPrivacyDialog() {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(14));
        root.setBackground(ui.cardBg(this));
        TextView heading = ui.text(this, "Privacy policy", 18, ui.text, true);
        root.addView(heading);
        root.addView(ui.spacer(this, 10));
        ScrollView scroll = new ScrollView(this);
        TextView body = ui.text(this, PRIVACY_TEXT, 13, ui.muted, false);
        body.setPadding(0, 0, dp(4), dp(8));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
        Button close = ui.primaryButton(this, "Close");
        close.setTextSize(14);
        close.setMinHeight(dp(40));
        close.setMinimumHeight(dp(40));
        close.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams cp = ui.matchWrap();
        cp.setMargins(0, dp(12), 0, 0);
        root.addView(close, cp);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(420)),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(
            Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(420)),
            ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void chooseCustomConcurrency() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("Enter a number from 1 to 100");
        input.setText(String.valueOf(prefs.concurrentLimit()));
        input.setSelectAllOnFocus(true);
        int pad = dp(18);
        input.setPadding(pad, dp(10), pad, dp(10));
        new AlertDialog.Builder(this)
            .setTitle("Custom simultaneous downloads")
            .setMessage("Choose a positive whole number from 1 to 100. Higher values use more memory and network resources.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", (dialog, which) -> {
                String raw = input.getText() == null ? "" : input.getText().toString().trim();
                try {
                    int value = Integer.parseInt(raw);
                    if (value < 1 || value > Prefs.MAX_CUSTOM_LIMIT) {
                        toast("Enter a whole number from 1 to 100.");
                        return;
                    }
                    prefs.setConcurrentLimit(value);
                    show(SETTINGS);
                } catch (NumberFormatException e) {
                    toast("Enter a whole number from 1 to 100.");
                }
            }).show();
    }

    private Button themeBtn(String label, String value) {
        boolean sel = value.equals(prefs.theme());
        Button b = sel ? ui.primaryButton(this, label) : ui.ghostButton(this, label);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        b.setOnClickListener(v -> {
            prefs.setTheme(value);
            recreate();
        });
        return b;
    }

    private interface BoolChange { void onChange(boolean v); }

    private View switchRow(String title, String body, boolean checked, BoolChange change) {
        LinearLayout row = ui.row(this);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(ui.text(this, title, 15, ui.text, true));
        texts.addView(ui.text(this, body, 13, ui.muted, false));
        row.addView(texts, ui.weight(1f));
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        android.content.res.ColorStateList tint = new android.content.res.ColorStateList(
            new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
            new int[]{ui.accent, ui.muted});
        sw.setThumbTintList(tint);
        sw.setTrackTintList(tint);
        sw.setOnCheckedChangeListener((btn, isChecked) -> change.onChange(isChecked));
        row.addView(sw);
        return row;
    }

    private static final String PRIVACY_TEXT =
        "Zyro Downloader does not require an account. Download history and settings are stored on your phone.\n\n"
        + "Optional platform cookies imported by you are stored only in the app's private on-device storage and can be removed in Settings. They are sent only to the relevant platform by yt-dlp to access content your signed-in account can view.\n\n"
        + "For platform downloads, the link is sent directly to the platform through the built-in yt-dlp engine. The platform may receive normal request metadata, such as your IP address and requested URL, and apply its own privacy policy. Media streams are downloaded to your phone without passing through a Zyro Downloader server.\n\n"
        + "Offline Studio tools process selected local media on this device and do not upload it. This build does not include ads or analytics.\n\n"
        + "Please use this app responsibly and only download content you own or have permission to download. You are responsible for how you use the app and for following the terms and laws that apply in your country. The developer is not responsible for any misuse of the app by its users.";

    // ------------------------------------------------------------- Helpers

    private int dp(int v) { return Ui.dp(this, v); }

    private View gap(int width) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(width), 1));
        return v;
    }

    private Button chip(String label, boolean selected) {
        Button b = selected ? ui.primaryButton(this, label) : ui.ghostButton(this, label);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        b.setPadding(dp(14), dp(4), dp(14), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMargins(0, 0, dp(6), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private Button iconButton(String glyph) {
        Button b = new Button(this);
        b.setText(glyph);
        b.setAllCaps(false);
        b.setTextSize(20);
        b.setTextColor(ui.muted);
        b.setBackground(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        b.setStateListAnimator(null);
        return b;
    }

    private interface TextSink { void accept(String s); }

    private TextWatcher watch(TextSink sink) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { sink.accept(s.toString()); }
        };
    }

    private ProgressBar progressBar(int pct) {
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(pct);
        bar.getProgressDrawable().setTint(ui.accent);
        return bar;
    }

    private String clipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence t = clip.getItemAt(0).coerceToText(this);
                    return t == null ? null : t.toString();
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }
}
