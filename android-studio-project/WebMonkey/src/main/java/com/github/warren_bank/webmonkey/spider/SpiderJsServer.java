package com.github.warren_bank.webmonkey.spider;

import android.app.Application;
import android.content.Context;

import com.github.catvod.crawler.JarLoader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderJsServer：第 6 期 fix6 建、fix7 改，宿主侧单独拉起 jar 的 JsServer（8083 端口）。
 *
 * 背景（2026-11-29 23:04 日志）：
 * JS聚合（csp_PY，ext 是 js）homeContent 能出 class=29，但每个
 * categoryContent 都返回空字符串，SiteApi 报
 *     org.json.JSONException: End of input at character 0
 * JS 聚合脚本走的不是本地 QuickJS，而是 jar 的 JsServer：它把脚本
 * 跑在 8083 端口的本地 HTTP 服务里，csp_PY 再调这个服务拿数据。
 * 我们一直没起 JsServer，所以聚合类 JS 源首页能过、分类全空。
 *
 * 修法（不用重编 jar）：反射调一次
 *     com.github.catvod.spider.Init$JsServer.start(Context)
 * 它自己起 "JsServer-boot" 后台线程绑 8083，绑定失败会自己重试 30 次。
 * 只起 JsServer 一个，绝不调 jar 的 Init.init——那个会连 PyServer、
 * JarApiServer、SjblApiServer、生命周期回调、MusicUiManager 一起拉起来，
 * 不在这一轮的范围里。
 *
 * fix8 的改动（2026-11-30 07:00 日志）：setJarInitApp 写死
 * getDeclaredField("app")，但手机上实际的 sojar.jar 是更新的构建，它的
 * Init 类里没有 "app" 这个字段，每次启动都多一行
 *     native jsserver jar Init.app failed NoSuchFieldException: No field app ...
 * 所以改成枚举 Init 的全部字段、按类型和名字挑（见 setJarInitApp）。
 * JsServer.start 本身不受影响——那行失败时服务照样起了（native jsserver started）。
 *
 * fix7 的改动（fix6 为什么失败，2026-11-30 06:38 日志）：
 * fix6 在 App.onCreate 里用 Class.forName 起 JsServer，结果两行都失败：
 *     native jsserver jar Init.app failed ClassNotFoundException: com.github.catvod.spider.Init
 *     native jsserver failed ClassNotFoundException: com.github.catvod.spider.Init$JsServer
 * 两个原因：(1) App.onCreate 时 jar 还没加载（SpiderRuntime.init 在后台线程
 * 稍后才加载）；(2) Class.forName 用的是宿主 classloader，它永远看不到
 * DexClassLoader 里的 jar 类。所以改成在 SiteApi.getSpider 里、jarLoader.load()
 * 成功之后立刻调这里，类改走 jar 自己的 DexClassLoader
 * （JarLoader.loadJarClass）加载。App.onCreate 里的调用已删掉。
 *
 * Context 空安全（读 jar 源码核对过）：
 * 1. JsServer.start(Context) 里 context 只用来取 SharedPreferences，
 *    而且有 "context != null" 的守卫。
 * 2. JsServer.getOrCreateSpider 里调的是 s.init(Init.context(), fullPath)，
 *    Init.context() 在 jar 的 Init.init 没跑过时是 null。
 *    但 JsExternalSpider.doInit(null, path) 是空安全的：
 *    ensureQuickJsLoaded 根本不用 context 参数（只做类加载）；
 *    readCached 开头就是 "if (context != null)"，null 时直接走本地文件
 *    （/lz/js/lib/http.js、/lz/js/http.js……）。
 * 3. 尽管如此，这里还是先反射把 jar 的 Init 单例里那个类型**精确等于**
 *    android.app.Application 的字段（fix9：只认 == Application.class，
 *    不再认 Activity 或泛 Context——Activity 也是 Context 的子类，fix8
 *    的“Application 或 Context”在混淆过的 jar 上先挑中了声明在前的 Activity
 *    字段，往里塞 Application 直接报 IllegalArgumentException）设成宿主
 *    的 Application 再起 JsServer——因为 jar 里还有别的路不防 null：
 *    Init.readAsset 里 "Init.context().getAssets().open(path)"、
 *    SoLoader.load(Init.context())、Init.context().getFilesDir()，
 *    设上 app，这些路就都不会撞上 null。反射失败只记日志、继续起服务，
 *    不阻塞（doInit 本身已经是空安全的）。
 */
public class SpiderJsServer {

    private static final AtomicBoolean attempted = new AtomicBoolean(false);

    /**
     * 在 SiteApi.getSpider 里、jarLoader.load() 成功之后调一次；
     * 每个进程只起一次，重复调是空操作。
     * 注意：JsServer 服务的是 /lz/js 里的脚本，跟当前加载的是哪个 jar 无关，
     * 所以一次就够了；但如果中途换了 jar，服务里缓存的还是第一个 jar 的
     * JsExternalSpider，不会跟着换（已知限制）。
     */
    public static void start(SiteApi api) {
        if (!attempted.compareAndSet(false, true)) return;
        if (api == null) {
            SpiderLog.log("native jsserver failed api is null");
            return;
        }
        Context appContext = api.getAppContext();
        if (appContext == null) {
            SpiderLog.log("native jsserver failed context is null");
            return;
        }
        JarLoader jarLoader = api.getJarLoader();
        setJarInitApp(jarLoader, appContext);
        try {
            Class<?> jsServerClass = jarLoader.loadJarClass("com.github.catvod.spider.Init$JsServer");
            Method startMethod = jsServerClass.getMethod("start", Context.class);
            startMethod.invoke(null, appContext);
            SpiderLog.log("native jsserver started");
        } catch (Throwable e) {
            SpiderLog.log("native jsserver failed " + e);
        }
    }

    /**
     * 第 6 期 fix8：不再写死 getDeclaredField("app")。
     * 手机上实际的 sojar.jar 是比 ~/workspace/sojar_review/ 源码更新的构建，
     * 它的 Init 类里没有 "app" 这个字段（2026-11-30 07:00 日志每次启动都报
     * NoSuchFieldException）。改成枚举 Init 的全部字段，先打一行日志列出字段名
     * 和类型，再挑一个类型是 Application 的字段设成宿主 Application：
     * 优先名字含 app，否则第一个匹配的。挑不到就只记一行日志，
     * 不再打 NoSuchFieldException 堆栈。JsServer.start 本身不受影响——就算这里
     * 一个字段都没设上，JsExternalSpider.doInit(null, path) 也是空安全的，
     * 服务照样起；只是 Init.context() 仍为 null，jar 里不防 null 的路
     * （Init.readAsset、SoLoader.load）还是会撞上 null。
     *
     * 第 6 期 fix9：fix8 的“类型是 Application 或 Context”在混淆过的 jar 上
     * 挑错了——07:53 日志里 Init 的字段是
     * [$_6cbT45Xo36Ts3WC:ExecutorService, UqYxUoTIm7Y8fIkHdf2Q:Handler,
     * k3UYInYKWw_U8Dq_V2i:Activity, n7TcMmxK4yibAm:Application,
     * pnjK4pf13e:AtomicBoolean]，Activity 本身就是 Context 的子类，声明顺序
     * 在前的 Activity 字段先被挑中，往里塞 Application 报了
     * IllegalArgumentException。改成只认类型**精确等于** Application.class
     * 的字段，正确的目标只有 n7TcMmxK4yibAm。
     */
    private static void setJarInitApp(JarLoader jarLoader, Context appContext) {
        try {
            Class<?> initClass = jarLoader.loadJarClass("com.github.catvod.spider.Init");
            Object instance = initClass.getMethod("get").invoke(null);
            Field[] fields = initClass.getDeclaredFields();
            StringBuilder list = new StringBuilder();
            for (int i = 0; i < fields.length; i++) {
                if (i > 0) list.append(", ");
                list.append(fields[i].getName()).append(":").append(fields[i].getType().getSimpleName());
            }
            SpiderLog.log("native jsserver init fields: [" + list.toString() + "]");
            Field target = pickInitAppField(fields);
            if (target == null) {
                SpiderLog.log("native jsserver jar Init.app not found fields=[" + list.toString() + "]");
                return;
            }
            if (Application.class.isAssignableFrom(target.getType())
                    && !(appContext instanceof Application)) {
                SpiderLog.log("native jsserver jar Init." + target.getName() + " skip not Application");
                return;
            }
            target.setAccessible(true);
            target.set(instance, appContext);
            SpiderLog.log("native jsserver jar Init." + target.getName() + " set");
        } catch (Throwable e) {
            SpiderLog.log("native jsserver jar Init.app failed " + e);
        }
    }

    /** 在 Init 的字段里挑一个能接宿主 Application 的：第 6 期 fix9 只认类型
     * 精确等于 android.app.Application 的字段（Activity 也是 Context 的子类，
     * 绝不能再按 isAssignableFrom 放进来），有多个时优先名字含 app，否则取
     * 第一个。 */
    private static Field pickInitAppField(Field[] fields) {
        Field firstMatch = null;
        for (int i = 0; i < fields.length; i++) {
            Field f = fields[i];
            if (f.getType() != Application.class) continue;
            if (firstMatch == null) firstMatch = f;
            String name = f.getName().toLowerCase(java.util.Locale.US);
            if (name.contains("app")) return f;
        }
        return firstMatch;
    }
}
