package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.settings.WebViewSettingsMgr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * SpiderSniffer：第 7 期 fix7，内置 WebView 嗅探器。
 *
 * 背景：playerContent 返回 parse==1 时，spider 认为这个地址“需要经过解析
 * 才能播”（要走 TVBox 的解析接口 jx），我们应用里根本没有解析服务，
 * fix6 遇到 parse==1 就直接跳过、弹“MPV 播不了”。用户改了方向：
 * 遇到 parse==1，先启动内部 WebView 加载这个解析页，嗅探出里面真正的
 * 媒体地址，再交给 MPV 播。
 *
 * 做法：建一个脱离窗口的 WebView（fix34 起，用 Application context 创建，
 * 不加进任何布局——对标原版 ParseJob.startWeb：原版 CustomWebView 用
 * App.get() 创建、只放进 List、从不加进布局，原版就是这么播 4kvm 的；
 * 之前 1x1 VISIBLE 挂布局的版本在这台机上页面 30 秒都解析不完，
 * fix33 把设置和广告拦截都对齐原版了还是走不完，就剩挂法这一处差别）。
 * 用解析页的 header 当初始请求头加载解析页；WebViewClient 的
 * shouldInterceptRequest（两个签名都重写）和 shouldOverrideUrlLoading
 * 拦截其中的媒体地址，只取第一个；45 秒没嗅到就超时。所有回调都在主线程回。
 *
 * 注意：有些解析页是 JS 发请求取 JSON 再拼出地址的，网络层嗅不到那种，
 * 超时后走失败选择框——这是已知限制，见 APPLY 文档。
 *
 * fix8：shouldInterceptRequest（API 21+ 版）顺手把浏览器发请求时的 header
 *（Referer、User-Agent）也抓下来，-13 重试时合并进 MPV 的 header 再试一次。
 * fix32：start() 里记构建指纹（native sniffer start v32）、onPageFinished
 * 开头记日志；驱动注入改两路（onPageFinished + start 后 3 秒），触发改成
 * 等 episodeManagerInstance 就绪再做一次；探针改由 start() 调度（6 秒/14 秒）。
 * fix33：对标原版 CustomWebView——广告/统计域名直接返回空响应（不下载，
 * 不拖 load 事件），补齐原版漏掉的 WebSettings + 第三方 Cookie；
 * 超时 20 秒 → 45 秒、驱动 12 次 → 30 次、探针加 30 秒第三次、
 * logUrl 上限 40 条 → 60 条。指纹日志保持 "native sniffer start v32" 不变。
 * fix34：WebView 改成脱离窗口（Application context 创建，不加进布局，
 * 对标原版 ParseJob.startWeb）；指纹改成 "native sniffer start v34"；
 * 补原版的 onReceivedSslError（证书有问题也继续）。
 * Java 8、无 lambda、无 androidx。
 */
public class SpiderSniffer {

    /** 嗅探结果回调（都在主线程回）。 */
    public interface Listener {
        /** 嗅到第一个媒体地址。requestHeaders 是浏览器发请求时的 header。 */
        void onFound(String url, Map<String, String> requestHeaders);

        /** 45 秒内没嗅到。 */
        void onTimeout();
    }

    private static final long TIMEOUT_MS = 45000;

    private final Activity activity;
    private final FrameLayout parent;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WebView webView;
    private Runnable timeoutTask;
    private boolean done = false;
    private boolean destroyed = false;
    // fix27 诊断：记下前 60 个拦截到的请求地址，看播放页到底发了什么
    //（只记前 60 条，避免日志爆炸；命中媒体地址时 checkHit 另行处理）。
    private int logCount = 0;
    // fix31 诊断：抓页面 console（Alpine 报错、未处理的 Promise 拒绝
    // 如 WASM 加载失败都会出现在这里），只记前 30 条，避免日志爆炸。
    private int consoleCount = 0;
    // fix32 诊断：start() 后约 6 秒、约 14 秒和约 30 秒各跑一次状态探针
    //（fix31 是挂在 onPageFinished 后的 4 秒/12 秒；但装机日志里探针一行
    // 都没有，onPageFinished 本身可能根本没触发，所以改由 start() 调度）。
    private Runnable probeTask6s;
    private Runnable probeTask14s;
    private Runnable probeTask30s;
    private boolean probesScheduled = false;
    // fix32：loadUrl 后约 3 秒再注入一次驱动（onPageFinished 之外的第二通道）。
    private Runnable driverTask;
    // fix42 验证弹窗：只弹一次；sniffUrl 是本次解析页地址（Cookie 桥和日志用）。
    private boolean verifyDialogShown = false;
    private AlertDialog verifyDialog;
    private String sniffUrl = "";

    /** 记一条嗅探到的请求地址（最多前 60 条）。 */
    private synchronized void logUrl(String url) {
        if (logCount >= 60) return;
        logCount++;
        SpiderLog.log("native sniffer url " + logCount + " " + url);
    }

    /** 记一条页面 console 消息（最多前 30 条）。 */
    private synchronized void logConsole(String level, String message) {
        if (consoleCount >= 30) return;
        consoleCount++;
        SpiderLog.log("native sniffer console " + level + ": " + message);
    }

    public SpiderSniffer(Activity activity, FrameLayout parent, Listener listener) {
        this.activity = activity;
        this.parent = parent;
        this.listener = listener;
    }

    /**
     * 判断一个地址本身是不是媒体地址：去掉 ? 查询串和 # 锚点后再看后缀。
     * （这样 ".m3u8?xxx" 这种带参地址也能认出来。）
     * fix26：4kvm 的 m3u8 地址不以 .m3u8 结尾，是 /m3u8/ 路径段
     * （如 https://oss.douyinbit.com/m3u8/xxx），播放页 JS 里就是用
     * e.includes('/m3u8/') 来认的；只看后缀嗅不到，补一个包含判断。
     */
    public static boolean isMediaUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);
        return lower.endsWith(".m3u8") || lower.endsWith(".mp4") || lower.endsWith(".flv")
                || lower.endsWith(".mkv") || lower.endsWith(".mov")
                || lower.contains("/m3u8/");
    }

    /**
     * fix33：内置广告/统计域名表（对标原版 TVBox CustomWebView.isAd——
     * 原版查线路配置里的 ads 列表，宿主侧没有那份列表，改用内置常见表；
     * 视频地址不可能来自这些域名）。host 等于表项或以 "." + 表项结尾都算命中。
     */
    private static final String[] AD_HOSTS = {
            "googletagmanager.com",
            "googletagservices.com",
            "google-analytics.com",
            "analytics.google.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "connect.facebook.net",
            "facebook.net",
            "hotjar.com",
            "hm.baidu.com",
            "umeng.com",
            "cnzz.com"
    };

    /** fix33：host 是不是广告/统计域名（小写比较，不用正则）。 */
    private static boolean isAdHost(String host) {
        if (host == null || host.length() == 0) return false;
        String lower = host.toLowerCase();
        for (int i = 0; i < AD_HOSTS.length; i++) {
            String ad = AD_HOSTS[i];
            if (lower.equals(ad) || lower.endsWith("." + ad)) return true;
        }
        return false;
    }

    /**
     * fix33：广告/统计请求直接返回的空响应（对标原版 shouldInterceptRequest
     * 里 isAd(host) 就 return empty）——这些资源实打实下载会拖住 load 事件，
     * 页面永远走不完。失败时返回 null（等于不拦截，让请求正常走）。
     */
    private static WebResourceResponse emptyResponse() {
        try {
            return new WebResourceResponse("text/plain", "utf-8",
                    new ByteArrayInputStream("".getBytes()));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 开始嗅探：必须在主线程调。 */
    public void start(final String url, final Map<String, String> headers) {
        if (destroyed || done) return;
        // fix42：记下本次解析页地址（Cookie 桥和日志用）；验证弹窗每轮只弹一次。
        sniffUrl = url == null ? "" : url;
        verifyDialogShown = false;
        try {
            // fix34：脱离窗口的 WebView——对标原版 ParseJob.startWeb：
            // 原版 CustomWebView 用 App.get()（Application context）创建、
            // 只放进 List、从不加进布局；之前 1x1 VISIBLE 挂布局的版本在这台机
            // 上页面 30 秒都解析不完（readyState 一直是 "loading"），fix33 把
            // 设置和广告拦截都对齐原版了还是走不完，就剩挂法这一处差别。
            // getApplicationContext() 不会返回 null，仍做判空保护。
            android.content.Context appContext = null;
            try {
                appContext = activity.getApplicationContext();
            } catch (Throwable ignored) {
            }
            webView = new WebView(appContext != null ? appContext : activity);
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            // fix28：原版 TVBox CustomWebView 就有这一行，我们之前漏了——
            // WebView 默认要求用户手势才能播媒体，1 像素隐形 WebView 没人能点，
            // 播放页的 ArtPlayer 永远不开始加载，m3u8 请求根本不发，嗅探 45 秒超时。
            // 设成 false 才能让视频自动加载，原版就是这么播 4kvm 的。
            settings.setMediaPlaybackRequiresUserGesture(false);
            // fix33：补齐原版 TVBox CustomWebView.initSettings 里我们漏掉的设置。
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
            settings.setDatabaseEnabled(true);
            settings.setSupportZoom(true);
            settings.setBuiltInZoomControls(true);
            settings.setDisplayZoomControls(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            // fix42：UA 去指纹。解析页有时认 UA，有就用 playerContent 给的
            //（先洗掉可能带的 `; wv`），没有就用干净的 UA_MOBILE；再也不用
            // WebView 默认 UA（带 `; wv`，验证一眼认出是内嵌 WebView）。
            String ua = findHeader(headers, "User-Agent");
            settings.setUserAgentString(WebViewSettingsMgr.cleanUserAgent(ua));
            webView.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view,
                        WebResourceRequest request) {
                    if (request != null && request.getUrl() != null) {
                        // fix33：广告/统计域名直接返回空响应（对标原版 isAd），
                        // 不下载、不记 logUrl、不进 checkHit。host 为空也拦
                        //（原版 TextUtils.isEmpty(host) 同样返回空响应）。
                        String host = null;
                        try {
                            host = request.getUrl().getHost();
                        } catch (Throwable ignored) {
                        }
                        if (host == null || host.length() == 0 || isAdHost(host)) {
                            SpiderLog.log("native sniffer blocked " + host);
                            return emptyResponse();
                        }
                        // 第 7 期 fix8：把浏览器发请求时的 header 也抓下来
                        //（里面有 Referer、User-Agent），-13 重试时合并进 MPV 的 header。
                        Map<String, String> rh = null;
                        try {
                            rh = request.getRequestHeaders();
                        } catch (Throwable ignored) {
                        }
                        if (rh == null) rh = new HashMap<String, String>();
                        logUrl(request.getUrl().toString());
                        checkHit(request.getUrl().toString(), rh);
                    }
                    // 只记录、不拦截：返回 null 让请求正常走。
                    return null;
                }

                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                    // fix33：同上，广告/统计域名直接返回空响应。
                    if (url != null) {
                        String host = null;
                        try {
                            host = Uri.parse(url).getHost();
                        } catch (Throwable ignored) {
                        }
                        if (host == null || host.length() == 0 || isAdHost(host)) {
                            SpiderLog.log("native sniffer blocked " + host);
                            return emptyResponse();
                        }
                    }
                    logUrl(url);
                    checkHit(url, new HashMap<String, String>());
                    return null;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    if (request != null && request.getUrl() != null
                            && isMediaUrl(request.getUrl().toString())) {
                        checkHit(request.getUrl().toString(), new HashMap<String, String>());
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    if (isMediaUrl(url)) {
                        checkHit(url, new HashMap<String, String>());
                        return true;
                    }
                    return false;
                }

                @Override
                public void onReceivedSslError(WebView view, SslErrorHandler handler,
                        SslError error) {
                    // fix34：对标原版 CustomWebView——证书有问题也继续，
                    // 避免个别资源证书问题卡住加载。
                    try {
                        handler.proceed();
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    // fix32：构建指纹——这一行没出现，说明 onPageFinished 在嗅探
                    // WebView 里根本没触发（fix28/30/31 全挂在这上面，四轮全军覆没）。
                    SpiderLog.log("native sniffer page finished " + url);
                    // fix32：驱动注入不再只依赖 onPageFinished——start() 里还有
                    // 一路 3 秒延时注入（见 driverTask）；JS 里 window.__zakaSniffDriver
                    // 守卫保证只装一次，重复注入无害。
                    // 触发逻辑（fix31 的缺陷）：fix31 只在第 1 次 drive() 时点链接，
                    // 那时 Alpine 可能还没初始化，点的是没绑 @click.prevent 的原生
                    // 链接，会直接导航；而且 em 不存在时触发就永远错过了。fix32 改成
                    // 每次 drive() 都检查：只有 episodeManagerInstance 就绪时才触发
                    // 一次（先置 __zakaSniffTriggered 再调 autoLoad，就算抛错也不重试；
                    // 链接在 em 存在时才点，Alpine 已绑定 @click.prevent，走
                    // handleEpisodeClick，不会导航）。第 2 次起只做：播所有 video、
                    // 调 ArtPlayer 实例 play()、没播起来时点一下 .video-player 区域。
                    // 播起来就不再点，避免反复点把视频暂停了。
                    // 嗅探到地址或超时销毁 WebView 时，这个定时器跟着页面一起没了。
                    injectDriver();
                    // fix42：页面加载完，查一次是不是人机验证页，是就弹验证弹窗。
                    checkVerifyPage();
                }
            });
            // fix31：抓页面 console——Alpine 初始化报错、未处理的 Promise 拒绝
            //（WASM 动态 import 失败会以 Uncaught (in promise) 出现）都走这里，
            // 之前日志里完全没有这类证据，分不清是驱动没跑还是页面 JS 报错。
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                    try {
                        if (consoleMessage != null) {
                            String level = consoleMessage.messageLevel() == null
                                    ? "?" : consoleMessage.messageLevel().name();
                            logConsole(level, consoleMessage.message());
                        }
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            });
            // fix34：不再加进布局（见上面创建处的注释）——原版就是脱离窗口的。
            // parent 构造参数保留不动，避免改调用方。
            // 初始请求带上 playerContent 的 header（Referer 之类解析页可能要认）。
            Map<String, String> extra = headers == null
                    ? new HashMap<String, String>() : headers;
            // fix33：原版 start() 里 setAcceptThirdPartyCookies(this, true)。
            try {
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
            } catch (Throwable ignored) {
            }
            // fix34：构建指纹改成 v34（结构性改动，必须能从日志一眼区分是不是新包）
            //——日志里有没有 "native sniffer start v34" 这一行，就能证明装的包
            // 是不是最新构建，不再靠猜。
            SpiderLog.log("native sniffer start v34");
            webView.loadUrl(url, extra);
            timeoutTask = new Runnable() {
                @Override
                public void run() {
                    onTimeoutInner();
                }
            };
            handler.postDelayed(timeoutTask, TIMEOUT_MS);
            // fix32：驱动注入第二通道——loadUrl 后约 3 秒再注入一次，不再只依赖
            // onPageFinished（它可能根本不触发）。JS 守卫保证只装一次。
            driverTask = new Runnable() {
                @Override
                public void run() {
                    injectDriver();
                }
            };
            handler.postDelayed(driverTask, 3000);
            // fix32：探针改由 start() 调度（start 后约 6 秒、约 14 秒各一次；
            // fix33 再加一次约 30 秒），不再挂在 onPageFinished 上。
            scheduleProbes();
        } catch (Throwable e) {
            SpiderLog.log("native sniffer fail start " + e);
            destroy();
            postTimeout();
        }
    }

    /** fix32 驱动 JS：抽成常量，两路注入（onPageFinished + start 后 3 秒）共用。 */
    private static final String DRIVER_JS =
            "(function(){"
            + "if(window.__zakaSniffDriver)return;"
            + "window.__zakaSniffDriver=true;var n=0;"
            + "function drive(){n++;"
            + "if(n>30){clearInterval(window.__zakaSniffTimer);return;}"
            + "try{"
            + "if(!window.__zakaSniffTriggered){"
            + "var em=window.episodeManagerInstance;"
            + "if(em&&em.autoLoadCurrentEpisode){"
            + "window.__zakaSniffTriggered=true;"
            + "em.autoLoadCurrentEpisode();"
            + "var a=document.querySelector('a[data-line=\"1\"][data-episode=\"1\"]');"
            + "if(a){a.click();}}}"
            + "var vs=document.querySelectorAll('video');"
            + "var anyPlaying=false;"
            + "for(var i=0;i<vs.length;i++){var v=vs[i];"
            + "if(!v.paused){anyPlaying=true;}"
            + "try{v.play();}catch(e){}}"
            + "var ap=window.artPlayerInstance;"
            + "if(ap&&ap.player&&ap.player.play){try{ap.player.play();}catch(e){}}"
            + "if(n>1&&!anyPlaying){var box=document.querySelector('.video-player');"
            + "if(box){box.click();}}"
            + "}catch(e){}}"
            + "drive();window.__zakaSniffTimer=setInterval(drive,1500);"
            + "})();";

    /** fix32 注入驱动：两路共用（onPageFinished + start 后 3 秒延时）。 */
    private void injectDriver() {
        if (destroyed || done) return;
        final WebView wv = webView;
        if (wv == null) return;
        try {
            // fix42：先注反 webdriver（Aizy 的做法），再注驱动。两路注入
            // 都走这里，onPageFinished 不触发时 3 秒那路也一样注到。
            wv.evaluateJavascript(WebViewSettingsMgr.ANTI_WEBDRIVER_JS, null);
            wv.evaluateJavascript(DRIVER_JS, null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix42：判断当前页是不是人机验证页（标题/URL/正文关键词）。
     * 标题或 URL 含 cloudflare/attention/verify/captcha/challenge/
     * “验证”/“人机”就算；正文只认强特征（checking your browser、
     * verify you are human、are you a robot、人机验证、安全检查等），
     * 避免普通页面正文里偶然出现“验证”两个字就误弹。
     * 注意：嵌在 iframe 里的 reCAPTCHA 认不出来（跨域拿不到 iframe
     * 内容），这只管整页挑战（Cloudflare 那种）；嵌 iframe 的只能靠
     * 超时后用户在浏览器标签页里自己过。返回 true/false 字符串。
     */
    private static final String VERIFY_CHECK_JS =
            "(function(){"
            + "try{"
            + "var t=(document.title||'').toLowerCase();"
            + "var u=(location.href||'').toLowerCase();"
            + "var b='';"
            + "try{b=(document.body?document.body.innerText:'').slice(0,3000).toLowerCase();}catch(e){}"
            + "var reT=/cloudflare|attention|verify|verification|captcha|challenge|just a moment|验证|人机/;"
            + "var reB=/checking your browser|verify you are human|are you a robot|confirm you are human|人机验证|请完成验证|安全检查|cloudflare/;"
            + "if(reT.test(t)||reT.test(u)||reB.test(b))return true;"
            + "return false;"
            + "}catch(e){return false;}"
            + "})()";

    /** fix42：查一次当前页是不是验证页，是就弹验证弹窗（只弹一次）。 */
    private void checkVerifyPage() {
        if (destroyed || done || verifyDialogShown) return;
        final WebView wv = webView;
        if (wv == null) return;
        try {
            wv.evaluateJavascript(VERIFY_CHECK_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    try {
                        if (destroyed || done || verifyDialogShown) return;
                        if ("true".equals(value)) {
                            showVerifyDialog();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix42：把嗅探 WebView 弹出来给用户做验证。
     * 平时嗅探 WebView 是脱离窗口的（fix34），用户看不见；验证页必须人
     * 手点，弹一个 Dialog 把 WebView 装进去给用户看。弹窗期间暂停 45 秒
     * 超时（用户要点验证，需要时间）；点“完成”后收回去、Cookie 落盘、
     * 重新计时 45 秒继续嗅探；点“取消”或直接关掉就按失败处理。
     * 点外面不消失——验证没做完就关掉等于放弃，必须明确点取消。
     */
    private void showVerifyDialog() {
        if (destroyed || done || verifyDialogShown) return;
        if (webView == null) return;
        verifyDialogShown = true;
        if (timeoutTask != null) {
            handler.removeCallbacks(timeoutTask);
            timeoutTask = null;
        }
        SpiderLog.log("native sniffer verify dialog show");
        try {
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (destroyed || done) return;
                        if (webView == null) return;
                        try {
                            ViewGroup p = (ViewGroup) webView.getParent();
                            if (p != null) p.removeView(webView);
                        } catch (Throwable ignored) {
                        }
                        FrameLayout container = new FrameLayout(activity);
                        int h = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.65);
                        container.setLayoutParams(new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, h));
                        container.addView(webView, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
                        verifyDialog = new AlertDialog.Builder(activity)
                                .setTitle("请完成验证")
                                .setView(container)
                                .setPositiveButton("完成", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        onVerifyDone();
                                    }
                                })
                                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        onVerifyCancel();
                                    }
                                })
                                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                                    @Override
                                    public void onCancel(DialogInterface dialog) {
                                        onVerifyCancel();
                                    }
                                })
                                .create();
                        verifyDialog.setCanceledOnTouchOutside(false);
                        verifyDialog.show();
                    } catch (Throwable e) {
                        SpiderLog.log("native sniffer verify dialog fail " + e);
                        // 弹窗弹不出来就当没验证过，恢复超时继续嗅探。
                        verifyDialogShown = false;
                        armTimeout();
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** fix42：用户点“完成”——收回 WebView、Cookie 落盘、重新计时继续嗅探。 */
    private void onVerifyDone() {
        verifyDialog = null;
        try {
            if (webView != null) {
                ViewGroup p = (ViewGroup) webView.getParent();
                if (p != null) p.removeView(webView);
            }
        } catch (Throwable ignored) {
        }
        // Cookie 落盘：验证拿到的通行 Cookie（如 cf_clearance）已经在
        // CookieManager 里，flush 一下让爬虫的桥马上能读到；只记个数不记内容。
        try {
            SpiderCookieBridge.flush();
            int n = SpiderCookieBridge.countCookies(sniffUrl);
            SpiderLog.log("native sniffer verify done cookies=" + n);
        } catch (Throwable ignored) {
        }
        // 验证后页面可能要跳转/重载，重新给 45 秒等媒体地址。
        armTimeout();
        // 挑战页有时验证完了不自动跳，带上刚拿到的通行 Cookie 重载一次
        // 就能直接进正文页；已经在正文页的重载也无害。
        try {
            if (webView != null && !destroyed && !done) webView.reload();
        } catch (Throwable ignored) {
        }
    }

    /** fix42：用户点“取消”或直接关掉——按失败处理。 */
    private void onVerifyCancel() {
        verifyDialog = null;
        SpiderLog.log("native sniffer verify cancel");
        if (destroyed || done) return;
        done = true;
        cleanupWebView();
        postTimeout();
    }

    /** fix42：重新挂一个 45 秒超时（弹窗“完成”后、或弹窗弹不出来时用）。 */
    private void armTimeout() {
        if (destroyed || done) return;
        if (timeoutTask != null) handler.removeCallbacks(timeoutTask);
        timeoutTask = new Runnable() {
            @Override
            public void run() {
                onTimeoutInner();
            }
        };
        handler.postDelayed(timeoutTask, TIMEOUT_MS);
    }

    /** fix31 状态探针 JS：返回 JSON 字符串（Alpine/剧集链接/video/错误/可见性）。 */
    private static final String PROBE_JS =
            "(function(){var r={};"
            + "try{"
            + "r.alpine=typeof window.Alpine;"
            + "r.em=!!window.episodeManagerInstance;"
            + "r.link=!!document.querySelector('a[data-line=\"1\"][data-episode=\"1\"]');"
            + "r.videos=document.querySelectorAll('video').length;"
            + "r.ap=!!window.artPlayerInstance;"
            + "r.wasmCfg=!!document.getElementById('wasm-cfg');"
            + "var o=document.getElementById('player-error-overlay');"
            + "r.errShown=!!(o&&o.style.display&&o.style.display!=='none');"
            + "var m=document.getElementById('player-error-message');"
            + "r.errMsg=m?m.textContent:'';"
            + "r.vis=document.visibilityState;"
            + "r.ready=document.readyState;"
            + "}catch(e){r.err='probe:'+e;}"
            + "return JSON.stringify(r);})()";

    /** fix31 状态探针：把页面关键状态记进日志（回调值是 JSON 字符串本身，直接原样记）。 */
    private void runProbe() {
        if (destroyed || done) return;
        final WebView wv = webView;
        if (wv == null) return;
        try {
            wv.evaluateJavascript(PROBE_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    try {
                        SpiderLog.log("native sniffer probe " + value);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
        // fix42：探针时间点（6 秒/14 秒/30 秒）也查一次验证页——onPageFinished
        // 可能不触发，挑战页是后来才跳出来的，这里能补上。
        checkVerifyPage();
    }

    /** fix32：start() 后约 6 秒、约 14 秒和约 30 秒各跑一次探针（只排一次）。 */
    private synchronized void scheduleProbes() {
        if (probesScheduled) return;
        probesScheduled = true;
        probeTask6s = new Runnable() {
            @Override
            public void run() {
                runProbe();
            }
        };
        probeTask14s = new Runnable() {
            @Override
            public void run() {
                runProbe();
            }
        };
        // fix33：超时放宽到 45 秒，再加一次 30 秒探针（页面可能 14 秒还没解析完）。
        probeTask30s = new Runnable() {
            @Override
            public void run() {
                runProbe();
            }
        };
        handler.postDelayed(probeTask6s, 6000);
        handler.postDelayed(probeTask14s, 14000);
        handler.postDelayed(probeTask30s, 30000);
    }

    /** 命中一个媒体地址：只取第一个，其余忽略（拦截在 IO 线程跑，所以要同步）。 */
    private synchronized void checkHit(final String url,
            final Map<String, String> requestHeaders) {
        if (done || destroyed) return;
        if (!isMediaUrl(url)) return;
        done = true;
        // fix42：嗅到地址就把 Cookie 落盘——解析页的 Cookie（可能含验证后
        // 的通行 Cookie）已经在 CookieManager 里，flush 一下让爬虫的桥
        // 马上能读到；只记个数不记内容。
        try {
            SpiderCookieBridge.flush();
            int n = SpiderCookieBridge.countCookies(sniffUrl);
            SpiderLog.log("native sniffer hit cookies=" + n);
        } catch (Throwable ignored) {
        }
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                cleanupWebView();
                if (listener != null) listener.onFound(url, requestHeaders);
            }
        });
    }

    /** 45 秒超时回调（主线程）。 */
    private synchronized void onTimeoutInner() {
        if (done || destroyed) return;
        done = true;
        cleanupWebView();
        postTimeout();
    }

    private void postTimeout() {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onTimeout();
            }
        });
    }

    /** 停掉并销毁嗅探 WebView（主线程调；可重复调）。 */
    private void cleanupWebView() {
        // fix42：验证弹窗还开着就先关掉（退出播放页、切集、超时都会走到这里）。
        if (verifyDialog != null) {
            try {
                verifyDialog.dismiss();
            } catch (Throwable ignored) {
            }
            verifyDialog = null;
        }
        if (timeoutTask != null) {
            handler.removeCallbacks(timeoutTask);
            timeoutTask = null;
        }
        if (probeTask6s != null) {
            handler.removeCallbacks(probeTask6s);
            probeTask6s = null;
        }
        if (probeTask14s != null) {
            handler.removeCallbacks(probeTask14s);
            probeTask14s = null;
        }
        if (probeTask30s != null) {
            handler.removeCallbacks(probeTask30s);
            probeTask30s = null;
        }
        if (driverTask != null) {
            handler.removeCallbacks(driverTask);
            driverTask = null;
        }
        if (webView != null) {
            try {
                webView.stopLoading();
            } catch (Throwable ignored) {
            }
            try {
                ViewGroup p = (ViewGroup) webView.getParent();
                if (p != null) p.removeView(webView);
            } catch (Throwable ignored) {
            }
            try {
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
    }

    /**
     * 销毁嗅探器：页面退出 / 返回键时调；可重复调；销毁后不再回调 listener。
     * 可能在任意线程调，清理动作走 UI 线程。
     */
    public synchronized void destroy() {
        if (destroyed) return;
        destroyed = true;
        done = true;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                cleanupWebView();
            }
        });
    }

    /** header 的 key 大小写都要认（User-Agent / user-agent 都是它）。 */
    private static String findHeader(Map<String, String> headers, String name) {
        if (headers == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }
}
