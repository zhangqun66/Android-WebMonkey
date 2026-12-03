package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * SpiderLine：第 6 期 fix2“选线路”。
 *
 * TVBox 点播进站前先选线路，这里照搬：点菜单「影视」先弹选线路窗口，
 * 再进首页。三种线路：
 *   builtin —— assets/spider-config.json（内置线路，央视等）；
 *   file    —— lines.json 里写明的某个配置 JSON 文件；
 *   url     —— lines.json 里写明的某个 http(s) 配置链接。
 *
 * fix59：线路只读专用文件 /storage/emulated/0/lz/lines.json，不再扫
 * /lz/ 和 Download/ 里的全部 *.json——别的 JSON（书源、采集源、aa.json
 * 之外的数据文件）不再混进线路列表，避免误点。lines.json 格式：
 *   {"lines": [{"name": "主线路", "file": "aa.json", "enabled": true},
 *              {"name": "远程线路", "url": "https://…/c.json"},
 *              {"name": "内置线路", "builtin": true}]}
 * 每条线路至少要：name（显示名）；file / url / builtin 三选一（配置来源，
 * file 相对路径按 /storage/emulated/0/lz/ 解析）；enabled（默认 true，
 * false 就隐藏）。lines.json 没有 / 读不出 / 一条有效线路都没有时，
 * 只剩内置线路，App 照常用。
 *
 * 上次选的线路记在 SharedPreferences "spider_ui" 的 "line" 里，
 * 值是 builtin / file:<绝对路径> / url:<链接>；下次进影视还弹窗口确认/切换。
 *
 * 换线路的生效方式：SpiderHomeActivity 的后台线程里先调 applyLine()，
 * 读到新配置就 new 一个 SiteApi 交给 SpiderHelper.setApi()——新 SiteApi
 * 自带全新的 spider 缓存，旧站点的 spider 实例跟着旧 SiteApi 一起丢掉。
 * 加载失败就返回 false，调用方留在旧线路（一般是内置线路）继续用。
 */
public class SpiderLine {

    public static final String KIND_BUILTIN = "builtin";
    public static final String KIND_FILE = "file";
    public static final String KIND_URL = "url";

    private static final String PREF_KEY_LINE = "line";
    private static final String DEFAULT_LINE = KIND_BUILTIN;

    /** 演示源的 ext 指向的路径（spider-demo/demo.py、demo.js 要用户先拷过去）。 */
    public static final String DEMO_PY_PATH = "/storage/emulated/0/lz/py/demo.py";
    public static final String DEMO_JS_PATH = "/storage/emulated/0/lz/js/demo.js";

    /** fix59：线路定义的专用文件。只读它，不再扫目录里的全部 *.json。 */
    public static final String LINES_FILE = "/storage/emulated/0/lz/lines.json";
    /** file 字段是相对路径时，按这个目录解析。 */
    public static final String LINES_DIR = "/storage/emulated/0/lz/";

    /** 一条线路：kind + 显示名 + 取值（文件路径或链接，内置线路为空）。 */
    public static class Line {
        public final String kind;
        public final String name;
        public final String value;

        public Line(String kind, String name, String value) {
            this.kind = kind == null ? KIND_BUILTIN : kind;
            this.name = name == null ? "" : name;
            this.value = value == null ? "" : value;
        }

        /** 存在 prefs 里的写法：builtin / file:<路径> / url:<链接>。 */
        public String toPref() {
            if (KIND_FILE.equals(kind)) return KIND_FILE + ":" + value;
            if (KIND_URL.equals(kind)) return KIND_URL + ":" + value;
            return KIND_BUILTIN;
        }

        public static Line fromPref(String pref) {
            if (pref == null || pref.length() == 0) return builtin();
            if (pref.startsWith(KIND_FILE + ":")) {
                String path = pref.substring((KIND_FILE + ":").length());
                File f = new File(path);
                return new Line(KIND_FILE, f.getName(), path);
            }
            if (pref.startsWith(KIND_URL + ":")) {
                String url = pref.substring((KIND_URL + ":").length());
                return new Line(KIND_URL, url, url);
            }
            return builtin();
        }

        public static Line builtin() {
            return new Line(KIND_BUILTIN, "内置线路", "");
        }

        public boolean isBuiltin() {
            return KIND_BUILTIN.equals(kind);
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE);
    }

    /** 上次选的线路（默认内置）。 */
    public static Line getSavedLine(Context ctx) {
        Line line = Line.fromPref(prefs(ctx).getString(PREF_KEY_LINE, DEFAULT_LINE));
        return withDisplayName(line);
    }

    /**
     * fix65：prefs 里只存 kind:value（url:/file:），显示名丢了；
     * fromPref 拿 url（或文件名）当 name，线路 tab 就显示一长串链接
     * （21:42 截图：https://9280.kstore.vip/aiwex.json (296)）。
     * 从 lines.json 里按 kind+value 找回配置名（王二小线路）；
     * 找不到（lines.json 改了/删了这条，或远程输入的链接）才回退
     * 到 fromPref 的名字。内置线路不用找。
     */
    private static Line withDisplayName(Line line) {
        if (line == null || line.isBuiltin()) return line;
        try {
            for (Line cand : scanLocalLines()) {
                if (cand.kind.equals(line.kind) && cand.value.equals(line.value)) {
                    return cand;
                }
            }
        } catch (Throwable ignored) {
        }
        return line;
    }

    public static void saveLine(Context ctx, Line line) {
        if (line == null) line = Line.builtin();
        prefs(ctx).edit().putString(PREF_KEY_LINE, line.toPref()).apply();
        SpiderLog.log("native line saved: " + line.toPref());
    }

    // 第 11 期 fix12：线路文件列表只扫一次（进应用后第一次），之后用缓存；
    // 应用重启重新扫。运行中放进来的新线路文件要重启才可见。
    private static List<Line> cachedLocalLines = null;

    /**
     * fix59：读专用线路文件 lines.json（/storage/emulated/0/lz/lines.json），
     * 不再扫 /lz/ 和 Download/ 里的全部 *.json。
     * 格式：{"lines": [{"name", "file" | "url" | "builtin", "enabled"}]}。
     * file 相对路径按 /storage/emulated/0/lz/ 解析，绝对路径直接用；
     * 不存在的 file、没写 file/url/builtin 的条目、enabled=false 的条目、
     * 以及 cj.json（它不是线路配置）都跳过并记日志。
     * 文件没有 / 读不出 / 解析失败 / 一条有效线路都没有时返回空列表，
     * 调用方只剩内置线路，App 照常用。
     * 第 11 期 fix12：第一次调用时全量读一遍并缓存，之后直接用缓存，不再读磁盘。
     */
    public static synchronized List<Line> scanLocalLines() {
        if (cachedLocalLines != null) return new ArrayList<Line>(cachedLocalLines);
        List<Line> out = parseLinesFile();
        Collections.sort(out, new Comparator<Line>() {
            @Override
            public int compare(Line a, Line b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        cachedLocalLines = out;
        SpiderLog.log("native line scan file=" + LINES_FILE + " count=" + out.size());
        return new ArrayList<Line>(out);
    }

    /** fix60：清掉线路列表缓存，下次 scanLocalLines() 重新读 lines.json。
     * 浏览器菜单“选择线路”打开时调一次：改了 lines.json 不用重启 App
     * 就能看到新线路。只清列表缓存，不动 applyLine 的线路缓存。 */
    public static synchronized void refreshLocalLines() {
        cachedLocalLines = null;
    }

    /** 解析 lines.json，返回有效线路（builtin/file/url 三种）。 */
    private static List<Line> parseLinesFile() {
        List<Line> out = new ArrayList<Line>();
        try {
            File f = new File(LINES_FILE);
            if (!f.isFile()) {
                SpiderLog.log("native line file not found: " + LINES_FILE + " (only builtin)");
                return out;
            }
            InputStream is = new FileInputStream(f);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = is.read(tmp)) != -1) buf.write(tmp, 0, n);
            is.close();
            String content = new String(buf.toByteArray(), "UTF-8").trim();
            if (content.startsWith("\uFEFF")) content = content.substring(1);
            JSONObject root = new JSONObject(content);
            JSONArray arr = root.optJSONArray("lines");
            if (arr == null) {
                SpiderLog.log("native line file has no lines array: " + LINES_FILE);
                return out;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "").trim();
                if (name.length() == 0) continue;
                if (!o.optBoolean("enabled", true)) continue;
                if (o.optBoolean("builtin", false)) {
                    out.add(new Line(KIND_BUILTIN, name, ""));
                    continue;
                }
                String url = o.optString("url", "").trim();
                if (url.length() > 0) {
                    out.add(new Line(KIND_URL, name, url));
                    continue;
                }
                String file = o.optString("file", "").trim();
                if (file.length() > 0) {
                    File cfg = new File(file);
                    if (!cfg.isAbsolute()) cfg = new File(LINES_DIR, file);
                    // cj.json 不是线路配置（采集源文件），跳过，和原来扫目录时的规矩一样。
                    if ("cj.json".equalsIgnoreCase(cfg.getName())) continue;
                    if (!cfg.isFile()) {
                        SpiderLog.log("native line skip missing file: " + name + " -> " + cfg.getAbsolutePath());
                        continue;
                    }
                    out.add(new Line(KIND_FILE, name, cfg.getAbsolutePath()));
                    continue;
                }
                SpiderLog.log("native line skip no file/url/builtin: " + name);
            }
        } catch (Throwable e) {
            SpiderLog.log("native line parse fail: " + LINES_FILE + " err=" + e);
            return new ArrayList<Line>();
        }
        return out;
    }

    /** 有没有“所有文件访问”权限（API 30+ 才有这个概念，低版本直接算有）。 */
    public static boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT < 30) return true;
        try {
            return Environment.isExternalStorageManager();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 按线路读配置：内置走 assets，文件走路径，链接走下载。 */
    public static SpiderConfig loadConfig(Context ctx, Line line) throws Exception {
        if (line == null || line.isBuiltin()) {
            return SpiderConfig.load(ctx, "spider-config.json");
        }
        if (KIND_FILE.equals(line.kind)) {
            return SpiderConfig.loadFromFile(line.value);
        }
        if (KIND_URL.equals(line.kind)) {
            return SpiderConfig.loadFromUrl(line.value);
        }
        return SpiderConfig.load(ctx, "spider-config.json");
    }

    /**
     * 把保存的线路应用到当前共用的 SiteApi（首页后台线程里调）。
     * 所有线路一律读配置、new 一个 SiteApi 交给 SpiderHelper.setApi()
     * （新 SiteApi 自带全新的 spider 缓存，旧站点的 spider 实例跟着
     * 旧 SiteApi 一起丢掉），并记一行应用成功的日志。
     *
     * 第 6 期 fix3：以前内置线路在这里直接 return true、什么都不做，
     * 沿用启动时建好的 SiteApi——可一旦之前切过文件线路，共用 SiteApi
     * 已经被换成文件线路那份了，再切回内置就丢了，首页还留在旧线路
     * 的 58 个站上。现在内置也照样重建 SiteApi。
     *
     * 读失败返回 false，调用方留在旧线路继续用，不要清掉已有 api。
     *
     * 第 11 期 fix9（切源卡顿）：loadHome 每次切源都调这里，之前线路没变
     * 也照样重读配置、new 一个 SiteApi——spider 缓存、JarLoader 的
     * DexClassLoader 全丢掉，下次 getSpider 重新拷 jar、重新加载、
     * spider 重新 init，切一次源就白白重做一遍。线路没变时直接沿用
     * 当前共用 SiteApi（配置解析、jar 加载、spider 实例全省掉），
     * 切回之前用过的源连 spider 都是热的。缓存键 = 线路 pref + 文件签名
     * （mtime|长度；内置线路没有文件，签名为空串）。url 线路不缓存，
     * 每次都重新下载，和以前一样。换线路（pref 变了）或文件被改过
     * （签名变了）就重新建，和以前一样。
     *
     * fix67：url 线路现在也缓存（TTL 10 分钟），因为上面那句“不缓存”就是
     * 21:59 用户问的“点一个源为啥一直重新载入 jar”的根因——王二小这种
     * url 线路每次点源都重拉配置、new SiteApi、蜘蛛缓存全丢、Guard 蜘蛛
     * 重新初始化（每个源 1–12 秒）。TTL 内同 pref 直接复用当前 SiteApi，
     * 蜘蛛是热的；TTL 过了或换线路照旧重拉重建。远程配置本身会变，TTL
     * 不能太长，10 分钟是折中。
     */
    private static String cachedLinePref = null;
    private static String cachedFileSig = null;

    /** fix67：URL 线路的上次成功应用时间（毫秒）。 */
    private static long cachedUrlAppliedAt = 0;
    /** fix67：URL 线路缓存有效期 10 分钟。 */
    private static final long URL_LINE_TTL_MS = 600_000L;

    /** 文件线路的签名：mtime|长度；内置线路返回 ""；url 线路返回 null（不缓存）。 */
    private static String lineFileSig(Line line) {
        if (line == null || line.isBuiltin()) return "";
        if (KIND_URL.equals(line.kind)) return null;
        try {
            File f = new File(line.value);
            return f.lastModified() + "|" + f.length();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean applyLine(Context ctx) {
        Line line = getSavedLine(ctx);
        String pref = line.toPref();
        String sig = lineFileSig(line);
        if (sig != null && pref.equals(cachedLinePref) && sig.equals(cachedFileSig)) {
            SpiderLog.log("native line apply cache hit: " + pref);
            return true;
        }
        // fix67：URL 线路 TTL 缓存。url 线路的 sig 是 null，上面那行缓存检查
        // 永远进不去，所以每次点源都重拉配置、new SiteApi、蜘蛛缓存全丢、
        // Guard 蜘蛛重新初始化（每个源 1–12 秒）——这就是 21:59 用户问的
        // “点一个源为啥一直重新载入 jar”。同 pref 且上次应用在 10 分钟内，
        // 直接复用当前共用 SiteApi，蜘蛛是热的；TTL 过了或换线路（pref 变了）
        // 照旧重拉重建并更新时间戳。
        if (KIND_URL.equals(line.kind) && pref.equals(cachedLinePref)
                && System.currentTimeMillis() - cachedUrlAppliedAt < URL_LINE_TTL_MS) {
            SpiderLog.log("native line apply cache hit url ttl: " + pref);
            return true;
        }
        try {
            SpiderConfig config = loadConfig(ctx, line);
            if (config.getSpiderJar() == null || config.getSpiderJar().length() == 0) {
                try {
                    SpiderConfig builtin = SpiderConfig.load(ctx, "spider-config.json");
                    config.setSpiderJar(builtin.getSpiderJar());
                    SpiderLog.log("native line: config has no spider field, use builtin jar="
                            + builtin.getSpiderJar());
                } catch (Throwable ignored) {
                }
            }
            // fix68：配置保持纯净，不再把 py/js/cj 动态站点并进来——
            // 线路的站列表只含配置本身的 host 站（[线路] tab 只列这些）。
            // 动态源的查找走 SpiderConfig.getSite 的回退（先查配置，
            // 再查动态组缓存），点开/详情/搜索/代理都不受影响。
            // 动态源并入那个方法的定义本身不动（保留，供别的路用）。
            SpiderHelper.setApi(new SiteApi(ctx, config));
            SpiderLog.log("native line applied: " + line.toPref()
                    + " sites=" + config.getSites().size());
            cachedLinePref = pref;
            cachedFileSig = sig;
            cachedUrlAppliedAt = System.currentTimeMillis(); // fix67：只在成功应用后更新；失败不延长 TTL
            return true;
        } catch (Throwable e) {
            SpiderLog.log("native line apply failed: " + line.toPref() + " err=" + e);
            return false;
        }
    }
}
