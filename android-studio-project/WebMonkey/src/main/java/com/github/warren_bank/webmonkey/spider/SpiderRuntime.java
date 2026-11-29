package com.github.warren_bank.webmonkey.spider;

import android.app.Application;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import com.github.catvod.Runtime;
import com.github.catvod.crawler.Spider;

import org.json.JSONObject;

import android.content.ContentValues;
import android.net.Uri;
import android.provider.MediaStore;
import android.widget.Toast;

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
 * 验证门：logcat 里搜 [spider-verify]，看 class=N 是否大于 0。
 * 在 Termux 里：logcat -d | grep "spider-verify"
 *
 * 注意：故意不调 jar 的 Init.init（它会拉起 jar 自带的 8082/8083/
 * 18080/18088 服务）。宿主走 SiteApi 直接调 Spider 接口，两套入口
 * 不能并行；如需调试 jar 自带服务，显式调 JarLoader.initJarServers()。
 */
public class SpiderRuntime {

    private static final String TAG = SpiderRuntime.class.getSimpleName();

    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static SiteApi api;
    private static String lastVerifySource;
    private static String lastVerifyJson;
    private static int lastVerifyClassCount = -1;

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

    private static void verify(Application app) {
        try {
            SpiderConfig config = SpiderConfig.load(app, "spider-config.json");
            Log.i(TAG, "config loaded: spider=" + config.getSpiderJar() + ", sites=" + config.getSites().size());
            api = new SiteApi(app, config);
            Site cntv = config.getSite("cntv");
            if (cntv == null) {
                Log.w(TAG, "[spider-verify] config has no site key=cntv");
                return;
            }
            if (!tryJar(cntv)) {
                tryBuiltin(app);
            }
        } catch (Exception e) {
            Log.e(TAG, "spider init failed", e);
        }
        showToast(app);
    }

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
     * 注意：之前那版写到了 App 专属目录（Android/data/...），Android 11+ 上别的
     * 应用和文件管理器都进不去，等于白写了，这版改过来。
     */
    private static void writeResultFile(Application app, String text) {
        String content = text + "\n" + (lastVerifyJson == null ? "" : lastVerifyJson + "\n");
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
