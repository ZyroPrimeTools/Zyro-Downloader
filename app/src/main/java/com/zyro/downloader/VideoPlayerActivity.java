package com.zyro.downloader;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

/** Dedicated video player experience. */
public class VideoPlayerActivity extends Activity {
    private VideoView video;
    private SeekBar seek;
    private TextView time, titleView;
    private Button playBtn, speedBtn;
    private final Handler handler = new Handler();
    private boolean seeking = false;
    private float speed = 1f;
    private boolean landscape = false;
    private MediaPlayer preparedPlayer;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (video != null && video.getDuration() > 0 && !seeking) {
                seek.setMax(video.getDuration());
                seek.setProgress(video.getCurrentPosition());
                time.setText(LinkLogic.formatDuration(video.getCurrentPosition())
                    + " / " + LinkLogic.formatDuration(video.getDuration()));
            }
            playBtn.setText(video != null && video.isPlaying() ? "Pause" : "Play");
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
        if (title == null) title = "Video";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);

        titleView = ui.text(this, title, 17, ui.text, true);
        titleView.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 8));
        titleView.setMaxLines(2);
        root.addView(titleView);

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        video = new VideoView(this);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        stage.addView(video, vlp);
        root.addView(stage, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(Ui.dp(this, 18), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 20));

        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) { }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                video.seekTo(s.getProgress());
            }
        });
        controls.addView(seek);

        time = ui.text(this, "0:00 / 0:00", 13, ui.muted, false);
        controls.addView(time);
        controls.addView(ui.spacer(this, 8));

        LinearLayout row = ui.row(this);
        playBtn = ui.primaryButton(this, "Pause");
        playBtn.setOnClickListener(v -> {
            if (video.isPlaying()) video.pause(); else video.start();
        });
        row.addView(playBtn, ui.weight(1.4f));
        row.addView(new android.view.View(this), new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        speedBtn = ui.ghostButton(this, "1.0x");
        speedBtn.setOnClickListener(v -> {
            speed = speed >= 2f ? 0.5f : speed + 0.5f;
            speedBtn.setText(speed + "x");
            try {
                MediaPlayer mp = getPlayer();
                if (mp != null) mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(speed));
            } catch (Exception ignored) { }
        });
        row.addView(speedBtn, ui.weight(0.8f));
        row.addView(new android.view.View(this), new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        Button full = ui.ghostButton(this, "Fullscreen");
        full.setOnClickListener(v -> {
            landscape = !landscape;
            setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        });
        row.addView(full, ui.weight(1.1f));
        controls.addView(row);
        root.addView(controls);
        setContentView(root);

        if (uriStr != null) {
            video.setVideoURI(Uri.parse(uriStr));
            video.setOnPreparedListener(mp -> {
                preparedPlayer = mp;
                video.start();
            });
            video.setOnErrorListener((mp, what, extra) -> {
                titleView.setText("This video cannot be played here.");
                return true;
            });
        }
        handler.post(tick);
    }

    private MediaPlayer getPlayer() {
        return preparedPlayer;
    }

    @Override protected void onPause() {
        super.onPause();
        if (video != null && video.isPlaying()) video.pause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(tick);
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }
}
