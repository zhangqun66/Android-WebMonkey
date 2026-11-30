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
 * 失败时弹选择框：内置播放 / 网页播放 / 外部播放器 / 知道了。
 * 本页只有暂停/下一集/换播放器；倍速、后台播放、小窗只在老播放器里有。
 *
 * fix7：parse==1 不再直接跳过——地址本身是媒体就直接播，否则启动内置
 * WebView（SpiderSniffer）嗅探出真地址再播，20 秒嗅不到走失败选择框。
 */
public class SpiderMpvPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private MPVLib mpv;
    private MPVLib.EventObserver observer;
    private Button btnNext;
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

        // 底部半透明控制条，常驻显示：下一集、换播放器。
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
     * 拿到候选地址后统一走这里：本身是媒体地址就直接播（带 header）；
     * 不是就启动内置 WebView 嗅探出真地址再播。解析路径和直传路径都走这里，
     * 下一集切集也一样。
     */
    private void playCandidateUrl(String url, int parse) {
        if (destroyed || isFinishing()) return;
        if (url == null || url.length() == 0) {
            showFailDialog("没有拿到播放地址");
            return;
        }
        if (SpiderSniffer.isMediaUrl(url)) {
            currentPlayUrl = url;
            setButtonsEnabled(true);
            if (mpv == null) {
                // 第一集：先解析、再建 MPV（header 要在 init 前设进去）。
                initMpv();
            } else {
                // 切集：直接换地址。
                try {
                    fileLoaded = false;
                    paused = false;
                    mpv.command(new String[]{"loadfile", currentPlayUrl});
                } catch (Throwable e) {
                    showFailDialog("loadfile 失败：" + e.getMessage());
                }
            }
            return;
        }
        // 不是媒体地址：启动嗅探。
        if (parse == 1) {
            SpiderLog.log("native mpvplayer parse=1 sniff start");
        } else {
            String u = url.length() > 120 ? url.substring(0, 120) : url;
            SpiderLog.log("native mpvplayer sniff start url=" + u);
        }
        startSniff(url);
    }

    /** 启动内置 WebView 嗅探：1px 隐形 WebView 加载解析页，拦截其中的媒体地址。 */
    private void startSniff(String url) {
        destroySniffer();
        resolving = true;
        setButtonsEnabled(false);
        sniffer = new SpiderSniffer(this, root, new SpiderSniffer.Listener() {
            @Override
            public void onFound(final String foundUrl) {
                if (destroyed || isFinishing()) return;
                resolving = false;
                String u = foundUrl.length() > 120 ? foundUrl.substring(0, 120) : foundUrl;
                SpiderLog.log("native mpvplayer sniff found url=" + u);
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
            // playerContent 给的 header 只传这两个 mpv 原生 option；没有就不设。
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
            observer = new MPVLib.EventObserver() {
                @Override
                public void event(int eventId) {
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) {
                        fileLoaded = true;
                        SpiderLog.log("native mpvplayer started");
                        setButtonsEnabled(true);
                    }
                }

                @Override
                public void eventEndFile(int reason, int error) {
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                        SpiderLog.log("native mpvplayer fail end file error=" + error);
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

    /** mpv 和 surface 都就绪才真正开播（两个条件谁后到谁触发）。 */
    private void maybeStart() {
        if (!mpvReady || !surfaceReady || mpv == null) return;
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            SpiderLog.log("native mpvplayer fail empty url");
            showFailDialog("没有可播放的链接");
            return;
        }
        try {
            mpv.command(new String[]{"loadfile", currentPlayUrl});
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail loadfile " + e);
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
                final String[] items = new String[]{"内置播放", "网页播放", "外部播放器", "知道了"};
                b.setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            openBuiltinPlayer(finishAfter);
                        } else if (which == 1) {
                            openWebPlayer(finishAfter);
                        } else if (which == 2) {
                            openExternal(finishAfter);
                        } else {
                            finish();
                        }
                    }
                });
                b.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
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
