package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * SpiderSources：源分组后端（Phase 11，不碰 UI）。
 *
 * 五组固定顺序 host、py、js、cj、xl，空组也保留。
 * 第 11 期 fix12：只进应用扫一次——py/js 目录、cj.json、线路文件在进程内
 * 第一次调到时全量扫一遍并缓存，之后所有调用（切源、开源弹窗、loadHome）
 * 都直接用缓存，不读目录、不 stat、不重新解析 cj.json。应用重启（冷启动）
 * 重新扫一次；运行中放进来的新文件要重启应用才可见（用户 2026-11-30 明确要求）。
 * （fix9 的 mtime 缓存已撤掉：它每次切源仍要 stat 目录、仍会走合并逻辑。）
 * 第 11 期 fix2：弹窗改成 [线路]/Py/Js/采集源 4 个 tab，xl 组不再单独
 * 展示（线路文件本身就是 xl 的来源，[线路] tab 一级就是它），后端照旧。
 * 所有 IO 调用方都在工作线程，这里不自己开线程。
 * 目录不存在、文件缺失、解析失败一律返回空结果，不崩。
 */
public class SpiderSources {

    public static final String TYPE_HOST = "host";
    public static final String TYPE_PY = "py";
    public static final String TYPE_JS = "js";
    public static final String TYPE_CJ = "cj";
    public static final String TYPE_XL = "xl";
    /** fix60：源弹窗的 [线路] tab——列当前已选线路的全部源（就是下面的
     * HOST 宿主组，tab 名显示当前线路名）。选线路不在弹窗里了，挪到
     * 浏览器 ⋮ 菜单“选择线路”里。TYPE_LINE 还是这个 tab 的 id。 */
    public static final String TYPE_LINE = "line";

    public static final String PY_DIR = "/storage/emulated/0/lz/py/sy/";
    public static final String JS_DIR = "/storage/emulated/0/lz/js/";
    public static final String CJ_FILE = "/storage/emulated/0/lz/cj.json";

    public static final String PREF_LAST_TYPE = "last_source_type";
    public static final String PREF_LAST_KEY = "last_source_key";
    public static final String PREF_LAST_NAME = "last_source_name";
    public static final String PREF_EXCLUDED_JSON = "excluded_sites_json";

    public static class Source {
        public final String type;  // host/py/js/cj/xl
        public final String key;   // host: site key；py/js: 绝对文件路径；cj: 名字；xl: line.toPref()
        public final String name;
        public final Site site;    // host/py/js/cj 一定非空；xl 为 null
        public final SpiderLine.Line line; // 只有 xl 非空

        public Source(String type, String key, String name, Site site, SpiderLine.Line line) {
            this.type = type;
            this.key = key;
            this.name = name;
            this.site = site;
            this.line = line;
        }
    }

    public static class Group {
        public final String type;
        public final String typeName; // host "宿主"，py "Py"，js "Js"，cj "采集源"，xl "额外线路"
        public final List<Source> sites;

        public Group(String type, String typeName, List<Source> sites) {
            this.type = type;
            this.typeName = typeName;
            this.sites = sites;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------------------------------------
    // 扫描
    // ---------------------------------------------------------------------------------------------

    /** 源弹窗的分组。host 组每次用传进来的站列表现拼（内存里已有，不读磁盘；
     * 换线路后宿主站会变，不能缓存）；py/js/cj/xl 四组走进程内一次性缓存
     * （第一次调用时全量扫一遍，之后直接用缓存，不再扫磁盘）。 */
    public static List<Group> scanGroups(Context ctx, List<Site> hostSites) {
        ensureDynamicScanned();
        List<Group> groups = new ArrayList<Group>();

        List<Source> host = new ArrayList<Source>();
        if (hostSites != null) {
            for (int i = 0; i < hostSites.size(); i++) {
                Site site = hostSites.get(i);
                if (site == null || site.getKey() == null) continue;
                String name = site.getName() == null ? site.getKey() : site.getName();
                host.add(new Source(TYPE_HOST, site.getKey(), name, site, null));
            }
        }
        groups.add(new Group(TYPE_HOST, "宿主", host));

        // 列表给一份浅拷贝：Source 本身不可变，调用方只读；拷贝防以后有人原地改列表动了缓存。
        groups.add(new Group(TYPE_PY, "Py", new ArrayList<Source>(cachedPy)));
        groups.add(new Group(TYPE_JS, "Js", new ArrayList<Source>(cachedJs)));
        groups.add(new Group(TYPE_CJ, "采集源", new ArrayList<Source>(cachedCj)));
        groups.add(new Group(TYPE_XL, "额外线路", new ArrayList<Source>(cachedXl)));

        return groups;
    }

    // ---------------------------------------------------------------------------------------------
    // 第 11 期 fix12：进程内一次性扫描
    // ---------------------------------------------------------------------------------------------

    /** 第 11 期 fix12：进应用后第一次调到时全量扫一次并缓存，之后直接用缓存。 */
    private static boolean dynamicScanned = false;
    private static List<Source> cachedPy = null;
    private static List<Source> cachedJs = null;
    private static List<Source> cachedCj = null;
    private static List<Source> cachedXl = null;

    /** 只扫一次：第一次调用时扫 py/js 目录、cj.json、线路文件并缓存；之后直接返回。 */
    private static synchronized void ensureDynamicScanned() {
        if (dynamicScanned) return;
        cachedPy = scanDirSources(PY_DIR, ".py", TYPE_PY);
        SpiderLog.log("native sources py scan dir=" + PY_DIR + " count=" + cachedPy.size());
        cachedJs = scanDirSources(JS_DIR, ".js", TYPE_JS);
        SpiderLog.log("native sources js scan dir=" + JS_DIR + " count=" + cachedJs.size());
        cachedCj = scanCjSources();
        SpiderLog.log("native sources cj scan file=" + CJ_FILE + " count=" + cachedCj.size());
        cachedXl = scanXlSources();
        SpiderLog.log("native sources xl scan count=" + cachedXl.size());
        dynamicScanned = true;
        SpiderLog.log("native sources scan once done");
    }

    /** 扫一个目录下的 *.py / *.js：每个文件一个源，名字=文件名去掉后缀，key=绝对路径，按文件名排序。 */
    private static List<Source> scanDirSources(String dirPath, String suffix, String type) {
        List<Source> out = new ArrayList<Source>();
        try {
            File dir = new File(dirPath);
            File[] files = dir.listFiles();
            if (files == null) return out;
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            String lowerSuffix = suffix.toLowerCase();
            for (int i = 0; i < files.length; i++) {
                File f = files[i];
                if (!f.isFile()) continue;
                String fileName = f.getName();
                if (!fileName.toLowerCase().endsWith(lowerSuffix)) continue;
                String name = fileName.substring(0, fileName.length() - suffix.length());
                if (name.length() == 0) name = fileName;
                String absPath = f.getAbsolutePath();
                // type 3，api 走现有 SiteApi 的 .py/.js 路径路由，ext 留空由 getSpider 填解析后路径。
                Site site = new Site(absPath, name, 3, "csp_" + absPath);
                out.add(new Source(type, absPath, name, site, null));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 读 cj.json：{"api_site":[{"name","api","detail","bz","paichu"}]}，name/api 为空的跳过。 */
    private static List<Source> scanCjSources() {
        List<Source> out = new ArrayList<Source>();
        try {
            File f = new File(CJ_FILE);
            if (!f.isFile()) return out;
            InputStream is = new FileInputStream(f);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = is.read(tmp)) != -1) buf.write(tmp, 0, n);
            is.close();
            String content = new String(buf.toByteArray(), "UTF-8").trim();
            if (content.startsWith("\uFEFF")) content = content.substring(1);
            JSONObject root = new JSONObject(content);
            JSONArray arr = root.optJSONArray("api_site");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "").trim();
                String api = o.optString("api", "").trim();
                if (name.length() == 0 || api.length() == 0) continue;
                // extJson 只含非空字段。
                JSONObject extObj = new JSONObject();
                String detail = o.optString("detail", "").trim();
                String bz = o.optString("bz", "").trim();
                String paichu = o.optString("paichu", "").trim();
                if (detail.length() > 0) extObj.put("detail", detail);
                if (bz.length() > 0) extObj.put("bz", bz);
                if (paichu.length() > 0) extObj.put("paichu", paichu);
                Site site = new Site(name, name, Site.TYPE_CMS, api, extObj.toString());
                out.add(new Source(TYPE_CJ, name, name, site, null));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 线路文件转 xl 源；名字等于 cj.json（忽略大小写）的文件不是线路配置，跳过。 */
    private static List<Source> scanXlSources() {
        List<Source> out = new ArrayList<Source>();
        try {
            List<SpiderLine.Line> lines = SpiderLine.scanLocalLines();
            for (int i = 0; i < lines.size(); i++) {
                SpiderLine.Line line = lines.get(i);
                if (line == null) continue;
                if ("cj.json".equalsIgnoreCase(line.name)) continue;
                out.add(new Source(TYPE_XL, line.toPref(), line.name, null, line));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 把缓存的 py/js/cj 站点并进 config（host 在前，按 key 去重）。供 SpiderLine.applyLine 调用。
     * 第 11 期 fix12：只用进程内一次性缓存，不扫磁盘、不 stat、不重新解析 cj.json。 */
    public static void mergeDynamicSites(SpiderConfig config) {
        if (config == null) return;
        try {
            // 已有的 key（host 在前）一个不碰，只追加缓存里有、且 config 里还没有的动态站点。
            Set<String> existing = new HashSet<String>();
            List<Site> sites = config.getSites();
            if (sites != null) {
                for (int i = 0; i < sites.size(); i++) {
                    Site s = sites.get(i);
                    if (s != null && s.getKey() != null) existing.add(s.getKey());
                }
            }
            ensureDynamicScanned();
            List<Site> dyn = new ArrayList<Site>();
            appendCachedSites(dyn, cachedPy);
            appendCachedSites(dyn, cachedJs);
            appendCachedSites(dyn, cachedCj);
            int added = 0;
            for (int i = 0; i < dyn.size(); i++) {
                Site site = dyn.get(i);
                if (site == null || site.getKey() == null) continue;
                if (existing.contains(site.getKey())) continue;
                config.addSite(site);
                existing.add(site.getKey());
                added++;
            }
            SpiderLog.log("native sources merge dynamic added=" + added);
        } catch (Throwable e) {
            SpiderLog.log("native sources merge dynamic fail err=" + e);
        }
    }

    /** 把一组缓存 Source 里的 Site 抄进列表（Source/Site 没有 setter，复用安全）。 */
    private static void appendCachedSites(List<Site> out, List<Source> cached) {
        if (out == null || cached == null) return;
        for (int i = 0; i < cached.size(); i++) {
            Source src = cached.get(i);
            if (src != null && src.site != null) out.add(src.site);
        }
    }

    /** fix68：按 key 在动态组缓存里找站点（py/js/cj 三组；xl 组没有 Site）。
     * 供 SpiderConfig.getSite 回退用：配置保持纯净后，动态源不在配置里，
     * 但首页/选源/详情/搜索/代理按 key 找 Site 时仍要找得到。只读缓存里的
     * Site 对象（和原来 mergeDynamicSites 并进来的同一批），不扫磁盘；
     * 第一次调到时触发一次 ensureDynamicScanned（同步、只扫一次）。
     * key 为 null 或三组里都没有时返回 null。 */
    public static Site findDynamicSite(String key) {
        if (key == null) return null;
        try {
            ensureDynamicScanned();
            Site s = findInCached(cachedPy, key);
            if (s != null) return s;
            s = findInCached(cachedJs, key);
            if (s != null) return s;
            return findInCached(cachedCj, key);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Site findInCached(List<Source> cached, String key) {
        if (cached == null) return null;
        for (int i = 0; i < cached.size(); i++) {
            Source src = cached.get(i);
            if (src != null && src.site != null && key.equals(src.site.getKey())) return src.site;
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // 上次选中 / 排除
    // ---------------------------------------------------------------------------------------------

    /** 上次选中的源，返回 {type, key, name}，没有返回 null。 */
    public static String[] getLastSelected(Context ctx) {
        if (ctx == null) return null;
        try {
            SharedPreferences p = prefs(ctx);
            String type = p.getString(PREF_LAST_TYPE, "");
            if (type == null || type.length() == 0) return null;
            String key = p.getString(PREF_LAST_KEY, "");
            String name = p.getString(PREF_LAST_NAME, "");
            return new String[] { type, key == null ? "" : key, name == null ? "" : name };
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void saveLastSelected(Context ctx, String type, String key, String name) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit()
                    .putString(PREF_LAST_TYPE, type == null ? "" : type)
                    .putString(PREF_LAST_KEY, key == null ? "" : key)
                    .putString(PREF_LAST_NAME, name == null ? "" : name)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 某 type 下被排除（隐藏）的源 key 集合；存成 JSON（一个对象：{type: [key, ...]}）。 */
    public static Set<String> getExcluded(Context ctx, String type) {
        Set<String> out = new HashSet<String>();
        if (ctx == null || type == null) return out;
        try {
            String json = prefs(ctx).getString(PREF_EXCLUDED_JSON, "");
            if (json == null || json.length() == 0) return out;
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray(type);
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                String k = arr.optString(i, "");
                if (k.length() > 0) out.add(k);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void setExcluded(Context ctx, String type, Set<String> keys) {
        if (ctx == null || type == null) return;
        try {
            JSONObject root = new JSONObject();
            String json = prefs(ctx).getString(PREF_EXCLUDED_JSON, "");
            if (json != null && json.length() > 0) {
                try {
                    root = new JSONObject(json);
                } catch (Throwable ignored) {
                }
            }
            JSONArray arr = new JSONArray();
            if (keys != null) {
                // 排个序，存出来的 JSON 稳定可读。
                List<String> sorted = new ArrayList<String>(new TreeSet<String>(keys));
                for (int i = 0; i < sorted.size(); i++) arr.put(sorted.get(i));
            }
            root.put(type, arr);
            prefs(ctx).edit().putString(PREF_EXCLUDED_JSON, root.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 在 groups 里按 type+key 找 Source，没有返回 null。 */
    public static Source findSource(List<Group> groups, String type, String key) {
        if (groups == null || type == null || key == null) return null;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            if (g == null || !type.equals(g.type) || g.sites == null) continue;
            for (int j = 0; j < g.sites.size(); j++) {
                Source s = g.sites.get(j);
                if (s != null && key.equals(s.key)) return s;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // 类型徽章颜色（模板 type-badge 的值）
    // ---------------------------------------------------------------------------------------------

    /** 类型徽章颜色（模板 type-badge 的值）：host 底 0xFF1E88E5 字白；py 底 0xFFFFB300 字 0xFF212121；js 底 0xFF00E676 字 0xFF0C3830；cj 底 0xFF9C27B0 字白；xl 底 0xFFE65100 字白；line（线路文件行）底 0xFF607D8B 字白。 */
    public static int badgeBgColor(String type) {
        if (TYPE_PY.equals(type)) return 0xFFFFB300;
        if (TYPE_JS.equals(type)) return 0xFF00E676;
        if (TYPE_CJ.equals(type)) return 0xFF9C27B0;
        if (TYPE_XL.equals(type)) return 0xFFE65100;
        if (TYPE_LINE.equals(type)) return 0xFF607D8B;
        return 0xFF1E88E5; // host 及未知：蓝底
    }

    public static int badgeTextColor(String type) {
        if (TYPE_PY.equals(type)) return 0xFF212121;
        if (TYPE_JS.equals(type)) return 0xFF0C3830;
        return 0xFFFFFFFF; // host / cj / xl 及未知：白字
    }
}
