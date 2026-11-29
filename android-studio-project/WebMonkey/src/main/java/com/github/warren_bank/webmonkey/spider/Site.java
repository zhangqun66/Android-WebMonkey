package com.github.warren_bank.webmonkey.spider;

/**
 * 配置里的一个站点（最小版 Site bean，只抄数据模型，不抄 TVBox 的 ApiConfig 全文）。
 *
 * 字段名和 spider-config.json 的 key 一一对应，Gson 直接解析。
 * type 决定走哪个加载器：3 = 自定义 spider（jar/js/py），第 1 期只支持 3（jar）。
 */
public class Site {

    private String key;
    private String name;
    private int type;
    private String api;
    private String ext;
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

    public String getExt() {
        return ext;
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
