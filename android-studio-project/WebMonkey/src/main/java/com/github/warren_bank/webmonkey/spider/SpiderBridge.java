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
    }

    /** 懒取 SiteApi：正常走 SpiderRuntime 在 App 启动时建好的那份；万一还没建好（用户启动后立刻点开），就地建一份。 */
    private synchronized SiteApi api() {
        if (api != null) return api;
        api = SpiderRuntime.getApi();
        if (api != null) return api;
        try {
            SpiderConfig config = SpiderConfig.load(activity, "spider-config.json");
            api = new SiteApi(activity, config);
        } catch (Throwable e) {
            Log.e(TAG, "create SiteApi failed", e);
        }
        return api;
    }

    /** 站点列表：[{"key":"cntv","name":"央视","searchable":1,"filterable":0}] */
    @JavascriptInterface
    public String getSites() {
        try {
            SiteApi a = api();
            if (a == null) return "[]";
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
            return arr.toString();
        } catch (Throwable e) {
            Log.e(TAG, "getSites failed", e);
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
        SiteApi a = api();
        return a == null ? "{}" : a.homeContent(siteKey);
    }

    @JavascriptInterface
    public String categoryContent(String siteKey, String tid, String pg, boolean filter, String extendJson) {
        SiteApi a = api();
        return a == null ? "{}" : a.categoryContent(siteKey, tid, pg, filter, extendJson);
    }

    @JavascriptInterface
    public String detailContent(String siteKey, String id) {
        SiteApi a = api();
        return a == null ? "{}" : a.detailContent(siteKey, id);
    }

    @JavascriptInterface
    public String playerContent(String siteKey, String flag, String id, String vipFlagsJson) {
        SiteApi a = api();
        return a == null ? "{}" : a.playerContent(siteKey, flag, id, vipFlagsJson);
    }

    @JavascriptInterface
    public String searchContent(String siteKey, String key, boolean quick, String pg) {
        SiteApi a = api();
        return a == null ? "{}" : a.searchContent(siteKey, key, quick, pg);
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
