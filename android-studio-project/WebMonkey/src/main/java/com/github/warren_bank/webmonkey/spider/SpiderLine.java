package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;

import java.io.File;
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
 *   file    —— 手机上 /storage/emulated/0/lz/ 或 /storage/emulated/0/Download/
 *              里的 *.json 文件（要“所有文件访问”权限才读得到，没有就只剩内置项）；
 *   url     —— 用户输入的 http(s) 配置链接，现下载现用。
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
        return Line.fromPref(prefs(ctx).getString(PREF_KEY_LINE, DEFAULT_LINE));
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
     * 扫本地线路文件：/storage/emulated/0/lz/ 和 /storage/emulated/0/Download/
     * 里的 *.json。没有“所有文件访问”权限时 File.listFiles() 直接返回 null，
     * 调用方只会看到内置项，不报错。
     * 第 11 期 fix12：第一次调用时全量扫一遍并缓存，之后直接用缓存，不再扫磁盘。
     */
    public static synchronized List<Line> scanLocalLines() {
        if (cachedLocalLines != null) return new ArrayList<Line>(cachedLocalLines);
        List<Line> out = new ArrayList<Line>();
        String[] dirs = new String[] {
                "/storage/emulated/0/lz/",
                "/storage/emulated/0/Download/" };
        for (int i = 0; i < dirs.length; i++) {
            try {
                File dir = new File(dirs[i]);
                File[] files = dir.listFiles();
                if (files == null) continue;
                for (int j = 0; j < files.length; j++) {
                    File f = files[j];
                    if (!f.isFile()) continue;
                    String name = f.getName();
                    if (!name.toLowerCase().endsWith(".json")) continue;
                    out.add(new Line(KIND_FILE, name, f.getAbsolutePath()));
                }
            } catch (Throwable ignored) {
            }
        }
        Collections.sort(out, new Comparator<Line>() {
            @Override
            public int compare(Line a, Line b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        cachedLocalLines = out;
        return new ArrayList<Line>(out);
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
     */
    private static String cachedLinePref = null;
    private static String cachedFileSig = null;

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
            // 第 11 期：把本次扫到的 py/js/cj 动态站点并进配置（host 在前，按 key 去重），再建 SiteApi。
            SpiderSources.mergeDynamicSites(config);
            SpiderHelper.setApi(new SiteApi(ctx, config));
            SpiderLog.log("native line applied: " + line.toPref()
                    + " sites=" + config.getSites().size());
            cachedLinePref = pref;
            cachedFileSig = sig;
            return true;
        } catch (Throwable e) {
            SpiderLog.log("native line apply failed: " + line.toPref() + " err=" + e);
            return false;
        }
    }
}
