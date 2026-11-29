package com.github.catvod.crawler;

import android.content.Context;

import java.util.HashMap;
import java.util.List;

/**
 * 加载失败时的空实现，JarLoader 拿不到类时返回它，避免调用方判空。
 * 所有方法只返回空 JSON，绝不抛异常。
 */
public class SpiderNull extends Spider {

    @Override
    public void init(Context context, String extend) throws Exception {
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        return "{\"class\":[]}";
    }

    @Override
    public String homeVideoContent() throws Exception {
        return "{\"list\":[]}";
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        return "{\"list\":[]}";
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        return "{\"list\":[]}";
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return "{\"list\":[]}";
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        return "{\"list\":[]}";
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        return "{}";
    }
}
