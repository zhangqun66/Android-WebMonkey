package com.github.warren_bank.webmonkey.spider;

import com.github.catvod.crawler.Spider;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.List;

/**
 * SpiderCms：CMS 采集源 spider（不依赖 jar，宿主自带）。
 *
 * cj.json 里 api_site 的每一条就是一个 CMS 站：api 是 CMS 接口地址，
 * ext 里的 detail（有的话）是详情接口，否则详情也走 api。
 * CMS 接口是标准 videolist 协议：home 直接 GET api，
 * 分类 ?ac=videolist&t=<tid>&pg=<pg>，详情 ?ac=videolist&ids=<id>，
 * 搜索 ?ac=videolist&wd=<key>&pg=<pg>。
 *
 * playerContent 不发请求：id 就是详情里 $ 后面的播放地址，直接
 * parse=0 交出去；需要解析的地址走现有 parse=1 嗅探流程。
 *
 * 所有 HTTP 失败（非 200 / 非 JSON / 异常）都返回 "{}"，原因记日志，不抛。
 */
public class SpiderCms extends Spider {

    private static final String USER_AGENT = "Mozilla/5.0";
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int URL_LOG_MAX = 120;

    private final String apiUrl;
    private final String detailUrl;

    /** @param apiUrl CMS 接口地址；@param extJson Site 的 ext（{"detail":...} 紧凑 JSON，可为空） */
    public SpiderCms(String apiUrl, String extJson) {
        this.apiUrl = apiUrl == null ? "" : apiUrl;
        String detail = "";
        if (extJson != null && extJson.length() > 0) {
            try {
                JSONObject obj = new JSONObject(extJson);
                detail = obj.optString("detail", "");
            } catch (Throwable ignored) {
            }
        }
        this.detailUrl = detail.length() > 0 ? detail : this.apiUrl;
    }

    public String getApiUrl() {
        return apiUrl;
    }

    public String getDetailUrl() {
        return detailUrl;
    }

    private static String trunc(String s) {
        if (s == null) return "";
        return s.length() > URL_LOG_MAX ? s.substring(0, URL_LOG_MAX) + "..." : s;
    }

    private static String encode(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    /** GET 一个 URL：非 200 或 body 不是 JSON 对象（trim 后不以 { 开头）返回 "{}"，不抛。 */
    private String httpGet(String urlText) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlText);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200) {
                SpiderLog.log("native cms http fail url=" + trunc(urlText) + " code=" + code);
                return "{}";
            }
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            is.close();
            String body = new String(out.toByteArray(), "UTF-8").trim();
            if (!body.startsWith("{")) {
                SpiderLog.log("native cms http fail url=" + trunc(urlText) + " not json len=" + body.length());
                return "{}";
            }
            return body;
        } catch (Throwable e) {
            SpiderLog.log("native cms http fail url=" + trunc(urlText) + " err=" + e);
            return "{}";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        SpiderLog.log("native cms homeContent start url=" + trunc(apiUrl));
        String body = httpGet(apiUrl);
        SpiderLog.log("native cms homeContent done url=" + trunc(apiUrl) + " len=" + body.length());
        return body;
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        String url = apiUrl + "?ac=videolist&t=" + encode(tid) + "&pg=" + (pg == null ? "1" : pg);
        if (extend != null && !extend.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(extend);
                url += "&f=" + encode(obj.toString());
            } catch (Throwable ignored) {
            }
        }
        SpiderLog.log("native cms categoryContent start url=" + trunc(url));
        String body = httpGet(url);
        SpiderLog.log("native cms categoryContent done url=" + trunc(url) + " len=" + body.length());
        return body;
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) {
            SpiderLog.log("native cms detailContent fail ids empty");
            return "{}";
        }
        String url = detailUrl + "?ac=videolist&ids=" + encode(ids.get(0));
        SpiderLog.log("native cms detailContent start url=" + trunc(url));
        String body = httpGet(url);
        SpiderLog.log("native cms detailContent done url=" + trunc(url) + " len=" + body.length());
        return body;
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        SpiderLog.log("native cms playerContent start flag=" + flag + " id=" + trunc(id == null ? "" : id));
        String result;
        try {
            JSONObject obj = new JSONObject();
            obj.put("parse", 0);
            obj.put("jx", 0);
            obj.put("url", id == null ? "" : id);
            obj.put("header", new JSONObject());
            result = obj.toString();
        } catch (Throwable e) {
            SpiderLog.log("native cms playerContent fail err=" + e);
            result = "{}";
        }
        SpiderLog.log("native cms playerContent done len=" + result.length());
        return result;
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        String page = (pg == null || pg.length() == 0) ? "1" : pg;
        String url = apiUrl + "?ac=videolist&wd=" + encode(key) + "&pg=" + page;
        SpiderLog.log("native cms searchContent start url=" + trunc(url));
        String body = httpGet(url);
        SpiderLog.log("native cms searchContent done url=" + trunc(url) + " len=" + body.length());
        return body;
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return searchContent(key, quick, "1");
    }
}
