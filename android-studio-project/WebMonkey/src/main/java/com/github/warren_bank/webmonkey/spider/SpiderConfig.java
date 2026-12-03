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

    /**
     * 从 http(s) 链接下载配置（选线路时用；必须在后台线程调，超时 10 秒）。
     *
     * fix61：按 TVBox 的做法载入——有些线路做了伪装，浏览器打开看着像
     * 一个站点或一张图片，实际是编码/加密过的配置。下载回来的整段内容
     * 先过 SpiderConfigDecode 解码（明文 JSON / 宽松 JSON / 图片隐写
     * **+Base64 / CatVod 2423 AES / 纯 Base64，按内容自动识别），
     * 解不开才报错（只记类型和长度，不记内容），调用方留在旧线路。
     * 地址本身也可以就是配置（TVBox 的“8位随机字符**Base64”写法）：
     * url 里含 ** 时 ** 后面的部分就是 base64 配置，不用联网。
     * 响应体上限 4MB（和 TVBox 探测工具一致，防超大图片撑爆内存）。
     */
    public static final int MAX_CONFIG_BYTES = 4 * 1024 * 1024;

    /**
     * fix68：URL 的 host 是中文域名时转 punycode（IDN.toASCII），其余原样。
     * 任何异常都返回原串（调用方按原来的错处理）。相对路径/无 host/IP
     * 字面量/IPv6/纯 ASCII host 一律不动；端口/路径/查询原样保留。
     * 注意：** 形式的配置地址（TVBox 8位随机字符**Base64）不要走这里，
     * loadFromUrl 里先判 embedded（decodeAddressPayload）再调这个方法。
     */
    public static String toAsciiUrl(String urlText) {
        if (urlText == null) return null;
        try {
            URL u = new URL(urlText);
            String host = u.getHost();
            if (host == null || host.length() == 0) return urlText;
            if (host.indexOf(':') >= 0) return urlText; // IPv6 字面量，不动
            String ascii = java.net.IDN.toASCII(host);
            if (ascii.equals(host)) return urlText;
            return new URL(u.getProtocol(), ascii, u.getPort(), u.getFile()).toString();
        } catch (Throwable ignored) {
            return urlText;
        }
    }

    public static SpiderConfig loadFromUrl(String urlText) throws Exception {
        if (urlText == null || urlText.length() == 0) throw new IllegalArgumentException("url is empty");
        String embedded = SpiderConfigDecode.decodeAddressPayload(urlText);
        if (embedded != null) {
            SpiderLog.log("native config url embedded base64 len=" + embedded.length());
            return parse(embedded);
        }
        HttpURLConnection conn = null;
        try {
            // fix68：中文域名（IDN）转 punycode。Java 的 HttpURLConnection
            // 不会自动做 IDN 转换，new URL("http://www.嗷呜.cc/tv") 发请求
            // 时 DNS 直接失败（http=000），fix61 的解码根本没机会跑。
            // 先把 host 转成 ASCII（www.xn--nsr30b.cc）再建 URL；
            // 显示/日志仍用原始 urlText。重定向是 HttpURLConnection
            // 默认跟随（这里没关），服务器回的 Location 本身就是
            // punycode ASCII（实测 /tv 302 到 http://www.xn--nsr30b.cc/），
            // 相对跳转按 ASCII 基础地址解析，也没问题。
            URL url = new URL(toAsciiUrl(urlText));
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
            int total = 0;
            boolean truncated = false;
            while ((n = is.read(buf)) != -1) {
                if (total + n > MAX_CONFIG_BYTES) {
                    out.write(buf, 0, MAX_CONFIG_BYTES - total);
                    total = MAX_CONFIG_BYTES;
                    truncated = true;
                    break;
                }
                out.write(buf, 0, n);
                total += n;
            }
            is.close();
            if (truncated) {
                SpiderLog.log("native config url truncated at 4MB: " + urlText);
            }
            byte[] raw = out.toByteArray();
            String json = SpiderConfigDecode.decodeConfigBytes(raw);
            if (json == null) {
                throw new IllegalStateException("config decode failed: not plain/base64/stego/aes2423 len="
                        + raw.length + " url=" + urlText);
            }
            return parse(json);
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
        // fix68：配置保持纯净（只含本线路 host 站），py/js/cj 动态源
        // 不在配置里；配置里找不到时再查动态组缓存（进程内一次性
        // 扫描，和原来 mergeDynamicSites 并进来的同一批 Site 对象，
        // host 优先——key 冲突时配置里的先赢，和原来一样）。首页/
        // 选源/详情/搜索/代理按 key 找 Site 全走这里，不用各处改。
        return SpiderSources.findDynamicSite(key);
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
