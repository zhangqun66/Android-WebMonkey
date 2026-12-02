package com.github.warren_bank.webmonkey.aiwrite;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.catvod.crawler.Spider;
import com.github.warren_bank.webmonkey.spider.Site;
import com.github.warren_bank.webmonkey.spider.SiteApi;
import com.github.warren_bank.webmonkey.spider.SpiderHelper;
import com.github.warren_bank.webmonkey.spider.SpiderHomeActivity;
import com.github.warren_bank.webmonkey.spider.SpiderSources;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * AiSourceWriter：把 Aizy 写源 AI 改写成浏览器的内置功能（fix43）。
 *
 * 不再是 Spider（没有 homeContent/categoryContent），是一个普通类，
 * 由浏览器 Activity 创建。入口：浏览器 ⋮ 菜单“AI 写源”。
 *
 * 用法（用户在主浏览器里逛视频站）：
 *  1. 菜单点“AI 写源”，浏览器里浮出一个可拖动的写源浮窗（默认在屏幕
 *     中下部，按住标题栏可以拖到任意位置；可收起/关闭）；
 *  2. 逛到首页点 [0]首页、分类页点 [1]分类、详情页点 [2]详情、播放页点
 *     [3]播放，每步把当前页的 DOM 特征收进链子（AiWriteChain）；
 *  3. 点“生成”，链子组装成全量提示词，打开 AI 聊天对话框（DeepSeek /
 *     通义 / Z.AI），提示词自动填进输入框并发送；
 *  4. AI 写出源码后自动保存到 /storage/emulated/0/lz/py/sy/AiSpider.py，
 *     弹框给“立即测试”：当场按路径直接加载这个 py 源并打开它的主页，
 *     不用重启 App（Chaquopy 运行时 App 启动时已在跑，SiteApi 随时能
 *     按路径加载一个 py 文件）。
 *
 * 只做 Python 模式（WebMonkey 的 py 源直接能跑）。全自动 Agent 循环
 * （agent:browser JSON 指令）、Java 模式、AiProject（分析本地项目）
 * v1 不做。逻辑来源：用户提供的 Aizy_11_w7qo.java（只搬需要的部分，
 * 去掉了 Spider 身份、Init.getActivity()、AiProject、MT 打开）。
 */
public class AiSourceWriter {

    // ---- 常量（自包含，不依赖 fix42 的 WebViewSettingsMgr；值和 Aizy /
    // fix42 的 Chrome 124 常量一致，无 `; wv`）----
    public static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Mobile Safari/537.36";
    public static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    public static final String ANTI_WEBDRIVER_JS =
            "(function(){try{Object.defineProperty(navigator,'webdriver',{get:function(){return false;}});window.chrome={runtime:{}};}catch(e){}})();";

    private static final String AI_DIR = "/storage/emulated/0/lz/ai/";
    private static final String PY_OUT_DIR = "/storage/emulated/0/lz/py/sy/";
    private static final String PY_OUT_FILE = "/storage/emulated/0/lz/py/sy/AiSpider.py";
    private static final String PY_OUT_NAME = "AiSpider";
    private static final String LOG_FILE = "/storage/emulated/0/lz/aa.log";
    private static final String SP_NAME = "ai_writer_session";

    private static final String[] ENGINE_NAMES = {"DeepSeek", "通义千问", "Z.AI"};
    private static final String[] ENGINE_URLS = {
            "https://chat.deepseek.com/",
            "https://chat.qwen.ai/",
            "https://chat.z.ai/"
    };

    // 深色（和阅读页 ReadTheme 一个色系）。
    private static final int COLOR_BG = 0xFF080808;
    private static final int COLOR_CARD = 0xFF141416;
    private static final int COLOR_BORDER = 0xFF2A2A2E;
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_SUB = 0xFF9E9E9E;
    private static final int COLOR_ACCENT = 0xFF00E676;
    private static final int COLOR_ACCENT_TEXT = 0xFF000000;
    private static final int COLOR_CYAN = 0xFF38BDF8;
    private static final int COLOR_SURFACE_HOVER = 0xFF22242D;
    private static final int COLOR_WARN = 0xFFF59E0B;

    private final Activity activity;
    private final WebView browserWebView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AiWriteChain chain = new AiWriteChain();

    // 写源浮窗（fix44：不再贴底，改成可拖动的浮窗，addContentView 浮在
    // 浏览器内容上面；按住标题栏拖动，收起后只剩标题栏一行，关闭后浮窗
    // 消失，链子还在，下次从菜单再打开时恢复）。
    private View panelRoot;
    private LinearLayout panelBody;
    private TextView tvStatus;
    private boolean panelVisible = false;
    private boolean panelExpanded = true;
    // 浮窗位置（相对内容区的 leftMargin/topMargin，px）。-1 = 未定，首次
    // 显示时按屏幕中下部居中算出来；关闭后再打开回到上次停的位置。
    private int floatX = -1;
    private int floatY = -1;
    // 拖动状态（只响应标题栏的拖动，按钮点按不受影响）。
    private float dragStartX;
    private float dragStartY;
    private int dragStartLeft;
    private int dragStartTop;
    private boolean dragMoved;

    // AI 聊天对话框（只留 AI 聊天 WebView，不再内嵌分析浏览器）。
    private Dialog aiDialog;
    private WebView aiWebView;
    private int engineIndex = 0;
    private String pendingPrompt;
    private boolean aiDialogClosing = false;

    public AiSourceWriter(Activity activity, WebView browserWebView) {
        this.activity = activity;
        this.browserWebView = browserWebView;
        // 给主浏览器 WebView 挂一个最小桥接，只做提取回传（onStageCollected /
        // onMapError / log）。保存代码、备份 Cookie 那些只在 AI 对话框的
        // WebView 上挂，不暴露给任意网页。
        try {
            browserWebView.addJavascriptInterface(new ExtractBridge(), "AppBridge");
        } catch (Throwable ignored) {}
    }

    // ---------------------------------------------------------------------------------------------
    // 底部写源面板
    // ---------------------------------------------------------------------------------------------

    public void togglePanel() {
        if (panelVisible) hidePanel();
        else showPanel();
    }

    public void showPanel() {
        if (panelVisible) return;
        try {
            if (panelRoot == null) panelRoot = buildPanel();
            ViewGroup parent = (ViewGroup) panelRoot.getParent();
            if (parent != null) parent.removeView(panelRoot);
            int sw = activity.getResources().getDisplayMetrics().widthPixels;
            int sh = activity.getResources().getDisplayMetrics().heightPixels;
            int w = (int) (sw * 0.9f);
            if (floatX < 0) floatX = (sw - w) / 2;
            if (floatY < 0) floatY = (int) (sh * 0.55f);
            // 换了屏幕方向或尺寸后，旧位置可能越界，先夹回屏内。
            floatX = Math.max(0, Math.min(floatX, sw - w));
            floatY = Math.max(0, Math.min(floatY, sh - dp(120)));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    w, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = floatX;
            lp.topMargin = floatY;
            activity.addContentView(panelRoot, lp);
            panelVisible = true;
            updateStatus();
        } catch (Throwable ignored) {}
    }

    public void hidePanel() {
        try {
            if (panelRoot != null) {
                ViewGroup parent = (ViewGroup) panelRoot.getParent();
                if (parent != null) parent.removeView(panelRoot);
            }
        } catch (Throwable ignored) {}
        panelVisible = false;
    }

    private View buildPanel() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        // 浮窗：圆角 + 细边框，和页面内容区分开，深色不变。
        root.setBackground(shape(COLOR_CARD, dp(12), COLOR_BORDER, 1));

        View topDiv = new View(activity);
        topDiv.setBackgroundColor(COLOR_BORDER);
        root.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(10), dp(6), dp(10), dp(6));
        // 拖动：只响应标题栏空白处（状态文字/内边距）。标题栏里的“收起”/
        // “关闭”按钮是可点击的，点它们时事件被按钮自己消费，不会进到
        // 这里，所以按钮点按和拖动不会冲突。拖动只改 leftMargin/topMargin，
        // 不会点到下面的浏览器页面。
        header.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dragStartX = event.getRawX();
                        dragStartY = event.getRawY();
                        FrameLayout.LayoutParams lp0 =
                                (FrameLayout.LayoutParams) panelRoot.getLayoutParams();
                        dragStartLeft = lp0.leftMargin;
                        dragStartTop = lp0.topMargin;
                        dragMoved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = event.getRawX() - dragStartX;
                        float dy = event.getRawY() - dragStartY;
                        // 没到拖动阈值（8dp）先不算拖动，避免点按时抖一下。
                        if (!dragMoved && Math.abs(dx) < dp(8) && Math.abs(dy) < dp(8)) return true;
                        dragMoved = true;
                        // 按父容器（内容区）的实际尺寸夹住，别拖出屏幕。
                        ViewGroup parent = (ViewGroup) panelRoot.getParent();
                        int pw = (parent != null && parent.getWidth() > 0)
                                ? parent.getWidth()
                                : activity.getResources().getDisplayMetrics().widthPixels;
                        int ph = (parent != null && parent.getHeight() > 0)
                                ? parent.getHeight()
                                : activity.getResources().getDisplayMetrics().heightPixels;
                        int winW = panelRoot.getWidth();
                        int winH = panelRoot.getHeight();
                        if (winW <= 0) winW = (int) (pw * 0.9f);
                        if (winH <= 0) winH = dp(200);
                        int nx = dragStartLeft + (int) dx;
                        int ny = dragStartTop + (int) dy;
                        nx = Math.max(0, Math.min(nx, pw - winW));
                        ny = Math.max(0, Math.min(ny, ph - winH));
                        floatX = nx;
                        floatY = ny;
                        FrameLayout.LayoutParams lp =
                                (FrameLayout.LayoutParams) panelRoot.getLayoutParams();
                        lp.leftMargin = nx;
                        lp.topMargin = ny;
                        panelRoot.setLayoutParams(lp);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        });

        tvStatus = new TextView(activity);
        tvStatus.setTextSize(11);
        tvStatus.setTypeface(Typeface.MONOSPACE);
        tvStatus.setTextColor(COLOR_CYAN);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(tvStatus, stLp);

        TextView btnExpand = pillButton(activity, "收起", COLOR_SURFACE_HOVER, COLOR_TEXT, dp(44));
        btnExpand.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                panelExpanded = !panelExpanded;
                if (panelBody != null) panelBody.setVisibility(panelExpanded ? View.VISIBLE : View.GONE);
                ((TextView) v).setText(panelExpanded ? "收起" : "展开");
            }
        });
        header.addView(btnExpand);

        TextView btnClose = pillButton(activity, "✕ 关闭", COLOR_SURFACE_HOVER, COLOR_SUB, dp(44));
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hidePanel();
            }
        });
        header.addView(btnClose);
        root.addView(header);

        panelBody = new LinearLayout(activity);
        panelBody.setOrientation(LinearLayout.VERTICAL);

        // 两排按钮，每排 3 个，各占 1/3 宽，一屏全看得见，不用横着滑。
        // 按钮高 48dp（Android 最小触摸目标），字 15sp。
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(dp(8), dp(6), dp(8), dp(3));

        TextView bHome = pillButtonWide(activity, "[0]首页", COLOR_CYAN, COLOR_TEXT, dp(48));
        bHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { extract("home"); }
        });
        TextView bCat = pillButtonWide(activity, "[1]分类", COLOR_ACCENT, COLOR_ACCENT_TEXT, dp(48));
        bCat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { extract("category"); }
        });
        TextView bDet = pillButtonWide(activity, "[2]详情", 0xFF8B5CF6, COLOR_TEXT, dp(48));
        bDet.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { extract("detail"); }
        });
        row1.addView(bHome);
        row1.addView(bCat);
        row1.addView(bDet);

        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(dp(8), dp(3), dp(8), dp(8));

        TextView bPlay = pillButtonWide(activity, "[3]播放", 0xFF10B981, COLOR_TEXT, dp(48));
        bPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { extract("play"); }
        });
        TextView bGen = pillButtonWide(activity, "🚀 生成", COLOR_WARN, COLOR_TEXT, dp(48));
        bGen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { buildAndSendPrompt(); }
        });
        TextView bClear = pillButtonWide(activity, "🧹 清空", COLOR_SURFACE_HOVER, COLOR_SUB, dp(48));
        bClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chain.clear();
                updateStatus();
                Toast.makeText(activity, "已清空收集箱", Toast.LENGTH_SHORT).show();
            }
        });
        row2.addView(bPlay);
        row2.addView(bGen);
        row2.addView(bClear);

        panelBody.addView(row1);
        panelBody.addView(row2);
        root.addView(panelBody);
        return root;
    }

    private void updateStatus() {
        if (tvStatus == null) return;
        tvStatus.setText(chain.statusText());
    }

    // ---------------------------------------------------------------------------------------------
    // 提取：对主浏览器 WebView 当前页跑提取 JS，特征经 AppBridge 回传进链子
    // ---------------------------------------------------------------------------------------------

    private void extract(String stage) {
        if (browserWebView == null) return;
        try {
            browserWebView.evaluateJavascript(buildExtractJs(stage), null);
            Toast.makeText(activity, "正在提取: " + stage, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {}
    }

    private String buildExtractJs(String targetStage) {
        String js = "javascript:(function(){try{" +
                "var rawStage = ('" + targetStage + "').toLowerCase();" +
                "var out = '【目标探测地址】: ' + location.href + '\\n';" +
                "function cleanSnippet(el, maxLen){" +
                "  if(!el) return '无';" +
                "  maxLen = maxLen || 1400;" +
                "  var c = el.cloneNode(true);" +
                "  c.querySelectorAll('svg, path, noscript, style, script, iframe').forEach(function(i){ i.remove(); });" +
                "  var html = c.outerHTML || '';" +
                "  html = html.replace(/[\\s\\r\\n]+/g, ' ').replace(/>[\\s\\r\\n]+</g, '><').trim();" +
                "  return html.length > maxLen ? html.substring(0, maxLen) + '...[略]' : html;" +
                "}" +
                "function safeText(e){" +
                "  if(!e) return '';" +
                "  var c = e.cloneNode(true);" +
                "  c.querySelectorAll('i,svg,[class*=\"icon\"],style,script').forEach(function(i){ i.remove(); });" +
                "  return (e.getAttribute('title') || c.textContent || '').replace(/[\\s\\r\\n]/g,'').trim();" +
                "}" +
                "function getSafeSelector(el){" +
                "  if(!el || el === document.body) return '';" +
                "  var tag = el.tagName.toLowerCase();" +
                "  var cls = (el.getAttribute('class')||'').split(/\\s+/)" +
                "    .filter(function(x){ return x && !x.match(/\\d{4,}|^active$|^flex$|^block$|^relative$|^absolute$|^text-/); })[0];" +
                "  if(cls) return tag + '.' + cls;" +
                "  var id = el.getAttribute('id');" +
                "  if(id && !id.match(/\\d{4,}/)) return tag + '#' + id;" +
                "  return tag;" +
                "}" +
                "function inspectImgDetails(containerEl){" +
                "  if(!containerEl) return '未找到图片容器';" +
                "  var nodes = [containerEl].concat(Array.from(containerEl.querySelectorAll('*')));" +
                "  for(var i=0; i<nodes.length; i++){" +
                "    var n = nodes[i];" +
                "    var attrs = ['data-original', 'data-src', 'data-cover', 'data-lazy-src', 'src'];" +
                "    for(var a=0; a<attrs.length; a++){" +
                "      var v = n.getAttribute ? n.getAttribute(attrs[a]) : null;" +
                "      if(v && v.length > 5 && !v.includes('blank') && !v.includes('loading') && !v.startsWith('data:image')){" +
                "        return '发现真实图片挂载属性: `' + attrs[a] + '` (示例值: ' + v + ')，请在 Python 中调用 clean_img() 函数';" +
                "      }" +
                "    }" +
                "    var st = n.getAttribute ? (n.getAttribute('style')||'') : '';" +
                "    if(st.includes('background') && st.includes('url(')){" +
                "      return '发现内嵌背景图 style 属性，请在 Python 中调用 clean_img() 函数';" +
                "    }" +
                "  }" +
                "  return '未检测到明显懒加载，调用 clean_img() 函数默认取 src 属性';" +
                "}" +
                "function findFirstCard(){" +
                "  var links = Array.from(document.querySelectorAll('a[href*=\"/detail/\"], a[href*=\"/vod/detail\"], a[href*=\"/id/\"]'));" +
                "  if(links.length === 0){" +
                "    links = Array.from(document.querySelectorAll('a')).filter(function(a){" +
                "      var h = a.getAttribute('href') || '';" +
                "      return h.length > 2 && !h.startsWith('javascript') && h !== '#';" +
                "    });" +
                "  }" +
                "  for(var i=0; i<links.length; i++){" +
                "    var a = links[i];" +
                "    var box = a.closest('li, [class*=\"item\"], [class*=\"col\"], [class*=\"vod\"], div');" +
                "    if(box && box !== document.body && box !== document.documentElement){" +
                "      return { card: box, linkEl: a };" +
                "    }" +
                "  }" +
                "  return null;" +
                "}" +

                "var isHome = rawStage.indexOf('home') !== -1 || rawStage.indexOf('index') !== -1;" +
                "var isCat = rawStage.indexOf('cat') !== -1 || rawStage.indexOf('list') !== -1 || rawStage.indexOf('show') !== -1;" +
                "var isDet = rawStage.indexOf('detail') !== -1 || rawStage.indexOf('playlist') !== -1 || rawStage.indexOf('info') !== -1 || rawStage.indexOf('item') !== -1;" +
                "var isPlay = (rawStage.indexOf('play') !== -1 && rawStage.indexOf('playlist') === -1) || rawStage.indexOf('sniff') !== -1 || rawStage.indexOf('stream') !== -1;" +

                "if(isHome){" +
                "  var links = Array.from(document.querySelectorAll('a[href]'));" +
                "  var kws = ['电影','连续剧','电视剧','综艺','动漫','短剧','纪录片','国剧','美剧','韩剧'];" +
                "  var catMap = new Map();" +
                "  for(var a of links){" +
                "    var n = safeText(a), h = a.getAttribute('href') || '';" +
                "    if(n.length >= 2 && n.length <= 6 && kws.some(function(k){ return n.indexOf(k) !== -1; }) && h.length > 1 && !n.match(/首页|全部|留言|排行榜/)){" +
                "      if(!catMap.has(n)) catMap.set(n, { type_name: n, type_id: h });" +
                "    }" +
                "  }" +
                "  out += '【1. 首页主分类列表】:\\n' + JSON.stringify(Array.from(catMap.values()), null, 2) + '\\n\\n';" +
                "  var cInfo = findFirstCard();" +
                "  if(cInfo){" +
                "    out += '【2. 推荐卡片真实原生 HTML 切片】:\\n```html\\n' + cleanSnippet(cInfo.card, 1000) + '\\n```\\n\\n';" +
                "    out += '【3. 推荐卡片特征指导】:\\n';" +
                "    out += '  - 列表循环推荐选择器: `' + getSafeSelector(cInfo.card) + '`\\n';" +
                "    out += '  - 详情跳转链接选择器: `' + getSafeSelector(cInfo.linkEl) + '` | 取值: `a.get(\"href\")`\\n';" +
                "    out += '  - 图片研判: ' + inspectImgDetails(cInfo.card) + '\\n';" +
                "  }" +
                "}else if(isCat){" +
                "  var curNav = document.querySelector('.nav .active, .menu .active, .current, [class*=\"cur\"] a, .active a');" +
                "  out += '【当前分类】: ' + (curNav ? safeText(curNav) : document.title.split(/[-_]/)[0]) + '\\n';" +
                "  var nextEl = Array.from(document.querySelectorAll('a')).find(function(a){ return safeText(a).match(/下一页|下页|Next|>>/i); });" +
                "  if(nextEl){" +
                "    var nextHref = nextEl.getAttribute('href') || nextEl.href || '';" +
                "    out += '🎯【下一页真实跳转链接】: `' + nextHref + '`\\n';" +
                "    out += '👉【翻页规则指导】: 请根据该链接格式在 categoryContent 中构造分页，例如 `f\"{self.siteUrl}/vod/show/id/{tid}/page/{pg}.html\"`\\n\\n';" +
                "  } else {" +
                "    out += '⚠️ 未直接找到下一页文本链接，页面可能为单页或滑动翻页\\n\\n';" +
                "  }" +
                "  var cInfo = findFirstCard();" +
                "  if(cInfo){" +
                "    out += '【分类列表卡片真实原生 HTML 切片】:\\n```html\\n' + cleanSnippet(cInfo.card, 1000) + '\\n```\\n\\n';" +
                "    out += '【分类列表项选择器】: `' + getSafeSelector(cInfo.card) + '`\\n';" +
                "    out += '【图片研判】: ' + inspectImgDetails(cInfo.card) + '\\n';" +
                "  }" +
                "}else if(isDet){" +
                "  var h1 = document.querySelector('h1, .page-title, .title, .vod-title');" +
                "  out += '【详情页基础信息】:\\n';" +
                "  out += '  - 影片名称 (vod_name): ' + (h1 ? safeText(h1) : '未识别') + ' | 选择器: `h1`\\n';" +
                "  var descEl = document.querySelector('meta[name=\"description\"], meta[property=\"og:description\"], .desc, .content, .summary, .intro, .plot');" +
                "  var descTxt = descEl ? (descEl.getAttribute('content') || safeText(descEl)) : '暂无简介';" +
                "  out += '  - 影片简介 (vod_content): ' + descTxt + '\\n';" +
                "  var poster = document.querySelector('.detail-pic img, .module-item-pic img, .thumb img, .poster img, .myui-vodlist__thumb, img');" +
                "  out += '  - 海报判定: ' + inspectImgDetails(poster ? poster.parentElement : document.body) + '\\n\\n';" +
                "  var tabs = Array.from(document.querySelectorAll('[class*=\"tab\"] a, [class*=\"tab\"] li, .play-from a, .from-list li, ul.yunlist li'))" +
                "    .filter(function(t){ var s = safeText(t); return s.length >= 2 && s.length <= 12 && !s.match(/选集|简介|剧情|留言|相关|推荐/); });" +
                "  out += '【播放来源线路 (vod_play_from)】: ' + (tabs.length > 0 ? tabs.map(function(t){ return safeText(t); }).join(' $$$ ') : '默认单线路') + '\\n\\n';" +
                "  var epLinks = Array.from(document.querySelectorAll('a[href*=\"/play/\"], a[href*=\"/vod/play/\"]'));" +
                "  if(epLinks.length === 0){" +
                "    epLinks = Array.from(document.querySelectorAll('a')).filter(function(a){ return safeText(a).match(/^第?\\d+集?$|^HD|^BD|^正片|^预告|^\\d{4}/); });" +
                "  }" +
                "  out += '【选集真实列表 (vod_play_url)】:\\n';" +
                "  if(epLinks.length > 0){" +
                "    var sampleList = epLinks.map(function(a){ return safeText(a) + '$' + a.getAttribute('href'); }).join('#');" +
                "    out += '  - 成功捕获集数总量: ' + epLinks.length + ' 集\\n';" +
                "    out += '  - 剧集推荐选择器: `soup.select(\"a[href*=\\\"/play/\\\"]\")`\\n';" +
                "    out += '  - 真实格式化样例数据: `' + (sampleList.length > 300 ? sampleList.substring(0, 300) + '...' : sampleList) + '`\\n';" +
                "  } else { out += '  - 未捕获到集数链接，可能位于折叠组件内\\n'; }" +
                "}else if(isPlay){" +
                "  out += '【播放页核心凭据提取】:\\n';" +
                "  var fullHtml = document.documentElement.innerHTML;" +
                "  var m = fullHtml.match(/var\\s+(player_aaaa|player_data|mac_player)\\s*=\\s*(\\{.*?\\});/);" +
                "  if(m){" +
                "    out += '🎯【极其重要】成功提取 MacCMS 播放对象 (' + m[1] + '):\\n```json\\n' + m[2] + '\\n```\\n\\n';" +
                "  } else if(window.player_aaaa){" +
                "    out += '🎯 window.player_aaaa:\\n```json\\n' + JSON.stringify(window.player_aaaa, null, 2) + '\\n```\\n\\n';" +
                "  }" +
                "  var ifr = document.querySelector('iframe');" +
                "  if(ifr) out += '🎯 解析器 IFrame 目标: ' + (ifr.src || ifr.getAttribute('src')) + '\\n';" +
                "  var v = document.querySelector('video');" +
                "  if(v && v.src) out += '🎯 原生 video 直链: ' + v.src + '\\n';" +
                "  out += '\\n⭐⭐⭐【强制在 playerContent 中编写的标准防盗链闭环代码】⭐⭐⭐:\\n';" +
                "  out += '```python\\n';" +
                "  out += 'def playerContent(self, flag, id, vipFlags):\\n';" +
                "  out += '    # id 是详情页传入的相对路径，如 ' + location.pathname + '\\n';" +
                "  out += '    play_url = urllib.parse.urljoin(self.siteUrl, id)\\n';" +
                "  out += '    headers = {\"User-Agent\": \"' + navigator.userAgent + '\", \"Referer\": self.siteUrl + \"/\"}\\n';" +
                "  out += '    r = requests.get(play_url, headers=headers)\\n';" +
                "  out += '    html = r.text\\n';" +
                "  out += '    m = re.search(r\"var\\\\s+player_aaaa\\\\s*=\\\\s*(\\\\{.*?\\\\});\", html)\\n';" +
                "  out += '    if m:\\n';" +
                "  out += '        data = json.loads(m.group(1))\\n';" +
                "  out += '        raw_url = data.get(\"url\", \"\")\\n';" +
                "  out += '        if data.get(\"encrypt\") == 1:\\n';" +
                "  out += '            raw_url = urllib.parse.unquote(raw_url)\\n';" +
                "  out += '        elif data.get(\"encrypt\") == 2:\\n';" +
                "  out += '            raw_url = urllib.parse.unquote(base64.b64decode(raw_url).decode(\"utf-8\"))\\n';" +
                "  out += '        if \".m3u8\" in raw_url or \".mp4\" in raw_url:\\n';" +
                "  out += '            return {\"parse\": 0, \"url\": raw_url, \"header\": headers}\\n';" +
                "  out += '        else:\\n';" +
                "  out += '            return {\"parse\": 1, \"url\": raw_url, \"header\": headers}\\n';" +
                "  out += '    ifr = re.search(r\"<iframe[^>]+src=[\\\'\\\"]([^\\\'\\\"]+)\", html)\\n';" +
                "  out += '    if ifr:\\n';" +
                "  out += '        return {\"parse\": 1, \"url\": urllib.parse.urljoin(self.siteUrl, ifr.group(1)), \"header\": headers}\\n';" +
                "  out += '    return {\"parse\": 1, \"url\": play_url, \"header\": headers}\\n';" +
                "  out += '```\\n';" +
                "}" +
                "AppBridge.onStageCollected('"+targetStage+"', out);" +
                "}catch(e){ AppBridge.onMapError('提取异常: ' + e.message); }})();";
        return js;
    }

    // ---------------------------------------------------------------------------------------------
    // 组装提示词（只 Python 模式）并发给 AI
    // ---------------------------------------------------------------------------------------------

    private void buildAndSendPrompt() {
        if (chain.isEmpty()) {
            Toast.makeText(activity, "收集箱为空！请先在浏览器里逛站并收录页面", Toast.LENGTH_SHORT).show();
            return;
        }
        String prompt = buildPythonPrompt();
        openAiDialog(prompt);
        Toast.makeText(activity, "已生成提示词，正在打开 AI…", Toast.LENGTH_LONG).show();
    }

    private String buildPythonPrompt() {
        String templateContent = loadDefaultTemplateAuto();
        StringBuilder sb = new StringBuilder();
            sb.append("你是一位精通 TVBox Python 爬虫源（Hipy / T4 / BaseSpider 架构）的资深架构师。\n");
            sb.append("⭐【核心代码规范要求（必须严格照抄，严禁自我发挥）】：\n\n");
            
            sb.append("1. **全能图片提取函数（请直接在类中定义此函数并在 home/category/detail 中复用）**：\n");
            sb.append("```python\n");
            sb.append("def clean_img(self, el):\n");
            sb.append("    if not el: return ''\n");
            sb.append("    img = el.select_one('img')\n");
            sb.append("    pic = ''\n");
            sb.append("    if img:\n");
            sb.append("        for attr in ['data-original', 'data-src', 'data-cover', 'data-lazy-src', 'src']:\n");
            sb.append("            val = img.get(attr, '')\n");
            sb.append("            if val and not val.startswith('data:') and 'blank' not in val and 'loading' not in val:\n");
            sb.append("                pic = val; break\n");
            sb.append("    if not pic:\n");
            sb.append("        style = el.get('style', '') or (img.get('style', '') if img else '')\n");
            sb.append("        m = re.search(r'url\\([\\'\"\\s]?(.*?)[\\'\"\\s]?\\)', style)\n");
            sb.append("        if m: pic = m.group(1)\n");
            sb.append("    if pic.startswith('//'): return 'https:' + pic\n");
            sb.append("    return urllib.parse.urljoin(self.siteUrl, pic) if pic else ''\n");
            sb.append("```\n\n");

            sb.append("2. **分类与翻页标准规范**：\n");
            sb.append("   - 分页必须按抓获的下一页格式拼接 URL（如 `f'{self.siteUrl}/vod/show/id/{tid}/page/{pg}.html'`）；\n");
            sb.append("   - 列表项解析请使用通用的卡片选择器，严禁使用 BeautifulSoup 不支持的 `:nth-child`！\n\n");

            sb.append("3. **详情页与选集规范**：\n");
            sb.append("   - 标题：`soup.select_one('h1').text.strip()`；海报：`self.clean_img(soup.select_one('.detail, .info, body'))`；\n");
            sb.append("   - 简介（vod_content）：`meta = soup.select_one('meta[name=\"description\"]'); content = meta.get('content', '') if meta else (soup.select_one('.desc, .content, .summary').text.strip() if soup.select_one('.desc, .content, .summary') else '')`；\n");
            sb.append("   - 选集（vod_play_url）：直接使用 `soup.select('a[href*=\"/play/\"]')` 抓取所有剧集链接，格式化为 `集数$相对链接`，集数间用 `#` 分隔！\n\n");

            sb.append("4. **播放解析（playerContent）终极防盗链闭环**：\n");
            sb.append("   - **核心死因**：不带 Referer 请求流媒体，CDN 会返回 403 导致 TVBox 提示“解析失败”！\n");
            sb.append("   - 必须请求播放页，用正则提取 `var player_aaaa = ({.*?});`，解密出 `url`，并附带包含 `Referer: self.siteUrl + '/'` 的 Headers，走直链播放！\n\n");

            if (!TextUtils.isEmpty(templateContent)) sb.append("【参考工程模板】:\n").append(templateContent).append("\n\n");
            sb.append("【真实抓取数据与完整特征对照表】:\n");
            if (!chain.stepHome.isEmpty()) sb.append("▶ 首页主分类与推荐特征: \n").append(chain.stepHome).append("\n\n");
            if (!chain.categoryChainList.isEmpty()) {
                for (int i = 0; i < chain.categoryChainList.size(); i++) {
                    sb.append("▶ 分类列表样本 ").append(i + 1).append(" (含真实翻页链接):\n").append(chain.categoryChainList.get(i)).append("\n\n");
                }
            }
            if (!chain.stepDetail.isEmpty()) sb.append("▶ 影视详情、简介与真实集数对照: \n").append(chain.stepDetail).append("\n\n");
            if (!chain.stepPlay.isEmpty() || !TextUtils.isEmpty(chain.lastSniffedVideoUrl)) {
                sb.append("▶ 播放页凭据与捕获流:\n").append(chain.stepPlay)
                  .append("\n嗅探捕获直链: ").append(chain.lastSniffedVideoUrl)
                  .append("\n嗅探捕获 Referer: ").append(chain.lastSniffedReferer).append("\n\n");
            }
            sb.append("【输出指令】：请基于以上真实特征，直接输出完整可运行的 Python (.py) 爬虫代码，必须继承 BaseSpider！");
        return sb.toString();
    }

    private String loadDefaultTemplateAuto() {
        String[] candidateNames = {"模板.txt.py", "模板.py", "模板.txt", "template.py", "template.txt"};
        File tplFile = null;
        for (String name : candidateNames) {
            File f = new File(AI_DIR + name);
            if (f.exists() && f.length() > 10) { tplFile = f; break; }
        }
        if (tplFile == null) {
            File dir = new File(AI_DIR);
            if (dir.exists()) {
                File[] files = dir.listFiles(new java.io.FilenameFilter() {
                    @Override
                    public boolean accept(File d, String n) {
                        return n.contains("模板") || n.endsWith(".py");
                    }
                });
                if (files != null && files.length > 0) tplFile = files[0];
            }
        }
        if (tplFile == null || !tplFile.exists()) return "";
        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(tplFile), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append("\n");
            reader.close();
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    // ---------------------------------------------------------------------------------------------
    // AI 聊天对话框（只留 AI 聊天 WebView）
    // ---------------------------------------------------------------------------------------------

    private void openAiDialog(String prompt) {
        if (activity == null || activity.isFinishing()) return;
        pendingPrompt = prompt;
        if (aiDialog != null && aiDialog.isShowing()) {
            // 对话框已开着：把提示词发进当前 AI 页。
            injectFeedbackAndAutoSubmit(prompt);
            pendingPrompt = null;
            return;
        }
        closeAiDialog();

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        HorizontalScrollView hScroll = new HorizontalScrollView(activity);
        hScroll.setHorizontalScrollBarEnabled(false);
        hScroll.setBackgroundColor(COLOR_CARD);
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), dp(8), dp(8));

        for (int i = 0; i < ENGINE_NAMES.length; i++) {
            final int idx = i;
            final TextView btn = pillButton(activity, ENGINE_NAMES[i],
                    i == engineIndex ? COLOR_ACCENT : COLOR_SURFACE_HOVER,
                    i == engineIndex ? COLOR_ACCENT_TEXT : COLOR_SUB, dp(48));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    engineIndex = idx;
                    if (aiWebView != null) aiWebView.loadUrl(ENGINE_URLS[idx]);
                }
            });
            header.addView(btn);
        }

        TextView btnSave = pillButton(activity, "📥 保存代码", 0xFF10B981, COLOR_TEXT, dp(48));
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { fetchAiCodeAndSave(); }
        });
        header.addView(btnSave);

        TextView btnClose = pillButton(activity, "✕ 关闭", 0xFFEF4444, COLOR_TEXT, dp(48));
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { closeAiDialog(); }
        });
        header.addView(btnClose);
        hScroll.addView(header);

        View divider = new View(activity);
        divider.setBackgroundColor(COLOR_BORDER);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        aiWebView = createAiWebView();
        aiWebView.addJavascriptInterface(new AiBridge(), "AppBridge");
        aiWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                restoreSession();
                try { view.evaluateJavascript(ANTI_WEBDRIVER_JS, null); } catch (Throwable ignored) {}
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                try { view.evaluateJavascript(ANTI_WEBDRIVER_JS, null); } catch (Throwable ignored) {}
                backupSession();
                injectCodeObserver(view);
                if (pendingPrompt != null) {
                    final String p = pendingPrompt;
                    pendingPrompt = null;
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            injectFeedbackAndAutoSubmit(p);
                        }
                    }, 800);
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                // 和 Aizy 一样直接放行（目标站常有自签/过期证书）；只影响 AI 聊天页。
                handler.proceed();
            }
        });
        aiWebView.loadUrl(ENGINE_URLS[engineIndex]);

        FrameLayout content = new FrameLayout(activity);
        content.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(aiWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(hScroll);
        root.addView(divider);
        root.addView(content);

        aiDialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        Window window = aiDialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                window.setStatusBarColor(COLOR_CARD);
                window.setNavigationBarColor(COLOR_BG);
            }
        }
        aiDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                aiDialog = null;
            }
        });
        aiDialog.setContentView(root);
        aiDialog.show();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView createAiWebView() {
        WebView webView = new WebView(activity);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUserAgentString(UA_MOBILE);
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                try {
                    AiFileChooserFragment.open(activity, filePathCallback, fileChooserParams);
                    return true;
                } catch (Exception e) {
                    if (filePathCallback != null) {
                        try { filePathCallback.onReceiveValue(null); } catch (Exception ignored) {}
                    }
                    return false;
                }
            }
        });
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(webView, true);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        return webView;
    }

    private void closeAiDialog() {
        if (aiDialogClosing) return;
        aiDialogClosing = true;
        try {
            WebView wv = aiWebView;
            aiWebView = null;
            if (wv != null) {
                try { wv.stopLoading(); wv.loadUrl("about:blank"); } catch (Throwable ignored) {}
                try { wv.clearHistory(); wv.clearCache(false); } catch (Throwable ignored) {}
                try { wv.removeAllViews(); } catch (Throwable ignored) {}
                try { wv.setWebChromeClient(null); wv.setWebViewClient(null); } catch (Throwable ignored) {}
                try { wv.destroy(); } catch (Throwable ignored) {}
            }
            if (aiDialog != null && aiDialog.isShowing()) {
                try { aiDialog.dismiss(); } catch (Throwable ignored) {}
            }
            aiDialog = null;
        } catch (Throwable ignored) {} finally {
            aiDialogClosing = false;
        }
    }

    /** AI 聊天页的 Cookie 存起来，下次打开不用重新登录（只存 Cookie 文本）。 */
    private void restoreSession() {
        try {
            SharedPreferences sp = activity.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
            String savedCookies = sp.getString("cookies", "");
            if (savedCookies.length() == 0) return;
            CookieManager cm = CookieManager.getInstance();
            for (String c : savedCookies.split(";")) {
                String cookie = c.trim();
                if (cookie.length() == 0) continue;
                cm.setCookie("https://chat.deepseek.com", cookie);
                cm.setCookie("https://chat.qwen.ai", cookie);
                cm.setCookie("https://chat.z.ai", cookie);
            }
            cm.flush();
        } catch (Throwable ignored) {}
    }

    private void backupSession() {
        if (aiWebView == null) return;
        try {
            aiWebView.evaluateJavascript(
                    "javascript:(function(){AppBridge.backupData('',document.cookie);})()", null);
        } catch (Throwable ignored) {}
    }

    private void injectFeedbackAndAutoSubmit(String text) {
        if (aiWebView == null) return;
        log("SUBMIT", "准备回传 AI (长度 " + text.length() + "): " + (text.length() > 60 ? text.substring(0, 60) + "..." : text));
        String quotedContent = JSONObject.quote(text);

        String js = "javascript:(function() {" +
                "   try {" +
                "       var content = " + quotedContent + ";" +
                "       var attempts = 0;" +
                "       var loop = setInterval(function() {" +
                "           attempts++;" +
                "           var allInputs = Array.from(document.querySelectorAll('textarea, #chat-input, [contenteditable=\"true\"], input[type=\"text\"]'));" +
                "           if (allInputs.length === 0) return;" +
                "           var el = allInputs[allInputs.length - 1];" +
                "           el.readOnly = false; el.disabled = false;" +
                "           el.removeAttribute('readonly'); el.removeAttribute('disabled');" +
                "           el.focus();" +
                "           var proto = Object.getPrototypeOf(el);" +
                "           var setter = Object.getOwnPropertyDescriptor(proto, 'value') ? Object.getOwnPropertyDescriptor(proto, 'value').set : null;" +
                "           if (setter) { setter.call(el, content); } else { el.value = content; }" +
                "           if (el.isContentEditable) el.innerText = content;" +
                "           el.dispatchEvent(new Event('input', { bubbles: true }));" +
                "           el.dispatchEvent(new Event('change', { bubbles: true }));" +
                "           var enterEvent = new KeyboardEvent('keydown', { bubbles: true, cancelable: true, key: 'Enter', code: 'Enter', keyCode: 13, which: 13 });" +
                "           el.dispatchEvent(enterEvent);" +
                "           var sendBtn = document.querySelector('button[aria-label=\"发送消息\"], button[aria-label*=\"发送\"], button[aria-label*=\"Send\"], .send-button, [class*=\"sendBtn\"], button[type=\"submit\"]');" +
                "           if (!sendBtn) {" +
                "               var p = el;" +
                "               for (var d = 0; d < 6 && p && p !== document.body; d++) {" +
                "                   var bl = Array.from(p.querySelectorAll('button'));" +
                "                   if (bl.length >= 2) { sendBtn = bl[bl.length - 1]; break; }" +
                "                   p = p.parentElement;" +
                "               }" +
                "           }" +
                "           if (sendBtn && (!sendBtn.disabled || attempts >= 3)) {" +
                "               AppBridge.log('已解锁发送键并触发点击！(attempt=' + attempts + ')');" +
                "               sendBtn.disabled = false; sendBtn.removeAttribute('disabled');" +
                "               sendBtn.click();" +
                "               sendBtn.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));" +
                "               clearInterval(loop);" +
                "               return;" +
                "           }" +
                "           if (attempts >= 15) { clearInterval(loop); }" +
                "       }, 200);" +
                "   } catch(e) {" +
                "       AppBridge.log('injectFeedbackAndAutoSubmit 异常: ' + e.message);" +
                "   }" +
                "})()";

        aiWebView.evaluateJavascript(js, null);
    }
    /**
     * 监听 AI 回复里的源码（只做代码检测，不做全自动 Agent 循环）。
     * 每 600ms 扫一次 AI 回复气泡，看到完整爬虫源码（BaseSpider / def
     * homeContent / class Spider）就自动保存；AI 还在输出时（有停止按钮）
     * 跳过这一轮。
     */
    private void injectCodeObserver(WebView view) {
        if (view == null) return;
        String js = "javascript:(function() {"
                + "   if (window.__aiWriterObserverInjected) return;"
                + "   window.__aiWriterObserverInjected = true;"
                + "   setInterval(function() {"
                + "       var stopBtn = document.querySelector('button[aria-label*=\"停止\"], button[aria-label*=\"Stop\"], .ds-icon-stop');"
                + "       if (stopBtn) return;"
                + "       var aiBubbles = Array.from(document.querySelectorAll('[data-role=\"assistant\"], [class*=\"assistant\"], .ds-markdown'));"
                + "       if (aiBubbles.length === 0) return;"
                + "       var lastAi = aiBubbles[aiBubbles.length - 1];"
                + "       if (lastAi.__aiWriterHandled) return;"
                + "       var txt = lastAi.innerText || '';"
                + "       if (txt.indexOf('BaseSpider') !== -1 || txt.indexOf('def homeContent') !== -1 || (txt.indexOf('class ') !== -1 && txt.indexOf('Spider') !== -1)) {"
                + "           lastAi.__aiWriterHandled = true;"
                + "           AppBridge.log('检测到 AI 已生成爬虫源码，自动保存');"
                + "           AppBridge.saveCodeToFile(txt);"
                + "           return;"
                + "       }"
                + "   }, 600);"
                + "})()";
        try { view.evaluateJavascript(js, null); } catch (Throwable ignored) {}
    }

    private void fetchAiCodeAndSave() {
        if (aiWebView == null) return;
        Toast.makeText(activity, "正在全文提取爬虫源码...", Toast.LENGTH_SHORT).show();

        String js = "javascript:(function(){try{" +
                "   var codeBlocks = Array.from(document.querySelectorAll('pre code, pre, .markdown pre'));" +
                "   for (var i = codeBlocks.length - 1; i >= 0; i--) {" +
                "       var txt = codeBlocks[i].innerText || '';" +
                "       if (txt.indexOf('def ') !== -1 || txt.indexOf('BaseSpider') !== -1 || (txt.indexOf('class ') !== -1 && txt.indexOf('Spider') !== -1)) {" +
                "           AppBridge.saveCodeToFile(txt);" +
                "           return;" +
                "       }" +
                "   }" +
                "   var msgs = Array.from(document.querySelectorAll('[data-role=\"assistant\"], [class*=\"assistant\"], .ds-markdown'));" +
                "   for (var j = msgs.length - 1; j >= 0; j--) {" +
                "       var mTxt = msgs[j].innerText || '';" +
                "       if (mTxt.indexOf('def ') !== -1 || mTxt.indexOf('class ') !== -1) {" +
                "           AppBridge.saveCodeToFile(mTxt);" +
                "           return;" +
                "       }" +
                "   }" +
                "   AppBridge.saveCodeToFile('');" +
                "}catch(e){AppBridge.saveCodeToFile('ERROR:'+e.message);}})();";
        aiWebView.evaluateJavascript(js, null);
    }
    // ---------------------------------------------------------------------------------------------
    // 保存后立即测试：不用重启 App，当场按路径加载这个 py 源并打开它的主页
    // ---------------------------------------------------------------------------------------------

    /**
     * 保存完弹框：文件名 + [立即测试] [关闭]。
     * 立即测试：直接构造 Site（照 SpiderSources.scanDirSources 的做法：
     * new Site(absPath, name, 3, "csp_" + absPath)），走 SiteApi.getSpider
     * 拿 PyExternalSpider（Chaquopy 运行时 App 启动时已在跑），当场调
     * homeContent() 验证；通过就把这个站记成上次选中并打开影视页（新开
     * 一个 SpiderHomeActivity 实例，首次加载会按上次选中定位到这个站）。
     * 不用重启，也不用等目录重扫——目录扫描只是发现机制，App 自己随时
     * 能按路径直接加载一个 py 文件。
     */
    private void showSaveDialog(final String filePath) {
        if (activity == null || activity.isFinishing()) return;
        final String msg = "已保存到：\n" + filePath
                + "\n\n不用重启，现在就能测。点“立即测试”直接打开这个源的主页。";
        new AlertDialog.Builder(activity)
                .setTitle("源已保存")
                .setMessage(msg)
                .setPositiveButton("立即测试", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        testNow(filePath);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void testNow(final String absPath) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 1. 直接构造 Site（和目录扫描一个做法）。
                    final Site site = new Site(absPath, PY_OUT_NAME, 3, "csp_" + absPath);
                    // 2. 拿当前共用的 SiteApi（SpiderHelper.getApi，App 启动时已建好）。
                    final SiteApi api = SpiderHelper.getApi(activity);
                    if (api == null || api.getConfig() == null) {
                        throw new IllegalStateException("SiteApi 拿不到");
                    }
                    // 3. 先验证：实例化 PyExternalSpider（文件不存在 / Python 语法错
                    // 在这步就抛出来），再调 homeContent() 看能不能返回分类。
                    Spider spider = api.getSpider(site);
                    String homeJson = spider.homeContent(true);
                    if (homeJson == null || homeJson.length() == 0 || "{}".equals(homeJson.trim())) {
                        throw new IllegalStateException("homeContent 返回空，源可能有问题");
                    }
                    // 4. 验证通过：把站加进当前内存配置（去重追加），记成上次选中，
                    // 再新开一个影视页实例——它首次加载会按上次选中定位到这个站。
                    api.getConfig().addSite(site);
                    SpiderSources.saveLastSelected(activity, SpiderSources.TYPE_PY, absPath, PY_OUT_NAME);
                    log("TEST", "立即测试通过，正在打开源: " + absPath);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Intent in = new Intent(activity, SpiderHomeActivity.class);
                                activity.startActivity(in);
                            } catch (Throwable e) {
                                Toast.makeText(activity, "打开影视页失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (final Throwable e) {
                    log("TEST", "立即测试失败: " + e);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(activity, "测试失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    // ---------------------------------------------------------------------------------------------
    // JS 桥接
    // ---------------------------------------------------------------------------------------------

    /** 主浏览器 WebView 上的最小桥接：只做提取回传，不暴露存文件等能力。 */
    private class ExtractBridge {
        @JavascriptInterface
        public void log(String msg) {
            AiSourceWriter.log("JS_LOG", msg);
        }

        @JavascriptInterface
        public void onStageCollected(String stage, String result) {
            AiSourceWriter.log("BRIDGE", "阶段提取完成: " + stage);
            final String s = stage == null ? "" : stage.toLowerCase();
            final String r = result == null ? "" : result;
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (s.contains("home") || s.contains("index")) {
                        chain.stepHome = r;
                        Toast.makeText(activity, "已收录首页", Toast.LENGTH_SHORT).show();
                    } else if (s.contains("cat") || s.contains("list") || s.contains("show")) {
                        chain.categoryChainList.add(r);
                        Toast.makeText(activity, "已追加分类", Toast.LENGTH_SHORT).show();
                    } else if (s.contains("detail") || s.contains("playlist") || s.contains("info")) {
                        chain.stepDetail = r;
                        Toast.makeText(activity, "已收录详情及选集", Toast.LENGTH_SHORT).show();
                    } else if (s.contains("play")) {
                        chain.stepPlay = r;
                        Toast.makeText(activity, "已收录播放凭据", Toast.LENGTH_SHORT).show();
                    }
                    updateStatus();
                }
            });
        }

        @JavascriptInterface
        public void onMapError(String error) {
            AiSourceWriter.log("BRIDGE", "提取特征报错: " + error);
            handler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(activity, error, Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    /** AI 聊天 WebView 上的桥接：保存代码、备份 Cookie、关对话框。 */
    private class AiBridge {
        @JavascriptInterface
        public void log(String msg) {
            AiSourceWriter.log("JS_LOG", msg);
        }

        @JavascriptInterface
        public void closeDialog() {
            handler.post(new Runnable() {
                @Override
                public void run() { closeAiDialog(); }
            });
        }

        @JavascriptInterface
        public void backupData(String localStorageJson, String cookies) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        activity.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
                                .edit().putString("cookies", cookies).apply();
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void saveCodeToFile(String code) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    saveCode(code);
                }
            });
        }
    }

    /**
     * 保存 AI 生成的源码：只认 Python（v1 只做 Python 模式），写到
     * /storage/emulated/0/lz/py/sy/AiSpider.py（py/sy/ 目录，目录扫描
     * 能认出来；同时立即测试不需要等扫描）。写完弹“源已保存”框，给
     * [立即测试] [关闭]。不调 MT 打开。
     */
    private void saveCode(final String code) {
        if (TextUtils.isEmpty(code)) {
            Toast.makeText(activity, "AI 尚未生成完整爬虫代码，请等待其输出", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(PY_OUT_DIR);
                    if (!dir.exists()) dir.mkdirs();
                    File outFile = new File(PY_OUT_FILE);
                    FileWriter writer = new FileWriter(outFile);
                    writer.write(code);
                    writer.flush();
                    writer.close();
                    log("SAVE", "爬虫代码已保存: " + PY_OUT_FILE);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            showSaveDialog(PY_OUT_FILE);
                        }
                    });
                } catch (final Throwable e) {
                    log("SAVE", "写入代码失败: " + e);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(activity, "写入失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    // ---------------------------------------------------------------------------------------------
    // 小工具
    // ---------------------------------------------------------------------------------------------

    public static synchronized void log(String tag, String msg) {
        try {
            File f = new File(LOG_FILE);
            if (f.getParentFile() != null && !f.getParentFile().exists()) f.getParentFile().mkdirs();
            FileWriter fw = new FileWriter(f, true);
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(new Date());
            fw.write("[" + time + "] [" + tag + "] " + msg + "\n");
            fw.flush();
            fw.close();
        } catch (Exception ignored) {}
    }

    private int dp(int v) {
        return Math.round(activity.getResources().getDisplayMetrics().density * v);
    }

    private GradientDrawable shape(int bgColor, float cornerRadius, int strokeColor, int strokeWidthDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(bgColor);
        drawable.setCornerRadius(cornerRadius);
        if (strokeWidthDp > 0) {
            drawable.setStroke(dp(strokeWidthDp), strokeColor);
        }
        return drawable;
    }

    private TextView pillButton(Context context, String text, int bgColor, int textColor, int heightPx) {
        TextView btn = new TextView(context);
        btn.setText(text);
        btn.setTextSize(15);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextColor(textColor);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(16), 0, dp(16), 0);
        btn.setBackground(shape(bgColor, heightPx / 2.0f, COLOR_BORDER, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, heightPx);
        lp.setMargins(dp(3), 0, dp(3), 0);
        btn.setLayoutParams(lp);
        return btn;
    }

    // 等宽按钮：宽 0 + weight 1，几个按钮平分一行（浮窗两排提取按钮用）。
    private TextView pillButtonWide(Context context, String text, int bgColor, int textColor, int heightPx) {
        TextView btn = pillButton(context, text, bgColor, textColor, heightPx);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, heightPx, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        btn.setLayoutParams(lp);
        return btn;
    }

    public static class AiFileChooserFragment extends android.app.Fragment {
        public static final String TAG = "AiFileChooserFragment";
        private static final int REQ_CODE = 0x7A1F;
        private ValueCallback<Uri[]> mCallback;
        private boolean mIsPending = false;

        public static void open(Activity activity, ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
            if (activity == null || activity.isFinishing()) { if (callback != null) try { callback.onReceiveValue(null); } catch (Exception ignored) {} return; }
            android.app.FragmentManager fm = activity.getFragmentManager();
            if (fm == null || fm.isDestroyed()) { if (callback != null) try { callback.onReceiveValue(null); } catch (Exception ignored) {} return; }
            try {
                android.app.Fragment old = fm.findFragmentByTag(TAG);
                if (old instanceof AiFileChooserFragment) {
                    ((AiFileChooserFragment) old).cancelPending();
                    fm.beginTransaction().remove(old).commitAllowingStateLoss();
                    fm.executePendingTransactions();
                }
            } catch (Exception ignored) {}

            AiFileChooserFragment f = new AiFileChooserFragment();
            f.mCallback = callback; f.mIsPending = true;
            try { fm.beginTransaction().add(f, TAG).commitNowAllowingStateLoss(); }
            catch (Exception e) {
                try { fm.beginTransaction().add(f, TAG).commitAllowingStateLoss(); fm.executePendingTransactions(); }
                catch (Exception e2) { f.cancelPending(); return; }
            }
            if (!f.isAdded()) { f.cancelPending(); return; }

            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("*/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                if (params != null) {
                    String[] acceptTypes = params.getAcceptTypes();
                    if (acceptTypes != null && acceptTypes.length > 0) {
                        for (String t : acceptTypes) {
                            if (t != null && t.contains("/") && !t.startsWith(".") && !"*/*".equals(t)) { intent.setType(t.trim()); break; }
                        }
                    }
                    if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
            } catch (Exception ignored) {}

            try { f.startActivityForResult(intent, REQ_CODE); }
            catch (Exception e) {
                try {
                    Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    fallback.addCategory(Intent.CATEGORY_OPENABLE); fallback.setType("*/*");
                    fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    f.startActivityForResult(fallback, REQ_CODE);
                } catch (Exception e2) { f.cancelPending(); try { fm.beginTransaction().remove(f).commitAllowingStateLoss(); } catch (Exception ignored) {} }
            }
        }

        @Override
        public void onActivityResult(int requestCode, int resultCode, Intent data) {
            super.onActivityResult(requestCode, resultCode, data);
            if (requestCode != REQ_CODE) return;
            Uri[] results = null;
            try {
                if (resultCode == Activity.RESULT_OK && data != null) {
                    ClipData clip = data.getClipData();
                    if (clip != null) {
                        results = new Uri[clip.getItemCount()];
                        for (int i = 0; i < clip.getItemCount(); i++) results[i] = clip.getItemAt(i).getUri();
                    } else if (data.getData() != null) { results = new Uri[]{ data.getData() }; }
                }
            } catch (Exception ignored) {}
            notifyResult(results);
        }

        private void notifyResult(Uri[] uris) {
            if (mIsPending && mCallback != null) {
                mIsPending = false;
                try { mCallback.onReceiveValue(uris); } catch (Exception ignored) {}
                mCallback = null;
            } else if (mCallback != null) {
                try { mCallback.onReceiveValue(null); } catch (Exception ignored) {}
                mCallback = null;
            }
            mIsPending = false; cleanupSelf();
        }

        public void cancelPending() {
            if (mIsPending && mCallback != null) {
                mIsPending = false;
                try { mCallback.onReceiveValue(null); } catch (Exception ignored) {}
                mCallback = null;
            }
        }

        private void cleanupSelf() {
            try {
                android.app.FragmentManager fm = getFragmentManager();
                if (fm != null) fm.beginTransaction().remove(this).commitAllowingStateLoss();
            } catch (Exception ignored) {}
        }
    }}
