package com.github.warren_bank.webmonkey.reading;

import org.json.JSONObject;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeJSON;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ReadJs：Legado @js: 规则的纯 Java 移植（第二阶段）。
 *
 * 用 Legado 原版同款引擎 Rhino（org.mozilla:rhino:1.7.13，纯 Java，
 * 无 native、无 Kotlin、无 AndroidX），不用 QuickJS：QuickJS 的
 * wrapper 在本项目里只被 catvod 的 jar 内部用，Java 侧没有公开的
 * 桥接 API 可查，而 Legado 的 JS 代码本来就是按 Rhino 的 Java 互调
 * 写的（java.ajax、java.connect、source.get/put……），用 Rhino
 * 才能原样跑。
 *
 * 对应 refgd/legado 的 JsExtensions / JsEncodeUtils / RegexJsExtensions /
 * AnalyzeRule.evalJS / AnalyzeUrl.evalJS / SharedJsScope / RhinoScriptEngine：
 * JS 里能用的变量和 Legado 一致：
 *   java     - 桥接对象：ajax、connect、get、post、head、加解密、base64、hex、
 *              md5、digest、HMac、urlEncode、encodeURI、timeFormat、put/get、
 *              log、toast、t2s/s2t、toURL、toNumChapter、htmlFormat、getCookie
 *   source   - 当前书源：同 java 的全部方法（BaseSource extends JsExtensions），
 *              另有 login/putLoginHeader/getVariable/putConcurrent 等
 *   book     - 当前书：name/author/bookUrl/intro/coverUrl、get/put（书变量）
 *   chapter  - 当前章节：title/url、get/put（章节变量）
 *   cookie   - 真实 Cookie（ReadCookieStore）：getCookie/getKey/setCookie/
 *              replaceCookie/removeCookie/clear/cookieToMap/mapToCookie
 *   cache    - 内存缓存：put/get/delete/getInt/getLong/getDouble/getFloat/
 *              getByteArray/putFile/getFile（内存级，不落盘）
 *   result   - 当前规则的输入（上一级取到的文本/节点字符串）
 *   baseUrl  - 当前页地址
 *   title    - 当前章节名，src - 正文内容（正文规则时）
 *   page/key/infoMap/nextChapterUrl - URL 的 JS 段 / 发现分类 / 正文下一页
 *              用的绑定，由 JsContext 传入（引擎批次传值，缺省 page=1）
 *
 * fix48 第二批（JS 接口 A 类）要点：
 * - 失败语义定为 Legado 的 (a) 方案：ajax 失败返回 "" 且不抛错，
 *   connect 失败返回 code 为 0 的 JsResponse（body 为 ""）。
 * - 超时：Rhino 指令计数器 + 30 秒墙钟（Legado 无墙钟超时，靠协程取消；
 *   咱们无协程，保留墙钟但从 15 秒放宽到 30 秒）。
 * - 递归上限 10（java.ajax 触发嵌套 evalJS 时计数，与 Legado RhinoContext
 *   的 checkRecursive 一致）。
 * - ClassShutter 照 Legado RhinoClassShutter 的名单封禁危险类。
 * - jsLib：按书源 key 缓存共享 scope（执行一次，结果作原型），每次 eval
 *   以它为原型创建子 scope；内联 JS 字符串形式；{名: URL} 的 JSON 形式
 *   本批已补（下载 + 磁盘缓存，见下）。
 *
 * fix49 第二批（JS 后续项 C）要点：
 * - connect/ajax/get/head/post 改调 ReadEngine.fetchWithMeta，code/finalUrl/
 *   headers 用真实值；失败语义仍是 (a) 方案（ajax 失败返 ""，connect 失败
 *   code 0；fetchWithMeta 在 HTTP >=400 时不抛错、只在 IO 异常时抛错，
 *   所以 ajax 要按 code 判断、connect 按 catch 判断）。
 * - timeout 重载真正透传给 fetch/fetchWithMeta（毫秒，不换算；Legado 的
 *   Jsoup 默认 30000ms，咱们的 fetch 默认读超时 60s，timeout<=0 时用默认）。
 * - result.body：Rhino 1.7.13 里同名方法会遮住属性，属性式 result.body
 *   拿到的是方法对象（typeof 是 function），只能做 == 比较/转字符串，
 *   .indexOf(...) 会抛错；实测 private 字段 + getBody() 也一样被遮住，
 *   所以两种字段形态都救不了属性式。方法式 result.body() 才是可用写法
 *   （Legado 默认源只用方法式，用户 21 个源两种写法都没用）。保持方法式，
 *   不做 Scriptable 包装（包装会反过来弄坏方法式）。
 * - source.put/get 落盘：SharedPreferences "reading"（与 ReadStore 同一个
 *   文件；ReadStore 没有通用键值 API，所以直接读写该文件），键
 *   v_<sourceKey>_<key>（Legado CacheManager 同款）；首次访问时懒加载，
 *   写操作后立即保存。BOOK_VARS/CHAPTER_VARS 仍内存级（随书持久化是
 *   另一套机制，后续项）。
 * - jsLib {名: URL}：值为绝对 URL 时下载 JS 文本（ReadEngine.fetch，
 *   超时 15 秒），磁盘缓存 getFilesDir()/reading/jslib/ 下以 md5(url)
 *   命名，内存仍是 16 条 LRU；下载失败跳过该条并记日志，不让整条规则失败。
 * - cache.putFile/getFile 落盘：getFilesDir()/reading/jscache/ 下以
 *   md5(key) 命名（key 先去掉 / 与 .. 防穿越）；getFile 找不到返回 null。
 * - createAsymmetricCrypto/createSign：纯 java.security 实现（RSA /
 *   SHA256withRSA 为主，其他算法按 transformation/algorithm 原样传给
 *   KeyFactory/Cipher/Signature，失败时抛错说明不支持）。
 * - source.getLoginInfo/putLoginInfo：androidId 前 16 字节作 AES key
 *   （ECB/PKCS5Padding，与 Legado SymmetricCryptoAndroid("AES", key)
 *   一致，无 IV；androidId 不足 16 字节补零），存 SharedPreferences
 *   "reading_login_info"，按源 key 分；没设 Context 时返回 null/false。
 * - refreshExplore()：咱们没有发现缓存（exploreCategories 每次现算），
 *   no-op 返回 true 并记日志。
 * - 编译缓存：16 条 LRU，Script 对象跨 Context 复用。
 * - Rhino 是 1.7.13，没有 1.7.14 的 FEATURE_ENABLE_JAVA_MAP_ACCESS；
 *   实测 1.7.13 的 NativeJavaObject 本来就能用 map.key 访问 Java Map，
 *   所以 infoMap / searchParams 直接绑 Java Map 即可，无需该 flag。
 *
 * 明确不支持：webJs / webView（要 WebView 跑页面 JS，本模块没有 WebView
 * 登录流程）、openVideoPlayer / startBrowser（那是阅读 App 的 UI 动作，
 * 不是解析）、文件读写（getFile/readFile 等，书源 JS 极少用，且涉及
 * 沙箱路径，遇到会抛错，不静默）。
 *
 * 线程：每次 eval 都 Context.enter/exit（嵌套 eval 复用外层 Context，
 * 只在最外层 exit），调用方已在后台线程（搜索/详情/目录/正文都是后台
 * 跑的），不要在主线程调。
 */
public class ReadJs {
    /** 当前解析上下文，ReadEngine 在搜索/详情/目录/正文开始时设置。 */
    public static class JsContext {
        public ReadSource src;
        public ReadBook book;
        public ReadBook.ReadChapter chapter;
        /** URL 的 JS 段用的页码（{{page}} / page 绑定），缺省 1。 */
        public int page = 1;
        /** URL 的 JS 段用的关键词（key 绑定），缺省 ""。 */
        public String key = "";
        /** 发现页的分类信息（infoMap 绑定），缺省空 Map。 */
        public Map<String, String> infoMap;
        /** 正文下一页地址（nextChapterUrl 绑定），缺省 ""。 */
        public String nextChapterUrl = "";
        /** replaceRegex 的 @js: 替换专用：java 绑轻量 RegexJsBridge。 */
        boolean regexJs = false;
        public JsContext(ReadSource s, ReadBook b, ReadBook.ReadChapter c) {
            src = s; book = b; chapter = c;
        }
        public JsContext(ReadSource s, ReadBook b, ReadBook.ReadChapter c, int page, String key) {
            src = s; book = b; chapter = c;
            this.page = page;
            this.key = key == null ? "" : key;
        }
    }

    private static final ThreadLocal<JsContext> CURRENT = new ThreadLocal<JsContext>();
    /** 书源级变量（@put:/@get: 和 source.put/get 共用），按书源地址分。 */
    private static final Map<String, Map<String, String>> SOURCE_VARS = new ConcurrentHashMap<String, Map<String, String>>();
    /** 已从磁盘懒加载过的书源 key（source.put/get 的持久化用，键 v_<sourceKey>_<key>）。 */
    private static final java.util.Set<String> SOURCE_VARS_LOADED =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    /** 与 ReadStore 共用的 SharedPreferences 文件名（ReadStore 没有通用键值
     *  API，所以直接读写该文件；不要改 ReadStore.java）。 */
    private static final String PREFS_READING = "reading";
    /** 登录信息（getLoginInfo/putLoginInfo）的 SharedPreferences 文件名。 */
    private static final String PREFS_LOGIN_INFO = "reading_login_info";
    /** 没设 ApplicationContext 时只记一次“持久化不可用”日志，避免刷屏。 */
    private static boolean NO_CTX_LOGGED = false;
    /** 书级变量（book.put/get）。 */
    private static final Map<String, Map<String, String>> BOOK_VARS = new ConcurrentHashMap<String, Map<String, String>>();
    /** 章节级变量（chapter.put/get），按章节地址分。 */
    private static final Map<String, Map<String, String>> CHAPTER_VARS = new ConcurrentHashMap<String, Map<String, String>>();
    /** 登录头（source.putLoginHeader），按书源 key 分，内存级，持久化后补。 */
    private static final Map<String, String> LOGIN_HEADERS = new ConcurrentHashMap<String, String>();
    /** 书源整段自定义变量（source.getVariable/putVariable），按书源 key 分。 */
    private static final Map<String, String> SOURCE_VAR_STR = new ConcurrentHashMap<String, String>();
    /** 并发率（source.putConcurrent），只存起来，不做限流。 */
    private static final Map<String, String> CONCURRENT_VARS = new ConcurrentHashMap<String, String>();
    /** Toast 用 ApplicationContext（可选，不设则 toast 只写日志）。 */
    private static android.content.Context APP_CTX;

    /** eval 嵌套深度（java.ajax → fetch → URL 里 <js>/{{}} → eval），上限 10。 */
    private static final ThreadLocal<Integer> EVAL_DEPTH = new ThreadLocal<Integer>();
    private static final int MAX_RECURSION = 10;
    /** 编译缓存：16 条 LRU（Legado scriptCache 同款容量）。 */
    private static final Map<String, Script> SCRIPT_CACHE =
            new LinkedHashMap<String, Script>(16, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, Script> e) {
                    return size() > 16;
                }
            };
    /** jsLib 共享 scope：按 md5(jsLib) 分，16 条 LRU（Legado SharedJsScope 同款容量）。 */
    private static final Map<String, Scriptable> SHARED_SCOPES =
            new LinkedHashMap<String, Scriptable>(16, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, Scriptable> e) {
                    return size() > 16;
                }
            };
    /** jsLib {名: URL} 全部下载失败时已记过日志的 md5，不再重复记；
     * refreshJSLib 后清掉，下次再试。 */
    private static final java.util.Set<String> JSLIB_URL_LOGGED =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    /** cache 绑定用的内存表（跨 eval 共享，不落盘；落盘后补）。 */
    private static final Map<String, String> CACHE_STR = new ConcurrentHashMap<String, String>();
    private static final Map<String, byte[]> CACHE_BYTES = new ConcurrentHashMap<String, byte[]>();

    public static void setContext(ReadSource src, ReadBook book, ReadBook.ReadChapter chapter) {
        CURRENT.set(new JsContext(src, book, chapter));
    }

    public static void setContext(ReadSource src, ReadBook book, ReadBook.ReadChapter chapter, int page, String key) {
        CURRENT.set(new JsContext(src, book, chapter, page, key));
    }

    /** 给当前上下文补 page/key/infoMap/nextChapterUrl（引擎批次在调 eval 前传值）。 */
    public static void setContextExtra(int page, String key, Map<String, String> infoMap, String nextChapterUrl) {
        JsContext c = CURRENT.get();
        if (c == null) return;
        c.page = page;
        c.key = key == null ? "" : key;
        c.infoMap = infoMap;
        c.nextChapterUrl = nextChapterUrl == null ? "" : nextChapterUrl;
    }

    public static void clearContext() {
        CURRENT.remove();
    }

    public static JsContext context() {
        return CURRENT.get();
    }

    /** 供应用启动时传入 ApplicationContext（toast 才有地方显示；不传则 toast 只记日志）。 */
    public static void setAppContext(android.content.Context ctx) {
        if (ctx == null) return;
        try {
            APP_CTX = ctx.getApplicationContext();
            if (APP_CTX == null) APP_CTX = ctx;
        } catch (Throwable ignored) {
            APP_CTX = ctx;
        }
    }

    public static Map<String, String> sourceVars(String key) {
        String k = key == null ? "" : key;
        ensureSourceVarsLoaded(k);
        Map<String, String> m = SOURCE_VARS.get(k);
        if (m == null) {
            m = new ConcurrentHashMap<String, String>();
            SOURCE_VARS.put(k, m);
        }
        return m;
    }

    /**
     * source.put/get 的持久化（Legado CacheManager 的键格式 v_<sourceKey>_<key>，
     * 落 SharedPreferences "reading"，与 ReadStore 同文件；ReadStore 没有通用
     * 键值 API，所以这里直接读写该文件）。首次访问某源时懒加载一次；写操作后
     * 立即保存（量小可接受）。没设 ApplicationContext 时只留内存，不抛错。
     */
    private static void ensureSourceVarsLoaded(String srcKey) {
        if (srcKey == null) srcKey = "";
        if (SOURCE_VARS_LOADED.contains(srcKey)) return;
        SOURCE_VARS_LOADED.add(srcKey);
        android.content.Context ctx = APP_CTX;
        if (ctx == null) return;
        try {
            String prefix = "v_" + srcKey + "_";
            android.content.SharedPreferences prefs = ctx.getSharedPreferences(PREFS_READING, android.content.Context.MODE_PRIVATE);
            Map<String, ?> all = prefs.getAll();
            if (all == null) return;
            Map<String, String> m = SOURCE_VARS.get(srcKey);
            if (m == null) {
                m = new ConcurrentHashMap<String, String>();
                SOURCE_VARS.put(srcKey, m);
            }
            for (Map.Entry<String, ?> e : all.entrySet()) {
                String pk = e.getKey();
                if (pk != null && pk.startsWith(prefix) && e.getValue() instanceof String) {
                    m.put(pk.substring(prefix.length()), (String) e.getValue());
                }
            }
        } catch (Throwable t) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading sourceVars load fail src=" + srcKey + " err=" + t);
        }
    }

    private static void persistSourceVar(String srcKey, String key, String value) {
        android.content.Context ctx = APP_CTX;
        if (ctx == null) {
            if (!NO_CTX_LOGGED) {
                NO_CTX_LOGGED = true;
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading sourceVars：未设 ApplicationContext，source.put 只留内存，重启即丢");
            }
            return;
        }
        try {
            ctx.getSharedPreferences(PREFS_READING, android.content.Context.MODE_PRIVATE)
                    .edit().putString("v_" + (srcKey == null ? "" : srcKey) + "_" + key, value == null ? "" : value).apply();
        } catch (Throwable t) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading sourceVars save fail key=" + key + " err=" + t);
        }
    }

    /**
     * 登录信息加密用的 AES key：androidId 前 16 字节（Legado BaseSource
     * 的 AppConst.androidId.encodeToByteArray(0, 16)），不足 16 字节补零；
     * androidId 取不到返回 null。
     */
    static byte[] loginInfoKey(android.content.Context ctx) {
        try {
            String androidId = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
            if (androidId == null || androidId.length() == 0) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading loginInfo：androidId 取不到");
                return null;
            }
            byte[] raw = androidId.getBytes("UTF-8");
            byte[] key = new byte[16];
            System.arraycopy(raw, 0, key, 0, Math.min(raw.length, 16));
            return key;
        } catch (Throwable t) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading loginInfo key fail err=" + t);
            return null;
        }
    }

    public static void putSourceVar(String srcKey, String key, String value) {
        if (key == null) return;
        String v = value == null ? "" : value;
        sourceVars(srcKey == null ? "" : srcKey).put(key, v);
        persistSourceVar(srcKey == null ? "" : srcKey, key, v);
    }

    public static String getSourceVar(String srcKey, String key) {
        if (key == null) return "";
        Map<String, String> m = SOURCE_VARS.get(srcKey == null ? "" : srcKey);
        if (m == null) {
            // sourceVars() 会触发懒加载；上面直接取是避免无变量时也建表。
            m = sourceVars(srcKey == null ? "" : srcKey);
        }
        String v = m.get(key);
        return v == null ? "" : v;
    }

    static Map<String, String> bookVars(String bookUrl) {
        if (bookUrl == null) bookUrl = "";
        Map<String, String> m = BOOK_VARS.get(bookUrl);
        if (m == null) {
            m = new ConcurrentHashMap<String, String>();
            BOOK_VARS.put(bookUrl, m);
        }
        return m;
    }

    static Map<String, String> chapterVars(String chapterUrl) {
        if (chapterUrl == null) chapterUrl = "";
        Map<String, String> m = CHAPTER_VARS.get(chapterUrl);
        if (m == null) {
            m = new ConcurrentHashMap<String, String>();
            CHAPTER_VARS.put(chapterUrl, m);
        }
        return m;
    }

    /**
     * Legado AnalyzeRule.put/get 的变量链：chapter → book → source。
     * put 写到最具体的那一级（有章节写章节，有书无章节写书，否则写书源）；
     * bookName/title 两个 key 直接返回书名/章节名（get 时特殊处理）。
     * 注意：这里没有 Legado 的 ruleData 一级；source 级经 putSourceVar
     * 落盘（键 v_<sourceKey>_<key>），book/chapter 级仍是内存级
     * （随书持久化是另一套机制，后续项）。
     */
    static void putVarChain(JsContext ctx, String key, String value) {
        if (key == null) return;
        if (value == null) value = "";
        if (ctx != null && ctx.chapter != null) {
            chapterVars(ctx.chapter.url).put(key, value);
        } else if (ctx != null && ctx.book != null) {
            bookVars(ctx.book.bookUrl).put(key, value);
        } else {
            ReadSource s = ctx == null ? null : ctx.src;
            putSourceVar(s == null ? "" : s.url, key, value);
        }
    }

    static String getVarChain(JsContext ctx, String key) {
        if (key == null) return "";
        if ("bookName".equals(key)) {
            return ctx == null || ctx.book == null ? "" : ctx.book.name;
        }
        if ("title".equals(key)) {
            return ctx == null || ctx.chapter == null ? "" : ctx.chapter.name;
        }
        String v = "";
        if (ctx != null && ctx.chapter != null) {
            v = CHAPTER_VARS.get(ctx.chapter.url) == null ? "" : CHAPTER_VARS.get(ctx.chapter.url).get(key);
            if (v != null && v.length() > 0) return v;
        }
        if (ctx != null && ctx.book != null) {
            Map<String, String> m = BOOK_VARS.get(ctx.book.bookUrl);
            v = m == null ? null : m.get(key);
            if (v != null && v.length() > 0) return v;
        }
        ReadSource s = ctx == null ? null : ctx.src;
        return getSourceVar(s == null ? "" : s.url, key);
    }

    static String md5Hex(String s) {
        if (s == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] b = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(s.hashCode());
        }
    }

    /** 清掉某条 jsLib 的共享 scope 与磁盘缓存（source.refreshJSLib() 用）。 */
    public static void removeJsLibScope(String jsLib) {
        if (jsLib == null || jsLib.trim().length() == 0) return;
        String k = md5Hex(jsLib);
        synchronized (SHARED_SCOPES) {
            SHARED_SCOPES.remove(k);
        }
        JSLIB_URL_LOGGED.remove(k);
        // {名: URL} 形式：删掉对应 URL 的磁盘缓存，下次重新下载。
        try {
            String t = jsLib.trim();
            if (t.startsWith("{")) {
                JSONObject jo = new JSONObject(t);
                java.util.Iterator<String> it = jo.keys();
                File dir = jsLibDir();
                while (it.hasNext()) {
                    String v = jo.optString(it.next(), "");
                    if (isAbsUrl(v) && dir != null) {
                        File f = new File(dir, md5Hex(v.trim()));
                        if (f.exists()) f.delete();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 桥接对象（JS 里通过 java. / source. / book. / chapter. 调用）
    // ---------------------------------------------------------------------------------------------

    /**
     * java.ajax / java.connect 的返回值，JS 里取 .body() / .url() / .code()。
     * Legado 叫 StrResponse：JS 常用 result.body()、result.url()、
     * result.code()、result.headers()、result.message()、
     * result.isSuccessful()。code/finalUrl/headers 是真实值（走
     * ReadEngine.fetchWithMeta 填）；IO 失败时 code 为 0、body 为 ""。
     *
     * 注意 result.body 属性式不可用：Rhino 1.7.13 里同名方法会遮住属性，
     * result.body 拿到的是方法对象（typeof 是 function），只能做 ==
     * 比较或 String(...)，.indexOf(...) 会抛 TypeError；实测 private
     * 字段 + getBody() 也一样被遮住。方法式 result.body() 才是可用写法
     * （Legado 默认源只用方法式，用户 21 个源两种写法都没用）。字段保持
     * public：ReadEngine.checkLogin 直接读 JsResponse.body，改 private
     * 会让 ReadEngine 编不过。
     */
    public static class JsResponse {
        public String body = "";
        public String url = "";
        public int code = 0;
        public Map<String, String> headers = new HashMap<String, String>();
        public String message = "";
        public JsResponse() { }
        public JsResponse(String body, String url, int code) {
            this.body = body == null ? "" : body;
            this.url = url == null ? "" : url;
            this.code = code;
        }
        public JsResponse(String url, int code) {
            this("", url, code);
        }
        public String getBody() { return body; }
        public String getUrl() { return url; }
        public int getCode() { return code; }
        public Map<String, String> getHeaders() { return headers; }
        public String getMessage() { return message; }
        public String body() { return body; }
        public String url() { return url; }
        public int code() { return code; }
        /** 目前 headers 只有空 Map（真实响应头需引擎批次从 fetch 接线）。 */
        public Map<String, String> headers() { return headers; }
        public String message() { return message; }
        public boolean isSuccessful() { return code >= 200 && code < 300; }
    }

    /**
     * java.get / java.head / java.post 的返回值（Legado 是 Jsoup 的
     * Connection.Response）。JS 可调 .body()、.statusCode()、.header(name)、
     * .headers()、.cookies()、.url()。get/head 走 ReadEngine.fetchNoRedirect
     *（不跟随重定向，statusCode/headers/cookies 是真实值，可取 Location 拦截
     * 重定向；带 timeout 的重载走 fetchWithMeta(..., false, timeout)）；
     * post 走 ReadEngine.fetchWithMeta（跟随重定向，真实状态码/响应头）。
     * headers 已拼进 URL 选项 JSON 的 "headers" 键，fetch 读它后即生效。
     */
    public static class JsHttpResponse {
        public String body = "";
        public String url = "";
        public int code = 0;
        public Map<String, String> headers = new HashMap<String, String>();
        public Map<String, String> cookies = new HashMap<String, String>();
        public String message = "";
        public JsHttpResponse() { }
        public JsHttpResponse(String body, String url, int code) {
            this.body = body == null ? "" : body;
            this.url = url == null ? "" : url;
            this.code = code;
        }
        public JsHttpResponse(String body, String url, int code,
                              Map<String, String> headers, Map<String, String> cookies) {
            this(body, url, code);
            if (headers != null) this.headers = headers;
            if (cookies != null) this.cookies = cookies;
        }
        public String getBody() { return body; }
        public String getUrl() { return url; }
        public int getCode() { return code; }
        public Map<String, String> getHeaders() { return headers; }
        public Map<String, String> getCookies() { return cookies; }
        public String body() { return body; }
        public String url() { return url; }
        public int statusCode() { return code; }
        /** 取单个响应头（忽略大小写），没有返回 ""。 */
        public String header(String name) {
            if (name == null) return "";
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (name.equalsIgnoreCase(e.getKey())) return e.getValue() == null ? "" : e.getValue();
            }
            return "";
        }
        public Map<String, String> headers() { return headers; }
        public Map<String, String> cookies() { return cookies; }
        public boolean isSuccessful() { return code >= 200 && code < 300; }
    }

    /**
     * java.toURL 的返回值（Legado JsURL）：host / origin / pathname /
     * searchParams（Map，Rhino 里可直接 .get("k") 或 .k 访问）。
     */
    public static class JsURL {
        public String host = "";
        public String origin = "";
        public String pathname = "";
        public Map<String, String> searchParams = new HashMap<String, String>();
        public JsURL(String url) throws Exception {
            this(url, null);
        }
        public JsURL(String url, String baseUrl) throws Exception {
            URL u;
            if (baseUrl == null || baseUrl.trim().length() == 0) {
                u = new URL(url);
            } else {
                u = new URL(new URL(baseUrl), url);
            }
            host = u.getHost() == null ? "" : u.getHost();
            origin = u.getProtocol() + "://" + host + (u.getPort() > 0 ? ":" + u.getPort() : "");
            pathname = u.getPath() == null ? "" : u.getPath();
            String q = u.getQuery();
            if (q != null) {
                String[] pairs = q.split("&");
                for (int i = 0; i < pairs.length; i++) {
                    String[] kv = pairs[i].split("=", 2);
                    if (kv.length == 2) {
                        try {
                            searchParams.put(kv[0], URLDecoder.decode(kv[1], "UTF-8"));
                        } catch (Throwable ignored) {
                            searchParams.put(kv[0], kv[1]);
                        }
                    }
                }
            }
        }
        public String getHost() { return host; }
        public String getOrigin() { return origin; }
        public String getPathname() { return pathname; }
        public Map<String, String> getSearchParams() { return searchParams; }
        public String getSearchParam(String name) {
            if (name == null) return "";
            String v = searchParams.get(name);
            return v == null ? "" : v;
        }
    }

    /**
     * java.createSymmetricCrypto 的返回值（Legado 的 SymmetricCrypto）。
     * transformation 如 "AES/CBC/PKCS5Padding"；key/iv 可传 String 或 byte[]；
     * key 长度不对时按算法补零/截断到合法长度（AES 16/24/32、DES 8、
     * DESede 16/24）；ECB 模式忽略 iv；CBC 等模式缺 iv 时用全零 iv。
     * decrypt(String) 按 Legado SymmetricCryptoAndroid：输入是 hex 就按
     * hex 解，否则按 base64 解。
     */
    public static class JsSymmetricCrypto {
        private String transformation;
        private byte[] key;
        private byte[] iv;
        public JsSymmetricCrypto(String transformation, byte[] key, byte[] iv) throws Exception {
            if (transformation == null || transformation.trim().length() == 0) {
                throw new Exception("createSymmetricCrypto：transformation 不能为空");
            }
            this.transformation = transformation.trim();
            if (key == null || key.length == 0) {
                // Legado：key 为 null 时用随机密钥
                byte[] rnd = new byte[16];
                new SecureRandom().nextBytes(rnd);
                this.key = rnd;
            } else {
                this.key = key;
            }
            this.iv = iv;
        }
        public String getTransformation() { return transformation; }

        private static String algoOf(String transformation) {
            int i = transformation.indexOf('/');
            return i < 0 ? transformation : transformation.substring(0, i);
        }
        private static String modeOf(String transformation) {
            String[] p = transformation.split("/");
            return p.length > 1 ? p[1] : "ECB";
        }
        private static byte[] fixKey(byte[] key, String algo) {
            int target;
            if ("DESede".equalsIgnoreCase(algo)) {
                target = key.length <= 16 ? 16 : 24;
            } else if ("DES".equalsIgnoreCase(algo)) {
                target = 8;
            } else {
                target = key.length <= 16 ? 16 : (key.length <= 24 ? 24 : 32);
            }
            if (key.length == target) return key;
            byte[] out = new byte[target];
            System.arraycopy(key, 0, out, 0, Math.min(key.length, target));
            return out;
        }
        private static byte[] fixIv(byte[] iv, String algo) {
            int target = ("DES".equalsIgnoreCase(algo) || "DESede".equalsIgnoreCase(algo)) ? 8 : 16;
            if (iv == null) return new byte[target];
            if (iv.length == target) return iv;
            byte[] out = new byte[target];
            System.arraycopy(iv, 0, out, 0, Math.min(iv.length, target));
            return out;
        }
        private Cipher newCipher(int mode) throws Exception {
            String algo = algoOf(transformation);
            Cipher c = Cipher.getInstance(transformation);
            SecretKeySpec ks = new SecretKeySpec(fixKey(key, algo), algo);
            if ("ECB".equalsIgnoreCase(modeOf(transformation))) {
                c.init(mode, ks);
            } else {
                c.init(mode, ks, new IvParameterSpec(fixIv(iv, algo)));
            }
            return c;
        }
        public byte[] encrypt(byte[] data) throws Exception {
            if (data == null) data = new byte[0];
            return newCipher(Cipher.ENCRYPT_MODE).doFinal(data);
        }
        public byte[] encrypt(String data) throws Exception {
            return encrypt(data == null ? new byte[0] : data.getBytes("UTF-8"));
        }
        public String encryptBase64(byte[] data) throws Exception {
            return android.util.Base64.encodeToString(encrypt(data), android.util.Base64.NO_WRAP);
        }
        public String encryptBase64(String data) throws Exception {
            return encryptBase64(data == null ? new byte[0] : data.getBytes("UTF-8"));
        }
        public String encryptHex(byte[] data) throws Exception {
            return bytesToHex(encrypt(data));
        }
        public String encryptHex(String data) throws Exception {
            return encryptHex(data == null ? new byte[0] : data.getBytes("UTF-8"));
        }
        public byte[] decrypt(byte[] data) throws Exception {
            if (data == null) data = new byte[0];
            return newCipher(Cipher.DECRYPT_MODE).doFinal(data);
        }
        public byte[] decrypt(String data) throws Exception {
            if (data == null || data.length() == 0) return new byte[0];
            byte[] raw = isHex(data) ? hexToBytes(data) : android.util.Base64.decode(data, android.util.Base64.DEFAULT);
            return decrypt(raw);
        }
        public String decryptStr(byte[] data) throws Exception {
            return new String(decrypt(data), "UTF-8");
        }
        public String decryptStr(String data) throws Exception {
            return new String(decrypt(data), "UTF-8");
        }
    }

    /**
     * java.createAsymmetricCrypto 的返回值（Legado AsymmetricCrypto，
     * Hutool 底子；这里用纯 java.security 实现，不引新依赖）。
     * transformation 如 "RSA/ECB/PKCS1Padding"（只写 "RSA" 时默认同款）；
     * 密钥用 setPublicKey/setPrivateKey 设置，接受 String（PEM 或 base64）、
     * byte[]（DER 或 base64 文本的字节）两种；公钥加密、私钥解密是默认
     * 方向（encrypt/decrypt 的 usePublicKey 参数默认 true，与 Legado
     * 一致；没设对应密钥时自动用另一把顶上，解密优先用私钥）。
     * decrypt(String) 的输入按对称加密同款规矩：是 hex 按 hex 解，否则
     * 按 base64 解。只实测过 RSA，其他算法按 transformation 原样传给
     * KeyFactory/Cipher，失败时抛错说明不支持。
     */
    public static class JsAsymmetricCrypto {
        private String transformation;
        private PublicKey publicKey;
        private PrivateKey privateKey;
        public JsAsymmetricCrypto(String transformation) {
            this.transformation = (transformation == null || transformation.trim().length() == 0)
                    ? "RSA/ECB/PKCS1Padding" : transformation.trim();
        }
        public String getTransformation() { return transformation; }
        /** 密钥算法：transformation 斜杠前一段，如 RSA/ECB/PKCS1Padding → RSA。 */
        private String keyAlgo() {
            int i = transformation.indexOf('/');
            return i < 0 ? transformation : transformation.substring(0, i);
        }
        public JsAsymmetricCrypto setPublicKey(String key) throws Exception {
            publicKey = parsePublicKey(keyAlgo(), key);
            return this;
        }
        public JsAsymmetricCrypto setPublicKey(byte[] key) throws Exception {
            publicKey = parsePublicKey(keyAlgo(), key);
            return this;
        }
        public JsAsymmetricCrypto setPrivateKey(String key) throws Exception {
            privateKey = parsePrivateKey(keyAlgo(), key);
            return this;
        }
        public JsAsymmetricCrypto setPrivateKey(byte[] key) throws Exception {
            privateKey = parsePrivateKey(keyAlgo(), key);
            return this;
        }
        private Cipher newCipher(int mode, boolean usePublicKey) throws Exception {
            java.security.Key k;
            if (mode == Cipher.ENCRYPT_MODE) {
                k = usePublicKey ? publicKey : privateKey;
                if (k == null) k = (publicKey != null ? publicKey : privateKey);
            } else {
                k = usePublicKey ? publicKey : privateKey;
                if (k == null) k = (privateKey != null ? privateKey : publicKey);
            }
            if (k == null) {
                throw new Exception("createAsymmetricCrypto：请先调用 setPublicKey/setPrivateKey 设置密钥");
            }
            Cipher c = Cipher.getInstance(transformation);
            c.init(mode, k);
            return c;
        }
        public byte[] encrypt(byte[] data) throws Exception {
            return encrypt(data, true);
        }
        public byte[] encrypt(byte[] data, boolean usePublicKey) throws Exception {
            if (data == null) data = new byte[0];
            return newCipher(Cipher.ENCRYPT_MODE, usePublicKey).doFinal(data);
        }
        public byte[] encrypt(String data) throws Exception {
            return encrypt(data, true);
        }
        public byte[] encrypt(String data, boolean usePublicKey) throws Exception {
            return encrypt(data == null ? new byte[0] : data.getBytes("UTF-8"), usePublicKey);
        }
        public String encryptHex(byte[] data) throws Exception {
            return bytesToHex(encrypt(data));
        }
        public String encryptHex(String data) throws Exception {
            return bytesToHex(encrypt(data));
        }
        public String encryptBase64(byte[] data) throws Exception {
            return android.util.Base64.encodeToString(encrypt(data), android.util.Base64.NO_WRAP);
        }
        public String encryptBase64(String data) throws Exception {
            return android.util.Base64.encodeToString(encrypt(data), android.util.Base64.NO_WRAP);
        }
        public byte[] decrypt(byte[] data) throws Exception {
            return decrypt(data, true);
        }
        public byte[] decrypt(byte[] data, boolean usePublicKey) throws Exception {
            if (data == null) data = new byte[0];
            return newCipher(Cipher.DECRYPT_MODE, usePublicKey).doFinal(data);
        }
        public byte[] decrypt(String data) throws Exception {
            return decrypt(data, true);
        }
        public byte[] decrypt(String data, boolean usePublicKey) throws Exception {
            if (data == null || data.length() == 0) return new byte[0];
            byte[] raw = isHex(data) ? hexToBytes(data) : android.util.Base64.decode(data, android.util.Base64.DEFAULT);
            return decrypt(raw, usePublicKey);
        }
        public String decryptStr(byte[] data) throws Exception {
            return new String(decrypt(data), "UTF-8");
        }
        public String decryptStr(String data) throws Exception {
            return new String(decrypt(data), "UTF-8");
        }
        public String decryptStr(byte[] data, boolean usePublicKey) throws Exception {
            return new String(decrypt(data, usePublicKey), "UTF-8");
        }
        public String decryptStr(String data, boolean usePublicKey) throws Exception {
            return new String(decrypt(data, usePublicKey), "UTF-8");
        }
    }

    /**
     * java.createSign 的返回值（Legado Sign，Hutool 底子；这里用纯
     * java.security.Signature 实现）。algorithm 如 "SHA256withRSA"。
     * 用法一（Legado 式）：setPrivateKey/setPublicKey 后 sign(data) /
     * verify(data, signature)；用法二（流式，旧占位方法的签名保留）：
     * update(data) 多次后 sign() / verify(signature)；用法三：sign 或
     * verify 的重载里直接传密钥（sign(data, privateKey) /
     * verify(data, signature, publicKey)）。密钥接受 String（PEM 或
     * base64）/byte[]（DER 或 base64 文本的字节）。签名算法按 algorithm
     * 原样传给 Signature，失败时抛错说明不支持。
     */
    public static class JsSign {
        private String algorithm;
        private PrivateKey privateKey;
        private PublicKey publicKey;
        private ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        public JsSign(String algorithm) {
            this.algorithm = (algorithm == null || algorithm.trim().length() == 0)
                    ? "SHA256withRSA" : algorithm.trim();
        }
        public String getAlgorithm() { return algorithm; }
        /** 签名算法里的密钥算法，如 SHA256withRSA → RSA。 */
        private String keyAlgo() {
            return keyAlgoOf(algorithm);
        }
        public JsSign setPrivateKey(String key) throws Exception {
            privateKey = parsePrivateKey(keyAlgo(), key);
            return this;
        }
        public JsSign setPrivateKey(byte[] key) throws Exception {
            privateKey = parsePrivateKey(keyAlgo(), key);
            return this;
        }
        public JsSign setPublicKey(String key) throws Exception {
            publicKey = parsePublicKey(keyAlgo(), key);
            return this;
        }
        public JsSign setPublicKey(byte[] key) throws Exception {
            publicKey = parsePublicKey(keyAlgo(), key);
            return this;
        }
        public void update(String data) throws Exception {
            if (data == null) return;
            buffer.write(data.getBytes("UTF-8"));
        }
        public void update(byte[] data) throws Exception {
            if (data == null) return;
            buffer.write(data);
        }
        private byte[] bufferedData() {
            return buffer.toByteArray();
        }
        private Signature newSignature(PrivateKey pk) throws Exception {
            if (pk == null) {
                throw new Exception("createSign：请先调用 setPrivateKey 设置私钥");
            }
            Signature s = Signature.getInstance(algorithm);
            s.initSign(pk);
            return s;
        }
        private Signature newVerifier(PublicKey pk) throws Exception {
            if (pk == null) {
                throw new Exception("createSign：请先调用 setPublicKey 设置公钥");
            }
            Signature s = Signature.getInstance(algorithm);
            s.initVerify(pk);
            return s;
        }
        /** 对 update() 累积的数据签名，签完清空累积。 */
        public byte[] sign() throws Exception {
            byte[] data = bufferedData();
            buffer.reset();
            Signature s = newSignature(privateKey);
            s.update(data);
            return s.sign();
        }
        /** 对 update() 累积的数据签名（base64），签完清空累积。 */
        public String signBase64() throws Exception {
            return android.util.Base64.encodeToString(sign(), android.util.Base64.NO_WRAP);
        }
        public byte[] sign(String data) throws Exception {
            Signature s = newSignature(privateKey);
            s.update(data == null ? new byte[0] : data.getBytes("UTF-8"));
            return s.sign();
        }
        public byte[] sign(byte[] data) throws Exception {
            Signature s = newSignature(privateKey);
            s.update(data == null ? new byte[0] : data);
            return s.sign();
        }
        public byte[] sign(String data, Object key) throws Exception {
            PrivateKey pk = key == null ? privateKey : parsePrivateKey(keyAlgo(), key);
            Signature s = newSignature(pk);
            s.update(data == null ? new byte[0] : data.getBytes("UTF-8"));
            return s.sign();
        }
        public byte[] sign(byte[] data, Object key) throws Exception {
            PrivateKey pk = key == null ? privateKey : parsePrivateKey(keyAlgo(), key);
            Signature s = newSignature(pk);
            s.update(data == null ? new byte[0] : data);
            return s.sign();
        }
        public String signBase64(String data) throws Exception {
            return android.util.Base64.encodeToString(sign(data), android.util.Base64.NO_WRAP);
        }
        public String signBase64(byte[] data) throws Exception {
            return android.util.Base64.encodeToString(sign(data), android.util.Base64.NO_WRAP);
        }
        public String signBase64(String data, Object key) throws Exception {
            return android.util.Base64.encodeToString(sign(data, key), android.util.Base64.NO_WRAP);
        }
        /** 对 update() 累积的数据验签（签名是 byte[]），验完清空累积。 */
        public boolean verify(byte[] signature) throws Exception {
            byte[] data = bufferedData();
            buffer.reset();
            Signature s = newVerifier(publicKey);
            s.update(data);
            return s.verify(signature);
        }
        public boolean verify(String data, byte[] signature) throws Exception {
            Signature s = newVerifier(publicKey);
            s.update(data == null ? new byte[0] : data.getBytes("UTF-8"));
            return s.verify(signature);
        }
        public boolean verify(byte[] data, byte[] signature) throws Exception {
            Signature s = newVerifier(publicKey);
            s.update(data == null ? new byte[0] : data);
            return s.verify(signature);
        }
        /** 签名是 base64 字符串时先解 base64 再验签。 */
        public boolean verify(String data, String signature) throws Exception {
            byte[] sig = signature == null ? new byte[0]
                    : android.util.Base64.decode(signature, android.util.Base64.DEFAULT);
            return verify(data, sig);
        }
        public boolean verify(String data, byte[] signature, Object key) throws Exception {
            PublicKey pk = key == null ? publicKey : parsePublicKey(keyAlgo(), key);
            Signature s = newVerifier(pk);
            s.update(data == null ? new byte[0] : data.getBytes("UTF-8"));
            return s.verify(signature);
        }
        public boolean verify(String data, String signature, Object key) throws Exception {
            byte[] sig = signature == null ? new byte[0]
                    : android.util.Base64.decode(signature, android.util.Base64.DEFAULT);
            return verify(data, sig, key);
        }
    }

    /**
     * cache 绑定（Legado CacheManager 的内存子集）：put/get/delete/
     * getInt/getLong/getDouble/getFloat/getByteArray/putFile/getFile。
     * 字符串值是纯内存 Map；putFile/getFile 落盘到
     * getFilesDir()/reading/jscache/md5(key)（key 先去掉 / 与 .. 防穿越，
     * 文件名只用 md5  hex，本身也不含路径分隔符）。没设
     * ApplicationContext 时 putFile/getFile 只留内存，不抛错。
     * key 是全局字符串。
     */
    public static class JsCache {
        public void put(String key, String value) {
            if (key == null) return;
            CACHE_STR.put(key, value == null ? "" : value);
        }
        public String get(String key) {
            if (key == null) return "";
            String v = CACHE_STR.get(key);
            return v == null ? "" : v;
        }
        public void delete(String key) {
            if (key == null) return;
            CACHE_STR.remove(key);
            CACHE_BYTES.remove(key);
            deleteJsCacheFile(key);
        }
        public int getInt(String key) {
            try { return Integer.parseInt(get(key).trim()); } catch (Throwable t) { return 0; }
        }
        public long getLong(String key) {
            try { return Long.parseLong(get(key).trim()); } catch (Throwable t) { return 0L; }
        }
        public double getDouble(String key) {
            try { return Double.parseDouble(get(key).trim()); } catch (Throwable t) { return 0.0; }
        }
        public float getFloat(String key) {
            try { return Float.parseFloat(get(key).trim()); } catch (Throwable t) { return 0f; }
        }
        public byte[] getByteArray(String key) {
            if (key == null) return null;
            byte[] b = CACHE_BYTES.get(key);
            if (b != null) return b;
            // putFile 落过盘的，这里也能读到（读一次后进内存）。
            b = getFile(key);
            if (b != null) return b;
            String s = CACHE_STR.get(key);
            if (s == null) return null;
            try { return s.getBytes("UTF-8"); } catch (Throwable t) { return null; }
        }
        /** putFile：value 可以是 byte[] / String / JS 数字数组；写内存 + 落盘。 */
        public void putFile(String key, Object data) {
            if (key == null || data == null) return;
            try {
                byte[] bytes;
                if (data instanceof byte[]) {
                    bytes = (byte[]) data;
                } else if (data instanceof String) {
                    bytes = ((String) data).getBytes("UTF-8");
                } else if (data instanceof NativeArray) {
                    NativeArray a = (NativeArray) data;
                    bytes = new byte[(int) a.getLength()];
                    for (int i = 0; i < bytes.length; i++) {
                        Object v = a.get(i, a);
                        bytes[i] = (byte) (v instanceof Number ? ((Number) v).intValue() : 0);
                    }
                } else {
                    bytes = String.valueOf(data).getBytes("UTF-8");
                }
                CACHE_BYTES.put(key, bytes);
                writeJsCacheFile(key, bytes);
            } catch (Throwable ignored) {
            }
        }
        /** getFile：先内存，没有再读盘；找不到返回 null（Legado 同款）。 */
        public byte[] getFile(String key) {
            if (key == null) return null;
            byte[] b = CACHE_BYTES.get(key);
            if (b != null) return b;
            b = readJsCacheFile(key);
            if (b != null) CACHE_BYTES.put(key, b);
            return b;
        }
    }

    /** cache.putFile/getFile 的落盘目录（getFilesDir()/reading/jscache/）。 */
    private static File jsCacheDir() {
        android.content.Context ctx = APP_CTX;
        if (ctx == null) return null;
        try {
            File d = new File(ctx.getFilesDir(), "reading/jscache");
            if (!d.exists()) d.mkdirs();
            return d;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** key 合法化：去掉 /、\ 与 ..（防穿越），再取 md5 作文件名。 */
    private static String jsCacheFileName(String key) {
        String k = key == null ? "" : key;
        k = k.replace("/", "").replace("\\", "").replace("..", "");
        return md5Hex(k) + ".bin";
    }

    private static void writeJsCacheFile(String key, byte[] data) {
        try {
            File d = jsCacheDir();
            if (d == null || data == null) return;
            File f = new File(d, jsCacheFileName(key));
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(data);
            } finally {
                try { fos.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading cache putFile 写盘失败 key=" + key + " err=" + t);
        }
    }

    private static byte[] readJsCacheFile(String key) {
        try {
            File d = jsCacheDir();
            if (d == null) return null;
            File f = new File(d, jsCacheFileName(key));
            if (!f.exists() || f.length() <= 0 || f.length() > 64 * 1024 * 1024) return null;
            byte[] data = new byte[(int) f.length()];
            FileInputStream fis = new FileInputStream(f);
            try {
                int off = 0;
                while (off < data.length) {
                    int n = fis.read(data, off, data.length - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off != data.length) return null;
            } finally {
                try { fis.close(); } catch (Throwable ignored) { }
            }
            return data;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void deleteJsCacheFile(String key) {
        try {
            File d = jsCacheDir();
            if (d == null) return;
            File f = new File(d, jsCacheFileName(key));
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 静态工具（JsJava 与 RegexJsBridge 共用）
    // ---------------------------------------------------------------------------------------------

    static Object logStatic(Object msg) {
        String s = msg == null ? "null" : String.valueOf(msg);
        com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading js log: " + s);
        return msg;
    }

    static void logTypeStatic(Object any) {
        if (any == null) {
            logStatic("null");
        } else {
            logStatic(any.getClass().getName());
        }
    }

    static String bytesToHex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xff));
        return sb.toString();
    }

    static boolean isHex(String s) {
        if (s == null || s.length() == 0 || (s.length() % 2) != 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return false;
        }
        return true;
    }

    static byte[] hexToBytes(String hex) {
        if (hex == null) return new byte[0];
        int len = hex.length() / 2;
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            try {
                b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            } catch (Throwable ignored) {
                b[i] = 0;
            }
        }
        return b;
    }

    /**
     * 非对称密钥的算法名：transformation 取斜杠前一段（RSA/ECB/... → RSA），
     * 签名算法取 with 后一段（SHA256withRSA → RSA）。
     */
    static String keyAlgoOf(String transformationOrAlgorithm) {
        if (transformationOrAlgorithm == null) return "RSA";
        String t = transformationOrAlgorithm.trim();
        int w = t.toLowerCase(Locale.US).lastIndexOf("with");
        if (w >= 0) return t.substring(w + 4);
        int i = t.indexOf('/');
        return i < 0 ? t : t.substring(0, i);
    }

    /** 密钥入参 → 原始字节：String 去 PEM 头尾与空白后转 UTF-8，
     * byte[] 原样，JS 数字数组（NativeArray）逐项转 byte。 */
    static byte[] keyRawBytes(Object key) throws Exception {
        if (key == null) throw new Exception("密钥不能为空");
        if (key instanceof byte[]) return (byte[]) key;
        if (key instanceof NativeArray) {
            NativeArray a = (NativeArray) key;
            byte[] b = new byte[(int) a.getLength()];
            for (int i = 0; i < b.length; i++) {
                Object v = a.get(i, a);
                b[i] = (byte) (v instanceof Number ? ((Number) v).intValue() : 0);
            }
            return b;
        }
        String s = String.valueOf(key);
        // 去 PEM 头尾（-----BEGIN PUBLIC KEY----- 等）与全部空白
        s = s.replaceAll("-----BEGIN [A-Z ]+-----", "").replaceAll("-----END [A-Z ]+-----", "");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') sb.append(c);
        }
        return sb.toString().getBytes("UTF-8");
    }

    /**
     * 公钥解析：先把入参当 X509 DER 直接解析；失败再当 base64 文本解码后
     * 解析。String 既可以是 PEM/base64，也可以是 DER 文本字节。
     */
    static PublicKey parsePublicKey(String keyAlgo, Object key) throws Exception {
        byte[] raw = keyRawBytes(key);
        try {
            return KeyFactory.getInstance(keyAlgo).generatePublic(new X509EncodedKeySpec(raw));
        } catch (Throwable e1) {
            try {
                byte[] der = android.util.Base64.decode(new String(raw, "UTF-8").trim(), android.util.Base64.DEFAULT);
                return KeyFactory.getInstance(keyAlgo).generatePublic(new X509EncodedKeySpec(der));
            } catch (Throwable e2) {
                throw new Exception("公钥解析失败（需 X509 DER 或 base64，算法 " + keyAlgo + "）");
            }
        }
    }

    /** 私钥解析：同 parsePublicKey，PKCS8 格式。 */
    static PrivateKey parsePrivateKey(String keyAlgo, Object key) throws Exception {
        byte[] raw = keyRawBytes(key);
        try {
            return KeyFactory.getInstance(keyAlgo).generatePrivate(new PKCS8EncodedKeySpec(raw));
        } catch (Throwable e1) {
            try {
                byte[] der = android.util.Base64.decode(new String(raw, "UTF-8").trim(), android.util.Base64.DEFAULT);
                return KeyFactory.getInstance(keyAlgo).generatePrivate(new PKCS8EncodedKeySpec(der));
            } catch (Throwable e2) {
                throw new Exception("私钥解析失败（需 PKCS8 DER 或 base64，算法 " + keyAlgo + "）");
            }
        }
    }

    static String digestHexStatic(String data, String algorithm) throws Exception {
        if (data == null) data = "";
        MessageDigest md = MessageDigest.getInstance(algorithm);
        return bytesToHex(md.digest(data.getBytes("UTF-8")));
    }

    static String digestBase64Static(String data, String algorithm) throws Exception {
        if (data == null) data = "";
        MessageDigest md = MessageDigest.getInstance(algorithm);
        return android.util.Base64.encodeToString(md.digest(data.getBytes("UTF-8")), android.util.Base64.NO_WRAP);
    }

    static String hmacHexStatic(String data, String algorithm, String key) throws Exception {
        if (data == null) data = "";
        if (key == null) key = "";
        Mac mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(key.getBytes("UTF-8"), algorithm));
        return bytesToHex(mac.doFinal(data.getBytes("UTF-8")));
    }

    static String hmacBase64Static(String data, String algorithm, String key) throws Exception {
        if (data == null) data = "";
        if (key == null) key = "";
        Mac mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(key.getBytes("UTF-8"), algorithm));
        return android.util.Base64.encodeToString(mac.doFinal(data.getBytes("UTF-8")), android.util.Base64.NO_WRAP);
    }

    static byte[] base64DecodeBytes(String s, int flags) {
        if (s == null || s.trim().length() == 0) return null;
        try {
            return android.util.Base64.decode(s, flags);
        } catch (Throwable t) {
            return null;
        }
    }

    // 繁简转换：内嵌常用字映射表（约 330 个常用繁简对应字，单字映射）。
    // 覆盖范围：小说/搜索场景的高频字（发/頭/龍/書/會/來/對/開/關/門/學/業/
    // 東/車/馬/鳥/魚/雲/電/話/說/讀/國/圖/遠/運/選/歡/親/愛/見/買/賣等）。
    // 不是全量映射（Legado 用完整词典库，含多音字/词组级修正）：单字映射
    // 处理不了多音字（如“头发”的发 vs “发现”的发，本表按任务约定把简体的
    // 发统一转繁体的髮；“只有”的只不会被转成隻，本表已排除隻/麵等易错字）。
    // 两个方向都建表：t2s 用 SIMP→TRAD，s2t 用 TRAD→SIMP。
    private static final String[] T2S_PAIRS = {
        "髮发", "發发", "頭头", "龍龙", "龜龟", "鬱郁", "靈灵", "學学", "業业",
        "東东", "車车", "馬马", "鳥鸟", "魚鱼", "雲云", "電电", "話话", "說说",
        "讀读", "書书", "會会", "來来", "個个", "們们", "麼么", "樣样", "還还",
        "過过", "這这", "對对", "開开", "關关", "門门", "問问", "間间", "聽听",
        "長长", "時时", "實实", "讓让", "幾几", "樂乐", "歡欢", "親亲", "愛爱",
        "見见", "貝贝", "財财", "貴贵", "買买", "賣卖", "國国", "圖图", "園园",
        "圓圆", "遠远", "運运", "連连", "進进", "道道", "達达", "適适", "邊边",
        "選选", "遷迁", "郵邮", "鄉乡", "鄭郑", "鄧邓", "陳陈", "陸陆", "陽阳",
        "陰阴", "隨随", "難难", "靜静", "類类", "願愿", "顧顾", "顯显", "頁页",
        "順顺", "須须", "預预", "領领", "頻频", "顏颜", "題题", "風风", "飛飞",
        "飯饭", "餓饿", "驚惊", "體体", "鬥斗", "鬧闹", "魯鲁", "麥麦", "黃黄",
        "點点", "齊齐", "齒齿", "廣广", "廠厂", "廢废", "測测", "際际", "觀观",
        "驗验", "權权", "勸劝", "議议", "識识", "認认", "護护", "報报", "擔担",
        "擁拥", "擋挡", "據据", "數数", "敵敌", "斂敛", "斷断", "於于", "餘余",
        "違违", "遲迟", "邁迈", "鄰邻", "釋释", "錄录", "錢钱", "鐵铁", "鐘钟",
        "鎮镇", "閃闪", "閉闭", "閑闲", "閱阅", "隊队", "歲岁", "歷历", "壓压",
        "厭厌", "層层", "屍尸", "屢屡", "屬属", "嶼屿", "嶺岭", "岡冈", "嵐岚",
        "嵩嵩", "崑昆", "崙仑", "峭峭", "嶂嶂", "巖岩", "巔巅", "島岛", "嶽岳",
        "峽峡", "灣湾", "澤泽", "淵渊", "渾浑", "湯汤", "溫温", "濕湿", "濟济",
        "濤涛", "濫滥", "漢汉", "潔洁", "淚泪", "淨净", "涼凉", "淺浅", "漁渔",
        "滿满", "漿浆", "潤润", "潛潜", "潮潮", "濁浊", "濃浓", "醫医", "醜丑",
        "醞酝", "釀酿", "釣钓", "鉤钩", "鈕钮", "鉗钳", "鈴铃", "鑽钻", "銅铜",
        "鋁铝", "銘铭", "錫锡", "錦锦", "鍵键", "鏡镜", "閏闰", "險险", "隱隐",
        "雖虽", "雙双", "雜杂", "離离", "霧雾", "霜霜", "霞霞", "露露", "響响",
        "頰颊", "頸颈", "頗颇", "顛颠", "顫颤", "顎颚", "復复", "複复", "變变",
        "觸触", "訂订", "計计", "記记", "討讨", "訓训", "訊讯", "託托", "訪访",
        "設设", "許许", "該该", "詳详", "試试", "詩诗", "課课", "誰谁", "調调",
        "論论", "談谈", "請请", "價价", "優优", "兒儿", "兩两", "內内", "冊册",
        "寫写", "農农", "凍冻", "凝凝", "況况", "減减", "滅灭", "溝沟", "萬万",
        "嚴严", "喪丧", "單单", "囑嘱", "壟垄", "壺壶", "壽寿", "夢梦", "夥伙",
        "奮奋", "奪夺", "奐奂", "奧奥", "婦妇", "婁娄", "嬸婶", "寶宝", "審审",
        "寬宽", "導导", "尋寻", "將将", "專专", "屆届", "遺遗", "遙遥", "齋斋",
        "齧啮", "興兴", "舉举", "舊旧", "與与", "義义", "習习", "鄉乡", "買买",
    };
    private static final Map<Character, Character> T2S_MAP = new HashMap<Character, Character>();
    private static final Map<Character, Character> S2T_MAP = new HashMap<Character, Character>();
    static {
        for (int i = 0; i < T2S_PAIRS.length; i++) {
            String p = T2S_PAIRS[i];
            if (p == null || p.length() != 2) continue;
            char trad = p.charAt(0);
            char simp = p.charAt(1);
            // t2s：简→繁，先出现的为准（发→髮在發→發之前，保證“头发”→“頭髮”）
            if (!T2S_MAP.containsKey(simp)) T2S_MAP.put(simp, trad);
            // s2t：繁→简，兩個繁體可同對一個簡體（髮→发、發→发）
            if (!S2T_MAP.containsKey(trad)) S2T_MAP.put(trad, simp);
        }
    }

    static String t2sStatic(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character t = T2S_MAP.get(c);
            sb.append(t == null ? c : t.charValue());
        }
        return sb.toString();
    }

    static String s2tStatic(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character s = S2T_MAP.get(c);
            sb.append(s == null ? c : s.charValue());
        }
        return sb.toString();
    }

    /**
     * 章节名数字归一化（Legado toNumChapter：AppPattern.titleNumPattern
     * "(第)(.+?)(章)" + StringUtils.stringToInt）。
     * 例："第一百二十三章" → "第123章"；无“第…章”结构时原样返回。
     */
    static String toNumChapterStatic(String s) {
        if (s == null) return null;
        try {
            Matcher m = Pattern.compile("(第)(.+?)(章)").matcher(s);
            if (m.find()) {
                int n = chineseNumToInt(m.group(2));
                return m.group(1) + n + m.group(3);
            }
        } catch (Throwable ignored) {
        }
        return s;
    }

    /** 中文数字/全角数字/阿拉伯数字 → int（“一百二十三”→123，“十二”→12，“十”→10）。 */
    static int chineseNumToInt(String str) {
        if (str == null) return -1;
        String num = fullToHalf(str).replaceAll("\\s+", "");
        if (num.length() == 0) return -1;
        try {
            return Integer.parseInt(num);
        } catch (Throwable ignored) {
        }
        int result = 0;
        int tmp = 0;
        int n = 0;
        for (int i = 0; i < num.length(); i++) {
            char c = num.charAt(i);
            int d = chineseDigit(c);
            if (d >= 0) {
                n = d;
                continue;
            }
            int u = chineseUnit(c);
            if (u == 10 || u == 100 || u == 1000) {
                tmp += (n == 0 ? 1 : n) * u;
                n = 0;
            } else if (u == 10000 || u == 100000000) {
                result += (tmp + n) * u;
                tmp = 0;
                n = 0;
            } else {
                return -1;
            }
        }
        return result + tmp + n;
    }

    private static int chineseDigit(char c) {
        switch (c) {
            case '零': case '0': return 0;
            case '一': case '1': return 1;
            case '二': case '2': return 2;
            case '三': case '3': return 3;
            case '四': case '4': return 4;
            case '五': case '5': return 5;
            case '六': case '6': return 6;
            case '七': case '7': return 7;
            case '八': case '8': return 8;
            case '九': case '9': return 9;
            case '兩': case '两': return 2;
            case '壹': return 1;
            case '貳': case '贰': return 2;
            case '參': case '叁': return 3;
            case '肆': return 4;
            case '伍': return 5;
            case '陸': return 6;
            case '柒': return 7;
            case '捌': return 8;
            case '玖': return 9;
            default: return -1;
        }
    }

    private static int chineseUnit(char c) {
        switch (c) {
            case '十': case '拾': return 10;
            case '百': case '佰': return 100;
            case '千': case '仟': return 1000;
            case '萬': case '万': return 10000;
            case '億': case '亿': return 100000000;
            default: return -1;
        }
    }

    /** 全角字符 → 半角（数字/字母；中文数字不动）。 */
    static String fullToHalf(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '０' && c <= '９') sb.append((char) (c - '０' + '0'));
            else if (c >= 'Ａ' && c <= 'Ｚ') sb.append((char) (c - 'Ａ' + 'A'));
            else if (c >= 'ａ' && c <= 'ｚ') sb.append((char) (c - 'ａ' + 'a'));
            else sb.append(c);
        }
        return sb.toString();
    }

    /**
     * 正文格式化（Legado HtmlFormatter.formatKeepImg 的移植）：
     * 去注释/去全部非 img 标签（img 只保留 src，data-src/data-original
     * 也认）、块级标签换行、连续空行折叠、行首加全角缩进“　　”。
     */
    static String htmlFormatStatic(String str) {
        if (str == null) return "";
        String s = str;
        s = s.replaceAll("(&nbsp;)+", " ");
        s = s.replaceAll("(&ensp;|&emsp;)", " ");
        s = s.replaceAll("(&thinsp;|&zwnj;|&zwj;|\u2009|\u200C|\u200D)", "");
        s = s.replaceAll("(?i)</?(?:div|p|br|hr|h\\d|article|dd|dl)[^>]*>", "\n");
        s = s.replaceAll("(?s)<!--.*?-->", "");
        // img：只留 src（优先 src，其次 data-src / data-original）
        Matcher im = Pattern.compile("(?i)<img[^>]*?(?:src|data-src|data-original)\\s*=\\s*['\"]([^'\">]+)['\"][^>]*>").matcher(s);
        StringBuffer ib = new StringBuffer();
        while (im.find()) {
            im.appendReplacement(ib, Matcher.quoteReplacement("<img src=\"" + im.group(1) + "\">"));
        }
        im.appendTail(ib);
        s = ib.toString();
        s = s.replaceAll("(?i)</?(?!img)[a-zA-Z]+(?=[ >])[^<>]*>", "");
        s = s.replaceAll("\\s*\\n+\\s*", "\n　　");
        s = s.replaceAll("^[\\n\\s]+", "　　");
        s = s.replaceAll("[\\n\\s]+$", "");
        return s;
    }

    public static class JsJava {
        private JsContext ctx;
        public JsJava(JsContext c) { ctx = c; }

        private ReadSource src() {
            return ctx == null ? null : ctx.src;
        }

        // ---------------- 网络 ----------------
        // 失败语义（fix48 定为 Legado 的 (a) 方案）：ajax 失败返回 "" 且不抛错，
        // connect 失败返回 code 为 0 的 JsResponse（body 为 ""）。
        // fetchWithMeta 在 HTTP >=400 时不抛错（返回真实 code + 错误体），
        // 只在 IO 异常（超时/断网/DNS 等）时抛错：ajax 按 code 判断失败
        // （非 2xx 即 ""），connect/get/head/post 按 catch 判断失败（code 0）。
        // timeout 单位毫秒，直接透传给 fetch/fetchWithMeta，不做换算；
        // Legado 的 Jsoup 默认 30000ms，咱们的 fetch 默认读超时 60s，
        // timeout<=0 时用默认 60s（ReadEngine 的约定）。

        /** timeout（毫秒）钳到 int；<=0 原样传（fetch 侧用默认）。 */
        private static int timeoutInt(long timeout) {
            if (timeout <= 0) return (int) timeout;
            if (timeout > Integer.MAX_VALUE) return Integer.MAX_VALUE;
            return (int) timeout;
        }

        public String ajax(String url) throws Exception {
            return ajax(url, -1);
        }

        public String ajax(String url, long timeout) throws Exception {
            ReadSource s = src();
            if (s == null) throw new Exception("java.ajax：没有当前书源");
            try {
                ReadEngine.FetchResult fr;
                if (timeout > 0) {
                    fr = ReadEngine.fetchWithMeta(s, url, "", 1, true, timeoutInt(timeout));
                } else {
                    fr = ReadEngine.fetchWithMeta(s, url, "", 1);
                }
                // (a) 方案：HTTP 失败（非 2xx）返回 ""，不抛错、不返回错误体。
                if (fr == null || fr.code < 200 || fr.code >= 400) return "";
                return fr.text == null ? "" : fr.text;
            } catch (Throwable t) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading js ajax fail url=" + url + " err=" + t);
                return "";
            }
        }

        public String ajax(Object url) throws Exception {
            if (url instanceof List) {
                List<?> l = (List<?>) url;
                return ajax(l.isEmpty() ? "" : String.valueOf(l.get(0)));
            }
            if (url instanceof NativeArray) {
                NativeArray a = (NativeArray) url;
                return ajax(a.getLength() == 0 ? "" : String.valueOf(a.get(0, a)));
            }
            return ajax(String.valueOf(url));
        }

        public String ajax(Object url, long timeout) throws Exception {
            if (url instanceof List) {
                List<?> l = (List<?>) url;
                return ajax(l.isEmpty() ? "" : String.valueOf(l.get(0)), timeout);
            }
            if (url instanceof NativeArray) {
                NativeArray a = (NativeArray) url;
                return ajax(a.getLength() == 0 ? "" : String.valueOf(a.get(0, a)), timeout);
            }
            return ajax(String.valueOf(url), timeout);
        }

        public JsResponse connect(String url) throws Exception {
            return connectImpl(url, null, -1);
        }

        public JsResponse connect(String url, String headerJson) throws Exception {
            return connectImpl(url, headerJson, -1);
        }

        /** Legado 的 header 是 Map；JS 传对象时走这个重载（String 重载只接字符串）。 */
        public JsResponse connect(String url, Object headers) throws Exception {
            return connectImpl(url, headers, -1);
        }

        /** 带 timeout 的重载（毫秒，直接透传给 fetchWithMeta）。 */
        public JsResponse connect(String url, String headerJson, long timeout) throws Exception {
            return connectImpl(url, headerJson, timeout);
        }

        public JsResponse connect(String url, Object headers, long timeout) throws Exception {
            return connectImpl(url, headers, timeout);
        }

        private JsResponse connectImpl(String url, Object headers, long timeout) throws Exception {
            ReadSource s = src();
            if (s == null) throw new Exception("java.connect：没有当前书源");
            try {
                // 单次请求头拼进 URL 选项 JSON 的 "headers" 键，fetch 读它后生效。
                String spec = mergeHeadersIntoSpec(url == null ? "" : url, headersFromObject(headers));
                ReadEngine.FetchResult fr;
                if (timeout > 0) {
                    fr = ReadEngine.fetchWithMeta(s, spec, "", 1, true, timeoutInt(timeout));
                } else {
                    fr = ReadEngine.fetchWithMeta(s, spec, "", 1);
                }
                JsResponse r = new JsResponse();
                r.body = fr.text == null ? "" : fr.text;
                r.url = (fr.finalUrl == null || fr.finalUrl.length() == 0) ? (url == null ? "" : url) : fr.finalUrl;
                r.code = fr.code;
                if (fr.headers != null) r.headers = fr.headers;
                return r;
            } catch (Throwable t) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading js connect fail url=" + url + " err=" + t);
                JsResponse r = new JsResponse();
                r.body = "";
                r.url = url == null ? "" : url;
                r.code = 0;
                r.message = String.valueOf(t);
                return r;
            }
        }

        /**
         * 把单次请求头并进 URL 选项 JSON（URL 自带 ,{...} 时也生效，不丢头；
         * 没有选项时追加一个 {"headers": {...}}）。解析失败原样返回 spec。
         */
        private static String mergeHeadersIntoSpec(String spec, Map<String, String> hm) {
            if (hm == null || hm.isEmpty()) return spec;
            int idx = spec.indexOf(",{");
            if (idx < 0) {
                return spec + ",{\"headers\":" + new JSONObject(hm).toString() + "}";
            }
            try {
                String urlPart = spec.substring(0, idx);
                JSONObject opt = new JSONObject(spec.substring(idx + 1));
                JSONObject headers = opt.optJSONObject("headers");
                if (headers == null) headers = new JSONObject();
                for (Map.Entry<String, String> e : hm.entrySet()) headers.put(e.getKey(), e.getValue());
                opt.put("headers", headers);
                return urlPart + "," + opt.toString();
            } catch (Throwable ignored) {
                return spec;
            }
        }

        /**
         * java.get/head/post：Legado 走 Jsoup、followRedirects(false)，返回
         * 带 statusCode()/header(name)/headers()/cookies()/body()/url() 的响应。
         * get/head 走 ReadEngine.fetchNoRedirect（不跟随重定向，真实状态码/
         * 响应头/cookies，可取 Location 拦截重定向；带 timeout 的重载走
         * fetchWithMeta(..., followRedirects=false, timeout)，因
         * fetchNoRedirect 没有超时参数）；post 走 ReadEngine.fetchWithMeta
         * （跟随重定向，真实状态码/响应头）。headers 已拼进 URL 选项 JSON
         * 的 "headers" 键，fetch 读它后即生效。
         */
        public JsHttpResponse get(String url, Object headers) throws Exception {
            return fetchHttp(url, "GET", null, headers, -1);
        }

        public JsHttpResponse get(String url, Object headers, long timeout) throws Exception {
            return fetchHttp(url, "GET", null, headers, timeout);
        }

        public JsHttpResponse head(String url) throws Exception {
            return head(url, null);
        }

        public JsHttpResponse head(String url, Object headers) throws Exception {
            return fetchHttp(url, "HEAD", null, headers, -1);
        }

        public JsHttpResponse head(String url, Object headers, long timeout) throws Exception {
            return fetchHttp(url, "HEAD", null, headers, timeout);
        }

        public JsHttpResponse post(String url, String body) throws Exception {
            return fetchHttp(url, "POST", body, null, -1);
        }

        public JsHttpResponse post(String url, String body, Object headers) throws Exception {
            return fetchHttp(url, "POST", body, headers, -1);
        }

        public JsHttpResponse post(String url, String body, Object headers, long timeout) throws Exception {
            return fetchHttp(url, "POST", body, headers, timeout);
        }

        private JsHttpResponse fetchHttp(String url, String method, String body, Object headers, long timeout) throws Exception {
            ReadSource s = src();
            if (s == null) throw new Exception("java." + method.toLowerCase() + "：没有当前书源");
            String spec = url == null ? "" : url;
            Map<String, String> hm = headersFromObject(headers);
            // URL 选项 JSON 由 fetch 切分（",{"）；URL 自带选项时不再追加，
            // 否则会破坏原有选项的解析。
            if (!spec.contains(",{") && ("POST".equals(method) || "HEAD".equals(method) || (hm != null && !hm.isEmpty()))) {
                StringBuilder opt = new StringBuilder("{");
                opt.append("\"method\":").append(JSONObject.quote(method));
                if (body != null) opt.append(",\"body\":").append(JSONObject.quote(body));
                opt.append("}");
                spec = spec + "," + opt.toString();
            } else if ("POST".equals(method) && body != null) {
                spec = spec + ",{\"method\":\"POST\",\"body\":" + JSONObject.quote(body) + "}";
            }
            spec = mergeHeadersIntoSpec(spec, hm);
            try {
                // get/head 不跟随重定向（Legado followRedirects(false)，用来拦截
                // 重定向取 Location）：无 timeout 时走 ReadEngine.fetchNoRedirect
                // 拿真实状态码/响应头/cookies；带 timeout 时走 fetchWithMeta
                // (followRedirects=false)，因 fetchNoRedirect 没有超时参数。
                // post 跟随重定向，走 fetchWithMeta 拿真实状态码/响应头。
                if (("GET".equals(method) || "HEAD".equals(method)) && timeout <= 0) {
                    ReadEngine.FetchResult fr = ReadEngine.fetchNoRedirect(s, url, method, hm);
                    String furl = (fr.finalUrl == null || fr.finalUrl.length() == 0) ? (url == null ? "" : url) : fr.finalUrl;
                    return new JsHttpResponse(fr.text, furl, fr.code, fr.headers, fr.cookies);
                }
                ReadEngine.FetchResult fr;
                if ("GET".equals(method) || "HEAD".equals(method)) {
                    fr = ReadEngine.fetchWithMeta(s, spec, "", 0, false, timeoutInt(timeout));
                } else if (timeout > 0) {
                    fr = ReadEngine.fetchWithMeta(s, spec, "", 1, true, timeoutInt(timeout));
                } else {
                    fr = ReadEngine.fetchWithMeta(s, spec, "", 1);
                }
                String furl = (fr.finalUrl == null || fr.finalUrl.length() == 0) ? (url == null ? "" : url) : fr.finalUrl;
                return new JsHttpResponse(fr.text, furl, fr.code, fr.headers, fr.cookies);
            } catch (Throwable t) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading js " + method + " fail url=" + url + " err=" + t);
                JsHttpResponse r = new JsHttpResponse();
                r.body = "";
                r.url = url == null ? "" : url;
                r.code = 0;
                r.message = String.valueOf(t);
                return r;
            }
        }

        /**
         * headers 参数归一化：JS 对象（NativeObject）/ Java Map / JSON 字符串 /
         * "Key: Value" 多行文本 → Map；解析失败返回 null（不抛错）。
         */
        static Map<String, String> headersFromObject(Object headers) {
            if (headers == null) return null;
            try {
                if (headers instanceof Map) {
                    Map<String, String> out = new HashMap<String, String>();
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) headers).entrySet()) {
                        if (e.getKey() != null) out.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
                    }
                    return out;
                }
                if (headers instanceof NativeObject) {
                    NativeObject o = (NativeObject) headers;
                    Map<String, String> out = new HashMap<String, String>();
                    Object[] ids = o.getIds();
                    for (int i = 0; i < ids.length; i++) {
                        Object v = o.get(ids[i].toString(), o);
                        out.put(String.valueOf(ids[i]), v == null ? "" : String.valueOf(v));
                    }
                    return out;
                }
                if (headers instanceof String) {
                    String h = ((String) headers).trim();
                    if (h.length() == 0) return null;
                    if (h.startsWith("{")) {
                        JSONObject jo = new JSONObject(h);
                        Map<String, String> out = new HashMap<String, String>();
                        java.util.Iterator<String> it = jo.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            out.put(k, jo.optString(k, ""));
                        }
                        return out;
                    }
                    Map<String, String> out = new HashMap<String, String>();
                    String[] lines = h.split("\n");
                    for (int i = 0; i < lines.length; i++) {
                        int c = lines[i].indexOf(':');
                        if (c > 0) out.put(lines[i].substring(0, c).trim(), lines[i].substring(c + 1).trim());
                    }
                    return out.isEmpty() ? null : out;
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        // ---------------- 变量 ----------------

        public void put(String key, String value) {
            putVarChain(ctx, key, value);
        }

        public String get(String key) {
            return getVarChain(ctx, key);
        }

        // ---------------- Cookie ----------------

        /**
         * java.getCookie(tag[, key])：tag 是书源 key 时取该源域名下的 Cookie。
         * 实现方式：tag 等于当前书源的 bookSourceUrl 时用该源地址去查；
         * 其他 tag 直接当 URL（ReadCookieStore 按域名取）。
         */
        public String getCookie(String tag) {
            return getCookie(tag, null);
        }

        public String getCookie(String tag, String key) {
            if (tag == null) return "";
            String url = tag;
            ReadSource s = src();
            if (s != null && tag.equals(s.url)) url = s.url;
            try {
                if (key != null) return ReadCookieStore.getKey(url, key);
                return ReadCookieStore.getCookie(url);
            } catch (Throwable ignored) {
                return "";
            }
        }

        // ---------------- 日志 / 提示 ----------------

        /** 写 SpiderLog 并返回 msg 本身，可内联在表达式里。 */
        public Object log(Object msg) {
            return logStatic(msg);
        }

        public void logType(Object any) {
            logTypeStatic(any);
        }

        /** 无 Activity/Context 时只记日志；调过 setAppContext 后走系统 Toast。 */
        public void toast(Object msg) {
            showToast(msg, false);
        }

        public void longToast(Object msg) {
            showToast(msg, true);
        }

        private void showToast(Object msg, final boolean longToast) {
            String s = msg == null ? "" : String.valueOf(msg);
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading js toast: " + s);
            final android.content.Context c = APP_CTX;
            if (c == null) return;
            final String text = s;
            try {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        try {
                            android.widget.Toast.makeText(c, text,
                                    longToast ? android.widget.Toast.LENGTH_LONG : android.widget.Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
        }

        // ---------------- 加解密 / 签名 ----------------

        public JsSymmetricCrypto createSymmetricCrypto(String transformation, String key) throws Exception {
            return createSymmetricCrypto(transformation, key == null ? null : key.getBytes("UTF-8"), null);
        }

        public JsSymmetricCrypto createSymmetricCrypto(String transformation, String key, String iv) throws Exception {
            return createSymmetricCrypto(transformation,
                    key == null ? null : key.getBytes("UTF-8"),
                    iv == null ? null : iv.getBytes("UTF-8"));
        }

        public JsSymmetricCrypto createSymmetricCrypto(String transformation, byte[] key) throws Exception {
            return new JsSymmetricCrypto(transformation, key, null);
        }

        public JsSymmetricCrypto createSymmetricCrypto(String transformation, byte[] key, byte[] iv) throws Exception {
            return new JsSymmetricCrypto(transformation, key, iv);
        }

        /** 纯 java.security 实现，见 JsAsymmetricCrypto（先 setPublicKey/setPrivateKey 再加解密）。 */
        public JsAsymmetricCrypto createAsymmetricCrypto(String transformation) {
            return new JsAsymmetricCrypto(transformation);
        }

        /** 纯 java.security.Signature 实现，见 JsSign（先 setPrivateKey/setPublicKey 再签名/验签）。 */
        public JsSign createSign(String algorithm) {
            return new JsSign(algorithm);
        }

        public String digestHex(String data, String algorithm) throws Exception {
            return digestHexStatic(data, algorithm);
        }

        public String digestBase64Str(String data, String algorithm) throws Exception {
            return digestBase64Static(data, algorithm);
        }

        public String HMacHex(String data, String algorithm, String key) throws Exception {
            return hmacHexStatic(data, algorithm, key);
        }

        public String HMacBase64(String data, String algorithm, String key) throws Exception {
            return hmacBase64Static(data, algorithm, key);
        }

        // 废弃但常用的 aes/des/3des 包装，内部转调 createSymmetricCrypto。
        // transformation 为空时默认 AES/CBC/PKCS5Padding（des 用 DES/...，
        // 3des 用 DESede/...）；缺 iv 且模式不是 ECB 时用全零 iv。
        private JsSymmetricCrypto legacyCrypto(String transformation, String key, String iv, String defAlgo) throws Exception {
            String t = (transformation == null || transformation.trim().length() == 0)
                    ? defAlgo + "/CBC/PKCS5Padding" : transformation.trim();
            return createSymmetricCrypto(t, key, iv);
        }

        public String aesDecodeToString(String str, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").decryptStr(str);
        }
        public String aesDecodeToString(String str, String key) throws Exception {
            return legacyCrypto(null, key, null, "AES").decryptStr(str);
        }
        public byte[] aesDecodeToByteArray(String str, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").decrypt(str);
        }
        public String aesBase64DecodeToString(String str, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").decryptStr(str);
        }
        public byte[] aesBase64DecodeToByteArray(String str, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").decrypt(str);
        }
        public String aesDecodeArgsBase64Str(String data, String key, String mode, String padding, String iv) throws Exception {
            byte[] kb = base64DecodeBytes(key, android.util.Base64.NO_WRAP);
            byte[] ib = base64DecodeBytes(iv, android.util.Base64.NO_WRAP);
            return new JsSymmetricCrypto("AES/" + mode + "/" + padding, kb, ib).decryptStr(data);
        }
        // 注意：Legado 原版的 aesEncodeToString 内部误写成了 decryptStr(data)
        // （copy-paste bug，见 JsEncodeUtils.kt）；这里按函数本意实现加密，
        // 不复刻那个 bug。
        public String aesEncodeToString(String data, String key, String transformation, String iv) throws Exception {
            return new String(legacyCrypto(transformation, key, iv, "AES").encrypt(data), "UTF-8");
        }
        public byte[] aesEncodeToByteArray(String data, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").encrypt(data);
        }
        public String aesEncodeToBase64String(String data, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").encryptBase64(data);
        }
        public String aesEncodeToBase64String(String data, String key) throws Exception {
            return legacyCrypto(null, key, null, "AES").encryptBase64(data);
        }
        public byte[] aesEncodeToBase64ByteArray(String data, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "AES").encryptBase64(data).getBytes("UTF-8");
        }
        public String aesEncodeArgsBase64Str(String data, String key, String mode, String padding, String iv) throws Exception {
            // Legado 原版这里 key/iv 直接当字符串用（与 decode 侧不对称），照原样。
            return createSymmetricCrypto("AES/" + mode + "/" + padding, key, iv).encryptBase64(data);
        }

        public String desDecodeToString(String data, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "DES").decryptStr(data);
        }
        public String desDecodeToString(String data, String key) throws Exception {
            return legacyCrypto(null, key, null, "DES").decryptStr(data);
        }
        public String desBase64DecodeToString(String data, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "DES").decryptStr(data);
        }
        public String desEncodeToString(String data, String key, String transformation, String iv) throws Exception {
            return new String(legacyCrypto(transformation, key, iv, "DES").encrypt(data), "UTF-8");
        }
        public String desEncodeToBase64String(String data, String key, String transformation, String iv) throws Exception {
            return legacyCrypto(transformation, key, iv, "DES").encryptBase64(data);
        }
        public String desEncodeToBase64String(String data, String key) throws Exception {
            return legacyCrypto(null, key, null, "DES").encryptBase64(data);
        }

        public String tripleDESDecodeStr(String data, String key, String mode, String padding, String iv) throws Exception {
            return createSymmetricCrypto("DESede/" + mode + "/" + padding, key, iv).decryptStr(data);
        }
        public String tripleDESDecodeStr(String data, String key) throws Exception {
            return legacyCrypto(null, key, null, "DESede").decryptStr(data);
        }
        public String tripleDESDecodeArgsBase64Str(String data, String key, String mode, String padding, String iv) throws Exception {
            byte[] kb = base64DecodeBytes(key, android.util.Base64.NO_WRAP);
            byte[] ib = iv == null ? null : iv.getBytes("UTF-8");
            return new JsSymmetricCrypto("DESede/" + mode + "/" + padding, kb, ib).decryptStr(data);
        }
        public String tripleDESEncodeBase64Str(String data, String key, String mode, String padding, String iv) throws Exception {
            return createSymmetricCrypto("DESede/" + mode + "/" + padding, key, iv).encryptBase64(data);
        }
        public String tripleDESEncodeBase64Str(String data, String key) throws Exception {
            return legacyCrypto(null, key, null, "DESede").encryptBase64(data);
        }
        public String tripleDESEncodeArgsBase64Str(String data, String key, String mode, String padding, String iv) throws Exception {
            byte[] kb = base64DecodeBytes(key, android.util.Base64.NO_WRAP);
            byte[] ib = iv == null ? null : iv.getBytes("UTF-8");
            return new JsSymmetricCrypto("DESede/" + mode + "/" + padding, kb, ib).encryptBase64(data);
        }

        // ---------------- 编码 ----------------

        public String base64Encode(String s) {
            if (s == null) return "";
            try {
                return android.util.Base64.encodeToString(s.getBytes("UTF-8"), android.util.Base64.NO_WRAP);
            } catch (Throwable t) { return ""; }
        }

        public String base64Encode(String s, int flags) {
            if (s == null) return "";
            try {
                return android.util.Base64.encodeToString(s.getBytes("UTF-8"), flags);
            } catch (Throwable t) { return ""; }
        }

        public String base64Decode(String s) {
            if (s == null) return "";
            try {
                return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), "UTF-8");
            } catch (Throwable t) { return ""; }
        }

        public String base64Decode(String s, String charset) {
            if (s == null) return "";
            try {
                return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), charset);
            } catch (Throwable t) { return ""; }
        }

        public String base64Decode(String s, int flags) {
            if (s == null) return "";
            try {
                return new String(android.util.Base64.decode(s, flags), "UTF-8");
            } catch (Throwable t) { return ""; }
        }

        public byte[] base64DecodeToByteArray(String str) {
            return base64DecodeBytes(str, 0);
        }

        public byte[] base64DecodeToByteArray(String str, int flags) {
            return base64DecodeBytes(str, flags);
        }

        public String hexEncodeToString(String utf8) {
            if (utf8 == null) return "";
            try {
                return bytesToHex(utf8.getBytes("UTF-8"));
            } catch (Throwable t) { return ""; }
        }

        public String hexDecodeToString(String hex) {
            if (hex == null) return "";
            try {
                return new String(hexToBytes(hex), "UTF-8");
            } catch (Throwable t) { return ""; }
        }

        public byte[] hexDecodeToByteArray(String hex) {
            if (hex == null) return new byte[0];
            return hexToBytes(hex);
        }

        /** 旧名别名（Legado 里不存在，留作兼容）。 */
        public String hexEncode(String s) {
            return hexEncodeToString(s);
        }

        /** 旧名别名（Legado 里不存在，留作兼容）。 */
        public String hexDecode(String hex) {
            return hexDecodeToString(hex);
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
                String full = bytesToHex(b);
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

        public String encodeURI(String s, String enc) {
            if (s == null) return "";
            try { return URLEncoder.encode(s, enc); } catch (Throwable t) { return s; }
        }

        // ---------------- 时间 ----------------

        /** Legado AppConst.dateFormat：yyyy/MM/dd HH:mm。 */
        public String timeFormat(long time) {
            try {
                return new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(new Date(time));
            } catch (Throwable t) { return ""; }
        }

        /**
         * Legado：SimpleTimeZone(sh, "UTC")，sh 是毫秒偏移（构造器参数即
         * rawOffset 毫秒）。风险点：若书源传的是小时数（如 8），按毫秒算
         * 几乎等于 UTC，与书源期望的 UTC+8 不符；主流 Legado 书源传的是
         * 毫秒（如东八区 28800000），这里按 Legado 原样实现。
         */
        public String timeFormatUTC(long time, String format, int sh) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(format, Locale.getDefault());
                f.setTimeZone(new java.util.SimpleTimeZone(sh, "UTC"));
                return f.format(new Date(time));
            } catch (Throwable t) { return ""; }
        }

        // ---------------- 小工具 ----------------

        public JsURL toURL(String url) throws Exception {
            return new JsURL(url);
        }

        public JsURL toURL(String url, String baseUrl) throws Exception {
            return new JsURL(url, baseUrl);
        }

        public String toNumChapter(String s) {
            return toNumChapterStatic(s);
        }

        public String htmlFormat(String str) {
            return htmlFormatStatic(str);
        }

        public String t2s(String text) {
            return t2sStatic(text);
        }

        public String s2t(String text) {
            return s2tStatic(text);
        }

        public byte[] strToBytes(String str) {
            if (str == null) return new byte[0];
            try { return str.getBytes("UTF-8"); } catch (Throwable t) { return new byte[0]; }
        }

        public byte[] strToBytes(String str, String charset) {
            if (str == null) return new byte[0];
            try { return str.getBytes(charset); } catch (Throwable t) { return strToBytes(str); }
        }

        public String bytesToStr(byte[] bytes) {
            if (bytes == null) return "";
            try { return new String(bytes, "UTF-8"); } catch (Throwable t) { return ""; }
        }

        public String bytesToStr(byte[] bytes, String charset) {
            if (bytes == null) return "";
            try { return new String(bytes, charset); } catch (Throwable t) { return bytesToStr(bytes); }
        }

        /** 桌面 Chrome UA 常量（与 ReadEngine 的默认 UA 同款 Chrome 128）。 */
        public String getWebViewUA() {
            return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";
        }

        public JsSource getSource() {
            ReadSource s = src();
            if (s == null) return null;
            return new JsSource(s, ctx);
        }

        /** Legado BookSource.getTag() 返回书源名。 */
        public String getTag() {
            ReadSource s = src();
            if (s == null) return "";
            return s.name == null ? "" : s.name;
        }
    }

    /**
     * replaceRegex 的 @js: 替换里用的轻量 java（Legado RegexJsExtensions）：
     * 只有 log/logType/t2s/s2t/get/put + 加解密（JsEncodeUtils），没有
     * ajax/connect 等网络方法。get/put 走与 JsJava 同一条变量链。
     */
    public static class RegexJsBridge {
        private JsContext ctx;
        public RegexJsBridge(JsContext c) { ctx = c; }

        public Object log(Object msg) {
            return logStatic(msg);
        }
        public void logType(Object any) {
            logTypeStatic(any);
        }
        public String t2s(String text) {
            return t2sStatic(text);
        }
        public String s2t(String text) {
            return s2tStatic(text);
        }
        public void put(String key, String value) {
            putVarChain(ctx, key, value);
        }
        public String get(String key) {
            return getVarChain(ctx, key);
        }
        public JsSymmetricCrypto createSymmetricCrypto(String transformation, String key) throws Exception {
            return new JsSymmetricCrypto(transformation, key == null ? null : key.getBytes("UTF-8"), null);
        }
        public JsSymmetricCrypto createSymmetricCrypto(String transformation, String key, String iv) throws Exception {
            return new JsSymmetricCrypto(transformation,
                    key == null ? null : key.getBytes("UTF-8"),
                    iv == null ? null : iv.getBytes("UTF-8"));
        }
        public JsSymmetricCrypto createSymmetricCrypto(String transformation, byte[] key, byte[] iv) throws Exception {
            return new JsSymmetricCrypto(transformation, key, iv);
        }
        public JsAsymmetricCrypto createAsymmetricCrypto(String transformation) {
            return new JsAsymmetricCrypto(transformation);
        }
        public JsSign createSign(String algorithm) {
            return new JsSign(algorithm);
        }
        public String digestHex(String data, String algorithm) throws Exception {
            return digestHexStatic(data, algorithm);
        }
        public String digestBase64Str(String data, String algorithm) throws Exception {
            return digestBase64Static(data, algorithm);
        }
        public String HMacHex(String data, String algorithm, String key) throws Exception {
            return hmacHexStatic(data, algorithm, key);
        }
        public String HMacBase64(String data, String algorithm, String key) throws Exception {
            return hmacBase64Static(data, algorithm, key);
        }
        public String md5Encode(String s) {
            if (s == null) return "";
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                return bytesToHex(md.digest(s.getBytes("UTF-8")));
            } catch (Throwable t) { return ""; }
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
        public String hexEncodeToString(String utf8) {
            if (utf8 == null) return "";
            try { return bytesToHex(utf8.getBytes("UTF-8")); } catch (Throwable t) { return ""; }
        }
        public String hexDecodeToString(String hex) {
            if (hex == null) return "";
            try { return new String(hexToBytes(hex), "UTF-8"); } catch (Throwable t) { return ""; }
        }
    }

    /**
     * cookie 绑定：接到 ReadCookieStore（真实现，全部静态、永不抛异常）。
     * getCookie/getKey/setCookie/replaceCookie/removeCookie/clear 都是
     * ReadCookieStore 的同名方法；cookieToMap/mapToCookie 是本类的小解析
     * （"k=v; k2=v2" 与 Map 互转）。
     */
    public static class JsCookie {
        public String getCookie(String url) {
            try { return ReadCookieStore.getCookie(url); } catch (Throwable ignored) { return ""; }
        }
        public String getKey(String url, String key) {
            try { return ReadCookieStore.getKey(url, key); } catch (Throwable ignored) { return ""; }
        }
        public void setCookie(String url, String cookie) {
            try { ReadCookieStore.setCookie(url, cookie); } catch (Throwable ignored) { }
        }
        public void replaceCookie(String url, String cookie) {
            try { ReadCookieStore.replaceCookie(url, cookie); } catch (Throwable ignored) { }
        }
        public void removeCookie(String url) {
            try { ReadCookieStore.removeCookie(url); } catch (Throwable ignored) { }
        }
        public void removeCookie(String url, String key) {
            try { ReadCookieStore.removeCookie(url, key); } catch (Throwable ignored) { }
        }
        public void clearCookie() {
            try { ReadCookieStore.clear(); } catch (Throwable ignored) { }
        }
        public void clear() {
            clearCookie();
        }
        public Map<String, String> cookieToMap(String cookie) {
            Map<String, String> out = new HashMap<String, String>();
            if (cookie == null) return out;
            String[] parts = cookie.split(";");
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i].trim();
                int e = p.indexOf('=');
                if (e > 0) out.put(p.substring(0, e).trim(), p.substring(e + 1).trim());
            }
            return out;
        }
        public String mapToCookie(Object map) {
            if (map == null) return "";
            if (map instanceof String) return (String) map;
            Map<String, String> m = null;
            if (map instanceof Map) {
                m = new HashMap<String, String>();
                for (Map.Entry<?, ?> e : ((Map<?, ?>) map).entrySet()) {
                    if (e.getKey() != null) m.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
                }
            } else if (map instanceof NativeObject) {
                NativeObject o = (NativeObject) map;
                m = new HashMap<String, String>();
                Object[] ids = o.getIds();
                for (int i = 0; i < ids.length; i++) {
                    Object v = o.get(ids[i].toString(), o);
                    m.put(String.valueOf(ids[i]), v == null ? "" : String.valueOf(v));
                }
            } else {
                return String.valueOf(map);
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append("=").append(e.getValue());
            }
            return sb.toString();
        }
    }

    /**
     * source 对象：Legado 里 source 是 BaseSource，而 BaseSource extends
     * JsExtensions，所以 source.ajax / source.log / source.md5Encode /
     * source.base64Encode / source.getCookie 等全部合法。这里让 JsSource
     * 直接继承 JsJava，全部方法自然委托；再补 source 专属方法。
     */
    public static class JsSource extends JsJava {
        private ReadSource src;
        public JsSource(ReadSource s) {
            super(s == null ? null : new JsContext(s, null, null));
            src = s;
        }
        public JsSource(ReadSource s, JsContext c) {
            super(c);
            src = s;
        }
        public String getKey() { return src == null ? "" : src.url; }
        public String getBookSourceUrl() { return src == null ? "" : src.url; }
        public String getBookSourceName() { return src == null ? "" : src.name; }
        public String getBookSourceGroup() { return src == null ? "" : src.group; }
        public String getLoginUrl() { return src == null ? "" : src.loginUrl; }
        /** source.get/put 只读写书源级变量（Legado BaseSource.get/put 落盘，
         * 键 v_<sourceKey>_<key>，见 putSourceVar）。 */
        public String get(String key) {
            return getSourceVar(src == null ? "" : src.url, key);
        }
        public void put(String key, String value) {
            putSourceVar(src == null ? "" : src.url, key, value);
        }
        public String getLoginHeader() {
            // 登录态：先看 putLoginHeader 存的，再看书源变量里的 loginHeader，
            // 没有就返回书源 header 字段（旧版行为）。
            String k = src == null ? "" : src.url;
            String v = LOGIN_HEADERS.get(k);
            if (v != null && v.length() > 0) return v;
            String v2 = get("loginHeader");
            if (v2.length() > 0) return v2;
            return src == null ? "" : src.header;
        }
        public void putLoginHeader(String header) {
            if (src == null) return;
            if (header == null) header = "";
            LOGIN_HEADERS.put(src.url, header);
            try {
                JSONObject jo = new JSONObject(header);
                String cookie = jo.optString("Cookie", "");
                if (cookie.length() == 0) cookie = jo.optString("cookie", "");
                if (cookie.length() > 0) ReadCookieStore.replaceCookie(src.url, cookie);
            } catch (Throwable ignored) {
            }
        }
        public void removeLoginHeader() {
            if (src == null) return;
            LOGIN_HEADERS.remove(src.url);
            try { ReadCookieStore.removeCookie(src.url); } catch (Throwable ignored) { }
        }
        /**
         * getLoginInfo/putLoginInfo：按 Legado BaseSource——androidId 前 16
         * 字节作 AES key（ECB/PKCS5Padding，与 SymmetricCryptoAndroid("AES",
         * key) 一致，无 IV；androidId 不足 16 字节补零），密文存
         * SharedPreferences "reading_login_info"，按源 key（bookSourceUrl）
         * 分。没设 ApplicationContext 或 androidId 取不到时返回 null/false
         * 并记日志（不抛错）；解密失败返回 null。账号内容本身不记日志。
         */
        public String getLoginInfo() {
            if (src == null) return null;
            android.content.Context ctx = APP_CTX;
            if (ctx == null) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading getLoginInfo：未设 ApplicationContext，返回 null");
                return null;
            }
            try {
                String enc = ctx.getSharedPreferences(PREFS_LOGIN_INFO, android.content.Context.MODE_PRIVATE)
                        .getString(src.url, null);
                if (enc == null || enc.length() == 0) return null;
                byte[] key = loginInfoKey(ctx);
                if (key == null) return null;
                return new JsSymmetricCrypto("AES", key, null).decryptStr(enc);
            } catch (Throwable t) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading getLoginInfo fail err=" + t);
                return null;
            }
        }
        public boolean putLoginInfo(String info) {
            if (src == null) return false;
            android.content.Context ctx = APP_CTX;
            if (ctx == null) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading putLoginInfo：未设 ApplicationContext，返回 false");
                return false;
            }
            try {
                byte[] key = loginInfoKey(ctx);
                if (key == null) return false;
                String enc = new JsSymmetricCrypto("AES", key, null).encryptBase64(info == null ? "" : info);
                ctx.getSharedPreferences(PREFS_LOGIN_INFO, android.content.Context.MODE_PRIVATE)
                        .edit().putString(src.url, enc).apply();
                return true;
            } catch (Throwable t) {
                com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading putLoginInfo fail err=" + t);
                return false;
            }
        }
        public void removeLoginInfo() {
            if (src == null) return;
            try {
                android.content.Context ctx = APP_CTX;
                if (ctx == null) return;
                ctx.getSharedPreferences(PREFS_LOGIN_INFO, android.content.Context.MODE_PRIVATE)
                        .edit().remove(src.url).apply();
            } catch (Throwable ignored) {
            }
        }
        public String getHeader() { return src == null ? "" : src.header; }
        public String getLoginCheckJs() { return src == null ? "" : src.loginCheckJs; }
        public String getJsLib() { return src == null ? "" : src.jsLib; }
        public String getConcurrentRate() { return src == null ? "" : src.concurrentRate; }
        public boolean isEnabledCookieJar() { return src == null ? true : src.enabledCookieJar; }
        /** Legado BookSource.getTag() 返回书源名。 */
        public String getTag() { return src == null ? "" : src.name; }
        public JsSource getSource() { return this; }

        /** 整段自定义变量（注意：这是整段变量字符串，不是 put(key, value)）。 */
        public String getVariable() {
            if (src == null) return "";
            String v = SOURCE_VAR_STR.get(src.url);
            return v == null ? "" : v;
        }
        public void putVariable(String variable) {
            if (src == null) return;
            if (variable == null) SOURCE_VAR_STR.remove(src.url);
            else SOURCE_VAR_STR.put(src.url, variable);
        }
        public void setVariable(String variable) {
            putVariable(variable);
        }
        /**
         * 咱们没有发现缓存（exploreCategories 每次现算），没有东西可清；
         * no-op 返回 true 并记日志，不假装清了什么。
         */
        public boolean refreshExplore() {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading refreshExplore：无发现缓存可清（每次现算），no-op");
            return true;
        }
        /** 清掉本源 jsLib 的共享 scope，下次 eval 重新执行 jsLib。 */
        public void refreshJSLib() {
            if (src != null) removeJsLibScope(src.jsLib);
        }
        /** 只存起来，不做限流（限流是引擎批次的事）。 */
        public void putConcurrent(String value) {
            if (src == null) return;
            CONCURRENT_VARS.put(src.url, value == null ? "" : value);
        }

        /** Legado BaseSource.getLoginJs()：剥掉 @js: / <js> 前缀。 */
        public String getLoginJs() {
            if (src == null || src.loginUrl == null) return null;
            String u = src.loginUrl;
            if (u.startsWith("@js:")) return u.substring(4);
            if (u.startsWith("<js>")) {
                int end = u.lastIndexOf("</js>");
                return end > 4 ? u.substring(4, end) : u.substring(4);
            }
            return u;
        }

        /**
         * Legado BaseSource.login()：执行 loginUrl 的 JS 并调其中定义的
         * login() 函数。loginUrl 为纯 URL 时走 fetch 一次（任务约定；
         * Legado 原版是把 URL 当 JS 执行，见报告）。
         * loginCheckJs 的“每次请求后跑真实响应”语义是引擎批次的事，
         * 本批只做 source.login() 这一半。
         */
        public void login() throws Exception {
            if (src == null) return;
            String loginJs = getLoginJs();
            if (loginJs == null || loginJs.trim().length() == 0) return;
            String t = loginJs.trim();
            if (t.startsWith("http://") || t.startsWith("https://")) {
                ReadEngine.fetch(src, t, "", 1);
                return;
            }
            String js = loginJs + "\nif(typeof login=='function'){ login(); } else { throw('Function login not implements!!!'); }";
            ReadJs.eval(js, "", src.url);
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
            bookVars(book.bookUrl).put(key, value == null ? "" : value);
        }
    }

    public static class JsChapter {
        private ReadBook.ReadChapter chapter;
        public JsChapter(ReadBook.ReadChapter c) { chapter = c; }
        public String getTitle() { return chapter == null ? "" : chapter.name; }
        public String getUrl() { return chapter == null ? "" : chapter.url; }
        /** 章节级变量（与 JsBook 同机制，按章节 url 分，内存级不丢）。 */
        public String get(String key) {
            if (chapter == null || key == null) return "";
            Map<String, String> m = CHAPTER_VARS.get(chapter.url);
            if (m == null) return "";
            String v = m.get(key);
            return v == null ? "" : v;
        }
        public void put(String key, String value) {
            if (chapter == null || key == null) return;
            chapterVars(chapter.url).put(key, value == null ? "" : value);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 安全与执行
    // ---------------------------------------------------------------------------------------------

    /**
     * ClassShutter：照 Legado RhinoClassShutter 的名单抄一份。
     * 封禁 java.lang.Class/ClassLoader/Runtime/ProcessBuilder、java.io.File、
     * java.lang.reflect、org.mozilla、com.script、android.content.Context 等。
     * 注意：Legado 还对 java.lang.System 的 load/loadLibrary/exit 做了方法级
     * 拦截（ProtectedNativeJavaClass），本批只做了类级封禁，System.exit 等
     * 方法级拦截未做（见报告）。
     */
    private static class ReadJsClassShutter implements org.mozilla.javascript.ClassShutter {
        private static final String[] BLOCKED = {
            "java.lang.Class",
            "java.lang.ClassLoader",
            "java.net.URLClassLoader",
            "java.lang.Runtime",
            "java.lang.ProcessBuilder",
            "java.lang.ProcessImpl",
            "java.lang.UNIXProcess",
            "java.io.File",
            "java.io.FileDescriptor",
            "java.io.FileInputStream",
            "java.io.FileOutputStream",
            "java.io.PrintStream",
            "java.io.FileReader",
            "java.io.FileWriter",
            "java.io.PrintWriter",
            "java.io.UnixFileSystem",
            "java.io.RandomAccessFile",
            "java.io.ObjectInputStream",
            "java.io.ObjectOutputStream",
            "java.security.AccessController",
            "java.nio.file.Paths",
            "java.nio.file.Files",
            "java.nio.file.FileSystems",
            "java.util.Formatter",
            "sun.misc.Unsafe",
            "android.content.Intent",
            "android.provider.Settings",
            "android.app.ActivityThread",
            "android.app.AppGlobals",
            "android.os.Looper",
            "android.os.Process",
            "android.os.FileUtils",
            "cn.hutool.core.lang.JarClassLoader",
            "cn.hutool.core.lang.Singleton",
            "cn.hutool.core.util.RuntimeUtil",
            "cn.hutool.core.util.ClassLoaderUtil",
            "cn.hutool.core.util.ReflectUtil",
            "cn.hutool.core.util.SerializeUtil",
            "cn.hutool.core.util.ClassUtil",
            "org.mozilla.javascript.DefiningClassLoader",
            "io.legado.app.data.AppDatabase",
            "io.legado.app.data.AppDatabase_Impl",
            "io.legado.app.data.AppDatabaseKt",
            "io.legado.app.utils.ContextExtensionsKt",
            "androidx.core.content.FileProvider",
            "splitties.init.AppCtxKt",
            "okio.JvmSystemFileSystem",
            "okio.JvmFileHandle",
            "okio.NioSystemFileSystem",
            "okio.NioFileSystemFileHandle",
            "okio.Path",
            "android.system",
            "android.database",
            "androidx.sqlite.db",
            "androidx.room",
            "cn.hutool.core.io",
            "cn.hutool.core.bean",
            "cn.hutool.core.lang.reflect",
            "dalvik.system",
            "java.nio.file",
            "java.lang.reflect",
            "java.lang.invoke",
            "io.legado.app.data.dao",
            "com.script",
            "org.mozilla",
            "sun",
            "libcore",
            "android.content.Context",
        };
        public boolean visibleToScripts(String fullClassName) {
            if (fullClassName == null) return true;
            for (int i = 0; i < BLOCKED.length; i++) {
                String b = BLOCKED[i];
                if (fullClassName.equals(b) || fullClassName.startsWith(b + ".")) return false;
            }
            return true;
        }
    }

    private static class TimeoutFactory extends ContextFactory {
        private long deadlineMs;
        public TimeoutFactory(long deadlineMs) { this.deadlineMs = deadlineMs; }
        protected Context makeContext() {
            Context cx = super.makeContext();
            // 先进解释模式（optimizationLevel=-1），否则
            // setMaximumInterpreterStackDepth 会抛 IllegalStateException。
            // （1.7.13 没有 setInterpretedMode，用 setOptimizationLevel(-1)。）
            cx.setOptimizationLevel(-1);
            cx.setClassShutter(new ReadJsClassShutter());
            cx.setMaximumInterpreterStackDepth(1000);
            return cx;
        }
        // 注意：不重写 hasFeature 开 FEATURE_ENABLE_JAVA_MAP_ACCESS——
        // 那是 Rhino 1.7.14 才有的常量，1.7.13 里索引 14 是 FEATURE_V8_EXTENSIONS。
        // 实测 1.7.13 的 NativeJavaObject 本来就能用 map.key 访问 Java Map，
        // 所以不需要该 flag。
        protected void observeInstructionCount(Context cx, int instructionCount) {
            if (System.currentTimeMillis() > deadlineMs) {
                throw new RuntimeException("JS 执行超时（30 秒）");
            }
        }
    }

    private static class EvalHandle {
        Context cx;
        boolean enteredHere;
    }

    private static EvalHandle enterEval() {
        Integer d = EVAL_DEPTH.get();
        int depth = (d == null ? 0 : d.intValue()) + 1;
        if (depth > MAX_RECURSION) {
            throw new RuntimeException("JS 递归调用超过上限（10），疑似 ajax 与 URL 里的 JS 互相触发");
        }
        EVAL_DEPTH.set(Integer.valueOf(depth));
        EvalHandle h = new EvalHandle();
        Context cur = Context.getCurrentContext();
        if (cur != null) {
            // 嵌套 eval（java.ajax → fetch → URL 里 <js>/{{}} 又调 eval）：
            // 复用外层 Context，只在最外层 exit，避免把外层上下文提前弹出。
            h.cx = cur;
            h.enteredHere = false;
            return h;
        }
        long deadline = System.currentTimeMillis() + 30000;
        ContextFactory factory = new TimeoutFactory(deadline);
        h.cx = factory.enterContext();
        h.enteredHere = true;
        return h;
    }

    private static void exitEval(EvalHandle h) {
        Integer d = EVAL_DEPTH.get();
        if (d == null || d.intValue() <= 1) EVAL_DEPTH.remove();
        else EVAL_DEPTH.set(Integer.valueOf(d.intValue() - 1));
        if (h.enteredHere) {
            try { Context.exit(); } catch (Throwable ignored) { }
        }
    }

    private static Script compileCached(Context cx, String code) throws Exception {
        synchronized (SCRIPT_CACHE) {
            Script s = SCRIPT_CACHE.get(code);
            if (s != null) return s;
        }
        Script compiled = cx.compileString(code, "bookSourceJs", 1, null);
        synchronized (SCRIPT_CACHE) {
            SCRIPT_CACHE.put(code, compiled);
        }
        return compiled;
    }

    /**
     * jsLib 共享 scope：按书源 key（md5(jsLib)）缓存，执行一次，结果作原型。
     * 内联 JS 字符串形式直接执行；{名: URL} 的 JSON 形式（Legado
     * SharedJsScope 同款）：值为绝对 URL 时下载 JS 文本（磁盘缓存
     * md5(url)，15 秒超时），逐条执行；非 URL 的值 Legado 也不下载，
     * 这里跳过并记日志；下载失败跳过该条，不让整条规则失败。
     */
    private static Scriptable getSharedScope(Context cx, ReadSource src) {
        if (src == null || src.jsLib == null) return null;
        String jsLib = src.jsLib.trim();
        if (jsLib.length() == 0) return null;
        String key = md5Hex(src.jsLib);
        synchronized (SHARED_SCOPES) {
            Scriptable s = SHARED_SCOPES.get(key);
            if (s != null) return s;
        }
        boolean isJsonMap = false;
        Map<String, String> jsMap = null;
        if (jsLib.startsWith("{")) {
            try {
                JSONObject jo = new JSONObject(jsLib);
                jsMap = new LinkedHashMap<String, String>();
                java.util.Iterator<String> it = jo.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    jsMap.put(k, jo.optString(k, ""));
                }
                isJsonMap = true;
            } catch (Throwable ignored) {
                // 不是合法 JSON：当作内联 JS 继续
            }
        }
        try {
            Scriptable libScope = cx.initStandardObjects();
            if (isJsonMap) {
                int ok = 0;
                for (Map.Entry<String, String> e : jsMap.entrySet()) {
                    String value = e.getValue();
                    if (value == null || value.trim().length() == 0) continue;
                    if (!isAbsUrl(value)) {
                        com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading jsLib：值不是 URL，跳过（源 " + src.name + " 名 " + e.getKey() + "）");
                        continue;
                    }
                    String js = downloadJsLib(src, value.trim());
                    if (js == null || js.length() == 0) {
                        com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading jsLib：下载失败，跳过（源 " + src.name + " " + value + "）");
                        continue;
                    }
                    try {
                        Script script = compileCached(cx, js);
                        script.exec(cx, libScope);
                        ok++;
                    } catch (Throwable t) {
                        com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading jsLib 执行失败（源 " + src.name + " " + value + "）：err=" + t);
                    }
                }
                if (ok == 0) {
                    // 一条都没拿到：不缓存空 scope，下次 eval 再试；日志只记一次。
                    if (!JSLIB_URL_LOGGED.contains(key)) {
                        JSLIB_URL_LOGGED.add(key);
                        com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading jsLib：{名: URL} 全部下载失败，本次无共享函数（源 " + src.name + "）");
                    }
                    return null;
                }
                JSLIB_URL_LOGGED.remove(key);
            } else {
                Script script = compileCached(cx, jsLib);
                script.exec(cx, libScope);
            }
            if (libScope instanceof ScriptableObject) {
                // 阻止新全局增加（Legado SharedJsScope 同款），避免串书源。
                ((ScriptableObject) libScope).preventExtensions();
            }
            synchronized (SHARED_SCOPES) {
                SHARED_SCOPES.put(key, libScope);
            }
            return libScope;
        } catch (Throwable t) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading jsLib 执行失败（源 " + src.name + "）：err=" + t);
            return null;
        }
    }

    private static boolean isAbsUrl(String v) {
        if (v == null) return false;
        String t = v.trim().toLowerCase(Locale.US);
        return t.startsWith("http://") || t.startsWith("https://");
    }

    /** jsLib {名: URL} 的磁盘缓存目录（getFilesDir()/reading/jslib/）。 */
    private static File jsLibDir() {
        android.content.Context ctx = APP_CTX;
        if (ctx == null) return null;
        try {
            File d = new File(ctx.getFilesDir(), "reading/jslib");
            if (!d.exists()) d.mkdirs();
            return d;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * jsLib 下载：先读磁盘缓存（文件名 md5(url)），没有再下载（15 秒超时），
     * 下载成功写盘；失败返回 null。没设 ApplicationContext 时不做磁盘缓存，
     * 只下载（仍可用）。
     */
    private static String downloadJsLib(ReadSource src, String url) {
        File dir = jsLibDir();
        File f = dir == null ? null : new File(dir, md5Hex(url));
        if (f != null && f.exists()) {
            try {
                byte[] data = new byte[(int) f.length()];
                FileInputStream fis = new FileInputStream(f);
                try {
                    int off = 0;
                    while (off < data.length) {
                        int n = fis.read(data, off, data.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                    if (off == data.length) return new String(data, "UTF-8");
                } finally {
                    try { fis.close(); } catch (Throwable ignored) { }
                }
            } catch (Throwable ignored) {
                // 读盘失败则重新下载
            }
        }
        try {
            String js = ReadEngine.fetch(src, url, "", 1, 15000);
            if (js == null || js.length() == 0) return null;
            if (f != null) {
                try {
                    FileOutputStream fos = new FileOutputStream(f);
                    try {
                        fos.write(js.getBytes("UTF-8"));
                    } finally {
                        try { fos.close(); } catch (Throwable ignored) { }
                    }
                } catch (Throwable ignored) {
                }
            }
            return js;
        } catch (Throwable t) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("reading jsLib 下载失败 url=" + url + " err=" + t);
            return null;
        }
    }

    private static Scriptable buildScope(Context cx, JsContext ctx, Object result, String baseUrl, String srcHtml) throws Exception {
        ReadSource src = ctx == null ? null : ctx.src;
        Scriptable shared = getSharedScope(cx, src);
        Scriptable scope = cx.initStandardObjects();
        if (shared != null) scope.setPrototype(shared);
        Object javaObj = (ctx != null && ctx.regexJs) ? new RegexJsBridge(ctx) : new JsJava(ctx);
        ScriptableObject.putProperty(scope, "java", Context.javaToJS(javaObj, scope));
        ScriptableObject.putProperty(scope, "source", Context.javaToJS(new JsSource(src, ctx), scope));
        ScriptableObject.putProperty(scope, "cookie", Context.javaToJS(new JsCookie(), scope));
        ScriptableObject.putProperty(scope, "cache", Context.javaToJS(new JsCache(), scope));
        ScriptableObject.putProperty(scope, "book", Context.javaToJS(new JsBook(ctx == null ? null : ctx.book), scope));
        ScriptableObject.putProperty(scope, "chapter", Context.javaToJS(new JsChapter(ctx == null ? null : ctx.chapter), scope));
        ScriptableObject.putProperty(scope, "result", Context.javaToJS(result == null ? "" : result, scope));
        ScriptableObject.putProperty(scope, "baseUrl", Context.javaToJS(baseUrl == null ? "" : baseUrl, scope));
        ScriptableObject.putProperty(scope, "src", Context.javaToJS(srcHtml == null ? "" : srcHtml, scope));
        ScriptableObject.putProperty(scope, "title", Context.javaToJS(ctx == null || ctx.chapter == null ? "" : ctx.chapter.name, scope));
        ScriptableObject.putProperty(scope, "nextChapterUrl", Context.javaToJS(ctx == null || ctx.nextChapterUrl == null ? "" : ctx.nextChapterUrl, scope));
        ScriptableObject.putProperty(scope, "page", Context.javaToJS(ctx == null ? 1 : ctx.page, scope));
        ScriptableObject.putProperty(scope, "key", Context.javaToJS(ctx == null || ctx.key == null ? "" : ctx.key, scope));
        Map<String, String> info = (ctx == null || ctx.infoMap == null) ? new HashMap<String, String>() : ctx.infoMap;
        ScriptableObject.putProperty(scope, "infoMap", Context.javaToJS(info, scope));
        return scope;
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
        EvalHandle h = enterEval();
        try {
            Context cx = h.cx;
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(10000);
            // ClassShutter 已在 TimeoutFactory.makeContext 里设过；
            // 同一个 Context 上重复 set 会抛 SecurityException。
            Scriptable scope = buildScope(cx, ctx, result, baseUrl, srcHtml);
            Script script = compileCached(cx, code);
            Object out = script.exec(cx, scope);
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading js ok result=" + toJavaString(out).length() + " chars");
            return out;
        } catch (Exception e) {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading js fail err=" + e + " js=" + (code.length() > 200 ? code.substring(0, 200) + "..." : code));
            throw e;
        } finally {
            exitEval(h);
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
        EvalHandle h = enterEval();
        try {
            Context cx = h.cx;
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(10000);
            // ClassShutter 已在 TimeoutFactory.makeContext 里设过；
            // 同一个 Context 上重复 set 会抛 SecurityException。
            Scriptable scope = buildScope(cx, ctx, result, baseUrl, srcHtml);
            Script script = compileCached(cx, code);
            Object out = script.exec(cx, scope);
            ScriptableObject.putProperty(scope, "__r", out);
            Object json = compileCached(cx, "JSON.stringify(__r)").exec(cx, scope);
            String s = toJavaString(json);
            return s == null ? "" : s;
        } finally {
            exitEval(h);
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
        if (out instanceof Undefined) return "";
        if (out instanceof String) return (String) out;
        if (out instanceof Number) {
            // 整数值 Double 去掉 ".0"：{{page+1}} 算出 2.0 拼进 URL 的问题。
            if (out instanceof Double || out instanceof Float) {
                double d = ((Number) out).doubleValue();
                if (!Double.isNaN(d) && !Double.isInfinite(d)
                        && d == Math.rint(d) && Math.abs(d) < 9007199254740992.0) {
                    return Long.toString((long) d);
                }
            }
            return String.valueOf(out);
        }
        if (out instanceof Boolean) return String.valueOf(out);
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
            return nativeObjectToJson(out);
        }
        if (out instanceof JsResponse) return ((JsResponse) out).body;
        if (out instanceof JsHttpResponse) return ((JsHttpResponse) out).body;
        if (out instanceof byte[]) {
            try { return new String((byte[]) out, "UTF-8"); } catch (Throwable t) { return ""; }
        }
        String s = Context.toString(out);
        if ("undefined".equals(s) || "null".equals(s)) return "";
        return s;
    }

    /**
     * NativeObject → JSON 字符串。优先走 Rhino 的 JSON.stringify；
     * 拿不到 Context（或 stringify 抛错，如循环引用）时走手工拼装
     * （函数/undefined 字段按 JSON.stringify 的规矩丢弃）。
     * 旧版取 toString 属性会拿到 Function 源码或 [object Object]，已改掉。
     */
    private static String nativeObjectToJson(Object out) {
        Context cx = Context.getCurrentContext();
        if (cx != null) {
            try {
                Scriptable scope = cx.initStandardObjects();
                Object json = NativeJSON.stringify(cx, scope, out, null, null);
                if (json instanceof String) return (String) json;
                if (json == null || json instanceof Undefined) return "";
            } catch (Throwable ignored) {
                // fall through to manual
            }
        }
        return manualJson(out);
    }

    private static String manualJson(Object out) {
        if (out instanceof NativeObject) {
            NativeObject o = (NativeObject) out;
            StringBuilder sb = new StringBuilder("{");
            Object[] ids = o.getIds();
            boolean first = true;
            for (int i = 0; i < ids.length; i++) {
                Object v = o.get(ids[i].toString(), o);
                if (v instanceof Undefined) continue;
                if (v instanceof org.mozilla.javascript.Function) continue;
                if (!first) sb.append(",");
                first = false;
                sb.append(JSONObject.quote(String.valueOf(ids[i]))).append(":").append(jsonValue(v));
            }
            return sb.append("}").toString();
        }
        if (out instanceof NativeArray) {
            NativeArray a = (NativeArray) out;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < (int) a.getLength(); i++) {
                if (i > 0) sb.append(",");
                sb.append(jsonValue(a.get(i, a)));
            }
            return sb.append("]").toString();
        }
        return jsonValue(out);
    }

    private static String jsonValue(Object v) {
        if (v == null || v instanceof Undefined) return "null";
        if (v instanceof String) return JSONObject.quote((String) v);
        if (v instanceof Number || v instanceof Boolean) return toJavaString(v);
        if (v instanceof NativeObject || v instanceof NativeArray) return manualJson(v);
        if (v instanceof byte[]) {
            try { return JSONObject.quote(new String((byte[]) v, "UTF-8")); } catch (Throwable t) { return "\"\""; }
        }
        return JSONObject.quote(String.valueOf(v));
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

    /**
     * replaceRegex 的 @js: 替换专用（供 ReadRule.applyReplace 调用）。
     * 调用方式：替换文本以 "@js:" 开头时，对每一个正则匹配调一次——
     *   String replaced = ReadJs.evalReplaceJs(replaceText, matcher.group(), book, chapter);
     * 其中 java 绑的是轻量 RegexJsBridge（log/logType/t2s/s2t/get/put +
     * 加解密），result 绑当前匹配串，chapter/book 按传入的绑；source 沿用
     * 当前上下文的书源。ReadRule.applyReplace 的接线是后续批次的事。
     */
    public static String evalReplaceJs(String js, String matchedText, ReadBook book, ReadBook.ReadChapter chapter) throws Exception {
        JsContext old = context();
        ReadSource src = old == null ? null : old.src;
        JsContext nc = new JsContext(src, book, chapter);
        nc.regexJs = true;
        if (old != null) {
            nc.page = old.page;
            nc.key = old.key;
            nc.infoMap = old.infoMap;
            nc.nextChapterUrl = old.nextChapterUrl;
        }
        CURRENT.set(nc);
        try {
            String baseUrl = book == null ? "" : book.bookUrl;
            return evalToString(js, matchedText == null ? "" : matchedText, baseUrl);
        } finally {
            if (old != null) CURRENT.set(old);
            else CURRENT.remove();
        }
    }
}
