package com.github.warren_bank.webmonkey.spider;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * SpiderLog：spider 执行过程的流水账，写进 Download/spider-debug.txt。
 * 用途：页面一直转圈、数据出不来时，看这个文件就知道卡在哪一步。
 * App 启动验证、桥方法调用、页面 JS 的关键步骤都会往里记一行（带时间）。
 * 写文件失败不影响主流程（只记 logcat）。
 */
public class SpiderLog {

    private static final String TAG = "spider-debug";
    private static final String FILE_NAME = "spider-debug.txt";
    private static final int MAX_CHARS = 200000;

    private static final Object lock = new Object();
    private static final StringBuilder buffer = new StringBuilder();
    private static Context appContext;

    public static void init(Context ctx) {
        if (ctx == null) return;
        appContext = ctx.getApplicationContext();
        synchronized (lock) {
            if (buffer.length() == 0) loadExistingLocked(appContext);
        }
    }

    /** 记一行：时间 + 内容；同时写 logcat，方便 Termux 用 grep 看。 */
    public static void log(String msg) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date()) + " " + msg;
        Log.i(TAG, line);
        synchronized (lock) {
            buffer.append(line).append("\n");
            trimLocked();
            if (appContext != null) writeLocked(appContext);
        }
    }

    private static void trimLocked() {
        if (buffer.length() > MAX_CHARS) {
            int cut = buffer.indexOf("\n", buffer.length() - MAX_CHARS);
            if (cut > 0) buffer.delete(0, cut + 1);
        }
    }

    /** 进程重启后把上次文件里的旧记录读回来接着写，不断档。 */
    private static void loadExistingLocked(Context ctx) {
        if (Build.VERSION.SDK_INT < 29) return;
        try {
            Uri uri = findExisting(ctx);
            if (uri == null) return;
            InputStream is = ctx.getContentResolver().openInputStream(uri);
            if (is == null) return;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = is.read(tmp)) >= 0) out.write(tmp, 0, n);
            is.close();
            String old = out.toString("UTF-8");
            if (old.length() > MAX_CHARS) old = old.substring(old.length() - MAX_CHARS);
            buffer.append(old);
            if (buffer.length() > 0 && buffer.charAt(buffer.length() - 1) != '\n') buffer.append("\n");
        } catch (Exception ignored) {
        }
    }

    private static void writeLocked(Context ctx) {
        String content = buffer.toString();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Uri uri = findExisting(ctx);
                if (uri == null) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME);
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                }
                if (uri != null) {
                    OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt");
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "MediaStore write failed: " + e.getMessage());
            }
        }
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            FileWriter w = new FileWriter(new File(dir, FILE_NAME), false);
            w.write(content);
            w.close();
        } catch (Exception e) {
            Log.w(TAG, "fallback write failed: " + e.getMessage());
        }
    }

    private static Uri findExisting(Context ctx) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.DISPLAY_NAME + "=?",
                    new String[]{FILE_NAME}, null);
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }
}
