package com.github.warren_bank.webmonkey.spider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * fix62：远程 spider jar 缓存。
 *
 * 线路配置里的 spider 字段不一定是本地 jar 路径——TVBox 的常见写法是
 * 远程 jar 地址 + ";md5;" + MD5（地址常伪装成 .jpg 图片链接，例如
 * http://.../xxx.jpg;md5;e6f918b56ed581000d9c5e2c12fc4771）。
 * WebMonkey 原来的 JarLoader.load() 只认本地文件，拿到远程地址就报
 * "jar not found"（用户 2026-12-03 20:35 日志：aiwex.json 的 295 个源
 * 全是这个错）。
 *
 * TVBox 的做法（开源 TVBoxOS JarLoader.java：loadLiveJar /
 * loadJarInternal / getSpider 三段，已核对）：
 *   1. 按 ";md5;" 拆成下载地址 + 期望 MD5（没有就是空）；
 *   2. 缓存文件 = 私有目录 getFilesDir()/csp/<MD5(地址)>.jar；
 *   3. 有 MD5 且缓存文件的 MD5 对得上就直接用，否则下载；没 MD5 时
 *      缓存一周内有效（isWeekAgo），过期重下。
 * 这里照着做，两处不同：
 *   - 目录用 getFilesDir()/spider-jars/（私有目录，和 TVBox 一致——
 *     jar 要持久保存、供 DexClassLoader 加载，不能放进随时可能被系统
 *     清掉的 getCacheDir()）；
 *   - 文件名用 MD5(地址 + ";" + 期望MD5)，不用原文件名（原文件名是
 *     .jpg，存成 .jar 会乱；MD5 变了就换个文件重下，旧文件自然失效）。
 * 下载下来的本地 jar 再交给 JarLoader.load()（它只认本地文件）。
 * 本地路径的 spider 不走这里，原样返回。
 *
 * 只在后台线程调（下载是同步阻塞的；SiteApi.getSpider 只在后台调）。
 * 失败抛 IllegalArgumentException（"jar not found: <原字段>"），
 * 调用方本来就会把它记成 homeContent 失败，不闪退、不吞成空源。
 * 伪装地址不按后缀或 Content-Type 判断是不是 jar——只管把字节下下来，
 * MD5 校验 + DexClassLoader 加载结果说了算。
 */
public class SpiderJarCache {

    /** 缓存子目录（getFilesDir() 下面，和 TVBox 的 files/csp/ 一个意思）。 */
    public static final String CACHE_DIR_NAME = "spider-jars";

    /** 连接/读取超时（jar 几个 MB，读超时放宽到 60 秒）。 */
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 60000;

    /** 单个 jar 上限 32MB，防超大响应撑爆存储。 */
    public static final long MAX_JAR_BYTES = 32L * 1024 * 1024;

    /** 没给 MD5 时缓存有效期 7 天（TVBox 的 isWeekAgo 规矩）。 */
    private static final long NO_MD5_MAX_AGE_MS = 7L * 24 * 3600 * 1000;

    /** MD5 对不上时重下一次（再对不上就报错，不无限重试）。 */
    private static final int MAX_ATTEMPTS = 2;

    /** spider 字段里的 MD5 分隔符（TVBox 写法：url;md5;hash）。 */
    private static final String MD5_SEP = ";md5;";

    /**
     * 把 spider 字段解析成本地 jar 路径。
     * 本地路径原样返回；http(s) 地址下载到私有缓存再返回缓存路径。
     *
     * @param filesDir Context.getFilesDir()（私有目录，jar 持久保存）
     * @param spiderField 配置里的 spider 字段（本地路径或 url[;md5;hash]）
     * @return 本地 jar 绝对路径（可直接交给 JarLoader.load）
     */
    public static String resolve(File filesDir, String spiderField) throws Exception {
        if (spiderField == null || spiderField.length() == 0) return spiderField;
        String url = spiderField;
        String expectMd5 = "";
        int sep = spiderField.indexOf(MD5_SEP);
        if (sep >= 0) {
            url = spiderField.substring(0, sep);
            expectMd5 = spiderField.substring(sep + MD5_SEP.length()).trim();
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return spiderField;  // 本地路径，不动
        }
        if (filesDir == null) throw new IllegalArgumentException("jar not found: " + spiderField);
        synchronized (SpiderJarCache.class) {
            return resolveLocked(filesDir, spiderField, url, expectMd5);
        }
    }

    private static String resolveLocked(File filesDir, String spiderField, String url, String expectMd5) throws Exception {
        File dir = new File(filesDir, CACHE_DIR_NAME);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalArgumentException("jar not found: " + spiderField);
        }
        String key = md5Hex(url + ";" + expectMd5);
        File cache = new File(dir, key + ".jar");
        // 缓存命中：有 MD5 就验 MD5，没 MD5 就看 7 天内有没有下过。
        if (cache.isFile()) {
            if (expectMd5.length() > 0) {
                String actual = fileMd5(cache);
                if (expectMd5.equalsIgnoreCase(actual)) {
                    SpiderLog.log("native jar cache hit key=" + key.substring(0, 8) + " md5 ok len=" + cache.length());
                    return cache.getAbsolutePath();
                }
                SpiderLog.log("native jar cache md5 mismatch key=" + key.substring(0, 8) + " redownload");
            } else if (System.currentTimeMillis() - cache.lastModified() < NO_MD5_MAX_AGE_MS) {
                SpiderLog.log("native jar cache hit key=" + key.substring(0, 8) + " no md5 fresh len=" + cache.length());
                return cache.getAbsolutePath();
            }
        }
        // 没命中：下载。MD5 对不上删了重下一次；下载本身失败（网络/HTTP/
        // 超限）不重试，直接报错。
        Exception lastErr = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            File tmp = new File(dir, key + ".tmp");
            boolean md5Mismatch = false;
            try {
                download(url, tmp);
                if (expectMd5.length() > 0 && !expectMd5.equalsIgnoreCase(fileMd5(tmp))) {
                    md5Mismatch = true;
                    throw new IllegalStateException("md5 mismatch");
                }
                if (cache.exists() && !cache.delete()) {
                    throw new IllegalStateException("cannot replace cache");
                }
                if (!tmp.renameTo(cache)) {
                    copyFile(tmp, cache);  // rename 跨分区会失败，退回复制
                    tmp.delete();
                }
                SpiderLog.log("native jar download ok key=" + key.substring(0, 8) + " attempt=" + attempt + " len=" + cache.length());
                return cache.getAbsolutePath();
            } catch (Throwable e) {
                lastErr = (e instanceof Exception) ? (Exception) e : new Exception(e);
                if (tmp.exists()) tmp.delete();
                SpiderLog.log("native jar download fail key=" + key.substring(0, 8) + " attempt=" + attempt + " err=" + e);
                if (!md5Mismatch) break;
            }
        }
        throw new IllegalArgumentException("jar not found: " + spiderField, lastErr);
    }

    /** 下一个 jar 到临时文件（流式写盘，不进内存；不按后缀/Content-Type 判断）。 */
    private static void download(String urlText, File dest) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlText);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("http " + code);
            }
            InputStream is = conn.getInputStream();
            OutputStream os = new FileOutputStream(dest);
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            try {
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_JAR_BYTES) throw new IllegalStateException("jar too large");
                    os.write(buf, 0, n);
                }
            } finally {
                try { is.close(); } catch (Throwable ignored) {}
                try { os.close(); } catch (Throwable ignored) {}
            }
            SpiderLog.log("native jar download bytes=" + total + " url len=" + urlText.length());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        InputStream is = new FileInputStream(src);
        OutputStream os = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = is.read(buf)) != -1) os.write(buf, 0, n);
        } finally {
            try { is.close(); } catch (Throwable ignored) {}
            try { os.close(); } catch (Throwable ignored) {}
        }
    }

    /** 字符串的 MD5（小写 hex）。 */
    public static String md5Hex(String s) throws Exception {
        return md5Hex(s.getBytes("UTF-8"));
    }

    /** 字节数组的 MD5（小写 hex）。 */
    public static String md5Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        return toHex(md.digest(data));
    }

    /** 文件的 MD5（小写 hex，流式读）。 */
    public static String fileMd5(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        InputStream is = new FileInputStream(f);
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = is.read(buf)) != -1) md.update(buf, 0, n);
        } finally {
            try { is.close(); } catch (Throwable ignored) {}
        }
        return toHex(md.digest());
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (int i = 0; i < b.length; i++) {
            sb.append(Character.forDigit((b[i] >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b[i] & 0xF, 16));
        }
        return sb.toString();
    }
}
