package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SpiderPlayerActivity：第 6 期原生播放页（SurfaceView + MediaPlayer + 功能按钮）。
 *
 * 关键修复（第 5 期已有）：网页版 <video> 发不出 playerContent 里带的自定义请求头
 * （User-Agent / Referer），央视 HLS 拿不到数据所以播不了。
 * 这里用 android.media.MediaPlayer + SurfaceView，
 * setDataSource(Context, Uri, headers) 把 header 原样带上，站内就能直接播。
 *
 * 第 6 期新增的控制条功能按钮：
 *   倍速（0.5/0.75/1/1.25/1.5/2 循环，API 23+ 才调，低版本提示不支持）/
 *   后台播放（交给 SpiderPlaybackService 前台 Service 继续播，同一时间只存在一个
 *   MediaPlayer；Activity 退出/按 Home 后声音继续，通知栏能暂停/停止）/
 *   小窗 PiP（API 26+ 才调，进画中画后隐藏控制条）/
 *   全屏切换（横竖屏切换）/ 下一集（同源下一集，没有就提示）/ 外部播放器（已有）。
 * parse=1 的地址要先解析才能播，不是直链——不硬播，只显示提示 + 外部播放器按钮。
 * 旋转不重建（manifest 里配了 configChanges），Surface 重建后重新挂 display 接着播。
 */
public class SpiderPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private static final float[] SPEEDS = new float[] { 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f };
    private static final String[] SPEED_LABELS = new String[] {
            "0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x" };

    private String siteKey;
    private String flag;
    private String epUrl;
    private String title;
    private String epName;
    private ArrayList<SpiderHelper.Episode> eps = new ArrayList<SpiderHelper.Episode>();
    private int epIndex = -1;

    private MediaPlayer player;
    private boolean surfaceReady = false;
    private boolean prepared = false;
    private boolean wasPlaying = false;
    private String playUrl = "";
    private Map<String, String> playHeaders = new HashMap<String, String>();
    private int parseFlag = 0;
    // fix53：本集的多线路（音质线路）只记日志 + 留接口：原生 MediaPlayer 没有
    // 换线路 UI，列表先记下来，切线路 UI 以后再接；MPV 那边已完整。
    private ArrayList<SpiderHelper.PlayLine> qualityLines = new ArrayList<SpiderHelper.PlayLine>();
    // 预取下一集：本集开始播后，在后台把下一集的播放地址先取好缓存起来，
    // 切到下一集时直接用缓存，秒播。只缓存直链（parse==0），需要解析
    // 的（parse==1）不缓存，走正常取地址流程。
    private int prefetchedEpIndex = -1;
    private SpiderHelper.PlayInfo prefetchedPlayInfo = null;
    // fix58：分集头部中继。relayActive = 正在播本地中继地址（不是源地址）；
    // relayBypass = 这集中继已失败过一次，别再绕回中继（防循环）；换集时清零。
    private boolean relayActive = false;
    private boolean relayBypass = false;
    private int videoW = 0;
    private int videoH = 0;
    private int adjustRetries = 0;
    private int speedIdx = 2;
    private int pendingSeek = -1;

    // 后台播放（Service 接管后，Activity 里不再持有自己的 MediaPlayer）
    private boolean bgActive = false;
    private boolean bound = false;
    private SpiderPlaybackService bgService;
    private int pendingBgPos = 0;
    // 后台交接进行中：第 6 期 fix1 改成无缝交接——先让 Service 准备好，
    // 再释放本地播放器；10 秒还没好或 Service 报错就放弃交接、本地继续播。
    private boolean bgHandover = false;
    private int bgHandoverTries = 0;

    // 控制条显/隐：overlay 叠在画面上，点画面切换（默认显示）。
    private boolean controlsVisible = true;

    private SpiderTheme theme;
    private FrameLayout videoBox;
    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private ProgressBar progress;
    private LinearLayout errorBox;
    private TextView tvError;
    private Button btnExtBig;
    private Button btnBackErr;
    private LinearLayout controlsBox;
    private TextView tvTitle;
    private TextView tvSub;
    private TextView tvNotice;
    private Button btnPlay;
    private SeekBar seekBar;
    private TextView tvTime;
    private Button btnSpeed;
    private Button btnBg;
    private Button btnPip;
    private Button btnFull;
    private Button btnEps;
    private Button btnNext;
    private Button btnStopBg;
    private Button btnWeb;
    private Button btnMpv;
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

    /** 后台交接轮询：每 300ms 查一次 Service 是否准备好；好了就释放本地播放器并切 UI，失败/超时就放弃交接、本地继续播。 */
    private Runnable bgHandoverChecker = new Runnable() {
        @Override
        public void run() {
            if (!bgHandover) return;
            if (bgService != null && bgService.hasFailed()) {
                bgHandover = false;
                SpiderLog.log("native player bg handover failed, keep local");
                Toast.makeText(SpiderPlayerActivity.this,
                        "后台播放交接失败，已留在前台继续播", Toast.LENGTH_LONG).show();
                cleanupBgServiceOnly();
                resumeLocalAfterFailedHandover();
                return;
            }
            if (bgService != null && bgService.isPrepared()) {
                bgHandover = false;
                releasePlayer();
                bgActive = true;
                if (surfaceReady) bgService.attachSurface(holder);
                btnStopBg.setVisibility(View.VISIBLE);
                btnBg.setText("后台播放中");
                btnPlay.setText(bgService.isPlaying() ? "暂停" : "播放");
                handler.removeCallbacks(progressUpdater);
                handler.post(progressUpdater);
                SpiderLog.log("native player bg handover done, local released");
                return;
            }
            bgHandoverTries++;
            if (bgHandoverTries >= 33) {
                bgHandover = false;
                SpiderLog.log("native player bg handover timeout, keep local");
                Toast.makeText(SpiderPlayerActivity.this,
                        "后台播放交接超时，已留在前台继续播", Toast.LENGTH_LONG).show();
                cleanupBgServiceOnly();
                resumeLocalAfterFailedHandover();
                return;
            }
            handler.postDelayed(this, 300);
        }
    };

    /** 准备超时（第 6 期 fix6 建、fix8 改成弹框）：prepareAsync 30 秒内既没 prepared 也没 error
     *（比如 127.0.0.1:8765 的 Go 服务没跑，2160P 等了 37 秒、音乐等了 21 秒
     * 都没反应），就记一行日志 + 弹一个对话框，不释放播放器——晚到的 prepared
     * 还能接着播。prepared / error 到达时取消，换集时重新计时。
     * fix8：原来只有 Toast，用户在播放页等 30 秒才看到一句提示、还没有出口。
     * 现在弹系统 AlertDialog（framework 的 android.app.AlertDialog，宿主是非
     * AndroidX 工程，不引入新的支持库）：
     * [外部播放器] 用当前 URL 调外部播放器打开，[知道了] 只关闭。Toast 不再弹，
     * 免得框和 Toast 一起吵两次。 */
    private Runnable prepareTimeout = new Runnable() {
        @Override
        public void run() {
            if (prepared) return;
            SpiderLog.log("native player prepare timeout url=" + playUrl);
            if (isFinishing()) return;
            try {
                String sk = siteKey == null ? "" : siteKey;
                String fl = flag == null ? "" : flag;
                String msg = "「" + sk + " · " + fl + "」30 秒没有反应，可能是 Go 中继太慢或服务没起来。换个清晰度再试，或者用外部播放器打开。";
                new AlertDialog.Builder(SpiderPlayerActivity.this)
                        .setTitle("播放超时")
                        .setMessage(msg)
                        .setPositiveButton("外部播放器", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                SpiderLog.log("native player prepare timeout dialog external");
                                openExternal(playUrl);
                            }
                        })
                        .setNegativeButton("知道了", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                SpiderLog.log("native player prepare timeout dialog dismissed");
                            }
                        })
                        .setCancelable(true)
                        .show();
            } catch (Throwable e) {
                SpiderLog.log("native player prepare timeout dialog fail: " + e);
            }
        }
    };

    /** 交接失败/超时后兜底：本地播放器还活着（prepared 且没在播）就接着播一次；
     * 本地也已经 error 掉了（prepared==false）就别碰它，报错框和外部播放器按钮
     * 已经在 onError 里处理了。 */
    private void resumeLocalAfterFailedHandover() {
        if (prepared && player != null) {
            try {
                if (!player.isPlaying()) {
                    player.start();
                    btnPlay.setText("暂停");
                    handler.removeCallbacks(progressUpdater);
                    handler.post(progressUpdater);
                    SpiderLog.log("native player local resume after failed handover");
                }
            } catch (Throwable e) {
                SpiderLog.log("native player local resume fail: " + e);
            }
        } else {
            SpiderLog.log("native player local not resumable after failed handover prepared=" + prepared);
        }
    }

    /** 只拆 Service、不动本地播放器（交接失败/超时时用）。 */
    private void cleanupBgServiceOnly() {
        handler.removeCallbacks(bgHandoverChecker);
        if (bound) {
            try {
                unbindService(bgConn);
            } catch (Throwable ignored) {
            }
            bound = false;
        }
        bgService = null;
        bgActive = false;
        try {
            stopService(new Intent(this, SpiderPlaybackService.class));
        } catch (Throwable ignored) {
        }
        btnStopBg.setVisibility(View.GONE);
        btnBg.setText("后台播放");
    }

    private ServiceConnection bgConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            bgService = ((SpiderPlaybackService.LocalBinder) service).getService();
            bound = true;
            // 只让 Service 开始准备，不立刻释放本地播放器——本地继续播，等
            // Service 准备好（轮询器看到）再交接，中间不断声。
            bgService.play(playUrl, playHeaders, pendingBgPos, title, epName);
            if (surfaceReady) bgService.attachSurface(holder);
            bgHandoverTries = 0;
            handler.removeCallbacks(bgHandoverChecker);
            handler.postDelayed(bgHandoverChecker, 300);
            SpiderLog.log("native player bg bound pos=" + pendingBgPos);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bgService = null;
            bound = false;
            bgActive = false;
            bgHandover = false;
            handler.removeCallbacks(bgHandoverChecker);
            btnStopBg.setVisibility(View.GONE);
            btnBg.setText("后台播放");
            SpiderLog.log("native player bg disconnected");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 第 11 期 fix7：小窗不显示 Activity 标题——manifest 的 label 已清空，
        // 这里运行时标题也清掉，防止按运行时标题显示的 ROM 仍有“影视”二字。
        setTitle("");
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);

        theme = SpiderTheme.load(this);

        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(theme.topBg);
            getWindow().setNavigationBarColor(theme.bg);
        }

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
        try {
            ArrayList<SpiderHelper.Episode> got =
                    (ArrayList<SpiderHelper.Episode>) in.getSerializableExtra("eps");
            if (got != null) eps = got;
        } catch (Throwable ignored) {
        }
        epIndex = in.getIntExtra("epIndex", -1);
        SpiderLog.log("native player onCreate flag=" + flag + " title=" + title
                + " ep=" + epName + " idx=" + epIndex + " eps=" + eps.size());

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
        controlsBox = (LinearLayout) findViewById(R.id.controls_box);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        tvSub = (TextView) findViewById(R.id.tv_sub);
        tvNotice = (TextView) findViewById(R.id.tv_notice);
        btnPlay = (Button) findViewById(R.id.btn_play);
        seekBar = (SeekBar) findViewById(R.id.seek);
        tvTime = (TextView) findViewById(R.id.tv_time);
        btnSpeed = (Button) findViewById(R.id.btn_speed);
        btnBg = (Button) findViewById(R.id.btn_bg);
        btnPip = (Button) findViewById(R.id.btn_pip);
        btnFull = (Button) findViewById(R.id.btn_full);
        btnEps = (Button) findViewById(R.id.btn_eps);
        btnNext = (Button) findViewById(R.id.btn_next);
        btnStopBg = (Button) findViewById(R.id.btn_stop_bg);
        btnExt = (Button) findViewById(R.id.btn_ext);
        btnWeb = (Button) findViewById(R.id.btn_web);
        btnMpv = (Button) findViewById(R.id.btn_mpv);
        btnBack = (Button) findViewById(R.id.btn_back);

        applyTheme();
        applyFullscreenFlags();
        updateTitleViews();

        // 点画面切换控制条显/隐（控制条是 overlay，叠在画面底部）。
        videoBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleControls();
            }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    int dur = currentDuration();
                    if (dur > 0) tvTime.setText(fmt(progress) + " / " + fmt(dur));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (bgActive && bgService != null) {
                    bgService.seekTo(seekBar.getProgress());
                } else if (prepared && player != null) {
                    player.seekTo(seekBar.getProgress());
                }
            }
        });
        btnSpeed.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleSpeed();
            }
        });
        btnBg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startBackground();
            }
        });
        btnPip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPip();
            }
        });
        btnFull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleFullscreen();
            }
        });
        btnEps.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEpisodes();
            }
        });
        btnNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playNext();
            }
        });
        btnStopBg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopBackground(true);
            }
        });
        btnExt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExternal(playUrl);
            }
        });
        // 第 6 期 fix10：网页播放退路。Go 中继吐 MP4 很慢又不支持断点续传
        // （Accept-Ranges: none），MediaPlayer 播着播着就没数据卡住了；
        // Chrome 内核的 WebView 缓冲大得多，同一个 localhost 链接播得动，
        // 而且 localhost 链接不需要自定义 header（Phase 3 那个“<video> 带不
        // 上 header”的限制在这里不成立）。点它就用当前 playUrl 另开一页播。
        btnWeb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWebPlayer(playUrl);
            }
        });
        // 第 7 期：MPV 播放。MediaPlayer 播不了 DASH/FLV/VP9-AV1，mpv 全能播；
        // 点它就用当前 playUrl 另开 MPV 页播（最小验证版，只有播放/暂停）。
        btnMpv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openMpvPlayer(playUrl);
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

    private void applyTheme() {
        // 控制条是 overlay：主题 topBg 加透明度（0xCC），半透明盖在画面底部。
        controlsBox.setBackground(SpiderTheme.rounded(this, withAlpha(theme.topBg, 0xCC), 0));
        tvTitle.setTextColor(theme.text);
        tvSub.setTextColor(theme.textSub);
        tvTime.setTextColor(theme.textSub);
        btnPlay.setBackground(SpiderTheme.btnNormal(this, theme));
        btnPlay.setTextColor(theme.text);
        btnSpeed.setBackground(SpiderTheme.btnNormal(this, theme));
        btnSpeed.setTextColor(theme.text);
        btnBg.setBackground(SpiderTheme.btnNormal(this, theme));
        btnBg.setTextColor(theme.text);
        btnPip.setBackground(SpiderTheme.btnNormal(this, theme));
        btnPip.setTextColor(theme.text);
        btnFull.setBackground(SpiderTheme.btnNormal(this, theme));
        btnFull.setTextColor(theme.text);
        btnEps.setBackground(SpiderTheme.btnNormal(this, theme));
        btnEps.setTextColor(theme.text);
        btnNext.setBackground(SpiderTheme.btnNormal(this, theme));
        btnNext.setTextColor(theme.text);
        btnStopBg.setBackground(SpiderTheme.btnPrimary(this, theme));
        btnStopBg.setTextColor(theme.accentText);
        btnExt.setBackground(SpiderTheme.btnPrimary(this, theme));
        btnExt.setTextColor(theme.accentText);
        btnWeb.setBackground(SpiderTheme.btnPrimary(this, theme));
        btnWeb.setTextColor(theme.accentText);
        btnMpv.setBackground(SpiderTheme.btnPrimary(this, theme));
        btnMpv.setTextColor(theme.accentText);
        btnBack.setBackground(SpiderTheme.btnNormal(this, theme));
        btnBack.setTextColor(theme.text);
        btnExtBig.setBackground(SpiderTheme.btnPrimary(this, theme));
        btnExtBig.setTextColor(theme.accentText);
        btnBackErr.setBackground(SpiderTheme.btnNormal(this, theme));
        btnBackErr.setTextColor(theme.text);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            seekBar.setProgressTintList(ColorStateList.valueOf(theme.accent));
            seekBar.setThumbTintList(ColorStateList.valueOf(theme.accent));
        }
        // 控制条底部留出导航栏高度，全屏时也不被导航栏遮住
        int navH = navBarHeight();
        controlsBox.setPadding(dp(14), dp(14), dp(14), dp(14) + navH);
    }

    private int navBarHeight() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (id > 0) return getResources().getDimensionPixelSize(id);
        return 0;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** 给颜色换一个 alpha（只改透明度，不改 rgb）。 */
    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    /** 点画面切换控制条显/隐（小窗里控制条是隐藏的，不在这里恢复）。 */
    private void toggleControls() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            return;
        }
        controlsVisible = !controlsVisible;
        controlsBox.setVisibility(controlsVisible ? View.VISIBLE : View.GONE);
    }

    private void updateTitleViews() {
        tvTitle.setText(title + (epName.length() > 0 ? " · " + epName : ""));
        tvSub.setText("来源：" + flag);
    }

    // ---------------------------------------------------------------------------------------------
    // 取播放地址（后台线程调 spider）
    // ---------------------------------------------------------------------------------------------

    private void loadPlayUrl() {
        progress.setVisibility(View.VISIBLE);
        errorBox.setVisibility(View.GONE);
        tvNotice.setVisibility(View.GONE);
        btnPlay.setEnabled(true);
        seekBar.setEnabled(true);
        btnSpeed.setEnabled(true);
        btnBg.setEnabled(true);
        btnPip.setEnabled(true);
        SpiderLog.log("native player loadPlayUrl start flag=" + flag + " ep=" + epName);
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
                    // fix51：py 音乐源歌词字段只记日志（原生 MediaPlayer 外挂字幕不好接，
                    // MPV 是主路径）。只记长度不记内容。
                    // fix55：内联 lrc 也记一下转 SRT 的结果（长度 0 = 转不出东西）。
                    if (info.subsUrl != null && info.subsUrl.length() > 0) {
                        SpiderLog.log("native player subs url len=" + info.subsUrl.length());
                    } else if (info.lrc != null && info.lrc.length() > 0) {
                        String srt = SpiderHelper.lrcToSrt(info.lrc);
                        SpiderLog.log("native player lrc present len=" + info.lrc.length()
                                + " srt len=" + (srt == null ? 0 : srt.length()));
                    }
                    // fix53：多线路只记 label（不记 URL），列表留给以后接切线路 UI。
                    qualityLines = new ArrayList<SpiderHelper.PlayLine>();
                    if (info.lines != null && info.lines.size() > 0) {
                        qualityLines.addAll(info.lines);
                        StringBuilder labels = new StringBuilder();
                        for (int i = 0; i < info.lines.size(); i++) {
                            SpiderHelper.PlayLine ln = info.lines.get(i);
                            if (ln == null) continue;
                            if (labels.length() > 0) labels.append("/");
                            labels.append(ln.label == null ? "" : ln.label);
                        }
                        SpiderLog.log("native player quality lines=" + info.lines.size()
                                + " [" + labels.toString() + "]");
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (info.url.length() == 0) {
                                postError("没有拿到播放地址" + (err.length() > 0 ? "\n" + err : ""), "");
                                return;
                            }
                            playUrl = info.url;
                            playHeaders = info.headers;
                            parseFlag = info.parse;
                            // fix58：新一集，中继失败标志清零（上一集的中继失败不影响这集）。
                            relayBypass = false;
                            updateTitleViews();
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
                                btnSpeed.setEnabled(false);
                                btnBg.setEnabled(false);
                                btnPip.setEnabled(false);
                                return;
                            }
                            startPlayer(info.url, info.headers);
                            // 本集开始播了，后台把下一集的地址先取好，切集时秒播。
                            prefetchNextEpisode();
                            // fix58：滑动窗口也跟着滑到新一集（下一集、下下集、再往后一集）。
                            updateHeadWindow();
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

    /** 预取下一集的播放地址：本集开始播后在后台取好缓存起来。
     *  只缓存直链（parse==0）；需要解析的（parse==1）不缓存，
     *  切集时走正常流程。取失败了也不影响，就是下次正常取。 */
    private void prefetchNextEpisode() {
        if (eps == null || eps.isEmpty() || epIndex < 0 || epIndex + 1 >= eps.size()) return;
        final int nextIndex = epIndex + 1;
        if (prefetchedEpIndex == nextIndex && prefetchedPlayInfo != null) return;
        final String nextEpUrl = eps.get(nextIndex).url;
        if (nextEpUrl == null || nextEpUrl.length() == 0) return;
        final String nextSiteKey = siteKey;
        final String nextFlag = flag;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderPlayerActivity.this);
                    if (api == null) return;
                    String json = api.playerContent(nextSiteKey, nextFlag, nextEpUrl, "[]");
                    SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
                    // 期间用户要是切到别的集了，这份缓存就作废。
                    if (info != null && info.url != null && info.url.length() > 0
                            && info.parse == 0 && nextIndex == epIndex + 1) {
                        prefetchedEpIndex = nextIndex;
                        prefetchedPlayInfo = info;
                        SpiderLog.log("native player prefetch next ep=" + nextIndex + " ok");
                    }
                } catch (Throwable ignored) {}
            }
        }).start();
    }

    /** fix58：把头部预取窗口滑到当前集（下一集、下下集、再往后一集）。 */
    private void updateHeadWindow() {
        try {
            SpiderEpisodePrefetch.updateWindow(this, siteKey, flag, eps, epIndex);
        } catch (Throwable ignored) {
        }
    }

    private void postError(String msg, String detail) {
        progress.setVisibility(View.GONE);
        tvError.setText(msg + (detail.length() > 0 ? "\n" + detail : ""));
        errorBox.setVisibility(View.VISIBLE);
        btnExtBig.setVisibility(playUrl.length() > 0 ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------------------------------------
    // 本地 MediaPlayer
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
            // fix58：这集头部已缓存好就播本地中继地址（先吃本地头部立刻起播，
            // 剩下的字节中继从源地址边下边吐）；中继是本机地址，不用带源站 header。
            // 没缓存好就直接走源地址。relayActive 记下来，出错时好退回源地址。
            String loadUrl = url;
            Map<String, String> loadHeaders = headers;
            relayActive = false;
            if (!relayBypass && url != null && url.length() > 0
                    && !SpiderEpisodePrefetch.isPlaylistUrl(url)) {
                try {
                    String relay = SpiderEpisodePrefetch.relayUrlFor(
                            this, siteKey, epUrl, url, headers);
                    if (relay != null && relay.length() > 0) {
                        loadUrl = relay;
                        loadHeaders = new HashMap<String, String>();
                        relayActive = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            player.setDataSource(this, Uri.parse(loadUrl), loadHeaders);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    handler.removeCallbacks(prepareTimeout);
                    prepared = true;
                    progress.setVisibility(View.GONE);
                    videoW = mp.getVideoWidth();
                    videoH = mp.getVideoHeight();
                    adjustSurfaceSize();
                    if (pendingSeek >= 0) {
                        try {
                            mp.seekTo(pendingSeek);
                        } catch (Throwable ignored) {
                        }
                        pendingSeek = -1;
                    }
                    applySpeedLocal();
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
                    handler.removeCallbacks(prepareTimeout);
                    SpiderLog.log("native player error what=" + what + " extra=" + extra);
                    prepared = false;
                    handler.removeCallbacks(progressUpdater);
                    // fix58：正在播本地中继地址时失败，先退回源地址直接播一次
                    //（中继服务挂了 / 头部文件没了都可能）；源地址也失败再弹错。
                    // 只退一次，relayBypass 防循环。
                    if (relayActive && !relayBypass && playUrl != null && playUrl.length() > 0) {
                        relayBypass = true;
                        relayActive = false;
                        SpiderLog.log("native prefetch relay fail, fallback to source");
                        startPlayer(playUrl, playHeaders);
                        return true;
                    }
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
            handler.removeCallbacks(prepareTimeout);
            handler.postDelayed(prepareTimeout, 30000);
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
        if (bgActive && bgService != null) {
            bgService.togglePlay();
            btnPlay.setText(bgService.isPlaying() ? "暂停" : "播放");
            return;
        }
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

    private int currentDuration() {
        if (bgActive && bgService != null) return bgService.getDuration();
        if (!prepared || player == null) return 0;
        try {
            return player.getDuration();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private int currentPosition() {
        if (bgActive && bgService != null) return bgService.getCurrentPosition();
        if (!prepared || player == null) return 0;
        try {
            return player.getCurrentPosition();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private void updateProgress() {
        if (bgActive && bgService != null) {
            int dur = bgService.getDuration();
            int pos = bgService.getCurrentPosition();
            if (dur > 0) {
                seekBar.setEnabled(true);
                seekBar.setMax(dur);
                seekBar.setProgress(pos);
                tvTime.setText(fmt(pos) + " / " + fmt(dur));
            } else {
                seekBar.setEnabled(false);
                tvTime.setText(fmt(pos) + " / 直播");
            }
            return;
        }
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

    /** 第 6 期 fix10：网页播放退路，用 WebView 另开一页播当前 playUrl。 */
    private void openWebPlayer(String url) {
        if (url == null || url.length() == 0) {
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        // 第 7 期 fix6：跳出去之前先停掉本地 MediaPlayer、取消 30 秒超时计时，
        // 不然 MPV/网页已经在播了，老播放器的超时对话框还会弹出来。
        releasePlayer();
        try {
            Intent intent = new Intent(this, SpiderWebPlayerActivity.class);
            intent.putExtra("playUrl", url);
            startActivity(intent);
        } catch (Throwable e) {
            Toast.makeText(this, "打不开网页播放：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 第 7 期：MPV 播放，用 libmpv 另开一页播当前 playUrl。 */
    private void openMpvPlayer(String url) {
        if (url == null || url.length() == 0) {
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        // 第 7 期 fix6：跳出去之前先停掉本地 MediaPlayer、取消 30 秒超时计时，
        // 不然 MPV 已经在播了，老播放器的超时对话框还会弹出来。
        releasePlayer();
        try {
            Intent intent = new Intent(this, SpiderMpvPlayerActivity.class);
            intent.putExtra("playUrl", url);
            // 第 7 期 fix7：直传路径也把 header 带过去，不然需要 Referer 的源
            // 在 MPV 里会报 -13（MPV_ERROR_LOADING_FAILED）。
            String ua = findPlayHeader("User-Agent");
            if (ua != null && ua.length() > 0) intent.putExtra("userAgent", ua);
            String ref = findPlayHeader("Referer");
            if (ref != null && ref.length() > 0) intent.putExtra("referer", ref);
            startActivity(intent);
        } catch (Throwable e) {
            Toast.makeText(this, "打不开 MPV 播放：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** header 的 key 大小写都要认（User-Agent / user-agent 都是它）。 */
    private String findPlayHeader(String name) {
        if (playHeaders == null) return null;
        for (Map.Entry<String, String> e : playHeaders.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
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
    // 功能按钮：倍速 / 后台播放 / 小窗 / 全屏 / 下一集
    // ---------------------------------------------------------------------------------------------

    private void cycleSpeed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Toast.makeText(this, "倍速需要 Android 6+，当前系统不支持", Toast.LENGTH_SHORT).show();
            return;
        }
        speedIdx = (speedIdx + 1) % SPEEDS.length;
        btnSpeed.setText("倍速 " + SPEED_LABELS[speedIdx]);
        if (bgActive && bgService != null) {
            bgService.setSpeed(SPEEDS[speedIdx]);
        } else {
            applySpeedLocal();
        }
        SpiderLog.log("native player speed=" + SPEED_LABELS[speedIdx]);
    }

    private void applySpeedLocal() {
        if (player == null || !prepared) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                PlaybackParams params = new PlaybackParams();
                params.setSpeed(SPEEDS[speedIdx]);
                player.setPlaybackParams(params);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 后台播放（第 6 期 fix1 改成无缝交接）：先不起本地播放器——先 startService +
     * bindService 让 Service 开始准备，本地继续播；轮询器看到 Service 准备好后
     * 再释放本地播放器并切 UI。10 秒还没好或 Service 报错就放弃交接、本地继续播。
     */
    private void startBackground() {
        if (bgActive) {
            Toast.makeText(this, "已经在后台播放了", Toast.LENGTH_SHORT).show();
            return;
        }
        if (bgHandover) {
            Toast.makeText(this, "正在交给后台播放，请稍等", Toast.LENGTH_SHORT).show();
            return;
        }
        if (parseFlag == 1 || playUrl.length() == 0) {
            Toast.makeText(this, "这个地址站内播不了，不能后台播放", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!prepared || player == null) {
            Toast.makeText(this, "还在准备播放，请稍等", Toast.LENGTH_SHORT).show();
            return;
        }
        pendingBgPos = currentPosition();
        bgHandover = true;
        Intent svc = new Intent(this, SpiderPlaybackService.class);
        startService(svc);
        bindService(svc, bgConn, Context.BIND_AUTO_CREATE);
        Toast.makeText(this, "正在交给后台播放…", Toast.LENGTH_SHORT).show();
        SpiderLog.log("native player startBackground pos=" + pendingBgPos);
    }

    /** 停止后台：停掉 Service；resumeLocal=true 时回前台用本地播放器从断点续播。 */
    private void stopBackground(boolean resumeLocal) {
        bgHandover = false;
        handler.removeCallbacks(bgHandoverChecker);
        int pos = 0;
        if (bgService != null) {
            try {
                pos = bgService.getCurrentPosition();
                bgService.stopPlayback();
            } catch (Throwable ignored) {
            }
        }
        if (bound) {
            try {
                unbindService(bgConn);
            } catch (Throwable ignored) {
            }
            bound = false;
        }
        bgService = null;
        bgActive = false;
        try {
            stopService(new Intent(this, SpiderPlaybackService.class));
        } catch (Throwable ignored) {
        }
        btnStopBg.setVisibility(View.GONE);
        btnBg.setText("后台播放");
        if (resumeLocal) {
            pendingSeek = pos;
            loadPlayUrl();
        }
        SpiderLog.log("native player stopBackground resume=" + resumeLocal + " pos=" + pos);
    }

    private void enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "小窗需要 Android 8+，当前系统不支持", Toast.LENGTH_SHORT).show();
            return;
        }
        if (parseFlag == 1) {
            Toast.makeText(this, "这个地址站内播不了，不能小窗", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            PictureInPictureParams params = new PictureInPictureParams.Builder().build();
            enterPictureInPictureMode(params);
            SpiderLog.log("native player enterPip");
        } catch (Throwable e) {
            Toast.makeText(this, "进小窗失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        // 进小窗隐藏控制条，出小窗按 toggle 状态恢复
        controlsBox.setVisibility(isInPictureInPictureMode
                ? View.GONE : (controlsVisible ? View.VISIBLE : View.GONE));
        if (isInPictureInPictureMode) {
            // 兜底：进小窗后如果没在播就接着播（onPause 里已保证不暂停，这里是双保险）
            if (prepared && player != null) {
                try {
                    if (!player.isPlaying()) player.start();
                    btnPlay.setText("暂停");
                    handler.removeCallbacks(progressUpdater);
                    handler.post(progressUpdater);
                } catch (Throwable ignored) {
                }
            }
        }
        SpiderLog.log("native player pip=" + isInPictureInPictureMode);
    }

    private void toggleFullscreen() {
        int orient = getResources().getConfiguration().orientation;
        if (orient == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        }
        // 按钮文字与状态栏旗子由 onConfigurationChanged 里的 applyFullscreenFlags 同步
        SpiderLog.log("native player fullscreen toggle orient=" + orient);
    }

    /** 横竖屏切换：横屏隐藏状态栏、画面占满；竖屏恢复；全屏按钮文字同步。 */
    private void applyFullscreenFlags() {
        int orient = getResources().getConfiguration().orientation;
        if (orient == Configuration.ORIENTATION_LANDSCAPE) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            btnFull.setText("退出全屏");
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                getWindow().setStatusBarColor(theme.topBg);
            }
            btnFull.setText("全屏");
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // manifest 配了 configChanges，旋转不重建；重算 Surface 尺寸并同步全屏状态
        adjustSurfaceSize();
        applyFullscreenFlags();
        videoBox.post(new Runnable() {
            @Override
            public void run() {
                adjustSurfaceSize();
            }
        });
        SpiderLog.log("native player configChanged orient=" + newConfig.orientation);
    }

    /**
     * 选集（第 6 期 fix5）：点控制条上的“选集”，底抽屉列出全部剧集（当前那集高亮、
     * 打开时自动滚到当前集），点哪集就跳哪集。集数用 Intent 传进来的 eps，
     * 和详情页用的是同一份（SpiderSheet.showEpisodesSheet）。
     */
    private void showEpisodes() {
        if (eps == null || eps.isEmpty()) {
            Toast.makeText(this, "没有分集信息", Toast.LENGTH_SHORT).show();
            return;
        }
        SpiderSheet.showEpisodesSheet(this, theme, eps, epIndex,
                new SpiderSheet.EpisodeListener() {
            @Override
            public void onEpisodeSelected(int index) {
                playEpisode(index);
            }
        });
    }

    /** 下一集：同源下一集，没有就提示。 */
    private void playNext() {
        if (eps == null || eps.isEmpty() || epIndex < 0 || epIndex + 1 >= eps.size()) {
            Toast.makeText(this, "已经是最后一集了", Toast.LENGTH_SHORT).show();
            return;
        }
        playEpisode(epIndex + 1);
    }

    /** 跳到指定集：和 playNext 同一条路（停后台 → 换集 → 重新取播放地址 → 播），
     * 只是目标集由调用方定（下一集 / 选集抽屉里点的那集）。
     * 预取命中：要切的集正好是刚预取好的下一集，直接用缓存的地址秒播，
     * 不走 loadPlayUrl 的网络取地址。 */
    private void playEpisode(int index) {
        if (eps == null || eps.isEmpty() || index < 0 || index >= eps.size()) {
            Toast.makeText(this, "没有这一集", Toast.LENGTH_SHORT).show();
            return;
        }
        if (index == epIndex && prepared) {
            // 点的就是正在播的这集，不用重播
            return;
        }
        if (bgActive) stopBackground(false);
        epIndex = index;
        SpiderHelper.Episode ep = eps.get(epIndex);
        epUrl = ep.url;
        epName = ep.name;
        pendingSeek = -1;
        updateTitleViews();
        btnPlay.setText("播放");
        SpiderLog.log("native player jump idx=" + epIndex + " ep=" + epName);
        // 预取命中：直接用缓存的地址秒播。
        if (prefetchedEpIndex == index && prefetchedPlayInfo != null
                && prefetchedPlayInfo.url != null && prefetchedPlayInfo.url.length() > 0) {
            SpiderHelper.PlayInfo info = prefetchedPlayInfo;
            prefetchedEpIndex = -1;
            prefetchedPlayInfo = null;
            playUrl = info.url;
            playHeaders = info.headers;
            parseFlag = info.parse;
            // fix58：新一集，中继失败标志清零。
            relayBypass = false;
            updateTitleViews();
            tvSub.setText("来源：" + flag + "　·　直链播放");
            startPlayer(info.url, info.headers);
            prefetchNextEpisode();
            // fix58：滑动窗口也跟着滑到新一集。
            updateHeadWindow();
            return;
        }
        // 换到别的集了，旧的预取作废。
        prefetchedEpIndex = -1;
        prefetchedPlayInfo = null;
        loadPlayUrl();
    }

    // ---------------------------------------------------------------------------------------------
    // Surface + 生命周期
    // ---------------------------------------------------------------------------------------------

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (bgActive && bgService != null) {
            bgService.attachSurface(holder);
        } else if (player != null) {
            player.setDisplay(holder);
        }
        startPlaybackIfReady();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (bgActive && bgService != null) bgService.detachSurface();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(progressUpdater);
        if (bgActive) {
            // 后台播放中：Service 继续播，Activity 只停进度刷新，不暂停
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            // 进小窗也会触发 onPause，但小窗里要继续播，不能暂停、不能记 wasPlaying
            SpiderLog.log("native player onPause in PiP, keep playing");
            return;
        }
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
        if (bgActive && bgService != null) {
            if (surfaceReady) bgService.attachSurface(holder);
            btnPlay.setText(bgService.isPlaying() ? "暂停" : "播放");
            handler.removeCallbacks(progressUpdater);
            handler.post(progressUpdater);
            return;
        }
        if (wasPlaying) {
            wasPlaying = false;
            startPlaybackIfReady();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // fix58：退出播放，停掉无用的预取线程，清掉本集的中继登记。
        try {
            SpiderEpisodePrefetch.cancelAll();
        } catch (Throwable ignored) {
        }
        try {
            SpiderEpisodePrefetch.unregisterRelay(siteKey, epUrl);
        } catch (Throwable ignored) {
        }
        handler.removeCallbacks(progressUpdater);
        handler.removeCallbacks(bgHandoverChecker);
        handler.removeCallbacks(prepareTimeout);
        bgHandover = false;
        if (bgActive) {
            // 后台播放中：只解绑不停止 Service，声音继续
            if (surfaceReady && bgService != null) bgService.detachSurface();
            if (bound) {
                try {
                    unbindService(bgConn);
                } catch (Throwable ignored) {
                }
                bound = false;
            }
            bgService = null;
            return;
        }
        releasePlayer();
    }

    private void releasePlayer() {
        handler.removeCallbacks(prepareTimeout);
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
