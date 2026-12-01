package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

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
 * 做法：建一个 1x1 像素、不可见的 WebView，挂在播放页的根布局里
 * （必须挂在布局里 JS 才能正常跑，不要用 GONE）；用解析页的 header
 * 当初始请求头加载解析页；WebViewClient 的 shouldInterceptRequest
 * （两个签名都重写）和 shouldOverrideUrlLoading 拦截其中的媒体地址，
 * 只取第一个；20 秒没嗅到就超时。所有回调都在主线程回。
 *
 * 注意：有些解析页是 JS 发请求取 JSON 再拼出地址的，网络层嗅不到那种，
 * 超时后走失败选择框——这是已知限制，见 APPLY 文档。
 *
 * fix8：shouldInterceptRequest（API 21+ 版）顺手把浏览器发请求时的 header
 *（Referer、User-Agent）也抓下来，-13 重试时合并进 MPV 的 header 再试一次。
 * Java 8、无 lambda、无 androidx。
 */
public class SpiderSniffer {

    /** 嗅探结果回调（都在主线程回）。 */
    public interface Listener {
        /** 嗅到第一个媒体地址。requestHeaders 是浏览器发请求时的 header。 */
        void onFound(String url, Map<String, String> requestHeaders);

        /** 20 秒内没嗅到。 */
        void onTimeout();
    }

    private static final long TIMEOUT_MS = 20000;

    private final Activity activity;
    private final FrameLayout parent;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WebView webView;
    private Runnable timeoutTask;
    private boolean done = false;
    private boolean destroyed = false;
    // fix27 诊断：记下前 40 个拦截到的请求地址，看播放页到底发了什么
    //（只记前 40 条，避免日志爆炸；命中媒体地址时 checkHit 另行处理）。
    private int logCount = 0;

    /** 记一条嗅探到的请求地址（最多前 40 条）。 */
    private synchronized void logUrl(String url) {
        if (logCount >= 40) return;
        logCount++;
        SpiderLog.log("native sniffer url " + logCount + " " + url);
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

    /** 开始嗅探：必须在主线程调。 */
    public void start(final String url, final Map<String, String> headers) {
        if (destroyed || done) return;
        try {
            webView = new WebView(activity);
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            // fix28：原版 TVBox CustomWebView 就有这一行，我们之前漏了——
            // WebView 默认要求用户手势才能播媒体，1 像素隐形 WebView 没人能点，
            // 播放页的 ArtPlayer 永远不开始加载，m3u8 请求根本不发，嗅探 20 秒超时。
            // 设成 false 才能让视频自动加载，原版就是这么播 4kvm 的。
            settings.setMediaPlaybackRequiresUserGesture(false);
            // 解析页有时认 UA，有就用 playerContent 给的，没有就用 WebView 默认的。
            String ua = findHeader(headers, "User-Agent");
            if (ua != null && ua.length() > 0) settings.setUserAgentString(ua);
            webView.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view,
                        WebResourceRequest request) {
                    if (request != null && request.getUrl() != null) {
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
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    // fix30：真机浏览器对照证实——4kvm 播放页加载完并不自动播，
                    // 中央是个大播放按钮，要点一下才加载视频（地址是 WASM 现算的，
                    // 点之前根本没有媒体请求）。fix28 的一次性 video.play() 没用，
                    // 因为 onPageFinished 时播放器还没建好、连 <video> 都没有。
                    // 所以这里注入一个驱动，每 1.5 秒试一次、最多 12 次（18 秒，
                    // 在 20 秒超时内）：触发剧集加载（调 episodeManager 的
                    // autoLoadCurrentEpisode，走 WASM 算地址 + 取数）、播所有
                    // video、调 ArtPlayer 实例 play()、没播起来时点一下播放器
                    // 区域。播起来就不再点，避免反复点把视频暂停了。
                    // 嗅探到地址或超时销毁 WebView 时，这个定时器跟着页面一起没了。
                    try {
                        view.evaluateJavascript(
                                "(function(){"
                                + "if(window.__zakaSniffDriver)return;"
                                + "window.__zakaSniffDriver=true;var n=0;"
                                + "function drive(){n++;"
                                + "if(n>12){clearInterval(window.__zakaSniffTimer);return;}"
                                + "try{"
                                + "var em=window.episodeManagerInstance;"
                                + "if(em&&em.autoLoadCurrentEpisode){em.autoLoadCurrentEpisode();}"
                                + "var vs=document.querySelectorAll('video');"
                                + "var anyPlaying=false;"
                                + "for(var i=0;i<vs.length;i++){var v=vs[i];"
                                + "if(!v.paused){anyPlaying=true;}"
                                + "try{v.play();}catch(e){}}"
                                + "var ap=window.artPlayerInstance;"
                                + "if(ap&&ap.player&&ap.player.play){try{ap.player.play();}catch(e){}}"
                                + "if(!anyPlaying){var box=document.querySelector('.video-player');"
                                + "if(box){box.click();}}"
                                + "}catch(e){}}"
                                + "drive();window.__zakaSniffTimer=setInterval(drive,1500);"
                                + "})();",
                                null);
                    } catch (Throwable ignored) {
                    }
                }
            });
            // 1x1 像素、不可见：必须挂在布局里 JS 才能正常跑，不要用 GONE。
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(1, 1);
            webView.setLayoutParams(lp);
            webView.setVisibility(View.INVISIBLE);
            parent.addView(webView);
            // 初始请求带上 playerContent 的 header（Referer 之类解析页可能要认）。
            Map<String, String> extra = headers == null
                    ? new HashMap<String, String>() : headers;
            webView.loadUrl(url, extra);
            timeoutTask = new Runnable() {
                @Override
                public void run() {
                    onTimeoutInner();
                }
            };
            handler.postDelayed(timeoutTask, TIMEOUT_MS);
        } catch (Throwable e) {
            SpiderLog.log("native sniffer fail start " + e);
            destroy();
            postTimeout();
        }
    }

    /** 命中一个媒体地址：只取第一个，其余忽略（拦截在 IO 线程跑，所以要同步）。 */
    private synchronized void checkHit(final String url,
            final Map<String, String> requestHeaders) {
        if (done || destroyed) return;
        if (!isMediaUrl(url)) return;
        done = true;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                cleanupWebView();
                if (listener != null) listener.onFound(url, requestHeaders);
            }
        });
    }

    /** 20 秒超时回调（主线程）。 */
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
        if (timeoutTask != null) {
            handler.removeCallbacks(timeoutTask);
            timeoutTask = null;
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
