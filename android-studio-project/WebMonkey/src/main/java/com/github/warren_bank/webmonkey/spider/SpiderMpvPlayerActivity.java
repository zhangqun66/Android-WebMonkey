package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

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
 * 点画面切换播放/暂停；底部控制条常驻：下一集、换播放器；
 * 返回键销毁 MPV 实例、关闭本页。布局直接用代码建，不加 layout xml。
 *
 * 失败时弹选择框：内置播放 / 网页播放 / 外部播放器（返回键 = 知道了）。
 * 本页只有暂停/下一集/换播放器/小窗；倍速、后台播放只在老播放器里有。
 *
 * fix7：parse==1 不再直接跳过——地址本身是媒体就直接播，否则启动内置
 * WebView（SpiderSniffer）嗅探出真地址再播，20 秒嗅不到走失败选择框。
 *
 * fix8：parse==0 的直链永远直接播、不嗅探；MPV 日志写进 getFilesDir()/mpv.log，
 * -13 失败时把最后 40 行打进 spider-debug；第一次 -13 后嗅探重试一次（抓
 * 浏览器请求头合并进 header）；选择框改成三个显式按钮、全程打日志；
 * 控制条加「小窗」按钮（PiP）。
 */
public class SpiderMpvPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private MPVLib mpv;
    private MPVLib.EventObserver observer;
    private Button btnNext;
    private Button btnPip;
    private Button btnSwitch;

    // 详情页传进来的源信息（下一集、内置播放回跳都需要）。
    private String siteKey = "";
    private String flag = "";
    private String epUrl = "";
    private String title = "";
    private String epName = "";
    private ArrayList<SpiderHelper.Episode> eps;
    private int epIndex = 0;

    // 老播放页跳过来时只带这一个已解析地址，直接播，不再解析。
    private String playUrl = "";
    // 本集实际要播的地址（解析后；parse==1 时这里先是解析链接，嗅探出真地址后再换成它）。
    private String currentPlayUrl = "";
    private Map<String, String> playHeaders = new HashMap<String, String>();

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
    // 选择框（失败框 / 换播放器框）同一时间只弹一个。
    private boolean dialogShown = false;

    // 根布局（嗅探 WebView 要挂在这里面）。
    private FrameLayout root;
    // parse==1 时启动的内置 WebView 嗅探器。
    private SpiderSniffer sniffer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        if (in != null) {
            siteKey = safeStr(in.getStringExtra("siteKey"));
            flag = safeStr(in.getStringExtra("flag"));
            epUrl = safeStr(in.getStringExtra("epUrl"));
            title = safeStr(in.getStringExtra("title"));
            epName = safeStr(in.getStringExtra("epName"));
            playUrl = safeStr(in.getStringExtra("playUrl"));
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

        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(0xFF000000);
        surfaceView = new SurfaceView(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        // 点画面切换播放/暂停（控制条的按钮自己消费点击，不会触发这里）。
        surfaceView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
            }
        });

        // 底部半透明控制条，常驻显示：下一集、小窗、换播放器。
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xCC000000);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.BOTTOM);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        btnLp.setMargins(dp(8), dp(6), dp(4), dp(6));
        btnNext = new Button(this);
        btnNext.setText("下一集");
        btnNext.setTextColor(0xFFFFFFFF);
        btnNext.setBackgroundColor(0xFF333333);
        btnNext.setLayoutParams(btnLp);
        btnNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playNext();
            }
        });
        // 第 7 期 fix8：小窗按钮（PiP），三个按钮各占三分之一。
        LinearLayout.LayoutParams btnLpPip = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        btnLpPip.setMargins(dp(4), dp(6), dp(4), dp(6));
        btnPip = new Button(this);
        btnPip.setText("小窗");
        btnPip.setTextColor(0xFFFFFFFF);
        btnPip.setBackgroundColor(0xFF333333);
        btnPip.setLayoutParams(btnLpPip);
        btnPip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPip();
            }
        });
        LinearLayout.LayoutParams btnLp2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        btnLp2.setMargins(dp(4), dp(6), dp(8), dp(6));
        btnSwitch = new Button(this);
        btnSwitch.setText("换播放器");
        btnSwitch.setTextColor(0xFFFFFFFF);
        btnSwitch.setBackgroundColor(0xFF333333);
        btnSwitch.setLayoutParams(btnLp2);
        btnSwitch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSwitchDialog();
            }
        });
        bar.addView(btnNext);
        bar.addView(btnPip);
        bar.addView(btnSwitch);
        root.addView(bar, barLp);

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
                if (btnNext != null) btnNext.setEnabled(enabled);
                if (btnPip != null) btnPip.setEnabled(enabled);
                if (btnSwitch != null) btnSwitch.setEnabled(enabled);
            }
        });
    }

    // ---------------------------------------------------------------------------------------------
    // 取播放地址（后台线程调 spider；照搬 SpiderPlayerActivity.loadPlayUrl 的写法）
    // ---------------------------------------------------------------------------------------------

    /** 解析某一集的地址。第一集进页时调一次；点“下一集”切集时再调一次。 */
    private void resolveEpisode(final String targetEpUrl, final int targetIndex) {
        resolving = true;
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
                    String json = api.playerContent(siteKey, flag, targetEpUrl, "[]");
                    final String err = api.getLastError();
                    final SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
                    SpiderLog.log("native mpvplayer playerContent done hasUrl="
                            + (info.url.length() > 0) + " parse=" + info.parse + " err=" + err);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing()) return;
                            resolving = false;
                            if (info.url.length() == 0) {
                                showFailDialog("没有拿到播放地址"
                                        + (err.length() > 0 ? "\n" + err : ""));
                                return;
                            }
                            playHeaders = info.headers == null
                                    ? new HashMap<String, String>() : info.headers;
                            epUrl = targetEpUrl;
                            epIndex = targetIndex;
                            currentPlayUrl = info.url;
                            // 第 7 期 fix8：新一集重新解析成功，重试标志清零；
                            // 只打 header 的 key 名（值里可能有 token，不打）。
                            retrySniffed = false;
                            StringBuilder headerKeys = new StringBuilder();
                            if (info.headers != null) {
                                for (String k : info.headers.keySet()) {
                                    if (k == null) continue;
                                    if (headerKeys.length() > 0) headerKeys.append(", ");
                                    headerKeys.append(k);
                                }
                            }
                            SpiderLog.log("native mpvplayer headers keys=["
                                    + headerKeys.toString() + "]");
                            // 第 7 期 fix7：parse==1 不再直接跳过——先看地址本身是不是
                            // 媒体，是就直接播；不是就启动内置 WebView 嗅探出真地址再播。
                            playCandidateUrl(info.url, info.parse);
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native mpvplayer resolve fail: " + e);
                    postResolveFail("取播放地址失败：" + e.getMessage());
                }
            }
        }).start();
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
                    mpv.command(new String[]{"loadfile", currentPlayUrl});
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
        setButtonsEnabled(false);
        sniffer = new SpiderSniffer(this, root, new SpiderSniffer.Listener() {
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
                        if (w == null || w.length() == 0 || "?".equals(w) || "0".equals(w)) {
                            SpiderLog.log("native mpvplayer video no video track w=" + w);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Toast.makeText(SpiderMpvPlayerActivity.this,
                                            "MPV 已开播但没有视频画面（可能是视频格式问题）",
                                            Toast.LENGTH_LONG).show();
                                }
                            });
                        }
                        setButtonsEnabled(true);
                    }
                }

                @Override
                public void eventEndFile(int reason, int error) {
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                        SpiderLog.log("native mpvplayer fail end file error=" + error);
                        dumpMpvLog();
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
        try {
            mpv.command(new String[]{"loadfile", currentPlayUrl});
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail loadfile " + e);
            dumpMpvLog();
            showFailDialog("loadfile 失败：" + e.getMessage());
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

    /** 进小窗（PiP）：API 26+ 才支持；低版本提示。 */
    private void enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                enterPictureInPictureMode();
                SpiderLog.log("native mpvplayer pip enter");
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer pip enter fail " + e);
                Toast.makeText(this, "进小窗失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "当前系统不支持小窗", Toast.LENGTH_SHORT).show();
        }
    }

    /** 下一集：epIndex+1 越界就提示，否则重新解析新一集的地址再 loadfile。 */
    private void playNext() {
        if (resolving) return;
        if (eps == null || eps.size() == 0) {
            Toast.makeText(this, "没有选集列表", Toast.LENGTH_SHORT).show();
            return;
        }
        if (epIndex + 1 >= eps.size()) {
            Toast.makeText(this, "已经是最后一集", Toast.LENGTH_SHORT).show();
            return;
        }
        int next = epIndex + 1;
        SpiderHelper.Episode ep = eps.get(next);
        if (ep == null || ep.url == null || ep.url.length() == 0) {
            Toast.makeText(this, "下一集没有地址", Toast.LENGTH_SHORT).show();
            return;
        }
        epName = ep.name == null ? "" : ep.name;
        SpiderLog.log("native mpvplayer next idx=" + next + " ep=" + epName);
        resolveEpisode(ep.url, next);
    }

    // ---------------------------------------------------------------------------------------------
    // 失败 / 换播放器选择框（四个选项都是一组，标题和事后是否关本页不同）
    // ---------------------------------------------------------------------------------------------

    /** 失败时弹一次：内置播放 / 网页播放 / 外部播放器 / 知道了。选完关本页。 */
    private void showFailDialog(final String reason) {
        showPlayerChoiceDialog("MPV 播不了", reason + "\n换个播放器试试？", true);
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
        // 第 7 期 fix8：进小窗也会触发 onPause，小窗里要继续播（照搬老播放页）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            SpiderLog.log("native mpvplayer onPause in PiP, keep playing");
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
        destroySniffer();
        destroyMpv();
        super.onDestroy();
    }
}
