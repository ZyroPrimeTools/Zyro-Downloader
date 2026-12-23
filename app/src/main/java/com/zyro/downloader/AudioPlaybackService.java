package com.zyro.downloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.IBinder;

/** Background audio playback with a media notification. */
public class AudioPlaybackService extends Service {
    public static final String ACTION_PLAY = "com.zyro.downloader.AUDIO_PLAY";
    public static final String ACTION_TOGGLE = "com.zyro.downloader.AUDIO_TOGGLE";
    public static final String ACTION_STOP = "com.zyro.downloader.AUDIO_STOP";
    private static final String CHANNEL = "zyro_audio";
    private static final int FG_ID = 3001;

    public static MediaPlayer player;
    public static String title = "";
    public static String uriString = "";

    public static void play(Context ctx, Uri uri, String name) {
        Intent i = new Intent(ctx, AudioPlaybackService.class);
        i.setAction(ACTION_PLAY);
        i.setData(uri);
        i.putExtra("title", name);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ctx.startForegroundService(i);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopPlayer();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            if (player != null) {
                if (player.isPlaying()) player.pause();
                else player.start();
            }
            startForeground(FG_ID, buildNotification());
            return START_STICKY;
        }
        if (ACTION_PLAY.equals(action) && intent.getData() != null) {
            stopPlayer();
            title = intent.getStringExtra("title");
            if (title == null) title = "Audio";
            uriString = intent.getData().toString();
            try {
                player = new MediaPlayer();
                player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
                player.setDataSource(this, intent.getData());
                player.setOnPreparedListener(mp -> {
                    mp.start();
                    startForeground(FG_ID, buildNotification());
                });
                player.setOnCompletionListener(mp -> startForeground(FG_ID, buildNotification()));
                player.prepareAsync();
            } catch (Exception e) {
                stopPlayer();
                stopSelf();
                return START_NOT_STICKY;
            }
            startForeground(FG_ID, buildNotification());
        }
        return START_STICKY;
    }

    private void stopPlayer() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL, "Audio player", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, AudioPlayerActivity.class);
        open.putExtra("uri", uriString);
        open.putExtra("title", title);
        PendingIntent openPi = PendingIntent.getActivity(this, 31, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent toggle = new Intent(this, AudioPlaybackService.class);
        toggle.setAction(ACTION_TOGGLE);
        PendingIntent togglePi = PendingIntent.getService(this, 32, toggle,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, AudioPlaybackService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 33, stop,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        boolean playing = player != null && player.isPlaying();
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_zyro)
            .setContentTitle(title)
            .setContentText(playing ? "Playing" : "Paused")
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, playing ? "Pause" : "Play", togglePi).build())
            .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
            .build();
    }

    @Override public void onDestroy() {
        stopPlayer();
        super.onDestroy();
    }
}
