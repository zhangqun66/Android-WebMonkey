package com.github.warren_bank.webmonkey.spider;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PosterLoader：最小版异步海报加载器（不引 Glide/Picasso，项目不让加依赖）。
 *
 * - 4 线程池下载，不堵主线程；
 * - 内存 LRU 缓存（最大内存的 1/8），滑回来不用重新下；
 * - 按目标宽度 360px 降采样解码，省内存；
 * - ImageView 打上 url 当 tag，加载完先对 tag，GridView 复用时不会串图；
 * - 不发 Referer（和 WebView 版 referrerpolicy="no-referrer" 一致）。
 */
public class PosterLoader {

    private static final String TAG = PosterLoader.class.getSimpleName();
    private static final int THREADS = 4;
    private static final int TARGET_WIDTH = 360;

    private static ExecutorService pool;
    private static LruCache<String, Bitmap> cache;

    private static synchronized ExecutorService getPool() {
        if (pool == null || pool.isShutdown()) {
            pool = Executors.newFixedThreadPool(THREADS);
        }
        return pool;
    }

    private static synchronized LruCache<String, Bitmap> getCache() {
        if (cache == null) {
            int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
            final int sizeKb = Math.max(4096, maxKb / 8);
            cache = new LruCache<String, Bitmap>(sizeKb) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount() / 1024;
                }
            };
        }
        return cache;
    }

    /** 异步加载海报进 ImageView；没图（url 为空）就保持隐藏，露出后面的首字占位。 */
    public static void loadInto(final ImageView view, final String url) {
        if (view == null) return;
        if (url == null || url.length() == 0) {
            view.setVisibility(ImageView.INVISIBLE);
            return;
        }
        Bitmap hit = getCache().get(url);
        if (hit != null && !hit.isRecycled()) {
            view.setImageBitmap(hit);
            view.setVisibility(ImageView.VISIBLE);
            return;
        }
        view.setTag(url);
        view.setVisibility(ImageView.INVISIBLE);
        getPool().execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = download(url);
                if (bmp == null) return;
                getCache().put(url, bmp);
                view.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!url.equals(view.getTag())) return; // 已复用给别的图，不画
                        view.setImageBitmap(bmp);
                        view.setVisibility(ImageView.VISIBLE);
                    }
                });
            }
        });
    }

    private static Bitmap download(String urlStr) {
        HttpURLConnection conn = null;
        InputStream is = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36");
            conn.connect();
            if (conn.getResponseCode() / 100 != 2) return null;
            // 一次读完，再从字节数组里解两次（先量尺寸降采样，再真解码），只连一次网
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            is = conn.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            byte[] data = out.toByteArray();
            if (data.length == 0) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            int sample = 1;
            while (bounds.outWidth / sample > TARGET_WIDTH) sample *= 2;
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable e) {
            Log.w(TAG, "poster download failed: " + urlStr + " " + e.getMessage());
            return null;
        } finally {
            try { if (is != null) is.close(); } catch (Exception ignored) { }
            if (conn != null) conn.disconnect();
        }
    }
}
