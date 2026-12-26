package ai.qiaomu.sip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Foreground MediaSession playback service keeping podcast and local audio alive across screen lock
 * and tab navigation, while logging listening duration heartbeats into `sip-core` learning stats.
 */
public final class SipPlaybackService extends Service {
    public static final String ACTION_PLAY = "ai.qiaomu.sip.action.PLAY";
    public static final String ACTION_TOGGLE = "ai.qiaomu.sip.action.TOGGLE";
    public static final String ACTION_STOP = "ai.qiaomu.sip.action.STOP";
    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_FEED = "feed";

    private static final String CHANNEL_ID = "sip_playback_channel";
    private static final int NOTIFICATION_ID = 1001;

    private static volatile String currentTitle = "";
    private static volatile String currentUri = "";
    private static volatile boolean isPlayingNow = false;

    private MediaPlayer player;
    private MediaSession mediaSession;
    private String activeFeed = "";
    private final Handler heartbeatHandler = new Handler(Looper.getMainLooper());
    private final Runnable heartbeatTick = new Runnable() {
        @Override
        public void run() {
            if (player != null && isPlayingNow) {
                SipCoreBridge.recordHeartbeat(
                        "media",
                        currentUri.isEmpty() ? "audio:local" : currentUri,
                        activeFeed,
                        activeFeed.isEmpty() ? "播客与音频" : activeFeed,
                        currentTitle,
                        15.0,
                        System.currentTimeMillis());
                heartbeatHandler.postDelayed(this, 15_000L);
            }
        }
    };

    public static String getCurrentTitle() {
        return currentTitle;
    }

    public static boolean isPlaying() {
        return isPlayingNow;
    }

    public static void startPlay(Context context, Uri uri, String title, String feed) {
        Intent intent = new Intent(context, SipPlaybackService.class);
        intent.setAction(ACTION_PLAY);
        intent.putExtra(EXTRA_URI, uri.toString());
        intent.putExtra(EXTRA_TITLE, title == null ? "音频播放" : title);
        intent.putExtra(EXTRA_FEED, feed == null ? "" : feed);
        context.startForegroundService(intent);
    }

    public static void toggle(Context context) {
        Intent intent = new Intent(context, SipPlaybackService.class);
        intent.setAction(ACTION_TOGGLE);
        context.startService(intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, SipPlaybackService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        mediaSession = new MediaSession(this, "SipMediaSession");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resumePlayback(); }
            @Override public void onPause() { pausePlayback(); }
            @Override public void onStop() { stopPlaybackAndService(); }
        });
        mediaSession.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            stopPlaybackAndService();
            return START_NOT_STICKY;
        }
        switch (intent.getAction()) {
            case ACTION_PLAY:
                String rawUri = intent.getStringExtra(EXTRA_URI);
                String title = intent.getStringExtra(EXTRA_TITLE);
                activeFeed = intent.getStringExtra(EXTRA_FEED);
                if (activeFeed == null) activeFeed = "";
                if (rawUri != null && !rawUri.isEmpty()) {
                    playUri(Uri.parse(rawUri), title == null ? rawUri : title);
                }
                break;
            case ACTION_TOGGLE:
                if (isPlayingNow) pausePlayback();
                else resumePlayback();
                break;
            case ACTION_STOP:
                stopPlaybackAndService();
                break;
        }
        return START_NOT_STICKY;
    }

    private void playUri(Uri uri, String title) {
        releasePlayer();
        currentUri = uri.toString();
        currentTitle = title;
        isPlayingNow = false;
        promoteForeground("正在缓冲：" + title);
        try {
            player = new MediaPlayer();
            player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            player.setDataSource(getApplicationContext(), uri);
            player.setOnPreparedListener(mp -> {
                mp.start();
                isPlayingNow = true;
                updateSessionState(PlaybackState.STATE_PLAYING);
                promoteForeground("正在播放：" + currentTitle);
                heartbeatHandler.removeCallbacks(heartbeatTick);
                heartbeatHandler.postDelayed(heartbeatTick, 15_000L);
            });
            player.setOnCompletionListener(mp -> {
                isPlayingNow = false;
                heartbeatHandler.removeCallbacks(heartbeatTick);
                updateSessionState(PlaybackState.STATE_STOPPED);
                promoteForeground("播放完毕：" + currentTitle);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                isPlayingNow = false;
                heartbeatHandler.removeCallbacks(heartbeatTick);
                stopPlaybackAndService();
                return true;
            });
            player.prepareAsync();
        } catch (Exception ignored) {
            stopPlaybackAndService();
        }
    }

    private void pausePlayback() {
        if (player != null && player.isPlaying()) {
            player.pause();
            isPlayingNow = false;
            heartbeatHandler.removeCallbacks(heartbeatTick);
            updateSessionState(PlaybackState.STATE_PAUSED);
            promoteForeground("已暂停：" + currentTitle);
        }
    }

    private void resumePlayback() {
        if (player != null && !player.isPlaying()) {
            player.start();
            isPlayingNow = true;
            updateSessionState(PlaybackState.STATE_PLAYING);
            promoteForeground("正在播放：" + currentTitle);
            heartbeatHandler.removeCallbacks(heartbeatTick);
            heartbeatHandler.postDelayed(heartbeatTick, 15_000L);
        }
    }

    private void stopPlaybackAndService() {
        heartbeatHandler.removeCallbacks(heartbeatTick);
        releasePlayer();
        isPlayingNow = false;
        currentTitle = "";
        currentUri = "";
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releasePlayer() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    private void updateSessionState(int state) {
        if (mediaSession == null) return;
        long pos = player != null ? player.getCurrentPosition() : 0L;
        PlaybackState ps = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                .setState(state, pos, 1.0f)
                .build();
        mediaSession.setPlaybackState(ps);
    }

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "细品后台音频播放", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
    }

    private void promoteForeground(String statusText) {
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(
                this, 0, openApp, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent toggleIntent = new Intent(this, SipPlaybackService.class).setAction(ACTION_TOGGLE);
        PendingIntent togglePi = PendingIntent.getService(
                this, 1, toggleIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stopIntent = new Intent(this, SipPlaybackService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 2, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("细品 · 后台收听")
                .setContentText(statusText)
                .setContentIntent(contentPi)
                .setOngoing(isPlayingNow)
                .addAction(new Notification.Action.Builder(
                        null, isPlayingNow ? "暂停" : "继续", togglePi).build())
                .addAction(new Notification.Action.Builder(
                        null, "停止", stopPi).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(mediaSession.getSessionToken()))
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    @Override
    public void onDestroy() {
        heartbeatHandler.removeCallbacks(heartbeatTick);
        releasePlayer();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
