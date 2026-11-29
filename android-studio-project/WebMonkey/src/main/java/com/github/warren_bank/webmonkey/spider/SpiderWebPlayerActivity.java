package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;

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

        root = new FrameLayout(this);
        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        // autoplay 带声音：不关掉手势限制就播不出来（minSdk 24，API 17+ 都有这个方法）。
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebChromeClient(new WebChromeClient() {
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
                + "<video src=\"" + src + "\" controls autoplay playsinline></video>"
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
