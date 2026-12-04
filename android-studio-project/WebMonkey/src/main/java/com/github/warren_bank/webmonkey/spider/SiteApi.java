package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.util.Log;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SiteApi：spider 唯一入口（最小版门面）。
 *
 * 第 1 期只支持 type 3 的 jar spider：按 site.api（csp_Xxx）经 JarLoader
 * 从 jar 里实例化 com.github.catvod.spider.Xxx，调 init 再调接口。
 *
 * 注意：Spider 的方法都是同步阻塞的，绝不能在主线程调。调用方
 * （SpiderRuntime、SpiderBridge）负责在后台线程调这里的方法。
 * 第 3 期补齐了 category / detail / player / search 四个接口，和
 * homeContent 同一个风格：失败返回 "{}"，原因记在 lastError 里。
 */
public class SiteApi {

    private static final String TAG = SiteApi.class.getSimpleName();

    private final Context appContext;
    private final SpiderConfig config;
    private final JarLoader jarLoader;
    private final Map<String, Spider> spiders = new HashMap<String, Spider>();
    private String lastError = "";

    public SiteApi(Context context, SpiderConfig config) {
        this.appContext = context.getApplicationContext();
        this.config = config;
        this.jarLoader = new JarLoader(appContext);
    }

    public SpiderConfig getConfig() {
        return config;
    }

    /** 第 6 期 fix7：JsServer.start 要一个 Context，用 SiteApi 建时存的那份。 */
    public Context getAppContext() {
        return appContext;
    }

    public JarLoader getJarLoader() {
        return jarLoader;
    }

    /** 最近一次 homeContent 失败的原因（空表示上次没出错）；失败时 SiteApi 只返回 "{}"，原因靠这个字段带出来。 */
    public String getLastError() {
        return lastError;
    }

    public synchronized Spider getSpider(Site site) throws Exception {
        if (site == null) throw new IllegalArgumentException("site is null");
        Spider spider = spiders.get(site.getKey());
        if (spider != null) return spider;
        if (site.getType() == Site.TYPE_CMS) {
            // 第 11 期 fix4：SpiderCms 构造改成 (key, api, ext)，和原版
            // CmsExternalSpider(key) + initConfig(siteObj) 对上；key 只用来
            // 拼 makeUrl 的报错，api/paichu/ext 照旧从 Site 里拿。
            SpiderCms cms = new SpiderCms(site.getKey(), site.getApi(), site.getExt());
            spiders.put(site.getKey(), cms);
            SpiderLog.log("native cms spider create key=" + site.getKey());
            return cms;
        }
        if (site.getType() != 3) {
            throw new IllegalArgumentException("phase 1 only supports type 3 (jar spider), site " + site.getKey() + " type=" + site.getType());
        }
        // 第 6 期 fix4：api 是文件路径时（csp_../py/sy/文件.py、csp_xxx.js），
        // 它不是类名，不能直接拼成 com.github.catvod.spider.<路径> 去加载
        // （之前就是这么报 ClassNotFoundException 的）。按后缀走外部蜘蛛：
        // .py → jar 里的 PyExternalSpider，.js → JsExternalSpider，
        // ext 传按配置文件所在目录解析后的绝对路径（和 fix3 的 spider 解析同一规矩）。
        // jar 里没有这两个类时，ClassNotFoundException 会原样报出来（带类名），不吞掉。
        String api = site.getApi();
        String ext = site.getExt() == null ? "" : site.getExt();
        String name = api != null && api.startsWith("csp_") ? api.substring(4) : api;
        if (name != null) {
            String lower = name.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".py") || lower.endsWith(".js")) {
                String resolved = config.resolveApiPath(name);
                String cls = lower.endsWith(".py") ? "PyExternalSpider" : "JsExternalSpider";
                SpiderLog.log("native line: py/js api resolved " + name + " -> " + resolved);
                api = "csp_" + cls;
                if (lower.endsWith(".py") && ext.length() > 0) {
                    // 第 6 期 fix8：原来这里把站点的 JSON ext 整个丢掉、只传文件路径。
                    // jar 的 PyExternalSpider.ExtendConfig.parse 支持 JSON 格式 ext：
                    // {"path": "...", "extend": <配置>}，其中 extend 会原样传给 py
                    // 脚本的 init(cfg)。bb.json 里华视影院（tg_api.py）的 ext 如果带
                    // 配置（频道列表之类），丢掉它 py 脚本 init("") 就回落到内置默认
                    // TG 频道，首页就成了 TG 分类（2026-11-30 07:04 日志：华视影院
                    // class=12，第一分类 AVYYguoji5，和 tgvidio 一模一样）。所以 .py
                    // 且原始 ext 非空时传 JSON 形式：path 是解析后的绝对路径，extend
                    // 是原始 ext 原样（对象/数组直接嵌，普通字符串当字符串）。
                    // JsExternalSpider 的 normalizePath 不解析 JSON、只把 ext 当纯
                    // 路径（读 jar 源码核对过），所以 .js 保持纯路径不动。
                    String rawExtForLog = ext.length() > 200 ? ext.substring(0, 200) : ext;
                    SpiderLog.log("native line: py ext kept site=" + site.getKey() + " ext=" + rawExtForLog);
                    ext = buildPyExtJson(resolved, ext);
                } else if (lower.endsWith(".js")) {
                    // 第 11 期 fix23-js：新版 JS（FongMi 新运行时：ES import +
                    // 全局 net/js）在 jar 的 JsExternalSpider 里跑不起来——
                    // import 行被 jar 的 prepareScript 直接丢掉，net/js/crypto/
                    // TextEncoder 也不存在。先预处理成自包含的 classic 兼容
                    // 文件（ES import 内联 + spider-js-net-shim.js），再把
                    // 展开后的路径交给 jar；classic JS 或预处理失败时
                    // preprocess 返回原路径，不比原来更差。
                    ext = SpiderJsPreprocess.preprocess(appContext, resolved);
                } else {
                    ext = resolved;
                }
            }
        }
        // fix67：本地 py/js 文件直跑。SpiderSources 扫 /lz/py/sy/、/lz/js/ 出来
        // 的本地文件建成 new Site(absPath, name, 3, "csp_" + absPath)，strip 掉
        // "csp_" 后 name 就是以 "/" 开头的绝对路径；JSON 站的 api 是类名
        // （csp_Xxx）或相对路径，不进这个分支。本地文件是用户自己的机制——
        // 直接读文件跑（WmPySpider 读文件 → Chaquopy，WmJsSpider 读文件 →
        // QuickJS），和系统（jar）是两回事，所以这里直接 new 内置类 + init，
        // 照常进 spiders 缓存，跳过下面全部 jar 逻辑（不 resolve、不 load、
        // 不 initJar、不起 SpiderJsServer）。远程精简 jar 里没有
        // PyExternalSpider 也不影响本地文件。
        // JSON 站仍走下面 jar 流程，一字不动，缺类就按系统原样抛错，不兜底
        // （fix66 的 fallback 已随 fix64 回退删掉，不要再加回来）。
        if (name != null && name.startsWith("/")) {
            String lower = name.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".py") || lower.endsWith(".js")) {
                Spider direct = lower.endsWith(".py") ? new WmPySpider() : new WmJsSpider();
                direct.init(appContext, ext);
                spiders.put(site.getKey(), direct);
                SpiderLog.log("native py/js direct run: " + site.getKey() + " -> "
                        + (lower.endsWith(".py") ? "WmPySpider" : "WmJsSpider"));
                return direct;
            }
        }
        // 先 load() 建 DexClassLoader（没调它就 getSpider 会报 "jar not loaded, call load() first"）；同路径重复调是空操作。
        // fix62：spider 字段可能是远程 jar 地址（TVBox 写法：url;md5;hash，
        // 地址常伪装成 .jpg）；先下载到私有目录缓存再交给 JarLoader
        // （它只认本地文件）。本地路径原样返回，不受影响。下载在后台线程
        // 做——getSpider 只在后台调，别在主线程调。
        // fix64：fix63 的 SiteApi 是按原版基线改的，漏了 fix62 这行，解压 fix63 后
        // 远程 jar 下载被整段盖掉（21:34 日志：无 download/cache 行、直接 jar not found）。
        // 本轮把 fix62 的 resolve 和 fix63 的 initJar（当时叫 initGuardJar）合进同一版。
        String jarPath = SpiderJarCache.resolve(appContext.getFilesDir(), config.getSpiderJar());
        // fix67：load() 现在返回是否真重建（JarLoader 改的）。以前这行日志在
        // load() 之前无条件打 "loading jar"，同 jar 复用时也在打，误导人
        // 以为每次点源都重载了 jar；现在按返回值说实话。
        boolean jarRebuilt = jarLoader.load(jarPath);
        SpiderLog.log("SiteApi getSpider " + site.getKey() + ": "
                + (jarRebuilt ? "loading jar " : "jar already loaded, reuse ") + jarPath);
        // fix63/fix69：加载的 jar 必须先调一次它的 Init.init，把 context /
        // native loader 设上，否则后面 getSpider 实例化 spider 时，Guard
        // 的 BaseSpiderGuard（DexNative.getSpider(null, ...)）或 aowu 的
        // NativeAmns（Init.context() 是 null）会在 native 层 / 静态初始化
        // 里崩（Java 侧 catch 不到，或报看不懂的 NoClassDefFoundError）。
        // initJar 通用化：sojar 式 jar（带 Init$JsServer/PyServer，服务已
        // 固化在 App 里）跳过不调，其余有 Init.init 的 jar 都调一次；
        // Init.init 失败时直接抛错，让 homeContent 记 fail、返回 {}。
        if (!jarLoader.initJar()) {
            throw new IllegalStateException("jar init failed: " + config.getSpiderJar());
        }
        // 第 6 期 fix7：jar 刚加载好，立刻用它自己的 DexClassLoader 拉起 JsServer（8083）。
        // 不能在 App.onCreate 做——那时 jar 还没加载，宿主 Class.forName 也永远看不到 jar 里的类
        // （fix6 日志：ClassNotFoundException: com.github.catvod.spider.Init$JsServer）。
        // 每个进程只起一次（SpiderJsServer 里的 AtomicBoolean 守卫）；JS聚合源的
        // categoryContent 走 8083 拿数据，没起它分类全是空。
        SpiderJsServer.start(this);
        // 第 11 期 fix25-9978：同位置起 9978 本地代理服务（SpiderProxyServer）。
        // 9978 是 py/js 蜘蛛的 proxyLocal 入口（game_live 直播、斗鱼回看都靠它），
        // 没起它时 Proxy.getUrl() 只是个空壳地址，请求过去没人接。
        // 每个进程只起一次（SpiderProxyServer 里的 AtomicBoolean 守卫）。
        SpiderProxyServer.start(this);
        spider = jarLoader.getSpider(site.getKey(), api, ext);
        spiders.put(site.getKey(), spider);
        SpiderLog.log("SiteApi getSpider " + site.getKey() + ": loaded api=" + site.getApi());
        Log.i(TAG, "spider loaded: " + site.getKey() + " api=" + site.getApi());
        return spider;
    }

    /**
     * 第 6 期 fix8：给 .py 路径源拼 JSON 格式的 ext。
     * jar 的 PyExternalSpider.ExtendConfig.parse 认 {"path": "...", "extend": ...}：
     * path 是脚本绝对路径，extend 原样传给 py 脚本的 init(cfg)。原始 ext 是 JSON
     * 对象/数组就直接嵌进去，是普通字符串就当 extend 字符串。拼失败（原始 ext
     * 不是合法 JSON 又长得像 JSON）就退回纯路径，保证不比原来更差。
     */
    private static String buildPyExtJson(String resolvedPath, String rawExt) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("path", resolvedPath);
            String trimmed = rawExt.trim();
            if (trimmed.startsWith("{")) {
                obj.put("extend", new JSONObject(trimmed));
            } else if (trimmed.startsWith("[")) {
                obj.put("extend", new JSONArray(trimmed));
            } else {
                obj.put("extend", rawExt);
            }
            return obj.toString();
        } catch (Throwable e) {
            return resolvedPath;
        }
    }

    /** 调指定站点的 homeContent，返回 JSON 字符串；失败时返回 "{}"，原因记在 lastError 里，不抛异常。 */
    public String homeContent(String siteKey) {
        lastError = "";
        SpiderLog.log("SiteApi homeContent " + siteKey + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi homeContent " + siteKey + " fail: " + lastError);
                return "{}";
            }
            Spider spider = getSpider(site);
            String json = spider.homeContent(true);
            json = mapKindsToClasses(siteKey, json);
            SpiderLog.log("SiteApi homeContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            logErrorPayloadIfAny(siteKey, json);
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi homeContent " + siteKey + " fail: " + lastError);
            Log.e(TAG, "homeContent failed: " + siteKey, e);
            return "{}";
        }
    }

    /**
     * 第 6 期 fix5：有些站点的 homeContent 不返回标准的 {"class":[...]}，
     * 而是 {"code":200,"data":{"kinds":[{"count":7,"kind":"novel","label":"小说"},
     * {"kind":"audiobook","label":"听书"},{"kind":"music","label":"音乐"},
     * {"kind":"news","label":"新闻"}]}}（TgNews / TgMusic / TgAudioBook 都是这个
     * 形状）。没有 class 数组时首页显示 class=0、一个栏目都没有。
     * kinds 本来就是它的分类：kind 当 type_id、label 当 type_name，
     * 补一个 class 数组进去，后面解析（SpiderHelper.parseClasses）就不用改。
     * 只有 class 缺失或为空、且 data.kinds 是非空数组时才补；其余情况原样返回。
     * 点分类后调 categoryContent(tid=kind)，spider 认不认这个 tid 由它自己决定，
     * 日志会如实记下结果。
     */
    private String mapKindsToClasses(String siteKey, String json) {
        if (json == null) return json;
        try {
            JSONObject obj = new JSONObject(json);
            JSONArray classes = obj.optJSONArray("class");
            if (classes != null && classes.length() > 0) return json;
            JSONObject data = obj.optJSONObject("data");
            if (data == null) return json;
            JSONArray kinds = data.optJSONArray("kinds");
            if (kinds == null || kinds.length() == 0) return json;
            JSONArray mapped = new JSONArray();
            for (int i = 0; i < kinds.length(); i++) {
                JSONObject k = kinds.optJSONObject(i);
                if (k == null) continue;
                String kind = k.optString("kind", "");
                if (kind.length() == 0) continue;
                JSONObject c = new JSONObject();
                c.put("type_id", kind);
                c.put("type_name", k.optString("label", kind));
                mapped.put(c);
            }
            if (mapped.length() == 0) return json;
            obj.put("class", mapped);
            SpiderLog.log("native homeContent kinds mapped site=" + siteKey
                    + " count=" + mapped.length());
            return obj.toString();
        } catch (Throwable ignored) {
            return json;
        }
    }

    /**
     * 诊断用（第 6 期 fix3）：homeContent 返回的栏目为空、或含 type_id
     * 为 "error" 的项时，把原始结果的前 300 个字符记进日志，下次看日志
     * 就知道 spider 到底回了什么错，不用再猜（比如演示源文件没拷对地方，
     * spider 回的就是一个 error 栏目）。正常结果不记、不改返回值和解析逻辑。
     */
    private void logErrorPayloadIfAny(String siteKey, String json) {
        if (json == null) return;
        try {
            JSONObject obj = new JSONObject(json);
            JSONArray classes = obj.optJSONArray("class");
            boolean bad = classes == null || classes.length() == 0;
            if (!bad) {
                for (int i = 0; i < classes.length(); i++) {
                    JSONObject c = classes.optJSONObject(i);
                    if (c != null && "error".equals(c.optString("type_id", ""))) {
                        bad = true;
                        break;
                    }
                }
            }
            if (bad) {
                String raw = json.length() > 300 ? json.substring(0, 300) : json;
                SpiderLog.log("native homeContent error payload site=" + siteKey + " raw=" + raw);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 分类列表：tid 分类 id，pg 页码（从 1 开始），filter 是否带筛选，extendJson 筛选条件 JSON（{"key":"value"}，可为空）。 */
    public String categoryContent(String siteKey, String tid, String pg, boolean filter, String extendJson) {
        lastError = "";
        SpiderLog.log("SiteApi categoryContent " + siteKey + " tid=" + tid + " pg=" + pg + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi categoryContent " + siteKey + " fail: " + lastError);
                return "{}";
            }
            Spider spider = getSpider(site);
            HashMap<String, String> extend = new HashMap<String, String>();
            if (extendJson != null && extendJson.length() > 0) {
                JSONObject obj = new JSONObject(extendJson);
                java.util.Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    extend.put(k, obj.optString(k, ""));
                }
            }
            String json = spider.categoryContent(tid, pg, filter, extend);
            SpiderLog.log("SiteApi categoryContent " + siteKey + " tid=" + tid + " pg=" + pg + " ok len=" + (json == null ? -1 : json.length()));
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi categoryContent " + siteKey + " fail: " + lastError);
            Log.e(TAG, "categoryContent failed: " + siteKey, e);
            return "{}";
        }
    }

    /** 详情：id 是单个 vod_id（列表页点进来的那条）。 */
    public String detailContent(String siteKey, String id) {
        lastError = "";
        SpiderLog.log("SiteApi detailContent " + siteKey + " id=" + id + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi detailContent " + siteKey + " fail: " + lastError);
                return "{}";
            }
            Spider spider = getSpider(site);
            List<String> ids = new ArrayList<String>();
            ids.add(id);
            String json = spider.detailContent(ids);
            SpiderLog.log("SiteApi detailContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi detailContent " + siteKey + " fail: " + lastError);
            Log.e(TAG, "detailContent failed: " + siteKey, e);
            return "{}";
        }
    }

    /** 播放：flag 是 vod_play_from（播放源），id 是 vod_play_url 里 $ 后面的那段，vipFlagsJson 是 JSON 数组字符串（可为空）。 */
    public String playerContent(String siteKey, String flag, String id, String vipFlagsJson) {
        lastError = "";
        SpiderLog.log("SiteApi playerContent " + siteKey + " flag=" + flag + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi playerContent " + siteKey + " fail: " + lastError);
                return "{}";
            }
            Spider spider = getSpider(site);
            List<String> vipFlags = new ArrayList<String>();
            if (vipFlagsJson != null && vipFlagsJson.length() > 0) {
                JSONArray arr = new JSONArray(vipFlagsJson);
                for (int i = 0; i < arr.length(); i++) vipFlags.add(arr.optString(i, ""));
            }
            String json = spider.playerContent(flag, id, vipFlags);
            SpiderLog.log("SiteApi playerContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi playerContent " + siteKey + " fail: " + lastError);
            Log.e(TAG, "playerContent failed: " + siteKey, e);
            return "{}";
        }
    }

    /** 搜索：quick 是否快速搜索；pg 为空时默认第 1 页。 */
    public String searchContent(String siteKey, String key, boolean quick, String pg) {
        lastError = "";
        SpiderLog.log("SiteApi searchContent " + siteKey + " key=" + key + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi searchContent " + siteKey + " fail: " + lastError);
                return "{}";
            }
            Spider spider = getSpider(site);
            String json = spider.searchContent(key, quick, (pg == null || pg.length() == 0) ? "1" : pg);
            // fix80h：兜底——jar 里的老蜘蛛（PyExternalSpider/JsExternalSpider）
            // 可能还没补 3 参数版，3 参数版掉回基类会返回空；这时改调 2 参数版
            // （所有蜘蛛都覆写了 2 参数版），不等 jar 重编也能搜。
            if (json == null || json.trim().length() == 0 || "{}".equals(json.trim())) {
                SpiderLog.log("SiteApi searchContent " + siteKey + " 3-arg empty, fallback to 2-arg");
                try {
                    json = spider.searchContent(key, quick);
                } catch (Throwable ignored) {
                }
            }
            SpiderLog.log("SiteApi searchContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi searchContent " + siteKey + " fail: " + lastError);
            Log.e(TAG, "searchContent failed: " + siteKey, e);
            return "{}";
        }
    }
}
