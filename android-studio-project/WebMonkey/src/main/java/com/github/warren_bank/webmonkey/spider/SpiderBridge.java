package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * SpiderBridge：WebView 里 spider-ui/index.html 调用的 JS 接口（window.SpiderBridge）。
 *
 * 注意：@JavascriptInterface 方法跑在 WebView 的 JavaBridge 线程（不是主线程），
 * 所以这里直接调同步阻塞的 SiteApi 是安全的；只有 toast / openExternal 需要回到主线程。
 * 所有返回 JSON 字符串的方法：失败返回 "{}"，原因用 getLastError() 取。
 */
public class SpiderBridge {

    private static final String TAG = SpiderBridge.class.getSimpleName();

    private final Activity activity;
    private SiteApi api;

    public SpiderBridge(Activity activity) {
        this.activity = activity;
        SpiderLog.init(activity);
        SpiderLog.log("bridge created");
    }

    /**
     * 懒取 SiteApi：正常走 SpiderRuntime 在 App 启动时建好的那份。
     * 万一用户启动后立刻点开、verify 还没建好，就等它几秒再拿——不要自己另建一份，
     * 否则两份 SiteApi 会同时拷 jar、同时 dexopt，互相抢锁，页面就一直转圈。
     * 等满 5 秒还拿不到才自己建一份。
     */
    private synchronized SiteApi api() {
        if (api != null) return api;
        api = SpiderRuntime.getApi();
        if (api != null) return api;
        SpiderLog.log("bridge api: waiting for SpiderRuntime api (verify not finished yet)");
        for (int i = 0; i < 50 && api == null; i++) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
            api = SpiderRuntime.getApi();
        }
        if (api != null) {
            SpiderLog.log("bridge api: got shared api");
            return api;
        }
        SpiderLog.log("bridge api: shared api still null after 5s, creating own SiteApi");
        try {
            SpiderConfig config = SpiderConfig.load(activity, "spider-config.json");
            api = new SiteApi(activity, config);
        } catch (Throwable e) {
            Log.e(TAG, "create SiteApi failed", e);
            SpiderLog.log("bridge api: create own SiteApi failed: " + e);
        }
        return api;
    }

    /** 页面 JS 记日志用：B.log('...') → 写进 Download/spider-debug.txt。 */
    @JavascriptInterface
    public void log(String msg) {
        SpiderLog.log("[js] " + msg);
    }

    /** 站点列表：[{"key":"cntv","name":"央视","searchable":1,"filterable":0}] */
    @JavascriptInterface
    public String getSites() {
        try {
            SiteApi a = api();
            if (a == null) {
                SpiderLog.log("bridge getSites: api null");
                return "[]";
            }
            JSONArray arr = new JSONArray();
            List<Site> sites = a.getConfig().getSites();
            for (Site site : sites) {
                JSONObject o = new JSONObject();
                o.put("key", site.getKey());
                o.put("name", site.getName());
                o.put("searchable", site.getSearchable());
                o.put("filterable", site.getFilterable());
                arr.put(o);
            }
            SpiderLog.log("bridge getSites: " + sites.size() + " sites");
            return arr.toString();
        } catch (Throwable e) {
            Log.e(TAG, "getSites failed", e);
            SpiderLog.log("bridge getSites failed: " + e);
            return "[]";
        }
    }

    /** 最近一次失败的原因（空表示上次没出错）。 */
    @JavascriptInterface
    public String getLastError() {
        SiteApi a = api;
        return a == null ? "" : a.getLastError();
    }

    @JavascriptInterface
    public String homeContent(String siteKey) {
        SpiderLog.log("bridge homeContent " + siteKey + " start");
        SiteApi a = api();
        String r = a == null ? "{}" : a.homeContent(siteKey);
        SpiderLog.log("bridge homeContent " + siteKey + " done len=" + (r == null ? -1 : r.length()) + " err=" + (a == null ? "api null" : a.getLastError()));
        return r;
    }

    @JavascriptInterface
    public String categoryContent(String siteKey, String tid, String pg, boolean filter, String extendJson) {
        SpiderLog.log("bridge categoryContent " + siteKey + " tid=" + tid + " pg=" + pg + " start");
        SiteApi a = api();
        String r = a == null ? "{}" : a.categoryContent(siteKey, tid, pg, filter, extendJson);
        SpiderLog.log("bridge categoryContent " + siteKey + " tid=" + tid + " pg=" + pg + " done len=" + (r == null ? -1 : r.length()) + " err=" + (a == null ? "api null" : a.getLastError()));
        return r;
    }

    @JavascriptInterface
    public String detailContent(String siteKey, String id) {
        SpiderLog.log("bridge detailContent " + siteKey + " id=" + id + " start");
        SiteApi a = api();
        String r = a == null ? "{}" : a.detailContent(siteKey, id);
        SpiderLog.log("bridge detailContent " + siteKey + " done len=" + (r == null ? -1 : r.length()) + " err=" + (a == null ? "api null" : a.getLastError()));
        return r;
    }

    @JavascriptInterface
    public String playerContent(String siteKey, String flag, String id, String vipFlagsJson) {
        SpiderLog.log("bridge playerContent " + siteKey + " flag=" + flag + " start");
        SiteApi a = api();
        String r = a == null ? "{}" : a.playerContent(siteKey, flag, id, vipFlagsJson);
        SpiderLog.log("bridge playerContent " + siteKey + " done len=" + (r == null ? -1 : r.length()) + " err=" + (a == null ? "api null" : a.getLastError()));
        return r;
    }

    @JavascriptInterface
    public String searchContent(String siteKey, String key, boolean quick, String pg) {
        SpiderLog.log("bridge searchContent " + siteKey + " key=" + key + " start");
        SiteApi a = api();
        String r = a == null ? "{}" : a.searchContent(siteKey, key, quick, pg);
        SpiderLog.log("bridge searchContent " + siteKey + " done len=" + (r == null ? -1 : r.length()) + " err=" + (a == null ? "api null" : a.getLastError()));
        return r;
    }

    /** 用外部播放器 / 浏览器打开链接（视频直链、解析页都走这里）。 */
    @JavascriptInterface
    public void openExternal(final String url) {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    activity.startActivity(intent);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(activity, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show();
                } catch (Throwable e) {
                    Toast.makeText(activity, "打不开：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @JavascriptInterface
    public void toast(final String msg) {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }
}
