package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.Map;

/**
 * SpiderPlayerActivity：第 5 期原生播放页（替代 WebView 版 index.html 的 #/play）。
 *
 * 关键修复：网页版 <video> 发不出 playerContent 里带的自定义请求头
 * （User-Agent / Referer），央视 HLS 拿不到数据所以播不了。
 * 这里用 android.media.MediaPlayer + SurfaceView，
 * setDataSource(Context, Uri, headers) 把 header 原样带上，站内就能直接播。
 *
 * parse=1 的地址要先解析才能播，不是直链——不硬播，只显示提示 + 外部播放器按钮。
 * 旋转不重建（manifest 里配了 configChanges），Surface 重建后重新挂 display 接着播。
 */
public class SpiderPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private String siteKey;
    private String flag;
    private String epUrl;
    private String title;
    private String epName;

    private MediaPlayer player;
    private boolean surfaceReady = false;
    private boolean prepared = false;
    private boolean wasPlaying = false;
    private String playUrl = "";
    private int videoW = 0;
    private int videoH = 0;
    private int adjustRetries = 0;

    private FrameLayout videoBox;
    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private ProgressBar progress;
    private LinearLayout errorBox;
    private TextView tvError;
    private Button btnExtBig;
    private Button btnBackErr;
    private TextView tvTitle;
    private TextView tvSub;
    private TextView tvNotice;
    private Button btnPlay;
    private SeekBar seekBar;
    private TextView tvTime;
    private Button btnExt;
    private Button btnBack;

    private Handler handler = new Handler();
    private Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);

        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);

        Intent in = getIntent();
        siteKey = in.getStringExtra("siteKey");
        flag = in.getStringExtra("flag");
        epUrl = in.getStringExtra("epUrl");
        title = in.getStringExtra("title");
        epName = in.getStringExtra("epName");
        if (siteKey == null) siteKey = "";
        if (flag == null) flag = "";
        if (epUrl == null) epUrl = "";
        if (title == null) title = "";
        if (epName == null) epName = "";
        SpiderLog.log("native player onCreate flag=" + flag + " title=" + title + " ep=" + epName);

        setContentView(R.layout.activity_spider_player);

        videoBox = (FrameLayout) findViewById(R.id.video_box);
        surfaceView = (SurfaceView) findViewById(R.id.surface);
        holder = surfaceView.getHolder();
        holder.addCallback(this);
        progress = (ProgressBar) findViewById(R.id.progress);
        errorBox = (LinearLayout) findViewById(R.id.error_box);
        tvError = (TextView) findViewById(R.id.tv_error);
        btnExtBig = (Button) findViewById(R.id.btn_ext_big);
        btnBackErr = (Button) findViewById(R.id.btn_back_err);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        tvSub = (TextView) findViewById(R.id.tv_sub);
        tvNotice = (TextView) findViewById(R.id.tv_notice);
        btnPlay = (Button) findViewById(R.id.btn_play);
        seekBar = (SeekBar) findViewById(R.id.seek);
        tvTime = (TextView) findViewById(R.id.tv_time);
        btnExt = (Button) findViewById(R.id.btn_ext);
        btnBack = (Button) findViewById(R.id.btn_back);

        tvTitle.setText(title + (epName.length() > 0 ? " · " + epName : ""));
        tvSub.setText("来源：" + flag);

        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && prepared && player != null) {
                    tvTime.setText(fmt(progress) + " / " + fmt(player.getDuration()));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (prepared && player != null) {
                    player.seekTo(seekBar.getProgress());
                }
            }
        });
        btnExt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExternal(playUrl);
            }
        });
        btnExtBig.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExternal(playUrl);
            }
        });
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnBackErr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        loadPlayUrl();
    }

    // ---------------------------------------------------------------------------------------------
    // 取播放地址（后台线程调 spider）
    // ---------------------------------------------------------------------------------------------

    private void loadPlayUrl() {
        progress.setVisibility(View.VISIBLE);
        errorBox.setVisibility(View.GONE);
        SpiderLog.log("native player loadPlayUrl start flag=" + flag);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderPlayerActivity.this);
                    if (api == null) {
                        postError("SiteApi 拿不到", "");
                        return;
                    }
                    String json = api.playerContent(siteKey, flag, epUrl, "[]");
                    final String err = api.getLastError();
                    final SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
                    SpiderLog.log("native player playerContent done hasUrl=" + (info.url.length() > 0)
                            + " parse=" + info.parse + " err=" + err);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (info.url.length() == 0) {
                                postError("没有拿到播放地址" + (err.length() > 0 ? "\n" + err : ""), "");
                                return;
                            }
                            playUrl = info.url;
                            tvSub.setText("来源：" + flag + "　·　"
                                    + (info.parse == 1 ? "需解析后播放" : "直链播放"));
                            if (info.parse == 1) {
                                // 解析地址不是直链，站内播不了，只给外部播放器
                                progress.setVisibility(View.GONE);
                                tvNotice.setVisibility(View.VISIBLE);
                                tvNotice.setText("这个地址需要经过解析才能播放，站内播放器播不了，"
                                        + "点下面的“外部播放器打开”，用系统播放器或浏览器打开解析链接。");
                                btnPlay.setEnabled(false);
                                seekBar.setEnabled(false);
                                return;
                            }
                            startPlayer(info.url, info.headers);
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native player loadPlayUrl fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            postError("取播放地址失败：" + e.getMessage(), "");
                        }
                    });
                }
            }
        }).start();
    }

    private void postError(String msg, String detail) {
        progress.setVisibility(View.GONE);
        tvError.setText(msg + (detail.length() > 0 ? "\n" + detail : ""));
        errorBox.setVisibility(View.VISIBLE);
        btnExtBig.setVisibility(playUrl.length() > 0 ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------------------------------------
    // MediaPlayer
    // ---------------------------------------------------------------------------------------------

    /** 建播放器、带 header、异步准备。setDataSource + prepareAsync 本身不连网阻塞，放主线程没事。 */
    private void startPlayer(String url, Map<String, String> headers) {
        try {
            releasePlayer();
            player = new MediaPlayer();
            AudioAttributes attr = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            player.setAudioAttributes(attr);
            if (headers == null) headers = new HashMap<String, String>();
            player.setDataSource(this, Uri.parse(url), headers);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    prepared = true;
                    progress.setVisibility(View.GONE);
                    videoW = mp.getVideoWidth();
                    videoH = mp.getVideoHeight();
                    adjustSurfaceSize();
                    startPlaybackIfReady();
                    SpiderLog.log("native player prepared video=" + videoW + "x" + videoH);
                }
            });
            player.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
                    videoW = width;
                    videoH = height;
                    adjustSurfaceSize();
                }
            });
            player.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override
                public boolean onInfo(MediaPlayer mp, int what, int extra) {
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                        progress.setVisibility(View.VISIBLE);
                    } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                            || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        progress.setVisibility(View.GONE);
                    }
                    return false;
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    SpiderLog.log("native player error what=" + what + " extra=" + extra);
                    prepared = false;
                    handler.removeCallbacks(progressUpdater);
                    postError("播放失败（" + what + "/" + extra + "），试试外部播放器", "");
                    return true;
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    handler.removeCallbacks(progressUpdater);
                    btnPlay.setText("重播");
                    tvTime.setText(fmt(mp.getDuration()) + " / " + fmt(mp.getDuration()));
                }
            });
            if (surfaceReady) player.setDisplay(holder);
            player.prepareAsync();
            SpiderLog.log("native player prepareAsync url=" + url);
        } catch (Throwable e) {
            SpiderLog.log("native player startPlayer fail: " + e);
            postError("播放器启动失败：" + e.getMessage(), "");
        }
    }

    /** 准备好了 + 画面 ready 才真正开播（两个条件谁后到谁触发）。 */
    private void startPlaybackIfReady() {
        if (prepared && surfaceReady && player != null) {
            try {
                player.start();
                btnPlay.setText("暂停");
                handler.removeCallbacks(progressUpdater);
                handler.post(progressUpdater);
            } catch (Throwable e) {
                SpiderLog.log("native player start fail: " + e);
            }
        }
    }

    private void togglePlay() {
        if (!prepared || player == null) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                btnPlay.setText("播放");
            } else {
                player.start();
                btnPlay.setText("暂停");
                handler.removeCallbacks(progressUpdater);
                handler.post(progressUpdater);
            }
        } catch (Throwable e) {
            SpiderLog.log("native player toggle fail: " + e);
        }
    }

    private void updateProgress() {
        if (!prepared || player == null) return;
        try {
            int dur = player.getDuration();
            int pos = player.getCurrentPosition();
            if (dur > 0) {
                seekBar.setEnabled(true);
                seekBar.setMax(dur);
                seekBar.setProgress(pos);
                tvTime.setText(fmt(pos) + " / " + fmt(dur));
            } else {
                // 直播流没有总时长，不让拖
                seekBar.setEnabled(false);
                tvTime.setText(fmt(pos) + " / 直播");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按视频比例把 SurfaceView 缩放到画面区里居中，不拉伸变形。 */
    private void adjustSurfaceSize() {
        if (videoW <= 0 || videoH <= 0 || videoBox == null || surfaceView == null) return;
        int bw = videoBox.getWidth();
        int bh = videoBox.getHeight();
        if (bw <= 0 || bh <= 0) {
            if (adjustRetries < 5) {
                adjustRetries++;
                videoBox.post(new Runnable() {
                    @Override
                    public void run() {
                        adjustSurfaceSize();
                    }
                });
            }
            return;
        }
        adjustRetries = 0;
        float scale = Math.min((float) bw / videoW, (float) bh / videoH);
        int sw = Math.round(videoW * scale);
        int sh = Math.round(videoH * scale);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sw, sh, Gravity.CENTER);
        surfaceView.setLayoutParams(lp);
    }

    private void openExternal(String url) {
        if (url == null || url.length() == 0) {
            Toast.makeText(this, "没有可打开的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Surface + 生命周期
    // ---------------------------------------------------------------------------------------------

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (player != null) player.setDisplay(holder);
        startPlaybackIfReady();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(progressUpdater);
        if (player != null && prepared) {
            try {
                if (player.isPlaying()) {
                    player.pause();
                    wasPlaying = true;
                    btnPlay.setText("播放");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wasPlaying) {
            wasPlaying = false;
            startPlaybackIfReady();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(progressUpdater);
        releasePlayer();
    }

    private void releasePlayer() {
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
    }

    private String fmt(int ms) {
        if (ms < 0) ms = 0;
        int s = ms / 1000;
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int sec = s % 60;
        if (h > 0) {
            return String.format("%d:%02d:%02d", h, m, sec);
        }
        return String.format("%02d:%02d", m, sec);
    }
}
