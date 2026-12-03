package com.github.warren_bank.webmonkey.spider;

import android.app.Application;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderRuntime：第 1 期初始化入口，App.onCreate 里调一次。
 *
 * 只做两件事（后台线程做，绝不在主线程调 spider）：
 * 1. 读 assets/spider-config.json，建好共用的 SiteApi（SpiderBridge /
 *    SpiderHelper 优先用这份，等不上才自己建）；
 * 2. 静默检查 jar 里的真 CntvSpider（api=csp_CntvSpider）调 homeContent，
 *    结果只记日志（logcat 的 [spider-verify] 行 + Download/spider-debug.txt），
 *    不弹窗、不写 spider-verify.txt。
 *
 * fix59：删掉了第 1 期的验证 Toast（"[spider-verify] builtin:TestSpider class=5"，
 * 每次启动都闪一下）和内置 TestSpider 兜底——jar 有问题时各源头自己报错，
 * 不再拿一个假站出来顶。TestSpider.java 也随之删除。
 * 在 Termux 里：logcat -d | grep "spider-verify"
 *
 * 注意：故意不调 jar 的 Init.init（它会拉起 jar 自带的 8082/8083/
 * 18080/18088 服务）。宿主走 SiteApi 直接调 Spider 接口，两套入口
 * 不能并行；如需调试 jar 自带服务，显式调 JarLoader.initJarServers()。
 */
public class SpiderRuntime {

    private static final String TAG = SpiderRuntime.class.getSimpleName();

    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile SiteApi api;
    private static boolean settingsOpened = false;

    public static void init(final Application app) {
        if (!started.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                verify(app);
            }
        }, "spider-init").start();
    }

    public static SiteApi getApi() {
        return api;
    }

    private static void verify(Application app) {
        SpiderLog.init(app);
        SpiderLog.log("verify start");
        try {
            SpiderConfig config = SpiderConfig.load(app, "spider-config.json");
            Log.i(TAG, "config loaded: spider=" + config.getSpiderJar() + ", sites=" + config.getSites().size());
            SpiderLog.log("verify config loaded: spider=" + config.getSpiderJar() + " sites=" + config.getSites().size());
            api = new SiteApi(app, config);
            SpiderLog.log("verify SiteApi created");
            Site cntv = config.getSite("cntv");
            if (cntv == null) {
                Log.w(TAG, "[spider-verify] config has no site key=cntv");
                SpiderLog.log("verify fail: config has no site key=cntv");
                return;
            }
            // fix59：只记日志，不弹窗、不兜底 TestSpider。jar 的问题由各源头自己报错。
            tryJar(app, cntv);
        } catch (Throwable e) {
            Log.e(TAG, "spider init failed", e);
            SpiderLog.log("verify fail: " + e);
        }
    }

    /** 静默检查 jar 里的真 CntvSpider：只记日志，不弹窗、不兜底。 */
    private static void tryJar(Application app, Site cntv) {
        String jarPath = api.getConfig().getSpiderJar();
        File jar = new File(jarPath);
        if (!jar.isFile()) {
            Log.w(TAG, "[spider-verify] jar not found: " + jarPath + "，先把 sojar.jar 放到这个路径再重启 App");
            SpiderLog.log("verify jar not found: " + jarPath);
            return;
        }
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            Log.w(TAG, "[spider-verify] jar exists but no all-files access: 请到 设置 → 应用 → WebMonkey → 授予“所有文件访问权限”，再重启 App");
            SpiderLog.log("verify jar exists but no all-files access");
            openAllFilesAccessSettings(app);
            return;
        }
        try {
            String json = api.homeContent("cntv");
            int n = classCount(json);
            SpiderLog.log("verify jar done class=" + n);
            Log.i(TAG, "[spider-verify] jar CntvSpider homeContent: class=" + n + " json=" + json);
        } catch (Throwable e) {
            SpiderLog.log("verify jar fail: " + e);
            Log.e(TAG, "[spider-verify] jar CntvSpider failed: " + e.getMessage());
        }
    }

    /**
     * 没开“所有文件访问权限”时，直接帮用户打开系统的授权页（MANAGE_EXTERNAL_STORAGE
     * 是特殊权限，不会出现在 App 的普通权限列表里，所以设置里会显示“未请求任何权限”，
     * 只能从“特殊应用权限 → 所有文件访问权限”进去，或由 App 自己调起授权页）。
     * 每个进程只弹一次。
     */
    private static void openAllFilesAccessSettings(Application app) {
        if (settingsOpened) return;
        settingsOpened = true;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + app.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(intent);
            Log.i(TAG, "[spider-verify] opened all-files-access settings");
        } catch (Exception e) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(intent);
            } catch (Exception ignored) {
            }
        }
    }

    private static int classCount(String json) {
        try {
            return new JSONObject(json).optJSONArray("class").length();
        } catch (Exception e) {
            return -1;
        }
    }
}
