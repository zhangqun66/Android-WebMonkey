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
 *
 * fix48 第二阶段第一批补的字段（GAPS.md §4 A9/A1/A10/A11、§1 A1）：
 *   bookUrlPattern / jsLib / enabledCookieJar / concurrentRate / enabledExplore
 *   customOrder / weight / respondTime / lastUpdateTime / coverDecodeJs / charset
 *   exploreScreen / ruleReview / eventListener / customButton
 *   variableComment / bookSourceComment
 * 本阶段只做字段解析与原样透传（fromJson/toJson），不做这些字段驱动的行为
 * （concurrentRate 限流、exploreScreen 筛选、eventListener/customButton UI 等
 * 都是后续批次的事）。toJson 全量写回，避免源导入后经 ReadStore 保存再读
 * 就把字段“洗掉”。
 * exploreScreen / ruleReview / eventListener / customButton 在源 JSON 里
 * 可能是对象、数组、字符串或布尔值，这里用 Object 成员存原始 JSON 值
 * （JSONObject / JSONArray / String / Boolean / Number），toJson 时原样写回。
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

    // ---- fix48 第一批新增字段 ----
    public String bookUrlPattern = "";
    public String jsLib = "";
    public boolean enabledCookieJar = true;
    public String concurrentRate = "";
    public boolean enabledExplore = true;
    public int customOrder = 0;
    public int weight = 0;
    public long respondTime = 0;
    public long lastUpdateTime = 0;
    public String coverDecodeJs = "";
    /** 源声明的 charset：请求编码用它；响应无声明 charset 时的解码兜底（GAPS.md §1 A1）。 */
    public String charset = "";
    /** 原始 JSON 值原样保留：JSONObject / JSONArray / String / Boolean / Number。 */
    public Object exploreScreen;
    public Object ruleReview;
    public Object eventListener;
    public Object customButton;
    public String variableComment = "";
    public String bookSourceComment = "";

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
        // ---- fix48 第一批新增字段（缺失时给 Legado 的默认值） ----
        s.bookUrlPattern = o.optString("bookUrlPattern", "");
        s.jsLib = o.optString("jsLib", "");
        s.enabledCookieJar = o.optBoolean("enabledCookieJar", true);
        s.concurrentRate = o.optString("concurrentRate", "");
        s.enabledExplore = o.optBoolean("enabledExplore", true);
        s.customOrder = o.optInt("customOrder", 0);
        s.weight = o.optInt("weight", 0);
        s.respondTime = o.optLong("respondTime", 0);
        s.lastUpdateTime = o.optLong("lastUpdateTime", 0);
        s.coverDecodeJs = o.optString("coverDecodeJs", "");
        s.charset = o.optString("charset", "");
        s.exploreScreen = rawJsonValue(o.opt("exploreScreen"));
        s.ruleReview = rawJsonValue(o.opt("ruleReview"));
        s.eventListener = rawJsonValue(o.opt("eventListener"));
        s.customButton = rawJsonValue(o.opt("customButton"));
        s.variableComment = o.optString("variableComment", "");
        s.bookSourceComment = o.optString("bookSourceComment", "");
        return s;
    }

    /**
     * 取原始 JSON 值原样保留：JSONObject / JSONArray / String / Boolean / Number
     * 直接返回；JSONObject.NULL 与 null 一律返回 null（toJson 时不写）。
     */
    public static Object rawJsonValue(Object v) {
        if (v == null || JSONObject.NULL.equals(v)) return null;
        return v;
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
            // ---- fix48 第一批新增字段：全量写回，防“洗源” ----
            o.put("bookUrlPattern", bookUrlPattern);
            o.put("jsLib", jsLib);
            o.put("enabledCookieJar", enabledCookieJar);
            o.put("concurrentRate", concurrentRate);
            o.put("enabledExplore", enabledExplore);
            o.put("customOrder", customOrder);
            o.put("weight", weight);
            o.put("respondTime", respondTime);
            o.put("lastUpdateTime", lastUpdateTime);
            o.put("coverDecodeJs", coverDecodeJs);
            o.put("charset", charset);
            if (exploreScreen != null) o.put("exploreScreen", exploreScreen);
            if (ruleReview != null) o.put("ruleReview", ruleReview);
            if (eventListener != null) o.put("eventListener", eventListener);
            if (customButton != null) o.put("customButton", customButton);
            o.put("variableComment", variableComment);
            o.put("bookSourceComment", bookSourceComment);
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
