package com.zyro.downloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

public final class Prefs {
    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_SYSTEM = "system";
    /** Sentinel for "no limit": every queued download may run at once. */
    public static final int LIMIT_UNLIMITED = -1;
    /** Highest numeric custom value accepted by the dialog. */
    public static final int MAX_CUSTOM_LIMIT = 100;

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getSharedPreferences("zyro_prefs", Context.MODE_PRIVATE);
    }

    public String theme() { return sp.getString("theme", THEME_SYSTEM); }
    public void setTheme(String t) { sp.edit().putString("theme", t).apply(); }

    public boolean isDark(Context ctx) {
        String t = theme();
        if (THEME_DARK.equals(t)) return true;
        if (THEME_LIGHT.equals(t)) return false;
        int mode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Simultaneous download limit. {@link #LIMIT_UNLIMITED} (-1) means no
     * limit. Older builds capped the stored value at 10; values above the
     * old cap are now honoured up to {@link #MAX_CUSTOM_LIMIT}.
     */
    public int concurrentLimit() {
        int v = sp.getInt("concurrent", 2);
        if (v == LIMIT_UNLIMITED || v == Integer.MAX_VALUE) return LIMIT_UNLIMITED;
        if (v < 1) return 1;
        return Math.min(MAX_CUSTOM_LIMIT, v);
    }
    public boolean isUnlimited() { return concurrentLimit() == LIMIT_UNLIMITED; }
    public void setConcurrentLimit(int v) {
        int stored;
        if (v == LIMIT_UNLIMITED || v == Integer.MAX_VALUE) stored = LIMIT_UNLIMITED;
        else stored = Math.max(1, Math.min(MAX_CUSTOM_LIMIT, v));
        sp.edit().putInt("concurrent", stored).apply();
    }
    public void setUnlimited(boolean unlimited) {
        sp.edit().putInt("concurrent", unlimited ? LIMIT_UNLIMITED : 2).apply();
    }
    /** Short label for settings UI: "Unlimited" or the number. */
    public String concurrentLimitLabel() {
        return isUnlimited() ? "Unlimited" : String.valueOf(concurrentLimit());
    }

    public boolean wifiOnly() { return sp.getBoolean("wifi_only", false); }
    public void setWifiOnly(boolean v) { sp.edit().putBoolean("wifi_only", v).apply(); }

    public boolean completionAlerts() { return sp.getBoolean("alerts", true); }
    public void setCompletionAlerts(boolean v) { sp.edit().putBoolean("alerts", v).apply(); }

    public boolean failureAlerts() { return sp.getBoolean("failure_alerts", true); }
    public void setFailureAlerts(boolean v) { sp.edit().putBoolean("failure_alerts", v).apply(); }

    public boolean pausedAlerts() { return sp.getBoolean("paused_alerts", false); }
    public void setPausedAlerts(boolean v) { sp.edit().putBoolean("paused_alerts", v).apply(); }

    /** Exactly three automatic recovery attempts for retryable transient failures. */
    public int autoRetry() { return 3; }
    public void setAutoRetry(int v) { /* Retry policy is fixed at three attempts. */ }

    /** Keep downloading when the app screen is closed. */
    public boolean backgroundDownloads() { return sp.getBoolean("background", true); }
    public void setBackgroundDownloads(boolean v) { sp.edit().putBoolean("background", v).apply(); }

    /** Resume from where a download stopped; off = start again from zero. */
    public boolean resumeDownloads() { return sp.getBoolean("resume", true); }
    public void setResumeDownloads(boolean v) { sp.edit().putBoolean("resume", v).apply(); }

    /** Custom download folder chosen with the system folder picker (SAF tree URI), "" = default. */
    public String customFolderUri() { return sp.getString("custom_folder_uri", ""); }
    public String customFolderName() { return sp.getString("custom_folder_name", ""); }
    public void setCustomFolder(String uri, String name) {
        sp.edit().putString("custom_folder_uri", uri == null ? "" : uri)
            .putString("custom_folder_name", name == null ? "" : name).apply();
    }

    public String downloadSort() { return sp.getString("download_sort", "newest"); }
    public void setDownloadSort(String v) { sp.edit().putString("download_sort", v).apply(); }
    public String historySort() { return sp.getString("history_sort", "newest"); }
    public void setHistorySort(String v) { sp.edit().putString("history_sort", v).apply(); }

    /** Saved video playback position per file, so reopening continues where it stopped. */
    public int videoPosition(String uri) {
        return sp.getInt("vpos_" + Integer.toHexString(uri == null ? 0 : uri.hashCode()), 0);
    }
    public void setVideoPosition(String uri, int posMs) {
        sp.edit().putInt("vpos_" + Integer.toHexString(uri == null ? 0 : uri.hashCode()), posMs).apply();
    }
}
