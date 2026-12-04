package com.github.warren_bank.webmonkey.spider;

/*
 * fix51：从用户发的 spider_0_4atf.zip 移植（原 com.github.catvod.spider.MusicUiManager，
 * 1209 行），只改两处，其余原样：
 *   (1) 包名改成宿主 spider 包；
 *   (2) open() 里 Init.getActivity() 改成 SpiderDialogBridge.getForegroundActivity()
 *       （fix18 同款改法；Init 是 jar 的静态 Activity 持有类，宿主没有）。
 * 作用：带歌词的音乐播放器。Dialog + WebView，自带 inline HTML/JS 渲染歌词
 * （loadDataWithBaseURL，不拉 CDN）；openMusicPlayer(paramsJson) 接受的键：
 * title / cover / realUrl(或 url/playUrl) / lrcContent(或 lrc/lyric) /
 * playlist / playIndex。歌词文本由调用方（py 服务经 MusicBridgeServer 发来）
 * 直接带在 params 里，本文件自己不取歌词。
 * MediaProvider / 127.0.0.1:1988 / netease API 那条 requireMedia 兜底链路原样保留，
 * 只有播放列表里某首歌只有 id 没有直链时才走得到；桥接路径（params 带 realUrl）
 * 不需要它。
 */

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public class MusicUiManager {

    private Context mContext;
    private Handler mHandler = new Handler(Looper.getMainLooper());
    private FrameLayout wrapper;
    private WebView webView;
    private Dialog mDialog;
    private boolean isActive = false;
    private boolean isMinimized = false;
    private Activity mActivity;

    private float floatPosX = -1;
    private float floatPosY = -1;

    private static volatile MediaProvider sGlobalMediaProvider = null;
    private MediaProvider mediaProvider;

    // fix79：<audio> 拉直链时 WebView 不带 Referer/User-Agent，CDN
    // 不回包（不报错、一直挂起，play() 永远等不到数据，29 秒也不出声）。
    // mpv 能播就是因为它带了这两个头。这里用 shouldInterceptRequest
    // 把音频请求拦下来，用 Java 自己带头去拉，再把流交给 WebView。
    // volatile + 每次换新 Map：拦截跑在后台线程，读写不加锁也安全。
    private volatile Map<String, String> audioHeaders = new HashMap<String, String>();
    private volatile String audioUrl = "";

    public void setAudioHeaders(String url, Map<String, String> headers) {
        if (url != null) audioUrl = url;
        if (headers == null) {
            audioHeaders = new HashMap<String, String>();
        } else {
            audioHeaders = new HashMap<String, String>(headers);
        }
    }

    // fix80：用系统原生 MediaPlayer 代替 WebView 的 <audio> 播音频。
    // WebView 的 <audio> 不带 Referer/User-Agent，CDN 不回包，play()
    // 挂起几十秒也不出声；拦截器又拦不到网易那种无后缀、每次换
    // 时间戳的直链。MediaPlayer 的 setDataSource 可以直接带头，
    // 和 mpv 一样能播。WebView 只留着显示歌词和歌单，声音走原生。
    // 位置每 250ms 回传给页面，歌词高亮和进度条照常走。
    private MediaPlayer nativePlayer;
    private boolean nativePrepared = false;
    private String nativeCurrentUrl = "";

    private void evalJs(final String js) {
        mHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (webView != null) webView.evaluateJavascript("javascript:" + js, null);
                } catch (Throwable ignored) {}
            }
        });
    }

    private final Runnable nativePosUpdater = new Runnable() {
        @Override public void run() {
            try {
                if (nativePlayer == null) return;
                int posMs = 0, durMs = 0;
                boolean playing = false;
                try { posMs = nativePlayer.getCurrentPosition(); } catch (Throwable ignored) {}
                try { durMs = nativePlayer.getDuration(); } catch (Throwable ignored) {}
                try { playing = nativePlayer.isPlaying(); } catch (Throwable ignored) {}
                evalJs("window.onNativeTimeUpdate&&window.onNativeTimeUpdate(" + (posMs / 1000.0) + "," + (durMs / 1000.0) + "," + playing + ")");
                if (playing) mHandler.postDelayed(this, 250);
            } catch (Throwable ignored) {}
        }
    };

    private void startNativePosUpdates() {
        mHandler.removeCallbacks(nativePosUpdater);
        mHandler.post(nativePosUpdater);
    }

    private void stopNativePosUpdates() {
        mHandler.removeCallbacks(nativePosUpdater);
    }

    private void releaseNativePlayer() {
        stopNativePosUpdates();
        try {
            if (nativePlayer != null) {
                try { nativePlayer.stop(); } catch (Throwable ignored) {}
                try { nativePlayer.release(); } catch (Throwable ignored) {}
                nativePlayer = null;
            }
        } catch (Throwable ignored) {}
        nativePrepared = false;
        nativeCurrentUrl = "";
    }

    private void nativePlayInternal(final String url) {
        mHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (url == null || url.length() == 0) return;
                    if (nativePlayer == null) {
                        nativePlayer = new MediaPlayer();
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            nativePlayer.setAudioAttributes(new AudioAttributes.Builder()
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .build());
                        } else {
                            nativePlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
                        }
                        nativePlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                            @Override public void onPrepared(MediaPlayer mp) {
                                nativePrepared = true;
                                try { mp.start(); } catch (Throwable ignored) {}
                                int durMs = 0;
                                try { durMs = mp.getDuration(); } catch (Throwable ignored) {}
                                evalJs("window.onNativePrepared&&window.onNativePrepared(" + (durMs / 1000.0) + ")");
                                evalJs("window.onNativePlaying&&window.onNativePlaying()");
                                startNativePosUpdates();
                            }
                        });
                        nativePlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                            @Override public void onCompletion(MediaPlayer mp) {
                                stopNativePosUpdates();
                                evalJs("window.onNativeEnded&&window.onNativeEnded()");
                            }
                        });
                        nativePlayer.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                            @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                                stopNativePosUpdates();
                                SpiderLog.log("native music native error what=" + what + " extra=" + extra);
                                evalJs("window.onNativeError&&window.onNativeError('what=" + what + " extra=" + extra + "')");
                                return true;
                            }
                        });
                    }
                    // 同一首且已就绪：直接恢复播，不用重新拉流。
                    if (nativePrepared && url.equals(nativeCurrentUrl)) {
                        try {
                            if (!nativePlayer.isPlaying()) nativePlayer.start();
                            evalJs("window.onNativePlaying&&window.onNativePlaying()");
                            startNativePosUpdates();
                        } catch (Throwable ignored) {}
                        return;
                    }
                    nativePrepared = false;
                    nativeCurrentUrl = url;
                    try { nativePlayer.reset(); } catch (Throwable ignored) {}
                    Map<String, String> hdrs = audioHeaders;
                    if (hdrs != null && !hdrs.isEmpty()) {
                        nativePlayer.setDataSource(mContext, Uri.parse(url), new HashMap<String, String>(hdrs));
                    } else {
                        nativePlayer.setDataSource(url);
                    }
                    SpiderLog.log("native music native play urlLen=" + url.length() + " headers=" + (hdrs == null ? 0 : hdrs.size()));
                    nativePlayer.prepareAsync();
                } catch (Throwable t) {
                    SpiderLog.log("native music nativePlay fail: " + t);
                    evalJs("window.onNativeError&&window.onNativeError('play fail')");
                }
            }
        });
    }

    private void nativePauseInternal() {
        mHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (nativePlayer != null && nativePlayer.isPlaying()) {
                        nativePlayer.pause();
                    }
                    stopNativePosUpdates();
                    evalJs("window.onNativePaused&&window.onNativePaused()");
                } catch (Throwable ignored) {}
            }
        });
    }

    private void nativeSeekInternal(final double sec) {
        mHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (nativePlayer != null && nativePrepared) {
                        nativePlayer.seekTo((int) (sec * 1000));
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    public interface BackHandler {
        boolean onBack();
    }

    private static volatile BackHandler sGlobalBackHandler = null;

    public static void setGlobalBackHandler(BackHandler handler) {
        sGlobalBackHandler = handler;
    }

    public static BackHandler getGlobalBackHandler() {
        return sGlobalBackHandler;
    }

    public interface MediaProvider {
        String[] fetchMedia(String htmlUrl);
    }

    public MusicUiManager(Context context) {
        this.mContext = context;
    }

    public void setMediaProvider(MediaProvider provider) {
        this.mediaProvider = provider;
        sGlobalMediaProvider = provider;
    }

    public void openMusicPlayer(String paramsJson) {
        try {
            JSONObject obj = new JSONObject(paramsJson);
            String title = obj.optString("title", "");
            String cover = obj.optString("cover", "");
            String url = obj.optString("realUrl", obj.optString("url", obj.optString("playUrl", "")));
            String lrc = obj.optString("lrcContent", obj.optString("lrc", obj.optString("lyric", "")));
            String plistStr = obj.optString("playlist", "[]");
            JSONArray playlist = new JSONArray(plistStr);
            int index = obj.optInt("playIndex", obj.optInt("index", 0));
            open(title, cover, url, lrc, playlist, index);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void playIndex(final int index) {
        mHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript("javascript:playIndex(" + index + ")", null);
            }
        });
    }

    public void open(String title, String cover, String mp3Url, String lrcContent, JSONArray playlist, int startIndex) {
        if (isActive) closePlayer();
        mHandler.post(() -> {
            try {
                Activity act = SpiderDialogBridge.getForegroundActivity();
                if (act == null) return;
                mActivity = act;
                isActive = true;
                isMinimized = false;

                wrapper = new FrameLayout(act) {
                    private float initialX, initialY;
                    private float initialTouchX, initialTouchY;
                    private boolean isDragging = false;
                    private final int TOUCH_SLOP = 10;

                    @Override
                    public boolean dispatchTouchEvent(MotionEvent ev) {
                        if (!isMinimized) {
                            return super.dispatchTouchEvent(ev);
                        }
                        switch (ev.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                initialTouchX = ev.getRawX();
                                initialTouchY = ev.getRawY();
                                if (mDialog != null && mDialog.getWindow() != null) {
                                    WindowManager.LayoutParams wlp = mDialog.getWindow().getAttributes();
                                    initialX = wlp.x;
                                    initialY = wlp.y;
                                }
                                isDragging = false;
                                super.dispatchTouchEvent(ev);
                                return true;

                            case MotionEvent.ACTION_MOVE:
                                float dx = ev.getRawX() - initialTouchX;
                                float dy = ev.getRawY() - initialTouchY;
                                if (Math.hypot(dx, dy) > TOUCH_SLOP) {
                                    if (!isDragging) {
                                        isDragging = true;
                                        MotionEvent cancelEvent = MotionEvent.obtain(ev);
                                        cancelEvent.setAction(MotionEvent.ACTION_CANCEL);
                                        super.dispatchTouchEvent(cancelEvent);
                                        cancelEvent.recycle();
                                    }
                                    float newX = initialX + dx;
                                    float newY = initialY + dy;
                                    DisplayMetrics dm = getResources().getDisplayMetrics();
                                    newX = Math.max(0, Math.min(newX, dm.widthPixels - getWidth()));
                                    newY = Math.max(0, Math.min(newY, dm.heightPixels - getHeight()));

                                    if (mDialog != null && mDialog.getWindow() != null) {
                                        Window win = mDialog.getWindow();
                                        WindowManager.LayoutParams wlp = win.getAttributes();
                                        wlp.x = (int) newX;
                                        wlp.y = (int) newY;
                                        win.setAttributes(wlp);
                                    }
                                    floatPosX = newX;
                                    floatPosY = newY;
                                    return true;
                                }
                                break;

                            case MotionEvent.ACTION_UP:
                            case MotionEvent.ACTION_CANCEL:
                                if (isDragging) {
                                    isDragging = false;
                                    return true;
                                }
                                break;
                        }
                        return super.dispatchTouchEvent(ev);
                    }
                };

                wrapper.setBackgroundColor(Color.TRANSPARENT);
                wrapper.setFocusable(true);
                wrapper.setFocusableInTouchMode(true);

                webView = new WebView(act);
                initWebSettings(webView);
                webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

                String html = getAplayerHtml(title, cover, mp3Url, lrcContent, playlist.toString(), startIndex);
                webView.loadDataWithBaseURL("https://www.22a5.com", html, "text/html", "utf-8", null);

                wrapper.addView(webView, new FrameLayout.LayoutParams(-1, -1));

                mDialog = new Dialog(act, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
                mDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
                Window win = mDialog.getWindow();
                if (win != null) {
                    win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                    win.setDimAmount(0f);
                    win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                    win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
                    win.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
                    win.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
                    win.setFormat(PixelFormat.TRANSLUCENT);

                    WindowManager.LayoutParams lp = win.getAttributes();
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.gravity = Gravity.TOP | Gravity.LEFT;
                    lp.x = 0;
                    lp.y = 0;
                    lp.format = PixelFormat.TRANSLUCENT;
                    win.setAttributes(lp);

                    if (win.getDecorView() != null) {
                        win.getDecorView().setBackgroundColor(Color.TRANSPARENT);
                    }
                }
                mDialog.setContentView(wrapper);
                mDialog.setCanceledOnTouchOutside(false);
                mDialog.setCancelable(false);
                mDialog.setOnKeyListener((dialog, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        if (keyCode == KeyEvent.KEYCODE_BACK) {
                            if (!isMinimized) {
                                closePlayerAndBack();
                                return true;
                            }
                            return false;
                        }
                        if (keyCode == KeyEvent.KEYCODE_MENU) {
                            setMinimizeMode(!isMinimized);
                            return true;
                        }
                    }
                    return false;
                });
                mDialog.show();
                wrapper.requestFocus();
            } catch (Exception e) {
                e.printStackTrace();
                isActive = false;
            }
        });
    }

    private void setMinimizeMode(boolean mini) {
        if (mDialog == null || mActivity == null) return;
        isMinimized = mini;
        Window win = mDialog.getWindow();
        if (win == null) return;
        WindowManager.LayoutParams lp = win.getAttributes();
        DisplayMetrics dm = mActivity.getResources().getDisplayMetrics();

        final float miniRadiusPx = 27 * dm.density;

        if (mini) {
            int floatW = (int) (215 * dm.density + 0.5f);
            int floatH = (int) (54 * dm.density + 0.5f);
            lp.width = floatW;
            lp.height = floatH;
            lp.gravity = Gravity.TOP | Gravity.LEFT;

            if (floatPosX < 0 || floatPosY < 0) {
                floatPosX = dm.widthPixels - floatW - (16 * dm.density);
                floatPosY = dm.heightPixels * 0.58f;
            }
            lp.x = (int) floatPosX;
            lp.y = (int) floatPosY;

            // ★★★ 核心修复：浮窗必须同时加上 FLAG_NOT_FOCUSABLE 和 FLAG_NOT_TOUCH_MODAL！
            // 彻底交出系统输入法与按键焦点，底层的 TVBox 搜索框才能正常唤起输入法键盘！
            win.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);

            wrapper.setFocusable(false);
            wrapper.setFocusableInTouchMode(false);
            wrapper.clearFocus();

            applyRoundClip(win, miniRadiusPx, true);
        } else {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.x = 0;
            lp.y = 0;

            // ★ 全屏模式恢复严格模态与焦点，收回遥控器控制权
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);

            wrapper.setFocusable(true);
            wrapper.setFocusableInTouchMode(true);
            wrapper.requestFocus();

            applyRoundClip(win, 0, false);
        }

        lp.format = PixelFormat.TRANSLUCENT;
        win.setAttributes(lp);
        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        if (win.getDecorView() != null) {
            win.getDecorView().setBackgroundColor(Color.TRANSPARENT);
        }
        if (webView != null) {
            webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            webView.setBackgroundColor(Color.TRANSPARENT);
            webView.invalidate();
        }

        if (webView != null) {
            webView.evaluateJavascript("javascript:window.setMiniMode(" + mini + ")", null);
        }
    }

    private void applyRoundClip(final Window win, final float radiusPx, final boolean enable) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        final View decor = win.getDecorView();
        if (decor == null) return;

        decor.post(() -> {
            try {
                if (!enable) {
                    decor.setClipToOutline(false);
                    decor.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
                    return;
                }
                decor.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        if (view.getWidth() <= 0 || view.getHeight() <= 0) return;
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                    }
                });
                decor.setClipToOutline(true);
                decor.invalidateOutline();
            } catch (Throwable ignored) {}
        });
    }

    private View findHostTopDecorView() {
        try {
            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgClass.getMethod("getInstance").invoke(null);
            Field rootsField = wmgClass.getDeclaredField("mRoots");
            rootsField.setAccessible(true);
            ArrayList<?> roots = (ArrayList<?>) rootsField.get(wmg);
            if (roots == null) return null;
            for (int i = roots.size() - 1; i >= 0; i--) {
                Object root = roots.get(i);
                Method getView = root.getClass().getMethod("getView");
                getView.setAccessible(true);
                View v = (View) getView.invoke(root);
                if (v == null || !v.isAttachedToWindow()) continue;
                if (v == wrapper) continue;
                return v;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void closePlayerAndBack() {
        final Activity act = mActivity;
        final View hostDecor = findHostTopDecorView();
        closePlayer();

        final BackHandler handler = sGlobalBackHandler;

        Runnable dispatchBack = () -> {
            if (handler != null) {
                try {
                    if (handler.onBack()) return;
                } catch (Throwable ignored) {}
            }
            try {
                KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
                KeyEvent up   = new KeyEvent(KeyEvent.ACTION_UP,   KeyEvent.KEYCODE_BACK);
                if (hostDecor != null && hostDecor.isAttachedToWindow()) {
                    hostDecor.dispatchKeyEvent(down);
                    hostDecor.dispatchKeyEvent(up);
                } else if (act != null) {
                    act.dispatchKeyEvent(down);
                    act.dispatchKeyEvent(up);
                }
            } catch (Exception ignored) {}
        };

        if (hostDecor != null) {
            hostDecor.postDelayed(dispatchBack, 200);
        } else if (act != null) {
            act.getWindow().getDecorView().postDelayed(dispatchBack, 200);
        }
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void setMini(boolean mini) {
            mHandler.post(() -> setMinimizeMode(mini));
        }

        @JavascriptInterface
        public void closeAll() {
            mHandler.post(() -> {
                if (isMinimized) {
                    closePlayer();
                } else {
                    closePlayerAndBack();
                }
            });
        }

        @JavascriptInterface
        public void logAudio(String msg) {
            SpiderLog.log("native music audio " + msg);
        }

        // fix80：JS 里的 <audio> 已换成原生 MediaPlayer 的壳，
        // 播/停/拖进度都走这里。nativePlay 同一首是恢复，
        // 换首是重新拉流（带头）。
        @JavascriptInterface
        public void nativePlay(String url) {
            nativePlayInternal(url);
        }

        @JavascriptInterface
        public void nativePause() {
            nativePauseInternal();
        }

        @JavascriptInterface
        public void nativeSeek(double sec) {
            nativeSeekInternal(sec);
        }

        @JavascriptInterface
        public void requireMedia(String id, int index) {
            new Thread(() -> {
                String realUrl = "";
                String lrc = "";

                MediaProvider mp = (mediaProvider != null) ? mediaProvider : sGlobalMediaProvider;
                SpiderLog.log("native music requireMedia id=" + id + " idx=" + index
                        + " provider=" + (mp != null ? "yes" : "null"));
                if (mp != null) {
                    try {
                        String[] res = mp.fetchMedia(id);
                        if (res != null && res.length > 0 && res[0] != null) realUrl = res[0];
                        if (res != null && res.length > 1 && res[1] != null) lrc = res[1];
                        SpiderLog.log("native music requireMedia provider done urlLen=" + realUrl.length()
                                + " lrcLen=" + lrc.length());
                    } catch (Throwable t) {
                        SpiderLog.log("native music requireMedia provider fail: " + t);
                    }
                }

                if (realUrl.isEmpty()) {
                    try {
                        HttpURLConnection conn = (HttpURLConnection) new URL("http://127.0.0.1:1988/music?fetchMedia=" + id).openConnection();
                        conn.setConnectTimeout(3000);
                        conn.setReadTimeout(5000);
                        BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) sb.append(line);
                        reader.close();

                        JSONObject json = new JSONObject(sb.toString());
                        realUrl = json.optString("url");
                        lrc = json.optString("lrc");
                    } catch (Throwable ignored) {}
                }

                if (realUrl.isEmpty()) {
                    try {
                        String apiUrl = "https://music-api.gdstudio.xyz/api.php?types=url&source=netease&id=" + id + "&br=320";
                        HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
                        conn.setRequestProperty("User-Agent", "TVBox-Music/1.0");
                        conn.setConnectTimeout(5000);
                        conn.setReadTimeout(8000);
                        BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) sb.append(line);
                        reader.close();

                        JSONObject json = new JSONObject(sb.toString());
                        realUrl = json.optString("url");
                    } catch (Throwable ignored) {}
                }

                final String fUrl = realUrl;
                final String fLrc = lrc.isEmpty() ? "[00:00.00]请欣赏音乐" : lrc;
                mHandler.post(() -> {
                    if (webView != null) {
                        try {
                            String b64Url = Base64.encodeToString(fUrl.getBytes("UTF-8"), Base64.NO_WRAP);
                            String b64Lrc = Base64.encodeToString(fLrc.getBytes("UTF-8"), Base64.NO_WRAP);
                            webView.evaluateJavascript("javascript:window.onMediaFetched(" + index + ", '" + b64Url + "', '" + b64Lrc + "')", null);
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }
                });
            }).start();
        }

        @JavascriptInterface
        public String getFavorites() {
            try {
                Context ctx = (mActivity != null) ? mActivity : mContext;
                return ctx.getSharedPreferences("music_fav", Context.MODE_PRIVATE).getString("list", "[]");
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public boolean toggleFavorite(String itemJson) {
            try {
                Context ctx = (mActivity != null) ? mActivity : mContext;
                SharedPreferences sp = ctx.getSharedPreferences("music_fav", Context.MODE_PRIVATE);
                JSONArray arr = new JSONArray(sp.getString("list", "[]"));
                JSONObject item = new JSONObject(itemJson);
                String id = item.optString("id", item.optString("url"));

                boolean exists = false;
                JSONArray newArr = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    String cid = obj.optString("id", obj.optString("url"));
                    if (id.equals(cid)) {
                        exists = true;
                    } else {
                        newArr.put(obj);
                    }
                }
                if (!exists) newArr.put(item);
                sp.edit().putString("list", newArr.toString()).apply();
                return !exists;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void clearFavorites() {
            try {
                Context ctx = (mActivity != null) ? mActivity : mContext;
                ctx.getSharedPreferences("music_fav", Context.MODE_PRIVATE).edit().putString("list", "[]").apply();
            } catch (Exception e) {}
        }
    }

    private void initWebSettings(WebView wv) {
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        wv.setBackgroundColor(Color.TRANSPARENT);

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false;
                }
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    String url = request.getUrl().toString();
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        return false;
                    }
                }
                return true;
            }

            // fix79b：拦截改成“所有 http/https 请求都带头拉”。
            // 上一版只拦带 .mp3 后缀或等于 audioUrl 的请求，但网易
            // 直链（m701.music.126.net/...）既没后缀，每次解析
            // 还换时间戳，URL 对不上就悄悄 return null，连日志
            // 都没有——看着像拦截没跑，其实是过滤器把音频漏了。
            // 这个 WebView 只拉音频和封面图，封面带头也无害，
            // 失败一律返回 null 让 WebView 自己再试，不崩。
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return null;
                try {
                    String url = request.getUrl().toString();
                    if (url == null) return null;
                    if (!url.startsWith("http://") && !url.startsWith("https://")) return null;
                    Map<String, String> hdrs = audioHeaders;
                    if (hdrs == null || hdrs.isEmpty()) {
                        SpiderLog.log("native music audio intercept skip no-headers url=" + url);
                        return null;
                    }
                    SpiderLog.log("native music audio intercept try urlLen=" + url.length() + " host=" + request.getUrl().getHost());
                    HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(60000);
                    conn.setInstanceFollowRedirects(true);
                    Map<String, String> reqHdrs = request.getRequestHeaders();
                    if (reqHdrs != null) {
                        for (Map.Entry<String, String> e : reqHdrs.entrySet()) {
                            if (e.getKey() == null) continue;
                            String k = e.getKey();
                            if (k.equalsIgnoreCase("Referer") || k.equalsIgnoreCase("User-Agent")) continue;
                            conn.setRequestProperty(k, e.getValue());
                        }
                    }
                    for (Map.Entry<String, String> e : hdrs.entrySet()) {
                        if (e.getKey() == null || e.getValue() == null) continue;
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                    conn.connect();
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 400) {
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                        return null;
                    }
                    String contentType = conn.getContentType();
                    String mime = "audio/mpeg";
                    if (contentType != null && contentType.length() > 0) {
                        int semi = contentType.indexOf(';');
                        mime = (semi >= 0) ? contentType.substring(0, semi).trim() : contentType.trim();
                        if (mime.length() == 0) mime = "audio/mpeg";
                    }
                    Map<String, String> respHeaders = new HashMap<String, String>();
                    String len = conn.getHeaderField("Content-Length");
                    if (len != null) respHeaders.put("Content-Length", len);
                    String cr = conn.getHeaderField("Content-Range");
                    if (cr != null) respHeaders.put("Content-Range", cr);
                    String ar = conn.getHeaderField("Accept-Ranges");
                    if (ar != null) respHeaders.put("Accept-Ranges", ar);
                    String reason = conn.getResponseMessage();
                    if (reason == null) reason = "OK";
                    InputStream in = conn.getInputStream();
                    SpiderLog.log("native music audio intercept ok code=" + code + " mime=" + mime + " urlLen=" + url.length());
                    return new WebResourceResponse(mime, "", code, reason, respHeaders, in);
                } catch (Throwable t) {
                    return null;
                }
            }
        });
    }

    public void closePlayer() {
        if (!isActive) return;
        mHandler.post(() -> {
            try {
                releaseNativePlayer();
                if (webView != null) {
                    webView.removeJavascriptInterface("AndroidBridge");
                    webView.loadUrl("about:blank");
                    webView.destroy();
                    webView = null;
                }
                if (mDialog != null) {
                    try { mDialog.dismiss(); } catch (Exception ignored) {}
                    mDialog = null;
                }
                if (wrapper != null) {
                    ViewGroup parent = (ViewGroup) wrapper.getParent();
                    if (parent != null) parent.removeView(wrapper);
                    wrapper = null;
                }
                isActive = false;
                isMinimized = false;
                mActivity = null;
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }

    private String getAplayerHtml(String title, String cover, String mp3Url, String lrcContent, String playlistJson, int startIndex) {
        String encTitle = "";
        String encUrl = ""; String encCover = ""; String encLrc = ""; String encPlaylist = "";
        try {
            encTitle = URLEncoder.encode(title, "UTF-8").replace("+", "%20");
            encUrl = URLEncoder.encode(mp3Url, "UTF-8").replace("+", "%20");
            encCover = URLEncoder.encode(cover, "UTF-8").replace("+", "%20");
            encLrc = URLEncoder.encode(lrcContent, "UTF-8").replace("+", "%20");
            encPlaylist = URLEncoder.encode(playlistJson, "UTF-8").replace("+", "%20");
        } catch (Exception e) {}

        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\">" +
                "<meta name=\"referrer\" content=\"no-referrer\"><title>流光音乐</title><style>" +
                ":root{--pink:#ff2d87;--purple:#9d4edd;--cyan:#00f2fe;--mask1:rgba(255,45,135,0.18);--mask2:rgba(157,78,221,0.10);}" +
                "*{margin:0;padding:0;box-sizing:border-box;-webkit-tap-highlight-color:transparent;user-select:none;}" +
                "html,body{width:100%;height:100%;overflow:hidden;background:transparent!important;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;color:#fff;}" +
                "#cover-bg{position:fixed;top:-10%;left:-10%;width:120%;height:120%;background-size:cover;background-position:center;" +
                "filter:blur(28px) saturate(2.6) brightness(1.38);opacity:0.96;z-index:0;" +
                "transition:opacity .5s ease;transform:translate3d(0,0,0);will-change:opacity;backface-visibility:hidden;}" +
                "#stage-canvas{position:fixed;top:0;left:0;width:100%;height:100%;z-index:1;pointer-events:none;transform:translate3d(0,0,0);will-change:transform;}" +
                "#app{position:relative;z-index:2;width:100%;height:100%;display:flex;flex-direction:column;padding:36px 24px 26px 24px;" +
                "background:" +
                "radial-gradient(ellipse 90% 55% at 50% 8%, var(--mask1) 0%, var(--mask2) 40%, transparent 70%)," +
                "linear-gradient(180deg, rgba(12,10,30,0.18) 0%, rgba(15,10,38,0.38) 55%, rgba(18,10,42,0.58) 100%);" +
                "filter:brightness(1.06) saturate(1.08);" +
                "transition:opacity .3s ease;}" +
                ".nav-bar{position:absolute;top:24px;left:20px;right:20px;display:flex;justify-content:space-between;align-items:center;z-index:10;pointer-events:none;}" +
                ".nav-right{display:flex;gap:10px;pointer-events:auto;}" +
                ".nav-action-btn{width:38px;height:38px;border-radius:50%;background:rgba(0,0,0,0.35);border:1px solid rgba(255,255,255,0.22);display:flex;align-items:center;justify-content:center;color:#fff;cursor:pointer;pointer-events:auto;backdrop-filter:blur(6px);box-shadow:0 4px 12px rgba(0,0,0,0.3);transition:transform .15s;}" +
                ".nav-action-btn:active{transform:scale(0.88);}" +
                ".nav-action-btn svg{width:20px;height:20px;fill:currentColor;}" +
                "#close-full-btn{background:rgba(200,30,60,0.35);border-color:rgba(255,80,110,0.35);}" +
                ".header-info{text-align:center;margin-top:10px;margin-bottom:12px;flex-shrink:0;padding:0 44px;}" +
                ".song-title{font-size:24px;font-weight:700;margin-bottom:8px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;text-shadow:0 3px 12px rgba(0,0,0,0.85);}" +
                ".artist-tag{display:inline-flex;align-items:center;gap:8px;padding:4px 16px;background:rgba(0,0,0,0.25);border:1px solid rgba(255,255,255,0.25);border-radius:20px;backdrop-filter:blur(6px);}" +
                ".song-artist{font-size:13px;color:rgba(255,255,255,0.95);font-weight:500;}" +
                ".eq-bars{display:flex;align-items:flex-end;gap:2.5px;height:11px;}" +
                ".eq-bar{width:2.5px;height:3px;background:var(--cyan);border-radius:2px;}" +
                ".playing .eq-bar:nth-child(1){animation:bounce .8s infinite alternate ease-in-out;}" +
                ".playing .eq-bar:nth-child(2){animation:bounce 1.1s infinite alternate ease-in-out .2s;background:var(--pink);}" +
                ".playing .eq-bar:nth-child(3){animation:bounce .7s infinite alternate ease-in-out .4s;background:var(--purple);}" +
                "@keyframes bounce{0%{height:2px;}100%{height:11px;}}" +
                ".record-wrapper{display:flex;justify-content:center;align-items:center;margin:10px 0 16px 0;flex-shrink:0;position:relative;}" +
                ".halo-glow{position:absolute;width:235px;height:235px;border-radius:50%;background:radial-gradient(circle,rgba(157,78,221,0.75) 0%,rgba(255,45,135,0.6) 50%,transparent 72%);filter:blur(15px);opacity:0.7;transition:opacity .4s ease,transform .4s ease;pointer-events:none;transform:translate3d(0,0,0);}" +
                ".record-wrapper.is-playing .halo-glow{opacity:1;transform:scale(1.16);}" +
                ".album-art{width:215px;height:215px;border-radius:50%;background-size:cover;background-position:center;border:3.5px solid rgba(255,255,255,0.55);box-shadow:0 12px 26px rgba(0,0,0,0.55);position:relative;z-index:2;animation:spin 24s linear infinite;animation-play-state:paused;will-change:transform;backface-visibility:hidden;}" +
                ".album-art.playing{animation-play-state:running;}" +
                "@keyframes spin{100%{transform:rotate(360deg);}}" +
                ".lyrics-container{flex:1;display:flex;flex-direction:column;position:relative;margin:4px 0 16px 0;overflow:hidden;background:transparent!important;}" +
                ".lyrics-scroll-container{width:100%;height:100%;position:relative;overflow:hidden;-webkit-mask-image:linear-gradient(to bottom,transparent 0%,#000 22%,#000 78%,transparent 100%);mask-image:linear-gradient(to bottom,transparent 0%,#000 22%,#000 78%,transparent 100%);}" +
                ".lyrics-content{width:100%;position:absolute;top:42%;transform:translate3d(0,-50%,0);transition:transform .5s cubic-bezier(0.25,1,0.5,1);will-change:transform;}" +
                ".lyric-line{height:46px;line-height:46px;font-size:16px;text-align:center;padding:0 16px;color:rgba(255,255,255,0.55);transition:color .3s ease,transform .3s ease;transform-origin:center;will-change:transform;font-weight:500;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;text-shadow:0 2px 8px rgba(0,0,0,0.9);}" +
                ".lyric-line.active{color:#fff;font-weight:800;transform:scale(1.14);opacity:1;text-shadow:0 0 20px rgba(255,45,135,0.8),0 0 35px rgba(157,78,221,0.6);}" +
                ".lyric-line.prev,.lyric-line.next{color:rgba(255,255,255,0.85);opacity:0.9;transform:scale(1.02);}" +
                ".player-controls{margin-top:auto;z-index:3;}" +
                ".progress-container{margin-bottom:22px;}" +
                ".progress-bar{width:100%;height:5px;background:rgba(255,255,255,0.25);border-radius:6px;position:relative;cursor:pointer;}" +
                ".progress-fill{height:100%;background:linear-gradient(90deg,var(--cyan),var(--purple),var(--pink));border-radius:6px;width:0%;transition:width .5s linear;}" +
                ".progress-thumb{position:absolute;top:50%;transform:translate(-50%,-50%);width:15px;height:15px;background:#fff;border-radius:50%;box-shadow:0 0 8px rgba(255,255,255,0.6);}" +
                ".time-display{display:flex;justify-content:space-between;font-size:12px;font-weight:600;color:rgba(255,255,255,0.9);margin-top:8px;font-variant-numeric:tabular-nums;text-shadow:0 1px 4px rgba(0,0,0,0.6);}" +
                ".control-buttons{display:flex;justify-content:center;align-items:center;gap:36px;position:relative;}" +
                ".control-btn{background:transparent;border:none;color:#fff;cursor:pointer;display:flex;align-items:center;justify-content:center;transition:transform .2s;opacity:0.95;}" +
                ".control-btn:active{transform:scale(0.88);}" +
                ".control-btn.play-pause{width:68px;height:68px;background:linear-gradient(135deg,#ff2d87,#9d4edd);border-radius:50%;border:2.5px solid rgba(255,255,255,0.65);box-shadow:0 10px 28px rgba(255,45,135,0.7);opacity:1;}" +
                ".control-btn svg{width:28px;height:28px;fill:currentColor;filter:drop-shadow(0 2px 6px rgba(0,0,0,0.6));}" +
                ".control-btn.play-pause svg{width:34px;height:34px;}" +
                ".playlist-toggle-wrapper{position:absolute;right:0;background:rgba(0,0,0,0.25);border:1px solid rgba(255,255,255,0.25);width:44px;height:44px;border-radius:50%;}" +
                ".playlist-toggle-wrapper svg{width:20px;height:20px;}" +
                ".play-icon,.pause-icon{display:none;}.playing .pause-icon,.paused .play-icon{display:block;}" +
                ".no-lyrics{text-align:center;color:rgba(255,255,255,0.6);font-size:16px;padding:40px 0;}" +
                ".modal-overlay{position:fixed;top:0;left:0;width:100%;height:100%;background:rgba(0,0,0,0.65);z-index:90;opacity:0;pointer-events:none;transition:opacity .3s ease;}" +
                ".modal-overlay.open{opacity:1;pointer-events:auto;}" +
                ".playlist-modal{position:fixed;left:14px;right:14px;bottom:16px;max-height:72%;background:rgba(18,20,34,0.95);border:1px solid rgba(255,255,255,0.18);box-shadow:0 24px 60px rgba(0,0,0,0.85);border-radius:26px;z-index:100;display:flex;flex-direction:column;transform:translate3d(0, 115%, 0);transition:transform .35s cubic-bezier(0.2, 0.95, 0.25, 1);overflow:hidden;will-change:transform;}" +
                ".modal-overlay.open .playlist-modal{transform:translate3d(0, 0, 0);}" +
                ".drawer-header{padding:16px 18px 12px 18px;display:flex;align-items:center;justify-content:space-between;border-bottom:1px solid rgba(255,255,255,0.08);flex-shrink:0;}" +
                ".header-left{display:flex;align-items:center;gap:8px;}" +
                ".header-left h3{font-size:16px;font-weight:700;color:#fff;}" +
                ".song-badge{font-size:11px;padding:2px 8px;border-radius:20px;background:rgba(255,45,135,0.25);color:var(--pink);border:1px solid rgba(255,45,135,0.35);font-weight:600;}" +
                ".close-drawer{background:rgba(255,255,255,0.08);border:none;color:rgba(255,255,255,0.8);width:32px;height:32px;border-radius:50%;font-size:14px;cursor:pointer;display:flex;align-items:center;justify-content:center;}" +
                ".drawer-content{flex:1;overflow-y:auto;padding:10px;overscroll-behavior:contain;-webkit-overflow-scrolling:touch;}" +
                ".drawer-content::-webkit-scrollbar{width:4px;}" +
                ".drawer-content::-webkit-scrollbar-thumb{background:rgba(255,255,255,0.2);border-radius:4px;}" +
                ".playlist-item{display:flex;align-items:center;padding:9px 12px;border-radius:16px;cursor:pointer;margin-bottom:6px;background:rgba(255,255,255,0.03);border:1px solid transparent;}" +
                ".playlist-item.active{background:linear-gradient(90deg, rgba(255,45,135,0.2), rgba(157,78,221,0.18));border:1px solid rgba(255,45,135,0.4);}" +
                ".cover-container{position:relative;width:48px;height:48px;flex-shrink:0;margin-right:12px;}" +
                ".playlist-item img{width:100%;height:100%;border-radius:12px;object-fit:cover;background:#1a1c24;}" +
                ".playing-wave{position:absolute;bottom:4px;right:4px;display:none;gap:2px;background:rgba(0,0,0,0.7);padding:2px 3px;border-radius:4px;}" +
                ".playlist-item.active .playing-wave{display:flex;}" +
                ".wave-bar{width:2px;height:8px;background:var(--pink);border-radius:1px;animation:waveJump .6s infinite alternate ease-in-out;}" +
                ".wave-bar:nth-child(2){animation-delay:.2s;background:var(--cyan);height:11px;}" +
                ".wave-bar:nth-child(3){animation-delay:.4s;background:var(--purple);height:6px;}" +
                "@keyframes waveJump{0%{transform:scaleY(0.3);}100%{transform:scaleY(1.2);}}" +
                ".item-info{flex:1;overflow:hidden;display:flex;flex-direction:column;justify-content:center;gap:3px;}" +
                ".item-title{font-size:14px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;color:rgba(255,255,255,0.88);}" +
                ".playlist-item.active .item-title{color:#fff;font-weight:700;}" +
                ".item-sub{font-size:11px;color:rgba(255,255,255,0.45);}" +
                ".item-index{font-size:11px;font-weight:700;color:rgba(255,255,255,0.35);width:18px;text-align:center;margin-right:4px;}" +
                ".playlist-item.active .item-index{color:var(--pink);}" +
                "#mini-capsule{display:none;width:100%;height:100%;border-radius:27px;background:rgba(18,20,34,0.92);border:1.5px solid rgba(255,255,255,0.22);box-shadow:0 8px 24px rgba(0,0,0,0.75);backdrop-filter:blur(16px);align-items:center;padding:0 8px;cursor:move;box-sizing:border-box;}" +
                ".capsule-left{display:flex;align-items:center;flex:1;overflow:hidden;gap:8px;cursor:pointer;}" +
                ".capsule-cover{width:38px;height:38px;border-radius:50%;background-size:cover;background-position:center;border:1.5px solid rgba(255,255,255,0.45);flex-shrink:0;}" +
                ".capsule-info{display:flex;flex-direction:column;gap:1px;overflow:hidden;}" +
                ".capsule-title{font-size:12px;font-weight:700;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}" +
                ".capsule-sub{font-size:10px;color:rgba(255,255,255,0.55);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}" +
                ".capsule-actions{display:flex;align-items:center;gap:4px;margin-left:4px;}" +
                ".capsule-btn{background:transparent;border:none;color:#fff;width:30px;height:30px;border-radius:50%;display:flex;align-items:center;justify-content:center;cursor:pointer;}" +
                ".capsule-btn:active{transform:scale(0.85);}" +
                ".capsule-btn svg{width:18px;height:18px;fill:currentColor;}" +
                "body.is-mini #app," +
                "body.is-mini #cover-bg," +
                "body.is-mini #stage-canvas," +
                "body.is-mini #modal-overlay{display:none!important;}" +
                "body.is-mini #mini-capsule{display:flex!important;}" +
                "body.is-mini{background:transparent!important;}" +
                "</style></head><body>" +
                "<div id=\"cover-bg\"></div><canvas id=\"stage-canvas\"></canvas>" +
                "<div id=\"app\">" +
                "<div class=\"nav-bar\">" +
                "<button class=\"nav-action-btn\" id=\"back-btn\" title=\"收起为小窗\"><svg viewBox=\"0 0 24 24\"><path d=\"M15.41 7.41 14 6l-6 6 6 6 1.41-1.41L10.83 12z\"/></svg></button>" +
                "<div class=\"nav-right\">" +
                "<button class=\"nav-action-btn\" id=\"theme-btn\" title=\"切换背景\"><svg viewBox=\"0 0 24 24\"><path d=\"M12 4V2A10 10 0 0 0 2 12h2a8 8 0 0 1 8-8zm0 16v2a10 10 0 0 0 10-10h-2a8 8 0 0 1-8 8zm0-13a3 3 0 1 0 0 6 3 3 0 0 0 0-6zm0 8a5 5 0 1 1 0-10 5 5 0 0 1 0 10z\"/></svg></button>" +
                "<button class=\"nav-action-btn\" id=\"close-full-btn\" title=\"退出播放\"><svg viewBox=\"0 0 24 24\"><path d=\"M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z\"/></svg></button>" +
                "</div>" +
                "</div>" +
                "<div class=\"header-info\"><div class=\"song-title\">加载中...</div>" +
                "<div class=\"artist-tag\"><div class=\"eq-bars\"><div class=\"eq-bar\"></div><div class=\"eq-bar\"></div><div class=\"eq-bar\"></div></div><span class=\"song-artist\">爱听音乐</span></div></div>" +
                "<div class=\"record-wrapper\" id=\"record-wrapper\"><div class=\"halo-glow\"></div><div class=\"album-art\"></div></div>" +
                "<div class=\"lyrics-container\"><div class=\"lyrics-scroll-container\"><div class=\"lyrics-content\" id=\"lyrics-content\"><div class=\"no-lyrics\">加载歌词中...</div></div></div></div>" +
                "<div class=\"player-controls\"><div class=\"progress-container\"><div class=\"progress-bar\" id=\"progress-bar\"><div class=\"progress-fill\" id=\"progress-fill\"></div><div class=\"progress-thumb\" id=\"progress-thumb\"></div></div>" +
                "<div class=\"time-display\"><span id=\"current-time\">0:00</span><span id=\"duration\">0:00</span></div></div>" +
                "<div class=\"control-buttons\"><button class=\"control-btn prev-btn\" id=\"prev-btn\"><svg viewBox=\"0 0 24 24\"><path d=\"M6 6h2v12H6zm3.5 6l8.5 6V6z\"/></svg></button>" +
                "<button class=\"control-btn play-pause\" id=\"play-pause-btn\"><svg class=\"play-icon\" viewBox=\"0 0 24 24\"><path d=\"M8 5v14l11-7z\"/></svg><svg class=\"pause-icon\" viewBox=\"0 0 24 24\"><path d=\"M6 19h4V5H6v14zm8-14v14h4V5h-4z\"/></svg></button>" +
                "<button class=\"control-btn next-btn\" id=\"next-btn\"><svg viewBox=\"0 0 24 24\"><path d=\"M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z\"/></svg></button></div></div></div>" +
                "<div class=\"modal-overlay\" id=\"modal-overlay\">" +
                "<div class=\"playlist-modal\">" +
                "<div class=\"drawer-header\">" +
                "<div class=\"header-left\"><h3 id=\"drawer-title\">当前歌单</h3><span class=\"song-badge\" id=\"list-count\">0 首</span>" +
                "<button id=\"load-fav-btn\" style=\"background:rgba(255,255,255,0.12);border:1px solid rgba(255,255,255,0.2);color:#fff;border-radius:14px;font-size:11px;padding:3px 10px;cursor:pointer;\">载入收藏</button>" +
                "<button id=\"clear-fav-btn\" style=\"display:none;background:rgba(255,45,135,0.2);border:1px solid rgba(255,45,135,0.4);color:#ff2d87;border-radius:14px;font-size:11px;padding:3px 10px;cursor:pointer;\">清空</button>" +
                "</div>" +
                "<button class=\"close-drawer\" id=\"close-list-btn\">✕</button></div>" +
                "<div class=\"drawer-content\" id=\"playlist-content\"></div></div></div>" +
                "<div id=\"mini-capsule\">" +
                "<div class=\"capsule-left\" id=\"capsule-open-trigger\">" +
                "<div class=\"capsule-cover\"></div>" +
                "<div class=\"capsule-info\"><div class=\"capsule-title\">音乐解析中</div><div class=\"capsule-sub\">点击放大</div></div>" +
                "</div>" +
                "<div class=\"capsule-actions\">" +
                "<button class=\"capsule-btn\" id=\"capsule-play-btn\"><svg class=\"play-icon\" viewBox=\"0 0 24 24\"><path d=\"M8 5v14l11-7z\"/></svg><svg class=\"pause-icon\" viewBox=\"0 0 24 24\"><path d=\"M6 19h4V5H6v14zm8-14v14h4V5h-4z\"/></svg></button>" +
                "<button class=\"capsule-btn\" id=\"capsule-close-btn\" title=\"退出\"><svg viewBox=\"0 0 24 24\"><path d=\"M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z\"/></svg></button>" +
                "</div>" +
                "</div>" +
                "<script>" +
                "const ripples=[],flyingStars=[];" +
                "var isCanvasPaused=false;" +
                "var colorBlooms=[];" +
                "(function initCanvas(){" +
                "const canvas=document.getElementById('stage-canvas'),ctx=canvas.getContext('2d');" +
                "let w=canvas.width=window.innerWidth||360,h=canvas.height=window.innerHeight||640;" +
                "colorBlooms=[" +
                "{x:w*0.20,y:h*0.20,r:w*0.95,color:'255, 42, 133',phase:0}," +
                "{x:w*0.82,y:h*0.30,r:w*1.00,color:'0, 240, 255',phase:1.8}," +
                "{x:w*0.50,y:h*0.72,r:w*1.05,color:'147, 51, 234',phase:3.6}" +
                "];" +
                "function drawDiamondStar(st){" +
                "ctx.save();ctx.globalCompositeOperation='screen';" +
                "const alpha=st.life<0.2?(st.life/0.2):1.0;" +
                "ctx.translate(st.x,st.y);ctx.rotate(st.rot);" +
                "ctx.globalAlpha=Math.max(0,Math.min(1,alpha*0.85));" +
                "ctx.fillStyle=st.color;" +
                "const r=st.size,inner=r*0.25;" +
                "ctx.beginPath();" +
                "for(let i=0;i<8;i++){const rad=i%2===0?r:inner,a=(i*Math.PI)/4;if(i===0)ctx.moveTo(Math.cos(a)*rad,Math.sin(a)*rad);else ctx.lineTo(Math.cos(a)*rad,Math.sin(a)*rad);}" +
                "ctx.closePath();ctx.fill();" +
                "ctx.beginPath();ctx.arc(0,0,inner*0.75,0,Math.PI*2);ctx.fillStyle='#ffffff';ctx.fill();" +
                "ctx.restore();" +
                "}" +
                "let time=0, _lastT=0;" +
                "const FRAME_GAP=1000/24;" +
                "function render(now){" +
                "requestAnimationFrame(render);" +
                "if(isCanvasPaused) return;" +
                "now = now || performance.now();" +
                "if(now - _lastT < FRAME_GAP) return;" +
                "_lastT = now;" +
                "time+=0.020;ctx.clearRect(0,0,w,h);" +
                "ctx.save();ctx.globalCompositeOperation='screen';" +
                "for(let i=0;i<colorBlooms.length;i++){" +
                "const b=colorBlooms[i];" +
                "const curX=b.x+Math.sin(time+b.phase)*(w*0.13),curY=b.y+Math.cos(time+b.phase*0.8)*(h*0.10),curR=b.r*(0.94+Math.sin(time*0.8+i)*0.1);" +
                "const grad=ctx.createRadialGradient(curX,curY,0,curX,curY,curR);" +
                "grad.addColorStop(0,'rgba('+b.color+',1.00)');grad.addColorStop(0.5,'rgba('+b.color+',0.5)');grad.addColorStop(1,'rgba('+b.color+',0)');" +
                "ctx.beginPath();ctx.arc(curX,curY,curR,0,Math.PI*2);ctx.fillStyle=grad;ctx.fill();" +
                "}" +
                "ctx.restore();" +
                "ctx.save();" +
                "for(let i=ripples.length-1;i>=0;i--){" +
                "const rp=ripples[i];rp.r+=rp.speed;" +
                "const progress=rp.r/rp.maxR;if(progress>=1.0){ripples.splice(i,1);continue;}" +
                "const fade=(1-progress)*rp.initAlpha;if(fade<0.01)continue;" +
                "ctx.beginPath();ctx.arc(rp.x,rp.y,rp.r,0,Math.PI*2);ctx.strokeStyle='rgba(215,240,255,'+(fade*0.35)+')';ctx.lineWidth=1.5;ctx.stroke();" +
                "}" +
                "ctx.restore();" +
                "for(let i=flyingStars.length-1;i>=0;i--){" +
                "const st=flyingStars[i];" +
                "st.x+=st.vx;st.y+=st.vy;st.rot+=st.rotSpeed;st.life-=st.decay;" +
                "if(st.life<=0){flyingStars.splice(i,1);continue;}" +
                "drawDiamondStar(st);" +
                "}" +
                "}" +
                "requestAnimationFrame(render);" +
                "window.onresize=()=>{w=canvas.width=window.innerWidth;h=canvas.height=window.innerHeight;};" +
                "})();" +
                "var MUSIC_THEMES=[" +
                "{name:'赛博霓虹',mask1:'rgba(255,45,135,0.18)',mask2:'rgba(157,78,221,0.10)',colors:['255,42,133','0,240,255','147,51,234','255,0,128']}," +
                "{name:'翡翠薄荷',mask1:'rgba(100,255,218,0.18)',mask2:'rgba(78,205,196,0.10)',colors:['78,205,196','100,255,218','0,180,216','0,230,118']}," +
                "{name:'琥珀落日',mask1:'rgba(255,167,38,0.18)',mask2:'rgba(255,87,34,0.10)',colors:['255,167,38','255,87,34','251,192,45','255,140,0']}," +
                "{name:'魅夜极光',mask1:'rgba(0,210,211,0.18)',mask2:'rgba(129,140,248,0.10)',colors:['0,210,211','129,140,248','192,132,252','56,189,248']}," +
                "{name:'朱砂红韵',mask1:'rgba(255,82,82,0.18)',mask2:'rgba(233,30,99,0.10)',colors:['255,82,82','233,30,99','183,28,28','255,138,101']}," +
                "{name:'深海蔚蓝',mask1:'rgba(56,189,248,0.18)',mask2:'rgba(29,78,216,0.10)',colors:['56,189,248','29,78,216','2,132,199','0,229,255']}," +
                "{name:'暮色落樱',mask1:'rgba(244,114,182,0.18)',mask2:'rgba(251,113,133,0.10)',colors:['244,114,182','251,113,133','192,132,252','236,72,153']}," +
                "{name:'幽林抹茶',mask1:'rgba(163,230,53,0.18)',mask2:'rgba(101,163,13,0.10)',colors:['163,230,53','101,163,13','234,179,8','132,204,22']}," +
                "{name:'钛金星际',mask1:'rgba(203,213,225,0.15)',mask2:'rgba(148,163,184,0.08)',colors:['203,213,225','148,163,184','245,158,11','226,232,240']}" +
                "];" +
                "var currentThemeIdx=0;" +
                "function applyMusicTheme(idx){" +
                "var t=MUSIC_THEMES[((idx%MUSIC_THEMES.length)+MUSIC_THEMES.length)%MUSIC_THEMES.length];" +
                "if(!t)return;" +
                "var root=document.documentElement.style;" +
                "root.setProperty('--mask1',t.mask1);" +
                "root.setProperty('--mask2',t.mask2);" +
                "for(var i=0;i<colorBlooms.length;i++){colorBlooms[i].color=t.colors[i%t.colors.length];}" +
                "}" +
                "try{currentThemeIdx=parseInt(localStorage.getItem('music_bg_theme')||'0')||0;}catch(e){currentThemeIdx=0;}" +
                "applyMusicTheme(currentThemeIdx);" +
                "document.getElementById('theme-btn').onclick=function(e){" +
                "e.stopPropagation();" +
                "currentThemeIdx=(currentThemeIdx+1)%MUSIC_THEMES.length;" +
                "applyMusicTheme(currentThemeIdx);" +
                "try{localStorage.setItem('music_bg_theme',currentThemeIdx);}catch(e){}" +
                "};" +
                "function spawnInwardStars(count){" +
                "const w=window.innerWidth||360,h=window.innerHeight||640;" +
                "const colors=['#ff007f','#00f0ff','#ffb700','#b5179e','#00ff88','#ffffff'];" +
                "for(let i=0;i<count;i++){" +
                "const edge=Math.floor(Math.random()*4);let sx,sy;" +
                "if(edge===0){sx=Math.random()*w;sy=-10;}else if(edge===1){sx=Math.random()*w;sy=h+10;}else if(edge===2){sx=-10;sy=Math.random()*h;}else{sx=w+10;sy=Math.random()*h;}" +
                "const tx=w*(0.3+Math.random()*0.4),ty=h*(0.3+Math.random()*0.4);" +
                "const angle=Math.atan2(ty-sy,tx-sx),speed=7.0+Math.random()*3;" +
                "flyingStars.push({x:sx,y:sy,vx:Math.cos(angle)*speed,vy:Math.sin(angle)*speed,size:14+Math.random()*8,color:colors[Math.floor(Math.random()*colors.length)],rot:Math.random()*Math.PI*2,rotSpeed:(Math.random()-0.5)*0.15,life:1.0,decay:0.009});" +
                "}" +
                "}" +
                "function addWaterWave(x,y){" +
                "if(ripples.length>=3)ripples.shift();" +
                "ripples.push({x:x,y:y,r:4,maxR:Math.hypot(window.innerWidth||360,window.innerHeight||640)*0.9,speed:4.2,initAlpha:1.0});" +
                "spawnInwardStars(Math.floor(Math.random()*2)+2);" +
                "}" +
                "let lx=0,ly=0,lt=0;" +
                "function touchWave(x,y){" +
                "const now=Date.now();" +
                "if(now-lt>160||Math.hypot(x-lx,y-ly)>65){addWaterWave(x,y);lx=x;ly=y;lt=now;}" +
                "}" +
                "function handleTouchInput(e){" +
                "if(document.body.classList.contains('is-mini'))return;" +
                "if(e.target && e.target.closest && (e.target.closest('.playlist-toggle-wrapper') || e.target.closest('#modal-overlay') || e.target.closest('.nav-action-btn') || e.target.closest('.control-buttons') || e.target.closest('.progress-container') || e.target.closest('#record-wrapper'))) return;" +
                "let x,y;" +
                "if(e.touches&&e.touches.length>0){x=e.touches[0].clientX;y=e.touches[0].clientY;}" +
                "else if(e.changedTouches&&e.changedTouches.length>0){x=e.changedTouches[0].clientX;y=e.changedTouches[0].clientY;}" +
                "else{x=e.clientX;y=e.clientY;}" +
                "if(typeof x==='number'&&typeof y==='number'&&!isNaN(x)&&!isNaN(y))touchWave(x,y);" +
                "}" +
                "window.addEventListener('touchstart',handleTouchInput,{passive:true});" +
                "window.addEventListener('mousedown',handleTouchInput,{passive:true});" +
                "(function setupSwipeDown(){" +
                "var el=document.getElementById('record-wrapper');" +
                "if(!el)return;" +
                "var sy=0,st=0,tracking=false;" +
                "el.addEventListener('touchstart',function(e){" +
                "if(e.touches.length!==1)return;" +
                "sy=e.touches[0].clientY;st=Date.now();tracking=true;" +
                "},{passive:true});" +
                "el.addEventListener('touchend',function(e){" +
                "if(!tracking)return;tracking=false;" +
                "if(!e.changedTouches||!e.changedTouches.length)return;" +
                "var dy=e.changedTouches[0].clientY-sy;" +
                "var dt=Date.now()-st;" +
                "if(dy>60&&dt<700){" +
                "if(window.AndroidBridge)window.AndroidBridge.setMini(true);" +
                "}" +
                "},{passive:true});" +
                "})();" +
                "var vTitle=decodeURIComponent(\"" + encTitle + "\");" +
                "var vUrl=decodeURIComponent(\"" + encUrl + "\");" +
                "var vCover=decodeURIComponent(\"" + encCover + "\");" +
                "var vLrc=decodeURIComponent(\"" + encLrc + "\");" +
                "document.getElementById('cover-bg').style.backgroundImage=\"url('\"+vCover+\"')\";" +
                "document.querySelector('.album-art').style.backgroundImage=\"url('\"+vCover+\"')\";" +
                "document.querySelector('.capsule-cover').style.backgroundImage=\"url('\"+vCover+\"')\";" +
                "document.querySelector('.song-title').textContent=vTitle;" +
                "document.querySelector('.capsule-title').textContent=vTitle;" +
                "function parseLRC(lrcText){" +
                "if(!lrcText)return [];" +
                "const lines=lrcText.split('\\n'),lyrics=[];" +
                "lines.forEach(line=>{" +
                "const timeMatch=line.match(/\\[(\\d{2}):(\\d{2})(?:\\.(\\d{2,3}))?\\]/g);" +
                "if(timeMatch){" +
                "const text=line.replace(/\\[\\d{2}:\\d{2}(?:\\.\\d{2,3})?\\]/g,'').trim();" +
                "if(text){" +
                "timeMatch.forEach(timeTag=>{" +
                "const m=timeTag.match(/\\[(\\d{2}):(\\d{2})(?:\\.(\\d{2,3}))?\\]/);" +
                "if(m)lyrics.push({time:parseInt(m[1])*60+parseInt(m[2])+(m[3]?parseInt(m[3].padEnd(3,'0'))/1000:0),text});" +
                "});" +
                "}" +
                "}" +
                "});" +
                "lyrics.sort((a,b)=>a.time-b.time);return lyrics;" +
                "}" +
                "const LINE_HEIGHT=46;var lastLyricIndex=-1,cachedLyricNodes=[];" +
                "var cachedLyrics=[];" +
                "function createLyricsDOM(lyrics){" +
                "cachedLyrics=lyrics||[];" +
                "const container=document.getElementById('lyrics-content');container.innerHTML='';lastLyricIndex=-1;cachedLyricNodes=[];" +
                "container.style.transform='translate3d(0, 0, 0)';" +
                "if(!cachedLyrics||cachedLyrics.length===0){container.innerHTML='<div class=\"no-lyrics\">暂无歌词</div>';return;}" +
                "const frag=document.createDocumentFragment();" +
                "cachedLyrics.forEach((lyric,index)=>{" +
                "const div=document.createElement('div');div.className='lyric-line';div.textContent=lyric.text;" +
                "cachedLyricNodes.push(div);" +
                "frag.appendChild(div);" +
                "});" +
                "container.appendChild(frag);" +
                "container.style.height=(cachedLyrics.length*LINE_HEIGHT)+'px';" +
                "}" +
                "function updateLyricsHighlight(currentTime){" +
                "if(cachedLyricNodes.length===0)return;" +
                "let currentIndex=-1;" +
                "for(let i=0;i<cachedLyrics.length;i++){if(cachedLyrics[i].time<=currentTime)currentIndex=i;else break;}" +
                "if(currentIndex===lastLyricIndex)return;" +
                "if(lastLyricIndex>=0&&cachedLyricNodes[lastLyricIndex]){" +
                "cachedLyricNodes[lastLyricIndex].classList.remove('active');" +
                "if(lastLyricIndex>0&&cachedLyricNodes[lastLyricIndex-1])cachedLyricNodes[lastLyricIndex-1].classList.remove('prev');" +
                "if(lastLyricIndex<cachedLyricNodes.length-1&&cachedLyricNodes[lastLyricIndex+1])cachedLyricNodes[lastLyricIndex+1].classList.remove('next');" +
                "}" +
                "lastLyricIndex=currentIndex;" +
                "if(currentIndex>=0){" +
                "const cur=cachedLyricNodes[currentIndex];cur.classList.add('active');" +
                "if(currentIndex>0)cachedLyricNodes[currentIndex-1].classList.add('prev');" +
                "if(currentIndex<cachedLyricNodes.length-1)cachedLyricNodes[currentIndex+1].classList.add('next');" +
                "const scrollContainer=document.querySelector('.lyrics-scroll-container');" +
                "const targetScroll=currentIndex*LINE_HEIGHT-scrollContainer.clientHeight*0.42+LINE_HEIGHT/2;" +
                "document.querySelector('.lyrics-content').style.transform='translate3d(0,'+(-targetScroll)+'px,0)';" +
                "}" +
                "}" +
                "function formatTime(seconds){" +
                "const mins=Math.floor(seconds/60),secs=Math.floor(seconds%60);" +
                "return mins+':'+(secs<10?'0':'')+secs;" +
                "}" +
                "const lyrics=parseLRC(vLrc);createLyricsDOM(lyrics);" +
                "let isPlaying=false,updateInterval;" +
                // fix80：原生音频壳，代替 <audio>。声音走系统 MediaPlayer，
                // WebView 只显示歌词和歌单。这个 audio 对象和 <audio>
                // 用法一样，后面的播/停/进度/切歌代码不用改。
                "var _nCur=0,_nDur=0,_nPaused=true,_nEnded=false,_nSrc='';" +
                "var _nListeners={};" +
                "function _nFire(type){var a=_nListeners[type];if(a){for(var i=0;i<a.length;i++){try{a[i]();}catch(e){}}}if(type==='ended'&&audio.onended){try{audio.onended();}catch(e){}}};" +
                "var audio={" +
                "get currentTime(){return _nCur;}," +
                "set currentTime(v){_nCur=v;if(window.AndroidBridge)window.AndroidBridge.nativeSeek(v);}," +
                "get duration(){return _nDur;}," +
                "get paused(){return _nPaused;}," +
                "get ended(){return _nEnded;}," +
                "get error(){return null;}," +
                "get src(){return _nSrc;}," +
                "set src(v){_nSrc=v;}," +
                "load:function(){}," +
                "play:function(){return new Promise(function(resolve,reject){try{if(window.AndroidBridge){window.AndroidBridge.nativePlay(_nSrc);_nPaused=false;_nEnded=false;resolve();}else{reject(new Error('no bridge'));}}catch(e){reject(e);}});}," +
                "pause:function(){if(window.AndroidBridge)window.AndroidBridge.nativePause();_nPaused=true;_nFire('pause');}," +
                "addEventListener:function(type,fn){if(!_nListeners[type])_nListeners[type]=[];_nListeners[type].push(fn);}," +
                "onended:null" +
                "};" +
                "window.onNativeTimeUpdate=function(cur,dur,playing){_nCur=cur;_nDur=dur;if(playing){_nPaused=false;_nEnded=false;if(!isPlaying){isPlaying=true;if(typeof updatePlayState==='function')updatePlayState();}}_nFire('timeupdate');};" +
                "window.onNativePrepared=function(dur){_nDur=dur;_nFire('loadedmetadata');};" +
                "window.onNativePlaying=function(){_nPaused=false;_nEnded=false;if(!isPlaying){isPlaying=true;if(typeof updatePlayState==='function')updatePlayState();}_nFire('play');};" +
                "window.onNativeEnded=function(){_nEnded=true;_nPaused=true;isPlaying=false;if(typeof updatePlayState==='function')updatePlayState();_nFire('ended');};" +
                "window.onNativeError=function(msg){if(window.AndroidBridge)window.AndroidBridge.logAudio('native error '+msg);_nPaused=true;isPlaying=false;if(typeof updatePlayState==='function')updatePlayState();_nFire('error');};" +
                "window.onNativePaused=function(){_nPaused=true;isPlaying=false;if(typeof updatePlayState==='function')updatePlayState();_nFire('pause');};" +
                "var autoNextTimer=null;" +
                // ★★★ 核心切歌触发器：防抖锁，保证切歌只切一次，绝不连跳 ★★★
                "function autoNextTrack(){" +
                "if(autoNextTimer)return;" +
                "autoNextTimer=setTimeout(function(){" +
                "autoNextTimer=null;" +
                "playNextSong();" +
                "},400);" +
                "}" +
                "function updatePlayState(){" +
                "const btn=document.getElementById('play-pause-btn'),art=document.querySelector('.album-art'),wrap=document.querySelector('.record-wrapper'),info=document.querySelector('.header-info');" +
                "const miniCover=document.querySelector('.capsule-cover'),miniPlayBtn=document.getElementById('capsule-play-btn');" +
                "if(isPlaying){" +
                "btn.classList.remove('paused');btn.classList.add('playing');" +
                "art.classList.add('playing');" +
                "miniPlayBtn.classList.remove('paused');miniPlayBtn.classList.add('playing');" +
                "if(wrap)wrap.classList.add('is-playing');if(info)info.classList.add('playing');" +
                "}else{" +
                "btn.classList.remove('playing');btn.classList.add('paused');" +
                "art.classList.remove('playing');" +
                "miniPlayBtn.classList.remove('playing');miniPlayBtn.classList.add('paused');" +
                "if(wrap)wrap.classList.remove('is-playing');if(info)info.classList.remove('playing');" +
                "}" +
                "}" +
                "function updateProgress(){" +
                "const cur=audio.currentTime,dur=audio.duration||0;" +
                "if(dur>0){" +
                "const pct=(cur/dur)*100;" +
                "document.getElementById('progress-fill').style.width=pct+'%';" +
                "document.getElementById('progress-thumb').style.left=pct+'%';" +
                "document.getElementById('current-time').textContent=formatTime(cur);" +
                "document.getElementById('duration').textContent=formatTime(dur);" +
                "updateLyricsHighlight(cur);" +
                // ★★★ 兜底策略 1：实时扫描进度，只要到达最后 0.8 秒或者音频已结束，直接切下一首！★★★
                "if(isPlaying && (cur>=dur-0.8 || audio.ended)){" +
                "autoNextTrack();" +
                "}" +
                "}" +
                "}" +
                "function startProgressTimer(){" +
                "clearInterval(updateInterval);" +
                "updateInterval=setInterval(updateProgress,400);" +
                "}" +
                "function togglePlay(){" +
                "if(!audio.paused){" +
                "audio.pause();clearInterval(updateInterval);isPlaying=false;" +
                "if(autoNextTimer){clearTimeout(autoNextTimer);autoNextTimer=null;}" +
                "updatePlayState();" +
                "}else{" +
                "audio.play().then(()=>{isPlaying=true;startProgressTimer();updatePlayState();}).catch((err)=>{isPlaying=false;updatePlayState();if(window.AndroidBridge)window.AndroidBridge.logAudio('togglePlay reject '+err);});" +
                "}" +
                "}" +
                "document.getElementById('progress-bar').addEventListener('click',e=>{" +
                "if(audio.duration){const rect=document.getElementById('progress-bar').getBoundingClientRect();audio.currentTime=((e.clientX-rect.left)/rect.width)*audio.duration;if(autoNextTimer){clearTimeout(autoNextTimer);autoNextTimer=null;}updateProgress();}" +
                "});" +
                "document.getElementById('play-pause-btn').addEventListener('click',togglePlay);" +
                "document.getElementById('capsule-play-btn').addEventListener('click',(e)=>{e.stopPropagation();togglePlay();});" +
                "audio.addEventListener('loadedmetadata',updateProgress);" +
                "audio.addEventListener('play',()=>{coverBg.style.opacity='1.0';});" +
                "audio.addEventListener('timeupdate',updateProgress);" +
                // ★★★ 兜底策略 2：音频自行暂停（安卓流媒体在最后一秒通常直接卡停）直接判定为播完，切下一首！★★★
                "audio.addEventListener('pause',()=>{" +
                "coverBg.style.opacity='0.82';" +
                "if(isPlaying && audio.currentTime>5 && (audio.duration && audio.currentTime>=audio.duration-1.5)){" +
                "autoNextTrack();" +
                "}" +
                "});" +
                // ★★★ 兜底策略 3：原生 ended 双向监听 ★★★
                "audio.addEventListener('ended',autoNextTrack);" +
                "audio.onended=autoNextTrack;" +
                "audio.addEventListener('error',()=>{document.querySelector('.song-artist').textContent='解析音频中...';if(window.AndroidBridge)window.AndroidBridge.logAudio('error code='+(audio.error?audio.error.code:-1)+' net='+audio.networkState+' ready='+audio.readyState);});" +
                "var currentPlayIndex=" + startIndex + ";" +
                "var playlistData=[];try{playlistData=JSON.parse(decodeURIComponent(\"" + encPlaylist + "\"));}catch(e){}" +
                "var originalPlaylist=[...playlistData];" +
                "var isFavMode=false;" +
                "var favIdSet=new Set();" +
                "function refreshFavCache(){" +
                "favIdSet.clear();" +
                "if(!window.AndroidBridge)return;" +
                "try{" +
                "const list=JSON.parse(window.AndroidBridge.getFavorites()||'[]');" +
                "list.forEach(item=>{favIdSet.add(item.id||item.url);});" +
                "}catch(e){}" +
                "}" +
                "function playIndex(idx){" +
                "if(!playlistData||playlistData.length===0)return;" +
                "if(idx>=playlistData.length){idx=0;}" +
                "if(idx<0){idx=playlistData.length-1;}" +
                "if(autoNextTimer){clearTimeout(autoNextTimer);autoNextTimer=null;}" +
                "currentPlayIndex=idx;lastLyricIndex=-1;" +
                "const item=playlistData[idx];if(!item)return;" +
                "document.querySelector('.song-title').textContent=item.title||'未知歌曲';" +
                "document.querySelector('.capsule-title').textContent=item.title||'未知歌曲';" +
                "if(item.cover){" +
                "document.querySelector('.album-art').style.backgroundImage=\"url('\"+item.cover+\"')\";" +
                "document.querySelector('.capsule-cover').style.backgroundImage=\"url('\"+item.cover+\"')\";" +
                "document.getElementById('cover-bg').style.backgroundImage=\"url('\"+item.cover+\"')\";" +
                "}" +
                "document.querySelector('.song-artist').textContent='动态解析中...';" +
                "document.querySelector('.song-artist').style.color='rgba(255,255,255,0.85)';" +
                "audio.pause();audio.currentTime=0;isPlaying=false;clearInterval(updateInterval);" +
                "updatePlayState();" +
                "document.getElementById('progress-fill').style.width='0%';" +
                "document.getElementById('progress-thumb').style.left='0%';" +
                "document.getElementById('current-time').textContent='0:00';" +
                "document.getElementById('duration').textContent='0:00';" +
                "renderPlaylistUI();" +
                "var mediaId=item.id||item.url||'';" +
                "if(window.AndroidBridge&&mediaId){window.AndroidBridge.requireMedia(mediaId,idx);}" +
                "}" +
                "function playNextSong(){" +
                "if(!playlistData||playlistData.length===0)return;" +
                "var nextIdx=currentPlayIndex+1;" +
                "if(nextIdx>=playlistData.length)nextIdx=0;" +
                "playIndex(nextIdx);" +
                "}" +
                "function playPrevSong(){" +
                "if(!playlistData||playlistData.length===0)return;" +
                "var prevIdx=currentPlayIndex-1;" +
                "if(prevIdx<0)prevIdx=playlistData.length-1;" +
                "playIndex(prevIdx);" +
                "}" +
                "document.getElementById('prev-btn').onclick=playPrevSong;" +
                "document.getElementById('next-btn').onclick=playNextSong;" +
                "window.onMediaFetched=function(idx,b64Url,b64Lrc){" +
                "if(idx!==currentPlayIndex)return;" +
                "function decodeB64(str){" +
                "if(!str)return '';" +
                "try{return decodeURIComponent(escape(atob(str)));}catch(e){" +
                "try{return decodeURIComponent(atob(str).split('').map(c=>'%'+('00'+c.charCodeAt(0).toString(16)).slice(-2)).join(''));}catch(e2){return atob(str);}" +
                "}}" +
                "var newUrl=decodeB64(b64Url),newLrc=decodeB64(b64Lrc);" +
                "if(window.AndroidBridge)window.AndroidBridge.logAudio('fetched idx='+idx+' urlLen='+newUrl.length+' lrcLen='+newLrc.length);" +
                "if(!newUrl){" +
                "document.querySelector('.song-artist').textContent='播放失败，自动下一首';" +
                "document.querySelector('.song-artist').style.color='#f87171';" +
                "setTimeout(playNextSong,1500);return;" +
                "}" +
                "document.querySelector('.song-artist').textContent='爱听音乐';" +
                "document.querySelector('.song-artist').style.color='rgba(255,255,255,0.95)';" +
                "createLyricsDOM(parseLRC(newLrc));" +
                "audio.src=newUrl;audio.currentTime=0;audio.load();" +
                "var p=audio.play();" +
                "if(p!==undefined){" +
                "p.then(()=>{isPlaying=true;updatePlayState();startProgressTimer();})" +
                ".catch(err=>{console.error(err);isPlaying=false;updatePlayState();if(window.AndroidBridge)window.AndroidBridge.logAudio('fetched play reject '+err);});" +
                "}" +
                "};" +
                "const overlay=document.getElementById('modal-overlay');" +
                "const btnGroup=document.querySelector('.control-buttons');" +
                "if(btnGroup){" +
                "const listBtn=document.createElement('button');listBtn.className='control-btn playlist-toggle-wrapper';" +
                "listBtn.innerHTML='<svg viewBox=\"0 0 24 24\"><path d=\"M3 13h2v-2H3v2zm0 4h2v-2H3v2zm0-8h2V7H3v2zm4 4h14v-2H7v2zm0 4h14v-2H7v2zM7 7v2h14V7H7z\"/></svg>';" +
                "btnGroup.appendChild(listBtn);" +
                "listBtn.onclick=()=>{" +
                "isCanvasPaused=true;" +
                "overlay.classList.add('open');" +
                "setTimeout(()=>{" +
                "const curActive=document.querySelector('.playlist-item.active');" +
                "if(curActive)curActive.scrollIntoView({behavior:'smooth',block:'center'});" +
                "},100);" +
                "};" +
                "function closeDrawer(){" +
                "overlay.classList.remove('open');" +
                "if(!document.body.classList.contains('is-mini')) isCanvasPaused=false;" +
                "}" +
                "document.getElementById('close-list-btn').onclick=closeDrawer;" +
                "overlay.onclick=(e)=>{if(e.target===overlay)closeDrawer();};" +
                "}" +
                "const loadFavBtn=document.getElementById('load-fav-btn');" +
                "const clearFavBtn=document.getElementById('clear-fav-btn');" +
                "loadFavBtn.onclick=()=>{" +
                "isFavMode=!isFavMode;" +
                "if(isFavMode){" +
                "try{playlistData=JSON.parse(window.AndroidBridge.getFavorites()||'[]');}catch(e){playlistData=[];}" +
                "document.getElementById('drawer-title').textContent='我的收藏';" +
                "loadFavBtn.textContent='返回播单';" +
                "clearFavBtn.style.display='inline-block';" +
                "}else{" +
                "playlistData=[...originalPlaylist];" +
                "document.getElementById('drawer-title').textContent='当前歌单';" +
                "loadFavBtn.textContent='载入收藏';" +
                "clearFavBtn.style.display='none';" +
                "}" +
                "renderPlaylistUI();" +
                "};" +
                "clearFavBtn.onclick=()=>{" +
                "if(window.AndroidBridge)window.AndroidBridge.clearFavorites();" +
                "playlistData=[];favIdSet.clear();" +
                "renderPlaylistUI();" +
                "};" +
                "function renderPlaylistUI(){" +
                "refreshFavCache();" +
                "const countEl=document.getElementById('list-count');if(countEl)countEl.textContent=playlistData.length+' 首';" +
                "const container=document.getElementById('playlist-content');if(!container)return;" +
                "container.innerHTML='';" +
                "if(playlistData.length===0){container.innerHTML='<div class=\"no-lyrics\">'+(isFavMode?'暂无收藏歌曲':'暂无歌曲')+'</div>';return;}" +
                "const frag=document.createDocumentFragment();" +
                "playlistData.forEach((item,idx)=>{" +
                "const div=document.createElement('div');div.className='playlist-item'+(idx===currentPlayIndex?' active':'');" +
                "const numStr=(idx+1)<10?'0'+(idx+1):(idx+1);" +
                "const favState=favIdSet.has(item.id||item.url);" +
                "const btnIcon=isFavMode ? '🗑️' : (favState ? '❤️' : '🤍');" +
                "div.innerHTML=\"<span class='item-index'>\"+numStr+\"</span>\"+" +
                "\"<div class='cover-container'><img loading='lazy' src='\"+(item.cover||\"\")+\"'>\"+" +
                "\"<div class='playing-wave'><div class='wave-bar'></div><div class='wave-bar'></div><div class='wave-bar'></div></div></div>\"+" +
                "\"<div class='item-info'><div class='item-title'>\"+(item.title||\"未知\")+\"</div><div class='item-sub'><span>爱听精选</span></div></div>\"+" +
                "\"<button class='fav-btn' style='margin-left:auto;background:none;border:none;font-size:16px;cursor:pointer;padding:8px;'>\"+btnIcon+\"</button>\";" +
                "div.querySelector('.fav-btn').onclick=(e)=>{" +
                "e.stopPropagation();" +
                "if(window.AndroidBridge){" +
                "window.AndroidBridge.toggleFavorite(JSON.stringify(item));" +
                "if(isFavMode){" +
                "playlistData.splice(idx,1);" +
                "}" +
                "renderPlaylistUI();" +
                "}" +
                "};" +
                "div.onclick=()=>{playIndex(idx);overlay.classList.remove('open');if(!document.body.classList.contains('is-mini')) isCanvasPaused=false;};" +
                "frag.appendChild(div);" +
                "});" +
                "container.appendChild(frag);" +
                "}" +
                "renderPlaylistUI();" +
                "window.setMiniMode=function(mini){" +
                "if(mini){" +
                "document.body.classList.add('is-mini');" +
                "isCanvasPaused=true;" +
                "}else{" +
                "document.body.classList.remove('is-mini');" +
                "isCanvasPaused=false;" +
                "}" +
                "};" +
                "document.getElementById('back-btn').onclick=function(e){" +
                "e.stopPropagation();" +
                "if(window.AndroidBridge) window.AndroidBridge.setMini(true);" +
                "};" +
                "document.getElementById('close-full-btn').onclick=function(e){" +
                "e.stopPropagation();" +
                "if(window.AndroidBridge) window.AndroidBridge.closeAll();" +
                "};" +
                "document.getElementById('capsule-open-trigger').onclick=function(){" +
                "if(window.AndroidBridge) window.AndroidBridge.setMini(false);" +
                "};" +
                "document.getElementById('capsule-close-btn').onclick=function(e){" +
                "e.stopPropagation();" +
                "if(window.AndroidBridge) window.AndroidBridge.closeAll();" +
                "};" +
                "var hasValidUrl = (vUrl && vUrl !== '' && vUrl !== 'null' && vUrl !== 'undefined');" +
                "if(window.AndroidBridge)window.AndroidBridge.logAudio('init hasValidUrl='+hasValidUrl+' vUrlLen='+(vUrl?vUrl.length:0)+' start='+currentPlayIndex);" +
                "if(hasValidUrl){" +
                "audio.src=vUrl;audio.play().then(()=>{isPlaying=true;startProgressTimer();updatePlayState();}).catch((err)=>{if(window.AndroidBridge)window.AndroidBridge.logAudio('init play reject '+err);if(err&&err.name!=='AbortError'&&currentPlayIndex===" + startIndex + ")playIndex(currentPlayIndex);});" +
                "}else if(playlistData && playlistData.length > 0){" +
                "playIndex(currentPlayIndex);" +
                "}" +
                "</script></body></html>";
    }
}