package com.github.warren_bank.webmonkey.reading;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * ReadCover：书封面异步加载 + 内存缓存（不用 Glide/Picasso，不加依赖）。
 * 列表滚动时复用的行会先清掉旧图，图回来时只填给 tag 还是同一个地址的行。
 */
public class ReadCover {
    private static final int MAX_KB = 8 * 1024;
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(MAX_KB) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            try { return value.getByteCount() / 1024; } catch (Throwable ignored) { return 100; }
        }
    };

    public static void loadInto(final ImageView iv, final String url) {
        if (iv == null) return;
        if (url == null || url.length() == 0) {
            iv.setImageDrawable(null);
            iv.setTag(null);
            return;
        }
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            iv.setTag(url);
            iv.setImageBitmap(cached);
            return;
        }
        iv.setTag(url);
        iv.setImageDrawable(null);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Bitmap bm = download(url);
                    if (bm != null) CACHE.put(url, bm);
                    final Bitmap f = bm;
                    iv.post(new Runnable() {
                        @Override
                        public void run() {
                            if (url.equals(iv.getTag()) && f != null) iv.setImageBitmap(f);
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        }).start();
    }

    private static Bitmap download(String urlSpec) {
        HttpURLConnection c = null;
        InputStream in = null;
        try {
            URL u = new URL(urlSpec);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36");
            if (c.getResponseCode() != 200) return null;
            in = c.getInputStream();
            return BitmapFactory.decodeStream(in);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (c != null) c.disconnect();
        }
    }
}
