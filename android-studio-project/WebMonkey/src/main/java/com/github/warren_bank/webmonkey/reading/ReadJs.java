package com.github.warren_bank.webmonkey.reading;

import org.json.JSONObject;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.net.URLEncoder;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ReadJs：Legado @js: 规则的纯 Java 移植（第二阶段）。
 *
 * 用 Legado 原版同款引擎 Rhino（org.mozilla:rhino:1.7.14，纯 Java，
 * 无 native、无 Kotlin、无 AndroidX），不用 QuickJS：QuickJS 的
 * wrapper 在本项目里只被 catvod 的 jar 内部用，Java 侧没有公开的
 * 桥接 API 可查，而 Legado 的 JS 代码本来就是按 Rhino 的 Java 互调
 * 写的（java.ajax、java.connect、source.get/put……），用 Rhino
 * 才能原样跑。
 *
 * 对应 refgd/legado 的 JsExtensions / AnalyzeRule.evalJS / AnalyzeUrl.evalJS：
 * JS 里能用的变量和 Legado 一致：
 *   java     - 桥接对象：ajax、connect、get、post、base64、hex、md5、
 *              urlEncode、encodeURI、timeFormat、put/get（变量）
 *   source   - 当前书源：bookSourceUrl/Name/Group、get/put（书源变量）、
 *              getLoginHeader
 *   book     - 当前书：name/author/bookUrl/intro/coverUrl、get/put（书变量）
 *   chapter  - 当前章节：title/url、get/put
 *   result   - 当前规则的输入（上一级取到的文本/节点字符串）
 *   baseUrl  - 当前页地址
 *   title    - 当前章节名，src - 正文内容（正文规则时）
 *
 * 明确不支持：webJs / webView（要 WebView 跑页面 JS，本模块没有 WebView
 * 登录流程）、openVideoPlayer / startBrowser（那是阅读 App 的 UI 动作，
 * 不是解析）、文件读写（getFile/readFile 等，书源 JS 极少用，且涉及
 * 沙箱路径，遇到会抛错，不静默）。
 *
 * 超时：Rhino 指令计数器，15 秒没跑完就中断，避免死循环卡住搜索线程。
 * 线程：每次 eval 都 Context.enter/exit，调用方已在后台线程（搜索/
 * 详情/目录/正文都是后台跑的），不要在主线程调。
 */
public class ReadJs {
    /** 当前解析上下文，ReadEngine 在搜索/详情/目录/正文开始时设置。 */
    public static class JsContext {
        public ReadSource src;
        public ReadBook book;
        public ReadBook.ReadChapter chapter;
        public JsContext(ReadSource s, ReadBook b, ReadBook.ReadChapter c) {
            src = s; book = b; chapter = c;
        }
    }

    private static final ThreadLocal<JsContext> CURRENT = new ThreadLocal<JsContext>();
    /** 书源级变量（@put:/@get: 和 source.put/get 共用），按书源地址分。 */
    private static final Map<String, Map<String, String>> SOURCE_VARS = new ConcurrentHashMap<String, Map<String, String>>();
    /** 书级变量（book.put/get）。 */
    private static final Map<String, Map<String, String>> BOOK_VARS = new ConcurrentHashMap<String, Map<String, String>>();

    public static void setContext(ReadSource src, ReadBook book, ReadBook.ReadChapter chapter) {
        CURRENT.set(new JsContext(src, book, chapter));
    }

    public static void clearContext() {
        CURRENT.remove();
    }

    public static JsContext context() {
        return CURRENT.get();
    }

    public static Map<String, String> sourceVars(String key) {
        Map<String, String> m = SOURCE_VARS.get(key);
        if (m == null) {
            m = new ConcurrentHashMap<String, String>();
            SOURCE_VARS.put(key, m);
        }
        return m;
    }

    public static void putSourceVar(String srcKey, String key, String value) {
        if (key == null) return;
        sourceVars(srcKey == null ? "" : srcKey).put(key, value == null ? "" : value);
    }

    public static String getSourceVar(String srcKey, String key) {
        if (key == null) return "";
        Map<String, String> m = SOURCE_VARS.get(srcKey == null ? "" : srcKey);
        if (m == null) return "";
        String v = m.get(key);
        return v == null ? "" : v;
    }

    // ---------------------------------------------------------------------------------------------
    // 桥接对象（JS 里通过 java. / source. / book. / chapter. 调用）
    // ---------------------------------------------------------------------------------------------

    /** java.ajax / java.connect 的返回值，JS 里取 .body / .url / .code。 */
    public static class JsResponse {
        public String body = "";
        public String url = "";
        public int code = 0;
        public String getBody() { return body; }
        public String getUrl() { return url; }
        public int getCode() { return code; }
        public String body() { return body; }
    }

    public static class JsJava {
        private JsContext ctx;
        public JsJava(JsContext c) { ctx = c; }

        private ReadSource src() {
            return ctx == null ? null : ctx.src;
        }

        public String ajax(String url) throws Exception {
            ReadSource s = src();
            if (s == null) throw new Exception("java.ajax：没有当前书源");
            return ReadEngine.fetch(s, url, "", 1);
        }

        public String ajax(Object url) throws Exception {
            return ajax(String.valueOf(url));
        }

        public JsResponse connect(String url) throws Exception {
            ReadSource s = src();
            if (s == null) throw new Exception("java.connect：没有当前书源");
            String body = ReadEngine.fetch(s, url, "", 1);
            JsResponse r = new JsResponse();
            r.body = body;
            r.url = url;
            r.code = 200;
            return r;
        }

        public JsResponse connect(String url, String headerJson) throws Exception {
            // headerJson 目前只解析后忽略（ReadEngine.fetch 已用书源 header），
            // 不抛错：很多书源只是顺手传个 header，不影响正文。
            return connect(url);
        }

        public JsResponse get(String url, Object headers) throws Exception {
            // Legado 的 java.get(url, headersMap) 是 HTTP GET，headers 目前忽略
            //（ReadEngine.fetch 已用书源 header）；1 个参数的 get(key) 是取变量，见下面。
            return connect(url);
        }

        public JsResponse post(String url, String body) throws Exception {
            ReadSource s = src();
            if (s == null) throw new Exception("java.post：没有当前书源");
            String spec = url + ",{\"method\":\"POST\",\"body\":" + JSONObject.quote(body) + "}";
            String resp = ReadEngine.fetch(s, spec, "", 1);
            JsResponse r = new JsResponse();
            r.body = resp;
            r.url = url;
            r.code = 200;
            return r;
        }

        public void put(String key, String value) {
            ReadSource s = src();
            putSourceVar(s == null ? "" : s.url, key, value);
        }

        public String get(String key) {
            ReadSource s = src();
            return getSourceVar(s == null ? "" : s.url, key);
        }

        public String base64Encode(String s) {
            if (s == null) return "";
            try {
                return android.util.Base64.encodeToString(s.getBytes("UTF-8"), android.util.Base64.NO_WRAP);
            } catch (Throwable t) { return ""; }
        }

        public String base64Decode(String s) {
            if (s == null) return "";
            try {
                return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), "UTF-8");
            } catch (Throwable t) { return ""; }
        }

        public String hexEncode(String s) {
            if (s == null) return "";
            try {
                byte[] b = s.getBytes("UTF-8");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xff));
                return sb.toString();
            } catch (Throwable t) { return ""; }
        }

        public String hexDecode(String hex) {
            if (hex == null) return "";
            try {
                int len = hex.length() / 2;
                byte[] b = new byte[len];
                for (int i = 0; i < len; i++) b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                return new String(b, "UTF-8");
            } catch (Throwable t) { return ""; }
        }

        public String md5Encode(String s) {
            return md5(s, false);
        }

        public String md5Encode16(String s) {
            return md5(s, true);
        }

        private String md5(String s, boolean half) {
            if (s == null) return "";
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                byte[] b = md.digest(s.getBytes("UTF-8"));
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xff));
                String full = sb.toString();
                return half ? full.substring(8, 24) : full;
            } catch (Throwable t) { return ""; }
        }

        public String urlEncode(String s) {
            if (s == null) return "";
            try { return URLEncoder.encode(s, "UTF-8"); } catch (Throwable t) { return s; }
        }

        public String encodeURI(String s) {
            return urlEncode(s);
        }

        public String timeFormat(long time) {
            try {
                return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(time));
            } catch (Throwable t) { return ""; }
        }

        public String timeFormatUTC(long time, String format, int sh) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(format, Locale.getDefault());
                f.setTimeZone(java.util.TimeZone.getTimeZone("GMT+" + sh));
                return f.format(new Date(time));
            } catch (Throwable t) { return ""; }
        }
    }

    public static class JsCookie {
        // Legado JS 里的 cookie 对象：这里只做最小实现，让
        // {{cookie.removeCookie(source.getKey())}} 这类 URL 里的 JS 段能跑完
        // （返回空），不至于整个请求失败。真实 Cookie 存取暂不支持。
        public String getCookie(String url) { return ""; }
        public void setCookie(String url, String cookie) { }
        public void removeCookie(String url) { }
        public void clearCookie() { }
    }

    public static class JsSource {
        private ReadSource src;
        public JsSource(ReadSource s) { src = s; }
        public String getKey() { return src == null ? "" : src.url; }
        public String getBookSourceUrl() { return src == null ? "" : src.url; }
        public String getBookSourceName() { return src == null ? "" : src.name; }
        public String getBookSourceGroup() { return src == null ? "" : src.group; }
        public String getLoginUrl() { return src == null ? "" : src.loginUrl; }
        public String get(String key) {
            return getSourceVar(src == null ? "" : src.url, key);
        }
        public void put(String key, String value) {
            putSourceVar(src == null ? "" : src.url, key, value);
        }
        public String getLoginHeader() {
            // 登录态目前存在书源变量里（login 后 JS 自己 put 进去的），
            // 没有就返回书源 header 字段。
            String v = get("loginHeader");
            if (v.length() > 0) return v;
            return src == null ? "" : src.header;
        }
    }

    public static class JsBook {
        private ReadBook book;
        public JsBook(ReadBook b) { book = b; }
        public String getName() { return book == null ? "" : book.name; }
        public String getAuthor() { return book == null ? "" : book.author; }
        public String getBookUrl() { return book == null ? "" : book.bookUrl; }
        public String getIntro() { return book == null ? "" : book.intro; }
        public String getCoverUrl() { return book == null ? "" : book.coverUrl; }
        public String get(String key) {
            if (book == null || key == null) return "";
            Map<String, String> m = BOOK_VARS.get(book.bookUrl);
            if (m == null) return "";
            String v = m.get(key);
            return v == null ? "" : v;
        }
        public void put(String key, String value) {
            if (book == null || key == null) return;
            Map<String, String> m = BOOK_VARS.get(book.bookUrl);
            if (m == null) {
                m = new ConcurrentHashMap<String, String>();
                BOOK_VARS.put(book.bookUrl, m);
            }
            m.put(key, value == null ? "" : value);
        }
    }

    public static class JsChapter {
        private ReadBook.ReadChapter chapter;
        public JsChapter(ReadBook.ReadChapter c) { chapter = c; }
        public String getTitle() { return chapter == null ? "" : chapter.name; }
        public String getUrl() { return chapter == null ? "" : chapter.url; }
        public String get(String key) { return ""; }
        public void put(String key, String value) { }
    }

    // ---------------------------------------------------------------------------------------------
    // 执行
    // ---------------------------------------------------------------------------------------------

    private static class TimeoutFactory extends ContextFactory {
        private long deadlineMs;
        public TimeoutFactory(long deadlineMs) { this.deadlineMs = deadlineMs; }
        protected boolean hasFeature(Context cx, int featureIndex) {
            return super.hasFeature(cx, featureIndex);
        }
        protected void observeInstructionCount(Context cx, int instructionCount) {
            if (System.currentTimeMillis() > deadlineMs) {
                throw new RuntimeException("JS 执行超时（15 秒）");
            }
        }
    }

    /** 执行一段 JS，返回 Rhino 原始结果（String/Number/NativeArray/NativeObject 等）。
     *  src 是当前页面的 HTML（Legado 里 JS 的 src 变量就是正在解析的页面内容），
     *  不传它的话书源里用 src.match(...) 的 JS 会直接报 src is not defined。 */
    public static Object eval(String js, Object result, String baseUrl) throws Exception {
        return eval(js, result, baseUrl, "");
    }

    public static Object eval(String js, Object result, String baseUrl, String srcHtml) throws Exception {
        if (js == null) return "";
        String code = js.trim();
        if (code.startsWith("@js:")) code = code.substring(4).trim();
        if (code.length() == 0) return "";
        com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading js start js=" + (code.length() > 200 ? code.substring(0, 200) + "..." : code));
        JsContext ctx = context();
        ReadSource src = ctx == null ? null : ctx.src;
        long deadline = System.currentTimeMillis() + 15000;
        ContextFactory factory = new TimeoutFactory(deadline);
        Context cx = factory.enterContext();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(10000);
            Scriptable scope = cx.initStandardObjects();
            ScriptableObject.putProperty(scope, "java", Context.javaToJS(new JsJava(ctx), scope));
            ScriptableObject.putProperty(scope, "source", Context.javaToJS(new JsSource(src), scope));
            ScriptableObject.putProperty(scope, "cookie", Context.javaToJS(new JsCookie(), scope));
            ScriptableObject.putProperty(scope, "book", Context.javaToJS(new JsBook(ctx == null ? null : ctx.book), scope));
            ScriptableObject.putProperty(scope, "chapter", Context.javaToJS(new JsChapter(ctx == null ? null : ctx.chapter), scope));
            ScriptableObject.putProperty(scope, "result", Context.javaToJS(result == null ? "" : result, scope));
            ScriptableObject.putProperty(scope, "baseUrl", Context.javaToJS(baseUrl == null ? "" : baseUrl, scope));
            ScriptableObject.putProperty(scope, "src", Context.javaToJS(srcHtml == null ? "" : srcHtml, scope));
            ScriptableObject.putProperty(scope, "title", Context.javaToJS(ctx == null || ctx.chapter == null ? "" : ctx.chapter.name, scope));
            Object out = cx.evaluateString(scope, code, "bookSourceJs", 1, null);
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading js ok result=" + toJavaString(out).length() + " chars");
            return out;
        } catch (Exception e) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading js fail err=" + e + " js=" + (code.length() > 200 ? code.substring(0, 200) + "..." : code));
            throw e;
        } finally {
            Context.exit();
        }
    }

    public static String evalJsonString(String js, Object result, String baseUrl) throws Exception {
        return evalJsonString(js, result, baseUrl, "");
    }

    public static String evalJsonString(String js, Object result, String baseUrl, String srcHtml) throws Exception {
        if (js == null) return "";
        String code = js.trim();
        if (code.startsWith("@js:")) code = code.substring(4).trim();
        if (code.length() == 0) return "";
        JsContext ctx = context();
        ReadSource src = ctx == null ? null : ctx.src;
        long deadline = System.currentTimeMillis() + 15000;
        ContextFactory factory = new TimeoutFactory(deadline);
        Context cx = factory.enterContext();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(10000);
            Scriptable scope = cx.initStandardObjects();
            ScriptableObject.putProperty(scope, "java", Context.javaToJS(new JsJava(ctx), scope));
            ScriptableObject.putProperty(scope, "source", Context.javaToJS(new JsSource(src), scope));
            ScriptableObject.putProperty(scope, "cookie", Context.javaToJS(new JsCookie(), scope));
            ScriptableObject.putProperty(scope, "book", Context.javaToJS(new JsBook(ctx == null ? null : ctx.book), scope));
            ScriptableObject.putProperty(scope, "chapter", Context.javaToJS(new JsChapter(ctx == null ? null : ctx.chapter), scope));
            ScriptableObject.putProperty(scope, "result", Context.javaToJS(result == null ? "" : result, scope));
            ScriptableObject.putProperty(scope, "baseUrl", Context.javaToJS(baseUrl == null ? "" : baseUrl, scope));
            ScriptableObject.putProperty(scope, "src", Context.javaToJS(srcHtml == null ? "" : srcHtml, scope));
            Object out = cx.evaluateString(scope, code, "bookSourceJs", 1, null);
            ScriptableObject.putProperty(scope, "__r", out);
            Object json = cx.evaluateString(scope, "JSON.stringify(__r)", "bookSourceJs", 1, null);
            String s = toJavaString(json);
            return s == null ? "" : s;
        } finally {
            Context.exit();
        }
    }

    public static String evalToString(String js, Object result, String baseUrl) throws Exception {
        return evalToString(js, result, baseUrl, "");
    }

    public static String evalToString(String js, Object result, String baseUrl, String srcHtml) throws Exception {
        Object out = eval(js, result, baseUrl, srcHtml);
        return toJavaString(out);
    }

    public static List<String> evalToStringList(String js, Object result, String baseUrl) throws Exception {
        return evalToStringList(js, result, baseUrl, "");
    }

    public static List<String> evalToStringList(String js, Object result, String baseUrl, String srcHtml) throws Exception {
        Object out = eval(js, result, baseUrl, srcHtml);
        // JS 返回的数组里混进 undefined/null 元素（比如 nextTocUrl 的 JS 里 url 没取到），
        // 转成字符串会变成 "undefined"，后面当成地址去抓就 404；这里直接丢掉。
        List<String> list = new ArrayList<String>();
        if (out instanceof NativeArray) {
            NativeArray a = (NativeArray) out;
            for (int i = 0; i < (int) a.getLength(); i++) {
                Object v = a.get(i, a);
                String s = toJavaString(v);
                if (s.length() > 0 && !"undefined".equals(s) && !"null".equals(s)) list.add(s);
            }
        } else {
            String s = toJavaString(out);
            if (s.length() > 0 && !"undefined".equals(s) && !"null".equals(s)) list.add(s);
        }
        return list;
    }

    public static String toJavaString(Object out) {
        if (out == null) return "";
        if (out instanceof String) return (String) out;
        if (out instanceof Number || out instanceof Boolean) return String.valueOf(out);
        if (out instanceof NativeArray) {
            NativeArray a = (NativeArray) out;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < (int) a.getLength(); i++) {
                if (i > 0) sb.append("\n");
                sb.append(toJavaString(a.get(i, a)));
            }
            return sb.toString();
        }
        if (out instanceof NativeObject) {
            // JS 对象：优先取 toString，拿不到就拼 JSON 式文本
            try {
                Object s = ((NativeObject) out).get("toString", (NativeObject) out);
                if (s != null) return String.valueOf(s);
            } catch (Throwable ignored) {
            }
            return String.valueOf(out);
        }
        if (out instanceof JsResponse) return ((JsResponse) out).body;
        String s = Context.toString(out);
        if ("undefined".equals(s) || "null".equals(s)) return "";
        return s;
    }

    /** URL 模板里的 <js>...</js>：算出来拼回 URL。对应 AnalyzeUrl.analyzeJs。 */
    public static String evalUrlJs(String urlTemplate, String baseUrl) throws Exception {
        if (urlTemplate == null || !urlTemplate.contains("<js>")) return urlTemplate;
        String out = urlTemplate;
        int start = out.indexOf("<js>");
        while (start >= 0) {
            int end = out.indexOf("</js>", start);
            if (end < 0) break;
            String js = out.substring(start + 4, end);
            String v = evalToString(js, "", baseUrl);
            out = out.substring(0, start) + v + out.substring(end + 5);
            start = out.indexOf("<js>");
        }
        return out;
    }
}
