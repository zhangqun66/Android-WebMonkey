package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.util.Rational;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

import dev.jdtech.mpv.MPVLib;

/**
 * SpiderMpvPlayerActivity：第 7 期，mpv（libmpv）播放页；fix6 起是默认播放器。
 *
 * 背景：内置 MediaPlayer 播不了 DASH、FLV、VP9/AV1 2160P，Go 中继的慢速
 * MP4 也会卡住（Accept-Ranges: none）；media3/ExoPlayer 那条线被拦下
 * 了不做。mpv 是另一条路：预编译 AAR 在 Maven Central
 * （io.github.midasvo:libmpv:1.4.0，mpv 0.42.0 + FFmpeg 9.1），
 * API 是 Kotlin dev.jdtech.mpv.MPVLib（@JvmStatic create，Java 直调），
 * 不依赖 AndroidX，不用加 Kotlin 插件。
 *
 * 做法（fix6）：详情页点剧集直接进这里，不再先进老播放器。
 * 先在后台线程调 SiteApi.playerContent 解析出直链地址和 header，
 * 再 create → 设 option（vo=gpu、gpu-context=android、hwdec=mediacodec、
 * ao=audiotrack，外加 playerContent 给的 User-Agent / Referer）
 * → init → attachSurface（surface 就绪时）→ command loadfile。
 * 老播放页的「MPV 播放」按钮跳过来时只带 playUrl，那就直接播，不解析。
 * 点画面切换控制条显/隐（4 秒无操作自动隐藏）；顶部条是返回+标题，
 * 底部区是进度条+时间、两行按钮：播放/暂停、倍速、选集、下一集、
 * 全屏、小窗、后台、换播放器。布局直接用代码建，不加 layout xml。
 *
 * 失败时弹选择框：内置播放 / 网页播放 / 外部播放器（返回键 = 知道了）。
 * 后台播放不走 SpiderPlaybackService（那是 MediaPlayer 的，MPV 的流交不
 * 过去）——本页实例留在 Activity 里继续播，只把应用切到后台，通知栏留
 * 一个“点此回到播放”的通知。
 *
 * fix7：parse==1 不再直接跳过——地址本身是媒体就直接播，否则启动内置
 * WebView（SpiderSniffer）嗅探出真地址再播，20 秒嗅不到走失败选择框。
 *
 * fix8：parse==0 的直链永远直接播、不嗅探；MPV 日志写进 getFilesDir()/mpv.log，
 * -13 失败时把最后 40 行打进 spider-debug；第一次 -13 后嗅探重试一次（抓
 * 浏览器请求头合并进 header）；选择框改成三个显式按钮、全程打日志；
 * 控制条加「小窗」按钮（PiP）。
 *
 * 第 9 期：TVBox 式上下结构——上面视频窗口（默认 16:9，开播后按视频实际比例
 * 改高度），下面详情区（选集网格 / 线路 / 简介 / 地区年份导演演员）；控制条
 * 全部改成图标按钮，不用中文词；全屏智能判断（宽视频旋转横屏、竖视频不旋转
 * 直接放大）；小窗只留画面，不留按钮。
 *
 * 第 10 期：控制条改内嵌图标——画面上只剩 [▶/❚❚][时间][SeekBar][时间][⚙][⛶][❐]
 * 一行，删掉两行按钮框；下一集/倍速/后台/换播放器/查看信息挪进 ⚙ 设置弹窗
 *（清晰度=换线路 from、声道=MPV track-list 的 audio 轨道）；全屏改真正沉浸式
 *（藏状态栏+导航栏，播放器占满整个界面）；小窗按视频比例智能（竖屏竖窗、横屏横窗）。
 */
public class SpiderMpvPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private MPVLib mpv;
    private MPVLib.EventObserver observer;
    private SpiderTheme theme;
    // 第 8 期：TVBox 式控制界面（顶部条 + 底部区，两行图标按钮）。
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    // 第 9 期：上下结构——上面视频窗口、下面详情区。
    private FrameLayout videoBox;
    private ScrollView detailScroll;
    private LinearLayout detailInner;
    private LinearLayout epsSection;
    private LinearLayout srcSection;
    private LinearLayout descSection;
    private LinearLayout infoSection;
    private TextView epsTitle;
    private HorizontalScrollView epsScroll;
    private LinearLayout epsRow;
    // 第 11 期 fix9：行尾固定“更多”按钮（在滚动条外面，不跟着滚）。
    private Button btnEpsMore;
    private LinearLayout srcRow;
    private TextView tvDesc;
    // 全屏模式：0 正常，1 横屏全屏（宽视频），2 竖屏放大（竖视频，不旋转）。
    private int fullscreenMode = 0;
    private boolean inPip = false;
    // 第 11 期 fix14：小窗 surfaceChanged 诊断防抖——只在尺寸真的变了时
    // 才打 logPipDiag("surfaceChanged")，窗口动画里连调多次不刷屏。
    private int lastPipSurfaceW = -1;
    private int lastPipSurfaceH = -1;
    // 第 11 期 fix19：小窗 VO 切换节流——每种尺寸只做一次，两次尝试至少
    // 隔 800ms；进小窗时重置，允许本次小窗会话做一次。
    private int lastVoSwitchW = -1;
    private int lastVoSwitchH = -1;
    private long lastVoSwitchAtMs = 0;
    // 第 11 期 fix12：播放比例档位（0 自动 / 1 4:3 / 2 16:9 / 3 全框），
    // 记在 SharedPreferences "spider_ui" 的 "mpv_aspect_mode" 里，
    // 重进播放页、旋转、切集都保持，不回自动。
    private static final int ASPECT_AUTO = 0;
    private static final int ASPECT_4_3 = 1;
    private static final int ASPECT_16_9 = 2;
    private static final int ASPECT_FILL = 3;
    private static final String[] ASPECT_LABELS =
            new String[]{"自动", "4:3", "16:9", "全框"};
    private int aspectMode = ASPECT_AUTO;
    private TextView icAspect;
    // FILE_LOADED 拿到的视频实际宽高（全屏判断和视频窗口比例用）。
    private int videoW = 0;
    private int videoH = 0;
    // 第 11 期 fix9：纯音频播放时显示的封面图（详情页传 poster extra；没有就不显示）。
    private ImageView ivCover;
    private String posterUrl = "";
    private TextView tvTitle;
    private TextView tvCur;
    private TextView tvTotal;
    private SeekBar seekBar;
    // 第 10 期：底部只剩内嵌图标（不要按钮框）：播放、设置、全屏、小窗。
    // 下一集/倍速/后台/换播放器/查看信息都挪进设置弹窗；选集在下面详情区。
    private TextView icPlay;
    private TextView icSettings;
    private TextView icFull;
    private TextView icPip;
    // 第 10 期：暂停时画面中央的大 ▶。
    private TextView tvCenterPlay;
    // 第 10 期：设置弹窗同一时间只弹一个（防连点）。
    private boolean settingsShown = false;
    private boolean controlsVisible = true;
    private boolean seekDragging = false;
    private double lastDuration = -1;
    private boolean bgMode = false;
    private static final double[] SPEEDS = new double[]{0.5, 0.75, 1.0, 1.25, 1.5, 2.0};
    private static final String[] SPEED_LABELS =
            new String[]{"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
    private int speedIdx = 2;
    private static final int BG_NOTIF_ID = 1002;
    private static final String BG_CHANNEL_ID = "spider_playback";
    private Handler handler = new Handler();
    private Runnable hideControlsRunnable = new Runnable() {
        @Override
        public void run() {
            hideControls();
        }
    };
    private Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, 500);
        }
    };

    // 详情页传进来的源信息（下一集、内置播放回跳都需要）。
    private String siteKey = "";
    private String flag = "";
    private String epUrl = "";
    private String title = "";
    private String epName = "";
    private ArrayList<SpiderHelper.Episode> eps;
    private int epIndex = 0;
    // 第 9 期：详情页传进来的线路和简介信息（下面详情区用）。
    private ArrayList<SpiderHelper.Source> sources;
    private int srcIdx = 0;
    private String vodContent = "";
    private String vodArea = "";
    private String vodActor = "";
    private String vodYear = "";
    private String vodDirector = "";

    // 老播放页跳过来时只带这一个已解析地址，直接播，不再解析。
    private String playUrl = "";
    // 本集实际要播的地址（解析后；parse==1 时这里先是解析链接，嗅探出真地址后再换成它）。
    private String currentPlayUrl = "";
    // fix51：本集的外挂字幕地址（py 音乐源 playerContent 的 subs[0].url，
    // SRT，指向 py 自己起的本地小服务）。解析成功时记下，文件加载完再 sub-add。
    private String currentSubsUrl = "";
    // fix55：本集内联 lrc 转成的临时 SRT 文件路径（App 自己把 lrc 转 SRT 写进
    // getCacheDir()，不依赖 py 的本地小服务）。解析成功时在 notePlayLyrics 里
    // 生成，文件加载完 sub-add 这个本地文件；切音质线路后 FILE_LOADED 再触发，
    // 路径还在，重新加一次。currentLrcSrtLen 是 SRT 文本长度（只记日志用）。
    private String currentLrcSrtPath = "";
    private int currentLrcSrtLen = 0;
    // fix71：本集内联 lrc 原文（进音乐播放器对话框时传给 MusicUiManager.open()；
    // 对话框自己不取歌词。notePlayLyrics 里跟着解析结果一起记，换集/换源时一起清）。
    private String currentLrc = "";
    // fix53：本集的多线路（音质线路）：playerContent 的 url 数组解析出的
    // label/url 对。切音质时直接换 URL 播，不重新调 playerContent；切线路后
    // FILE_LOADED 会再触发，currentSubsUrl 还在，外挂字幕自动重新 sub-add。
    private ArrayList<SpiderHelper.PlayLine> qualityLines = new ArrayList<SpiderHelper.PlayLine>();
    private int qualityIdx = 0;
    private Map<String, String> playHeaders = new HashMap<String, String>();
    // 预取下一集：本集开始播后，在后台把下一集的播放地址先取好缓存起来，
    // 切到下一集时直接用缓存，秒播。缓存的是 PlayInfo（url/parse/headers），
    // 切集时照常走 playCandidateUrl，直链直接播、parse==1 该嗅探还嗅探。
    private int prefetchedEpIndex = -1;
    private SpiderHelper.PlayInfo prefetchedPlayInfo = null;
    // fix58：分集头部中继。currentLoadUrl = 实际交给 loadfile 的地址（中继地址或源地址）；
    // currentPlayUrl 还是源地址（重试嗅探、歌词文件名都用它，别动）。
    // relayActive = 正在播本地中继地址；relayBypass = 这集中继已失败过一次，
    // 别再绕回中继（防循环）；换集时清零。
    private String currentLoadUrl = "";
    private boolean relayActive = false;
    private boolean relayBypass = false;

    private boolean surfaceReady = false;
    private boolean mpvReady = false;
    private boolean fileLoaded = false;
    private boolean paused = false;
    private boolean pausedByLifecycle = false;
    private boolean destroyed = false;
    private boolean resolving = false;
    // 第 7 期 fix8：本集是否已经 -13 重试嗅探过一次（只重试一次，不循环）。
    // observer 线程写、UI 线程读（重置），用 volatile。
    private volatile boolean retrySniffed = false;
    // fix80f：本集因本地代理 404 已重新解析的次数（按集号记，最多 3 次）。
    // 之前用 boolean，resolve 成功就清零，等于每解析一次就又能重试，
    // 死 token 多的时候会一直循环。改成按集号计数，换集才清零。
    private volatile int retryResolveCount = 0;
    private volatile int retryResolveEpIndex = -1;
    // 选择框（失败框 / 换播放器框）同一时间只弹一个。
    private boolean dialogShown = false;
    // 第 9 期 fix1：视频信息框同一时间只弹一个（防连点）。
    private boolean infoDialogShown = false;

    // 根布局（第 9 期：竖直 LinearLayout，上面视频窗口、下面详情 ScrollView）。
    // 嗅探 WebView 挂在视频窗口 videoBox 里（SpiderSniffer 要求 FrameLayout）。
    private LinearLayout root;
    // parse==1 时启动的内置 WebView 嗅探器。
    private SpiderSniffer sniffer;
    // fix29：处理中转圈（解析/嗅探/等 MPV 起播时显示，播起来或失败时藏）。
    // 注意 activity_spider_player.xml 里也有个 ProgressBar，但本页 UI 全是
    // 代码建的，那个 XML 从没被 inflate，圈是死的，所以这里代码里再建一个。
    private ProgressBar spinner;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 第 11 期 fix7：小窗不显示 Activity 标题——manifest 的 label 已清空，
        // 这里运行时标题也清掉，防止按运行时标题显示的 ROM 仍有“影视”二字。
        setTitle("");
        aspectMode = loadAspectMode();
        Intent in = getIntent();
        if (in != null) {
            siteKey = safeStr(in.getStringExtra("siteKey"));
            flag = safeStr(in.getStringExtra("flag"));
            epUrl = safeStr(in.getStringExtra("epUrl"));
            title = safeStr(in.getStringExtra("title"));
            epName = safeStr(in.getStringExtra("epName"));
            playUrl = safeStr(in.getStringExtra("playUrl"));
            // 第 11 期 fix9：纯音频播放时显示的封面（详情页传 poster；老播放页
            // 跳过来没有这个 extra，空着就行，播放页保持黑屏）。
            posterUrl = safeStr(in.getStringExtra("poster"));
            epIndex = in.getIntExtra("epIndex", 0);
            // 老播放页跳过来的直传路径带的 header（没有就不设）。
            String extraUa = safeStr(in.getStringExtra("userAgent"));
            String extraRef = safeStr(in.getStringExtra("referer"));
            if (extraUa.length() > 0) playHeaders.put("User-Agent", extraUa);
            if (extraRef.length() > 0) playHeaders.put("Referer", extraRef);
            try {
                Object o = in.getSerializableExtra("eps");
                if (o instanceof ArrayList) {
                    eps = (ArrayList<SpiderHelper.Episode>) o;
                }
            } catch (Throwable ignored) {
            }
            // 第 9 期：详情页传进来的线路和简介信息；缺哪个下面对应区就隐藏，不崩。
            vodContent = safeStr(in.getStringExtra("vodContent"));
            vodArea = safeStr(in.getStringExtra("vodArea"));
            vodActor = safeStr(in.getStringExtra("vodActor"));
            vodYear = safeStr(in.getStringExtra("vodYear"));
            vodDirector = safeStr(in.getStringExtra("vodDirector"));
            srcIdx = in.getIntExtra("srcIdx", 0);
            try {
                Object so = in.getSerializableExtra("sources");
                if (so instanceof ArrayList) {
                    sources = (ArrayList<SpiderHelper.Source>) so;
                }
            } catch (Throwable ignored) {
            }
        }
        String logUrl = epUrl.length() > 0 ? epUrl : playUrl;
        if (logUrl.length() > 120) logUrl = logUrl.substring(0, 120);
        SpiderLog.log("native mpvplayer open site=" + siteKey + " flag=" + flag
                + " ep=" + epName + " idx=" + epIndex + " url=" + logUrl);

        // 第 7 期 fix7：和家里三个 XML 页一样，内容不压状态栏/导航栏。
        // 这页是代码建布局，之前没这段设置，画面直接顶到状态栏下面。
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(0xFF000000);
            getWindow().setNavigationBarColor(0xFF000000);
        }

        theme = SpiderTheme.load(this);
        // 第 9 期：上下结构——上面视频窗口、下面详情（选集/线路/简介/信息）。
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(theme.bg);
        videoBox = new FrameLayout(this);
        videoBox.setBackgroundColor(0xFF000000);
        surfaceView = new SurfaceView(this);
        videoBox.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // 第 11 期 fix9：纯音频封面图（FIT_CENTER 按比例居中、不拉伸），默认隐藏；
        // 盖在 surface 上面、控制条下面，有视频画面时再藏起来。
        ivCover = new ImageView(this);
        ivCover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivCover.setVisibility(View.GONE);
        videoBox.addView(ivCover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        // fix29：处理中转圈——大号 indeterminate，居中盖在 surface 上面；
        // 默认藏起来，解析/嗅探/等起播时显示，播起来或失败时藏。
        spinner = new ProgressBar(this, null, android.R.attr.progressBarStyleLarge);
        spinner.setVisibility(View.GONE);
        videoBox.addView(spinner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(videoBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, defaultVideoHeight()));
        setContentView(root);

        // 第 8 期：点画面切换控制条显/隐（TVBox 做法）；播放/暂停改由按钮控制。
        surfaceView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleControls();
            }
        });

        // 顶部悬浮条：返回 + 标题，半透明黑底，贴顶部。
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBackgroundColor(0xCC000000);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.TOP);
        Button btnBack = new Button(this);
        btnBack.setText("←");
        btnBack.setTextSize(18);
        btnBack.setTextColor(0xFFFFFFFF);
        btnBack.setBackgroundColor(0x00000000);
        btnBack.setMinHeight(0);
        btnBack.setMinWidth(0);
        btnBack.setPadding(dp(12), 0, dp(8), 0);
        btnBack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        tvTitle = new TextView(this);
        tvTitle.setTextSize(15);
        tvTitle.setTextColor(0xFFFFFFFF);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        titleLp.leftMargin = dp(4);
        titleLp.rightMargin = dp(12);
        tvTitle.setLayoutParams(titleLp);
        topBar.addView(btnBack);
        topBar.addView(tvTitle);
        videoBox.addView(topBar, topLp);
        updateTitle();

        // 第 10 期：底部只剩一行内嵌图标（不要两行按钮框），半透明黑底盖在画面底部：
        // [▶/❚❚ 播放暂停] [当前时间] [SeekBar] [总时间] [⚙ 设置] [⛶ 全屏] [❐ 小窗]。
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(0xCC000000);
        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        bottomBar.setPadding(dp(4), dp(6), dp(4), dp(6));
        icPlay = makeIcon("❚❚");
        icPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
                scheduleAutoHide();
            }
        });
        bottomBar.addView(icPlay);
        tvCur = new TextView(this);
        tvCur.setText("00:00");
        tvCur.setTextSize(12);
        tvCur.setTextColor(0xFFFFFFFF);
        tvCur.setMinWidth(dp(44));
        tvCur.setGravity(Gravity.CENTER);
        tvTotal = new TextView(this);
        tvTotal.setText("00:00");
        tvTotal.setTextSize(12);
        tvTotal.setTextColor(0xFFFFFFFF);
        tvTotal.setMinWidth(dp(44));
        tvTotal.setGravity(Gravity.CENTER);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setEnabled(false);
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        seekLp.leftMargin = dp(4);
        seekLp.rightMargin = dp(4);
        seekBar.setLayoutParams(seekLp);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && lastDuration > 0) {
                    tvCur.setText(fmtTime(progress / 1000.0 * lastDuration));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seekDragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seekDragging = false;
                if (mpv == null || lastDuration <= 0) return;
                double sec = sb.getProgress() / 1000.0 * lastDuration;
                try {
                    mpv.command(new String[]{"seek", String.valueOf(sec), "absolute"});
                    SpiderLog.log("native mpvplayer seek to " + sec);
                } catch (Throwable e) {
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "定位失败", Toast.LENGTH_SHORT).show();
                }
                scheduleAutoHide();
            }
        });
        bottomBar.addView(tvCur);
        bottomBar.addView(seekBar);
        bottomBar.addView(tvTotal);
        icSettings = makeIcon("⚙");
        icSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog();
                scheduleAutoHide();
            }
        });
        icFull = makeIcon("⛶");
        icFull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleFullscreen();
                scheduleAutoHide();
            }
        });
        icPip = makeIcon("❐");
        icPip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPip();
                scheduleAutoHide();
            }
        });
        bottomBar.addView(icSettings);
        bottomBar.addView(icFull);
        bottomBar.addView(icPip);
        // fix12：比例按钮（自动 / 4:3 / 16:9 / 全框），点一下循环切一档。
        icAspect = makeIcon(ASPECT_LABELS[aspectMode]);
        icAspect.setTextSize(13);
        icAspect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleAspectMode();
                scheduleAutoHide();
            }
        });
        bottomBar.addView(icAspect);
        videoBox.addView(bottomBar, bottomLp);
        // 第 10 期：暂停时画面中央的大 ▶（播起来就藏；点它恢复播放）。
        tvCenterPlay = new TextView(this);
        tvCenterPlay.setText("▶");
        tvCenterPlay.setTextSize(64);
        tvCenterPlay.setTextColor(0xCCFFFFFF);
        tvCenterPlay.setGravity(Gravity.CENTER);
        tvCenterPlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        tvCenterPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
                scheduleAutoHide();
            }
        });
        videoBox.addView(tvCenterPlay, centerLp);
        buildDetailSections();
        applyFullscreenLayout();
        showControls();
        handler.post(progressUpdater);

        holder = surfaceView.getHolder();
        holder.addCallback(this);

        if (epUrl.length() > 0) {
            // 详情页进来的：先解析出直链，再建 MPV。
            setButtonsEnabled(false);
            resolveEpisode(epUrl, epIndex);
        } else if (playUrl.length() > 0) {
            // 老播放页跳过来的直接地址：是媒体就直接播，不是就嗅探。
            currentPlayUrl = playUrl;
            playCandidateUrl(playUrl, 0);
        } else {
            SpiderLog.log("native mpvplayer fail no url");
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void setButtonsEnabled(final boolean enabled) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (icPlay != null) icPlay.setEnabled(enabled);
                if (icSettings != null) icSettings.setEnabled(enabled);
                if (icFull != null) icFull.setEnabled(enabled);
                if (icPip != null) icPip.setEnabled(enabled);
                if (icAspect != null) icAspect.setEnabled(enabled);
            }
        });
    }

    // ---------------------------------------------------------------------------------------------
    // 取播放地址（后台线程调 spider；照搬 SpiderPlayerActivity.loadPlayUrl 的写法）
    // ---------------------------------------------------------------------------------------------

    /** 解析某一集的地址。第一集进页时调一次；点“下一集”切集时再调一次。 */
    // fix29：处理中转圈。显示/隐藏都在主线程调（resolveEpisode 的后台线程
    // 不直接碰 View，show 由主线程的调用点负责）。
    private void showSpinner() {
        if (spinner != null) spinner.setVisibility(View.VISIBLE);
    }

    private void hideSpinner() {
        if (spinner != null) spinner.setVisibility(View.GONE);
    }

    // fix80g：是不是蜘蛛的本地代理地址（127.0.0.1，比如汽水 41863/audio/xxx）。
    private static boolean isLocalProxyUrl(String url) {
        if (url == null || url.length() == 0) return false;
        return url.startsWith("http://127.0.0.1:")
                || url.startsWith("https://127.0.0.1:");
    }

    // fix80g：探一下本地代理 token 是不是活的。只取第 1 个字节（Range 0-0），
    // 活的回 200/206，死的回 404。带上解析时拿到的 header（比如 User-Agent），
    // 不带可能误判。3 秒超时，探不通按死的算（重解析拿新 token）。
    // 只在后台线程调，不卡界面；失败只记日志不抛异常。
    private static boolean isLocalProxyUrlAlive(String url, Map<String, String> headers) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Range", "bytes=0-0");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            SpiderLog.log("native mpvplayer probe local proxy code=" + code);
            return code == 200 || code == 206;
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer probe local proxy fail: " + e);
            return false;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private void resolveEpisode(final String targetEpUrl, final int targetIndex) {
        resolving = true;
        showSpinner();
        setButtonsEnabled(false);
        SpiderLog.log("native mpvplayer resolve start flag=" + flag + " ep=" + epName
                + " idx=" + targetIndex);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderMpvPlayerActivity.this);
                    if (api == null) {
                        postResolveFail("SiteApi 拿不到");
                        return;
                    }
                    // fix80g：本地代理 token 常是死的（蜘蛛 token 服务不稳，
                    // 实测 3 个里 2 个 404），开播前先在后台线程探一下；
                    // 死的就地重解析拿新 token，最多 3 次。这样 mpv 永远
                    // 拿不到死 token，不会 404、不会触发崩溃的重试，
                    // 用户也看不到弹错，只是起播慢一拍。
                    SpiderHelper.PlayInfo info = null;
                    String err = "";
                    for (int attempt = 0; attempt < 3; attempt++) {
                        String json = api.playerContent(siteKey, flag, targetEpUrl, "[]");
                        err = api.getLastError();
                        info = SpiderHelper.parsePlay(json);
                        SpiderLog.log("native mpvplayer playerContent done hasUrl="
                                + (info.url.length() > 0) + " parse=" + info.parse + " err=" + err + " attempt=" + (attempt + 1));
                        if (info.url.length() == 0) break;
                        if (!isLocalProxyUrl(info.url)) break;
                        if (isLocalProxyUrlAlive(info.url, info.headers)) break;
                        SpiderLog.log("native mpvplayer local proxy token dead, re-resolve");
                        info = null;
                    }
                    if (info == null) {
                        // 3 次都死了，兜底再解析一次（不管死活都交给播放器，别卡死）。
                        String json = api.playerContent(siteKey, flag, targetEpUrl, "[]");
                        err = api.getLastError();
                        info = SpiderHelper.parsePlay(json);
                        SpiderLog.log("native mpvplayer playerContent fallback hasUrl="
                                + (info.url.length() > 0) + " parse=" + info.parse + " err=" + err);
                    }
                    final SpiderHelper.PlayInfo finalInfo = info;
                    final String finalErr = err;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing()) return;
                            resolving = false;
                            if (finalInfo.url.length() == 0) {
                                showFailDialog("没有拿到播放地址"
                                        + (finalErr.length() > 0 ? "\n" + finalErr : ""));
                                return;
                            }
                            playHeaders = finalInfo.headers == null
                                    ? new HashMap<String, String>() : finalInfo.headers;
                            epUrl = targetEpUrl;
                            epIndex = targetIndex;
                            // fix58：新一集，中继失败标志清零（上一集的中继失败不影响这集）。
                            relayBypass = false;
                            currentPlayUrl = finalInfo.url;
                            notePlayLyrics(finalInfo);
                            notePlayLines(finalInfo);
                            // 第 7 期 fix8：新一集重新解析成功，重试标志清零；
                            // 只打 header 的 key 名（值里可能有 token，不打）。
                            retrySniffed = false;
                            StringBuilder headerKeys = new StringBuilder();
                            if (finalInfo.headers != null) {
                                for (String k : finalInfo.headers.keySet()) {
                                    if (k == null) continue;
                                    if (headerKeys.length() > 0) headerKeys.append(", ");
                                    headerKeys.append(k);
                                }
                            }
                            SpiderLog.log("native mpvplayer headers keys=["
                                    + headerKeys.toString() + "]");
                            // 第 7 期 fix7：parse==1 不再直接跳过——先看地址本身是不是
                            // 媒体，是就直接播；不是就启动内置 WebView 嗅探出真地址再播。
                            playCandidateUrl(finalInfo.url, finalInfo.parse);
                            // 本集开始播了，后台把下一集的地址先取好，切集时秒播。
                            prefetchNextEpisode();
                            // fix58：滑动窗口也跟着滑到新一集（下一集、下下集、再往后一集）。
                            updateHeadWindow();
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native mpvplayer resolve fail: " + e);
                    postResolveFail("取播放地址失败：" + e.getMessage());
                }
            }
        }).start();
    }

    // fix55：记下本集的歌词信息。优先走内联 lrc：App 自己把 lrc 转成 SRT 写进
    // getCacheDir() 的临时文件（文件名带当前 URL 的 hash，避免不同歌互相覆盖），
    // 起播后 sub-add 这个本地文件，不依赖 py 的本地小服务；只有 lrc 为空、
    // 但有 subsUrl 时，才用 fix52 原来的 sub-add <subsUrl>。两种都为空时
    // 什么都不做。写失败只记日志不崩；转出 0 条时只记 lrc 长度（沿用 fix52 日志）。
    private void notePlayLyrics(SpiderHelper.PlayInfo info) {
        currentSubsUrl = (info == null || info.subsUrl == null) ? "" : info.subsUrl;
        currentLrc = (info == null || info.lrc == null) ? "" : info.lrc;
        // 先清掉上一集的临时 SRT 路径（写新文件前删掉旧文件，避免缓存越积越多）。
        if (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0) {
            try { new File(currentLrcSrtPath).delete(); } catch (Throwable ignored) {}
        }
        currentLrcSrtPath = "";
        currentLrcSrtLen = 0;
        if (info == null || info.lrc == null || info.lrc.length() == 0) return;
        try {
            String srt = SpiderHelper.lrcToSrt(info.lrc);
            if (srt == null || srt.length() == 0) {
                SpiderLog.log("native mpvplayer lrc present len=" + info.lrc.length());
                return;
            }
            File dir = getCacheDir();
            if (dir == null) return;
            String name = "lyrics_" + ((currentPlayUrl == null ? "" : currentPlayUrl).hashCode() & 0x7fffffff) + ".srt";
            File f = new File(dir, name);
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            try {
                w.write(srt);
            } finally {
                try { w.close(); } catch (Throwable ignored) {}
            }
            currentLrcSrtPath = f.getAbsolutePath();
            currentLrcSrtLen = srt.length();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer lrc srt fail: " + e);
            currentLrcSrtPath = "";
            currentLrcSrtLen = 0;
        }
    }

    // fix53：记下本集的多线路（音质线路）。每次解析成功都重新记，旧列表自然作废；
    // qualityIdx 回到 0，默认播第一条（汽水音乐第一条是“无损音质”）。
    private void notePlayLines(SpiderHelper.PlayInfo info) {
        qualityLines = new ArrayList<SpiderHelper.PlayLine>();
        qualityIdx = 0;
        if (info != null && info.lines != null) {
            qualityLines.addAll(info.lines);
        }
    }

    // fix53：切音质线路：直接换这条的 URL 播，不重新调 playerContent。
    // FILE_LOADED 会再次触发，currentSubsUrl 还在，外挂字幕自动重新 sub-add，
    // 不用单独处理。只记 label，不记 URL。
    private void switchQualityLine(int idx) {
        if (qualityLines == null || idx < 0 || idx >= qualityLines.size()) return;
        if (idx == qualityIdx) return;
        SpiderHelper.PlayLine ln = qualityLines.get(idx);
        if (ln == null || ln.url == null || ln.url.length() == 0) return;
        qualityIdx = idx;
        currentPlayUrl = ln.url;
        String label = ln.label == null ? "" : ln.label;
        SpiderLog.log("native mpvplayer switch quality line=" + label);
        Toast.makeText(this, "音质：" + (label.length() > 0 ? label : ("线路" + (idx + 1))),
                Toast.LENGTH_SHORT).show();
        playCandidateUrl(ln.url, 0);
    }

    /** 预取下一集的播放地址：本集开始播后在后台取好缓存起来。
     *  缓存 PlayInfo（url/parse/headers），切集时照常走 playCandidateUrl，
     *  直链直接播、parse==1 该嗅探还嗅探。取失败了也不影响，下次正常取。 */
    private void prefetchNextEpisode() {
        if (eps == null || eps.isEmpty() || epIndex < 0 || epIndex + 1 >= eps.size()) return;
        final int nextIndex = epIndex + 1;
        if (prefetchedEpIndex == nextIndex && prefetchedPlayInfo != null) return;
        SpiderHelper.Episode nextEp = eps.get(nextIndex);
        if (nextEp == null || nextEp.url == null || nextEp.url.length() == 0) return;
        final String nextEpUrl = nextEp.url;
        final String nextSiteKey = siteKey;
        final String nextFlag = flag;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderMpvPlayerActivity.this);
                    if (api == null) return;
                    String json = api.playerContent(nextSiteKey, nextFlag, nextEpUrl, "[]");
                    SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
                    // 期间用户要是切到别的集了，这份缓存就作废。
                    if (info != null && info.url != null && info.url.length() > 0
                            && nextIndex == epIndex + 1) {
                        prefetchedEpIndex = nextIndex;
                        prefetchedPlayInfo = info;
                        SpiderLog.log("native mpvplayer prefetch next ep=" + nextIndex + " ok");
                    }
                } catch (Throwable ignored) {}
            }
        }).start();
    }

    /**
     * fix58：算出实际交给 loadfile 的地址。这集头部已缓存好、且属于正在播的
     * 这个媒体地址（meta 里记的媒体 md5 对得上，切音质换了地址就对不上），
     * 就返回本地中继地址；否则返回源地址原样。只记日志，不弹错。
     * relayBypass 为真（这集中继已失败过一次）时直接走源地址，防循环。
     */
    private String resolveLoadUrl(String mediaUrl) {
        relayActive = false;
        if (relayBypass) return wrapSpiderProxy(mediaUrl);
        if (mediaUrl == null || mediaUrl.length() == 0) return mediaUrl;
        if (SpiderEpisodePrefetch.isPlaylistUrl(mediaUrl)) return mediaUrl;
        try {
            String relay = SpiderEpisodePrefetch.relayUrlFor(
                    this, siteKey, epUrl, mediaUrl, playHeaders);
            if (relay != null && relay.length() > 0) {
                relayActive = true;
                return relay;
            }
        } catch (Throwable ignored) {
        }
        return wrapSpiderProxy(mediaUrl);
    }

    /**
     * fix80e：蜘蛛自带的本地代理地址（比如汽水音乐 127.0.0.1:41693/audio/xxx），
     * mpv 直接去拉经常 404——蜘蛛自己的 token 服务不稳，mpv 的头也不对。
     * 改走 App 自带的万能媒体代理（18080 JarApiServer /proxy?url=...，
     * OkHttp 拉，跳过 SSL 校验，跟随重定向，支持 Range/Referer），比 mpv
     * 直连稳得多。8083 是 JsServer 的口子（js 蜘蛛服务占着），不用它。
     * App 自己的 /ep/ 中继地址和 9978 TVBox 代理地址不要动。
     * 18080 没跑起来时原样返回，不把路堵死。
     */
    private String wrapSpiderProxy(String url) {
        if (url == null || url.length() == 0) return url;
        if (!url.startsWith("http://127.0.0.1:") && !url.startsWith("https://127.0.0.1:")) return url;
        if (url.contains("/ep/")) return url;
        if (url.contains("/proxy")) return url;
        if (!WmServerManager.JarApiServer.isStarted()) return url;
        try {
            String encoded = java.net.URLEncoder.encode(url, "UTF-8");
            String wrapped = "http://127.0.0.1:18080/proxy?url=" + encoded;
            SpiderLog.log("native mpvplayer wrap proxy url=" + url + " -> " + wrapped);
            return wrapped;
        } catch (Throwable ignored) {
            return url;
        }
    }

    /** fix58：把头部预取窗口滑到当前集（下一集、下下集、再往后一集）。 */
    private void updateHeadWindow() {
        try {
            SpiderEpisodePrefetch.updateWindow(this, siteKey, flag, eps, epIndex);
        } catch (Throwable ignored) {
        }
    }

    private void postResolveFail(final String reason) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing()) return;
                resolving = false;
                showFailDialog(reason);
            }
        });
    }

    // ---------------------------------------------------------------------------------------------
    // 候选地址统一入口 + 内置 WebView 嗅探（第 7 期 fix7）
    // ---------------------------------------------------------------------------------------------

    /**
     * 拿到候选地址后统一走这里：parse==0 的直链永远直接播（带 header）；
     * parse==1 的地址本身是媒体也直接播，不是才启动内置 WebView 嗅探出
     * 真地址再播。解析路径和直传路径都走这里，下一集切集也一样。
     */
    private void playCandidateUrl(String url, int parse) {
        if (destroyed || isFinishing()) return;
        if (url == null || url.length() == 0) {
            showFailDialog("没有拿到播放地址");
            return;
        }
        // 第 7 期 fix8：parse==0 是 spider 已经解析出的直链（比如油管3601 的
        // googlevideo videoplayback 直链，没有 .mp4/.m3u8 后缀也一样），永远
        // 直接播、不嗅探；只有 parse==1 且地址本身不是媒体地址时才启动嗅探。
        if (parse == 0 || SpiderSniffer.isMediaUrl(url)) {
            currentPlayUrl = url;
            // fix58：这集头部已缓存好就播本地中继地址（先吃本地头部立刻起播，
            // 剩下的字节中继从源地址边下边吐）；没缓存好就直接走源地址。
            // currentPlayUrl 保持源地址不变（重试嗅探和歌词文件名都用它）。
            currentLoadUrl = resolveLoadUrl(url);
            setButtonsEnabled(true);
            if (mpv == null) {
                // 第一集：先解析、再建 MPV（header 要在 init 前设进去）。
                initMpv();
            } else {
                // 切集 / 嗅探重试：换地址前先把当前 header 重新设进 MPV
                //（user-agent/referrer 是运行时可改的 option；新一集或重试
                // 嗅探抓到的 header 靠这一步生效）。
                applyPlayHeaders();
                try {
                    fileLoaded = false;
                    paused = false;
                    updatePlayBtn();
                    mpv.command(new String[]{"loadfile", currentLoadUrl});
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer fail loadfile " + e);
                    dumpMpvLog();
                    showFailDialog("loadfile 失败：" + e.getMessage());
                }
            }
            return;
        }
        // parse==1 且不是媒体地址：启动嗅探。
        SpiderLog.log("native mpvplayer parse=1 sniff start");
        startSniff(url);
    }

    /** 启动内置 WebView 嗅探：1px 隐形 WebView 加载解析页，拦截其中的媒体地址。 */
    private void startSniff(String url) {
        destroySniffer();
        resolving = true;
        showSpinner();
        setButtonsEnabled(false);
        sniffer = new SpiderSniffer(this, videoBox, new SpiderSniffer.Listener() {
            @Override
            public void onFound(final String foundUrl,
                    final Map<String, String> requestHeaders) {
                if (destroyed || isFinishing()) return;
                resolving = false;
                String u = foundUrl.length() > 120 ? foundUrl.substring(0, 120) : foundUrl;
                SpiderLog.log("native mpvplayer sniff found url=" + u);
                // 第 7 期 fix8：把浏览器实际发请求时用的 header（里面有
                // Referer、User-Agent）合并进 playHeaders，抓到的优先覆盖；
                // loadfile 前 applyPlayHeaders() 会把它们重新设进 MPV。
                if (requestHeaders != null) {
                    for (Map.Entry<String, String> e : requestHeaders.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null) {
                            playHeaders.put(e.getKey(), e.getValue());
                        }
                    }
                }
                setButtonsEnabled(true);
                playCandidateUrl(foundUrl, 0);
            }

            @Override
            public void onTimeout() {
                if (destroyed || isFinishing()) return;
                resolving = false;
                SpiderLog.log("native mpvplayer sniff timeout");
                showFailDialog("嗅探超时，没有找到播放地址。");
            }
        });
        sniffer.start(url, playHeaders);
    }

    /** 销毁嗅探器（可重复调）。 */
    private void destroySniffer() {
        if (sniffer != null) {
            try {
                sniffer.destroy();
            } catch (Throwable ignored) {
            }
            sniffer = null;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // MPV 本体
    // ---------------------------------------------------------------------------------------------

    /** 建 MPV 实例：create → 设 option → init。surface 就绪后才开播。 */
    private void initMpv() {
        try {
            mpv = MPVLib.create(this);
            if (mpv == null) {
                SpiderLog.log("native mpvplayer fail create returned null");
                showFailDialog("MPV 启动失败");
                return;
            }
            mpv.setOptionString("vo", "gpu");
            mpv.setOptionString("gpu-context", "android");
            mpv.setOptionString("hwdec", "mediacodec");
            mpv.setOptionString("ao", "audiotrack");
            // 第 11 期 fix9：显式保住宽高比——默认本就是 yes，但全屏/小窗被压扁
            // 说明光靠默认不够（surface 被拉满窗口时 VO 可能跟着拉伸）；下面
            // layoutSurfaceToVideoAspect() 会把 surface 本身按视频比例定尺寸，
            // 这里再加一道保险，两处一起保证画面不变形。
            mpv.setOptionString("keepaspect", "yes");
            // fix56：纯音频（无视频轨）时也强制开视频输出。MPV 的字幕是画在
            // 视频帧上的，没有 VO，字幕轨就算加进去了也无处显示（fix55 真机
            // 日志：Subs sid=1 已选中、video=eof，画面就是没词）。force-window
            // 只影响无视频轨的文件（有视频的本来就会开窗口），在 init() 前
            // 设才生效。
            mpv.setOptionString("force-window", "yes");
            // fix57：歌词字放大一点——MPV 默认 sub-font-size 是 55，
            // 70 比默认大约 27%，用户说的“一点点大”。和 force-window
            // 一样在 init() 前设才生效；只影响字幕/歌词的字号。
            mpv.setOptionString("sub-font-size", "70");
            // fix12：建 MPV 时就按保存的比例档位设选项（4:3/16:9/全框），
            // 不然每次进播放页都要先播一会儿自动比例、再被档位纠过来。
            applyAspectModeAtInit();
            // 第 7 期 fix9：libmpv 内嵌的 mbedTLS 在 Android 上没有可用 CA 证书包，
            // 所有 https 流都会报 "TLS certificate verification failed"（fix8 日志实测：
            // "[e][curl] TLS certificate verification failed."），mpv 自己也提示
            // "pass --tls-verify=no"。关掉校验只影响 MPV 自己的流，不影响应用其他网络。
            mpv.setOptionString("tls-verify", "no");
            SpiderLog.log("native mpvplayer tls-verify off");
            // 第 7 期 fix8：把 MPV 自己的日志写进应用私有目录（-13 的真因
            // 要看这个；只在失败时把最后 40 行打进 spider-debug）。
            try {
                mpv.setOptionString("log-file",
                        new File(getFilesDir(), "mpv.log").getAbsolutePath());
                mpv.setOptionString("msg-level", "all=v");
            } catch (Throwable ignored) {
            }
            applyPlayHeaders();
            observer = new MPVLib.EventObserver() {
                @Override
                public void event(int eventId) {
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) {
                        fileLoaded = true;
                        SpiderLog.log("native mpvplayer started");
                        // fix55：歌词字幕。优先走内联 lrc 转成的本地 SRT 文件（App 自己
                        // 写进 getCacheDir()，不依赖 py 的本地小服务）；只有 lrc 为空
                        // 时才用 fix52 的 subsUrl。sub-add 带 "select" 显式选中新轨，
                        // 再把 sub-visibility 打开，确保字幕可见（两条都是 mpv 标准
                        // 命令，set 的用法和换声道/改比例那几处一样）。切音质线路后
                        // FILE_LOADED 再触发，路径还在，自动重新加一次。加失败只记
                        // 日志不崩。只记 SRT 文本长度，不记路径里的敏感内容。
                        if (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0) {
                            try {
                                mpv.command(new String[]{"sub-add", currentLrcSrtPath, "select"});
                                try { mpv.command(new String[]{"set", "sub-visibility", "yes"}); } catch (Throwable ignored) {}
                                SpiderLog.log("native mpvplayer lrc srt file len=" + currentLrcSrtLen);
                            } catch (Throwable e) {
                                SpiderLog.log("native mpvplayer sub-add fail: " + e);
                            }
                        } else if (currentSubsUrl != null && currentSubsUrl.length() > 0) {
                            try {
                                mpv.command(new String[]{"sub-add", currentSubsUrl, "select"});
                                try { mpv.command(new String[]{"set", "sub-visibility", "yes"}); } catch (Throwable ignored) {}
                                SpiderLog.log("native mpvplayer subs url len=" + currentSubsUrl.length());
                            } catch (Throwable e) {
                                SpiderLog.log("native mpvplayer sub-add fail: " + e);
                            }
                        }
                        // 第 7 期 fix10：started 时也打一次 mpv 日志（失败时才打
                        // 看不到 VO 初始化和视频流信息；这轮文件已加载开始播了，
                        // 但用户说没画面，要看看到底有没有视频轨道、用什么解码）。
                        dumpMpvLog();
                        String w = prop("video-params/w");
                        String h = prop("video-params/h");
                        String vcodec = prop("video-codec");
                        String vfmt = prop("video-format");
                        String hwdec = prop("hwdec-current");
                        String acodec = prop("audio-codec");
                        SpiderLog.log("native mpvplayer video w=" + w + " h=" + h
                                + " codec=" + vcodec + " fmt=" + vfmt
                                + " hwdec=" + hwdec + " acodec=" + acodec);
                        // 第 9 期：记下视频实际宽高，视频窗口按比例改高度；
                        // 全屏按钮靠它判断宽视频还是竖视频。
                        try {
                            videoW = Integer.parseInt(w);
                            videoH = Integer.parseInt(h);
                        } catch (Throwable ignored) {
                            videoW = 0;
                            videoH = 0;
                        }
                        if (w == null || w.length() == 0 || "?".equals(w) || "0".equals(w)) {
                            SpiderLog.log("native mpvplayer video no video track w=" + w);
                            // fix56：纯音频且有歌词——force-window 已在 init 时打开，
                            // VO 会画黑帧+字幕；记一行方便确认这条路走了。有歌词
                            // 时不弹“没有视频画面”提示（那是音乐，不是视频格式问题）。
                            if (hasLyrics()) {
                                SpiderLog.log("native mpvplayer force window for audio lyrics");
                            } else {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(SpiderMpvPlayerActivity.this,
                                                "MPV 已开播但没有视频画面（可能是视频格式问题）",
                                                Toast.LENGTH_LONG).show();
                                    }
                                });
                            }
                        }
                        setButtonsEnabled(true);
                        // 第 8 期：开播了，播放按钮同步成“暂停”，控制条重新计时 4 秒隐藏。
                        // observer 回调不在主线程，改 View 必须 post 到主线程。
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                hideSpinner();
                                updatePlayBtn();
                                applyVideoAspect();
                                // 第 11 期 fix9：纯音频（没有视频轨）显示封面图，
                                // 有视频画面就藏起来；切集时每次 FILE_LOADED 都重算。
                                // fix57：纯音频且有歌词时封面+歌词同屏——封面缩到
                                // 上半区（showCoverTop），不再像 fix56 那样整个藏
                                // 起来；底部露出来显示黑底+歌词。没歌词时照旧全屏
                                // 显示封面。
                                if (videoW > 0 && videoH > 0) {
                                    hideCover();
                                } else if (hasLyrics()) {
                                    showCoverTop();
                                } else {
                                    showCover();
                                }
                                showControls();
                            }
                        });
                    }
                }

                @Override
                public void eventEndFile(int reason, int error) {
                    // 第 11 期 fix20：正常播完（EOF）自动播下一集；之前这里只处理
                    // ERROR，播完就停住了。手动切集时 loadfile 会让旧文件以 STOP
                    // 结束，不是 EOF，所以不会多跳一集；小窗里也不屏蔽。
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF) {
                        SpiderLog.log("native mpvplayer eof, auto next");
                        // observer 回调不在主线程，playNext 碰 UI（Toast/标题/选集）
                        // 必须 post 到主线程；最后一集/没有选集列表时 playNext
                        // 自己会弹提示，不用在这里特殊处理。
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!destroyed && !isFinishing()) {
                                    playNext();
                                }
                            }
                        });
                        return;
                    }
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                        SpiderLog.log("native mpvplayer fail end file error=" + error);
                        dumpMpvLog();
                        // fix58：正在播本地中继地址时失败，先退回源地址直接播一次
                        //（中继服务挂了 / 头部文件没了都可能）；源地址也失败再走
                        // 下面原有的嗅探重试。只退一次，relayBypass 防循环。
                        if (relayActive && !relayBypass && currentPlayUrl != null
                                && currentPlayUrl.length() > 0) {
                            relayBypass = true;
                            relayActive = false;
                            final String srcUrl = currentPlayUrl;
                            SpiderLog.log("native prefetch relay fail, fallback to source");
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!destroyed && !isFinishing()) {
                                        playCandidateUrl(srcUrl, 0);
                                    }
                                }
                            });
                            return;
                        }
                        // fix80f：本地代理 404 的自动重解析已临时停用——
                        // 实测它会在重解析成功后闪退（连带详情页自动重进），
                        // 根因要看崩溃堆栈。先走下面原有的嗅探/弹框，
                        // 用户点重试就是一次新的解析，不会闪退。
                        // （重试计数 retryResolveCount/retryResolveEpIndex
                        // 保留着，等堆栈确认后再决定是否恢复自动重试。）
                        // 第 7 期 fix8：第一次失败先不弹框，启动一次嗅探重试
                        //（嗅探会抓浏览器实际请求头，合并进 header 再试一次）；
                        // 嗅不到或第二次失败再弹框。最多重试一次，不循环。
                        if (!retrySniffed && currentPlayUrl != null
                                && currentPlayUrl.length() > 0) {
                            retrySniffed = true;
                            String u = currentPlayUrl.length() > 120
                                    ? currentPlayUrl.substring(0, 120) : currentPlayUrl;
                            SpiderLog.log("native mpvplayer retry sniff url=" + u);
                            // observer 回调不在主线程，嗅探 WebView 要主线程建。
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!destroyed && !isFinishing()) {
                                        startSniff(currentPlayUrl);
                                    }
                                }
                            });
                            return;
                        }
                        showFailDialog("MPV 播放出错（" + error + "）");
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
            showFailDialog("MPV 启动失败：" + e.getMessage());
        }
    }

    /** header 的 key 大小写都要认（User-Agent / user-agent 都是它）。 */
    private String findHeader(String name) {
        if (playHeaders == null) return null;
        for (Map.Entry<String, String> e : playHeaders.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    /**
     * 把当前 playHeaders 里的 User-Agent / Referer 设进 MPV（这两个是
     * 运行时可改的 option，loadfile 前重设也生效；切集、-13 嗅探重试时
     * 新 header 靠这一步生效）。没有就不设。
     */
    private void applyPlayHeaders() {
        if (mpv == null) return;
        try {
            String ua = findHeader("User-Agent");
            if (ua != null && ua.length() > 0) {
                mpv.setOptionString("user-agent", ua);
                SpiderLog.log("native mpvplayer user-agent set");
            }
            String ref = findHeader("Referer");
            if (ref != null && ref.length() > 0) {
                mpv.setOptionString("referrer", ref);
                SpiderLog.log("native mpvplayer referrer set");
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail apply headers " + e);
        }
    }

    /**
     * 第 7 期 fix10：读一个 MPV 属性，失败或 null 就记 "?"。
     * observer 回调不在主线程，getPropertyString 本身也要包住。
     */
    private String prop(String name) {
        try {
            if (mpv == null) return "?";
            String v = mpv.getPropertyString(name);
            return v == null ? "?" : v;
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /**
     * 第 7 期 fix8：把 MPV 自己的日志文件最后 40 行打进 spider-debug
     *（每行截到 200 字符；文件不存在或读失败也不崩，只打一行失败日志）。
     */
    private void dumpMpvLog() {
        try {
            File f = new File(getFilesDir(), "mpv.log");
            if (!f.exists()) {
                SpiderLog.log("native mpvplayer log dump failed no log file");
                return;
            }
            ArrayList<String> lines = new ArrayList<String>();
            BufferedReader br = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    lines.add(line);
                    if (lines.size() > 40) lines.remove(0);
                }
            } finally {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
            for (String line : lines) {
                if (line.length() > 200) line = line.substring(0, 200);
                SpiderLog.log("native mpvlog " + line);
            }
            SpiderLog.log("native mpvplayer log dumped lines=" + lines.size());
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer log dump failed " + e.getMessage());
        }
    }

    /** mpv 和 surface 都就绪才真正开播（两个条件谁后到谁触发）。 */
    private void maybeStart() {
        if (!mpvReady || !surfaceReady || mpv == null) return;
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            SpiderLog.log("native mpvplayer fail empty url");
            showFailDialog("没有可播放的链接");
            return;
        }
        // 第 7 期 fix11：详情页先进解析再建 MPV，surface 往往比 MPV 先建好——
        // surfaceCreated 触发时 mpv 还是 null，attachSurface 被跳过，之后再也没
        // 人补调，MPV 拿不到画面输出口（有声没画面）。loadfile 之前在这里补调一次，
        // 覆盖所有时序；surface 后建的情况 surfaceCreated 里已经 attach 过，
        // 这里重复 attach 同一个 surface 是无害的。
        if (surfaceReady && holder != null) {
            try {
                mpv.attachSurface(holder.getSurface());
                SpiderLog.log("native mpvplayer attach surface before loadfile");
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer fail attachSurface before loadfile " + e);
            }
        }
        // 第 11 期 fix10：surface 重建（如进小窗时 surface 销毁重建）会再调到
        // 这里；已经播起来的文件只补 attach、不再 loadfile，不然进一次小窗
        // 就从头重播。切集时 fileLoaded 已在换地址前置 false，不受影响。
        if (fileLoaded) return;
        try {
            // fix58：第一次起播也走中继地址（currentLoadUrl 在 playCandidateUrl
            // 里已经算好；这里没算好时回退到源地址，不影响旧行为）。
            String loadUrl = currentLoadUrl == null || currentLoadUrl.length() == 0
                    ? currentPlayUrl : currentLoadUrl;
            mpv.command(new String[]{"loadfile", loadUrl});
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail loadfile " + e);
            dumpMpvLog();
            showFailDialog("loadfile 失败：" + e.getMessage());
        }
    }

    /** 点播放/暂停按钮切换播放状态，按钮文字跟着变。 */
    private void togglePause() {
        if (mpv == null || !fileLoaded) return;
        try {
            paused = !paused;
            mpv.setPropertyBoolean("pause", paused);
            updatePlayBtn();
            Toast.makeText(this, paused ? "已暂停" : "继续播放", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail togglePause " + e);
        }
    }

    /** 进小窗（PiP）：API 26+ 才支持；低版本提示。第 10 期：按视频比例智能——
     * 竖屏视频就是竖屏小窗，横屏就是横屏小窗；比例钳在 [1/2.39, 2.39]（Android 限制）。 */
    private void enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (videoW > 0 && videoH > 0) {
                    int rw = videoW;
                    int rh = videoH;
                    double ratio = rw / (double) rh;
                    if (ratio < 1.0 / 2.39) {
                        rw = 100;
                        rh = 239;
                    } else if (ratio > 2.39) {
                        rw = 239;
                        rh = 100;
                    }
                    PictureInPictureParams params = new PictureInPictureParams.Builder()
                            .setAspectRatio(new Rational(rw, rh)).build();
                    enterPictureInPictureMode(params);
                    SpiderLog.log("native mpvplayer pip aspect=" + rw + ":" + rh);
                } else {
                    enterPictureInPictureMode();
                    SpiderLog.log("native mpvplayer pip aspect=unknown");
                }
                SpiderLog.log("native mpvplayer pip enter");
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer pip enter fail " + e);
                Toast.makeText(this, "进小窗失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "当前系统不支持小窗", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 第 9 期：下面详情区（信息 / 线路 / 选集横排 / 简介）——第 11 期 fix8 改成这个顺序。
    // ---------------------------------------------------------------------------------------------

    /** 建下面详情区：ScrollView 里依次是信息行、线路、选集横排、简介；没数据就整区隐藏。 */
    private void buildDetailSections() {
        detailScroll = new ScrollView(this);
        detailScroll.setBackgroundColor(theme.bg);
        detailInner = new LinearLayout(this);
        detailInner.setOrientation(LinearLayout.VERTICAL);
        detailInner.setPadding(dp(12), dp(4), dp(12), dp(12));
        detailScroll.addView(detailInner, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(detailScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // 选集区：标题 + 横向滚动行 + 行尾固定“更多”按钮
        epsSection = new LinearLayout(this);
        epsSection.setOrientation(LinearLayout.VERTICAL);
        epsTitle = makeSectionTitle("选集");
        epsSection.addView(epsTitle);
        LinearLayout epsBar = new LinearLayout(this);
        epsBar.setOrientation(LinearLayout.HORIZONTAL);
        epsBar.setGravity(Gravity.CENTER_VERTICAL);
        epsScroll = new HorizontalScrollView(this);
        epsScroll.setHorizontalScrollBarEnabled(false);
        epsRow = new LinearLayout(this);
        epsRow.setOrientation(LinearLayout.HORIZONTAL);
        epsRow.setPadding(0, dp(2), 0, dp(2));
        epsScroll.addView(epsRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        epsBar.addView(epsScroll, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        // 第 11 期 fix9：“更多”入口看不见的根因——之前“全部”按钮是滚动行里
        // 的最后一个子项，集一多就被滚出屏幕右边；renderEpsGrid 还会自动滚到
        // 当前集（一般在中间），按钮更到不了眼前；滚动条又关了，连个提示都没有。
        // 现在把它放滚动条外面固定在行尾，不管怎么滑都在这儿，点开带搜索的全集抽屉。
        btnEpsMore = new Button(this);
        btnEpsMore.setText("更多");
        btnEpsMore.setTextSize(13);
        btnEpsMore.setAllCaps(false);
        btnEpsMore.setMinWidth(dp(56));
        btnEpsMore.setPadding(dp(10), dp(6), dp(10), dp(6));
        btnEpsMore.setMaxLines(1);
        btnEpsMore.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, theme.accent, 16));
        btnEpsMore.setTextColor(theme.accent);
        btnEpsMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEpisodesDrawer();
            }
        });
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        moreLp.leftMargin = dp(8);
        epsBar.addView(btnEpsMore, moreLp);
        epsSection.addView(epsBar);

        // 线路区：标题 + 横向线路 chips
        srcSection = new LinearLayout(this);
        srcSection.setOrientation(LinearLayout.VERTICAL);
        srcSection.addView(makeSectionTitle("线路"));
        HorizontalScrollView srcScroll = new HorizontalScrollView(this);
        srcScroll.setHorizontalScrollBarEnabled(false);
        srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcRow.setPadding(0, dp(2), 0, dp(2));
        srcScroll.addView(srcRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        srcSection.addView(srcScroll);

        // 简介区
        descSection = new LinearLayout(this);
        descSection.setOrientation(LinearLayout.VERTICAL);
        descSection.addView(makeSectionTitle("简介"));
        tvDesc = new TextView(this);
        tvDesc.setTextSize(13);
        tvDesc.setTextColor(theme.textSub);
        tvDesc.setLineSpacing(0, 1.3f);
        descSection.addView(tvDesc);

        // 信息行：地区 / 年份 / 导演 / 演员（有值才显示）
        infoSection = new LinearLayout(this);
        infoSection.setOrientation(LinearLayout.VERTICAL);
        infoSection.setPadding(0, dp(8), 0, 0);

        // 第 11 期 fix8：顺序改成信息 → 线路 → 选集 → 简介。
        detailInner.addView(infoSection);
        detailInner.addView(makeDivider());
        detailInner.addView(srcSection);
        detailInner.addView(makeDivider());
        detailInner.addView(epsSection);
        detailInner.addView(makeDivider());
        detailInner.addView(descSection);

        renderEpsGrid();
        renderSrcRow();
        renderDescInfo();
    }

    /** 分区标题：15sp 加粗，主题文字色。 */
    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(theme.text);
        try {
            tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } catch (Throwable ignored) {
        }
        tv.setPadding(0, dp(10), 0, dp(6));
        return tv;
    }

    /** 分区间细分隔线（主题边框色）。 */
    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(theme.border);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(10);
        v.setLayoutParams(lp);
        return v;
    }

    /** 选集横排（第 11 期 fix8）：横向滚动行 + 尾部“全部”按钮；当前集高亮，
     * 点哪集跳哪集；渲染完滚到当前集可见；没有剧集信息就整区隐藏。 */
    private void renderEpsGrid() {
        if (epsScroll == null || epsRow == null || epsSection == null) return;
        epsRow.removeAllViews();
        if (eps == null || eps.isEmpty()) {
            epsSection.setVisibility(View.GONE);
            return;
        }
        epsSection.setVisibility(View.VISIBLE);
        if (epsTitle != null) epsTitle.setText("选集 (" + eps.size() + ")");
        for (int i = 0; i < eps.size(); i++) {
            final int idx = i;
            SpiderHelper.Episode ep = eps.get(i);
            Button b = new Button(this);
            b.setText(ep == null || ep.name == null ? "" : ep.name);
            b.setTextSize(13);
            b.setAllCaps(false);
            b.setMinWidth(dp(56));
            b.setPadding(dp(10), dp(6), dp(10), dp(6));
            b.setMaxLines(1);
            b.setEllipsize(TextUtils.TruncateAt.END);
            boolean cur = idx == epIndex;
            b.setBackground(cur ? SpiderTheme.chipOn(this, theme)
                    : SpiderTheme.chipOff(this, theme));
            b.setTextColor(cur ? theme.accentText : theme.text);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    playEpisode(idx);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = dp(8);
            epsRow.addView(b, lp);
        }
        // 第 11 期 fix9：旧“全部”按钮已删——它在滚动行尾，集多时滚出屏幕看不见；
        // 现在行尾固定了一个“更多”按钮（buildDetailSections 里建的），点开同一个抽屉。
        // 渲染完滚到当前集可见（只滚刚好让它可见，别滚过头；越界不滚）。
        if (epIndex >= 0 && epIndex < eps.size()) {
            final View target = epsRow.getChildAt(epIndex);
            if (target != null) {
                epsScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        int left = target.getLeft();
                        int w = target.getWidth();
                        int sw = epsScroll.getWidth();
                        int curX = epsScroll.getScrollX();
                        if (left < curX) {
                            epsScroll.smoothScrollTo(left, 0);
                        } else if (left + w > curX + sw) {
                            epsScroll.smoothScrollTo(left + w - sw, 0);
                        }
                    }
                });
            }
        }
    }

    /**
     * 第 11 期 fix9：带搜索的全集抽屉（播放页本地实现）。
     * 样式照 SpiderSheet.showEpisodesSheet 的抽屉（底部弹窗、圆角卡片、把手条、
     * 同款分集 chip），但这里不动 SpiderSheet——那份抽屉详情页/老播放页也在用，
     * 改它会影响别处。顶部多一个搜索框：输集名或集号过滤分集，不匹配的隐藏，
     * 并滚到第一个匹配；不输时显示全部，打开自动滚到当前集。键盘默认不自动弹，
     * 点搜索框再输。
     */
    private void showEpisodesDrawer() {
        if (eps == null || eps.isEmpty()) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final Window w = d.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        final ScrollView sv = new ScrollView(this);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(SpiderTheme.card(this, theme, 18));
        body.setPadding(dp(16), dp(10), dp(16), dp(24));
        View handle = new View(this);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(40), dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(12);
        handle.setLayoutParams(hlp);
        handle.setBackground(SpiderTheme.rounded(this, theme.border, 2));
        body.addView(handle);
        TextView title = new TextView(this);
        title.setText("选集 (" + eps.size() + ")");
        title.setTextSize(15);
        title.setTextColor(theme.text);
        try {
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } catch (Throwable ignored) {
        }
        title.setPadding(0, dp(4), 0, dp(8));
        body.addView(title);
        // 搜索框：集名或集号，输完即滤。
        final EditText etSearch = new EditText(this);
        etSearch.setHint("输入集名或集号筛选");
        etSearch.setHintTextColor(theme.textSub);
        etSearch.setTextColor(theme.text);
        etSearch.setTextSize(13);
        etSearch.setSingleLine(true);
        etSearch.setBackground(SpiderTheme.roundedStroke(this, theme.inputBg, theme.border, 10));
        etSearch.setPadding(dp(12), dp(8), dp(12), dp(8));
        body.addView(etSearch);
        final LinearLayout flow = new LinearLayout(this);
        flow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams flowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flowLp.topMargin = dp(10);
        flow.setLayoutParams(flowLp);
        body.addView(flow);
        final int maxW = getResources().getDisplayMetrics().widthPixels - dp(64);
        final View[] currentChip = new View[1];
        buildEpisodeFlow(flow, maxW, currentChip, null, d);
        sv.addView(body);
        // 抽屉高最多 70% 屏高（照 SpiderSheet.finishSheet 的规矩）。
        int sw = getResources().getDisplayMetrics().widthPixels;
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.7f);
        sv.measure(View.MeasureSpec.makeMeasureSpec(sw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        int h = Math.min(sv.getMeasuredHeight(), maxH);
        d.setContentView(sv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        d.show();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = sw;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        }
        // 打开自动滚到当前集（和原来抽屉一样）。
        if (currentChip[0] != null) {
            final View target = currentChip[0];
            sv.post(new Runnable() {
                @Override
                public void run() {
                    scrollChipIntoView(sv, target);
                }
            });
        }
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim();
                buildEpisodeFlow(flow, maxW, currentChip, q, d);
                if (q.length() == 0) {
                    // 清空恢复全部，滚回当前集。
                    if (currentChip[0] != null) {
                        final View target = currentChip[0];
                        sv.post(new Runnable() {
                            @Override
                            public void run() {
                                scrollChipIntoView(sv, target);
                            }
                        });
                    }
                } else {
                    // 有匹配就滚到第一个匹配；没匹配什么都不做。
                    final View first = firstVisibleChip(flow);
                    if (first != null) {
                        sv.post(new Runnable() {
                            @Override
                            public void run() {
                                scrollChipIntoView(sv, first);
                            }
                        });
                    }
                }
            }
        });
        SpiderLog.log("native mpvplayer episodes drawer show count=" + eps.size());
    }

    /**
     * 按 query 建一遍分集流式行：query 为空显示全部；否则只留集名含 query
     * （不分大小写）或集号正好等于 query 的集。currentChip[0] 记下当前集的
     * chip（打开/清空搜索时定位用）。每敲一个字重建一遍（只建 TextView，
     * 没有 IO；搜索框在 flow 外面，重建不丢输入焦点）。
     */
    private void buildEpisodeFlow(LinearLayout flow, int maxW, View[] currentChip,
            String query, final Dialog d) {
        flow.removeAllViews();
        if (currentChip != null) currentChip[0] = null;
        if (eps == null) return;
        String q = query == null ? "" : query.trim().toLowerCase();
        int qNum = -1;
        if (q.length() > 0) {
            try {
                qNum = Integer.parseInt(q);
            } catch (Throwable ignored) {
            }
        }
        LinearLayout row = newFlowRow();
        int rowW = 0;
        for (int i = 0; i < eps.size(); i++) {
            SpiderHelper.Episode ep = eps.get(i);
            String name = ep == null || ep.name == null ? "" : ep.name;
            if (q.length() > 0) {
                boolean hit = name.toLowerCase().contains(q);
                if (!hit && qNum > 0 && i + 1 == qNum) hit = true;
                if (!hit) continue;
            }
            final int idx = i;
            final TextView chip = new TextView(this);
            chip.setText(name);
            chip.setTextSize(13);
            chip.setSingleLine(true);
            chip.setPadding(dp(13), dp(7), dp(13), dp(7));
            boolean on = idx == epIndex;
            if (on && currentChip != null) currentChip[0] = chip;
            chip.setBackground(on ? SpiderTheme.chipOn(this, theme) : SpiderTheme.chipOff(this, theme));
            chip.setTextColor(on ? theme.accentText : theme.textSub);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    playEpisode(idx);
                }
            });
            chip.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int w = chip.getMeasuredWidth();
            if (w > maxW) w = maxW;
            if (rowW > 0 && rowW + dp(8) + w > maxW) {
                flow.addView(row);
                row = newFlowRow();
                rowW = 0;
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (rowW > 0) lp.leftMargin = dp(8);
            lp.bottomMargin = dp(8);
            row.addView(chip, lp);
            rowW += (rowW > 0 ? dp(8) : 0) + w;
        }
        if (row.getChildCount() > 0) flow.addView(row);
    }

    /** 流式行里的第一颗 chip（搜索后就是第一个匹配）。 */
    private View firstVisibleChip(LinearLayout flow) {
        if (flow == null) return null;
        for (int i = 0; i < flow.getChildCount(); i++) {
            View row = flow.getChildAt(i);
            if (!(row instanceof ViewGroup)) continue;
            ViewGroup g = (ViewGroup) row;
            for (int j = 0; j < g.getChildCount(); j++) {
                View c = g.getChildAt(j);
                if (c.getVisibility() == View.VISIBLE) return c;
            }
        }
        return null;
    }

    /** 分集流式行（一行放不下自动换行）。 */
    private LinearLayout newFlowRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** 把目标 chip 滚到 ScrollView 可见区域里（照 SpiderSheet.scrollIntoView 的写法）。 */
    private static void scrollChipIntoView(ScrollView sv, View target) {
        if (sv == null || target == null) return;
        int y = 0;
        View v = target;
        while (v != null && v != sv) {
            y += v.getTop();
            Object parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        if (v == null) return;
        int svH = sv.getHeight();
        int curY = sv.getScrollY();
        if (y < curY) {
            sv.scrollTo(0, y);
        } else if (y + target.getHeight() > curY + svH) {
            sv.scrollTo(0, y + target.getHeight() - svH);
        }
    }

    /** 线路行：只有多条线路才显示；当前线路高亮，点一下切线路。 */
    private void renderSrcRow() {
        if (srcSection == null || srcRow == null) return;
        srcRow.removeAllViews();
        if (sources == null || sources.size() <= 1) {
            srcSection.setVisibility(View.GONE);
            return;
        }
        srcSection.setVisibility(View.VISIBLE);
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            SpiderHelper.Source s = sources.get(i);
            final TextView chip = new TextView(this);
            chip.setText(s == null || s.from == null ? "" : s.from);
            chip.setTextSize(13);
            chip.setPadding(dp(13), dp(6), dp(13), dp(6));
            chip.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            boolean cur = idx == srcIdx;
            chip.setBackground(cur ? SpiderTheme.chipOn(this, theme)
                    : SpiderTheme.chipOff(this, theme));
            chip.setTextColor(cur ? theme.accentText : theme.textSub);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchLine(idx);
                }
            });
            srcRow.addView(chip);
        }
    }

    /** 切线路：换该源的剧集列表，从第 1 集重新解析播放。 */
    private void switchLine(int idx) {
        if (sources == null || idx < 0 || idx >= sources.size()) return;
        if (idx == srcIdx) return;
        SpiderHelper.Source src = sources.get(idx);
        if (src == null || src.eps == null || src.eps.isEmpty()) {
            Toast.makeText(this, "这条线路没有剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        srcIdx = idx;
        flag = src.from == null ? "" : src.from;
        // fix53：换源了，旧一集的音质线路作废；新解析成功后 notePlayLines 会重新记。
        qualityLines = new ArrayList<SpiderHelper.PlayLine>();
        qualityIdx = 0;
        // fix55：换源了，旧一集的歌词也作废（临时 SRT 路径和 subsUrl 一起清掉，
        // 避免 FILE_LOADED 在新解析完成前把旧歌词重新加上）。
        if (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0) {
            try { new File(currentLrcSrtPath).delete(); } catch (Throwable ignored) {}
        }
        currentLrcSrtPath = "";
        currentLrcSrtLen = 0;
        currentSubsUrl = "";
        currentLrc = "";
        eps = new ArrayList<SpiderHelper.Episode>(src.eps);
        epIndex = 0;
        epName = eps.get(0).name == null ? "" : eps.get(0).name;
        updateTitle();
        renderSrcRow();
        renderEpsGrid();
        SpiderLog.log("native mpvplayer switch line=" + flag + " eps=" + eps.size());
        resolveEpisode(eps.get(0).url, 0);
    }

    /** 简介 + 信息行：没数据就整区隐藏。 */
    private void renderDescInfo() {
        if (descSection != null) {
            if (vodContent != null && vodContent.length() > 0) {
                descSection.setVisibility(View.VISIBLE);
                // 第 11 期 fix11：和详情页一样，简介先去 HTML 标签再显示。
                if (tvDesc != null) tvDesc.setText(SpiderHelper.stripHtml(vodContent));
            } else {
                descSection.setVisibility(View.GONE);
            }
        }
        if (infoSection != null) {
            infoSection.removeAllViews();
            addInfoRow(infoSection, "地区", vodArea);
            addInfoRow(infoSection, "年份", vodYear);
            addInfoRow(infoSection, "导演", vodDirector);
            addInfoRow(infoSection, "演员", vodActor);
            infoSection.setVisibility(infoSection.getChildCount() > 0
                    ? View.VISIBLE : View.GONE);
        }
    }

    private void addInfoRow(LinearLayout parent, String label, String val) {
        if (val == null || val.length() == 0) return;
        TextView tv = new TextView(this);
        tv.setText(label + "：" + val);
        tv.setTextSize(13);
        tv.setTextColor(theme.textSub);
        tv.setPadding(0, dp(2), 0, dp(2));
        parent.addView(tv);
    }

    /** 默认视频窗口高：屏宽 16:9。 */
    private int defaultVideoHeight() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return w * 9 / 16;
    }

    /** 按视频实际比例改视频窗口高（夹在 200dp 到屏高 60% 之间）；全屏/小窗时铺满。 */
    private void applyVideoAspect() {
        if (videoBox == null) return;
        ViewGroup.LayoutParams lp = videoBox.getLayoutParams();
        if (lp == null) return;
        if (fullscreenMode != 0 || isPipNow()) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            videoBox.setLayoutParams(lp);
        } else {
            int w = getResources().getDisplayMetrics().widthPixels;
            int h = defaultVideoHeight();
            if (videoW > 0 && videoH > 0) {
                h = (int) (w * (videoH / (double) videoW));
                int minH = dp(200);
                int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.6);
                if (h < minH) h = minH;
                if (h > maxH) h = maxH;
            }
            lp.height = h;
            videoBox.setLayoutParams(lp);
        }
        // 第 11 期 fix9：窗口尺寸刚改完、还没量好，post 到布局完成后再按视频
        // 比例定 surface 尺寸（全屏/小窗/转屏/换集都走这里，全覆盖）。
        if (videoBox != null) {
            videoBox.post(new Runnable() {
                @Override
                public void run() {
                    layoutSurfaceToVideoAspect();
                }
            });
        }
    }

    /**
     * 第 11 期 fix9：全屏/小窗视频被压扁的根因。
     * 之前 videoBox 全屏/小窗时宽高都是 MATCH_PARENT，SurfaceView 跟着铺满
     * 整个窗口；MPV 的画面就按窗口比例拉伸——16:9 的视频在 2400x1080（2.22:1）
     * 的横屏全屏里被横向拉扁，竖视频在小窗里也一样（小窗窗口比例由系统定，
     * 不等于视频比例时同样拉伸）。normal 模式也有同款问题：窗口高被夹在
     * 200dp~屏高 60% 之间，夹住的那一刻窗口比例就不等于视频比例了。
     * 修法：videoBox 继续铺满窗口当黑底，SurfaceView 本身按视频真实宽高比
     * 取窗口里能放下的最大矩形、居中；宁可留黑边，绝不拉伸。MPV 再怎么往
     * surface 里画，surface 本身就是视频比例，画面不可能变形。
     * 还没拿到视频尺寸（videoW/H 为 0）时保持铺满，等 FILE_LOADED 再调一次。
     */
    private void layoutSurfaceToVideoAspect() {
        if (videoBox == null || surfaceView == null) return;
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp == null) return;
        // 第 11 期 fix11（已证伪：2026-11-30 用户用 #58 包测过，小窗仍是一半）：
        // 它以为根因是 surface 被定成旧尺寸固定像素、改回 MATCH_PARENT 就好；
        // 但 View 尺寸对了、VO 的渲染窗口还是旧的大尺寸，帧照样只画一半。
        // 真修在 onPictureInPictureModeChanged 的延迟重 attach（见下）。
        // fix12：小窗只剩一半，fix11 没修对——它只改了 View 的布局尺寸
        // （MATCH_PARENT），但 MPV 的 VO 拿着的还是进小窗前那个大 surface
        // 的尺寸在画：View 变小了、VO 的渲染窗口没变，帧只画在 surface 下半截。
        // 只改 View 尺寸修不了 VO，必须让 MPV 按小窗尺寸重新协商——见
        // onPictureInPictureModeChanged 里的 500ms 延迟重 attach。这里只管
        // View 摆法：小窗 surface 回 MATCH_PARENT 跟着 videoBox 走
        // （enterPip 已按视频比例定好小窗窗口比例）；keepaspect 按档位来，
        // 全框档位下小窗也拉满（applyAspectMode 里设）。
        if (isPipNow()) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.gravity != Gravity.CENTER) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
            return;
        }
        // fix12：全框档位 surface 直接铺满 videoBox（MPV 的 keepaspect=no
        // 负责拉伸，视频拉满窗口）。
        if (aspectMode == ASPECT_FILL) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.gravity != Gravity.CENTER) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
            return;
        }
        // 目标比例：强制档位用强制比，自动档用视频原始比；还没拿到视频尺寸时铺满。
        double targetRatio = -1;
        if (aspectMode == ASPECT_4_3) {
            targetRatio = 4.0 / 3.0;
        } else if (aspectMode == ASPECT_16_9) {
            targetRatio = 16.0 / 9.0;
        } else if (videoW > 0 && videoH > 0) {
            targetRatio = videoW / (double) videoH;
        }
        if (targetRatio <= 0) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
            return;
        }
        int bw = videoBox.getWidth();
        int bh = videoBox.getHeight();
        if (bw <= 0 || bh <= 0) return;
        int sw = bw;
        int sh = (int) (bw / targetRatio);
        if (sh > bh) {
            sh = bh;
            sw = (int) (bh * targetRatio);
        }
        if (lp.width != sw || lp.height != sh) {
            lp.width = sw;
            lp.height = sh;
            lp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(lp);
        }
    }

    /**
     * fix56：当前这集有没有歌词字幕（内联 lrc 转的本地 SRT，或外挂 subs）。
     * 纯音频时用它决定：记 force-window 日志、封面缩到上半区（fix57）、
     * 不弹“没有视频画面”的提示。
     */
    private boolean hasLyrics() {
        return (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0)
                || (currentSubsUrl != null && currentSubsUrl.length() > 0);
    }

    /**
     * 第 11 期 fix9：纯音频时在画面中央显示封面图（详情页传的 poster）。
     * 用现成的 PosterLoader（异步下载 + 内存缓存，和列表/详情页同一套）：
     * 没图（poster 为空）直接返回，保持黑屏；下载失败它自己把图藏起来
     * （INVISIBLE），不闪退、不弹错；音频继续正常播。
     */
    private void showCover() {
        if (ivCover == null) return;
        if (posterUrl == null || posterUrl.length() == 0) return;
        // fix57：上集可能是 showCoverTop() 留下的半区尺寸，切集时先恢复全屏尺寸。
        ivCover.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        PosterLoader.loadInto(ivCover, posterUrl);
    }

    /**
     * fix57：纯音频且有歌词时，封面+歌词同屏——封面不再整个藏起来，
     * 而是缩小到 videoBox 上半区（高约 55%，顶部对齐、宽度铺满），
     * 底部约 45% 露出来显示黑底+歌词（MPV 字幕默认底部居中，正好
     * 落在露出的区域）。封面图来源不变（还是 posterUrl + PosterLoader，
     * 只改尺寸和位置）；没图时 loadInto 自己把图藏起来。
     */
    private void showCoverTop() {
        if (ivCover == null) return;
        if (posterUrl == null || posterUrl.length() == 0) return;
        int boxH = videoBoxHeight();
        int coverH = (int) (boxH * 0.55);
        if (coverH <= 0) coverH = defaultVideoHeight() / 2;
        ivCover.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, coverH,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        PosterLoader.loadInto(ivCover, posterUrl);
    }

    /**
     * fix57：videoBox 当前高度（像素）。优先读 layoutParams 的 height
     * （applyVideoAspect() 刚改过的值立即生效，getHeight() 要等下一次
     * layout 才更新）；全屏/小窗时 height 是 MATCH_PARENT（-1），再读
     * 已布局的高度；最后退回默认 16:9。
     */
    private int videoBoxHeight() {
        if (videoBox == null) return defaultVideoHeight();
        ViewGroup.LayoutParams lp = videoBox.getLayoutParams();
        if (lp != null && lp.height > 0) return lp.height;
        int h = videoBox.getHeight();
        if (h > 0) return h;
        return defaultVideoHeight();
    }

    /** 有视频画面时把封面藏起来（切集时 FILE_LOADED 会重算）。 */
    private void hideCover() {
        if (ivCover != null) ivCover.setVisibility(View.GONE);
    }

    /** 下一集：同源下一集，没有就提示；切集走 playEpisode。 */
    private void playNext() {
        if (eps == null || eps.size() == 0) {
            Toast.makeText(this, "没有选集列表", Toast.LENGTH_SHORT).show();
            return;
        }
        if (epIndex + 1 >= eps.size()) {
            Toast.makeText(this, "已经是最后一集", Toast.LENGTH_SHORT).show();
            return;
        }
        playEpisode(epIndex + 1);
    }

    /** 跳到指定集：和 playNext 同一条路（换集 → 重新取播放地址 → 播）。
     *  预取命中：要切的集正好是刚预取好的下一集，直接用缓存的地址，
     *  照常走 playCandidateUrl（直链直接播、parse==1 该嗅探还嗅探），秒播。 */
    private void playEpisode(int index) {
        if (resolving) return;
        if (eps == null || eps.size() == 0) {
            Toast.makeText(this, "没有选集列表", Toast.LENGTH_SHORT).show();
            return;
        }
        if (index < 0 || index >= eps.size()) {
            Toast.makeText(this, "没有这一集", Toast.LENGTH_SHORT).show();
            return;
        }
        if (index == epIndex && fileLoaded) {
            // 点的就是正在播的这集，不用重播
            return;
        }
        SpiderHelper.Episode ep = eps.get(index);
        if (ep == null || ep.url == null || ep.url.length() == 0) {
            Toast.makeText(this, "这一集没有地址", Toast.LENGTH_SHORT).show();
            return;
        }
        epName = ep.name == null ? "" : ep.name;
        epIndex = index;
        // fix58：换集了，中继失败标志清零（上一集的中继失败不影响这集）。
        relayBypass = false;
        updateTitle();
        renderEpsGrid();
        SpiderLog.log("native mpvplayer jump idx=" + index + " ep=" + epName);
        // 预取命中：直接用缓存的地址，照常走 playCandidateUrl。
        if (prefetchedEpIndex == index && prefetchedPlayInfo != null
                && prefetchedPlayInfo.url != null && prefetchedPlayInfo.url.length() > 0) {
            SpiderHelper.PlayInfo info = prefetchedPlayInfo;
            prefetchedEpIndex = -1;
            prefetchedPlayInfo = null;
            playHeaders = info.headers == null
                    ? new HashMap<String, String>() : info.headers;
            epUrl = ep.url;
            currentPlayUrl = info.url;
            notePlayLyrics(info);
            notePlayLines(info);
            retrySniffed = false;
            playCandidateUrl(info.url, info.parse);
            prefetchNextEpisode();
            // fix58：滑动窗口也跟着滑到新一集。
            updateHeadWindow();
            return;
        }
        // 换到别的集了，旧的预取作废。
        prefetchedEpIndex = -1;
        prefetchedPlayInfo = null;
        resolveEpisode(ep.url, index);
    }

    // ---------------------------------------------------------------------------------------------
    // 失败 / 换播放器选择框（四个选项都是一组，标题和事后是否关本页不同）
    // ---------------------------------------------------------------------------------------------

    /** 失败时弹一次：内置播放 / 网页播放 / 外部播放器 / 知道了。选完关本页。 */
    private void showFailDialog(final String reason) {
        hideSpinner();
        showPlayerChoiceDialog("MPV 播不了", reason + "\n换个播放器试试？", true);
    }

    /**
     * 第 9 期 fix1：视频信息框（TVBox 式）。现场从 MPV 属性读：分辨率、
     * 编码、格式、帧率、硬解、音频编码、声道、采样率、码率、时长、链接。
     * 每个读数都走 prop()/propDouble()（自带 try/catch，读不到是 "?" 或 -1），
     * 弹框不暂停播放；信息按钮属于控制条，小窗时跟着控制条一起藏。
     */
    private void showVideoInfoDialog() {
        if (infoDialogShown || destroyed || isFinishing()) return;
        infoDialogShown = true;
        String w = prop("video-params/w");
        String h = prop("video-params/h");
        String res = ("?".equals(w) || "?".equals(h)) ? "?" : w + " × " + h;
        double fps = propDouble("container-fps");
        if (fps < 0) fps = propDouble("estimated-vf-fps");
        String fpsStr = fps < 0 ? "?"
                : String.valueOf(Math.round(fps * 100.0) / 100.0);
        double dur = propDouble("duration");
        String durStr = dur < 0 ? "?" : (dur == 0 ? "直播" : fmtTime(dur));
        String url = currentPlayUrl == null ? "" : currentPlayUrl;
        if (url.length() > 300) url = url.substring(0, 300) + "…";
        StringBuilder sb = new StringBuilder();
        sb.append("分辨率：").append(res).append("\n");
        sb.append("视频编码：").append(prop("video-codec")).append("\n");
        sb.append("视频格式：").append(prop("video-format")).append("\n");
        sb.append("帧率：").append(fpsStr).append("\n");
        sb.append("硬解：").append(prop("hwdec-current")).append("\n");
        sb.append("音频编码：").append(prop("audio-codec")).append("\n");
        sb.append("声道：").append(prop("audio-params/channel-count")).append("\n");
        sb.append("采样率：").append(prop("audio-params/samplerate")).append("\n");
        sb.append("视频码率：").append(fmtBitrate(propDouble("video-bitrate"))).append("\n");
        sb.append("音频码率：").append(fmtBitrate(propDouble("audio-bitrate"))).append("\n");
        sb.append("时长：").append(durStr).append("\n");
        sb.append("链接：").append(url.length() == 0 ? "?" : url);
        SpiderLog.log("native mpvplayer info dialog");
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("视频信息");
        b.setMessage(sb.toString());
        b.setPositiveButton("知道了", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                // 只关框，不动播放。
            }
        });
        b.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                infoDialogShown = false;
            }
        });
        try {
            b.show();
        } catch (Throwable e) {
            infoDialogShown = false;
            SpiderLog.log("native mpvplayer fail info dialog show " + e);
        }
    }

    /** 码率（bps）→ "1234 kbps"，读不到显示 "?"。 */
    private static String fmtBitrate(double bps) {
        if (bps < 0 || Double.isNaN(bps)) return "?";
        long kbps = Math.round(bps / 1000.0);
        return kbps + " kbps";
    }

    // ---------------------------------------------------------------------------------------------
    // 第 10 期：⚙ 设置弹窗（清晰度 / 声道 / 倍速 / 下一集 / 查看信息 / 换播放器 / 后台播放）
    // ---------------------------------------------------------------------------------------------

    /** MPV 里的一条音轨（track-list 里 type=audio 的项）。 */
    private static class AudioTrack {
        int id;
        String label;
    }

    /** ⚙ 设置弹窗：每次点开时动态生成条目（带当前值）；不暂停播放。 */
    private void showSettingsDialog() {
        if (settingsShown || destroyed || isFinishing()) return;
        settingsShown = true;
        String quality = "仅一个";
        if (qualityLines != null && qualityLines.size() > 1) {
            SpiderHelper.PlayLine ln = (qualityIdx >= 0 && qualityIdx < qualityLines.size())
                    ? qualityLines.get(qualityIdx) : null;
            quality = (ln != null && ln.label != null && ln.label.length() > 0) ? ln.label : "多音质";
        } else if (sources != null && sources.size() > 1) {
            quality = flag != null && flag.length() > 0 ? flag : "多线路";
        }
        String audio = currentAudioTrackName();
        // fix71：纯音频时多一项“进入音乐播放器”（放最后，前面 7 项下标不动）。
        final boolean showMusic = isAudioOnly();
        ArrayList<String> itemList = new ArrayList<String>();
        itemList.add("清晰度：" + quality);
        itemList.add("声道：" + audio);
        itemList.add("倍速：" + SPEED_LABELS[speedIdx]);
        itemList.add("下一集");
        itemList.add("查看信息");
        itemList.add("换播放器");
        itemList.add("后台播放");
        if (showMusic) itemList.add("进入音乐播放器");
        final String[] items = itemList.toArray(new String[itemList.size()]);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("播放设置");
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (which == 0) {
                    showQualityDialog();
                } else if (which == 1) {
                    showAudioDialog();
                } else if (which == 2) {
                    showSpeedDialog();
                } else if (which == 3) {
                    playNext();
                } else if (which == 4) {
                    showVideoInfoDialog();
                } else if (which == 5) {
                    showSwitchDialog();
                } else if (which == 6) {
                    startBackground();
                } else if (which == 7 && showMusic) {
                    enterMusicPlayer();
                }
            }
        });
        b.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                settingsShown = false;
            }
        });
        try {
            b.show();
        } catch (Throwable e) {
            settingsShown = false;
            SpiderLog.log("native mpvplayer fail settings dialog show " + e);
        }
    }

    // fix71：纯音频（没有视频轨）。videoW/videoH 是 FILE_LOADED 时读的
    // video-params/w、h，音频文件读不到就是 0；fileLoaded 保证是当前这集的。
    private boolean isAudioOnly() {
        return fileLoaded && videoW <= 0 && videoH <= 0;
    }

    // fix71：进入音乐播放器。只在纯音频时出现在 ⚙ 里。取当前歌的信息
    // （歌名、封面、源地址、lrc 原文），直接调 MusicUiManager.open()；
    // 不经过 8084 桥（已在 App 内）。播放列表只传当前这一首——其它集没有
    // 直链，对话框切歌时又不认 playlist 项自带的直链（走 requireMedia，
    // 宿主里基本失败），传完整歌单也没用，上一首/下一首可能失败。
    // 顺序：先确认前台 Activity（open() 在它为 null 时静默 return）、
    // 再复用桥的 MusicUiManager 实例（绝不另 new 第二个，否则叠两层
    // 对话框）、再停 MPV（对话框自己会播这首歌，双声不行）、最后打开
    // 对话框。open 抛错时把 MPV 恢复（别留静默）。对话框关掉后 MPV
    // 不自动续播（paused 保持 true，onResume 只恢复 pausedByLifecycle）。
    private void enterMusicPlayer() {
        String url = (currentPlayUrl != null && currentPlayUrl.length() > 0)
                ? currentPlayUrl
                : ((currentLoadUrl != null && currentLoadUrl.length() > 0)
                        ? currentLoadUrl : playUrl);
        if (url == null || url.length() == 0) {
            Toast.makeText(this, "没有可播的地址", Toast.LENGTH_SHORT).show();
            return;
        }
        String songTitle = (epName != null && epName.length() > 0) ? epName : title;
        if (songTitle == null) songTitle = "";
        String cover = posterUrl != null ? posterUrl : "";
        String lrc = stripLrcTags(currentLrc);
        if (SpiderDialogBridge.getForegroundActivity() == null) {
            SpiderLog.log("native mpvplayer enter music player fail: no foreground activity");
            Toast.makeText(this, "音乐播放器打不开：前台 Activity 为空", Toast.LENGTH_SHORT).show();
            return;
        }
        MusicUiManager mgr = MusicBridgeServer.getMusicUiManager();
        if (mgr == null) {
            SpiderLog.log("native mpvplayer enter music player fail: MusicUiManager not initialized");
            Toast.makeText(this, "音乐播放器未初始化", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean pausedHere = false;
        try {
            if (mpv != null && fileLoaded && !paused) {
                paused = true;
                mpv.setPropertyBoolean("pause", true);
                updatePlayBtn();
                pausedHere = true;
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail pause for music player " + e);
        }
        // 切歌解析：把本详情页的解析能力交给音乐播放器。否则切歌时 requireMedia
        // 找不到 MediaProvider，只能走 127.0.0.1:1988（本机根本没这个服务）和网易 API，
        // kw:/qs_ 这类集地址解析不出来，切歌就失败。每次进播放器都重新设一次，
        // 换了源/详情页也不用旧的解析器。只抓 siteKey/flag 和 Application Context，
        // 不持有 Activity（requireMedia 在后台线程调，Activity 可能已经销毁）。
        final String resolveSiteKey = siteKey;
        final String resolveFlag = flag;
        final Context appCtx = getApplicationContext();
        mgr.setMediaProvider(new MusicUiManager.MediaProvider() {
            @Override
            public String[] fetchMedia(String epUrl) {
                try {
                    if (epUrl == null || epUrl.length() == 0) return new String[]{"", ""};
                    SiteApi api = SpiderHelper.getApi(appCtx);
                    if (api == null) {
                        SpiderLog.log("native music fetchMedia fail: SiteApi null ep=" + epUrl);
                        return new String[]{"", ""};
                    }
                    String json = api.playerContent(resolveSiteKey, resolveFlag, epUrl, "[]");
                    SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
                    if (info == null || info.url == null || info.url.length() == 0) {
                        SpiderLog.log("native music fetchMedia empty ep=" + epUrl);
                        return new String[]{"", ""};
                    }
                    // 歌词是标准 LRC 文本（[mm:ss.xx]），和播放器 parseLRC 要的格式一致；
                    // 汽水/落雪的 lrc 带 <ms,dur> 逐字标签，先去掉，和当前这首的处理一样。
                    String lrcOut = (info.lrc == null) ? "" : stripLrcTags(info.lrc);
                    SpiderLog.log("native music fetchMedia ok ep=" + epUrl
                            + " urlLen=" + info.url.length() + " lrcLen=" + lrcOut.length()
                            + " parse=" + info.parse);
                    // fix79：切歌后这首的头（Referer/User-Agent）也换新，
                    // 否则拦截还是拿上一首的头去拉新 URL。
                    try { mgr.setAudioHeaders(info.url, info.headers); } catch (Throwable ignored) {}
                    return new String[]{info.url, lrcOut};
                } catch (Throwable t) {
                    SpiderLog.log("native music fetchMedia fail: " + t);
                    return new String[]{"", ""};
                }
            }
        });
        try {
            // 歌单 = 详情页全部分集，不只当前一首；否则播放器里只有 1 首，没法切歌。
            // 每项的 url/id 是集地址（kw:/qs_ 这类标识），切歌时 requireMedia 拿它
            // 走上面这个 MediaProvider 解析出直链 + 歌词，不是直接播这个地址。
            JSONArray playlist = new JSONArray();
            int startIdx = 0;
            if (eps != null && !eps.isEmpty()) {
                for (int i = 0; i < eps.size(); i++) {
                    SpiderHelper.Episode ep = eps.get(i);
                    if (ep == null || ep.url == null || ep.url.length() == 0) continue;
                    JSONObject item = new JSONObject();
                    item.put("title", ep.name != null ? ep.name : "");
                    item.put("cover", cover);
                    item.put("url", ep.url);
                    item.put("id", ep.url);
                    if (i == epIndex) startIdx = playlist.length();
                    playlist.put(item);
                }
            }
            if (playlist.length() == 0) {
                // 没有分集列表时退回原来只传当前一首
                JSONObject item = new JSONObject();
                item.put("title", songTitle);
                item.put("cover", cover);
                item.put("url", url);
                item.put("lrc", lrc);
                playlist.put(item);
                startIdx = 0;
            }
            // fix79：进播放器先把当前这首的直链 + 头（Referer/User-Agent）
            // 交给播放器，<audio> 拉流时拦截器拿这个头去拉 CDN。
            try { mgr.setAudioHeaders(url, playHeaders); } catch (Throwable ignored) {}
            mgr.open(songTitle, cover, url, lrc, playlist, startIdx);
            SpiderLog.log("native mpvplayer enter music player title=" + songTitle
                    + " playlist=" + playlist.length() + " start=" + startIdx);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail enter music player " + e);
            Toast.makeText(this, "进音乐播放器失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            if (pausedHere) {
                try {
                    paused = false;
                    mpv.setPropertyBoolean("pause", false);
                    updatePlayBtn();
                } catch (Throwable ignored) {}
            }
        }
    }

    // fix71：去掉 lrc 里的 <...> 逐字标签（汽水/落雪的 lrc 带 <ms,dur>，
    // 对话框会原样显示尖括号）。只去尖括号标签，不动时间戳和歌词文本。
    private static String stripLrcTags(String lrc) {
        if (lrc == null) return "";
        return lrc.replaceAll("<[^>]*>", "");
    }

    /** 清晰度 = 换线路：本集的音质线路（有就放前面）+ 全部 sources（from），当前打勾；
     *  选音质线路直接换 URL 播（不重新解析），选源线路走原来的 switchLine（换源重解析同一集）。
     *  两维同时存在时打勾只标音质线路那一维（源线路当前是哪条，下面详情区的“线路”行里看得到）。 */
    private void showQualityDialog() {
        final boolean hasQuality = qualityLines != null && qualityLines.size() > 1;
        final boolean hasSources = sources != null && sources.size() > 1;
        if (!hasQuality && !hasSources) {
            Toast.makeText(this, "只有一个清晰度", Toast.LENGTH_SHORT).show();
            return;
        }
        final int qCount = hasQuality ? qualityLines.size() : 0;
        final ArrayList<String> namesList = new ArrayList<String>();
        if (hasQuality) {
            for (int i = 0; i < qualityLines.size(); i++) {
                SpiderHelper.PlayLine ln = qualityLines.get(i);
                String label = (ln == null || ln.label == null) ? "" : ln.label;
                namesList.add(label.length() > 0 ? label : ("线路" + (i + 1)));
            }
        }
        if (hasSources) {
            for (int i = 0; i < sources.size(); i++) {
                SpiderHelper.Source s = sources.get(i);
                namesList.add((s == null || s.from == null) ? "" : s.from);
            }
        }
        final String[] names = namesList.toArray(new String[0]);
        int checked = -1;
        if (hasQuality) {
            checked = (qualityIdx >= 0 && qualityIdx < qCount) ? qualityIdx : -1;
        } else if (hasSources) {
            checked = qCount + ((srcIdx >= 0 && srcIdx < sources.size()) ? srcIdx : -1);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("清晰度");
        b.setSingleChoiceItems(names, checked, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                if (which < qCount) {
                    switchQualityLine(which);
                } else {
                    switchLine(which - qCount);
                }
            }
        });
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    /** 声道：列出 MPV track-list 里的 audio 轨道，当前 aid 打勾；选一个就 set aid。 */
    private void showAudioDialog() {
        final ArrayList<AudioTrack> tracks = listAudioTracks();
        if (tracks.size() <= 1) {
            Toast.makeText(this, "只有一个声道", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[tracks.size()];
        int checked = 0;
        int aid = currentAid();
        for (int i = 0; i < tracks.size(); i++) {
            labels[i] = tracks.get(i).label;
            if (tracks.get(i).id == aid) checked = i;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("声道");
        b.setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                AudioTrack t = tracks.get(which);
                try {
                    mpv.command(new String[]{"set", "aid", String.valueOf(t.id)});
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "声道：" + t.label, Toast.LENGTH_SHORT).show();
                    SpiderLog.log("native mpvplayer aid=" + t.id + " " + t.label);
                } catch (Throwable e) {
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "切换声道失败", Toast.LENGTH_SHORT).show();
                }
            }
        });
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    /** 倍速：单选 0.5–2.0。 */
    private void showSpeedDialog() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("倍速");
        b.setSingleChoiceItems(SPEED_LABELS, speedIdx, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                setSpeed(which);
            }
        });
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    /** 当前 MPV 音轨 id（aid 属性；读不到或 auto 就记 -1）。 */
    private int currentAid() {
        try {
            String v = prop("aid");
            return Integer.parseInt(v);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 当前音轨的名字（声道条目用）；只有一条或读不到就显示“仅一个声道”。 */
    private String currentAudioTrackName() {
        ArrayList<AudioTrack> tracks = listAudioTracks();
        if (tracks.size() <= 1) return "仅一个声道";
        int aid = currentAid();
        for (AudioTrack t : tracks) {
            if (t.id == aid) return t.label;
        }
        return tracks.get(0).label;
    }

    /** 从 MPV track-list（JSON）里取全部 audio 轨道：名字取 title → lang → codec。 */
    private ArrayList<AudioTrack> listAudioTracks() {
        ArrayList<AudioTrack> out = new ArrayList<AudioTrack>();
        try {
            String json = prop("track-list");
            if (json == null || json.length() == 0 || "?".equals(json)) return out;
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (!"audio".equals(o.optString("type"))) continue;
                int id = o.optInt("id", -1);
                if (id < 0) continue;
                String label = o.optString("title");
                if (label == null || label.length() == 0) label = o.optString("lang");
                if (label == null || label.length() == 0) label = o.optString("codec");
                if (label == null || label.length() == 0) label = "声道 " + id;
                AudioTrack t = new AudioTrack();
                t.id = id;
                t.label = label;
                out.add(t);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 「换播放器」按钮：直接弹选择框，不带错误内容；选完不关本页（返回还能继续看 MPV）。 */
    private void showSwitchDialog() {
        if (resolving) return;
        showPlayerChoiceDialog("换个播放器试试", "当前这一集换个播放器打开。", false);
    }

    private void showPlayerChoiceDialog(final String title, final String message,
            final boolean finishAfter) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (dialogShown || destroyed || isFinishing()) return;
                dialogShown = true;
                SpiderLog.log("native mpvplayer choice dialog: " + title);
                AlertDialog.Builder b = new AlertDialog.Builder(SpiderMpvPlayerActivity.this);
                b.setTitle(title);
                b.setMessage(message);
                // 第 7 期 fix8：列表式选项在用户手机上疑似点不到，改成三个
                // 显式按钮；每个按钮、取消、关闭都打日志，下轮能分清“框没弹”
                // 还是“弹了点了没反应”。
                b.setPositiveButton("内置播放", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SpiderLog.log("native mpvplayer choice pick=内置播放");
                        openBuiltinPlayer(finishAfter);
                    }
                });
                b.setNeutralButton("网页播放", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SpiderLog.log("native mpvplayer choice pick=网页播放");
                        openWebPlayer(finishAfter);
                    }
                });
                b.setNegativeButton("外部播放器", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SpiderLog.log("native mpvplayer choice pick=外部播放器");
                        openExternal(finishAfter);
                    }
                });
                // 返回键 = 知道了：和以前点“知道了”一样，关本页。
                b.setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        SpiderLog.log("native mpvplayer choice cancelled");
                        finish();
                    }
                });
                b.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        SpiderLog.log("native mpvplayer choice dismissed");
                        dialogShown = false;
                        // 返回键关掉框：按钮恢复可用（解析失败时本页还在）。
                        if (!destroyed && !isFinishing()) setButtonsEnabled(true);
                    }
                });
                try {
                    b.show();
                } catch (Throwable e) {
                    dialogShown = false;
                    SpiderLog.log("native mpvplayer fail dialog show " + e);
                }
            }
        });
    }

    /** 回老播放器：有源信息就新起一页；老播放页跳过来的直接地址没有源信息，直接关本页回去。 */
    private void openBuiltinPlayer(boolean finishAfter) {
        if (siteKey == null || siteKey.length() == 0
                || epUrl == null || epUrl.length() == 0) {
            finish();
            return;
        }
        try {
            Intent in = new Intent(this, SpiderPlayerActivity.class);
            in.putExtra("siteKey", siteKey);
            in.putExtra("flag", flag);
            in.putExtra("epUrl", epUrl);
            in.putExtra("title", title);
            in.putExtra("epName", epName);
            in.putExtra("eps", eps);
            in.putExtra("epIndex", epIndex);
            startActivity(in);
            if (finishAfter) finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开内置播放：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openWebPlayer(boolean finishAfter) {
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent in = new Intent(this, SpiderWebPlayerActivity.class);
            in.putExtra("playUrl", currentPlayUrl);
            startActivity(in);
            if (finishAfter) finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开网页播放：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openExternal(boolean finishAfter) {
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            Toast.makeText(this, "没有可打开的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent in = new Intent(Intent.ACTION_VIEW, Uri.parse(currentPlayUrl));
            startActivity(in);
            if (finishAfter) finish();
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开外部播放器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 第 8 期：TVBox 式控制界面（顶部条 + 底部进度/按钮、点画面显隐、倍速、全屏、后台）
    // ---------------------------------------------------------------------------------------------

    /** 第 10 期：内嵌图标样式——透明背景、无按钮边框、白字、左右留 8dp 触摸边距。 */
    private TextView makeIcon(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(20);
        tv.setTextColor(0xFFFFFFFF);
        tv.setBackgroundColor(0x00000000);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(36));
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        return tv;
    }

    /** 顶部标题：有集名用集名，没有用片名。 */
    private void updateTitle() {
        if (tvTitle == null) return;
        String t = epName != null && epName.length() > 0 ? epName : title;
        tvTitle.setText(t == null ? "" : t);
    }

    /** 播放/暂停图标跟着 paused 状态变；暂停时画面中央显示大 ▶，播起来就藏。 */
    private void updatePlayBtn() {
        if (icPlay != null) icPlay.setText(paused ? "▶" : "❚❚");
        if (tvCenterPlay != null) {
            tvCenterPlay.setVisibility(paused && fileLoaded ? View.VISIBLE : View.GONE);
        }
    }

    /** 读保存的比例档位（越界就回自动）。 */
    private int loadAspectMode() {
        try {
            SharedPreferences p = getSharedPreferences(SpiderTheme.PREFS,
                    Context.MODE_PRIVATE);
            int m = p.getInt("mpv_aspect_mode", ASPECT_AUTO);
            if (m < ASPECT_AUTO || m > ASPECT_FILL) m = ASPECT_AUTO;
            return m;
        } catch (Throwable ignored) {
            return ASPECT_AUTO;
        }
    }

    /** 比例按钮：自动 → 4:3 → 16:9 → 全框 → 自动；档位记下来，下次进播放页还用它。 */
    private void cycleAspectMode() {
        aspectMode = (aspectMode + 1) % ASPECT_LABELS.length;
        try {
            getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE)
                    .edit().putInt("mpv_aspect_mode", aspectMode).apply();
        } catch (Throwable ignored) {
        }
        updateAspectBtn();
        applyAspectMode();
        layoutSurfaceToVideoAspect();
        Toast.makeText(this, "比例：" + ASPECT_LABELS[aspectMode],
                Toast.LENGTH_SHORT).show();
        SpiderLog.log("native mpvplayer aspect mode=" + ASPECT_LABELS[aspectMode]);
    }

    private void updateAspectBtn() {
        if (icAspect != null) icAspect.setText(ASPECT_LABELS[aspectMode]);
    }

    /**
     * 把当前档位同时推给 MPV 和 surface 布局（两处必须一致，不然 MPV 按一个
     * 比例画、surface 按另一个比例摆，画面还是错）：
     * 自动 = video-aspect 恢复默认(-1) + keepaspect=yes，surface 按视频原始比例；
     * 4:3 / 16:9 = video-aspect 强制 + keepaspect=yes，surface 按强制比例；
     * 全框 = keepaspect=no，surface 铺满 videoBox，视频拉满窗口。
     * 运行中改用 `set` 命令（和换声道同一路）；建 MPV 时用 setOptionString。
     */
    private void applyAspectMode() {
        if (mpv == null) return;
        try {
            if (aspectMode == ASPECT_FILL) {
                mpv.command(new String[]{"set", "keepaspect", "no"});
            } else {
                mpv.command(new String[]{"set", "keepaspect", "yes"});
                if (aspectMode == ASPECT_4_3) {
                    mpv.command(new String[]{"set", "video-aspect", "4:3"});
                } else if (aspectMode == ASPECT_16_9) {
                    mpv.command(new String[]{"set", "video-aspect", "16:9"});
                } else {
                    mpv.command(new String[]{"set", "video-aspect", "-1"});
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail set aspect " + e);
        }
    }

    /** 建 MPV 时就按保存的档位设选项（setOptionString 只能在 init 之前调）。 */
    private void applyAspectModeAtInit() {
        if (mpv == null) return;
        try {
            if (aspectMode == ASPECT_FILL) {
                mpv.setOptionString("keepaspect", "no");
            } else if (aspectMode == ASPECT_4_3) {
                mpv.setOptionString("video-aspect", "4:3");
            } else if (aspectMode == ASPECT_16_9) {
                mpv.setOptionString("video-aspect", "16:9");
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail set aspect at init " + e);
        }
    }

    /** 显示全部控制条，并重新计时 4 秒自动隐藏。 */
    private void showControls() {
        // fix12：小窗里绝不能把控制条恢复出来——FILE_LOADED 回调（开播瞬间）
        // 也调这里，解析时进小窗、文件后加载会把顶栏/底栏顶回小窗画面上。
        if (isPipNow()) return;
        controlsVisible = true;
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
        scheduleAutoHide();
    }

    /** 隐藏全部控制条。 */
    private void hideControls() {
        controlsVisible = false;
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
    }

    /** 点画面切换控制条显/隐（TVBox 做法）；小窗里不切换。 */
    private void toggleControls() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            return;
        }
        if (controlsVisible) {
            handler.removeCallbacks(hideControlsRunnable);
            hideControls();
        } else {
            showControls();
        }
    }

    /** 无操作 4 秒后自动隐藏控制条。 */
    private void scheduleAutoHide() {
        handler.removeCallbacks(hideControlsRunnable);
        handler.postDelayed(hideControlsRunnable, 4000);
    }

    /** 每 500ms 轮询一次进度（time-pos / duration，都是秒）。 */
    private void updateProgress() {
        if (mpv == null || !fileLoaded) return;
        if (seekBar == null) return;
        double pos = propDouble("time-pos");
        double dur = propDouble("duration");
        if (dur > 0) lastDuration = dur;
        if (dur > 0) {
            seekBar.setEnabled(true);
            if (!seekDragging) {
                seekBar.setProgress((int) (pos / dur * 1000));
            }
            if (tvCur != null) tvCur.setText(fmtTime(pos));
            if (tvTotal != null) tvTotal.setText(fmtTime(dur));
        } else {
            // 直播流没有总时长，不让拖
            seekBar.setEnabled(false);
            if (tvCur != null) tvCur.setText(fmtTime(pos));
            if (tvTotal != null) tvTotal.setText("直播");
        }
    }

    /** 读一个 MPV double 属性，失败或 null 就记 -1。 */
    private double propDouble(String name) {
        try {
            if (mpv == null) return -1;
            Double v = mpv.getPropertyDouble(name);
            return v == null ? -1 : v.doubleValue();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 秒数 → mm:ss，超 1 小时用 hh:mm:ss。 */
    private static String fmtTime(double seconds) {
        if (seconds < 0 || Double.isNaN(seconds)) seconds = 0;
        int s = (int) seconds;
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int sec = s % 60;
        if (h > 0) return h + ":" + pad2(m) + ":" + pad2(sec);
        return pad2(m) + ":" + pad2(sec);
    }

    private static String pad2(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    /** 倍速循环：0.5 → 0.75 → 1.0 → 1.25 → 1.5 → 2.0 → 回 0.5（设置弹窗里单选也走 setSpeed）。 */
    private void cycleSpeed() {
        if (mpv == null || !fileLoaded) {
            Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
            return;
        }
        setSpeed((speedIdx + 1) % SPEEDS.length);
    }

    /** 设倍速（设置弹窗单选、cycleSpeed 都走这里）。 */
    private void setSpeed(int idx) {
        if (mpv == null || !fileLoaded) {
            Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
            return;
        }
        if (idx < 0 || idx >= SPEEDS.length) return;
        speedIdx = idx;
        double v = SPEEDS[speedIdx];
        try {
            mpv.setPropertyDouble("speed", v);
        } catch (Throwable e) {
            Toast.makeText(this, "倍速设置失败", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "倍速 " + SPEED_LABELS[speedIdx], Toast.LENGTH_SHORT).show();
        SpiderLog.log("native mpvplayer speed=" + SPEED_LABELS[speedIdx]);
    }

    /** 全屏按钮：第 9 期智能判断——宽视频旋转横屏放大，竖视频不旋转直接放大铺满。 */
    private void toggleFullscreen() {
        if (fullscreenMode != 0) {
            exitFullscreen();
            return;
        }
        if (videoW > 0 && videoH > 0 && videoH >= videoW) {
            // 竖视频：不旋转，竖屏直接放大
            fullscreenMode = 2;
            SpiderLog.log("native mpvplayer fullscreen mode=portrait-fill w=" + videoW
                    + " h=" + videoH);
        } else {
            // 宽视频（或还没拿到尺寸，默认按宽视频处理）：旋转横屏
            fullscreenMode = 1;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            SpiderLog.log("native mpvplayer fullscreen mode=landscape w=" + videoW
                    + " h=" + videoH);
        }
        applyFullscreenLayout();
    }

    /** 退出全屏：回竖屏、显示详情区和状态栏。 */
    private void exitFullscreen() {
        fullscreenMode = 0;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        applyFullscreenLayout();
        SpiderLog.log("native mpvplayer fullscreen off");
    }

    /** 按 fullscreenMode 同步状态栏、导航栏、详情区、视频窗口尺寸。 */
    private void applyFullscreenLayout() {
        if (fullscreenMode == 0) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                getWindow().setStatusBarColor(0xFF000000);
            }
            // fix11：小窗时 onConfigurationChanged 也会走进来（manifest 声明了
            // orientation|screenSize，进小窗就是一次尺寸变化），之前这里无条件
            // 把详情区和控制条重新显示，会把小窗里的画面顶掉/盖住；小窗里保持
            // 隐藏，出小窗时由 onPictureInPictureModeChanged 恢复。fits 的恢复
            // 本来就有 !inPip 保护，这里把三行一起包进来。
            // fix12：不用光看 inPip 标志位——进小窗时 onConfigurationChanged
            // 可能比 onPictureInPictureModeChanged 先到，那时标志位还是旧的
            // false；isPipNow() 再问一次系统实时状态，两边都看才保险。
            if (!isPipNow()) {
                // fix1：退全屏恢复 fitsSystemWindows，让状态栏那块内边距回来
                //（小窗里不恢复，全屏时也不抢，小窗退出时再处理）。
                setFitsSystemWindowsAll(true);
                if (detailScroll != null) detailScroll.setVisibility(View.VISIBLE);
                showControls();
            }
        } else {
            // 第 10 期：真正沉浸式全屏——藏状态栏和导航栏，播放器占满整个界面。
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            if (detailScroll != null) detailScroll.setVisibility(View.GONE);
            // fix1：关掉 fitsSystemWindows——onCreate 里设的 true 会让根布局
            // 在顶部按状态栏高度留内边距，videoBox 再怎么 MATCH_PARENT 也顶不满；
            // 再把顶栏/底栏立刻藏掉，不等 4 秒自动隐藏。
            setFitsSystemWindowsAll(false);
            hideControls();
        }
        applyVideoAspect();
    }

    /** fix1：根布局和视频窗口的 fitsSystemWindows 一起开关，并立即生效。
     * 第 11 期 fix10：全屏压扁 + 小窗无画面的根因在这里——onCreate 里
     * fits=true 时，系统把状态栏/导航栏高度以 padding 形式加在了 root（和
     * videoBox）上；只关开关不改 padding，padding 会一直留着不消失：
     * 全屏里 videoBox 上下各被顶掉一截（用户截图：2400x1080 的屏，videoBox
     * 只剩中间 674px 高一条，上下露出主题绿底；视频本身比例是对的，是窗
     * 口没铺满）；小窗里窗口本身才几百 px 高，几百 px 的 padding 一扣
     * videoBox 直接归零、画面全没。fix5 加过一次清 padding，后来在
     * fix6~fix9 的增量覆盖里丢了（现在的代码里已经没有清 padding 的行），
     * 这里补回来：关开关时把两处的 padding 一起清零（它俩本来就没设计
     * padding），开回来时 requestApplyInsets 让系统重新加上。 */
    private void setFitsSystemWindowsAll(boolean fits) {
        if (root != null) root.setFitsSystemWindows(fits);
        if (videoBox != null) videoBox.setFitsSystemWindows(fits);
        if (!fits) {
            if (root != null) root.setPadding(0, 0, 0, 0);
            if (videoBox != null) videoBox.setPadding(0, 0, 0, 0);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            if (root != null) root.requestApplyInsets();
        }
        if (root != null) root.requestLayout();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 竖屏放大模式下用户物理转横屏：改走横屏全屏；横屏全屏时转回竖屏是退出全屏
        // 的 setRequestedOrientation(PORTRAIT) 触发的，mode 已是 0，直接同步布局。
        if (fullscreenMode == 2
                && newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            fullscreenMode = 1;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            SpiderLog.log("native mpvplayer fullscreen mode=landscape (rotated) w="
                    + videoW + " h=" + videoH);
        }
        applyFullscreenLayout();
        SpiderLog.log("native mpvplayer configChanged orient=" + newConfig.orientation);
    }

    /** 小窗判断：标志位 + 系统实时状态一起看——进小窗时 onConfigurationChanged
     * 可能比 onPictureInPictureModeChanged 先到，那时标志位还是旧的 false，
     * 只看标志位会在小窗里把详情区/控制条恢复出来顶掉画面。 */
    private boolean isPipNow() {
        if (inPip) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                return isInPictureInPictureMode();
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 小窗诊断行：窗口尺寸、videoBox 尺寸、surfaceView 尺寸、surface 实际
     * 帧尺寸、inPip、视频尺寸、当前比例档位。用户说还是一半时贴这一行，
     * 一眼看出窗口/videoBox/surface 三层里哪一层没跟上。 */
    private void logPipDiag(String tag) {
        try {
            int winW = 0;
            int winH = 0;
            if (getWindow() != null && getWindow().getDecorView() != null) {
                winW = getWindow().getDecorView().getWidth();
                winH = getWindow().getDecorView().getHeight();
            }
            int boxW = videoBox == null ? -1 : videoBox.getWidth();
            int boxH = videoBox == null ? -1 : videoBox.getHeight();
            int svW = surfaceView == null ? -1 : surfaceView.getWidth();
            int svH = surfaceView == null ? -1 : surfaceView.getHeight();
            String frame = "?";
            if (holder != null) {
                android.graphics.Rect r = holder.getSurfaceFrame();
                if (r != null) frame = r.width() + "x" + r.height();
            }
            SpiderLog.log("native mpvplayer pip diag " + tag
                    + " inPip=" + inPip
                    + " win=" + winW + "x" + winH
                    + " box=" + boxW + "x" + boxH
                    + " surfView=" + svW + "x" + svH
                    + " surfFrame=" + frame
                    + " video=" + videoW + "x" + videoH
                    + " aspect=" + ASPECT_LABELS[aspectMode]);
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix15：小窗一半的真修。fix14 日志钉死：小窗稳定后窗口/videoBox/
     * SurfaceView/surface 帧四层全跟上（760x324），布局层没问题——是 MPV
     * 的 VO 还拿着挂 surface 时的旧尺寸（1080x600）在画，画进已缩小的
     * buffer 里被裁掉，只剩大约下半截。官方做法（mpv-android 的
     * BaseMPVView.surfaceChanged）：surface 尺寸一变就
     * setPropertyString("android-surface-size", "WxH")，让 VO 按新尺寸
     * 重算 viewport。已验过：libmpv 1.4.0 的 arm64 libmpv.so 里有这个
     * 选项（strings 命中 1 处），MPVLib 有 setPropertyString。只在小窗
     * 里调；不 detach、不 attach、不 loadfile（fix12 证明 detach/
     * attach 会把画面弄死）。
     */
    private void setMpvSurfaceSize(int w, int h) {
        if (mpv == null || w <= 0 || h <= 0) return;
        try {
            mpv.setPropertyString("android-surface-size", w + "x" + h);
            SpiderLog.log("native mpvplayer pip surface-size set " + w + "x" + h);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail set surface-size " + e);
        }
    }

    /**
     * fix19：小窗一半的真修（调研结论，见 APPLY_PHASE11_FIX19.md）。
     * fix15 设 android-surface-size 没用、fix16/17 的 vid 切换没用，
     * 原因都在 mpv 0.42.0 源码里钉死了：
     * - android-surface-size 只在 android_reconfig() 里读，设属性理论上
     *   应触发 VOCTRL_EXTERNAL_RESIZE，但对已建好的 VO 实测不生效；而且
     *   android_reconfig 从不重建 EGL surface（只在 VO 初始化时建一次），
     *   所以即使 reconfig 跑了也换不掉已建好的 surface 尺寸。
     * - vid 切 no/on 根本不重建 VO（player/video.c 的 reinit 只在
     *   video_out 为 NULL 时才建新 VO；uninit 只拆解码器/滤镜链，注释写
     *   明不释放 VO；同尺寸参数跳过 vo_reconfig2）——视频回来还是老尺寸，
     *   这就是“视频在但一半”。vid 切换就此作废。
     * 真正能强制 VO 重算的运行时调用是切 `vo` 属性：`vo` 选项带
     * UPDATE_VO 标志，处理器调 uninit_video_out（vo_destroy，
     * video_out=NULL），随后 reinit_video_chain 建全新 VO；新 VO 的
     * android_init 把 buffer 几何重置为窗口当前尺寸并新建对应尺寸的
     * EGL surface，选项缓存从核心配置继承已设好的 android-surface-size。
     * 这正是官方 mpv-android 在 surface 销毁/重建时做的事（surfaceDestroyed：
     * vo=null + detach；surfaceCreated：attach + 恢复 vo）——小窗里
     * surface 只改尺寸不销毁，所以那个循环从不触发；这里用 vo 切换模拟
     * 它，但全程不 detach、不 attach surface（fix12 证明那会把画面弄死）。
     * 顺序关键：先设 android-surface-size（调用点已做），再切 vo。
     * 代价：VO + 解码器完整重建，画面黑约 1-3 秒，音频链不动。
     * 全程不 detach、不 attach surface。
     */
    private void switchVoForPip(int w, int h) {
        if (mpv == null || w <= 0 || h <= 0) return;
        String setBack = "?";
        String dw = "?";
        String dh = "?";
        try {
            setBack = mpv.getPropertyString("android-surface-size");
            if (setBack == null) setBack = "?";
        } catch (Throwable ignored) {
            setBack = "fail";
        }
        try {
            dw = String.valueOf(mpv.getPropertyInt("dwidth"));
        } catch (Throwable ignored) {
            dw = "fail";
        }
        try {
            dh = String.valueOf(mpv.getPropertyInt("dheight"));
        } catch (Throwable ignored) {
            dh = "fail";
        }
        SpiderLog.log("native mpvplayer pip surface-size check set=" + setBack
                + " dw=" + dw + " dh=" + dh + " want=" + w + "x" + h);
        int dwInt = -1;
        int dhInt = -1;
        try {
            dwInt = Integer.parseInt(dw);
        } catch (Throwable ignored) {
        }
        try {
            dhInt = Integer.parseInt(dh);
        } catch (Throwable ignored) {
        }
        // 读不到 VO 尺寸就不猜，不切换；VO 已跟上也不用切换。
        if (dwInt < 0 || dhInt < 0) return;
        if (dwInt == w && dhInt == h) return;
        // 每种尺寸只做一次，两次尝试至少隔 800ms（窗口动画里连调不刷屏）。
        if (w == lastVoSwitchW && h == lastVoSwitchH) return;
        long now = System.currentTimeMillis();
        if (now - lastVoSwitchAtMs < 800) return;
        // 纯音频没有视频轨时不碰 vo，只记一行。
        if (!fileLoaded || videoW <= 0 || videoH <= 0) {
            SpiderLog.log("native mpvplayer pip vo switch skipped no video track");
            return;
        }
        lastVoSwitchW = w;
        lastVoSwitchH = h;
        lastVoSwitchAtMs = now;
        // 切 vo 之前先记下当前 vo 值，恢复时按原值开（一般是 gpu；读不到就回落到 gpu）。
        final String voSaved;
        String voCur = null;
        try {
            voCur = mpv.getPropertyString("vo");
        } catch (Throwable ignored) {
        }
        if (voCur != null && voCur.length() > 0) {
            voSaved = voCur;
        } else {
            voSaved = "gpu";
        }
        try {
            mpv.setPropertyString("vo", "null");
            SpiderLog.log("native mpvplayer pip vo switch off vo=" + voSaved);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail vo switch off " + e);
            return;
        }
        // 等 300ms 让 VO 拆干净：先读一次确认 VO 已销毁（dw/dh 应为 null），
        // 再把 vo 设回原值建新 VO；新 VO 按小窗尺寸建 EGL surface。1200ms 后
        // 再读一次验证新 VO 是不是跟上了小窗尺寸。
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mpv == null || destroyed) return;
                String cdw = "?";
                String cdh = "?";
                try {
                    cdw = String.valueOf(mpv.getPropertyInt("dwidth"));
                } catch (Throwable ignored) {
                    cdw = "fail";
                }
                try {
                    cdh = String.valueOf(mpv.getPropertyInt("dheight"));
                } catch (Throwable ignored) {
                    cdh = "fail";
                }
                SpiderLog.log("native mpvplayer pip vo switch confirmed off dw=" + cdw + " dh=" + cdh);
                try {
                    mpv.setPropertyString("vo", voSaved);
                    SpiderLog.log("native mpvplayer pip vo switch on vo=" + voSaved);
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer fail vo switch on " + e);
                    return;
                }
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (mpv == null || destroyed) return;
                        // 只在还处在小窗里时验证；出了小窗就不用了。
                        if (!isPipNow()) return;
                        String setBack2 = "?";
                        String dw2 = "?";
                        String dh2 = "?";
                        try {
                            setBack2 = mpv.getPropertyString("android-surface-size");
                            if (setBack2 == null) setBack2 = "?";
                        } catch (Throwable ignored) {
                            setBack2 = "fail";
                        }
                        try {
                            dw2 = String.valueOf(mpv.getPropertyInt("dwidth"));
                        } catch (Throwable ignored) {
                            dw2 = "fail";
                        }
                        try {
                            dh2 = String.valueOf(mpv.getPropertyInt("dheight"));
                        } catch (Throwable ignored) {
                            dh2 = "fail";
                        }
                        SpiderLog.log("native mpvplayer pip vo switch check set=" + setBack2
                                + " dw=" + dw2 + " dh=" + dh2 + " want=" + w + "x" + h);
                    }
                }, 1200);
            }
        }, 300);
    }

    // fix13：fix12 的 detach/attach 重挂已整段删掉——实测它把 MPV 的画面
    // 彻底弄死（进小窗后画面不动、只有声音，退出小窗回正常界面也不恢复），
    // 所以回滚到 fix11 的行为（小窗画面可能还是一半，但画面是动的、退出
    // 小窗画面正常）。小窗一半问题下轮凭 logPipDiag("enter") 的日志再查，
    // 不再动 surface。

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
            Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        inPip = isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            // fix19：进小窗重置 vo 切换记录，允许本次小窗会话做一次切换。
            lastVoSwitchW = -1;
            lastVoSwitchH = -1;
            lastVoSwitchAtMs = 0;
            // 小窗只留画面：控制条和下面详情区全藏，视频铺满
            if (topBar != null) topBar.setVisibility(View.GONE);
            if (bottomBar != null) bottomBar.setVisibility(View.GONE);
            if (detailScroll != null) detailScroll.setVisibility(View.GONE);
            // fix1：小窗里同样关掉 fitsSystemWindows，不然顶部留一截空条。
            setFitsSystemWindowsAll(false);
            applyVideoAspect();
            logPipDiag("enter");
            // 进小窗时窗口尺寸是系统随后才改的，applyVideoAspect 里
            // videoBox.post() 的回调可能跑在重布局之前、拿到旧尺寸；500ms 后
            // 按最终尺寸再算一次 View 布局。fix13：这里原来还约一次
            // detach/attach 重挂，实测会把画面弄死，已删掉，只留重算布局。
            if (videoBox != null) {
                videoBox.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        layoutSurfaceToVideoAspect();
                        // fix14：只加诊断，不改行为——窗口尺寸稳定后的数，
                        // 凭这行 win/box/surfView/surfFrame 下轮定是哪一层
                        // 没跟上窗口。
                        logPipDiag("settled");
                        // fix15：窗口稳定后把当前 surface 尺寸告诉 MPV，让
                        // VO 按新尺寸重算 viewport；只在还处在小窗里时做。
                        // fix19：设完立刻读回验证，VO 没跟上就切 vo 重建 VO。
                        if (isPipNow() && surfaceView != null) {
                            int sw = surfaceView.getWidth();
                            int sh = surfaceView.getHeight();
                            setMpvSurfaceSize(sw, sh);
                            switchVoForPip(sw, sh);
                        }
                    }
                }, 500);
            }
        } else {
            // fix16（B）：点小窗 X 关闭时系统可能直接 finish 掉 Activity，
            // 这里立刻销毁 MPV，别等 onStop/onDestroy，免得声音继续播。
            SpiderLog.log("native mpvplayer pip exit finishing=" + isFinishing());
            if (isFinishing()) {
                destroyMpv();
            }
            // 出小窗：详情区和控制条按正常状态恢复
            if (detailScroll != null && fullscreenMode == 0) {
                detailScroll.setVisibility(View.VISIBLE);
            }
            // fix1：不在全屏时才恢复 fitsSystemWindows；全屏时保持 false，别抢。
            if (fullscreenMode == 0) {
                setFitsSystemWindowsAll(true);
            }
            applyVideoAspect();
            showControls();
        }
        SpiderLog.log("native mpvplayer pip=" + isInPictureInPictureMode);
    }

    /**
     * 后台播放（第 8 期）：MPV 实例留在 Activity 里继续播，只把应用切到后台
     *（moveTaskToBack），onPause 里 bgMode 为真时不暂停；回来时清掉 bgMode。
     * 注意：老播放页是把地址交给 SpiderPlaybackService 的 MediaPlayer 重播，
     * MPV 的流交不过去——这里不走 Service，只留本页实例继续播；通知栏只做
     * 一个“点此回到播放”的常驻通知（不用 Service 的播放/暂停动作）。
     */
    private void startBackground() {
        if (mpv == null || !fileLoaded) {
            Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
            return;
        }
        if (bgMode) {
            Toast.makeText(this, "已经在后台播放了", Toast.LENGTH_SHORT).show();
            return;
        }
        bgMode = true;
        showBgNotification();
        moveTaskToBack(true);
        Toast.makeText(this, "已切后台播放，从最近任务回来继续看", Toast.LENGTH_LONG).show();
        SpiderLog.log("native mpvplayer background on");
    }

    /** 后台通知：点此回到播放（照搬 SpiderPlaybackService 的渠道写法，Activity 直接发）。 */
    private void showBgNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(BG_CHANNEL_ID) == null) {
                    NotificationChannel ch = new NotificationChannel(BG_CHANNEL_ID,
                            "影视后台播放", NotificationManager.IMPORTANCE_LOW);
                    ch.setDescription("蜘蛛播放器后台播放，点此回到播放");
                    nm.createNotificationChannel(ch);
                }
            }
            Intent in = new Intent(this, SpiderMpvPlayerActivity.class);
            in.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(this, 0, in, flags);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                b = new Notification.Builder(this, BG_CHANNEL_ID);
            } else {
                b = new Notification.Builder(this);
            }
            String t = epName != null && epName.length() > 0 ? epName : title;
            b.setContentTitle(t != null && t.length() > 0 ? t : "影视后台播放");
            b.setContentText("正在后台播放，点此回到播放");
            b.setSmallIcon(android.R.drawable.ic_media_play);
            b.setContentIntent(pi);
            b.setOngoing(true);
            nm.notify(BG_NOTIF_ID, b.build());
        } catch (Throwable ignored) {
        }
    }

    private void cancelBgNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(BG_NOTIF_ID);
        } catch (Throwable ignored) {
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
        // 第 11 期 fix10：surface 尺寸变了（转屏/进出全屏小窗后的重布局），按当前
        // videoBox 尺寸重算一次——applyVideoAspect() 里 videoBox.post() 的回调
        // 可能跑在重布局之前、拿到旧尺寸，这里是第二道保险；尺寸没变时
        // layoutSurfaceToVideoAspect() 内部直接返回，不会死循环。
        layoutSurfaceToVideoAspect();
        // fix13：这里原来在小窗时约一次 detach/attach 重挂，实测会把画面
        // 弄死，已删掉；只留重算 View 布局（fix10 的第二道保险）。
        // fix14：只加诊断，不改行为——小窗里 surface 尺寸一变就记一次，
        // 只在尺寸真的变了时打，窗口动画里连调多次不刷屏。
        if (isPipNow() && (width != lastPipSurfaceW || height != lastPipSurfaceH)) {
            lastPipSurfaceW = width;
            lastPipSurfaceH = height;
            logPipDiag("surfaceChanged");
            // fix15：surface 尺寸一变就把新尺寸告诉 MPV（官方做法，见
            // setMpvSurfaceSize），让 VO 按新尺寸重算 viewport。
            // fix19：设完立刻读回验证，VO 没跟上就切 vo 重建 VO。
            setMpvSurfaceSize(width, height);
            switchVoForPip(width, height);
        }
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
        // fix16（B）：先记一次回调时的真实状态，下轮日志定“关小窗后声音
        // 还在播”到底是哪条路漏了暂停（onPause 早退 / 没走到 onStop）。
        boolean inPipPause = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                inPipPause = isInPictureInPictureMode();
            } catch (Throwable ignored) {
            }
        }
        SpiderLog.log("native mpvplayer onPause inPip=" + inPipPause + " bgMode=" + bgMode);
        // 第 7 期 fix8：进小窗也会触发 onPause，小窗里要继续播（照搬老播放页）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            SpiderLog.log("native mpvplayer onPause in PiP, keep playing");
            return;
        }
        // 第 8 期：后台模式也一样——切后台时 onPause 触发，但不要暂停。
        if (bgMode) {
            SpiderLog.log("native mpvplayer onPause in bgMode, keep playing");
            return;
        }
        if (mpv != null && fileLoaded && !paused) {
            try {
                mpv.setPropertyBoolean("pause", true);
                pausedByLifecycle = true;
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * fix16（B）：点小窗 X 关闭时，onPause 跑在 isInPictureInPictureMode()
     * 还是 true 的时候，它的“小窗里继续播”早退会跳过暂停；Activity 随后
     * 被停掉/退后台却没 pause 也没销毁，声音就一直播到整个应用被关。
     * onStop 是最后一道关：不在小窗、不是后台模式时，在这里补暂停；
     * finishing 时直接销毁 MPV。后台模式（bgMode）和小窗里不暂停，
     * 正常退出小窗（回前台）也不经过 onStop，不影响正常播放。
     */
    @Override
    protected void onStop() {
        super.onStop();
        boolean inPipStop = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                inPipStop = isInPictureInPictureMode();
            } catch (Throwable ignored) {
            }
        }
        SpiderLog.log("native mpvplayer onStop inPip=" + inPipStop
                + " bgMode=" + bgMode + " finishing=" + isFinishing());
        if (isFinishing()) {
            destroyMpv();
            return;
        }
        if (!inPipStop && !bgMode && mpv != null && fileLoaded && !paused) {
            try {
                mpv.setPropertyBoolean("pause", true);
                pausedByLifecycle = true;
                SpiderLog.log("native mpvplayer onStop paused");
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 第 8 期：从后台回来，清掉后台模式、撤掉通知。
        if (bgMode) {
            bgMode = false;
            cancelBgNotification();
            SpiderLog.log("native mpvplayer background off, resumed");
        }
        if (mpv != null && pausedByLifecycle) {
            try {
                mpv.setPropertyBoolean("pause", false);
                pausedByLifecycle = false;
                paused = false;
                updatePlayBtn();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onBackPressed() {
        // 第 9 期：全屏时返回键先退全屏（TVBox 做法），再按一次才退出。
        if (fullscreenMode != 0) {
            exitFullscreen();
            return;
        }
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
        // fix16（B）：记一次销毁时的 finishing，下轮日志定回调顺序。
        SpiderLog.log("native mpvplayer onDestroy finishing=" + isFinishing());
        // fix58：退出播放，停掉无用的预取线程，清掉本集的中继登记。
        try {
            SpiderEpisodePrefetch.cancelAll();
        } catch (Throwable ignored) {
        }
        try {
            SpiderEpisodePrefetch.unregisterRelay(siteKey, epUrl);
        } catch (Throwable ignored) {
        }
        // 第 8 期：进度轮询和自动隐藏的 Handler 必须在这里撤掉，不许泄漏。
        handler.removeCallbacks(progressUpdater);
        handler.removeCallbacks(hideControlsRunnable);
        cancelBgNotification();
        destroySniffer();
        destroyMpv();
        SpiderLog.log("native mpvplayer onDestroy destroyMpv called");
        super.onDestroy();
    }
}

