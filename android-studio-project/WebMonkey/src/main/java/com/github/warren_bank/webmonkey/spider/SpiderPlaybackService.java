package com.github.warren_bank.webmonkey.spider;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.view.SurfaceHolder;

import java.util.HashMap;
import java.util.Map;

/**
 * SpiderPlaybackService：第 6 期后台播放服务（前台 Service）。
 *
 * 播放页点“后台播放”后，Activity 把自己的 MediaPlayer 释放掉，
 * 再把同一条播放地址 + 请求头 + 当前进度交给这里；Service 自己建一个
 * MediaPlayer 继续播（同一时间只存在这一个播放器，不会双声）。
 * 常驻通知带 播放/暂停/停止 三个动作；用户从通知点停止，或回 Activity
 * 点“停止后台”，才释放。Activity 退出/按 Home 后 Service 继续播声音。
 * Activity 回来时重新 bind，把 Surface 交给它就能接着看画面。
 *
 * 注意：Service 里的 MediaPlayer 只在 play() 里建、在 stopPlayback()/onDestroy()
 * 里释放；Surface attach/detach 走 setDisplay()/clearDisplay()，画面没了只停画面不停声音。
 */
public class SpiderPlaybackService extends Service {

    public static final String ACTION_TOGGLE = "com.github.warren_bank.webmonkey.spider.TOGGLE";
    public static final String ACTION_STOP = "com.github.warren_bank.webmonkey.spider.STOP";

    private static final int NOTIF_ID = 1001;
    private static final String CHANNEL_ID = "spider_playback";

    private final IBinder binder = new LocalBinder();

    private MediaPlayer player;
    private boolean prepared = false;
    private boolean failed = false;
    private boolean surfaceAttached = false;
    private String playUrl = "";
    private String title = "";
    private float speed = 1.0f;

    public class LocalBinder extends Binder {
        public SpiderPlaybackService getService() {
            return SpiderPlaybackService.this;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Activity 走了播放继续；回来重新 bind 时走 onRebind
        return true;
    }

    @Override
    public void onRebind(Intent intent) {
        super.onRebind(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_TOGGLE.equals(action)) {
                togglePlay();
            } else if (ACTION_STOP.equals(action)) {
                stopPlayback();
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    /** 开始播一条地址（会先释放旧播放器，保证同时只有一个 MediaPlayer）。 */
    public synchronized void play(String url, Map<String, String> headers,
            int startPosition, String titleText, String epName) {
        try {
            releasePlayerLocked();
            prepared = false;
            failed = false;
            playUrl = url == null ? "" : url;
            title = titleText == null ? "" : titleText;
            if (epName != null && epName.length() > 0) title = title + " · " + epName;
            // 第 6 期 fix1：先起前台（通知先显示“正在准备…”），再建播放器——
            // 以前是 prepareAsync 之后才 startForeground，准备慢了系统可能先杀 Service。
            startForeground(NOTIF_ID, buildNotification());
            SpiderLog.log("native bgplayer startForeground url=" + playUrl);
            player = new MediaPlayer();
            AudioAttributes attr = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            player.setAudioAttributes(attr);
            if (headers == null) headers = new HashMap<String, String>();
            player.setDataSource(this, Uri.parse(playUrl), headers);
            final int pos = startPosition;
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    prepared = true;
                    failed = false;
                    // 第 6 期 fix2：先 start 再决定要不要 seek——央视这条 HLS 表现得像
                    // 直播/不可 seek 的流，准备好后立刻 seek 会报 -38（非法操作），
                    // 交接直接失败。先播起来，再看时长：只有拿到正时长、且断点在
                    // 时长里面时才 seek；否则跳过 seek，从直播沿接着播。
                    String seek = "skipped";
                    int dur = 0;
                    try {
                        mp.start();
                    } catch (Throwable ignored) {
                    }
                    try {
                        dur = mp.getDuration();
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (pos > 0 && dur > 0 && pos < dur) {
                            mp.seekTo(pos);
                            seek = "done";
                        }
                        if (speed != 1.0f) applySpeedLocked();
                    } catch (Throwable ignored) {
                    }
                    updateNotification();
                    SpiderLog.log("native bgplayer prepared dur=" + dur + " seek=" + seek
                            + " url=" + playUrl);
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    updateNotification();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    int dur = 0;
                    try {
                        dur = mp.getDuration();
                    } catch (Throwable ignored) {
                    }
                    SpiderLog.log("native bgplayer error what=" + what + " extra=" + extra
                            + " dur=" + dur);
                    prepared = false;
                    failed = true;
                    updateNotification();
                    return true;
                }
            });
            player.prepareAsync();
            SpiderLog.log("native bgplayer play start url=" + playUrl + " pos=" + pos);
        } catch (Throwable e) {
            failed = true;
            SpiderLog.log("native bgplayer play fail: " + e);
        }
    }

    /** 交接轮询用：Service 这边 prepare 失败了没有（Activity 看到就放弃交接、本地继续播）。 */
    public synchronized boolean hasFailed() {
        return failed;
    }

    /** Activity 回来时把 Surface 交过来，接着看画面；画面没了就 detach，只停画面不停声音。 */
    public synchronized void attachSurface(SurfaceHolder holder) {
        surfaceAttached = true;
        if (player != null && holder != null) {
            try {
                player.setDisplay(holder);
            } catch (Throwable ignored) {
            }
        }
    }

    public synchronized void detachSurface() {
        surfaceAttached = false;
        if (player != null) {
            try {
                player.setDisplay(null);
            } catch (Throwable ignored) {
            }
        }
    }

    public synchronized boolean isPlaying() {
        try {
            return player != null && prepared && player.isPlaying();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public synchronized boolean isPrepared() {
        return prepared;
    }

    public synchronized int getDuration() {
        try {
            return player != null && prepared ? player.getDuration() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public synchronized int getCurrentPosition() {
        try {
            return player != null && prepared ? player.getCurrentPosition() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public synchronized void togglePlay() {
        if (player == null || !prepared) return;
        try {
            if (player.isPlaying()) {
                player.pause();
            } else {
                player.start();
            }
        } catch (Throwable ignored) {
        }
        updateNotification();
    }

    public synchronized void seekTo(int ms) {
        if (player == null || !prepared) return;
        try {
            player.seekTo(ms);
        } catch (Throwable ignored) {
        }
    }

    /** 倍速：API 23+ 才调，低版本直接记下来不生效（Activity 层会先提示不支持）。 */
    public synchronized void setSpeed(float rate) {
        speed = rate;
        applySpeedLocked();
    }

    private void applySpeedLocked() {
        if (player == null || !prepared) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                PlaybackParams params = new PlaybackParams();
                params.setSpeed(speed);
                player.setPlaybackParams(params);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 停止并释放；通知也撤掉。 */
    public synchronized void stopPlayback() {
        releasePlayerLocked();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        SpiderLog.log("native bgplayer stopped");
    }

    private void releasePlayerLocked() {
        if (player == null) return;
        try {
            player.stop();
        } catch (Throwable ignored) {
        }
        try {
            player.release();
        } catch (Throwable ignored) {
        }
        player = null;
        prepared = false;
        failed = false;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        releasePlayerLocked();
    }

    // ---------------------------------------------------------------------------------------------
    // 常驻通知：标题 + 播放/暂停/停止
    // ---------------------------------------------------------------------------------------------

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification() {
        ensureChannel();
        boolean playing = isPlaying();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(title.length() > 0 ? title : "影视后台播放");
        b.setContentText(failed ? "播放失败" : (!prepared ? "正在准备…" : (playing ? "正在播放" : "已暂停")));
        b.setSmallIcon(android.R.drawable.ic_media_play);
        b.setOngoing(true);
        b.addAction(new Notification.Action.Builder(null,
                playing ? "暂停" : "播放", pendingAction(ACTION_TOGGLE, 1)).build());
        b.addAction(new Notification.Action.Builder(null,
                "停止", pendingAction(ACTION_STOP, 2)).build());
        return b.build();
    }

    private PendingIntent pendingAction(String action, int requestCode) {
        Intent in = new Intent(this, SpiderPlaybackService.class);
        in.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, requestCode, in, flags);
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "影视后台播放", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("蜘蛛播放器后台播放控制");
            nm.createNotificationChannel(ch);
        }
    }
}
