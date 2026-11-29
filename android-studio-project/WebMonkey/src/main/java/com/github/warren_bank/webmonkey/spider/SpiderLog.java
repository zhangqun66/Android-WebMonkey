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

import java.io.File;
import java.io.FileWriter;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * SpiderLog：spider 执行过程的流水账，写进 Download/spider-debug.txt。
 * 用途：页面一直转圈、数据出不来时，看这个文件就知道卡在哪一步。
 * App 启动验证、桥方法调用、页面 JS 的关键步骤都会往里记一行（带时间）。
 *
 * 重要：记日志绝不能卡主流程。上一版每记一行都在调用线程上同步做一次
 * MediaStore 查询 + 全文件重写，而 JS 的 B.log() 是同步桥调用，会把页面
 * 的 JS 线程整个卡住——日志本身成了转圈的元凶（19:03:37 showHome 跑完后，
 * homeContent 再也没被调到，就是这么卡住的）。
 * 这一版：log() 只把行追加到内存就返回；专门一个后台写线程负责落盘，
 * 攒够了或每秒最多写一次；写文件用追加模式（"wa"），不再每次重写全文；
 * 文件 Uri 只查一次就缓存起来。写失败也不影响主流程（只记 logcat）。
 */
public class SpiderLog {

    private static final String TAG = "spider-debug";
    private static final String FILE_NAME = "spider-debug.txt";
    private static final int MAX_CHARS = 200000;
    private static final long FLUSH_INTERVAL_MS = 1000;

    private static final Object lock = new Object();
    private static final StringBuilder history = new StringBuilder();
    private static final StringBuilder pending = new StringBuilder();
    private static Context appContext;
    private static Uri cachedUri;
    private static boolean writerStarted = false;

    public static void init(Context ctx) {
        if (ctx == null) return;
        synchronized (lock) {
            appContext = ctx.getApplicationContext();
            startWriterLocked();
            lock.notifyAll();
        }
    }

    /** 记一行：时间 + 内容；只写内存就返回，绝不碰文件（不卡调用线程）。 */
    public static void log(String msg) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date()) + " " + msg;
        Log.i(TAG, line);
        synchronized (lock) {
            history.append(line).append("\n");
            pending.append(line).append("\n");
            if (history.length() > MAX_CHARS) {
                int cut = history.indexOf("\n", history.length() - MAX_CHARS);
                if (cut > 0) history.delete(0, cut + 1);
            }
            if (pending.length() > MAX_CHARS) {
                int cut = pending.indexOf("\n", pending.length() - MAX_CHARS);
                if (cut > 0) pending.delete(0, cut + 1);
            }
            startWriterLocked();
            lock.notifyAll();
        }
    }

    private static void startWriterLocked() {
        if (writerStarted) return;
        writerStarted = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                writerLoop();
            }
        }, "spider-log-writer");
        t.setDaemon(true);
        t.start();
    }

    /** 后台写线程：有新行就追加落盘，最多每秒写一次；没活就睡着等。 */
    private static void writerLoop() {
        for (;;) {
            String chunk;
            Context ctx;
            synchronized (lock) {
                while (pending.length() == 0 || appContext == null) {
                    try { lock.wait(FLUSH_INTERVAL_MS); } catch (InterruptedException ignored) { return; }
                }
                chunk = pending.toString();
                pending.setLength(0);
                ctx = appContext;
            }
            try {
                writeChunk(ctx, chunk);
            } catch (Throwable e) {
                Log.w(TAG, "write chunk failed: " + e.getMessage());
            }
            synchronized (lock) {
                try { lock.wait(FLUSH_INTERVAL_MS); } catch (InterruptedException ignored) { return; }
            }
        }
    }

    private static void writeChunk(Context ctx, String chunk) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Uri uri = getUri(ctx);
                if (uri != null) {
                    try {
                        OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wa");
                        os.write(chunk.getBytes("UTF-8"));
                        os.close();
                        return;
                    } catch (Exception appendFailed) {
                        // 追加失败（比如 Uri 失效）：整文件重写一次兜底
                        cachedUri = null;
                        uri = getUri(ctx);
                        if (uri != null) {
                            String all;
                            synchronized (lock) { all = history.toString(); }
                            OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt");
                            os.write(all.getBytes("UTF-8"));
                            os.close();
                            return;
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "MediaStore write failed: " + e.getMessage());
            }
        }
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            FileWriter w = new FileWriter(new File(dir, FILE_NAME), true);
            w.write(chunk);
            w.close();
        } catch (Exception e) {
            Log.w(TAG, "fallback write failed: " + e.getMessage());
        }
    }

    /** 文件 Uri 只解析/创建一次，之后缓存起来，不再每次查询。 */
    private static Uri getUri(Context ctx) {
        if (cachedUri != null) return cachedUri;
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.DISPLAY_NAME + "=?",
                    new String[]{FILE_NAME}, null);
            if (c != null && c.moveToFirst()) {
                cachedUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                return cachedUri;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME);
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            cachedUri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            return cachedUri;
        } catch (Exception e) {
            Log.w(TAG, "MediaStore insert failed: " + e.getMessage());
            return null;
        }
    }
}
