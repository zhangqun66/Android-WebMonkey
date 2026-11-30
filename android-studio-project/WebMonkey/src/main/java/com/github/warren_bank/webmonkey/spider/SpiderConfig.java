package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.google.gson.Gson;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 最小版 SpiderConfig（只做四件事，不抄 TVBox 的 ApiConfig 全文）：
 * 1. 读 assets 里的 spider-config.json（第 1 期只支持本地文件，不走远程下载）；
 * 2. 解析 spider 字段（jar 本地路径）；
 * 3. 解析 sites 建 Site 列表。
 *
 * 配置里多余的字段（parses / lives / rules / flags / _sites_later 等）
 * Gson 默认忽略，第 1 期用不上。
 */
public class SpiderConfig {

    private String spider;
    private List<Site> sites;

    /** 配置文件所在的目录（loadFromFile 时记下，供 fix4 的 api 路径解析用；Gson 不碰它）。 */
    private transient File baseDir;

    public static SpiderConfig load(Context context, String assetName) throws Exception {
        InputStream is = context.getAssets().open(assetName);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
        is.close();
        return parse(new String(out.toByteArray(), "UTF-8"));
    }

    /** 从手机上的文件读配置（选线路时用，例如 /storage/emulated/0/lz/xxx.json）。 */
    public static SpiderConfig loadFromFile(String path) throws Exception {
        if (path == null || path.length() == 0) throw new IllegalArgumentException("path is empty");
        File f = new File(path);
        if (!f.isFile()) throw new IllegalArgumentException("config file not found: " + path);
        FileInputStream is = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
        is.close();
        SpiderConfig config = parse(new String(out.toByteArray(), "UTF-8"));
        // 第 6 期 fix4：记下配置文件所在目录，站点 api 里的相对文件路径
        // （例如 ../py/sy/文件.py）也要按这个目录解析（见 resolveApiPath）。
        config.baseDir = f.getParentFile();
        // 第 6 期 fix3：相对 jar 路径按配置文件所在目录解析（TVBox 的规矩）。
        config.resolveSpiderAgainst(f.getParentFile());
        return config;
    }

    /**
     * 相对 spider 路径按配置文件所在目录解析（TVBox 的规矩）：
     * 线路文件在 /storage/emulated/0/lz/aa.json，spider 写 "./yt.jar"
     * 或裸文件名 "yt.jar"，都解析成 /storage/emulated/0/lz/yt.jar。
     * 绝对路径（以 / 开头）和 http(s) 链接不动。
     * 注意：loadFromUrl 的相对 spider 不走这里——相对 URL 的 jar 没法
     * 直接当本地文件加载，超出本轮范围。
     */
    public void resolveSpiderAgainst(File dir) {
        if (spider == null || spider.length() == 0) return;
        if (spider.startsWith("/") || spider.startsWith("http://") || spider.startsWith("https://")) return;
        if (dir == null) return;
        String resolved;
        try {
            // getCanonicalPath 会把 "./" 和 "../" 消掉，日志里就是干净的绝对路径。
            resolved = new File(dir, spider).getCanonicalPath();
        } catch (Throwable ignored) {
            resolved = new File(dir, spider).getAbsolutePath();
        }
        SpiderLog.log("native line: spider resolved " + spider + " -> " + resolved);
        spider = resolved;
    }

    /**
     * 第 6 期 fix4：站点 api 里的相对文件路径按配置文件所在目录解析
     * （TVBox 的规矩，和 fix3 的 spider 解析一样）：
     * 线路文件在 /storage/emulated/0/lz/aa.json，api 写 "../py/sy/文件.py"，
     * 解析成 /storage/emulated/0/py/sy/文件.py；写 "./py/demo.py" 或裸文件名
     * "demo.py"，解析成 /storage/emulated/0/lz/py/demo.py。
     * 绝对路径（以 / 开头）和 http(s) 链接不动。
     * 注意：URL 线路没有本地目录，相对路径按 /storage/emulated/0/lz/ 解析
     * （TVBox 线路文件一般就放在 /lz/；不猜别的目录）。
     */
    public String resolveApiPath(String path) {
        if (path == null || path.length() == 0) return path;
        if (path.startsWith("/") || path.startsWith("http://") || path.startsWith("https://")) return path;
        File dir = baseDir != null ? baseDir : new File("/storage/emulated/0/lz/");
        try {
            // getCanonicalPath 会把 "./" 和 "../" 消掉，日志里就是干净的绝对路径。
            return new File(dir, path).getCanonicalPath();
        } catch (Throwable ignored) {
            return new File(dir, path).getAbsolutePath();
        }
    }

    /** 从 http(s) 链接下载配置（选线路时用；必须在后台线程调，超时 10 秒）。 */
    public static SpiderConfig loadFromUrl(String urlText) throws Exception {
        if (urlText == null || urlText.length() == 0) throw new IllegalArgumentException("url is empty");
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlText);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("http " + code + " " + urlText);
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            is.close();
            return parse(new String(out.toByteArray(), "UTF-8"));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** JSON 文本 → SpiderConfig（三种加载入口共用）。 */
    public static SpiderConfig parse(String json) throws Exception {
        SpiderConfig config = new Gson().fromJson(json, SpiderConfig.class);
        if (config == null) throw new IllegalStateException("empty config");
        if (config.sites == null) config.sites = new ArrayList<Site>();
        return config;
    }

    /** jar 本地路径，例如 /storage/emulated/0/lz/sojar.jar */
    public String getSpiderJar() {
        return spider;
    }

    /** 换线路时用：线路配置里没写 spider 就沿用内置配置的 jar 路径。 */
    public void setSpiderJar(String jar) {
        spider = jar;
    }

    public List<Site> getSites() {
        return sites;
    }

    public Site getSite(String key) {
        if (key == null) return null;
        for (Site site : sites) {
            if (key.equals(site.getKey())) return site;
        }
        return null;
    }

    /** 加一个站点：已有相同 key 的先删掉再加（去重），否则直接 append；sites 为 null 时先建一个。 */
    public void addSite(Site s) {
        if (s == null) return;
        if (sites == null) sites = new ArrayList<Site>();
        for (int i = sites.size() - 1; i >= 0; i--) {
            Site old = sites.get(i);
            if (old != null && s.getKey() != null && s.getKey().equals(old.getKey())) sites.remove(i);
        }
        sites.add(s);
    }
}
