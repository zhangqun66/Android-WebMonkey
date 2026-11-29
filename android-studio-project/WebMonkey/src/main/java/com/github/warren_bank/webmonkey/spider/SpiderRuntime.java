package com.github.warren_bank.webmonkey.spider;

import android.app.Application;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.github.catvod.Runtime;
import com.github.catvod.crawler.Spider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderRuntime：第 1 期初始化入口，App.onCreate 里调一次。
 *
 * 只做三件事（后台线程做，绝不在主线程调 spider）：
 * 1. 读 assets/spider-config.json；
 * 2. jar 在就走 jar 里的真 CntvSpider（api=csp_CntvSpider）调 homeContent；
 * 3. jar 不在 / 没权限 / 加载失败，就走内置 TestSpider 兜底，验证链路本身。
 *
 * 验证结果三种去处：logcat 的 [spider-verify] 行、屏幕上的 Toast、
 * Download/spider-verify.txt（文件管理器直接能看）。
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
    private static String lastVerifySource;
    private static String lastVerifyJson;
    private static int lastVerifyClassCount = -1;
    private static String lastVerifyNote = "";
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

    public static String getLastVerifySource() {
        return lastVerifySource;
    }

    public static String getLastVerifyJson() {
        return lastVerifyJson;
    }

    public static int getLastVerifyClassCount() {
        return lastVerifyClassCount;
    }

    public static String getLastVerifyNote() {
        return lastVerifyNote;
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
            if (!tryJar(app, cntv)) {
                tryBuiltin(app);
            }
        } catch (Throwable e) {
            Log.e(TAG, "spider init failed", e);
            SpiderLog.log("verify fail: " + e);
        }
        showToast(app);
    }

    /** 走 jar 里的真 CntvSpider。成功且 class 非空返回 true，否则返回 false 让调用方走兜底。 */
    private static boolean tryJar(Application app, Site cntv) {
        String jarPath = api.getConfig().getSpiderJar();
        File jar = new File(jarPath);
        if (!jar.isFile()) {
            lastVerifyNote = "jar not found: " + jarPath;
            Log.w(TAG, "[spider-verify] jar not found: " + jarPath + "，先用内置测试站；把 sojar.jar 放到这个路径再重启 App 就走 jar");
            return false;
        }
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            lastVerifyNote = "jar exists but no all-files access permission";
            Log.w(TAG, "[spider-verify] jar exists but no all-files access: 请到 设置 → 应用 → WebMonkey → 授予“所有文件访问权限”，再重启 App；这次先用内置测试站");
            openAllFilesAccessSettings(app);
            return false;
        }
        try {
            String json = api.homeContent("cntv");
            int n = classCount(json);
            lastVerifySource = "jar:CntvSpider";
            lastVerifyJson = json;
            lastVerifyClassCount = n;
            if (n > 0) {
                lastVerifyNote = "";
            } else {
                String raw = json == null ? "null" : (json.length() > 200 ? json.substring(0, 200) + "..." : json);
                lastVerifyNote = "jar homeContent returned " + n + " classes; raw=" + raw + "; error=" + api.getLastError();
            }
            SpiderLog.log("verify jar done class=" + n + (lastVerifyNote.isEmpty() ? "" : " note=" + lastVerifyNote));
            Log.i(TAG, "[spider-verify] jar CntvSpider homeContent: class=" + n + " json=" + json);
            return n > 0;
        } catch (Throwable e) {
            lastVerifyNote = "jar load failed: " + e;
            SpiderLog.log("verify jar fail: " + e);
            Log.e(TAG, "[spider-verify] jar CntvSpider failed: " + e.getMessage());
            return false;
        }
    }

    /** 兜底：内置 TestSpider，只验证 SiteApi 链路本身，不依赖 jar。 */
    private static void tryBuiltin(Application app) {
        try {
            Spider spider = new TestSpider();
            spider.init(app.getApplicationContext(), "");
            String json = spider.homeContent(true);
            int n = classCount(json);
            lastVerifySource = "builtin:TestSpider";
            lastVerifyJson = json;
            lastVerifyClassCount = n;
            Log.i(TAG, "[spider-verify] builtin TestSpider homeContent: class=" + n + " json=" + json);
        } catch (Throwable e) {
            Log.e(TAG, "[spider-verify] builtin TestSpider failed", e);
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

    /** 把验证结果弹到屏幕上，并写进 Download/spider-verify.txt。 */
    private static void showToast(final Application app) {
        final String text;
        if (lastVerifyClassCount >= 0) {
            text = "[spider-verify] " + lastVerifySource + " class=" + lastVerifyClassCount;
        } else {
            text = "[spider-verify] 验证失败，见 logcat";
        }
        writeResultFile(app, text);
        Runtime.run(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(app.getApplicationContext(), text, Toast.LENGTH_LONG).show();
            }
        });
    }

    /**
     * 把验证结果写进 Download 目录（spider-verify.txt），文件管理器打开就能看。
     * 用 MediaStore 写，Android 10+ 不需要额外权限；写失败再兜底到 App 专属目录。
     */
    private static void writeResultFile(Application app, String text) {
        String noteLine = lastVerifyNote.isEmpty() ? "" : "note: " + lastVerifyNote + "\n";
        String content = text + "\n" + noteLine + (lastVerifyJson == null ? "" : lastVerifyJson + "\n");
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, "spider-verify.txt");
                values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    OutputStream os = app.getContentResolver().openOutputStream(uri);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                    Log.i(TAG, "[spider-verify] result written to Download/spider-verify.txt");
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "[spider-verify] MediaStore write failed: " + e.getMessage());
            }
        }
        try {
            File dir = app.getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, "spider-verify.txt");
            FileWriter w = new FileWriter(f, false);
            w.write(content);
            w.close();
            Log.i(TAG, "[spider-verify] result written to " + f.getAbsolutePath());
        } catch (Exception e) {
            Log.w(TAG, "[spider-verify] write result file failed: " + e.getMessage());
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
