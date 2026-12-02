package com.github.warren_bank.webmonkey.spider;

import android.os.Build;
import android.webkit.CookieManager;

import java.util.List;
import java.util.Map;

/**
 * SpiderCookieBridge（fix42）：WebView Cookie 和爬虫 HttpURLConnection
 * 之间的桥。
 *
 * 背景：WebView 的 Cookie 存在 android.webkit.CookieManager 里，爬虫
 * （SpiderCms 等）用 java.net.HttpURLConnection 发请求，两边完全不通，
 * 代码里也没有 CookieHandler.setDefault。源站弹人机验证时，用户在
 * WebView 里过了验证，通行 Cookie（如 cf_clearance）锁在 WebView 的
 * 罐子里，爬虫下一次请求还是不带它，还是被挡——验证白过了。
 *
 * 这个桥只做两件事，都是静态方法、都包 try/catch、永远不抛异常：
 * ① 读：给定 URL，从 CookieManager 取出该站的 Cookie，拼成可直接放进
 *    HttpURLConnection 的 "Cookie" 请求头字符串（"a=1; b=2" 这种）。
 * ② 写：把 HttpURLConnection 响应里的 Set-Cookie 写回 CookieManager，
 *    让 WebView 下次加载同一站时也能带上（双向同步）。
 *
 * 注意：这里只传 Cookie 字符串本身，不记日志、不落盘；调用方记日志时
 * 只记“有/没有、几对”，不要把 Cookie 值写进日志（见 SpiderLog 里的用法）。
 * Java 8、无 lambda、无 androidx。
 */
public class SpiderCookieBridge {

    /** 读：取某 URL 的 Cookie（可直接当 "Cookie" 请求头）。没有就返回 null。 */
    public static String getCookieHeader(String url) {
        if (url == null || url.length() == 0) return null;
        try {
            String c = CookieManager.getInstance().getCookie(url);
            if (c == null || c.length() == 0) return null;
            return c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 该 URL 下有没有 Cookie（只给日志/判断用，不返回 Cookie 内容）。 */
    public static boolean hasCookies(String url) {
        return getCookieHeader(url) != null;
    }

    /** 该 URL 下有几对 Cookie（只给日志用，数个数不记内容）。 */
    public static int countCookies(String url) {
        String c = getCookieHeader(url);
        if (c == null || c.length() == 0) return 0;
        int n = 1;
        for (int i = 0; i < c.length(); i++) {
            if (c.charAt(i) == ';') n++;
        }
        return n;
    }

    /** 写：把一条 Set-Cookie 值写进 CookieManager（url 是该 Cookie 所属的地址）。 */
    public static void setCookie(String url, String cookie) {
        if (url == null || url.length() == 0) return;
        if (cookie == null || cookie.length() == 0) return;
        try {
            CookieManager.getInstance().setCookie(url, cookie);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 写：把一次 HTTP 响应的全部 Set-Cookie 头写回 CookieManager。
     * headerFields 是 HttpURLConnection.getHeaderFields() 的返回值
     * （key 是头名，大小写不敏感；value 是该头的全部值）。
     */
    public static void applySetCookieHeaders(String url,
            Map<String, List<String>> headerFields) {
        if (url == null || url.length() == 0) return;
        if (headerFields == null || headerFields.isEmpty()) return;
        try {
            for (Map.Entry<String, List<String>> e : headerFields.entrySet()) {
                if (e.getKey() == null) continue;
                if (!e.getKey().equalsIgnoreCase("Set-Cookie")) continue;
                List<String> values = e.getValue();
                if (values == null) continue;
                for (int i = 0; i < values.size(); i++) {
                    setCookie(url, values.get(i));
                }
            }
            flush();
        } catch (Throwable ignored) {
        }
    }

    /** 把 CookieManager 的内存 Cookie 落盘（API 21+ 才有 flush，低版本跳过）。 */
    public static void flush() {
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                CookieManager.getInstance().flush();
            }
        } catch (Throwable ignored) {
        }
    }
}
