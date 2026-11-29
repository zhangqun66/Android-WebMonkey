package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.util.Log;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.Spider;

import java.util.HashMap;
import java.util.Map;

/**
 * SiteApi：spider 唯一入口（最小版门面）。
 *
 * 第 1 期只支持 type 3 的 jar spider：按 site.api（csp_Xxx）经 JarLoader
 * 从 jar 里实例化 com.github.catvod.spider.Xxx，调 init 再调接口。
 *
 * 注意：Spider 的方法都是同步阻塞的，绝不能在主线程调。调用方
 * （SpiderRuntime）负责在后台线程调这里的方法。
 */
public class SiteApi {

    private static final String TAG = SiteApi.class.getSimpleName();

    private final Context appContext;
    private final SpiderConfig config;
    private final JarLoader jarLoader;
    private final Map<String, Spider> spiders = new HashMap<String, Spider>();
    private String lastError = "";

    public SiteApi(Context context, SpiderConfig config) {
        this.appContext = context.getApplicationContext();
        this.config = config;
        this.jarLoader = new JarLoader(appContext);
    }

    public SpiderConfig getConfig() {
        return config;
    }

    public JarLoader getJarLoader() {
        return jarLoader;
    }

    /** 最近一次 homeContent 失败的原因（空表示上次没出错）；失败时 SiteApi 只返回 "{}"，原因靠这个字段带出来。 */
    public String getLastError() {
        return lastError;
    }

    public synchronized Spider getSpider(Site site) throws Exception {
        if (site == null) throw new IllegalArgumentException("site is null");
        Spider spider = spiders.get(site.getKey());
        if (spider != null) return spider;
        if (site.getType() != 3) {
            throw new IllegalArgumentException("phase 1 only supports type 3 (jar spider), site " + site.getKey() + " type=" + site.getType());
        }
        // 先 load() 建 DexClassLoader（没调它就 getSpider 会报 "jar not loaded, call load() first"）；同路径重复调是空操作。
        jarLoader.load(config.getSpiderJar());
        spider = jarLoader.getSpider(site.getKey(), site.getApi(), site.getExt() == null ? "" : site.getExt());
        spiders.put(site.getKey(), spider);
        Log.i(TAG, "spider loaded: " + site.getKey() + " api=" + site.getApi());
        return spider;
    }

    /** 调指定站点的 homeContent，返回 JSON 字符串；失败时返回 "{}"，原因记在 lastError 里，不抛异常。 */
    public String homeContent(String siteKey) {
        lastError = "";
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                return "{}";
            }
            Spider spider = getSpider(site);
            String json = spider.homeContent(true);
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            Log.e(TAG, "homeContent failed: " + siteKey, e);
            return "{}";
        }
    }
}
