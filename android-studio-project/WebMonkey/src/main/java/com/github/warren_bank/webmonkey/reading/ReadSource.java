package com.github.warren_bank.webmonkey.reading;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * ReadSource：轻量阅读模块的书源模型，只取 Legado 书源 JSON 的子集。
 *
 * 兼容的字段（见 refgd/legado 的 BookSource.kt，规则见 rule/*.kt）：
 *   bookSourceUrl / bookSourceName / bookSourceGroup / bookSourceType
 *   searchUrl / exploreUrl / header / enabled
 *   ruleSearch {bookList,name,author,intro,bookUrl,coverUrl}
 *   ruleBookInfo {name,author,intro,coverUrl,tocUrl}
 *   ruleToc {chapterList,chapterName,chapterUrl}
 *   ruleContent {content}
 * 规则字符串本身可能是 JSON 对象，也可能是 JSON 字符串（Legado 允许两种），
 * 这里两种都接受。不支持的写法（@js:、login、webJs、Rhino 脚本等）由
 * ReadEngine 在运行时直接报错并记日志，不静默失败。
 */
public class ReadSource {
    public String url = "";
    public String name = "";
    public String group = "";
    public int type = 0;
    public String searchUrl = "";
    public String exploreUrl = "";
    public String header = "";
    public String loginUrl = "";
    public String loginUi = "";
    public String loginCheckJs = "";
    public boolean enabled = true;
    public JSONObject ruleSearch;
    public JSONObject ruleBookInfo;
    public JSONObject ruleToc;
    public JSONObject ruleContent;
    public JSONObject ruleExplore;

    public static ReadSource fromJson(JSONObject o) {
        ReadSource s = new ReadSource();
        if (o == null) return s;
        s.url = o.optString("bookSourceUrl", "");
        s.name = o.optString("bookSourceName", "");
        s.group = o.optString("bookSourceGroup", "");
        s.type = o.optInt("bookSourceType", 0);
        s.searchUrl = o.optString("searchUrl", "");
        s.exploreUrl = o.optString("exploreUrl", "");
        s.header = o.optString("header", "");
        s.loginUrl = o.optString("loginUrl", "");
        s.loginUi = o.optString("loginUi", "");
        s.loginCheckJs = o.optString("loginCheckJs", "");
        s.enabled = o.optBoolean("enabled", true);
        s.ruleSearch = asRuleObject(o.opt("ruleSearch"));
        s.ruleBookInfo = asRuleObject(o.opt("ruleBookInfo"));
        s.ruleToc = asRuleObject(o.opt("ruleToc"));
        s.ruleContent = asRuleObject(o.opt("ruleContent"));
        s.ruleExplore = asRuleObject(o.opt("ruleExplore"));
        return s;
    }

    /** 规则可能是 JSONObject，也可能是 JSON 字符串。 */
    public static JSONObject asRuleObject(Object v) {
        if (v == null) return null;
        try {
            if (v instanceof JSONObject) return (JSONObject) v;
            String s = String.valueOf(v).trim();
            if (s.length() == 0) return null;
            if (s.startsWith("{")) return new JSONObject(s);
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String ruleString(JSONObject rule, String key) {
        if (rule == null) return "";
        String v = rule.optString(key, "");
        return v == null ? "" : v.trim();
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("bookSourceUrl", url);
            o.put("bookSourceName", name);
            o.put("bookSourceGroup", group);
            o.put("bookSourceType", type);
            o.put("searchUrl", searchUrl);
            o.put("exploreUrl", exploreUrl);
            o.put("header", header);
            o.put("loginUrl", loginUrl);
            o.put("loginUi", loginUi);
            o.put("loginCheckJs", loginCheckJs);
            o.put("enabled", enabled);
            if (ruleSearch != null) o.put("ruleSearch", ruleSearch);
            if (ruleBookInfo != null) o.put("ruleBookInfo", ruleBookInfo);
            if (ruleToc != null) o.put("ruleToc", ruleToc);
            if (ruleContent != null) o.put("ruleContent", ruleContent);
            if (ruleExplore != null) o.put("ruleExplore", ruleExplore);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 从一段 JSON 文本里解析出一个或多个书源（单个对象或数组都接受）。 */
    public static java.util.List<ReadSource> parseMany(String text) {
        java.util.List<ReadSource> out = new java.util.ArrayList<ReadSource>();
        if (text == null) return out;
        try {
            String t = text.trim();
            if (t.startsWith("[")) {
                JSONArray a = new JSONArray(t);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null) {
                        ReadSource s = fromJson(o);
                        if (s.url.length() > 0) out.add(s);
                    }
                }
            } else if (t.startsWith("{")) {
                JSONObject o = new JSONObject(t);
                ReadSource s = fromJson(o);
                if (s.url.length() > 0) out.add(s);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
