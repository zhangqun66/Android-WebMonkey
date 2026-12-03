package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderJsServer：宿主侧拉起 JsServer（8083 端口）的入口。
 *
 * 历史：
 * - 第 6 期 fix6/fix7/fix8/fix9：反射调 jar 里 Init$JsServer.start（走 jar 自己的
 *   DexClassLoader），因为 App.onCreate 时 jar 还没加载、宿主 Class.forName
 *   永远看不到 jar 里的类；setJarInitApp 枚举 Init 字段设 Application。
 * - fix63 之前：远程 Guard jar 里根本没有 Init$JsServer（ClassNotFoundException），
 *   于是改成先试当前 jar、再试配置的本地 jar、再试 /lz/bb.jar、再试 sojar.jar。
 * - fix63（2026-12-03）：JsServer 固化进 App（WmJsServer，见同包），不再依赖
 *   运行时加载的任何 jar。这里改成直接调 WmJsServer.start——编进 App 的类，
 *   不用反射、不用 DexClassLoader、不用找 jar。setJarInitApp 那段反射
 *   （给 jar 的 Init 设 Application）也随之删掉：固化的 WmJsServer 在
 *   start(Context) 里自己存 Application。
 *
 * 调用点：SiteApi.getSpider 里 jarLoader.load() 成功之后立刻调这里
 *（每进程只起一次，attempted 守卫）。另外 App.onCreate 里 WmServerManager.start
 * 也会起 WmJsServer（同一份，starting/isRunning 单飞标志，重复调是 no-op），
 * 所以即使某个源从来没走过 getSpider，8083 也已经在跑了。
 * JsServer 没起来时 JS 聚合源（csp_PY）会快速失败（见 WmJsServer 的日志），
 * 不会卡住 homeContent。
 */
public class SpiderJsServer {

    private static final AtomicBoolean attempted = new AtomicBoolean(false);

    public static void start(SiteApi api) {
        if (api == null) return;
        if (!attempted.compareAndSet(false, true)) return;
        Context appContext = null;
        try {
            appContext = api.getAppContext();
        } catch (Throwable ignored) {
        }
        try {
            // fix63：固化的 WmJsServer 直接起，不再从 jar 里找 Init$JsServer。
            WmJsServer.start(appContext);
            SpiderLog.log("native jsserver started from builtin WmJsServer");
        } catch (Throwable e) {
            SpiderLog.log("native jsserver failed " + e);
        }
    }

    /** 给测试/诊断用：JsServer 是不是已经在跑。 */
    public static boolean isRunning() {
        try {
            return WmJsServer.isRunning();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
