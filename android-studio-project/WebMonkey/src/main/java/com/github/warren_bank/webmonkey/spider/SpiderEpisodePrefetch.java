package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;

/**
 * fix58：分集头部预取（多线程）+ 滑动窗口缓存。
 *
 * 目标：点开一集就立刻出声/出画面。做法不是等整集下完，而是把“头部”
 *（每集开头的 2MB）提前下好放本地；起播时播放器先吃本地头部，剩下的
 * 字节由本地中继服务（SpiderPrefetchServer）从源地址边下边吐，中间
 * 不断、不卡在头部末尾。
 *
 * 窗口（用户 2026-12-03 19:37 定）：只预取当前集相邻的两三集——
 * 播放时是下一集、下下集、再往后一集（当前+1..+3），窗口跟着当前集
 * 滑动；详情页刚打开还没播时，只预取第 1 集和第 2 集（下标 0、1）。
 * 切到下一集时窗口跟着滑动，离当前集远了的旧头部顺手清掉，别攒着。
 *
 * 只下头部，不下整集；一次最多 3 集；每集头部上限 2MB；全部头部
 * 总上限 100MB（超了删最旧的）。预取失败、没网、源地址要嗅探
 *（parse==1）、m3u8 播放列表时不强求，只记日志不弹错。
 *
 * 开关/上限全写死在下面常量里（移动数据下不做区分——本轮先不做
 * WiFi 判断，只靠“只下头部 + 最多 3 集 + 100MB 总上限”节流）。
 * 日志只记长度和集下标，不记完整 URL 和内容。
 */
public class SpiderEpisodePrefetch {

    /** 总开关（写死）。关掉就整个 fix58 不工作，行为回到 fix38 之前。 */
    public static final boolean ENABLED = true;

    /** 每集头部最多下这么多字节（2MB）。 */
    public static final int HEAD_BYTES = 2 * 1024 * 1024;

    /** 播放时往前看几集（当前+1..+WINDOW_AHEAD）。 */
    public static final int WINDOW_AHEAD = 3;

    /** 详情页刚打开时预取前几集（下标 0..DETAIL_COUNT-1）。 */
    public static final int DETAIL_COUNT = 2;

    /** 全部头部缓存总上限（100MB），超了删最旧的。 */
    public static final long CACHE_MAX_BYTES = 100L * 1024 * 1024;

    /** 预取线程池并行路数（3 路，和窗口大小一致）。 */
    private static final int POOL_SIZE = 3;

    /** 单个头部下载的连接/读取超时。 */
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;

    private static final String CACHE_SUBDIR = "episode-prefetch";

    private static final Object poolLock = new Object();
    private static ExecutorService pool;

    /** 正在跑的头部下载任务：key -> Future（切集/退出时取消用）。 */
    private static final ConcurrentHashMap<String, Future<?>> activeTasks =
            new ConcurrentHashMap<String, Future<?>>();
    /** 正在跑的下载任务的连接：key -> HttpURLConnection（取消时 disconnect，解开卡住的读）。 */
    private static final ConcurrentHashMap<String, HttpURLConnection> activeConns =
            new ConcurrentHashMap<String, HttpURLConnection>();

    private SpiderEpisodePrefetch() {
    }

    // ---------------------------------------------------------------------------------------------
    // 键与缓存文件
    // ---------------------------------------------------------------------------------------------

    /** 缓存键：siteKey + 集地址的 md5（只记 hash，不把地址写进文件名）。 */
    public static String keyFor(String siteKey, String epUrl) {
        return md5Hex((siteKey == null ? "" : siteKey) + "\n" + (epUrl == null ? "" : epUrl));
    }

    /** 媒体地址的 md5（写进 meta 侧栏，起播时校验头部是不是属于正在播的这个地址；切音质换了地址就对不上，自动退回源地址）。 */
    public static String mediaKeyFor(String mediaUrl) {
        return md5Hex(mediaUrl == null ? "" : mediaUrl);
    }

    public static File getCacheDir(Context ctx) {
        if (ctx == null) return null;
        File base = ctx.getCacheDir();
        if (base == null) return null;
        File dir = new File(base, CACHE_SUBDIR);
        try {
            if (!dir.exists()) dir.mkdirs();
        } catch (Throwable ignored) {
        }
        return dir.exists() ? dir : null;
    }

    public static File headFile(Context ctx, String key) {
        File dir = getCacheDir(ctx);
        if (dir == null || key == null) return null;
        return new File(dir, key + ".head");
    }

    /** meta 侧栏：第一行是整文件总字节数（不知道就 -1），第二行是媒体地址的 md5。 */
    public static File metaFile(Context ctx, String key) {
        File dir = getCacheDir(ctx);
        if (dir == null || key == null) return null;
        return new File(dir, key + ".meta");
    }

    /** 这集的头部是不是已缓存好（文件存在且长度 > 0，且 meta 里记的媒体地址和现在要播的地址对得上）。 */
    public static boolean hasHeadFor(Context ctx, String siteKey, String epUrl, String mediaUrl) {
        if (!ENABLED || ctx == null) return false;
        String key = keyFor(siteKey, epUrl);
        File head = headFile(ctx, key);
        if (head == null || !head.exists() || head.length() <= 0) return false;
        String want = mediaKeyFor(mediaUrl);
        String[] meta = readMeta(ctx, key);
        if (meta == null || meta.length < 2) return false;
        return want.equals(meta[1]);
    }

    /** 读 meta 侧栏：返回 [总字节数（字符串）, 媒体地址 md5]，读不到返回 null。 */
    public static String[] readMeta(Context ctx, String key) {
        File meta = metaFile(ctx, key);
        if (meta == null || !meta.exists()) return null;
        try {
            byte[] bytes = readAll(meta);
            if (bytes == null) return null;
            String text = new String(bytes, "UTF-8");
            String[] lines = text.split("\n");
            if (lines.length < 2) return null;
            return new String[]{lines[0].trim(), lines[1].trim()};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** meta 里的总字节数（不知道返回 -1）。 */
    public static long totalSizeFor(Context ctx, String key) {
        String[] meta = readMeta(ctx, key);
        if (meta == null) return -1;
        try {
            return Long.parseLong(meta[0]);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 窗口：播放时当前+1..+3，详情页是第 1、2 集
    // ---------------------------------------------------------------------------------------------

    /** 播放页入口：当前集是 currentIndex 时，把窗口滑到 {current+1, +2, +3}。 */
    public static void updateWindow(Context ctx, String siteKey, String flag,
            List<SpiderHelper.Episode> eps, int currentIndex) {
        if (!ENABLED || ctx == null || eps == null || eps.isEmpty()) return;
        // 要留下的下标：当前集（正在播，头部可能还在被中继读，别删）+ 往后 3 集。
        boolean[] keep = new boolean[eps.size()];
        if (currentIndex >= 0 && currentIndex < eps.size()) keep[currentIndex] = true;
        for (int i = 1; i <= WINDOW_AHEAD; i++) {
            int idx = currentIndex + i;
            if (idx >= 0 && idx < eps.size()) keep[idx] = true;
        }
        // 离窗口远了的旧头部：取消在跑的下载，删文件（只清本剧的，别动别的剧）。
        for (int i = 0; i < eps.size(); i++) {
            if (keep[i]) continue;
            SpiderHelper.Episode ep = eps.get(i);
            if (ep == null || ep.url == null || ep.url.length() == 0) continue;
            String key = keyFor(siteKey, ep.url);
            cancelTask(key);
            deleteHead(ctx, key);
        }
        // 窗口里的集（按 +1、+2、+3 的顺序排队）：没缓存、没在下，就提交下载。
        for (int i = 1; i <= WINDOW_AHEAD; i++) {
            int idx = currentIndex + i;
            if (idx < 0 || idx >= eps.size()) continue;
            SpiderHelper.Episode ep = eps.get(idx);
            if (ep == null || ep.url == null || ep.url.length() == 0) continue;
            String key = keyFor(siteKey, ep.url);
            if (hasHeadFile(ctx, key)) continue;
            if (activeTasks.containsKey(key)) continue;
            submitHeadTask(ctx, siteKey, flag, ep.url, key);
        }
    }

    /** 详情页入口：刚打开还没播，只预取第 1 集和第 2 集（下标 0、1）。不删别的缓存。 */
    public static void prefetchDetailHeads(Context ctx, String siteKey, String flag,
            List<SpiderHelper.Episode> eps) {
        if (!ENABLED || ctx == null || eps == null || eps.isEmpty()) return;
        for (int idx = 0; idx < DETAIL_COUNT && idx < eps.size(); idx++) {
            SpiderHelper.Episode ep = eps.get(idx);
            if (ep == null || ep.url == null || ep.url.length() == 0) continue;
            String key = keyFor(siteKey, ep.url);
            if (hasHeadFile(ctx, key)) continue;
            if (activeTasks.containsKey(key)) continue;
            submitHeadTask(ctx, siteKey, flag, ep.url, key);
        }
    }

    /** 退出播放 / 切走时停掉无用的预取线程（只停下载，不删已缓存好的头部文件）。 */
    public static void cancelAll() {
        for (Map.Entry<String, Future<?>> e : activeTasks.entrySet()) {
            try {
                e.getValue().cancel(true);
            } catch (Throwable ignored) {
            }
        }
        for (Map.Entry<String, HttpURLConnection> e : activeConns.entrySet()) {
            try {
                e.getValue().disconnect();
            } catch (Throwable ignored) {
            }
        }
        activeTasks.clear();
        activeConns.clear();
    }

    /** 取消某一集的在跑下载（窗口滑走时用）。 */
    public static void cancelTask(String key) {
        if (key == null) return;
        Future<?> f = activeTasks.remove(key);
        if (f != null) {
            try {
                f.cancel(true);
            } catch (Throwable ignored) {
            }
        }
        HttpURLConnection c = activeConns.remove(key);
        if (c != null) {
            try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean hasHeadFile(Context ctx, String key) {
        File head = headFile(ctx, key);
        return head != null && head.exists() && head.length() > 0;
    }

    private static void deleteHead(Context ctx, String key) {
        try {
            File head = headFile(ctx, key);
            if (head != null && head.exists()) head.delete();
        } catch (Throwable ignored) {
        }
        try {
            File meta = metaFile(ctx, key);
            if (meta != null && meta.exists()) meta.delete();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 起播：本地中继地址
    // ---------------------------------------------------------------------------------------------

    /**
     * 要播某一集时调：这集头部已缓存好且属于正在播的这个媒体地址，就返回本地
     * 中继地址（http://127.0.0.1:端口/ep/&lt;key&gt;），播放器播它就能立刻
     * 出声/出画面；否则返回 null，播放器照常走源地址（退路，不能让没缓存
     * 的集播不了）。只记 key 的前 8 位和长度，不记 URL。
     */
    public static String relayUrlFor(Context ctx, String siteKey, String epUrl,
            String mediaUrl, Map<String, String> headers) {
        if (!ENABLED || ctx == null || mediaUrl == null || mediaUrl.length() == 0) return null;
        if (isPlaylistUrl(mediaUrl)) return null;
        String key = keyFor(siteKey, epUrl);
        File head = headFile(ctx, key);
        if (head == null || !head.exists() || head.length() <= 0) return null;
        String[] meta = readMeta(ctx, key);
        if (meta == null || meta.length < 2) return null;
        if (!mediaKeyFor(mediaUrl).equals(meta[1])) return null;
        long total = totalSizeFor(ctx, key);
        String url = SpiderPrefetchServer.register(key, mediaUrl, headers, head, total);
        if (url == null) return null;
        SpiderLog.log("native prefetch play local key=" + shortKey(key)
                + " head=" + head.length() + " total=" + total);
        return url;
    }

    /** 播放器切集/退出时把不再用的中继登记清掉（不断开正在播的连接，只是不再接受新请求）。 */
    public static void unregisterRelay(String siteKey, String epUrl) {
        if (siteKey == null || epUrl == null) return;
        SpiderPrefetchServer.unregister(keyFor(siteKey, epUrl));
    }

    /** m3u8 播放列表不做头部预取（列表本身是小文本，头部的概念不适用；分段预取是另一回事）。 */
    public static boolean isPlaylistUrl(String url) {
        if (url == null) return true;
        String lower = url.toLowerCase();
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);
        return lower.endsWith(".m3u8") || lower.contains("/m3u8/");
    }

    // ---------------------------------------------------------------------------------------------
    // 头部下载（3 路并行）
    // ---------------------------------------------------------------------------------------------

    private static ExecutorService getPool() {
        synchronized (poolLock) {
            if (pool == null || pool.isShutdown()) {
                pool = Executors.newFixedThreadPool(POOL_SIZE, new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "ep-prefetch");
                        t.setDaemon(true);
                        return t;
                    }
                });
            }
            return pool;
        }
    }

    private static void submitHeadTask(final Context ctx, final String siteKey,
            final String flag, final String epUrl, final String key) {
        try {
            Future<?> f = getPool().submit(new Runnable() {
                @Override
                public void run() {
                    downloadHead(ctx, siteKey, flag, epUrl, key);
                }
            });
            activeTasks.put(key, f);
        } catch (Throwable e) {
            SpiderLog.log("native prefetch submit fail key=" + shortKey(key));
        }
    }

    /**
     * 下某一集的头部：先调 playerContent 拿直链（parse==1 要嗅探的跳过，
     * m3u8 播放列表跳过），再用 Range 只拉开头 2MB 写进缓存。失败只记
     * 日志，不抛、不弹。跑一半被取消就删临时文件。
     */
    private static void downloadHead(Context ctx, String siteKey, String flag,
            String epUrl, String key) {
        HttpURLConnection conn = null;
        File tmp = null;
        try {
            if (Thread.currentThread().isInterrupted()) return;
            SiteApi api = SpiderHelper.getApi(ctx);
            if (api == null) return;
            String json = api.playerContent(siteKey, flag, epUrl, "[]");
            SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
            if (info == null || info.url == null || info.url.length() == 0) return;
            if (info.parse != 0) return;
            String mediaUrl = info.url;
            if (isPlaylistUrl(mediaUrl)) return;
            if (Thread.currentThread().isInterrupted()) return;

            conn = (HttpURLConnection) new URL(mediaUrl).openConnection();
            activeConns.put(key, conn);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            if (info.headers != null) {
                for (Map.Entry<String, String> e : info.headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        try {
                            conn.setRequestProperty(e.getKey(), e.getValue());
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            conn.setRequestProperty("Range", "bytes=0-" + (HEAD_BYTES - 1));
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) return;
            String contentType = conn.getContentType();
            if (contentType != null) {
                String ct = contentType.toLowerCase();
                if (ct.contains("text/html") || ct.contains("mpegurl")
                        || ct.contains("application/x-mpegurl")
                        || ct.contains("application/vnd.apple.mpegurl")) {
                    return;
                }
            }
            long total = -1;
            String contentRange = conn.getHeaderField("Content-Range");
            if (contentRange != null) {
                int slash = contentRange.lastIndexOf('/');
                if (slash >= 0) {
                    try {
                        total = Long.parseLong(contentRange.substring(slash + 1).trim());
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (total < 0) {
                long cl = conn.getContentLengthLong();
                if (code == 200 && cl > 0) total = cl;
            }

            File dir = getCacheDir(ctx);
            if (dir == null) return;
            tmp = new File(dir, key + ".tmp");
            InputStream in = null;
            OutputStream out = null;
            long written = 0;
            try {
                in = conn.getInputStream();
                out = new FileOutputStream(tmp);
                byte[] buf = new byte[32 * 1024];
                int n;
                while (written < HEAD_BYTES
                        && (n = in.read(buf, 0, (int) Math.min(buf.length, HEAD_BYTES - written))) != -1) {
                    if (Thread.currentThread().isInterrupted()) return;
                    out.write(buf, 0, n);
                    written += n;
                }
                out.flush();
            } finally {
                try {
                    if (out != null) out.close();
                } catch (Throwable ignored) {
                }
                try {
                    if (in != null) in.close();
                } catch (Throwable ignored) {
                }
            }
            if (written <= 0) return;
            if (Thread.currentThread().isInterrupted()) return;
            File head = headFile(ctx, key);
            if (head == null) return;
            if (head.exists()) head.delete();
            if (!tmp.renameTo(head)) return;
            tmp = null;
            writeMeta(ctx, key, total, mediaKeyFor(mediaUrl));
            SpiderLog.log("native prefetch ep head len=" + written + " key=" + shortKey(key));
            pruneCache(ctx);
        } catch (Throwable e) {
            SpiderLog.log("native prefetch ep fail key=" + shortKey(key));
        } finally {
            activeTasks.remove(key);
            activeConns.remove(key);
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
            if (tmp != null) {
                try {
                    tmp.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void writeMeta(Context ctx, String key, long total, String mediaMd5) {
        File meta = metaFile(ctx, key);
        if (meta == null) return;
        FileWriter w = null;
        try {
            w = new FileWriter(meta, false);
            w.write(Long.toString(total));
            w.write("\n");
            w.write(mediaMd5 == null ? "" : mediaMd5);
            w.write("\n");
            w.flush();
        } catch (Throwable ignored) {
        } finally {
            try {
                if (w != null) w.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 总量超 100MB 时删最旧的头部（按最后修改时间），直到回到上限以内；顺手清掉没头的 meta 和过期的 tmp。 */
    private static void pruneCache(Context ctx) {
        File dir = getCacheDir(ctx);
        if (dir == null) return;
        try {
            File[] files = dir.listFiles();
            if (files == null) return;
            ArrayList<File> heads = new ArrayList<File>();
            long total = 0;
            for (int i = 0; i < files.length; i++) {
                File f = files[i];
                String name = f.getName();
                if (name.endsWith(".head")) {
                    heads.add(f);
                    total += f.length();
                } else if (name.endsWith(".tmp")) {
                    if (System.currentTimeMillis() - f.lastModified() > 60 * 60 * 1000) {
                        try {
                            f.delete();
                        } catch (Throwable ignored) {
                        }
                    }
                } else if (name.endsWith(".meta")) {
                    String base = name.substring(0, name.length() - 5);
                    File head = new File(dir, base + ".head");
                    if (!head.exists()) {
                        try {
                            f.delete();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            if (total <= CACHE_MAX_BYTES) return;
            File[] sorted = heads.toArray(new File[heads.size()]);
            Arrays.sort(sorted, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    long d = a.lastModified() - b.lastModified();
                    return d < 0 ? -1 : (d > 0 ? 1 : 0);
                }
            });
            for (int i = 0; i < sorted.length && total > CACHE_MAX_BYTES; i++) {
                long len = sorted[i].length();
                if (sorted[i].delete()) total -= len;
                String name = sorted[i].getName();
                String base = name.substring(0, name.length() - 5);
                try {
                    new File(dir, base + ".meta").delete();
                } catch (Throwable ignored) {
                }
            }
            SpiderLog.log("native prefetch prune total=" + total);
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 小工具
    // ---------------------------------------------------------------------------------------------

    private static String shortKey(String key) {
        if (key == null) return "";
        return key.length() > 8 ? key.substring(0, 8) : key;
    }

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] bytes = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (int i = 0; i < bytes.length; i++) {
                int v = bytes[i] & 0xff;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString((s == null ? "" : s).hashCode() & 0x7fffffff);
        }
    }

    private static byte[] readAll(File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 64 * 1024)];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) != -1) {
                off += n;
            }
            if (off < buf.length) {
                byte[] out = new byte[off];
                System.arraycopy(buf, 0, out, 0, off);
                return out;
            }
            return buf;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
