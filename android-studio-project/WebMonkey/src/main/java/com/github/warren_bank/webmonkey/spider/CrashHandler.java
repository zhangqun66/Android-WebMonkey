package com.github.warren_bank.webmonkey.spider;

import android.app.Application;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 兜底崩溃记录器（第 1 期诊断用）。
 *
 * 安卓里任何线程没接住的异常/错误都会杀掉整个进程，所以 jar 里抛一个
 * Error（比如 NoClassDefFoundError）App 就会“一打开就关闭”，还看不到原因。
 * 这里先把堆栈写进 Download/crash.txt（文件管理器直接能看），再交给系统
 * 原来的处理器（该关还是关，但原因留下来了）。
 * 在 App.onCreate 最前面装一次。
 */
public class CrashHandler implements Thread.UncaughtExceptionHandler {

    private static final String TAG = CrashHandler.class.getSimpleName();

    private final Application app;
    private final Thread.UncaughtExceptionHandler prev;

    public static void install(Application app) {
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        if (prev instanceof CrashHandler) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(app, prev));
        Log.i(TAG, "crash handler installed");
    }

    private CrashHandler(Application app, Thread.UncaughtExceptionHandler prev) {
        this.app = app;
        this.prev = prev;
    }

    @Override
    public void uncaughtException(Thread t, Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            String text = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date())
                    + " thread=" + t.getName() + "\n" + sw.toString();
            writeCrashFile(text);
        } catch (Exception ignored) {
        }
        if (prev != null) prev.uncaughtException(t, e);
    }

    private void writeCrashFile(String text) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, "crash.txt");
                values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    OutputStream os = app.getContentResolver().openOutputStream(uri);
                    os.write(text.getBytes("UTF-8"));
                    os.close();
                    Log.i(TAG, "crash written to Download/crash.txt");
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "MediaStore crash write failed: " + e.getMessage());
            }
        }
        try {
            File dir = app.getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, "crash.txt");
            FileWriter w = new FileWriter(f, false);
            w.write(text);
            w.close();
            Log.i(TAG, "crash written to " + f.getAbsolutePath());
        } catch (Exception e) {
            Log.w(TAG, "crash write failed: " + e.getMessage());
        }
    }
}
