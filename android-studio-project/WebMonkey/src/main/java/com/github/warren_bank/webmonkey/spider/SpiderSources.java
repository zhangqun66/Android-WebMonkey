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
 * scanGroups 每次调用都重新扫磁盘（py/js 目录 + cj.json + 线路文件），不缓存
 * ——用户刚放进 Termux 的 .py，打开源弹窗就能看见（这条是用户明确要求的，不动）。
 * mergeDynamicSites（loadHome/applyLine 里调的合并）第 11 期 fix9 起带缓存：
 * 缓存键是 py/js 目录 mtime + 各自文件个数 + cj.json mtime + 长度，没变就复用
 * 上次的 Site 列表（Site 没有 setter，复用安全），变了（新文件放进来、文件删掉、
 * cj.json 改了）就重新扫——新文件照样不用重启就能看见，只是切源时不再白扫两遍。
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
    /** 第 11 期 fix2：源弹窗的 [线路] tab（两级：线路文件 → 该线路的源）。不是 scanGroups 的一组，弹窗自己拼。 */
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

    /** 每次调用都重新扫磁盘（py/js 目录 + cj.json + 线路文件），不缓存、不只扫一次。必须在工作线程调用。 */
    public static List<Group> scanGroups(Context ctx, List<Site> hostSites) {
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

        List<Source> py = scanDirSources(PY_DIR, ".py", TYPE_PY);
        SpiderLog.log("native sources py scan dir=" + PY_DIR + " count=" + py.size());
        groups.add(new Group(TYPE_PY, "Py", py));

        List<Source> js = scanDirSources(JS_DIR, ".js", TYPE_JS);
        SpiderLog.log("native sources js scan dir=" + JS_DIR + " count=" + js.size());
        groups.add(new Group(TYPE_JS, "Js", js));

        List<Source> cj = scanCjSources();
        SpiderLog.log("native sources cj scan file=" + CJ_FILE + " count=" + cj.size());
        groups.add(new Group(TYPE_CJ, "采集源", cj));

        List<Source> xl = scanXlSources();
        SpiderLog.log("native sources xl scan count=" + xl.size());
        groups.add(new Group(TYPE_XL, "额外线路", xl));

        return groups;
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

    /** 把本次扫到的 py/js/cj 站点并进 config（host 在前，按 key 去重）。供 SpiderLine.applyLine 调用。 */
    public static void mergeDynamicSites(SpiderConfig config) {
        if (config == null) return;
        try {
            // 已有的 key（host 在前）一个不碰，只追加本次扫到、且 config 里还没有的动态站点。
            Set<String> existing = new HashSet<String>();
            List<Site> sites = config.getSites();
            if (sites != null) {
                for (int i = 0; i < sites.size(); i++) {
                    Site s = sites.get(i);
                    if (s != null && s.getKey() != null) existing.add(s.getKey());
                }
            }
            List<Site> dyn;
            String key = mergeKey();
            if (key != null && key.equals(lastMergeKey) && lastMergeSites != null) {
                // 第 11 期 fix9：文件没变，复用上次扫到的 Site 列表，不再重读 cj.json、
                // 不再重列 77 个 py + 30 个 js。loadHome 每次切源都调这里，之前一次
                // 切源要扫两遍（applyLine 里一遍、loadHome 里又一遍）。
                dyn = lastMergeSites;
                SpiderLog.log("native sources merge cache hit key=" + key);
            } else {
                List<Site> scanned = new ArrayList<Site>();
                List<Source> py = scanDirSources(PY_DIR, ".py", TYPE_PY);
                List<Source> js = scanDirSources(JS_DIR, ".js", TYPE_JS);
                List<Source> cj = scanCjSources();
                for (int i = 0; i < py.size(); i++) {
                    if (py.get(i).site != null) scanned.add(py.get(i).site);
                }
                for (int i = 0; i < js.size(); i++) {
                    if (js.get(i).site != null) scanned.add(js.get(i).site);
                }
                for (int i = 0; i < cj.size(); i++) {
                    if (cj.get(i).site != null) scanned.add(cj.get(i).site);
                }
                if (key != null) {
                    lastMergeKey = key;
                    lastMergeSites = scanned;
                }
                dyn = scanned;
            }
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

    // 第 11 期 fix9：mergeDynamicSites 的缓存键（见上面注释）。算键本身只要几次
    // stat（目录 mtime + 文件个数 + cj.json mtime/长度），不读文件内容；
    // .py 内容改了不影响键——Site 条目只含路径和名字，脚本内容 spider 用时现读。
    private static String lastMergeKey = null;
    private static List<Site> lastMergeSites = null;

    private static String mergeKey() {
        try {
            File pyDir = new File(PY_DIR);
            File jsDir = new File(JS_DIR);
            File cj = new File(CJ_FILE);
            return pyDir.lastModified() + "|" + countSuffixFiles(pyDir, ".py")
                    + "|" + jsDir.lastModified() + "|" + countSuffixFiles(jsDir, ".js")
                    + "|" + cj.lastModified() + "|" + cj.length();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int countSuffixFiles(File dir, String suffix) {
        int n = 0;
        try {
            File[] files = dir.listFiles();
            if (files == null) return 0;
            String lowerSuffix = suffix.toLowerCase();
            for (int i = 0; i < files.length; i++) {
                File f = files[i];
                if (f.isFile() && f.getName().toLowerCase().endsWith(lowerSuffix)) n++;
            }
        } catch (Throwable ignored) {
        }
        return n;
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
