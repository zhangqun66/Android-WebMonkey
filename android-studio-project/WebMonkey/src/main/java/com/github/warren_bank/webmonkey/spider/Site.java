package com.github.warren_bank.webmonkey.spider;

import com.google.gson.JsonElement;

/**
 * 配置里的一个站点（最小版 Site bean，只抄数据模型，不抄 TVBox 的 ApiConfig 全文）。
 *
 * 字段名和 spider-config.json 的 key 一一对应，Gson 直接解析。
 * type 决定走哪个加载器：3 = 自定义 spider（jar/js/py），第 1 期只支持 3（jar）。
 *
 * 第 6 期 fix3：ext 从 String 改成 JsonElement——真实线路配置里有的站
 * ext 是 JSON 对象（例如 {"path": "..."}），String 字段会让 Gson 整个
 * 配置解析失败（Expected a string but was BEGIN_OBJECT）。
 */
public class Site {

    private String key;
    private String name;
    private int type;
    private String api;
    private JsonElement ext;
    private int searchable;
    private int quickSearch;
    private int filterable;

    public String getKey() {
        return key;
    }

    public String getName() {
        return name;
    }

    public int getType() {
        return type;
    }

    public String getApi() {
        return api;
    }

    /**
     * ext 统一按字符串交出去：没写或写了 null → ""；
     * 字符串 → 原样；对象/数组/数字/布尔 → 紧凑 JSON 文本
     * （正好是 jar 里 py/js 蜘蛛要的 ext 写法，对象 ext 就是这么传的）。
     * 调用方（SiteApi.getSpider）不用改，拿到的还是 String。
     */
    public String getExt() {
        if (ext == null || ext.isJsonNull()) return "";
        if (ext.isJsonPrimitive()) return ext.getAsString();
        return ext.toString();
    }

    public int getSearchable() {
        return searchable;
    }

    public int getQuickSearch() {
        return quickSearch;
    }

    public int getFilterable() {
        return filterable;
    }
}
