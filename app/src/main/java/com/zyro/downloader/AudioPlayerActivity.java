package com.zyro.downloader;

import android.app.Activity;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** Dedicated audio player experience, separate from the video player. */
public class AudioPlayerActivity extends Activity {
    private SeekBar seek;
    private TextView time, titleView;
    private Button playBtn, speedBtn;
    private final Handler handler = new Handler();
    private boolean seeking = false;
    private float speed = 1f;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            MediaPlayer p = AudioPlaybackService.player;
            if (p != null) {
                try {
                    int dur = p.getDuration();
                    if (dur > 0 && !seeking) {
                        seek.setMax(dur);
                        seek.setProgress(p.getCurrentPosition());
                        time.setText(LinkLogic.formatDuration(p.getCurrentPosition())
                            + " / " + LinkLogic.formatDuration(dur));
                    }
                    playBtn.setText(p.isPlaying() ? "Pause" : "Play");
                } catch (Exception ignored) { }
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        Prefs prefs = new Prefs(this);
        boolean dark = prefs.isDark(this);
        setTheme(dark ? R.style.Theme_Zyro_Dark : R.style.Theme_Zyro_Light);
        super.onCreate(saved);
        Ui ui = new Ui(dark);
        getWindow().setStatusBarColor(ui.bg);
        getWindow().setNavigationBarColor(ui.bg);
        if (!dark) {
            getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        String uriStr = getIntent().getStringExtra("uri");
        String title = getIntent().getStringExtra("title");
        if (title == null) title = "Audio";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setPadding(Ui.dp(this, 24), Ui.dp(this, 28), Ui.dp(this, 24), Ui.dp(this, 28));
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView badge = ui.text(this, "Z", 54, ui.onAccent, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(ui.accentBg(this));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(this, 150), Ui.dp(this, 150));
        blp.setMargins(0, Ui.dp(this, 30), 0, Ui.dp(this, 26));
        root.addView(badge, blp);

        titleView = ui.text(this, title, 20, ui.text, true);
        titleView.setGravity(Gravity.CENTER);
        titleView.setMaxLines(3);
        root.addView(titleView);
        root.addView(ui.spacer(this, 6));
        TextView sub = ui.text(this, "Audio  •  Zyro Downloader", 14, ui.muted, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);
        root.addView(ui.spacer(this, 34));

        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) { }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                MediaPlayer p = AudioPlaybackService.player;
                if (p != null) { try { p.seekTo(s.getProgress()); } catch (Exception ignored) { } }
            }
        });
        root.addView(seek, ui.matchWrap());
        time = ui.text(this, "0:00 / 0:00", 13, ui.muted, false);
        time.setGravity(Gravity.CENTER);
        root.addView(time);
        root.addView(ui.spacer(this, 22));

        LinearLayout row = ui.row(this);
        playBtn = ui.primaryButton(this, "Pause");
        playBtn.setOnClickListener(v -> {
            MediaPlayer p = AudioPlaybackService.player;
            if (p != null) {
                try { if (p.isPlaying()) p.pause(); else p.start(); }
                catch (Exception ignored) { }
            } else if (uriStr != null) {
                AudioPlaybackService.play(this, Uri.parse(uriStr), titleView.getText().toString());
            }
        });
        row.addView(playBtn, ui.weight(1.4f));
        row.addView(new android.view.View(this), new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        speedBtn = ui.ghostButton(this, "1.0x");
        speedBtn.setOnClickListener(v -> {
            speed = speed >= 2f ? 0.5f : speed + 0.5f;
            speedBtn.setText(speed + "x");
            MediaPlayer p = AudioPlaybackService.player;
            if (p != null) {
                try { p.setPlaybackParams(p.getPlaybackParams().setSpeed(speed)); }
                catch (Exception ignored) { }
            }
        });
        row.addView(speedBtn, ui.weight(0.8f));
        root.addView(row, ui.matchWrap());
        root.addView(ui.spacer(this, 16));
        TextView note = ui.text(this, "Audio keeps playing in the background. Use the notification to pause or stop.",
            13, ui.muted, false);
        note.setGravity(Gravity.CENTER);
        root.addView(note);
        setContentView(root);

        // Start playback if this track is not already loaded.
        if (uriStr != null && !uriStr.equals(AudioPlaybackService.uriString)) {
            AudioPlaybackService.play(this, Uri.parse(uriStr), title);
        }
        handler.post(tick);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }
}
