package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderJsServer：第 6 期 fix6，宿主侧单独拉起 jar 的 JsServer（8083 端口）。
 *
 * 背景（2026-11-29 23:04 日志）：
 * JS聚合（csp_PY，ext 是 js）homeContent 能出 class=29，但每个
 * categoryContent 都返回空字符串，SiteApi 报
 *     org.json.JSONException: End of input at character 0
 * JS 聚合脚本走的不是本地 QuickJS，而是 jar 的 JsServer：它把脚本
 * 跑在 8083 端口的本地 HTTP 服务里，csp_PY 再调这个服务拿数据。
 * 我们一直没起 JsServer，所以聚合类 JS 源首页能过、分类全空。
 *
 * 修法（不用重编 jar）：宿主在 App 启动时反射调一次
 *     com.github.catvod.spider.Init$JsServer.start(Context)
 * 它自己起 "JsServer-boot" 后台线程绑 8083，绑定失败会自己重试 30 次。
 * 只起 JsServer 一个，绝不调 jar 的 Init.init——那个会连 PyServer、
 * JarApiServer、SjblApiServer、生命周期回调、MusicUiManager 一起拉起来，
 * 不在这一轮的范围里。
 *
 * Context 空安全（读 jar 源码核对过，见下）：
 * 1. JsServer.start(Context) 里 context 只用来取 SharedPreferences，
 *    而且有 "context != null" 的守卫。
 * 2. JsServer.getOrCreateSpider 里调的是 s.init(Init.context(), fullPath)，
 *    Init.context() 在 jar 的 Init.init 没跑过时是 null。
 *    但 JsExternalSpider.doInit(null, path) 是空安全的：
 *    ensureQuickJsLoaded 根本不用 context 参数（只做类加载）；
 *    readCached 开头就是 "if (context != null)"，null 时直接走本地文件
 *    （/lz/js/lib/http.js、/lz/js/http.js……）。
 * 3. 尽管如此，这里还是先反射把 jar 的 Init 单例的 app 字段
 *    （Init.get() + declared field "app"，类型 Application）设成宿主
 *    的 Application 再起 JsServer——因为 jar 里还有别的路不防 null：
 *    Init.readAsset 里 "Init.context().getAssets().open(path)"、
 *    SoLoader.load(Init.context())、Init.context().getFilesDir()，
 *    设上 app，这些路就都不会撞上 null。反射失败只记日志、继续起服务，
 *    不阻塞（doInit 本身已经是空安全的）。
 */
public class SpiderJsServer {

    private static final AtomicBoolean attempted = new AtomicBoolean(false);

    /** 在主线程调一次（App.onCreate，SpiderPython.start 之后）；重复调是空操作。 */
    public static void start(Context context) {
        if (!attempted.compareAndSet(false, true)) return;
        if (context == null) {
            SpiderLog.log("native jsserver failed context is null");
            return;
        }
        Context appContext = context.getApplicationContext();
        setJarInitApp(appContext);
        try {
            Class<?> jsServerClass = Class.forName("com.github.catvod.spider.Init$JsServer");
            Method startMethod = jsServerClass.getMethod("start", Context.class);
            startMethod.invoke(null, appContext);
            SpiderLog.log("native jsserver started");
        } catch (Throwable e) {
            SpiderLog.log("native jsserver failed " + e);
        }
    }

    /** 把 jar 的 Init 单例的 app 字段设成宿主 Application，让 Init.context() 不再是 null。 */
    private static void setJarInitApp(Context appContext) {
        try {
            Class<?> initClass = Class.forName("com.github.catvod.spider.Init");
            Object instance = initClass.getMethod("get").invoke(null);
            Field appField = initClass.getDeclaredField("app");
            appField.setAccessible(true);
            appField.set(instance, appContext);
            SpiderLog.log("native jsserver jar Init.app set");
        } catch (Throwable e) {
            SpiderLog.log("native jsserver jar Init.app failed " + e);
        }
    }
}
