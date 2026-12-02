package com.github.warren_bank.webmonkey.spider;

import android.text.TextUtils;

import com.github.catvod.bean.Result;
import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SpiderCms：CMS 采集源 spider（不依赖 jar，宿主自带）。
 *
 * 第 11 期 fix4：按原版一模一样搬过来。原版唯一依据是 ExperimentUiSpider
 * （sojar 源码）里的内部类 CmsExternalSpider（3604-3760 行），下面每个方法
 * 都和原版逐行对应（方法名、参数拼接、paichu 排除、补图、m3u8 过滤、失败
 * 返回值）；只有三处和原版不同，见 APPLY 文档（① httpGet 不走 Mihomo
 * 代理——WebMonkey 里没有 Mihomo；② searchContent 3 参数版原版没覆写，
 * 这里补上是因为 SiteApi 调的是 3 参数版；③ 加了几行 SpiderLog 日志，
 * 不影响行为）。
 *
 * cj.json 里 api_site 的每一条就是一个 CMS 站：api 是 CMS 接口地址，
 * paichu 是逗号分隔的排除表（type_id 在里面的分类/首页项整项去掉）。
 * SiteApi 建它时传 (key, api, ext)，ext 是 scanCjSources 从 cj.json
 * 拼的 JSON（{"detail","bz","paichu"}，原版 initConfig 只用其中
 * paichu 和 ext；detail/bz 原版也没用）。
 */
public class SpiderCms extends Spider {

    /** 原版 DEFAULT_UA（ExperimentUiSpider 第 131 行）。 */
    private static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int MAX_BODY_BYTES = 32 * 1024 * 1024;
    private static final int URL_LOG_MAX = 120;

    private String mApiUrl = "";
    private String mPaichu = "";
    private String mExt = "";
    private final String mSiteKey;

    /**
     * @param siteKey 站点 key（cj.json 的 name），只用来拼 makeUrl 的报错；
     * @param apiUrl  CMS 接口地址；
     * @param extJson Site 的 ext（scanCjSources 拼的 {"detail","bz","paichu"} 紧凑 JSON，可为空）
     */
    public SpiderCms(String siteKey, String apiUrl, String extJson) {
        this.mSiteKey = siteKey == null ? "" : siteKey;
        try {
            JSONObject siteObj = new JSONObject();
            siteObj.put("api", apiUrl == null ? "" : apiUrl);
            if (extJson != null && extJson.length() > 0) {
                JSONObject ext = new JSONObject(extJson);
                siteObj.put("paichu", ext.optString("paichu", ""));
                siteObj.put("ext", ext.optString("ext", ""));
            }
            initConfig(siteObj);
        } catch (Throwable ignored) {
            this.mApiUrl = apiUrl == null ? "" : apiUrl.trim();
        }
    }

    /** 原版 initConfig：从站点对象读 api / paichu / ext。 */
    public void initConfig(JSONObject siteObj) {
        if (siteObj == null) return;
        mApiUrl = siteObj.optString("api").trim();
        mPaichu = siteObj.optString("paichu").trim();
        mExt = siteObj.optString("ext", "").trim();
    }

    /** 原版 makeUrl：params 为空返回原 api；api 已有 ? 就 & 拼，没有就 ? 拼；api 为空抛异常。 */
    private String makeUrl(String params) {
        if (TextUtils.isEmpty(mApiUrl)) throw new IllegalStateException("采集源未配置 api: " + mSiteKey);
        if (TextUtils.isEmpty(params)) return mApiUrl;
        return mApiUrl.contains("?") ? mApiUrl + "&" + params : mApiUrl + "?" + params;
    }

    /**
     * 原版 httpGet（ExperimentUiSpider 第 1520 行），只改了一处：原版走
     * MihomoProxyManager.getJavaProxy(siteKey) 拿代理，WebMonkey 里没有
     * Mihomo，这里直连；超时（8000/10000）、请求头、成功码段（200-399）、
     * 32MB 上限、去 BOM、失败抛 HTTP code 异常，全部和原版一样。
     */
    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", DEFAULT_UA);
            conn.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Connection", "close");
            // fix42 Cookie 桥：把 WebView 里该站的 Cookie 带上——源站弹人机
            // 验证、用户在 WebView 里过了之后，通行 Cookie（如 cf_clearance）
            // 就存在 WebView 的 CookieManager 里；不带上它，爬虫下一次请求
            // 还是被挡，验证白过了。没有 Cookie 就跳过，不报错。
            try {
                String webCookie = SpiderCookieBridge.getCookieHeader(urlStr);
                if (webCookie != null && webCookie.length() > 0) {
                    conn.setRequestProperty("Cookie", webCookie);
                }
            } catch (Throwable ignored) {
            }
            int code = conn.getResponseCode();
            // fix42 Cookie 桥（反向）：响应里的 Set-Cookie 写回 WebView 的
            // CookieManager，让 WebView 下次加载同一站时也能带上。
            try {
                SpiderCookieBridge.applySetCookieHeaders(urlStr, conn.getHeaderFields());
            } catch (Throwable ignored) {
            }
            in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            String body = "";
            if (in != null) {
                byte[] data = readAll(in, MAX_BODY_BYTES);
                if (data != null) body = new String(data, "UTF-8");
            }
            if (code >= 200 && code < 400) {
                String res = body.trim();
                if (res.startsWith("\uFEFF")) res = res.substring(1);
                return res;
            }
            String brief = body.length() > 120 ? body.substring(0, 120) : body;
            throw new Exception("HTTP " + code + (TextUtils.isEmpty(brief) ? "" : ": " + brief));
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 读满为止；超过上限返回 null（原版 readAll 的规矩）。 */
    private static byte[] readAll(InputStream in, int max) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > max) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /**
     * 原版 populatePicsByIds：list 里只要有一项没 vod_pic，就调一次
     * ac=detail&ids=&lt;全部 id 逗号拼&gt;，拿回来的 detail 对象按 vod_id
     * 替换原项（有图的也被替换，原版就是这么做的）；失败原样返回。
     */
    private JSONArray populatePicsByIds(JSONArray list) {
        if (list == null || list.length() == 0) return list;
        boolean needFetch = false;
        StringBuilder idsBuilder = new StringBuilder();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item != null) {
                if (TextUtils.isEmpty(item.optString("vod_pic"))) needFetch = true;
                String id = String.valueOf(item.opt("vod_id"));
                if (!TextUtils.isEmpty(id) && !"null".equals(id)) {
                    if (idsBuilder.length() > 0) idsBuilder.append(",");
                    idsBuilder.append(id);
                }
            }
        }
        if (needFetch && idsBuilder.length() > 0) {
            try {
                JSONObject detailObj = new JSONObject(httpGet(makeUrl("ac=detail&ids=" + idsBuilder)));
                JSONArray detailList = detailObj.optJSONArray("list");
                if (detailList != null && detailList.length() > 0) {
                    Map<String, JSONObject> map = new HashMap<String, JSONObject>();
                    for (int j = 0; j < detailList.length(); j++) {
                        JSONObject d = detailList.getJSONObject(j);
                        map.put(String.valueOf(d.opt("vod_id")), d);
                    }
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject orig = list.getJSONObject(i);
                        String id = String.valueOf(orig.opt("vod_id"));
                        out.put(map.containsKey(id) ? map.get(id) : orig);
                    }
                    return out;
                }
            } catch (Throwable ignored) {
            }
        }
        return list;
    }

    /**
     * 原版 filterNonM3u8Lines：detail 的每条播放线路（vod_play_from /
     * vod_play_url 按 $$$ 切），只要有一条的 from 或 url 含 m3u8（忽略
     * 大小写），就只留含 m3u8 的线路，其余全删；一条都没有就原样不动。
     */
    private String filterNonM3u8Lines(String detailJson) {
        try {
            JSONObject root = new JSONObject(detailJson);
            JSONArray list = root.optJSONArray("list");
            if (list == null || list.length() == 0) return detailJson;
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.getJSONObject(i);
                String playFrom = item.optString("vod_play_from");
                String playUrl = item.optString("vod_play_url");
                if (TextUtils.isEmpty(playFrom) || TextUtils.isEmpty(playUrl)) continue;
                String[] froms = playFrom.split("\\$\\$\\$");
                String[] urls = playUrl.split("\\$\\$\\$");
                List<String> vf = new ArrayList<String>();
                List<String> vu = new ArrayList<String>();
                int count = Math.min(froms.length, urls.length);
                for (int j = 0; j < count; j++) {
                    String f = froms[j].trim();
                    String u = urls[j].trim();
                    if (f.toLowerCase().contains("m3u8") || u.toLowerCase().contains(".m3u8")) {
                        vf.add(f);
                        vu.add(u);
                    }
                }
                if (!vf.isEmpty()) {
                    item.put("vod_play_from", TextUtils.join("$$$", vf));
                    item.put("vod_play_url", TextUtils.join("$$$", vu));
                }
            }
            return root.toString();
        } catch (Throwable t) {
            return detailJson;
        }
    }

    private static String trunc(String s) {
        if (s == null) return "";
        return s.length() > URL_LOG_MAX ? s.substring(0, URL_LOG_MAX) + "..." : s;
    }

    /**
     * 原版 homeContent：直接 GET mApiUrl；paichu 按逗号切、trim 后建成集合，
     * class 里 type_id 在集合里的整项去掉，list 里 type_id 在集合里的也去掉
     * （type_id 为空的保留）；list 过 populatePicsByIds；失败返回
     * {"class":[],"list":[]}。
     */
    @Override
    public String homeContent(boolean filter) {
        try {
            JSONObject obj = new JSONObject(httpGet(mApiUrl));
            Set<String> exclude = new HashSet<String>();
            if (!TextUtils.isEmpty(mPaichu)) {
                for (String p : mPaichu.split(",")) {
                    String t = p.trim();
                    if (!t.isEmpty()) exclude.add(t);
                }
            }
            JSONArray fc = new JSONArray();
            JSONArray cls = obj.optJSONArray("class");
            if (cls != null) {
                for (int i = 0; i < cls.length(); i++) {
                    JSONObject c = cls.getJSONObject(i);
                    if (!exclude.contains(String.valueOf(c.opt("type_id")).trim())) fc.put(c);
                }
            }
            obj.put("class", fc);
            JSONArray fl = new JSONArray();
            JSONArray list = obj.optJSONArray("list");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject it = list.getJSONObject(i);
                    String tid = String.valueOf(it.opt("type_id")).trim();
                    if (TextUtils.isEmpty(tid) || !exclude.contains(tid)) fl.put(it);
                }
            }
            obj.put("list", populatePicsByIds(fl));
            SpiderLog.log("native cms homeContent done url=" + trunc(mApiUrl) + " class=" + fc.length() + " list=" + fl.length());
            return obj.toString();
        } catch (Throwable t) {
            SpiderLog.log("native cms homeContent fail err=" + t);
            return "{\"class\":[],\"list\":[]}";
        }
    }

    /**
     * 原版 categoryContent：ac=videolist&t=&lt;URLEncoder 编码 tid&gt;&pg=&lt;pg&gt;，
     * extend 有值就逐项 &key=value（key 和 value 都 URLEncoder 编码，空跳过）；
     * 回来的 list 过 populatePicsByIds；失败返回
     * {"page":1,"pagecount":1,"limit":20,"total":0,"list":[]}。
     */
    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("ac=videolist&t=").append(URLEncoder.encode(tid, "UTF-8")).append("&pg=").append(pg);
            if (extend != null) {
                for (Map.Entry<String, String> e : extend.entrySet()) {
                    if (TextUtils.isEmpty(e.getKey()) || TextUtils.isEmpty(e.getValue())) continue;
                    sb.append("&").append(URLEncoder.encode(e.getKey(), "UTF-8")).append("=").append(URLEncoder.encode(e.getValue(), "UTF-8"));
                }
            }
            JSONObject obj = new JSONObject(httpGet(makeUrl(sb.toString())));
            JSONArray list = obj.optJSONArray("list");
            if (list != null && list.length() > 0) obj.put("list", populatePicsByIds(list));
            SpiderLog.log("native cms categoryContent done tid=" + tid + " pg=" + pg + " list=" + (list == null ? 0 : list.length()));
            return obj.toString();
        } catch (Throwable t) {
            SpiderLog.log("native cms categoryContent fail err=" + t);
            return "{\"page\":1,\"pagecount\":1,\"limit\":20,\"total\":0,\"list\":[]}";
        }
    }

    /**
     * 原版 searchContent：ac=videolist&wd=&lt;URLEncoder 编码 key&gt;；list 过
     * populatePicsByIds；失败返回 {"list":[]}。
     */
    @Override
    public String searchContent(String key, boolean quick) {
        try {
            JSONObject obj = new JSONObject(httpGet(makeUrl("ac=videolist&wd=" + URLEncoder.encode(key, "UTF-8"))));
            JSONArray list = obj.optJSONArray("list");
            if (list != null && list.length() > 0) obj.put("list", populatePicsByIds(list));
            SpiderLog.log("native cms searchContent done key=" + key + " list=" + (list == null ? 0 : list.length()));
            return obj.toString();
        } catch (Throwable t) {
            SpiderLog.log("native cms searchContent fail err=" + t);
            return "{\"list\":[]}";
        }
    }

    /**
     * 3 参数版搜索：原版 CmsExternalSpider 没覆写（基类返回 ""），但我方
     * SiteApi 调的就是 3 参数版，所以这里按 2 参数版的逻辑补上，pg 非空时
     * 多拼 &pg=&lt;pg&gt;；失败同样返回 {"list":[]}。
     */
    @Override
    public String searchContent(String key, boolean quick, String pg) {
        try {
            String params = "ac=videolist&wd=" + URLEncoder.encode(key, "UTF-8");
            if (pg != null && pg.length() > 0) params += "&pg=" + pg;
            JSONObject obj = new JSONObject(httpGet(makeUrl(params)));
            JSONArray list = obj.optJSONArray("list");
            if (list != null && list.length() > 0) obj.put("list", populatePicsByIds(list));
            SpiderLog.log("native cms searchContent done key=" + key + " pg=" + pg + " list=" + (list == null ? 0 : list.length()));
            return obj.toString();
        } catch (Throwable t) {
            SpiderLog.log("native cms searchContent fail err=" + t);
            return "{\"list\":[]}";
        }
    }

    /**
     * 原版 detailContent：ac=detail&ids=&lt;第一个 id&gt;（id 不编码，原版就
     * 是原样拼），结果过 filterNonM3u8Lines；ids 为空返回 ""；失败返回 ""。
     */
    @Override
    public String detailContent(List<String> ids) {
        try {
            if (ids == null || ids.isEmpty()) return "";
            String body = filterNonM3u8Lines(httpGet(makeUrl("ac=detail&ids=" + ids.get(0))));
            SpiderLog.log("native cms detailContent done len=" + body.length());
            return body;
        } catch (Throwable t) {
            SpiderLog.log("native cms detailContent fail err=" + t);
            return "";
        }
    }

    /**
     * 原版 playerContent：Result.get().url(id).string()——地址原样直出，
     * 不解析、不嗅探。Result 是移植模块里的 com.github.catvod.bean.Result，
     * 和原版同一个类、同一个调用，出来是 {"url":id,"parse":0,"jx":0}；
     * 失败返回 "{}"。
     */
    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        try {
            String result = Result.get().url(id).string();
            SpiderLog.log("native cms playerContent done len=" + result.length());
            return result;
        } catch (Throwable t) {
            SpiderLog.log("native cms playerContent fail err=" + t);
            return "{}";
        }
    }
}
