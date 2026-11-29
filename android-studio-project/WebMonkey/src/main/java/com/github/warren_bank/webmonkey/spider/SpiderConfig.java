package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.google.gson.Gson;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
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

    public static SpiderConfig load(Context context, String assetName) throws Exception {
        InputStream is = context.getAssets().open(assetName);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
        is.close();
        String json = new String(out.toByteArray(), "UTF-8");
        SpiderConfig config = new Gson().fromJson(json, SpiderConfig.class);
        if (config.sites == null) config.sites = new ArrayList<Site>();
        return config;
    }

    /** jar 本地路径，例如 /storage/emulated/0/lz/sojar.jar */
    public String getSpiderJar() {
        return spider;
    }

    public List<Site> getSites() {
        return sites;
    }

    public Site getSite(String key) {
        if (key == null) return null;
        for (Site site : sites) {
            if (key.equals(site.getKey())) return site;
        }
        return null;
    }
}
