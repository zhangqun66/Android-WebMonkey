package com.github.warren_bank.webmonkey.reading;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import org.mozilla.javascript.NativeJavaObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import java.security.cert.X509Certificate;

/**
 * ReadEngine：阅读模块的书源解析引擎，Java 8、无 lambda、无 AndroidX。
 *
 * 完整移植（纯 Java，不引 Kotlin/AndroidX，见 ReadRule）：
 *  - 搜索 / 详情 / 目录 / 正文 / 发现五步，每步都是：按模板拼 URL（支持 GET 和
 *    searchUrl 里 ",{\"method\":\"POST\",\"body\":...}" 这种 Legado 写法，
 *    body 里 searchKey / searchPage 会被替换），发请求，拿回 JSON 或 HTML，
 *    再按规则取字段。
 *  - 规则语法见 ReadRule：@json:/@css:/@xpath:/@regex: 前缀、&&/||/%%
 *    组合、{{...}} 内嵌规则、Jayway JsonPath 全语法、JsoupXpath 全语法、
 *    replaceRegex 替换、nextTocUrl/nextContentUrl 下一页。
 *  - JS 见 ReadJs（第二阶段）：@js: 用 Rhino 跑，java.ajax/connect、
 *    source/book/chapter 的 get/put、base64/hex/md5 等都接了；
 *    不支持 webJs/webView（要 WebView 跑页面）。
 *  - 登录：书源有 loginUrl + loginCheckJs 时先跑检查 JS，失败就先请求
 *    一次 loginUrl 再继续；loginUi（要弹 WebView 登录页）不支持。
 *
 * 网络用 HttpURLConnection（和 SpiderCms 同一套做法），不引 OkHttp，
 * 避免和 catvod 的 okhttp 3.12 版本纠缠；Jsoup 用 catvod 已带进来的
 * org.jsoup:jsoup:1.15.3（api 依赖，app 模块可直接用）。
 *
 * fix48 第二阶段第三批（传输层，GAPS.md §1，见 fetch/fetchWithMeta/checkLogin）：
 *  - fetchWithMeta 返回 {text, finalUrl, code, headers}（A8）；重试与错误体（A9）；
 *    读超时 60 秒 + timeoutMs 重载（A10）；gzip/deflate（A11）；SSL 放行（A7，仅阅读请求）；
 *  - 响应 charset 三级解码：响应头 → <meta charset> → 源声明 charset → UTF-8（A1）；
 *  - Cookie 存取与合并（A2，接 ReadCookieStore）、选项 headers（A3）、
 *    POST form 逐字段编码（A4）、GET 查询编码（A5）、选项 js/bodyJs（B8）；
 *  - N 分支分页（A12）、{{}} JS 绑定 page/key（A13）、@js:/<js> @result 串联（A13）、
 *    选项 JSON 容错（A15）、源级 header 的 @js: 与 proxy 键（A16）、data: URI（A17）、
 *    XML 声明头（A18）、32MB 上限（A19）、URL JS 失败记录（A14）；
 *  - loginCheckJs 改成请求后检查（A6/A21）：checkLogin(src, body, code, finalUrl)，
 *    登录成功返回 true 让调用方重试一次本次请求（这里不自动重试）。
 *
 * fix49 第二批之流程层 A（GAPS.md §4，见 search/detail/toc/content/explore）：
 *  - 调用点改用 fetchWithMeta + 登录后重试（fetchWithLoginRetry），删 loginIfNeeded 空跑；
 *  - 搜索详情直通（bookUrlPattern，A1）、bookUrl 为空回退最终 URL（A12）、字段补读
 *    kind/lastChapter/updateTime/wordCount（A2/A3）、详情 init/canReName/downloadUrls/
 *    简介前缀分流（A3/A21）、infoHtml/tocHtml 复用（A20）；
 *  - 目录单链串行 / 多链并发带页序号、上限 200、去重、-/+ 前缀倒序、卷章节保留、
 *    isVip/isPay/updateTime 字数拆分、preUpdateJs/formatJs、空目录抛错、任务合并、
 *    回写书状态（A22–A30）；正文规则为空返回 URL（A31）、visited 集 + 下一章保护 +
 *    多下一页顺序拼接（A32）、subContent/title（A5）、replaceRegex 走
 *    applyContentReplace（A12）、空正文抛错（A33）、JSON 取空不再回退原文（A36）、
 *    type 分支（A6）；无 ruleExplore 的源允许发现（A37）。
 */
public class ReadEngine {
    private static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";
    /** 连接超时 15 秒（Legado HttpHelper 默认 connect 15s）。 */
    private static final int CONNECT_TIMEOUT_MS = 15000;
    /** 读超时 60 秒（Legado HttpHelper 默认 read 60s；以前 connect/read 都是 15 秒，慢站会超时）。 */
    private static final int READ_TIMEOUT_MS = 60000;
    /** 响应体上限 32MB（Legado 不限；以前是 8MB，超大目录会直接失败）。 */
    private static final int MAX_BODY = 32 * 1024 * 1024;
    /** URL 选项切分：逗号前后允许空白，后面跟 {（Legado paramPattern）。 */
    private static final Pattern OPTION_SPLIT = Pattern.compile("\\s*,\\s*(?=\\{)");
    /** <js>...</js> 或 @js:...（大小写不敏感，Legado AppPattern.JS_PATTERN）。 */
    private static final Pattern JS_SEGMENT = Pattern.compile("<js>([\\w\\W]*?)</js>|@js:([\\w\\W]*)", Pattern.CASE_INSENSITIVE);
    /** XML Content-Type 判定（Legado xmlContentTypeRegex）。 */
    private static final Pattern XML_CONTENT_TYPE = Pattern.compile("(application|text)/\\w*\\+?xml.*", Pattern.CASE_INSENSITIVE);
    /** data: URI（Legado dataUriRegex，只认 ;base64, 形式）。 */
    private static final Pattern DATA_URI_BASE64 = Pattern.compile("^data:([^,]*);base64,(.*)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    /** <meta charset=...>（也覆盖 http-equiv content-type 里写 charset= 的形式）。 */
    private static final Pattern META_CHARSET = Pattern.compile("<meta[^>]*charset\\s*=\\s*[\"']?\\s*([A-Za-z0-9._-]+)", Pattern.CASE_INSENSITIVE);
    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();

    /** URL 里 {{...}} JS 跑失败时按源 key（bookSourceUrl）记最近一次失败（A14），供搜索空结果诊断用。 */
    private static final Map<String, String> URL_JS_FAILURES = new java.util.concurrent.ConcurrentHashMap<String, String>();
    /** 目录任务合并（§4 A29）：同 key（源 + bookUrl + tocUrl）的进行中 toc() 任务，后到的调用方等第一个的结果。 */
    private static final ConcurrentHashMap<String, Future<List<ReadBook.ReadChapter>>> TOC_JOBS =
            new ConcurrentHashMap<String, Future<List<ReadBook.ReadChapter>>>();
    /** 章节 updateTime 里的字数（Legado AppPattern.wordCountRegex）：(?:^|字数[：:、]?|\s+)([0-9万千百\.]{1,6}字)。 */
    private static final Pattern WORD_COUNT_IN_INFO = Pattern.compile("(?:^|字数[：:、]?|\\s+)([0-9万千百\\.]{1,6}字)");
    /** Legado String.isTrue() 判 false 的那几个值：false/no/not/0/0.0（忽略大小写）。 */
    private static final Pattern IS_TRUE_FALSE = Pattern.compile("^(?:false|no|not|0|0\\.0)$", Pattern.CASE_INSENSITIVE);
    /** 登录检查防递归（A21）：checkLogin / 登录过程里调的 fetch 不得再次触发 checkLogin。 */
    private static final ThreadLocal<Integer> LOGIN_GUARD = new ThreadLocal<Integer>();
    /** checkLogin 里 JS 返回 JsResponse 时替换下来的 body，调用方用 takeCheckLoginBody() 取。 */
    private static final ThreadLocal<String> CHECK_LOGIN_BODY = new ThreadLocal<String>();

    /** 信任所有证书的 SSLSocketFactory（A7，只作用于阅读请求，懒初始化，不动全局默认配置）。 */
    private static volatile SSLSocketFactory TRUST_ALL_FACTORY;
    private static volatile HostnameVerifier TRUST_ALL_VERIFIER;

    private static String srcName(ReadSource src) {
        if (src == null) return "";
        return src.name == null ? "" : src.name;
    }

    private static String trunc(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        if (s == null || prefix == null) return false;
        return s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /** SSL 放行（A7）：阅读引擎的 HttpsURLConnection 单独设信任所有证书 + 放行 HostnameVerifier。 */
    private static SSLSocketFactory trustAllSocketFactory() {
        SSLSocketFactory f = TRUST_ALL_FACTORY;
        if (f != null) return f;
        synchronized (ReadEngine.class) {
            f = TRUST_ALL_FACTORY;
            if (f != null) return f;
            try {
                SSLContext sc = SSLContext.getInstance("TLS");
                sc.init(null, new TrustManager[]{new X509TrustManager() {
                    public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                    public void checkServerTrusted(X509Certificate[] chain, String authType) { }
                    public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }}, new java.security.SecureRandom());
                f = sc.getSocketFactory();
                TRUST_ALL_FACTORY = f;
            } catch (Throwable t) {
                SpiderLog.log("native reading ssl trust-all init fail err=" + t);
                return null;
            }
            return f;
        }
    }

    private static HostnameVerifier trustAllHostnameVerifier() {
        HostnameVerifier v = TRUST_ALL_VERIFIER;
        if (v != null) return v;
        synchronized (ReadEngine.class) {
            v = TRUST_ALL_VERIFIER;
            if (v != null) return v;
            v = new HostnameVerifier() {
                public boolean verify(String hostname, SSLSession session) { return true; }
            };
            TRUST_ALL_VERIFIER = v;
            return v;
        }
    }

    private static int loginGuardDepth() {
        Integer d = LOGIN_GUARD.get();
        return d == null ? 0 : d.intValue();
    }

    private static void enterLoginGuard() {
        LOGIN_GUARD.set(Integer.valueOf(loginGuardDepth() + 1));
    }

    private static void exitLoginGuard() {
        int d = loginGuardDepth();
        if (d <= 1) LOGIN_GUARD.remove();
        else LOGIN_GUARD.set(Integer.valueOf(d - 1));
    }

    public static void checkSupported(String rule) throws Exception {
        ReadRule.checkSupported(rule);
    }

    // ---------------------------------------------------------------------------------------------
    // 登录检查（A6/A21）：请求后拿真实响应跑 loginCheckJs
    // ---------------------------------------------------------------------------------------------

    /**
     * 登录检查（新语义，GAPS.md §1 A6/A21）：以本次真实响应跑 loginCheckJs。
     * result 传一个 LoginCheckResponse（Legado StrResponse 的对齐版，见该类注释）：
     * body 为响应文本、code 为真实状态码、url 为最终 URL，
     * JS 里可写 result.body() / result.code() / result.url() 判断“被踢到登录页了”
     * （方法调用式，与 Legado 默认源的 JSON.parse(result.body()) 一致；
     * 注意 Rhino 会把 result.body 属性解析成同名方法，属性式写法不可用）。
     * 返回值：
     *  - JS 返回 result 本身或一个 JsResponse：取其 body 继续（不重试；替换下来的 body 用 takeCheckLoginBody() 取）；
     *  - JS 返回 true / 非空字符串：已登录，返回 false（不用重试）；
     *  - JS 返回 false / 空：没登录，有 loginUrl 就登录一次，成功返回 true
     *    （告诉调用方“需要重试一次本次请求”，重试由调用方做，这里不自动重试），
     *    没 loginUrl 或登录失败返回 false；
     *  - loginCheckJs 本身跑失败：只记日志，返回 false，不拖垮本次请求。
     * loginUrl 以 @js:/<js> 开头时调 JsSource.login()（执行其中定义的 login() 函数），
     * 纯 URL（含相对地址）时走 fetch 一次。防递归：登录过程里调的 fetch
     * （loginUrl 本身、login() 里的 java.ajax）不得再次触发 checkLogin。
     */
    public static boolean checkLogin(ReadSource src, String body, int code, String finalUrl) throws Exception {
        return checkLogin(src, body, code, finalUrl, null);
    }

    public static boolean checkLogin(ReadSource src, String body, int code, String finalUrl, Map<String, String> headers) throws Exception {
        if (src == null || src.loginCheckJs == null || src.loginCheckJs.trim().length() == 0) return false;
        if (loginGuardDepth() > 0) return false; // 已在检查/登录里：不再触发（防递归）
        if (src.loginUi != null && src.loginUi.trim().length() > 0) {
            throw new UnsupportedOperationException("该书源要 WebView 登录（loginUi），当前版暂不支持");
        }
        String name = srcName(src);
        // result 传 LoginCheckResponse（不是 JsResponse）：见该类的注释——
        // JsResponse 的 public 字段 + 同名方法会让 Rhino 把 result.body 解析成方法。
        LoginCheckResponse resp = new LoginCheckResponse(body == null ? "" : body,
                finalUrl == null ? "" : finalUrl, code, headers);
        boolean hadCtx = ReadJs.context() != null;
        if (!hadCtx) ReadJs.setContext(src, null, null);
        enterLoginGuard();
        try {
            Object out = ReadJs.eval(src.loginCheckJs, resp, finalUrl == null ? "" : finalUrl);
            // Rhino 返回的 Java 对象会被包一层 NativeJavaObject，先 unwrap 再判类型，
            // 否则 instanceof JsResponse / LoginCheckResponse 永远为 false。
            Object v = out;
            if (v instanceof NativeJavaObject) v = ((NativeJavaObject) v).unwrap();
            if (v instanceof LoginCheckResponse) {
                // JS 把 result 本身返回了（Legado 写法）：继续用这个响应的 body。
                String nb = ((LoginCheckResponse) v).getBody();
                CHECK_LOGIN_BODY.set(nb == null ? "" : nb);
                return false;
            }
            if (v instanceof ReadJs.JsResponse) {
                // Legado：JS 返回 JsResponse 则继续用它——取其 body 继续，不重试。
                String nb = ((ReadJs.JsResponse) v).body;
                CHECK_LOGIN_BODY.set(nb == null ? "" : nb);
                return false;
            }
            String s = ReadJs.toJavaString(v);
            boolean ok = s != null && s.trim().length() > 0 && !"false".equalsIgnoreCase(s.trim());
            if (ok) return false;
            // 检查说没登录：有 loginUrl 就登录一次，成功了告诉调用方重试一次本次请求。
            if (src.loginUrl == null || src.loginUrl.trim().length() == 0) {
                SpiderLog.log("native reading login check fail src=" + name + " no loginUrl");
                return false;
            }
            try {
                String lu = src.loginUrl.trim();
                if (startsWithIgnoreCase(lu, "@js:") || startsWithIgnoreCase(lu, "<js>")) {
                    new ReadJs.JsSource(src).login();
                } else {
                    fetch(src, lu, "", 1);
                }
                SpiderLog.log("native reading login ok src=" + name);
                return true;
            } catch (Throwable t) {
                SpiderLog.log("native reading login fail src=" + name + " err=" + t);
                return false;
            }
        } catch (Throwable t) {
            SpiderLog.log("native reading loginCheckJs fail src=" + name + " err=" + t);
            return false;
        } finally {
            exitLoginGuard();
            if (!hadCtx) ReadJs.clearContext();
        }
    }

    /** 取出 checkLogin 里 JS 返回 JsResponse 时替换下来的 body（取一次即清，没有返回 null）。 */
    public static String takeCheckLoginBody() {
        String s = CHECK_LOGIN_BODY.get();
        CHECK_LOGIN_BODY.remove();
        return s;
    }

    /** 取某源最近一次 URL JS 失败的记录（A14），没有返回 ""。key 是书源地址（bookSourceUrl）。 */
    public static String getUrlJsFailure(String srcKey) {
        if (srcKey == null) return "";
        String v = URL_JS_FAILURES.get(srcKey);
        return v == null ? "" : v;
    }

    /** 取全部源的 URL JS 失败记录（快照副本，A14，供搜索空结果诊断用）。 */
    public static Map<String, String> getUrlJsFailures() {
        return new HashMap<String, String>(URL_JS_FAILURES);
    }

    // ---------------------------------------------------------------------------------------------
    // fetch：URL 解析 + HTTP 请求
    // ---------------------------------------------------------------------------------------------

    /** fetch 的完整返回：正文 + 最终 URL + 真实状态码 + 响应头（GAPS.md §1 A8）。 */
    public static class FetchResult {
        public String text = "";
        public String finalUrl = "";
        public int code = 0;
        public Map<String, String> headers = new HashMap<String, String>();
        /** 响应 Set-Cookie 解析出的名值对（供 java.get/head 的 cookies() 用）。 */
        public Map<String, String> cookies = new HashMap<String, String>();
        /** 响应体字节数（诊断用）。 */
        public int bodyBytes = 0;
        /** checkLogin 跑完登录成功、调用方应重试一次本次请求（重试由调用方做，这里不自动重试）。 */
        public boolean loginRetry = false;
    }

    /** checkLogin 里传给 loginCheckJs 的 result（Legado StrResponse 的对齐版）。
     * 注意：不能直接传 ReadJs.JsResponse——它的 body/url/code 是 public 字段，
     * 又有同名的 body()/url()/code() 方法，Rhino 属性访问会把 result.body 解析成
     * 方法（typeof 是 function），result.body.indexOf(...) 就抛 TypeError。
     * 这里用私有字段 + getBody() 也一样：Rhino 1.7.13 实测，同名 body() 方法
     * 会遮住 bean getter，typeof result.body 仍是 function，属性式写法不可用。
     * 只有方法式可用：result.body() / result.code() / result.url()（与 Legado
     * 默认源的 JSON.parse(result.body()) 一致）；属性式 result.body 不可用。 */
    public static class LoginCheckResponse {
        private String body = "";
        private String url = "";
        private int code = 0;
        private Map<String, String> headers = new HashMap<String, String>();
        public LoginCheckResponse(String body, String url, int code, Map<String, String> headers) {
            this.body = body == null ? "" : body;
            this.url = url == null ? "" : url;
            this.code = code;
            if (headers != null) this.headers = headers;
        }
        public String getBody() { return body; }
        public String getUrl() { return url; }
        public int getCode() { return code; }
        public Map<String, String> getHeaders() { return headers; }
        public String body() { return body; }
        public String url() { return url; }
        public int code() { return code; }
        public Map<String, String> headers() { return headers; }
        public String message() { return ""; }
        public boolean isSuccessful() { return code >= 200 && code < 300; }
    }

    /** URL 选项（,{...} 里的字段，见 Legado AnalyzeUrl.UrlOption）。 */
    private static class UrlOptions {
        String method = "GET";
        String body = null;
        String reqCharset = "UTF-8";
        boolean reqCharsetExplicit = false; // 选项里写了 charset 才 true（A4 的防双重编码判断用）
        String contentType = null;
        Map<String, String> headers = null;
        String js = null;
        String bodyJs = null;
        int retry = 0;
    }

    /** 发请求。urlTemplate 里可含 searchKey / {{key}} / {{searchPage}} / {{page}} 占位，<js>...</js> 先跑 JS。 */
    public static String fetch(ReadSource src, String urlTemplate, String keyword, int page) throws Exception {
        return fetch(src, urlTemplate, keyword, page, READ_TIMEOUT_MS);
    }

    /** 带读超时（毫秒）的 fetch；timeoutMs<=0 时用默认 60 秒（A10；连接超时保持 15 秒）。 */
    public static String fetch(ReadSource src, String urlTemplate, String keyword, int page, int timeoutMs) throws Exception {
        FetchResult r = fetchWithMeta(src, urlTemplate, keyword, page, true, timeoutMs);
        if (r.code < 200 || r.code >= 400) {
            String snippet = r.text == null ? "" : r.text;
            if (snippet.length() > 500) snippet = snippet.substring(0, 500);
            throw new Exception("HTTP " + r.code + "（源=" + srcName(src) + " URL=" + r.finalUrl + "）" + (snippet.length() > 0 ? " body=" + snippet : ""));
        }
        return r.text;
    }

    /** 发请求，返回完整结果（正文 + 最终 URL + 真实状态码 + 响应头）；HTTP 错误不抛错，由调用方按 code 判断（A8/A9）。 */
    public static FetchResult fetchWithMeta(ReadSource src, String urlTemplate, String keyword, int page) throws Exception {
        return fetchWithMeta(src, urlTemplate, keyword, page, true, READ_TIMEOUT_MS);
    }

    public static FetchResult fetchWithMeta(ReadSource src, String urlTemplate, String keyword, int page, boolean followRedirects) throws Exception {
        return fetchWithMeta(src, urlTemplate, keyword, page, followRedirects, READ_TIMEOUT_MS);
    }

    public static FetchResult fetchWithMeta(ReadSource src, String urlTemplate, String keyword, int page, boolean followRedirects, int timeoutMs) throws Exception {
        return fetchCore(src, urlTemplate, keyword, page, followRedirects, timeoutMs, null, null);
    }

    /**
     * 不跟随重定向的请求（供 java.get/head 用，Legado followRedirects(false)，
     * 用来拦截重定向取 Location；返回真实状态码/响应头，HTTP 错误也不抛错）。
     * headers 为单次请求头（可为 null），与源头/选项头合并，优先级最高。
     * page 按“不传 page”处理（A12：<...> 分支不替换，{{page}} 求值为空）。
     */
    public static FetchResult fetchNoRedirect(ReadSource src, String url, Map<String, String> headers) throws Exception {
        return fetchCore(src, url, "", 0, false, READ_TIMEOUT_MS, "GET", headers);
    }

    public static FetchResult fetchNoRedirect(ReadSource src, String url, String method, Map<String, String> headers) throws Exception {
        String m = (method == null || method.trim().length() == 0) ? "GET" : method.trim().toUpperCase();
        return fetchCore(src, url, "", 0, false, READ_TIMEOUT_MS, m, headers);
    }

    private static FetchResult fetchCore(ReadSource src, String urlTemplate, String keyword, int page,
            boolean followRedirects, int timeoutMs, String forceMethod, Map<String, String> extraHeaders) throws Exception {
        int readTimeout = timeoutMs > 0 ? timeoutMs : READ_TIMEOUT_MS;
        // {{...}} / <js> / @js: 里的 JS 要用本次请求的 page/key 绑定（A13）；
        // 嵌套 fetch（java.ajax 里又调 fetch）时保存外层绑定，结束后恢复。
        ReadJs.JsContext oldCtx = ReadJs.context();
        int savedPage = oldCtx == null ? 1 : oldCtx.page;
        String savedKey = oldCtx == null ? "" : oldCtx.key;
        Map<String, String> savedInfo = oldCtx == null ? null : oldCtx.infoMap;
        String savedNext = oldCtx == null ? "" : oldCtx.nextChapterUrl;
        if (oldCtx == null) {
            ReadJs.setContext(src, null, null, page, keyword == null ? "" : keyword);
        } else {
            ReadJs.setContextExtra(page, keyword == null ? "" : keyword, oldCtx.infoMap, oldCtx.nextChapterUrl);
        }
        try {
            String spec = urlTemplate == null ? "" : urlTemplate.trim();
            // ① URL 里的 <js>/@js: 先跑 JS（多段按 @result 串联，A13；大小写不敏感的 <js>）
            if (containsJsSegment(spec)) {
                spec = evalUrlJsChain(spec, src == null ? "" : src.url);
            }
            // ② 先按 Legado 写法把 url 和 ,{"method":...} 切开（A15），再解析选项。
            // URL 里的关键词编码要用源声明的 charset（比如 gb2312 的站，关键词也要按 gb2312 编码），
            // 所以选项解析要放在 replaceUrlPlaceholders 之前。
            UrlOptions opt = new UrlOptions();
            String urlPart = splitUrlOptions(spec, opt, srcName(src));
            // POST body 里的占位：关键词用原文（不 URL 编码）。
            if (opt.body != null) {
                opt.body = replaceBodyPlaceholders(opt.body, keyword, page);
            }
            // ③ URL 占位替换（{{key}} 编码、{{...}} JS、<...> 分支、{{page}}）。
            String url = replaceUrlPlaceholders(urlPart, src, keyword, page, opt.reqCharset);
            // 很多书源的 searchUrl 是相对地址（/search.php?...），要按书源地址补全，
            // 否则 new URL 直接报 no protocol，整源搜不到。
            if (src != null) url = resolveUrl(src.url, url);
            // ④ 选项 js：返回值替换整个 URL（result 为当前 URL，B8）。
            if (opt.js != null && opt.js.trim().length() > 0) {
                try {
                    String nu = ReadJs.evalToString(opt.js, url, src == null ? "" : src.url);
                    if (nu != null && nu.trim().length() > 0) url = nu.trim();
                } catch (Throwable t) {
                    SpiderLog.log("native reading fetch url js fail src=" + srcName(src) + " js=" + trunc(opt.js, 200) + " err=" + t);
                }
            }
            // ⑤ data: URI 不发网络请求（A17）。
            if (startsWithIgnoreCase(url, "data:")) {
                return fetchDataUri(src, url, opt);
            }
            // ⑥ 请求头：默认 → 源级 → URL 选项 → 单次头（后者优先）；proxy 键不发出（A16）。
            Map<String, String> baseHeaders = buildRequestHeaders(src, opt, extraHeaders);
            // ⑦ POST 体：Content-Type 源明确写了就用源的（选项 contentType 优先，其次源头/选项头里的），
            // 没写时按 body 形式推断——JSON 体（{ 或 [ 开头）发 application/json，
            // form 体（key=value）发 application/x-www-form-urlencoded（fix45 的默认 form 保留）。
            // form 体按 Legado encodeParams 逐字段编码（A4），JSON/XML/显式 contentType 原样直发。
            String method = forceMethod != null ? forceMethod : opt.method;
            byte[] postData = null;
            String contentType = null;
            if ("POST".equalsIgnoreCase(method) && opt.body != null) {
                String b = opt.body;
                String explicitCt = opt.contentType;
                if (explicitCt == null || explicitCt.trim().length() == 0) {
                    explicitCt = headerValue(baseHeaders, "Content-Type");
                }
                String t = b.trim();
                boolean isJson = t.startsWith("{") || t.startsWith("[");
                boolean isXml = t.startsWith("<");
                if ((explicitCt == null || explicitCt.trim().length() == 0) && !isJson && !isXml) {
                    b = encodeFormParams(b, opt.reqCharset, opt.reqCharsetExplicit);
                }
                if (explicitCt != null && explicitCt.trim().length() > 0) {
                    contentType = explicitCt.trim();
                } else {
                    contentType = isJson ? "application/json" : "application/x-www-form-urlencoded";
                }
                // body 按源声明的 charset 编码（比如 gb2312），不支持的 charset 回退 UTF-8。
                try {
                    postData = b.getBytes(opt.reqCharset);
                } catch (Throwable e) {
                    postData = b.getBytes("UTF-8");
                }
            }
            // ⑧ GET 查询编码（A5）：只编 ? 后、# 之前的部分；POST 不编 query（Legado POST 也不带 query）。
            if (!"POST".equalsIgnoreCase(method)) {
                url = encodeUrlQuery(url, opt.reqCharset);
            }
            // ⑨ 重试循环（A9）：非 2xx 或可重试的 IO 异常时重发整次请求（POST 重建连接/重写 body）。
            FetchResult last = null;
            int attempts = opt.retry + 1;
            if (attempts < 1) attempts = 1;
            for (int attempt = 0; attempt < attempts; attempt++) {
                try {
                    last = doRequest(src, url, method, followRedirects, readTimeout, baseHeaders, postData, contentType);
                } catch (IOException e) {
                    SpiderLog.log("native reading fetch fail " + method + " " + url + " err=" + e);
                    if (isRetryableIo(e) && attempt + 1 < attempts) {
                        SpiderLog.log("native reading fetch retry src=" + srcName(src) + " url=" + url + " err=" + e + " attempt=" + (attempt + 1) + "/" + attempts);
                        continue;
                    }
                    throw e;
                }
                if (isSuccessCode(last.code)) break;
                if (!followRedirects && last.code >= 300 && last.code < 400) break; // 不跟随时的 3xx 是正常结果
                if (attempt + 1 < attempts) {
                    SpiderLog.log("native reading fetch retry src=" + srcName(src) + " url=" + url + " code=" + last.code + " attempt=" + (attempt + 1) + "/" + attempts);
                    continue;
                }
                break;
            }
            if (last == null) {
                throw new Exception("请求失败（源=" + srcName(src) + " URL=" + url + "）");
            }
            // ⑩ 响应收尾：XML 声明头与 bodyJs 二选一（A18/B8，Legado executeStrRequest 的顺序）。
            String ctResp = headerValue(last.headers, "Content-Type");
            last.text = applyBodyJsAndXml(last.text, ctResp, last.finalUrl, opt, srcName(src));
            // ⑪ 登录检查（A6/A21）：以真实响应跑 loginCheckJs；登录成功则置 loginRetry 让调用方重试。
            takeCheckLoginBody(); // 丢弃之前检查可能留下的替换
            boolean needRetry = false;
            try {
                needRetry = checkLogin(src, last.text, last.code, last.finalUrl, last.headers);
            } catch (UnsupportedOperationException u) {
                SpiderLog.log("native reading fetch login unsupported src=" + srcName(src) + " err=" + u.getMessage());
            } catch (Throwable t) {
                SpiderLog.log("native reading fetch checkLogin fail src=" + srcName(src) + " err=" + t);
            }
            String repl = takeCheckLoginBody();
            if (repl != null) last.text = repl;
            last.loginRetry = needRetry;
            SpiderLog.log("native reading fetch " + method + " " + url + " code=" + last.code + " bytes=" + last.bodyBytes + " finalUrl=" + last.finalUrl + (needRetry ? " loginRetry" : ""));
            return last;
        } finally {
            if (oldCtx == null) {
                ReadJs.clearContext();
            } else {
                ReadJs.setContextExtra(savedPage, savedKey, savedInfo, savedNext);
            }
        }
    }

    /** 单次 HTTP 请求（重试循环里每次都重建连接、重写 body；HTTP 错误不抛错，返回真实 code/body）。 */
    private static FetchResult doRequest(ReadSource src, String url, String method, boolean followRedirects,
            int readTimeout, Map<String, String> baseHeaders, byte[] postData, String contentType) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(followRedirects);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeout);
            conn.setRequestMethod(method);
            if (conn instanceof HttpsURLConnection) {
                // SSL 放行只作用于阅读请求，不动全局默认配置（A7）。
                SSLSocketFactory f = trustAllSocketFactory();
                if (f != null) ((HttpsURLConnection) conn).setSSLSocketFactory(f);
                HostnameVerifier v = trustAllHostnameVerifier();
                if (v != null) ((HttpsURLConnection) conn).setHostnameVerifier(v);
            }
            // Cookie：存量与显式按 key 合并，显式优先（A2；每次重试都重新取存量）。
            Map<String, String> headers = new LinkedHashMap<String, String>(baseHeaders);
            applyRequestCookie(src, url, headers);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            if ("POST".equalsIgnoreCase(method) && postData != null) {
                conn.setDoOutput(true);
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType);
                conn.setRequestProperty("Content-Length", String.valueOf(postData.length));
                OutputStream os = conn.getOutputStream();
                os.write(postData);
                os.flush();
                os.close();
            }
            int code = conn.getResponseCode();
            String finalUrl = conn.getURL() == null ? url : conn.getURL().toString();
            Map<String, String> respHeaders = collectResponseHeaders(conn);
            List<String> setCookies = collectSetCookieHeaders(conn);
            // Set-Cookie 写回（A2；enabledCookieJar=false 时不回写）。
            if (src == null || src.enabledCookieJar) {
                ReadCookieStore.applySetCookieHeaders(finalUrl, setCookies);
            }
            in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            in = wrapDecompress(in, headerValue(respHeaders, "Content-Encoding")); // A11
            byte[] raw = readAll(in, MAX_BODY, srcName(src), url);
            String text = decodeBody(raw, headerValue(respHeaders, "Content-Type"), src); // A1
            FetchResult r = new FetchResult();
            r.text = text;
            r.finalUrl = finalUrl;
            r.code = code;
            r.headers = respHeaders;
            r.cookies = parseSetCookies(setCookies);
            r.bodyBytes = raw == null ? 0 : raw.length;
            return r;
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean isSuccessCode(int code) {
        return code >= 200 && code < 300;
    }

    /** 可重试的 IO 异常（A9）：超时/连接重置等；URL 格式错、DNS 失败、SSL 失败不重试。 */
    private static boolean isRetryableIo(IOException e) {
        if (e == null) return false;
        if (e instanceof java.net.MalformedURLException) return false;
        if (e instanceof java.net.UnknownHostException) return false;
        if (e instanceof javax.net.ssl.SSLException) return false;
        return true;
    }

    // ---------------------------------------------------------------------------------------------
    // 请求头与 Cookie（A2/A3/A16）
    // ---------------------------------------------------------------------------------------------

    /** 请求头：默认 → 源级 → URL 选项 → 单次头（后者优先）；proxy 键不发出（A16）。 */
    private static Map<String, String> buildRequestHeaders(ReadSource src, UrlOptions opt, Map<String, String> extraHeaders) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        putHeader(out, "User-Agent", DEFAULT_UA);
        putHeader(out, "Accept", "application/json, text/html, */*; q=0.01");
        putHeader(out, "Accept-Encoding", "gzip, deflate"); // A11：以前是 identity
        if (src != null) {
            Map<String, String> sh = collectSourceHeaders(src);
            for (Map.Entry<String, String> e : sh.entrySet()) putHeader(out, e.getKey(), e.getValue());
        }
        if (opt != null && opt.headers != null) {
            for (Map.Entry<String, String> e : opt.headers.entrySet()) putHeader(out, e.getKey(), e.getValue());
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) putHeader(out, e.getKey(), e.getValue());
        }
        removeHeaderIgnoreCase(out, "proxy"); // A16：proxy 键在应用前取出，别当 HTTP 头发出
        return out;
    }

    /** 写 header：同名（忽略大小写）先删后加；值为 "null" 时删掉该头（Legado：写 null = 删头）。 */
    private static void putHeader(Map<String, String> map, String key, String value) {
        if (key == null) return;
        removeHeaderIgnoreCase(map, key);
        if (value == null) return;
        if ("null".equalsIgnoreCase(value.trim())) return;
        map.put(key, value);
    }

    private static void removeHeaderIgnoreCase(Map<String, String> map, String key) {
        if (map == null || key == null) return;
        String drop = null;
        for (String k : map.keySet()) {
            if (key.equalsIgnoreCase(k)) { drop = k; break; }
        }
        if (drop != null) map.remove(drop);
    }

    private static String headerValue(Map<String, String> headers, String name) {
        if (headers == null || name == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (name.equalsIgnoreCase(e.getKey())) return e.getValue();
        }
        return null;
    }

    /** 书源 header 字段：支持 JSON {"User-Agent":"..."}，也支持 "Key: Value" 多行。 */
    private static Map<String, String> collectSourceHeaders(ReadSource src) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (src == null || src.header == null) return out;
        String h = src.header.trim();
        if (h.length() == 0) return out;
        try {
            // A16：header 以 @js:/<js> 开头时先跑 JS 取返回值当 JSON（Legado BaseSource.getHeaderMap）。
            if (startsWithIgnoreCase(h, "@js:") || startsWithIgnoreCase(h, "<js>")) {
                String js = h;
                if (startsWithIgnoreCase(h, "@js:")) {
                    js = h.substring(4);
                } else {
                    int end = h.lastIndexOf('<');
                    js = end > 4 ? h.substring(4, end) : h.substring(4);
                }
                String evaluated = ReadJs.evalToString(js, "", src.url);
                if (evaluated == null || evaluated.trim().length() == 0) return out;
                h = evaluated.trim();
            }
            if (h.startsWith("{")) {
                JSONObject o = parseHeaderJson(h, srcName(src));
                if (o == null) return out;
                java.util.Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    out.put(k, o.optString(k, ""));
                }
                return out;
            }
            for (String line : h.split("\n")) {
                int idx = line.indexOf(':');
                if (idx > 0) out.put(line.substring(0, idx).trim(), line.substring(idx + 1).trim());
            }
        } catch (Throwable t) {
            SpiderLog.log("native reading source header fail src=" + srcName(src) + " err=" + t);
        }
        return out;
    }

    /** 源级 header 的 JSON 解析：先严格后宽松，失败记日志（A16；不要静默吞掉）。 */
    private static JSONObject parseHeaderJson(String h, String srcName) {
        try {
            return new JSONObject(h);
        } catch (Throwable strictFail) {
            JSONObject lenient = parseJsonLenient(h);
            if (lenient != null) {
                SpiderLog.log("native reading source header JSON 格式不规范 src=" + srcName + " 已按宽松解析继续用");
                return lenient;
            }
            SpiderLog.log("native reading source header parse fail src=" + srcName + " err=" + strictFail);
            return null;
        }
    }

    /**
     * Cookie（A2）：发请求前按域名取存量 Cookie，与请求头里显式写的 Cookie 按 key 合并
     * （显式优先，用 ReadCookieStore.mergeCookieHeader），写进请求头。
     * src.enabledCookieJar=false 时不读存量（显式写的 Cookie 头仍照常发）。
     */
    private static void applyRequestCookie(ReadSource src, String url, Map<String, String> headers) {
        if (src != null && !src.enabledCookieJar) return;
        String explicit = headerValue(headers, "Cookie");
        String stored = ReadCookieStore.getCookieHeader(url);
        String merged = ReadCookieStore.mergeCookieHeader(stored, explicit);
        if (merged.length() > 0) putHeader(headers, "Cookie", merged);
        else removeHeaderIgnoreCase(headers, "Cookie");
    }

    private static Map<String, String> collectResponseHeaders(HttpURLConnection conn) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        try {
            Map<String, List<String>> fields = conn.getHeaderFields();
            if (fields == null) return out;
            for (Map.Entry<String, List<String>> e : fields.entrySet()) {
                String k = e.getKey();
                if (k == null) continue; // 状态行
                List<String> v = e.getValue();
                if (v == null || v.isEmpty()) continue;
                out.put(k, v.get(0));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<String> collectSetCookieHeaders(HttpURLConnection conn) {
        List<String> out = new ArrayList<String>();
        try {
            Map<String, List<String>> fields = conn.getHeaderFields();
            if (fields == null) return out;
            for (Map.Entry<String, List<String>> e : fields.entrySet()) {
                if (e.getKey() != null && "Set-Cookie".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                    out.addAll(e.getValue());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static Map<String, String> parseSetCookies(List<String> setCookieHeaders) {
        Map<String, String> out = new HashMap<String, String>();
        if (setCookieHeaders == null) return out;
        for (int i = 0; i < setCookieHeaders.size(); i++) {
            String line = setCookieHeaders.get(i);
            if (line == null) continue;
            int semi = line.indexOf(';');
            String first = (semi >= 0 ? line.substring(0, semi) : line).trim();
            int eq = first.indexOf('=');
            if (eq > 0) out.put(first.substring(0, eq).trim(), first.substring(eq + 1).trim());
        }
        return out;
    }

    /** gzip/deflate 解压（A11）：按 Content-Encoding 包一层；Inflater 用 nowrap=true。 */
    private static InputStream wrapDecompress(InputStream in, String contentEncoding) {
        if (in == null || contentEncoding == null) return in;
        String ce = contentEncoding.trim().toLowerCase(java.util.Locale.US);
        try {
            if (ce.contains("gzip")) return new GZIPInputStream(in);
            if (ce.contains("deflate")) return new InflaterInputStream(in, new Inflater(true));
        } catch (Throwable t) {
            SpiderLog.log("native reading decompress fail encoding=" + contentEncoding + " err=" + t);
        }
        return in;
    }

    private static byte[] readAll(InputStream in, int max, String srcName, String url) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > max) throw new Exception("响应过大（源=" + srcName + " URL=" + url + " 已超 " + (max / 1024 / 1024) + "MB）");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------------------------------------
    // 响应解码（A1）、XML 声明头（A18）、bodyJs（B8）、data: URI（A17）
    // ---------------------------------------------------------------------------------------------

    /**
     * 响应解码（A1）：① 去 UTF-8 BOM（字节级）；② 响应头 Content-Type 的 charset；
     * ③ 扫描响应体前 16KB 的 <meta charset> / http-equiv（先按 ISO-8859-1 读 meta 再转码，
     * 避免先用错 charset 把 meta 本身解坏）；④ 源声明的 charset（src.charset，优先级低于 meta）；
     * ⑤ UTF-8。先读原始字节再解码，不先按 UTF-8 解成 String 再找 meta。
     * 注意：URL 选项里的 charset 只管请求编码，不管响应解码（Legado 同款）。
     */
    private static String decodeBody(byte[] data, String contentType, ReadSource src) {
        if (data == null || data.length == 0) return "";
        byte[] bytes = data;
        if (bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF) {
            byte[] nb = new byte[bytes.length - 3];
            System.arraycopy(bytes, 3, nb, 0, bytes.length - 3);
            bytes = nb;
        }
        String text = tryDecode(bytes, parseCharsetFromContentType(contentType));
        if (text != null) return stripBom(text);
        text = tryDecode(bytes, findMetaCharset(bytes));
        if (text != null) return stripBom(text);
        text = tryDecode(bytes, src == null ? null : src.charset);
        if (text != null) return stripBom(text);
        try {
            return stripBom(new String(bytes, "UTF-8"));
        } catch (Throwable t) {
            return stripBom(new String(bytes));
        }
    }

    private static String tryDecode(byte[] bytes, String charset) {
        if (charset == null) return null;
        String cs = charset.trim();
        if (cs.length() == 0) return null;
        if (cs.length() >= 2 && cs.startsWith("\"") && cs.endsWith("\"")) cs = cs.substring(1, cs.length() - 1);
        if (!Charset.isSupported(cs)) return null;
        try {
            return new String(bytes, cs);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String parseCharsetFromContentType(String ct) {
        if (ct == null) return null;
        Matcher m = Pattern.compile("charset\\s*=\\s*\"?([^\";\\s]+)").matcher(ct);
        if (m.find()) return m.group(1).trim();
        return null;
    }

    private static String findMetaCharset(byte[] bytes) {
        try {
            int len = Math.min(bytes.length, 16 * 1024);
            String head = new String(bytes, 0, len, "ISO-8859-1");
            Matcher m = META_CHARSET.matcher(head);
            if (m.find()) return m.group(1).trim();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String stripBom(String s) {
        if (s == null) return "";
        if (s.startsWith("\uFEFF")) return s.substring(1);
        return s;
    }

    private static boolean isXmlContentType(String ct) {
        if (ct == null) return false;
        return XML_CONTENT_TYPE.matcher(ct.trim()).matches();
    }

    private static boolean startsWithXmlDecl(String text) {
        if (text == null) return false;
        String t = text.trim();
        return t.regionMatches(true, 0, "<?xml", 0, 5);
    }

    /** 响应收尾：XML 声明头与 bodyJs 二选一（Legado executeStrRequest 的顺序，A18/B8）。 */
    private static String applyBodyJsAndXml(String text, String contentType, String finalUrl, UrlOptions opt, String srcName) {
        String t = text == null ? "" : text;
        if (isXmlContentType(contentType) && !startsWithXmlDecl(t)) {
            return "<?xml version=\"1.0\"?>" + t;
        }
        if (opt != null && opt.bodyJs != null && opt.bodyJs.trim().length() > 0) {
            try {
                String nb = ReadJs.evalToString(opt.bodyJs, t, finalUrl == null ? "" : finalUrl);
                if (nb != null) t = nb;
            } catch (Throwable e) {
                SpiderLog.log("native reading fetch bodyJs fail src=" + srcName + " js=" + trunc(opt.bodyJs, 200) + " err=" + e);
            }
        }
        return t;
    }

    /** data: URI（A17）：;base64, 的解码后按 charset 转字符串返回，不发网络请求；解码与 A1 共用。 */
    private static FetchResult fetchDataUri(ReadSource src, String url, UrlOptions opt) throws Exception {
        FetchResult r = new FetchResult();
        r.finalUrl = url;
        r.code = 200;
        byte[] raw;
        String mediatype = "text/plain";
        Matcher m = DATA_URI_BASE64.matcher(url);
        if (m.find()) {
            mediatype = m.group(1);
            String b64 = m.group(2).trim();
            try {
                raw = java.util.Base64.getMimeDecoder().decode(b64);
            } catch (Throwable t) {
                throw new Exception("data: URI base64 解码失败（源=" + srcName(src) + "）: " + t);
            }
        } else {
            int comma = url.indexOf(',');
            if (comma < 0) throw new Exception("data: URI 格式不对（源=" + srcName(src) + "）");
            mediatype = url.substring(5, comma);
            raw = percentDecodeToBytes(url.substring(comma + 1));
        }
        String ct = mediatype.length() > 0 ? mediatype : "text/plain";
        String text = decodeBody(raw, ct, src);
        r.text = applyBodyJsAndXml(text, ct, url, opt, srcName(src));
        r.bodyBytes = raw.length;
        return r;
    }

    /** data: URI 非 base64 部分的 percent 解码（+ 是字面加号，不当空格，区别于表单解码）。 */
    private static byte[] percentDecodeToBytes(String s) {
        if (s == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && isHexChar(s.charAt(i + 1)) && isHexChar(s.charAt(i + 2))) {
                out.write((hexVal(s.charAt(i + 1)) << 4) | hexVal(s.charAt(i + 2)));
                i += 3;
            } else if (c < 128) {
                out.write((byte) c);
                i++;
            } else {
                try {
                    byte[] bs = String.valueOf(c).getBytes("UTF-8");
                    out.write(bs, 0, bs.length);
                } catch (Throwable ignored) {
                }
                i++;
            }
        }
        return out.toByteArray();
    }

    private static boolean isHexChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f');
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return c - 'a' + 10;
    }

    // ---------------------------------------------------------------------------------------------
    // URL 选项解析（A15）、form/查询编码（A4/A5）
    // ---------------------------------------------------------------------------------------------

    /**
     * 切分 url 和 ,{...} 选项（A15）：正则 \s*,\s*(?=\{)，从后往前试，
     * 只有后面能解析成 JSON 的切分点才算（防 URL 里的 ,{{key}} 等误切）；
     * 解析失败先记日志再丢弃（先严格后宽松，见 parseOptionJson）。
     */
    private static String splitUrlOptions(String spec, UrlOptions opt, String srcName) {
        Matcher m = OPTION_SPLIT.matcher(spec);
        List<int[]> matches = new ArrayList<int[]>();
        while (m.find()) matches.add(new int[]{m.start(), m.end()});
        for (int i = matches.size() - 1; i >= 0; i--) {
            int start = matches.get(i)[0];
            int end = matches.get(i)[1];
            String optPart = spec.substring(end); // 从 { 开始
            JSONObject jo = parseOptionJson(optPart, srcName);
            if (jo != null) {
                fillUrlOptions(opt, jo, srcName);
                return spec.substring(0, start).trim();
            }
        }
        if (!matches.isEmpty()) {
            SpiderLog.log("native reading url option parse fail src=" + srcName + " spec=" + trunc(spec, 200));
        }
        return spec;
    }

    private static JSONObject parseOptionJson(String optPart, String srcName) {
        String s = optPart == null ? "" : optPart.trim();
        if (s.length() == 0 || !s.startsWith("{")) return null;
        try {
            return new JSONObject(s);
        } catch (Throwable strictFail) {
            JSONObject lenient = parseJsonLenient(s);
            if (lenient != null) {
                SpiderLog.log("native reading url option JSON 格式不规范 src=" + srcName + " 已按宽松解析继续用");
                return lenient;
            }
            return null;
        }
    }

    /** 最小宽松化：去 // 行注释与 /* *\/ 块注释（字符串内不动）、单引号转双引号、去多余逗号。 */
    private static JSONObject parseJsonLenient(String s) {
        try {
            String t = stripJsonComments(s);
            t = singleToDoubleQuotes(t);
            t = t.replaceAll(",\\s*([}\\]])", "$1");
            return new JSONObject(t);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String stripJsonComments(String s) {
        StringBuilder sb = new StringBuilder();
        boolean inStr = false;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (inStr) {
                sb.append(c);
                if (c == '\\' && i + 1 < s.length()) {
                    sb.append(s.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == '"') inStr = false;
                i++;
                continue;
            }
            if (c == '"') {
                inStr = true;
                sb.append(c);
                i++;
                continue;
            }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < s.length() && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i += 2;
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static String singleToDoubleQuotes(String s) {
        StringBuilder sb = new StringBuilder();
        boolean inDouble = false;
        boolean inSingle = false;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (inDouble) {
                sb.append(c);
                if (c == '\\' && i + 1 < s.length()) {
                    sb.append(s.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == '"') inDouble = false;
                i++;
                continue;
            }
            if (inSingle) {
                if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                    sb.append('"');
                    i += 2;
                    continue;
                }
                if (c == '\'') {
                    sb.append('"');
                    inSingle = false;
                    i++;
                    continue;
                }
                if (c == '"') sb.append('\\');
                sb.append(c);
                i++;
                continue;
            }
            if (c == '"') inDouble = true;
            else if (c == '\'') inSingle = true;
            sb.append(c == '\'' ? '"' : c);
            i++;
        }
        return sb.toString();
    }

    private static void fillUrlOptions(UrlOptions opt, JSONObject jo, String srcName) {
        Object mv = jo.opt("method");
        if (mv instanceof String) {
            String mm = ((String) mv).trim();
            if (mm.length() > 0) opt.method = mm.toUpperCase();
        }
        if (jo.has("charset")) {
            Object cv = jo.opt("charset");
            if (cv instanceof String) {
                String c = ((String) cv).trim();
                if (c.length() > 0) { opt.reqCharset = c; opt.reqCharsetExplicit = true; }
            }
        }
        if (jo.has("body")) {
            Object b = jo.opt("body");
            if (b != null && !JSONObject.NULL.equals(b)) {
                opt.body = (b instanceof JSONObject || b instanceof JSONArray) ? b.toString() : String.valueOf(b);
            }
        }
        Object ctv = jo.opt("contentType");
        if (ctv instanceof String) opt.contentType = (String) ctv;
        if (jo.has("headers") || jo.has("header")) {
            Object hv = jo.opt(jo.has("headers") ? "headers" : "header");
            Map<String, String> hm = parseHeadersOption(hv);
            if (hm != null) opt.headers = hm;
            else SpiderLog.log("native reading url option headers parse fail src=" + srcName);
        }
        Object jsv = jo.opt("js");
        if (jsv instanceof String) opt.js = (String) jsv;
        Object bjsv = jo.opt("bodyJs");
        if (bjsv instanceof String) opt.bodyJs = (String) bjsv;
        if (jo.has("retry")) opt.retry = jo.optInt("retry", 0);
    }

    /** headers 选项：对象，或字符串再按 JSON 解析一次（A3）。 */
    private static Map<String, String> parseHeadersOption(Object v) {
        if (v == null || JSONObject.NULL.equals(v)) return null;
        try {
            if (v instanceof JSONObject) {
                return jsonObjectToHeaderMap((JSONObject) v);
            }
            String s = String.valueOf(v).trim();
            if (s.length() == 0) return null;
            if (s.startsWith("{")) {
                return jsonObjectToHeaderMap(new JSONObject(s));
            }
            Map<String, String> out = new LinkedHashMap<String, String>();
            for (String line : s.split("\n")) {
                int idx = line.indexOf(':');
                if (idx > 0) out.put(line.substring(0, idx).trim(), line.substring(idx + 1).trim());
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Map<String, String> jsonObjectToHeaderMap(JSONObject o) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        java.util.Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            out.put(k, o.optString(k, ""));
        }
        return out;
    }

    /**
     * POST form 体逐字段编码（A4，Legado encodeParams isQuery=false）：
     * 按 &/= 切分，key、value 各自 URLEncoder.encode(value, charset)；
     * charset 为源选项值，"escape" 时用 JS escape()；选项没写 charset 时
     * 已编码的值原样保留（防双重编码）；整个 body 已经是 percent-encoded 的原样保留。
     */
    private static String encodeFormParams(String body, String reqCharset, boolean charsetExplicit) {
        if (body == null) return "";
        if (isEncodedFormBody(body)) return body;
        boolean checkEncoded = !charsetExplicit;
        boolean useEscape = reqCharset != null && "escape".equalsIgnoreCase(reqCharset.trim());
        String cs = useEscape ? null : ((reqCharset == null || reqCharset.trim().length() == 0) ? "UTF-8" : reqCharset.trim());
        StringBuilder sb = new StringBuilder();
        int len = body.length();
        int pos = 0;
        while (pos <= len) {
            if (sb.length() > 0) sb.append('&');
            int amp = body.indexOf('&', pos);
            if (amp < 0) amp = len;
            int eq = body.indexOf('=', pos);
            String key;
            String value = null;
            if (eq < 0 || eq > amp) {
                key = body.substring(pos, amp);
            } else {
                key = body.substring(pos, eq);
                value = body.substring(eq + 1, amp);
            }
            sb.append(encodeFormValue(key, checkEncoded, useEscape, cs));
            if (value != null) {
                sb.append('=');
                sb.append(encodeFormValue(value, checkEncoded, useEscape, cs));
            }
            pos = amp + 1;
        }
        return sb.toString();
    }

    private static String encodeFormValue(String v, boolean checkEncoded, boolean useEscape, String cs) {
        if (checkEncoded && isEncodedForm(v)) return v;
        if (useEscape) return jsEscape(v);
        try {
            return URLEncoder.encode(v, cs == null ? "UTF-8" : cs);
        } catch (Throwable t) {
            try { return URLEncoder.encode(v, "UTF-8"); } catch (Throwable t2) { return v; }
        }
    }

    /** JS escape()：保留 A-Z a-z 0-9 @ * - _ . + /，其余 %XX，>255 的 %uXXXX。 */
    private static String jsEscape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '@' || c == '*' || c == '-' || c == '_' || c == '.' || c == '+' || c == '/') {
                sb.append(c);
            } else if (c < 256) {
                sb.append('%').append(HEX_UPPER[(c >> 4) & 0xF]).append(HEX_UPPER[c & 0xF]);
            } else {
                sb.append("%u").append(HEX_UPPER[(c >> 12) & 0xF]).append(HEX_UPPER[(c >> 8) & 0xF])
                        .append(HEX_UPPER[(c >> 4) & 0xF]).append(HEX_UPPER[c & 0xF]);
            }
        }
        return sb.toString();
    }

    /** 整串是否已是合法 percent 编码（Legado NetworkUtils.encodedQuery：保留字符集 + 合法 %XX 才算）。 */
    private static boolean isEncodedQuery(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isQueryCheckKeep(c)) { i++; continue; }
            if (c == '%' && i + 2 < s.length() && isHexChar(s.charAt(i + 1)) && isHexChar(s.charAt(i + 2))) { i += 3; continue; }
            return false;
        }
        return true;
    }

    /** Legado NetworkUtils.encodedForm：只认 alnum + *-._ 与合法 %XX。 */
    private static boolean isEncodedForm(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isFormCheckKeep(c)) { i++; continue; }
            if (c == '%' && i + 2 < s.length() && isHexChar(s.charAt(i + 1)) && isHexChar(s.charAt(i + 2))) { i += 3; continue; }
            return false;
        }
        return true;
    }

    /** 整个 form body 是否已编码（&/= 是分隔符，也允许；+ 不允许，见 isEncodedForm）。 */
    private static boolean isEncodedFormBody(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isFormCheckKeep(c) || c == '&' || c == '=') { i++; continue; }
            if (c == '%' && i + 2 < s.length() && isHexChar(s.charAt(i + 1)) && isHexChar(s.charAt(i + 2))) { i += 3; continue; }
            return false;
        }
        return true;
    }

    /** encodedQuery 的保留字符集（Legado notNeedEncodingQuery）：alnum + !$&()*+,-./:;=?@[\]^_`{|}~。 */
    private static boolean isQueryCheckKeep(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return true;
        return "!$&()*+,-./:;=?@[\\]^_`{|}~".indexOf(c) >= 0;
    }

    /** encodedForm 的保留字符集（Legado notNeedEncodingForm）：alnum + *-._。 */
    private static boolean isFormCheckKeep(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return true;
        return c == '*' || c == '-' || c == '.' || c == '_';
    }

    /** RFC3986 查询编码器保留的字符集（Legado queryEncoder：UNRESERVED + !$%&()*+,/:;=?@[\]^`{|}）。 */
    private static boolean isQueryEncoderKeep(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return true;
        return "!$%&()*+,/:;=?@[\\]^`{|}~.-_".indexOf(c) >= 0;
    }

    /** GET 查询编码（A5）：只编 ? 后、# 之前的部分；空格编 %20（不是 +），界定符保留，已编码的段跳过。 */
    private static String encodeUrlQuery(String url, String charset) {
        if (url == null) return "";
        int q = url.indexOf('?');
        if (q < 0) return url;
        int frag = url.indexOf('#', q + 1);
        String head = url.substring(0, q + 1);
        String query = frag >= 0 ? url.substring(q + 1, frag) : url.substring(q + 1);
        String tail = frag >= 0 ? url.substring(frag) : "";
        if (query.length() == 0) return url;
        if (isEncodedQuery(query)) return url;
        return head + encodeQueryChars(query, charset) + tail;
    }

    private static String encodeQueryChars(String query, String charset) {
        String cs = (charset == null || charset.trim().length() == 0) ? "UTF-8" : charset.trim();
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < query.length()) {
            int cp = query.codePointAt(i);
            int clen = Character.charCount(cp);
            if (cp < 128 && isQueryEncoderKeep((char) cp)) {
                sb.append((char) cp);
            } else {
                byte[] bs;
                try {
                    bs = new String(Character.toChars(cp)).getBytes(cs);
                } catch (Throwable t) {
                    try { bs = new String(Character.toChars(cp)).getBytes("UTF-8"); } catch (Throwable t2) { bs = new byte[0]; }
                }
                for (int j = 0; j < bs.length; j++) {
                    sb.append('%').append(HEX_UPPER[(bs[j] >> 4) & 0xF]).append(HEX_UPPER[bs[j] & 0xF]);
                }
            }
            i += clen;
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------------------------------------
    // URL 占位与分页（A12/A13/A14）
    // ---------------------------------------------------------------------------------------------

    /** URL 模板里的 <js>...</js> / @js:...（A13，Legado AnalyzeUrl.analyzeJs）：大小写不敏感的 <js>；@js: 到串尾；多段按 @result 串联——上一段的结果是下一段的 result，段前后的普通文本用 replace("@result", result) 拼回。单段求值调 ReadJs.evalToString（不改 ReadJs.evalUrlJs）。 */
    private static String evalUrlJsChain(String spec, String baseUrl) throws Exception {
        Matcher m = JS_SEGMENT.matcher(spec);
        String result = spec;
        int start = 0;
        boolean found = false;
        while (m.find()) {
            found = true;
            if (m.start() > start) {
                String literal = spec.substring(start, m.start()).trim();
                if (literal.length() > 0) {
                    result = literal.replace("@result", result);
                }
            }
            String js = m.group(2) != null ? m.group(2) : m.group(1);
            if (js == null) js = "";
            result = ReadJs.evalToString(js, result, baseUrl);
            start = m.end();
        }
        if (!found) return spec;
        if (spec.length() > start) {
            String tail = spec.substring(start).trim();
            if (tail.length() > 0) {
                result = tail.replace("@result", result);
            }
        }
        return result;
    }

    private static boolean containsJsSegment(String spec) {
        if (spec == null) return false;
        return JS_SEGMENT.matcher(spec).find();
    }

    /** Legado <A,B,C...> 分页语法（A12，通用 N 分支）：第 1 页用第 1 段，第 2 页用第 2 段，超出段数用最后一段；page<=0（不传 page）时不替换，尖括号原样保留。比如 /latest/<,index_{{page}}.html>：第 1 页 → /latest/，第 2 页 → /latest/index_2.html；<,index_2.html,index_3.html>：第 3 页起用 index_3.html。没逗号或没闭合的 <...> 不是这写法，保留原样（连尖括号一起），不炸。 */
    private static String applyPageBranch(String url, int page) {
        if (url == null) return "";
        if (page <= 0) return url;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < url.length()) {
            int lt = url.indexOf('<', i);
            if (lt < 0) {
                sb.append(url.substring(i));
                break;
            }
            sb.append(url.substring(i, lt));
            int gt = url.indexOf('>', lt + 1);
            if (gt < 0) {
                sb.append(url.substring(lt));
                break;
            }
            String inside = url.substring(lt + 1, gt);
            int comma = inside.indexOf(',');
            if (comma < 0) {
                sb.append(url.substring(lt, gt + 1));
            } else {
                String[] parts = inside.split(",", -1);
                int idx = page - 1;
                if (idx >= parts.length) idx = parts.length - 1;
                if (idx < 0) idx = 0;
                sb.append(parts[idx].trim());
            }
            i = gt + 1;
        }
        return sb.toString();
    }

    /** URL 里的占位：{{key}} / {{searchKey}} / searchKey（URL 编码）、{{searchPage}} / {{page}} / searchPage；剩下的 {{...}} 是 JS 段（比如 {{cookie.removeCookie(source.getKey())}}），跑 Rhino，跑失败就替换成空串继续，不让一个 JS 段拖垮整次请求（A14：失败记带 JS 原文和源名的错，并把该源记为“URL JS 失败”）。顺序对齐 Legado：{{}} JS 先、<...> 后（JS 的输出里若含 <...> 也会被分支处理），再做 {{page}} 字符串替换（B 段里可能含 {{page}}）。 */
    private static String replaceUrlPlaceholders(String urlPart, ReadSource src, String keyword, int page, String charset) throws Exception {
        // 关键词在 URL 里要 URL 编码，按源声明的 charset 编（gb2312 的站要 gb2312 编码的关键词）；
        // 不支持的 charset 回退 UTF-8。
        String cs = (charset == null || charset.trim().length() == 0) ? "UTF-8" : charset.trim();
        String enc;
        try {
            enc = keyword == null ? "" : URLEncoder.encode(keyword, cs);
        } catch (Throwable e) {
            enc = keyword == null ? "" : URLEncoder.encode(keyword, "UTF-8");
        }
        String out = urlPart;
        out = out.replace("{{key}}", enc);
        out = out.replace("{{searchKey}}", enc);
        out = out.replace("searchKey", enc);
        if (page <= 0) {
            // 不传 page（详情/目录/正文）：Legado page==null 时 {{page}} 求值为空，这里先清掉，
            // 分支也不替换（applyPageBranch 里 page<=0 原样返回）。
            out = out.replace("{{searchPage}}", "");
            out = out.replace("{{page}}", "");
            out = out.replace("searchPage", "");
        } else {
            out = out.replace("{{searchPage}}", String.valueOf(page));
            out = out.replace("searchPage", String.valueOf(page));
        }
        // 剩下的 {{...}} 当 JS 算（page/key 已绑进 JsContext，{{page+1}}/{{key.length}} 能求值；
        // {{page}} 本身也是 JS 求值，见下面④的兜底）。
        int start = out.indexOf("{{");
        while (start >= 0) {
            int end = out.indexOf("}}", start + 2);
            if (end < 0) break;
            String js = out.substring(start + 2, end).trim();
            String v = "";
            if (js.length() > 0) {
                try {
                    if (src != null && ReadJs.context() == null) ReadJs.setContext(src, null, null, page, keyword == null ? "" : keyword);
                    v = ReadJs.evalToString(js, "", src == null ? "" : src.url);
                } catch (Throwable t) {
                    String srcKey = src == null ? "" : src.url;
                    String msg = "js=" + trunc(js, 200) + " err=" + t;
                    URL_JS_FAILURES.put(srcKey, msg);
                    SpiderLog.log("native reading fetch url js fail src=" + srcName(src) + " " + msg);
                    v = "";
                }
            }
            out = out.substring(0, start) + v + out.substring(end + 2);
            start = out.indexOf("{{");
        }
        // Legado <A,B,...> 分页语法：先选分支，再替换 {{page}}，这样 B 段里的 {{page}} 才能换成页码。
        out = applyPageBranch(out, page);
        if (page > 0) {
            out = out.replace("{{page}}", String.valueOf(page));
        }
        return out.trim();
    }

    /** POST body 里的占位：关键词用原文（不 URL 编码）。page<=0 时 {{page}} 置空（Legado page==null 语义）。 */
    private static String replaceBodyPlaceholders(String body, String keyword, int page) {
        String k = keyword == null ? "" : keyword;
        String out = body;
        out = out.replace("{{key}}", k);
        out = out.replace("{{searchKey}}", k);
        out = out.replace("searchKey", k);
        if (page <= 0) {
            out = out.replace("{{searchPage}}", "");
            out = out.replace("{{page}}", "");
            out = out.replace("searchPage", "");
        } else {
            out = out.replace("{{searchPage}}", String.valueOf(page));
            out = out.replace("{{page}}", String.valueOf(page));
            out = out.replace("searchPage", String.valueOf(page));
        }
        return out;
    }

    public static boolean isJson(String text) {
        if (text == null) return false;
        String t = text.trim();
        return t.startsWith("{") || t.startsWith("[");
    }

    /** 简单 JsonPath：$.a.b、$.a[0]、$.a[*]、a.b。返回 JSONObject / JSONArray / String / null。 */
    public static Object jsonPath(Object root, String rule) {
        if (root == null || rule == null) return null;
        String r = rule.trim();
        if (r.length() == 0) return root;
        if (r.startsWith("$")) r = r.substring(1);
        if (r.startsWith(".")) r = r.substring(1);
        if (r.length() == 0) return root;
        Object cur = root;
        for (String part : r.split("\\.")) {
            if (cur == null) return null;
            // a[0] / a[*]
            Matcher m = Pattern.compile("^([^\\[\\]]+)(\\[(\\d+|\\*)\\])?$").matcher(part);
            if (!m.find()) return null;
            String key = m.group(1);
            String idx = m.group(3);
            if (cur instanceof JSONObject) {
                cur = ((JSONObject) cur).opt(key);
            } else {
                return null;
            }
            if (idx != null && cur instanceof JSONArray) {
                JSONArray a = (JSONArray) cur;
                if ("*".equals(idx)) {
                    // [*] 后面还有字段时在外层处理不了，这里直接返回数组本身
                    return a;
                }
                int i = Integer.parseInt(idx);
                cur = (i >= 0 && i < a.length()) ? a.opt(i) : null;
            }
        }
        return cur;
    }

    public static String jsonString(Object root, String rule) {
        Object v = jsonPath(root, rule);
        if (v == null) return "";
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) sb.append("\n");
                sb.append(String.valueOf(a.opt(i)));
            }
            return sb.toString();
        }
        return String.valueOf(v);
    }

    /** HTML 规则：CSS 选择器，可带 @text/@href/@src/@html；"##" 后面的丢弃。 */
    public static String htmlString(String html, String baseUrl, String rule) {
        if (html == null || rule == null) return "";
        String r = rule.trim();
        if (r.length() == 0) return Jsoup.parse(html).text();
        int hash = r.indexOf("##");
        if (hash >= 0) r = r.substring(0, hash).trim();
        String attr = "text";
        int at = r.lastIndexOf('@');
        if (at > 0) {
            attr = r.substring(at + 1).trim();
            r = r.substring(0, at).trim();
        }
        try {
            Document doc = Jsoup.parse(html, baseUrl == null ? "" : baseUrl);
            Elements els = doc.select(r);
            if (els.isEmpty()) return "";
            Element el = els.first();
            if ("href".equals(attr) || "src".equals(attr)) return el.absUrl(attr);
            if ("html".equals(attr)) return el.html();
            if ("text".equals(attr)) return el.text();
            return el.attr(attr);
        } catch (Throwable t) {
            return "";
        }
    }

    public static List<Element> htmlList(String html, String baseUrl, String rule) {
        List<Element> out = new ArrayList<Element>();
        if (html == null || rule == null) return out;
        String r = rule.trim();
        int hash = r.indexOf("##");
        if (hash >= 0) r = r.substring(0, hash).trim();
        int at = r.lastIndexOf('@');
        if (at > 0) r = r.substring(0, at).trim();
        try {
            Document doc = Jsoup.parse(html, baseUrl == null ? "" : baseUrl);
            out.addAll(doc.select(r));
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 正文分页兜底：nextContentUrl 规则没算出下一页时，跟页面里同章节的 xxx_2.html 这类链接。
     *  只认同目录、同章节前缀、页码更大的链接，上一章/下一章的链接不会误跟。 */
    private static String contentPaginationFallback(String body, String curUrl) {
        try {
            Document doc = Jsoup.parse(body == null ? "" : body, curUrl == null ? "" : curUrl);
            String dir = curUrl;
            int slash = dir.lastIndexOf('/');
            if (slash < 0) return "";
            dir = dir.substring(0, slash + 1);
            String tail = curUrl.substring(slash + 1);
            String prefix = tail;
            int curPage = 1;
            int us = tail.lastIndexOf('_');
            int dot = tail.lastIndexOf('.');
            if (us > 0 && dot > us) {
                try {
                    curPage = Integer.parseInt(tail.substring(us + 1, dot));
                    prefix = tail.substring(0, us);
                } catch (Throwable ignored) {
                }
            } else if (dot > 0) {
                prefix = tail.substring(0, dot);
            }
            String best = "";
            int bestPage = Integer.MAX_VALUE;
            Elements links = doc.select("a[href]");
            for (int i = 0; i < links.size(); i++) {
                String href = links.get(i).attr("href");
                if (href == null || href.length() == 0) continue;
                String abs = resolveUrl(curUrl, href);
                if (abs.length() == 0 || !abs.startsWith(dir)) continue;
                String t2 = abs.substring(dir.length());
                int us2 = t2.lastIndexOf('_');
                int dot2 = t2.lastIndexOf('.');
                if (us2 <= 0 || dot2 <= us2) continue;
                if (!t2.substring(0, us2).equals(prefix)) continue;
                int p2;
                try {
                    p2 = Integer.parseInt(t2.substring(us2 + 1, dot2));
                } catch (Throwable ignored) {
                    continue;
                }
                if (p2 > curPage && p2 < bestPage) {
                    bestPage = p2;
                    best = abs;
                }
            }
            if (best.length() > 0) SpiderLog.log("native reading content pagination fallback nextUrl=" + best);
            return best;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 取单个字段：走 ReadRule（@json/@css/@xpath/@regex、&&/||、{{...}} 内嵌）。 */
    public static String field(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        ReadRule.checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        String r = ReadRule.firstSegment(rule);
        if (isJson(body) && jsonRoot != null) {
            return ReadRule.evalString(body, baseUrl, r, jsonRoot, htmlEl);
        }
        if (htmlEl != null) {
            return ReadRule.evalString(body, baseUrl, r, jsonRoot, htmlEl);
        }
        return ReadRule.evalString(body, baseUrl, r, jsonRoot, null);
    }

    /** 字段规则取完后应用 replaceRegex（字段级替换，格式同 ReadRule.applyReplace）。 */
    public static String fieldWithReplace(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, String replaceRegex) throws Exception {
        return ReadRule.applyReplace(field(body, baseUrl, rule, jsonRoot, htmlEl), replaceRegex);
    }

    private static final java.util.Set<String> loggedFieldFails = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** 单个字段取值：失败只记日志、返回空串，不让一个坏字段拖垮整次搜索/目录/详情。
     *  同一个字段同一种错只记一次，否则几百章的目录会把日志刷爆。 */
    public static String safeEval(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, String where) {
        try {
            return ReadRule.evalString(body, baseUrl, rule, jsonRoot, htmlEl);
        } catch (Throwable t) {
            String key = where + "|" + rule + "|" + t.getClass().getName();
            if (loggedFieldFails.size() < 200 && loggedFieldFails.add(key)) {
                SpiderLog.log("native reading field fail where=" + where + " rule=" + rule + " err=" + t);
            }
            return "";
        }
    }

    public static Object parseJson(String body) throws Exception {
        String t = body.trim();
        if (t.startsWith("[")) return new JSONArray(t);
        return new JSONObject(t);
    }

    public static String resolveUrl(String base, String url) {
        if (url == null || url.length() == 0) return "";
        url = url.trim();
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        if (url.startsWith("//")) return "https:" + url;
        try {
            return new URL(new URL(base), url).toString();
        } catch (Throwable ignored) {
            return url;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 流程层共用小工具（fix49 第二批 A；GAPS.md §4）
    // ---------------------------------------------------------------------------------------------

    /** 标题里 <img> 的拆分（Legado AppPattern.imgRegex）：(.*)((?:data|https?):[\s\S]+)$。 */
    private static final Pattern IMG_IN_TITLE = Pattern.compile("(.*)((?:data|https?):[\\s\\S]+)$");

    /**
     * 调用方登录重试（§1 A6 / §4 流程总纲）：fetchWithMeta 内已跑 checkLogin 并置
     * loginRetry，这里只在 loginRetry==true 时重发一次本次请求（不自动多重试）；
     * checkLogin 返回的替换体 fetchCore 里已写回 text，这里再取一次是防御。
     */
    private static FetchResult fetchWithLoginRetry(ReadSource src, String urlTemplate, String keyword, int page) throws Exception {
        FetchResult r = fetchWithMeta(src, urlTemplate, keyword, page);
        String repl = takeCheckLoginBody();
        if (repl != null) r.text = repl;
        if (r.loginRetry) {
            SpiderLog.log("native reading login retry src=" + srcName(src) + " url=" + urlTemplate);
            r = fetchWithMeta(src, urlTemplate, keyword, page);
            String repl2 = takeCheckLoginBody();
            if (repl2 != null) r.text = repl2;
        }
        return r;
    }

    /** 列表规则的 -/+ 前缀（§4 A13/A24，Legado BookList/BookChapterList）：- 开头剥掉并记倒序，+ 开头只剥掉。 */
    private static class ListRulePrefix {
        String rule = "";
        boolean reverse = false;
    }

    private static ListRulePrefix stripListRulePrefix(String rule) {
        ListRulePrefix p = new ListRulePrefix();
        String r = rule == null ? "" : rule;
        if (r.startsWith("-")) {
            p.reverse = true;
            p.rule = r.substring(1);
        } else if (r.startsWith("+")) {
            p.rule = r.substring(1);
        } else {
            p.rule = r;
        }
        return p;
    }

    /** Legado StringUtils.wordCountFormat(String)：纯数字 → >10000 时 "#.#万字" 否则 "N字"；非数字原样返回。 */
    private static String wordCountFormat(String wc) {
        if (wc == null) return "";
        String s = wc.trim();
        if (s.length() == 0) return "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return s;
        }
        try {
            long words = Long.parseLong(s);
            if (words <= 0) return "";
            if (words > 10000) {
                String f = new DecimalFormat("#.#", new DecimalFormatSymbols(Locale.US)).format(words / 10000.0);
                return f + "万字";
            }
            return words + "字";
        } catch (Throwable t) {
            return s;
        }
    }

    /** Legado String.isTrue()：空 / "null" → false；否则只要不是 false/no/not/0/0.0（忽略大小写）就是 true。 */
    private static boolean isTrueStr(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() == 0 || "null".equals(t)) return false;
        return !IS_TRUE_FALSE.matcher(t).matches();
    }

    /** 多值字段取值（§4 A2/A3 的 kind/downloadUrls，Legado getStringList 语义）：
     *  safeEval 已把多命中用 "\n" 连接（规则批 A4），这里按行切分、去空行。
     *  htmlEl 非空时按列表项元素取（搜索/发现的 kind 必须只取本条目的值）。 */
    private static List<String> evalStringList(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, String where) {
        List<String> out = new ArrayList<String>();
        String v = safeEval(body, baseUrl, rule, jsonRoot, htmlEl, where);
        if (v == null) return out;
        for (String line : v.split("\n")) {
            String t = line.trim();
            if (t.length() > 0) out.add(t);
        }
        return out;
    }

    private static String joinStrings(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static String trimLeading(String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return s.substring(i);
    }

    /**
     * 搜索 / 发现列表里一条书的字段解析（§4 A2/A12）：name/author/intro/coverUrl/bookUrl
     * 外加 kind（多值按逗号拼）/lastChapter/updateTime/wordCount（过 wordCountFormat）。
     * useExploreRules=true 时字段规则走 exploreRule()（ruleExplore 缺字段回退 ruleSearch），
     * 否则走 ruleSearch。bookUrl 为空时回退为本次请求的最终 URL（A12，Legado 用 baseUrl 兜底）。
     */
    private static void fillBookFromItem(ReadBook b, ReadSource src, Object itemObj, String body,
            String baseUrl, String finalUrl, boolean useExploreRules) {
        if (itemObj instanceof JSONObject) {
            JSONObject item = (JSONObject) itemObj;
            b.name = safeEval(body, baseUrl, fieldRule(src, "name", useExploreRules), item, null, "list.name");
            b.author = safeEval(body, baseUrl, fieldRule(src, "author", useExploreRules), item, null, "list.author");
            b.intro = safeEval(body, baseUrl, fieldRule(src, "intro", useExploreRules), item, null, "list.intro");
            b.coverUrl = resolveUrl(baseUrl, safeEval(body, baseUrl, fieldRule(src, "coverUrl", useExploreRules), item, null, "list.coverUrl"));
            b.bookUrl = resolveUrl(baseUrl, safeEval(body, baseUrl, fieldRule(src, "bookUrl", useExploreRules), item, null, "list.bookUrl"));
            List<String> kinds = evalStringList(body, baseUrl, fieldRule(src, "kind", useExploreRules), item, null, "list.kind");
            if (!kinds.isEmpty()) b.kind = joinStrings(kinds, ",");
            b.lastChapter = safeEval(body, baseUrl, fieldRule(src, "lastChapter", useExploreRules), item, null, "list.lastChapter");
            b.updateTime = safeEval(body, baseUrl, fieldRule(src, "updateTime", useExploreRules), item, null, "list.updateTime");
            String wc = safeEval(body, baseUrl, fieldRule(src, "wordCount", useExploreRules), item, null, "list.wordCount");
            if (wc.length() > 0) b.wordCount = wordCountFormat(wc);
        } else if (itemObj instanceof Element) {
            Element el = (Element) itemObj;
            b.name = safeEval(body, baseUrl, fieldRule(src, "name", useExploreRules), null, el, "list.name");
            b.author = safeEval(body, baseUrl, fieldRule(src, "author", useExploreRules), null, el, "list.author");
            b.intro = safeEval(body, baseUrl, fieldRule(src, "intro", useExploreRules), null, el, "list.intro");
            b.coverUrl = resolveUrl(baseUrl, safeEval(body, baseUrl, fieldRule(src, "coverUrl", useExploreRules), null, el, "list.coverUrl"));
            b.bookUrl = resolveUrl(baseUrl, safeEval(body, baseUrl, fieldRule(src, "bookUrl", useExploreRules), null, el, "list.bookUrl"));
            List<String> kinds = evalStringList(body, baseUrl, fieldRule(src, "kind", useExploreRules), null, el, "list.kind");
            if (!kinds.isEmpty()) b.kind = joinStrings(kinds, ",");
            b.lastChapter = safeEval(body, baseUrl, fieldRule(src, "lastChapter", useExploreRules), null, el, "list.lastChapter");
            b.updateTime = safeEval(body, baseUrl, fieldRule(src, "updateTime", useExploreRules), null, el, "list.updateTime");
            String wc = safeEval(body, baseUrl, fieldRule(src, "wordCount", useExploreRules), null, el, "list.wordCount");
            if (wc.length() > 0) b.wordCount = wordCountFormat(wc);
        } else if (itemObj != null) {
            b.name = String.valueOf(itemObj);
        }
        if (b.bookUrl == null || b.bookUrl.length() == 0) {
            b.bookUrl = finalUrl == null ? "" : finalUrl; // A12：bookUrl 为空回退为本次搜索的最终 URL
        }
    }

    private static String fieldRule(ReadSource src, String key, boolean useExploreRules) {
        return useExploreRules ? exploreRule(src, key) : ReadSource.ruleString(src.ruleSearch, key);
    }

    /**
     * 详情解析（§4 A3/A20/A21，detail() 与 search() 的 A1 直通共用；Legado BookInfo.analyzeBookInfo）：
     * body 已拿到（detail() 抓的或 search() 直通详情页的响应），不再发请求。
     *  - init：先重选内容作用域（只对 HTML 体；JSON 体不适用）；
     *  - 改名门控：仅 canReName 规则非空（且调用方允许）时用详情页书名/作者覆盖已有值，或已有值为空时覆盖；
     *  - kind/lastChapter/wordCount/updateTime 补读（lastChapter 同时写 latestChapterTitle，Legado 的字段名）；
     *  - 简介按 <usehtml>/<md>/<useweb> 前缀分流：三前缀原样存，否则过一次 HTML 转文本；
     *  - type==3（文件型）：读 downloadUrls，为空抛错，不走 tocUrl；
     *  - 其余：tocUrl 为空回退 bookUrl；tocUrl==bookUrl（或 ==最终 URL）时把原始 body 存进 book.tocHtml。
     */
    private static ReadBook parseDetailBody(ReadSource src, ReadBook book, String body, String finalUrl, boolean canReName) throws Exception {
        String baseUrl = (finalUrl == null || finalUrl.length() == 0) ? book.bookUrl : finalUrl;
        String parseBody = body == null ? "" : body;
        Object jsonRoot = null;
        boolean isJsonBody = isJson(parseBody);
        if (isJsonBody) {
            try { jsonRoot = parseJson(parseBody); } catch (Throwable ignored) {}
        }
        String initRule = ReadSource.ruleString(src.ruleBookInfo, "init");
        if (!isJsonBody && initRule.length() > 0) {
            try {
                String scoped = ReadRule.evalHtml(parseBody, baseUrl, initRule, null);
                if (scoped != null && scoped.trim().length() > 0) parseBody = scoped;
            } catch (Throwable t) {
                SpiderLog.log("native reading detail init fail src=" + srcName(src) + " rule=" + initRule + " err=" + t);
            }
        }
        String canReNameRule = ReadSource.ruleString(src.ruleBookInfo, "canReName");
        boolean mCanReName = canReName && canReNameRule.length() > 0;
        String v;
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "name"), jsonRoot, null, "detail.name");
        if (v.length() > 0 && (mCanReName || book.name == null || book.name.length() == 0)) book.name = v;
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "author"), jsonRoot, null, "detail.author");
        if (v.length() > 0 && (mCanReName || book.author == null || book.author.length() == 0)) book.author = v;
        List<String> kinds = evalStringList(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "kind"), jsonRoot, null, "detail.kind");
        if (!kinds.isEmpty()) book.kind = joinStrings(kinds, ",");
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "wordCount"), jsonRoot, null, "detail.wordCount");
        if (v.length() > 0) book.wordCount = wordCountFormat(v);
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "lastChapter"), jsonRoot, null, "detail.lastChapter");
        if (v.length() > 0) {
            book.lastChapter = v;
            book.latestChapterTitle = v;
        }
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "updateTime"), jsonRoot, null, "detail.updateTime");
        if (v.length() > 0) book.updateTime = v;
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "intro"), jsonRoot, null, "detail.intro");
        if (v.length() > 0) {
            String t = trimLeading(v);
            if (t.startsWith("<usehtml>") || t.startsWith("<md>") || t.startsWith("<useweb>")) {
                book.intro = t; // 富文本简介原样存（Legado BookInfo）
            } else if (v.indexOf('<') >= 0) {
                book.intro = Jsoup.parse(v).text().trim(); // HtmlFormatter.format ≈ HTML 转文本
            } else {
                book.intro = v;
            }
        }
        v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "coverUrl"), jsonRoot, null, "detail.coverUrl");
        if (v.length() > 0) book.coverUrl = resolveUrl(baseUrl, v);
        if (src != null && src.type == 3) {
            // 文件型源（Legado bookSourceType==3）：读 downloadUrls，为空抛错，不走 tocUrl。
            List<String> dl = evalStringList(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "downloadUrls"), jsonRoot, null, "detail.downloadUrls");
            List<String> abs = new ArrayList<String>();
            for (int i = 0; i < dl.size(); i++) {
                String u = resolveUrl(baseUrl, dl.get(i));
                if (u.length() > 0) abs.add(u);
            }
            if (abs.isEmpty()) throw new Exception("下载链接为空");
            book.downloadUrls = joinStrings(abs, "\n");
        } else {
            v = safeEval(parseBody, baseUrl, ReadSource.ruleString(src.ruleBookInfo, "tocUrl"), jsonRoot, null, "detail.tocUrl");
            if (v.length() > 0) book.tocUrl = resolveUrl(baseUrl, v);
            if (book.tocUrl == null || book.tocUrl.length() == 0) book.tocUrl = book.bookUrl;
            if (book.tocUrl.equals(book.bookUrl) || book.tocUrl.equals(baseUrl)) {
                book.tocHtml = body; // 详情页即目录页：存下原始 body，toc() 直接解析缓存（A20）
            }
        }
        return book;
    }

    /**
     * 在线 TXT 章节判断（A12 接线用）：首章响应体是纯文本（不是 HTML/JSON）即在线 TXT。
     * Legado 自己的 isOnLineTxt 是书级定义（非本地 + bookSourceType==0），这里按任务要求
     * 以章节响应体形态判断：HTML 章节（< 开头）不缩进，只有纯文本章节才逐行加 "　　"。
     */
    private static boolean isOnlineTxtBody(String body) {
        if (body == null) return false;
        String t = body.trim();
        if (t.length() == 0) return false;
        char c = t.charAt(0);
        return c != '<' && c != '{' && c != '[';
    }

    /** 章节 updateTime 的字数拆分（§4 A27，Legado BookChapterList + AppPattern.wordCountRegex，
     *  tocCountWords 默认 true）：命中 "12万字" 这类字数时数字进 wordCount、余文进 tag；没命中则全进 tag。 */
    private static void splitChapterUpdateTime(String info, ReadBook.ReadChapter c) {
        if (info == null || info.length() == 0) {
            c.tag = "";
            c.wordCount = "";
            return;
        }
        Matcher m = WORD_COUNT_IN_INFO.matcher(info);
        if (m.find()) {
            c.wordCount = m.group(1).trim();
            c.tag = info.substring(0, m.start()) + info.substring(m.end());
        } else {
            c.tag = info;
            c.wordCount = "";
        }
    }

    /** 拉目录前跑 preUpdateJs（§4 A28，Legado WebBook.runPreUpdateJs）：失败只记日志，不中断。 */
    private static void runPreUpdateJs(ReadSource src, ReadBook book) {
        String js = ReadSource.ruleString(src.ruleToc, "preUpdateJs");
        if (js.length() == 0) return;
        try {
            ReadJs.setContext(src, book, null);
            ReadJs.eval(js, "", book == null || book.bookUrl == null ? "" : book.bookUrl);
        } catch (Throwable t) {
            SpiderLog.log("native reading toc preUpdateJs fail src=" + srcName(src) + " err=" + t);
        }
    }

    /** 逐章跑 formatJs（fix50：runFormatJs 和流式 TocEmitter 都调它；index 是 0-based 全局序号）。 */
    private static void formatOneChapter(ReadSource src, ReadBook book, ReadBook.ReadChapter c, int index, String code) {
        if (code == null || code.length() == 0) return;
        try {
            ReadJs.setContext(src, book, c);
            String v = ReadJs.evalToString("var index = " + (index + 1) + ";\n" + code,
                    c.name, c.url == null ? "" : c.url);
            if (v != null && v.trim().length() > 0) c.name = v.trim();
        } catch (Throwable t) {
            SpiderLog.log("native reading toc formatJs fail src=" + srcName(src) + " chapter=" + c.name + " err=" + t);
        }
    }

    /** 拉完目录后逐章跑 formatJs 改标题（§4 A28，Legado BookChapterList）：
     *  Legado 绑 index（1-based）/chapter/title，返回值转字符串后回写标题；
     *  ReadJs 没绑 index，这里在代码前补一句 var index；失败记日志继续，空结果不覆盖原标题。 */
    private static void runFormatJs(ReadSource src, ReadBook book, List<ReadBook.ReadChapter> chapters) {
        String js = ReadSource.ruleString(src.ruleToc, "formatJs");
        if (js.length() == 0) return;
        String code = js.trim();
        if (startsWithIgnoreCase(code, "@js:")) code = code.substring(4).trim();
        if (code.length() == 0) return;
        for (int i = 0; i < chapters.size(); i++) {
            formatOneChapter(src, book, chapters.get(i), i, code);
        }
    }

    /**
     * 流式目录的逐批发射器（fix50）：loadToc 建一个，全程共用。
     * 职责：增量去重（先到先得，和旧的最终去重一致）、全局序号、逐章 formatJs、
     * 累计最终列表、经 listener.onPage 回调。只在非倒序的流式模式下用。
     * emit 是同步的（并行页的回调在调用方按页码顺序取结果后才调，单线程）。
     */
    private static class TocEmitter {
        final TocListener listener;
        final ReadSource src;
        final ReadBook book;
        final String formatJsCode;
        final Set<String> seen = new HashSet<String>();
        final List<ReadBook.ReadChapter> all = new ArrayList<ReadBook.ReadChapter>();
        int parsedTotal = 0; // 已解析的原始章数（含被去重的），串行页的 indexBase 用它
        int nextIndex = 0;   // 下一个发出的全局序号

        TocEmitter(TocListener listener, ReadSource src, ReadBook book) {
            this.listener = listener;
            this.src = src;
            this.book = book;
            String js = ReadSource.ruleString(src.ruleToc, "formatJs");
            String code = js == null ? "" : js.trim();
            if (startsWithIgnoreCase(code, "@js:")) code = code.substring(4).trim();
            this.formatJsCode = code;
        }

        /** 发一批：去重、编号、formatJs、累计、回调。 */
        synchronized void emit(List<ReadBook.ReadChapter> batch, int pageNo) {
            if (batch == null || batch.isEmpty()) return;
            List<ReadBook.ReadChapter> out = new ArrayList<ReadBook.ReadChapter>();
            for (int i = 0; i < batch.size(); i++) {
                ReadBook.ReadChapter c = batch.get(i);
                parsedTotal++;
                String key = c.url != null && c.url.length() > 0 ? c.url : c.name;
                if (!seen.add(key)) continue;
                c.index = nextIndex++;
                if (formatJsCode.length() > 0) formatOneChapter(src, book, c, c.index, formatJsCode);
                out.add(c);
            }
            if (out.isEmpty()) return;
            all.addAll(out);
            if (listener != null) {
                try { listener.onPage(out, pageNo); } catch (Throwable ignored) {}
            }
        }
    }

    /** 一页目录的解析结果：章节 + 下一页地址（规则算出的，含分页兜底）。 */
    private static class TocPageResult {
        List<ReadBook.ReadChapter> chapters = new ArrayList<ReadBook.ReadChapter>();
        List<String> nextUrls = new ArrayList<String>();
    }

    /**
     * 解析一页目录（§4 A4/A26/A27，Legado BookChapterList.analyzeChapterList 的单页部分）：
     * 读 chapterName/chapterUrl/isVolume/isVip/isPay/updateTime；卷章节保留，
     * 无链接时 url = 标题 + 全局序号合成；非卷章节无链接沿用旧行为丢弃（Legado 会用
     * baseUrl 兜底，但那会把目录页当正文抓）；updateTime 拆字数进 wordCount、余文进 tag。
     * indexBase 是之前各页已解析的元素个数，保证跨页合成的卷 URL 不重名。
     */
    private static TocPageResult parseTocPage(ReadSource src, ReadBook book, String body, String pageUrl,
            String listRule, int indexBase, TocEmitter emitter, int pageNo) {
        TocPageResult r = new TocPageResult();
        Object jsonRoot = null;
        if (isJson(body)) {
            try { jsonRoot = parseJson(body); } catch (Throwable ignored) {}
        }
        List<Object> items = new ArrayList<Object>();
        try {
            items = ReadRule.evalList(body, pageUrl, listRule, jsonRoot);
        } catch (Throwable t) {
            SpiderLog.log("native reading toc list fail src=" + srcName(src) + " url=" + pageUrl + " err=" + t);
            return r;
        }
        SpiderLog.log("native reading toc src=" + srcName(src) + " book=" + book.name + " listItems=" + items.size() + " listRule=" + listRule);
        List<String> chapterUrls = new ArrayList<String>();
        // fix50 流式：页内分批（TOC_STREAM_BATCH 章一批），边解析边经 emitter 发出去；
        // emitter 为 null（非流式）时不分批，和原来一样整页返回。
        List<ReadBook.ReadChapter> batch = new ArrayList<ReadBook.ReadChapter>();
        for (int i = 0; i < items.size(); i++) {
            Object itemObj = items.get(i);
            ReadBook.ReadChapter c = new ReadBook.ReadChapter();
            if (itemObj instanceof JSONObject) {
                JSONObject item = (JSONObject) itemObj;
                c.name = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterName"), item, null, "toc.chapterName");
                c.url = resolveUrl(pageUrl, safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterUrl"), item, null, "toc.chapterUrl"));
                c.isVolume = isTrueStr(safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "isVolume"), item, null, "toc.isVolume"));
                String info = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "updateTime"), item, null, "toc.updateTime");
                c.updateTime = info;
                if (c.isVolume) c.tag = info; else splitChapterUpdateTime(info, c);
            } else if (itemObj instanceof Element) {
                Element el = (Element) itemObj;
                c.name = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterName"), null, el, "toc.chapterName");
                c.url = resolveUrl(pageUrl, safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterUrl"), null, el, "toc.chapterUrl"));
                c.isVolume = isTrueStr(safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "isVolume"), null, el, "toc.isVolume"));
                String info = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "updateTime"), null, el, "toc.updateTime");
                c.updateTime = info;
                if (c.isVolume) c.tag = info; else splitChapterUpdateTime(info, c);
            } else {
                continue;
            }
            if (c.name.length() == 0) continue;
            c.isVip = isTrueStr(safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "isVip"),
                    itemObj instanceof JSONObject ? (JSONObject) itemObj : null,
                    itemObj instanceof Element ? (Element) itemObj : null, "toc.isVip"));
            c.isPay = isTrueStr(safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "isPay"),
                    itemObj instanceof JSONObject ? (JSONObject) itemObj : null,
                    itemObj instanceof Element ? (Element) itemObj : null, "toc.isPay"));
            if (c.url.length() == 0) {
                if (c.isVolume) {
                    c.url = c.name + (indexBase + i); // Legado：url = title + index
                } else {
                    continue;
                }
            }
            r.chapters.add(c);
            chapterUrls.add(c.url);
            if (emitter != null) {
                batch.add(c);
                if (batch.size() >= TOC_STREAM_BATCH) {
                    emitter.emit(batch, pageNo);
                    batch.clear();
                }
            }
        }
        if (emitter != null && !batch.isEmpty()) {
            emitter.emit(batch, pageNo);
            batch.clear();
        }
        if (r.chapters.isEmpty() && !items.isEmpty() && items.get(0) instanceof Element) {
            Element el = (Element) items.get(0);
            String n = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterName"), null, el, "toc.diag.chapterName");
            String u = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterUrl"), null, el, "toc.diag.chapterUrl");
            SpiderLog.log("native reading toc empty src=" + srcName(src) + " book=" + book.name + " firstName=" + n + " firstUrl=" + u + " chapterNameRule=" + ReadSource.ruleString(src.ruleToc, "chapterName") + " chapterUrlRule=" + ReadSource.ruleString(src.ruleToc, "chapterUrl"));
        }
        r.nextUrls = nextTocUrls(src, body, pageUrl, chapterUrls, jsonRoot);
        if (r.nextUrls.isEmpty()) {
            // fix50：只在需要兜底时才解析一次 Document，传给 paginationFallback，不让它再解析一遍。
            Document doc = null;
            try { doc = Jsoup.parse(body == null ? "" : body, pageUrl == null ? "" : pageUrl); } catch (Throwable ignored) {}
            if (doc != null) r.nextUrls = paginationFallback(doc, pageUrl, chapterUrls);
        }
        return r;
    }

    /** nextContentUrl 列表项转 URL（A32，Legado getStringList(isUrl=true) 语义）：
     *  evalList 对 CSS 规则返回元素（不是字符串），这里元素取 href/src 绝对地址
     *  （都没有时取文本），字符串原样，JSON 对象/数组跳过。 */
    private static String nextUrlToString(Object o, String baseUrl) {
        if (o == null) return "";
        if (o instanceof Element) {
            Element el = (Element) o;
            String u = el.absUrl("href");
            if (u.length() == 0) u = el.absUrl("src");
            if (u.length() == 0) u = el.text();
            return u == null ? "" : u.trim();
        }
        if (o instanceof JSONObject || o instanceof JSONArray) return "";
        return String.valueOf(o).trim();
    }

    /** 一页正文的解析结果：本页正文 + 下一页地址列表（A32：evalList 取全部）。 */
    private static class ContentPage {
        String part = "";
        List<String> nextUrls = new ArrayList<String>();
    }

    /**
     * 解析一页正文（§4 A5/A6/A32/A36，Legado BookContent.analyzeContent 的单页部分）：
     * JSON 体用 6 参 evalString(unescape=false)，取空时 part=""（不再回退整段原始 JSON）；
     * 音频/视频（type 1/4）跳过 HTML 净化直接取链接；图片型（type 2）在文本后附上图片链接，
     * 至少别把内容净化成空；普通文本走原来的 evalHtml + <br>/<p> 转文本。
     */
    private static ContentPage parseContentPage(ReadSource src, ReadBook.ReadChapter chapter, String body,
            String baseUrl, String rule, String nextRule, int type) {
        ContentPage cp = new ContentPage();
        if (isJson(body)) {
            Object root = null;
            try { root = parseJson(body); } catch (Throwable ignored) {}
            String v = "";
            try {
                v = ReadRule.evalString(body, baseUrl, rule, root, null, false);
            } catch (Throwable t) {
                SpiderLog.log("native reading content eval fail src=" + srcName(src) + " chapter=" + chapter.name + " err=" + t);
            }
            cp.part = v == null ? "" : v; // A36：规则取空就是空，不回退整段原始 JSON（空正文走 A33 抛错）
        } else if (type == 1 || type == 4) {
            // A6：音频/视频取的是链接，不需要 HTML 格式化。
            String v = "";
            try {
                v = ReadRule.evalString(body, baseUrl, rule, null, null, false);
            } catch (Throwable t) {
                SpiderLog.log("native reading content eval fail src=" + srcName(src) + " chapter=" + chapter.name + " err=" + t);
            }
            cp.part = v == null ? "" : v.trim();
        } else {
            // CSS / XPath / Regex 统一走 ReadRule，取第一块 HTML 再转文本
            String html = "";
            try {
                html = ReadRule.evalHtml(body, baseUrl, rule, null);
            } catch (Throwable t) {
                SpiderLog.log("native reading content eval fail src=" + srcName(src) + " chapter=" + chapter.name + " err=" + t);
            }
            if (html.length() == 0) {
                // 链式规则在这一页没取到（比如 tag.div.3 这一页只有 3 个 div）：退回第一段
                // 选择器取整块内容，总比整章失败强；再取不到就留空，由调用方决定是否继续分页。
                try {
                    Document doc = Jsoup.parse(body, baseUrl);
                    String sel = ReadRule.translateCss(ReadRule.firstChainSegment(rule));
                    if (sel.length() > 0) {
                        Elements els = doc.select(sel);
                        if (!els.isEmpty()) html = els.first().html();
                    }
                } catch (Throwable ignored) {
                }
            }
            String part = "";
            if (html.length() > 0) {
                html = html.replaceAll("(?i)<br[^>]*>", "\n");
                html = html.replaceAll("(?i)</p>\\s*<p[^>]*>", "\n\n");
                html = html.replaceAll("(?i)<p[^>]*>", "");
                html = html.replaceAll("(?i)</p>", "\n\n");
                part = Jsoup.parse(html).text();
                String whole = Jsoup.parse(html).wholeText();
                if (whole != null && whole.trim().length() > part.length()) part = whole.trim();
                part = part.trim();
                if (type == 2) {
                    // A6：图片型保留图片链接，附在文本后（没图片渲染前至少别净化成空）。
                    try {
                        Elements imgs = Jsoup.parse(html, baseUrl).select("img[src]");
                        StringBuilder sb = new StringBuilder(part);
                        for (int i = 0; i < imgs.size(); i++) {
                            String u = imgs.get(i).absUrl("src");
                            if (u.length() > 0) {
                                if (sb.length() > 0) sb.append("\n");
                                sb.append(u);
                            }
                        }
                        part = sb.toString();
                    } catch (Throwable ignored) {
                    }
                }
            }
            cp.part = part;
        }
        if (nextRule != null && nextRule.length() > 0) {
            try {
                Object root = null;
                if (isJson(body)) {
                    try { root = parseJson(body); } catch (Throwable ignored) {}
                }
                List<Object> nl = ReadRule.evalList(body, baseUrl, nextRule, root);
                for (int i = 0; i < nl.size(); i++) {
                    String s = nextUrlToString(nl.get(i), baseUrl);
                    if (s.length() > 0 && !"undefined".equals(s) && !"null".equals(s)) cp.nextUrls.add(s);
                }
            } catch (Throwable t) {
                SpiderLog.log("native reading content next fail src=" + srcName(src) + " err=" + t);
            }
        }
        return cp;
    }

    // ---------------------------------------------------------------------------------------------
    // 四步解析：搜索 / 详情 / 目录 / 正文
    // ---------------------------------------------------------------------------------------------

    public static List<ReadBook> search(ReadSource src, String keyword, int page) throws Exception {
        if (src.searchUrl == null || src.searchUrl.trim().length() == 0) {
            throw new Exception("该书源没有 searchUrl");
        }
        ReadJs.setContext(src, null, null);
        // fetchWithMeta 内已统一跑登录检查（loginRetry 时重发一次）；旧的 loginIfNeeded() 空跑已删。
        FetchResult fr = fetchWithLoginRetry(src, src.searchUrl, keyword, page);
        if (fr.code < 200 || fr.code >= 400) {
            String snippet = fr.text == null ? "" : fr.text;
            if (snippet.length() > 500) snippet = snippet.substring(0, 500);
            throw new Exception("HTTP " + fr.code + "（源=" + srcName(src) + " URL=" + fr.finalUrl + "）" + (snippet.length() > 0 ? " body=" + snippet : ""));
        }
        String body = fr.text;
        String finalUrl = fr.finalUrl == null || fr.finalUrl.length() == 0 ? src.url : fr.finalUrl;
        String pattern = src.bookUrlPattern == null ? "" : src.bookUrlPattern.trim();
        // A1：最终 URL 命中 bookUrlPattern → 响应就是详情页，按详情解析（infoHtml=body 带上），直接返回。
        if (pattern.length() > 0 && urlMatchesPattern(finalUrl, pattern, srcName(src))) {
            ReadBook b = new ReadBook();
            b.bookUrl = finalUrl;
            b.sourceUrl = src.url;
            b.sourceName = src.name;
            b.infoHtml = body;
            try {
                parseDetailBody(src, b, body, finalUrl, false);
            } catch (Throwable t) {
                SpiderLog.log("native reading search detail fallback fail src=" + src.name + " err=" + t);
            }
            List<ReadBook> one = new ArrayList<ReadBook>();
            if (b.name != null && b.name.length() > 0) one.add(b);
            SpiderLog.log("native reading search src=" + src.name + " key=" + keyword + " detail passthrough results=" + one.size());
            return one;
        }
        ListRulePrefix lp = stripListRulePrefix(ReadSource.ruleString(src.ruleSearch, "bookList"));
        String listRule = lp.rule;
        checkSupported(listRule);
        List<ReadBook> out = new ArrayList<ReadBook>();
        Object jsonRoot = null;
        if (isJson(body)) jsonRoot = parseJson(body);
        List<Object> items = ReadRule.evalList(body, finalUrl, listRule, jsonRoot);
        SpiderLog.log("native reading search src=" + src.name + " key=" + keyword + " listItems=" + items.size() + " listRule=" + listRule);
        if (items.isEmpty() && pattern.length() == 0) {
            // A1：列表为空且 bookUrlPattern 为空 → 也回退到详情解析（搜到唯一结果直接跳详情页的站）。
            ReadBook b = new ReadBook();
            b.bookUrl = finalUrl;
            b.sourceUrl = src.url;
            b.sourceName = src.name;
            b.infoHtml = body;
            try {
                parseDetailBody(src, b, body, finalUrl, false);
            } catch (Throwable t) {
                SpiderLog.log("native reading search detail fallback fail src=" + src.name + " err=" + t);
            }
            if (b.name != null && b.name.length() > 0) out.add(b);
            SpiderLog.log("native reading search src=" + src.name + " key=" + keyword + " detail fallback results=" + out.size());
            return out;
        }
        Set<String> seen = new HashSet<String>();
        for (Object itemObj : items) {
            ReadBook b = new ReadBook();
            ReadJs.setContext(src, b, null);
            fillBookFromItem(b, src, itemObj, body, finalUrl, finalUrl, false);
            b.sourceUrl = src.url;
            b.sourceName = src.name;
            if (b.name.length() > 0 && b.bookUrl.length() > 0) {
                // 单源内去重（§4 A14 的源内一层，按 name+bookUrl；跨源合并是 UI 批的地盘）。
                String key = b.name + "\n" + b.bookUrl;
                if (seen.add(key)) out.add(b);
            }
        }
        if (lp.reverse) {
            // A13：列表规则以 - 开头表示倒序（前缀已剥，最后反转结果）。
            java.util.Collections.reverse(out);
        }
        if (out.isEmpty() && !items.isEmpty()) {
            // 列表找到了，书名/地址却全空：把第一条的取值记下来，下次看日志就知道是哪个字段的规则不对
            Object first = items.get(0);
            if (first instanceof Element) {
                Element el = (Element) first;
                String n = safeEval(body, finalUrl, ReadSource.ruleString(src.ruleSearch, "name"), null, el, "search.diag.name");
                String u = safeEval(body, finalUrl, ReadSource.ruleString(src.ruleSearch, "bookUrl"), null, el, "search.diag.bookUrl");
                SpiderLog.log("native reading search empty src=" + src.name + " firstName=" + n + " firstBookUrl=" + u + " nameRule=" + ReadSource.ruleString(src.ruleSearch, "name") + " bookUrlRule=" + ReadSource.ruleString(src.ruleSearch, "bookUrl"));
            } else {
                SpiderLog.log("native reading search empty src=" + src.name + " firstItem=" + String.valueOf(first));
            }
        }
        SpiderLog.log("native reading search src=" + src.name + " key=" + keyword + " results=" + out.size());
        return out;
    }

    /** bookUrlPattern 命中判断（§4 A1，Legado baseUrl.matches(pattern)：全串匹配；正则本身非法时记日志当不命中）。 */
    private static boolean urlMatchesPattern(String url, String pattern, String srcName) {
        if (url == null || pattern == null) return false;
        try {
            return Pattern.compile(pattern).matcher(url).matches();
        } catch (Throwable t) {
            SpiderLog.log("native reading bookUrlPattern invalid src=" + srcName + " pattern=" + pattern + " err=" + t);
            return false;
        }
    }

    /** 发现分类：解析书源的 exploreUrl。支持三种写法：
     *  JSON 对象 {"玄幻":"https://...","都市":"https://..."}；
     *  多行 "分类名::地址"；
     *  单个地址（没有分类名时用书源名当分类名）。返回每项 {分类名, 地址}。 */
    public static List<String[]> exploreCategories(ReadSource src) {
        List<String[]> out = new ArrayList<String[]>();
        String raw = src == null ? "" : src.exploreUrl;
        if (raw == null) return out;
        raw = raw.trim();
        if (raw.length() == 0) return out;
        if (raw.startsWith("{")) {
            try {
                JSONObject o = new JSONObject(raw);
                java.util.Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String name = keys.next();
                    String url = o.optString(name, "");
                    if (url.length() > 0) out.add(new String[]{name, url});
                }
                return out;
            } catch (Throwable ignored) {
            }
        }
        if (raw.startsWith("[")) {
            // exploreUrl 是 JSON 数组：[{"title":"男生","url":"..."}, ...]，常见于
            // 鬼书集网这类源。以前没解析，整串 JSON 被当成地址去抓，直接 404。
            // url 为空的是分组标题，跳过；解析不到有效分类时退回下面的行解析。
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String name = o.optString("title", "");
                    if (name.length() == 0) name = o.optString("name", "");
                    String u = o.optString("url", "");
                    if (name.length() > 0 && u.length() > 0) out.add(new String[]{name, u});
                }
                if (!out.isEmpty()) return out;
            } catch (Throwable ignored) {
            }
        }
        String[] lines = raw.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.length() == 0) continue;
            int sep = line.indexOf("::");
            if (sep > 0) {
                out.add(new String[]{line.substring(0, sep).trim(), line.substring(sep + 2).trim()});
            } else {
                out.add(new String[]{src.name, line});
            }
        }
        return out;
    }

    /** 发现的字段规则：ruleExplore 里没有就用 ruleSearch 的（发现本来就是复用搜索的
     *  字段解析；有些源的 ruleExplore 只写了 bookList，字段全靠搜索规则）。 */
    private static String exploreRule(ReadSource src, String key) {
        String r = ReadSource.ruleString(src.ruleExplore, key);
        if (r.length() == 0) r = ReadSource.ruleString(src.ruleSearch, key);
        return r;
    }

    /** 发现页：按 exploreUrl + ruleExplore 取书单，复用 search 的字段解析。 */
    public static List<ReadBook> explore(ReadSource src, String exploreUrl) throws Exception {
        return explore(src, exploreUrl, 1);
    }

    /** 发现分页：page>1 时把地址里的 {{page}} 或尾巴的数字页码（…/1.html）
     *  换成对应页码；没有页码的地址只能拉第 1 页。 */
    public static List<ReadBook> explore(ReadSource src, String exploreUrl, int page) throws Exception {
        // A37：没有 ruleExplore 的源也允许发现（字段规则按 exploreRule() 回退到 ruleSearch；
        // 以前这里直接抛错，有 exploreUrl 但没写 ruleExplore 的源整个消失）。
        String url = exploreUrl == null || exploreUrl.length() == 0 ? src.exploreUrl : exploreUrl;
        if (url == null || url.trim().length() == 0) throw new Exception("该书源没有 exploreUrl");
        url = explorePageUrl(url, page);
        ReadJs.setContext(src, null, null);
        // fetchWithMeta 内已统一跑登录检查（loginRetry 时重发一次）；旧的 loginIfNeeded() 空跑已删。
        FetchResult fr = fetchWithLoginRetry(src, url, "", page);
        if (fr.code < 200 || fr.code >= 400) {
            String snippet = fr.text == null ? "" : fr.text;
            if (snippet.length() > 500) snippet = snippet.substring(0, 500);
            throw new Exception("HTTP " + fr.code + "（源=" + srcName(src) + " URL=" + fr.finalUrl + "）" + (snippet.length() > 0 ? " body=" + snippet : ""));
        }
        String body = fr.text;
        String finalUrl = fr.finalUrl == null || fr.finalUrl.length() == 0 ? src.url : fr.finalUrl;
        ListRulePrefix lp = stripListRulePrefix(exploreRule(src, "bookList"));
        String listRule = lp.rule;
        checkSupported(listRule);
        List<ReadBook> out = new ArrayList<ReadBook>();
        Object jsonRoot = null;
        if (isJson(body)) jsonRoot = parseJson(body);
        List<Object> items = ReadRule.evalList(body, finalUrl, listRule, jsonRoot);
        if (items.isEmpty()) {
            // 发现的 bookList 抓不到东西时，用搜索的 bookList 再试一次：
            // 有些源的 ruleExplore.bookList 是写给别的页面的，或者根本不对。
            String searchListRule = ReadSource.ruleString(src.ruleSearch, "bookList");
            if (searchListRule.length() > 0 && !searchListRule.equals(listRule)) {
                SpiderLog.log("native reading explore list fallback src=" + src.name + " rule=" + listRule);
                ListRulePrefix lp2 = stripListRulePrefix(searchListRule);
                listRule = lp2.rule;
                if (lp2.reverse) lp.reverse = true;
                checkSupported(listRule);
                items = ReadRule.evalList(body, finalUrl, listRule, jsonRoot);
            }
        }
        SpiderLog.log("native reading explore list src=" + src.name + " rule=" + listRule + " listItems=" + items.size());
        String firstName = "";
        String firstUrl = "";
        Set<String> seen = new HashSet<String>();
        for (Object itemObj : items) {
            ReadBook b = new ReadBook();
            ReadJs.setContext(src, b, null);
            fillBookFromItem(b, src, itemObj, body, finalUrl, finalUrl, true);
            if (firstName.length() == 0) { firstName = b.name; firstUrl = b.bookUrl; }
            b.sourceUrl = src.url;
            b.sourceName = src.name;
            if (b.name.length() > 0 && b.bookUrl.length() > 0) {
                String key = b.name + "\n" + b.bookUrl;
                if (seen.add(key)) out.add(b);
            }
        }
        if (lp.reverse) {
            // A13：列表规则以 - 开头表示倒序（前缀已剥，最后反转结果）。
            java.util.Collections.reverse(out);
        }
        SpiderLog.log("native reading explore src=" + src.name + " results=" + out.size()
                + (out.isEmpty() ? " firstName=" + firstName + " firstUrl=" + firstUrl : ""));
        return out;
    }

    private static String explorePageUrl(String url, int page) {
        if (url == null) return "";
        if (page <= 1) return url;
        if (url.contains("{{page}}") || url.contains("{{searchPage}}")) return url;
        int slash = url.lastIndexOf('/');
        String tail = slash >= 0 ? url.substring(slash + 1) : url;
        if (tail.contains("?") || tail.contains("#")) return url;
        int dot = tail.lastIndexOf('.');
        String num = dot > 0 ? tail.substring(0, dot) : tail;
        if (num.length() == 0) return url;
        for (int i = 0; i < num.length(); i++) {
            if (num.charAt(i) < '0' || num.charAt(i) > '9') return url;
        }
        String nt = String.valueOf(page) + (dot > 0 ? tail.substring(dot) : "");
        return (slash >= 0 ? url.substring(0, slash + 1) : "") + nt;
    }

    /** 详情页：补全简介/封面/目录地址；规则缺失时原值不动。
     *  A20：book.infoHtml 非空时直接解析不发请求（搜索直通详情页的结果自带 infoHtml）。
     *  其余解析见 parseDetailBody（init/canReName/字段补读/简介前缀/type==3/tocHtml）。 */
    public static ReadBook detail(ReadSource src, ReadBook book) throws Exception {
        if (book.bookUrl == null || book.bookUrl.length() == 0) return book;
        if (src.ruleBookInfo == null) return book;
        ReadJs.setContext(src, book, null);
        String body;
        String finalUrl;
        if (book.infoHtml != null && book.infoHtml.length() > 0) {
            body = book.infoHtml;
            finalUrl = book.bookUrl;
        } else {
            // fetchWithMeta 内已统一跑登录检查（loginRetry 时重发一次）。
            FetchResult fr = fetchWithLoginRetry(src, book.bookUrl, "", 1);
            if (fr.code < 200 || fr.code >= 400) {
                String snippet = fr.text == null ? "" : fr.text;
                if (snippet.length() > 500) snippet = snippet.substring(0, 500);
                throw new Exception("HTTP " + fr.code + "（源=" + srcName(src) + " URL=" + fr.finalUrl + "）" + (snippet.length() > 0 ? " body=" + snippet : ""));
            }
            body = fr.text;
            finalUrl = fr.finalUrl == null || fr.finalUrl.length() == 0 ? book.bookUrl : fr.finalUrl;
        }
        parseDetailBody(src, book, body, finalUrl, true);
        SpiderLog.log("native reading detail src=" + src.name + " book=" + book.name + " tocUrl=" + book.tocUrl);
        return book;
    }

    /** 目录流式回调（fix50）：每解析完一批章节立刻回调，不用等全部页抓完。 */
    public interface TocListener {
        /** 一批章节就绪（同一页可能分多批，pageIndex 相同，按到达顺序追加）。pageIndex 从 1 开始。 */
        void onPage(List<ReadBook.ReadChapter> pageChapters, int pageIndex);
        /** 全部页抓完，最终完整目录（去重、formatJs、index 已处理好）。 */
        void onDone(List<ReadBook.ReadChapter> allChapters);
    }

    /** 流式目录每批的章数（fix50）：2380 章的单页约 4.3ms/章，100 章一批首屏约 1.5 秒（含取页）。 */
    private static final int TOC_STREAM_BATCH = 100;

    /**
     * 流式拉目录（fix50）：和 toc() 一样的结果，但每解析完一批（200 章）就经 listener.onPage
     * 回调一次，全部抓完再 onDone。倒序源（chapterList 以 - 开头）不走流式（最终要整体反转，
     * 只在 onDone 里给完整结果）。和 toc() 共用 TOC_JOBS 去重：并发的第二个调用方等第一个的
     * 结果，只拿 onDone（onPage 赶不上）。
     */
    public static List<ReadBook.ReadChapter> tocStream(ReadSource src, ReadBook book, TocListener listener) throws Exception {
        String url = (book.tocUrl != null && book.tocUrl.length() > 0) ? book.tocUrl : book.bookUrl;
        final String jobKey = (src == null ? "" : src.url) + "\n" + (book.bookUrl == null ? "" : book.bookUrl) + "\n" + url;
        final ReadSource fsrc = src;
        final ReadBook fbook = book;
        final String furl = url;
        final TocListener flistener = listener;
        FutureTask<List<ReadBook.ReadChapter>> task = new FutureTask<List<ReadBook.ReadChapter>>(
                new Callable<List<ReadBook.ReadChapter>>() {
                    @Override
                    public List<ReadBook.ReadChapter> call() throws Exception {
                        return loadToc(fsrc, fbook, furl, flistener);
                    }
                });
        Future<List<ReadBook.ReadChapter>> existing = TOC_JOBS.putIfAbsent(jobKey, task);
        if (existing == null) {
            task.run();
            try {
                return task.get();
            } catch (ExecutionException e) {
                Throwable c = e.getCause();
                if (c instanceof Exception) throw (Exception) c;
                throw new Exception(c);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Exception(e);
            } finally {
                TOC_JOBS.remove(jobKey, task);
            }
        }
        try {
            List<ReadBook.ReadChapter> r = existing.get();
            applyTocBookState(book, r, book.totalChapterNum);
            if (listener != null) {
                try { listener.onDone(r); } catch (Throwable ignored) {}
            }
            return r;
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Exception(e);
        }
    }

    public static List<ReadBook.ReadChapter> toc(ReadSource src, ReadBook book) throws Exception {
        String url = (book.tocUrl != null && book.tocUrl.length() > 0) ? book.tocUrl : book.bookUrl;
        // A29：同 key（源 + bookUrl + tocUrl）的进行中任务合并，后到的调用方等第一个的结果。
        final String jobKey = (src == null ? "" : src.url) + "\n" + (book.bookUrl == null ? "" : book.bookUrl) + "\n" + url;
        final ReadSource fsrc = src;
        final ReadBook fbook = book;
        final String furl = url;
        FutureTask<List<ReadBook.ReadChapter>> task = new FutureTask<List<ReadBook.ReadChapter>>(
                new Callable<List<ReadBook.ReadChapter>>() {
                    @Override
                    public List<ReadBook.ReadChapter> call() throws Exception {
                        return loadToc(fsrc, fbook, furl, null);
                    }
                });
        Future<List<ReadBook.ReadChapter>> existing = TOC_JOBS.putIfAbsent(jobKey, task);
        if (existing == null) {
            task.run();
            try {
                return task.get();
            } catch (ExecutionException e) {
                Throwable c = e.getCause();
                if (c instanceof Exception) throw (Exception) c;
                throw new Exception(c);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Exception(e);
            } finally {
                TOC_JOBS.remove(jobKey, task);
            }
        }
        try {
            List<ReadBook.ReadChapter> r = existing.get();
            // 等到结果后把书状态同步回自己的 book（Legado applyChapterListBookState 的状态部分）。
            applyTocBookState(book, r, book.totalChapterNum);
            return r;
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Exception(e);
        }
    }

    /** 目录回写书状态（§4 A30，Legado BookChapterList 末尾）：总章数 / 最新章节 / 检查计数 / 检查时间。 */
    private static void applyTocBookState(ReadBook book, List<ReadBook.ReadChapter> chapters, int oldTotal) {
        if (book == null || chapters == null) return;
        if (oldTotal < chapters.size()) {
            book.lastCheckCount = chapters.size() - oldTotal;
        }
        book.lastCheckTime = System.currentTimeMillis();
        book.totalChapterNum = chapters.size();
        if (!chapters.isEmpty()) book.latestChapterTitle = chapters.get(chapters.size() - 1).name;
    }

    /** 目录下一页地址过滤（A22）：去空、去 undefined/null 假地址、排除首页自身（redirectUrl）。 */
    private static List<String> filterTocNexts(List<String> nexts, String firstUrl, String redirectUrl) {
        List<String> out = new ArrayList<String>();
        if (nexts == null) return out;
        for (int i = 0; i < nexts.size(); i++) {
            String u = nexts.get(i);
            if (u == null) continue;
            u = u.trim();
            if (u.length() == 0 || "undefined".equals(u) || "null".equals(u)) continue;
            if (u.equals(firstUrl) || u.equals(redirectUrl)) continue;
            if (!out.contains(u)) out.add(u);
        }
        return out;
    }

    private static int countChapters(Map<Integer, List<ReadBook.ReadChapter>> pages) {
        int n = 0;
        for (List<ReadBook.ReadChapter> cs : pages.values()) {
            if (cs != null) n += cs.size();
        }
        return n;
    }

    /**
     * 拉一本目录（§4 A22–A30，Legado BookChapterList.analyzeChapterList + WebBook.getChapterListAwait）：
     *  - A28：先跑 preUpdateJs（失败只记日志）；
     *  - A20：book.bookUrl==book.tocUrl 且 tocHtml 非空时直接解析缓存，不发请求；
     *  - A22：单链（nextTocUrl 返回 1 个地址）串行 while 跟到底（visited 集防环，排除 redirectUrl 自身），
     *    多链并发拉（页序号随任务带上：首页是第 1 页，队列里发现的第 k 个地址即第 k+1 页，
     *    不再靠 URL 启发式猜页码）；上限 200 页，日志里报实际页数；
     *  - A23：合并后按 url（回退 name）去重，保持首次出现顺序；A13/A24：规则 - 前缀的倒序最后反转；
     *  - A25：全部页都空时抛错；部分页失败记日志（调用方提示由 UI 批处理）；
     *  - A28：拉完后 formatJs 逐章改标题；A30：回写书状态。
     *  - fix50 流式：listener 非空且非倒序时，TocEmitter 逐批（200 章）去重/编号/formatJs 并回调
     *    onPage，全部抓完再 onDone；倒序源不流式，只在 onDone 给完整结果；listener 为 null 时
     *    和原来一样（toc() 的全量路径）。并行页不在解析线程回调，取结果后按页码顺序整页回调。
     */
    private static List<ReadBook.ReadChapter> loadToc(ReadSource src, ReadBook book, String firstUrl, TocListener listener) throws Exception {
        ReadJs.setContext(src, book, null);
        int oldTotal = book.totalChapterNum;
        runPreUpdateJs(src, book);
        ListRulePrefix lp = stripListRulePrefix(ReadSource.ruleString(src.ruleToc, "chapterList"));
        String listRule = lp.rule;
        checkSupported(listRule);
        // fix50 流式：listener 非空且非倒序时才流式（倒序源最终要整体反转，只在 onDone 给完整结果）。
        boolean streaming = listener != null && !lp.reverse;
        final TocEmitter emitter = streaming ? new TocEmitter(listener, src, book) : null;
        boolean useCache = book.bookUrl != null && book.bookUrl.length() > 0
                && book.bookUrl.equals(book.tocUrl) && book.tocHtml != null && book.tocHtml.length() > 0;
        TocPageResult first;
        String firstFinalUrl;
        if (useCache) {
            first = parseTocPage(src, book, book.tocHtml, firstUrl, listRule, 0, emitter, 1);
            firstFinalUrl = firstUrl;
        } else {
            FetchResult fr = fetchWithLoginRetry(src, firstUrl, "", 1);
            if (fr.code < 200 || fr.code >= 400) {
                throw new Exception("HTTP " + fr.code + "（源=" + srcName(src) + " URL=" + fr.finalUrl + "）");
            }
            first = parseTocPage(src, book, fr.text, fr.finalUrl, listRule, 0, emitter, 1);
            firstFinalUrl = fr.finalUrl == null || fr.finalUrl.length() == 0 ? firstUrl : fr.finalUrl;
        }
        Map<Integer, List<ReadBook.ReadChapter>> pages = new HashMap<Integer, List<ReadBook.ReadChapter>>();
        if (!streaming) pages.put(Integer.valueOf(1), first.chapters);
        int pageCount = 1;
        int failedPages = 0;
        List<String> nexts = filterTocNexts(first.nextUrls, firstUrl, firstFinalUrl);
        final ReadSource fsrc = src;
        final ReadBook fbook = book;
        final String flistRule = listRule;
        if (nexts.size() <= 1) {
            // 单链串行跟到底。
            Set<String> visited = new HashSet<String>();
            visited.add(firstUrl);
            visited.add(firstFinalUrl);
            String curBase = firstFinalUrl;
            String next = nexts.isEmpty() ? null : nexts.get(0);
            while (next != null && next.length() > 0 && pageCount < 200) {
                String abs = resolveUrl(curBase, next);
                if (abs.length() == 0 || !visited.add(abs)) break;
                FetchResult fr;
                try {
                    fr = fetchWithLoginRetry(src, abs, "", 1);
                } catch (Throwable t) {
                    SpiderLog.log("native reading toc page fail src=" + src.name + " url=" + abs + " err=" + t);
                    failedPages++;
                    break;
                }
                if (fr.code < 200 || fr.code >= 400) {
                    SpiderLog.log("native reading toc page fail src=" + src.name + " url=" + abs + " code=" + fr.code);
                    failedPages++;
                    break;
                }
                String pf = fr.finalUrl == null || fr.finalUrl.length() == 0 ? abs : fr.finalUrl;
                visited.add(pf);
                pageCount++;
                // 流式时串行页的 indexBase 用 emitter 已解析的原始章数（和旧的 countChapters(pages) 等价）。
                int idxBase = streaming ? emitter.parsedTotal : countChapters(pages);
                TocPageResult pr = parseTocPage(src, book, fr.text, pf, listRule, idxBase, emitter, pageCount);
                if (!streaming) pages.put(Integer.valueOf(pageCount), pr.chapters);
                List<String> n2 = filterTocNexts(pr.nextUrls, firstUrl, firstFinalUrl);
                next = n2.isEmpty() ? null : n2.get(0);
                curBase = pf;
            }
            if (pageCount >= 200) {
                SpiderLog.log("native reading toc page cap src=" + src.name + " book=" + book.name + " hit 200 pages");
            }
        } else {
            // 多链并发拉：队列里发现的第 k 个地址即第 k+1 页（首页是第 1 页）。
            int n = nexts.size();
            ExecutorService pool = Executors.newFixedThreadPool(Math.min(n, 8));
            try {
                List<Future<TocPageResult>> futs = new ArrayList<Future<TocPageResult>>();
                for (int k = 0; k < n; k++) {
                    final String pageUrl = resolveUrl(firstFinalUrl, nexts.get(k));
                    final int pageNo = k + 2;
                    // 卷章节合成 URL 的序号基数：多链各页并行解析，先按页号错开（每页 <100000 章才不会重名）。
                    final int idxBase = (pageNo - 1) * 100000;
                    futs.add(pool.submit(new Callable<TocPageResult>() {
                        @Override
                        public TocPageResult call() {
                            ReadJs.setContext(fsrc, fbook, null);
                            try {
                                FetchResult fr = fetchWithLoginRetry(fsrc, pageUrl, "", 1);
                                if (fr.code < 200 || fr.code >= 400) {
                                    SpiderLog.log("native reading toc page fail src=" + srcName(fsrc) + " url=" + pageUrl + " code=" + fr.code);
                                    return null;
                                }
                                String pf = fr.finalUrl == null || fr.finalUrl.length() == 0 ? pageUrl : fr.finalUrl;
                                // 并行页不在解析线程里回调（多线程会乱序），只解析；回调在主线程按页码取结果后统一做。
                                return parseTocPage(fsrc, fbook, fr.text, pf, flistRule, idxBase, null, pageNo);
                            } catch (Throwable t) {
                                SpiderLog.log("native reading toc page fail src=" + srcName(fsrc) + " url=" + pageUrl + " err=" + t);
                                return null;
                            } finally {
                                ReadJs.clearContext();
                            }
                        }
                    }));
                }
                for (int k = 0; k < futs.size(); k++) {
                    TocPageResult pr = null;
                    try {
                        pr = futs.get(k).get();
                    } catch (Throwable ignored) {
                    }
                    pageCount++;
                    if (pr == null) {
                        failedPages++;
                        if (!streaming) pages.put(Integer.valueOf(k + 2), new ArrayList<ReadBook.ReadChapter>());
                    } else {
                        if (streaming) {
                            // 并行页按页码顺序、整页回调（页内不再分批，单页通常不大）。
                            emitter.emit(pr.chapters, k + 2);
                        } else {
                            pages.put(Integer.valueOf(k + 2), pr.chapters);
                        }
                    }
                }
            } finally {
                pool.shutdown();
            }
        }
        SpiderLog.log("native reading toc pages src=" + src.name + " book=" + book.name + " pages=" + pageCount + " failedPages=" + failedPages);
        List<ReadBook.ReadChapter> all;
        if (streaming) {
            // 去重、序号、formatJs 已在 emitter 里逐批做完，这里只校验空和收尾。
            all = emitter.all;
            if (all.isEmpty()) {
                throw new Exception("目录为空（源=" + srcName(src) + " 书=" + book.name + " 共抓 " + pageCount + " 页" + (failedPages > 0 ? "，失败 " + failedPages + " 页" : "") + "）");
            }
            if (failedPages > 0) {
                SpiderLog.log("native reading toc incomplete src=" + src.name + " book=" + book.name + " chapters=" + all.size() + " failedPages=" + failedPages + "/" + pageCount);
            }
        } else {
            all = new ArrayList<ReadBook.ReadChapter>();
            for (int p = 1; p <= pageCount; p++) {
                List<ReadBook.ReadChapter> cs = pages.get(Integer.valueOf(p));
                if (cs != null) all.addAll(cs);
            }
            List<ReadBook.ReadChapter> deduped = new ArrayList<ReadBook.ReadChapter>();
            Set<String> seen = new HashSet<String>();
            for (int i = 0; i < all.size(); i++) {
                ReadBook.ReadChapter c = all.get(i);
                String key = c.url != null && c.url.length() > 0 ? c.url : c.name;
                if (seen.add(key)) deduped.add(c);
            }
            all = deduped;
            if (lp.reverse) {
                java.util.Collections.reverse(all);
            }
            if (all.isEmpty()) {
                throw new Exception("目录为空（源=" + srcName(src) + " 书=" + book.name + " 共抓 " + pageCount + " 页" + (failedPages > 0 ? "，失败 " + failedPages + " 页" : "") + "）");
            }
            if (failedPages > 0) {
                SpiderLog.log("native reading toc incomplete src=" + src.name + " book=" + book.name + " chapters=" + all.size() + " failedPages=" + failedPages + "/" + pageCount);
            }
            for (int i = 0; i < all.size(); i++) all.get(i).index = i;
            runFormatJs(src, book, all);
        }
        applyTocBookState(book, all, oldTotal);
        SpiderLog.log("native reading toc src=" + src.name + " book=" + book.name + " chapters=" + all.size());
        if (streaming && listener != null) {
            try { listener.onDone(all); } catch (Throwable ignored) {}
        }
        return all;
    }

    /** 目录下一页地址：JS 规则返回的可能是地址数组（result 是本页章节地址，src 是本页 HTML），
     *  普通规则返回单个地址；算不出就返回空列表，外面再用分页链接兜底。 */
    private static java.util.List<String> nextTocUrls(ReadSource src, String body, String pageUrl, java.util.List<String> chapterUrls, Object jsonRoot) {
        java.util.List<String> out = new ArrayList<String>();
        String nextRule = ReadSource.ruleString(src.ruleToc, "nextTocUrl");
        if (nextRule == null || nextRule.trim().length() == 0) return out;
        try {
            String t = nextRule.trim();
            if (t.startsWith("@js:")) {
                String[] arr = chapterUrls.toArray(new String[chapterUrls.size()]);
                out.addAll(ReadJs.evalToStringList(nextRule, arr, pageUrl, body));
            } else {
                String next = safeEval(body, pageUrl, nextRule, jsonRoot, null, "toc.nextTocUrl");
                if (next.length() > 0) {
                    for (String part : next.split("\n")) {
                        String p2 = part.trim();
                        if (p2.length() > 0) out.add(p2);
                    }
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("native reading toc next fail src=" + src.name + " err=" + e);
        }
        // JS 里 url 没取到时会返回 undefined/null 之类的假地址（比如 "undefined"），
        // 拼到目录地址后面就变成 .../undefined，直接 404；这种地址丢掉，
        // 外面再用页面里的分页链接兜底。
        java.util.List<String> clean = new ArrayList<String>();
        for (int i = 0; i < out.size(); i++) {
            String u = out.get(i);
            if (u == null) continue;
            u = u.trim();
            if (u.length() == 0 || "undefined".equals(u) || "null".equals(u)) continue;
            if (u.endsWith("/undefined") || u.endsWith("/null")) continue;
            clean.add(u);
        }
        if (clean.size() != out.size()) {
            SpiderLog.log("native reading toc next filtered src=" + src.name + " rule=" + (nextRule.length() > 200 ? nextRule.substring(0, 200) + "..." : nextRule) + " dropped=" + (out.size() - clean.size()));
        }
        return clean;
    }

    /** 目录分页兜底：书源规则没算出下一页时，跟页面里同目录的 index_2.html / xxx_2.html
     *  这类分页链接。只认同目录 + 分页形态的链接，章节链接不会误跟。 */
    /** 分页链接兜底（fix50）：入参改传 Document，调用方（parseTocPage）只在需要兜底时解析一次，
     *  这里不再重新 Jsoup.parse。 */
    private static java.util.List<String> paginationFallback(Document doc, String pageUrl, java.util.List<String> chapterUrls) {
        java.util.List<String> out = new ArrayList<String>();
        try {
            java.util.Set<String> chapterSet = new java.util.HashSet<String>(chapterUrls);
            String dir = pageUrl;
            int slash = dir.lastIndexOf('/');
            if (slash >= 0) dir = dir.substring(0, slash + 1);
            Elements links = doc.select("a[href]");
            for (int i = 0; i < links.size(); i++) {
                String href = links.get(i).attr("href");
                if (href == null || href.length() == 0) continue;
                String abs = resolveUrl(pageUrl, href);
                if (abs.length() == 0 || abs.equals(pageUrl) || chapterSet.contains(abs)) continue;
                if (!abs.startsWith(dir)) continue;
                String tail = abs.substring(dir.length());
                // 第 1 页的链接（index_1.html / xxx_1.html）就是当前页本身，跳过，不然同一批章节会重复加两遍
                if (tail.matches("(?i)(index|page)[_-]?1\\.html?") || tail.matches("(?i)[^/]*_1\\.html?")) continue;
                if (tail.matches("(?i)(index|page)[_-]?\\d+\\.html?") || tail.matches("(?i)[^/]*_\\d+\\.html?")) {
                    if (!out.contains(abs)) out.add(abs);
                }
            }
            if (!out.isEmpty()) SpiderLog.log("native reading toc pagination fallback pages=" + out.size());
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 正文：返回纯文本段落，<br>/<p> 换行保留；规则为空时取全文。支持 replaceRegex 和 nextContentUrl 下一页。 */
    /** 正文：返回纯文本段落，<br>/<p> 换行保留；规则为空时取全文。支持 replaceRegex 和 nextContentUrl 下一页。 */
    public static String content(ReadSource src, ReadBook.ReadChapter chapter) throws Exception {
        return content(src, chapter, null);
    }

    /**
     * 正文（§4 A5/A6/A12/A31–A34/A36，Legado WebBook.getContentAwait + BookContent.analyzeContent）：
     *  - A31：content 规则为空 → 直接返回章节 URL 本身，不发请求；
     *  - A26：卷章节（isVolume 且 url 以标题开头）→ 直接返回 tag，不抓取；
     *  - A32：visited 集（已抓过的下一页不再抓）+ 命中下一章 URL 即停；nextContentUrl 取列表，
     *    >1 个时按列表顺序逐个拉取拼接（不递归跟它们的下一页）；单链最多跟 50 页；
     *  - A5：subContent 取到后拼在正文后（是 URL 时再抓一次）；title 在正文页取章节名回写
     *    chapter.name，标题含 <img> 时拆出链接放 tag（ReadChapter 无 imgUrl 字段）；
     *  - A12：正文替换走 applyContentReplace（isOnlineTxt 由首章响应体形态判断）；
     *  - A33：正文拼完为空（且非卷章节）时抛错；A36：JSON 分支规则取空时 part=""，不回退原文；
     *  - A6：音频/视频（type 1/4）跳过 HTML 净化直接取链接；图片型（type 2）保留图片链接。
     * nextChapterUrl 由调用方从已拉到的目录里取（没有传 null）；同时绑进 JS 上下文供规则里的 JS 用。
     */
    public static String content(ReadSource src, ReadBook.ReadChapter chapter, String nextChapterUrl) throws Exception {
        String rule = ReadSource.ruleString(src.ruleContent, "content");
        checkSupported(rule);
        if (rule.length() == 0) {
            // A31：正文规则为空时直接返回章节链接本身（图片/音频类源就靠这个），不发请求。
            SpiderLog.log("native reading content empty rule src=" + srcName(src) + " chapter=" + chapter.name + " return url");
            return chapter.url == null ? "" : chapter.url;
        }
        if (chapter.isVolume && chapter.url != null && chapter.name != null && chapter.url.startsWith(chapter.name)) {
            // A26：卷章节不解析规则、不发请求，直接返回 tag。
            return chapter.tag == null ? "" : chapter.tag;
        }
        ReadJs.setContext(src, null, chapter);
        if (nextChapterUrl != null) {
            ReadJs.setContextExtra(1, "", null, nextChapterUrl); // A34：下一章地址绑进 JS 上下文
        }
        String replaceRegex = ReadSource.ruleString(src.ruleContent, "replaceRegex");
        String nextRule = ReadSource.ruleString(src.ruleContent, "nextContentUrl");
        String subRule = ReadSource.ruleString(src.ruleContent, "subContent");
        String titleRule = ReadSource.ruleString(src.ruleContent, "title");
        int type = src == null ? 0 : src.type;
        String rr = replaceRegex == null ? "" : replaceRegex;
        SpiderLog.log("native reading content rule src=" + src.name + " chapter=" + chapter.name + " rule=" + rule + " nextContentUrl=" + (nextRule.length() > 200 ? nextRule.substring(0, 200) + "..." : nextRule) + " replaceRegex=" + (rr.length() > 200 ? rr.substring(0, 200) + "..." : rr));
        String absNextChapter = "";
        if (nextChapterUrl != null && nextChapterUrl.length() > 0) {
            absNextChapter = resolveUrl(chapter.url, nextChapterUrl);
        }
        List<String> parts = new ArrayList<String>();
        Set<String> visited = new HashSet<String>();
        String firstBody = null;
        String firstFinalUrl = chapter.url;
        boolean isOnlineTxt = false;
        String curUrl = chapter.url;
        int pages = 0;
        while (curUrl != null && curUrl.length() > 0 && pages < 50) {
            if (!visited.add(curUrl)) break; // A32：已抓过的下一页不再抓
            String body;
            String finalUrl;
            try {
                FetchResult fr = fetchWithLoginRetry(src, curUrl, "", 1);
                if (fr.code < 200 || fr.code >= 400) {
                    throw new Exception("HTTP " + fr.code + "（源=" + srcName(src) + " URL=" + fr.finalUrl + "）");
                }
                body = fr.text;
                finalUrl = fr.finalUrl == null || fr.finalUrl.length() == 0 ? curUrl : fr.finalUrl;
            } catch (Throwable t) {
                // 某一页抓失败（超时、500 等）：已拉到的页保留，只结束分页；
                // 第一页就失败才抛错，让阅读页显示失败而不是空白。
                SpiderLog.log("native reading content page fail src=" + src.name + " chapter=" + chapter.name + " url=" + curUrl + " err=" + t);
                if (parts.isEmpty()) {
                    if (t instanceof Exception) throw (Exception) t;
                    throw new Exception(t);
                }
                break;
            }
            visited.add(finalUrl);
            if (firstBody == null) {
                firstBody = body;
                firstFinalUrl = finalUrl;
                isOnlineTxt = isOnlineTxtBody(body);
            }
            ContentPage cp = parseContentPage(src, chapter, body, finalUrl, rule, nextRule, type);
            if (cp.part.length() > 0) parts.add(cp.part);
            pages++;
            List<String> nexts = cp.nextUrls;
            if (nexts.isEmpty()) {
                String fb = contentPaginationFallback(body, curUrl);
                if (fb.length() > 0) nexts.add(fb);
            }
            if (nexts.size() > 1) {
                // A32：多个下一页按列表顺序逐个拉取拼接（Legado 是并发，这里顺序拉取；不递归跟它们的下一页）。
                for (int i = 0; i < nexts.size(); i++) {
                    String abs = resolveUrl(finalUrl, nexts.get(i));
                    if (abs.length() == 0 || visited.contains(abs)) continue;
                    if (absNextChapter.length() > 0 && abs.equals(absNextChapter)) continue; // 别跨进下一章
                    visited.add(abs);
                    try {
                        FetchResult fr2 = fetchWithLoginRetry(src, abs, "", 1);
                        if (fr2.code < 200 || fr2.code >= 400) {
                            SpiderLog.log("native reading content page fail src=" + src.name + " chapter=" + chapter.name + " url=" + abs + " code=" + fr2.code);
                            continue;
                        }
                        visited.add(fr2.finalUrl == null || fr2.finalUrl.length() == 0 ? abs : fr2.finalUrl);
                        ContentPage cp2 = parseContentPage(src, chapter, fr2.text, fr2.finalUrl, rule, nextRule, type);
                        if (cp2.part.length() > 0) parts.add(cp2.part);
                    } catch (Throwable t) {
                        SpiderLog.log("native reading content page fail src=" + src.name + " chapter=" + chapter.name + " url=" + abs + " err=" + t);
                    }
                }
                break;
            }
            String next = nexts.isEmpty() ? "" : nexts.get(0);
            if (next.length() == 0) break;
            String absNext = resolveUrl(finalUrl, next);
            if (absNextChapter.length() > 0 && absNext.equals(absNextChapter)) break; // 命中下一章 URL 即停
            if (visited.contains(absNext)) break;
            curUrl = absNext;
            SpiderLog.log("native reading content page src=" + src.name + " chapter=" + chapter.name + " rule=" + rule + " nextUrl=" + absNext);
        }
        String joined = joinStrings(parts, "\n");
        // A5：subContent 取到后拼在正文后（第一页 body 上求值；是 URL 时再抓一次；失败只记日志）。
        if (subRule.length() > 0 && firstBody != null) {
            try {
                Object jr = null;
                if (isJson(firstBody)) {
                    try { jr = parseJson(firstBody); } catch (Throwable ignored) {}
                }
                String raw = safeEval(firstBody, firstFinalUrl, subRule, jr, null, "content.subContent");
                if (raw != null) raw = raw.trim();
                if (raw != null && raw.length() > 0) {
                    String sub = raw;
                    if (!isOnlineTxt && startsWithIgnoreCase(raw, "http")) {
                        try {
                            FetchResult sfr = fetchWithLoginRetry(src, raw, "", 1);
                            if (sfr.code >= 200 && sfr.code < 400) sub = sfr.text;
                            else sub = "";
                        } catch (Throwable t) {
                            SpiderLog.log("native reading content subContent fetch fail src=" + src.name + " chapter=" + chapter.name + " err=" + t);
                            sub = "";
                        }
                    }
                    if (sub != null && sub.length() > 0) {
                        if (joined.length() > 0) joined += "\n";
                        joined += sub;
                    }
                }
            } catch (Throwable t) {
                SpiderLog.log("native reading content subContent fail src=" + src.name + " chapter=" + chapter.name + " err=" + t);
            }
        }
        String result = ReadRule.applyContentReplace(joined, replaceRegex, isOnlineTxt);
        // A5：title 在正文页取章节名回写（第一页 body 上求值；标题含 <img> 时拆出链接放 tag）。
        if (titleRule.length() > 0 && firstBody != null) {
            try {
                Object jr = null;
                if (isJson(firstBody)) {
                    try { jr = parseJson(firstBody); } catch (Throwable ignored) {}
                }
                String title = safeEval(firstBody, firstFinalUrl, titleRule, jr, null, "content.title");
                if (title != null) title = title.trim();
                if (title != null && title.length() > 0) {
                    Matcher im = IMG_IN_TITLE.matcher(title);
                    if (im.find()) {
                        String g1 = im.group(1);
                        String g2 = im.group(2);
                        if (g1 != null && g1.trim().length() > 0) title = g1.trim();
                        else title = chapter.name;
                        if (g2 != null && g2.length() > 0) chapter.tag = g2;
                    }
                    chapter.name = title;
                }
            } catch (Throwable t) {
                SpiderLog.log("native reading content title fail src=" + src.name + " chapter=" + chapter.name + " err=" + t);
            }
        }
        if (result == null || result.trim().length() == 0) {
            // A33：非卷章节且正文为空时抛错（卷章节前面已直接返回，不会走到这里）。
            throw new Exception("内容为空（源=" + srcName(src) + " 章节=" + chapter.name + "）");
        }
        SpiderLog.log("native reading content src=" + src.name + " chapter=" + chapter.name + " chars=" + result.length());
        return result;
    }
}