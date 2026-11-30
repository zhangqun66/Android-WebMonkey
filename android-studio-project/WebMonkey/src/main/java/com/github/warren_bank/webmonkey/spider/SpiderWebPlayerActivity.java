package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * SpiderWebPlayerActivity：第 6 期 fix10，播放器的“网页播放”退路。
 *
 * 背景（2026-11-30 08:03 用户 curl 诊断，决定性结果）：
 * Go 的 /api/youtube/play 返回的就是一个普通渐进式 MP4 文件流
 * （Content-Type: video/mp4，ftypiso5/moov 在文件头，H.264），不是 HLS、
 * 不是 DASH、没有 302 跳转，不用再解析。但 MediaPlayer 播它会卡住：
 * Go 吐数据慢（准备用了 10 秒）+ Accept-Ranges: none（不支持断点续传），
 * MediaPlayer 播着播着就没数据了，只能停在那等；浏览器/Chrome 的缓冲
 * 大得多，同一个链接播得动。播放器代码已核对过：onPrepared 后会调
 * start()，没有应用侧自己暂停的 bug。
 *
 * 所以这里用 WebView（Chrome 内核）播同一个链接。localhost 的 Go 链接
 * 不需要自定义 header，Phase 3 那个“WebView 的 <video> 带不上 header”
 * 的限制在这里不成立。
 *
 * 做法：全屏一个 WebView，加载一段内置 HTML（<video src=URL controls
 * autoplay playsinline>）。WebChromeClient 处理视频全屏
 * （onShowCustomView / onHideCustomView）。布局直接用代码建 WebView，
 * 不再新加 layout xml。
 */
public class SpiderWebPlayerActivity extends Activity {

    private FrameLayout root;
    private WebView webView;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String url = getIntent() == null ? "" : getIntent().getStringExtra("playUrl");
        if (url == null) url = "";
        String logUrl = url.length() > 120 ? url.substring(0, 120) : url;
        SpiderLog.log("native webplayer open url=" + logUrl);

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
        webView = new WebView(this);
        // 第 7 期 fix9：有声音没画面——强制硬件层，排除渲染层问题；
        // 若仍无画面，看 console 诊断（videoWidth=0 就是视频轨道没解出来）。
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        // autoplay 带声音：不关掉手势限制就播不出来（minSdk 24，API 17+ 都有这个方法）。
        settings.setMediaPlaybackRequiresUserGesture(false);
        // 第 7 期 fix6：有些播放页要用到 DOM 存储；混内容也放行（Go 中继是 http，
        // 页面里万一嵌了 https 资源也不能被拦）。manifest 里本来就有
        // usesCleartextTraffic=true + networkSecurityConfig，http 被拦不是原因。
        settings.setDomStorageEnabled(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        // 第 7 期 fix6：之前这里是黑盒——只打出 open 一行，失败没有任何上报。
        // 现在加载错误、HTTP 错误、console 消息都写进 spider-debug.txt。
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                    WebResourceError error) {
                String url = request == null || request.getUrl() == null
                        ? "" : request.getUrl().toString();
                int code = error == null ? -1 : error.getErrorCode();
                String desc = error == null ? "" : String.valueOf(error.getDescription());
                SpiderLog.log("native webplayer error code=" + code + " desc=" + desc
                        + " url=" + url);
                Toast.makeText(SpiderWebPlayerActivity.this,
                        "网页播放出错：" + desc, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                    String failingUrl) {
                SpiderLog.log("native webplayer error code=" + errorCode + " desc=" + description
                        + " url=" + failingUrl);
                Toast.makeText(SpiderWebPlayerActivity.this,
                        "网页播放出错：" + description, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                    WebResourceResponse errorResponse) {
                String url = request == null || request.getUrl() == null
                        ? "" : request.getUrl().toString();
                int code = errorResponse == null ? -1 : errorResponse.getStatusCode();
                SpiderLog.log("native webplayer http error code=" + code + " url=" + url);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage msg) {
                String text = msg == null ? "" : String.valueOf(msg.message());
                SpiderLog.log("native webplayer console " + text);
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                // <video> 点全屏按钮时，Chrome 会把视频画面以 custom view 交过来：
                // 直接盖满整个根布局；退出时再还回去。
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                root.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                root.removeView(customView);
                customView = null;
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    customViewCallback = null;
                }
            }
        });

        webView.loadDataWithBaseURL(null, buildHtml(url), "text/html", "UTF-8", null);
    }

    /** 内置播放页：URL 只做 HTML 转义后拼进 src，不做任何解析。 */
    private static String buildHtml(String url) {
        String src = escapeHtml(url);
        return "<!DOCTYPE html><html><head>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no\">"
                + "<style>html,body{margin:0;padding:0;width:100%;height:100%;background:#000;}"
                + "video{width:100%;height:100%;background:#000;object-fit:contain;}</style>"
                + "</head><body>"
                // 第 7 期 fix6：视频报错 / 卡住 / play() 被拒都经 console.error 上报，
                // 再由 WebChromeClient.onConsoleMessage 写进日志，不再黑盒。
                + "<video id=\"v\" src=\"" + src + "\" controls autoplay playsinline></video>"
                + "<script>"
                + "var v=document.getElementById('v');"
                + "v.addEventListener('error',function(){"
                + "console.error('video error code='+(v.error?v.error.code:-1));});"
                + "v.addEventListener('stalled',function(){console.error('video stalled');});"
                + "var p=v.play();"
                + "if(p&&p.catch){p.catch(function(e){console.error('video play failed: '+e);});}"
                // 第 7 期 fix9：有声音没画面——加三段诊断，区分“视频轨道没解出来
                // （编解码器不支持，videoWidth=0）”还是“渲染问题”。
                + "v.addEventListener('loadedmetadata',function(){"
                + "console.error('video meta w='+v.videoWidth+' h='+v.videoHeight+' dur='+v.duration);});"
                + "v.addEventListener('playing',function(){"
                + "console.error('video playing w='+v.videoWidth+' h='+v.videoHeight+' t='+v.currentTime);});"
                + "setTimeout(function(){"
                + "if(v.videoWidth===0 && v.currentTime>0){"
                + "console.error('video no video track (videoWidth=0) - codec maybe unsupported');}"
                + "},5000);"
                + "</script>"
                + "</body></html>";
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') out.append("&amp;");
            else if (c == '"') out.append("&quot;");
            else if (c == '\'') out.append("&#39;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else out.append(c);
        }
        return out.toString();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    public void onBackPressed() {
        // 视频正在全屏时，返回键先退出全屏；否则直接关本页回播放页。
        if (customView != null) {
            WebChromeClient client = webView == null ? null : webView.getWebChromeClient();
            if (client != null) client.onHideCustomView();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                root.removeView(webView);
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }
}
