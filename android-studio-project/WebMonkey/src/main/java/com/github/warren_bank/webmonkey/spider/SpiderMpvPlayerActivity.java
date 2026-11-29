package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.os.Bundle;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import dev.jdtech.mpv.MPVLib;

/**
 * SpiderMpvPlayerActivity：第 7 期，mpv（libmpv）最小播放页。
 *
 * 背景：内置 MediaPlayer 播不了 DASH、FLV、VP9/AV1 2160P，Go 中继的慢速
 * MP4 也会卡住（Accept-Ranges: none）；media3/ExoPlayer 那条线被拦下
 * 了不做。mpv 是另一条路：预编译 AAR 在 Maven Central
 * （io.github.midasvo:libmpv:1.4.0，mpv 0.42.0 + FFmpeg 9.1），
 * API 是 Kotlin dev.jdtech.mpv.MPVLib（@JvmStatic create，Java 直调），
 * 不依赖 AndroidX，不用加 Kotlin 插件。
 *
 * 做法：全屏 SurfaceView，MPVLib 顺序 create → setOptionString
 * （vo=gpu、gpu-context=android、hwdec=mediacodec、ao=audiotrack）
 * → init → attachSurface（surface 就绪时）→ command loadfile。
 * 点画面切换播放/暂停；返回键销毁 MPV 实例、关闭本页。
 * 布局直接用代码建，不加 layout xml。
 *
 * 最小验证版：只有播放/暂停，没有倍速、选集、后台播放；需要 header 的
 * 源（央视 HLS）header 怎么传这一轮不做，先验证无 header 的链接。
 */
public class SpiderMpvPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private MPVLib mpv;
    private MPVLib.EventObserver observer;
    private String playUrl;
    private boolean surfaceReady = false;
    private boolean mpvReady = false;
    private boolean fileLoaded = false;
    private boolean paused = false;
    private boolean pausedByLifecycle = false;
    private boolean destroyed = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        playUrl = getIntent() == null ? "" : getIntent().getStringExtra("playUrl");
        if (playUrl == null) playUrl = "";
        String logUrl = playUrl.length() > 120 ? playUrl.substring(0, 120) : playUrl;
        SpiderLog.log("native mpvplayer open url=" + logUrl);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        surfaceView = new SurfaceView(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        // 点画面切换播放/暂停。
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
            }
        });

        holder = surfaceView.getHolder();
        holder.addCallback(this);

        initMpv();
    }

    /** 建 MPV 实例：create → 设 option → init。surface 就绪后才开播。 */
    private void initMpv() {
        try {
            mpv = MPVLib.create(this);
            if (mpv == null) {
                SpiderLog.log("native mpvplayer fail create returned null");
                Toast.makeText(this, "MPV 启动失败", Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            mpv.setOptionString("vo", "gpu");
            mpv.setOptionString("gpu-context", "android");
            mpv.setOptionString("hwdec", "mediacodec");
            mpv.setOptionString("ao", "audiotrack");
            observer = new MPVLib.EventObserver() {
                @Override
                public void event(int eventId) {
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) {
                        fileLoaded = true;
                        SpiderLog.log("native mpvplayer started");
                    }
                }

                @Override
                public void eventEndFile(int reason, int error) {
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                        SpiderLog.log("native mpvplayer fail end file error=" + error);
                        final String msg = "MPV 播放出错（" + error + "）";
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(SpiderMpvPlayerActivity.this, msg, Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }

                @Override
                public void eventProperty(String property) {
                }

                @Override
                public void eventProperty(String property, long value) {
                }

                @Override
                public void eventProperty(String property, double value) {
                }

                @Override
                public void eventProperty(String property, boolean value) {
                }

                @Override
                public void eventProperty(String property, String value) {
                }
            };
            mpv.addObserver(observer);
            mpv.init();
            mpvReady = true;
            maybeStart();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail " + e);
            Toast.makeText(this, "MPV 启动失败", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    /** mpv 和 surface 都就绪才真正开播（两个条件谁后到谁触发）。 */
    private void maybeStart() {
        if (!mpvReady || !surfaceReady || mpv == null) return;
        if (playUrl == null || playUrl.length() == 0) {
            SpiderLog.log("native mpvplayer fail empty url");
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        try {
            mpv.command(new String[]{"loadfile", playUrl});
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail loadfile " + e);
            Toast.makeText(this, "MPV 启动失败", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    /** 点画面切换播放/暂停。 */
    private void togglePause() {
        if (mpv == null || !fileLoaded) return;
        try {
            paused = !paused;
            mpv.setPropertyBoolean("pause", paused);
            Toast.makeText(this, paused ? "已暂停" : "继续播放", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail togglePause " + e);
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        try {
            if (mpv != null) mpv.attachSurface(holder.getSurface());
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail attachSurface " + e);
        }
        maybeStart();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        try {
            if (mpv != null) mpv.detachSurface();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mpv != null && fileLoaded && !paused) {
            try {
                mpv.setPropertyBoolean("pause", true);
                pausedByLifecycle = true;
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mpv != null && pausedByLifecycle) {
            try {
                mpv.setPropertyBoolean("pause", false);
                pausedByLifecycle = false;
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onBackPressed() {
        destroyMpv();
        super.onBackPressed();
    }

    /** 销毁 MPV 实例（只能在主线程调，不能在观察者回调里调）。 */
    private void destroyMpv() {
        if (destroyed) return;
        destroyed = true;
        if (mpv != null) {
            try {
                if (observer != null) mpv.removeObserver(observer);
            } catch (Throwable ignored) {
            }
            try {
                mpv.detachSurface();
            } catch (Throwable ignored) {
            }
            try {
                mpv.destroy();
            } catch (Throwable ignored) {
            }
            mpv = null;
        }
    }

    @Override
    protected void onDestroy() {
        destroyMpv();
        super.onDestroy();
    }
}
