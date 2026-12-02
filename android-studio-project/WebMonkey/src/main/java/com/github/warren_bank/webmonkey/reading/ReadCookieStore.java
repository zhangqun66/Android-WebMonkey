package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import org.json.JSONObject;

import java.net.URL;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * ReadCookieStore：阅读引擎的 Cookie 存储（GAPS.md §1 A2 / §3 A11）。
 *
 * 对应 Legado 的 CookieStore（持久 Cookie：DB + 内存；会话 Cookie：内存），
 * 本批先做“存 + 带 + 合并”的最小可用版，供后面 ReadEngine.fetch（发请求前
 * 按域名取 Cookie 合并进请求头、响应 Set-Cookie 回写）与 ReadJs.JsCookie
 * （cookie.getCookie / getKey / setCookie / removeCookie）两个批次直接用。
 *
 * 设计要点：
 * - 全部静态方法，任何方法永不抛异常（内部 try/catch），调用方不用再包 try。
 * - 域名 key 按二级域名归一（getSubDomain 式：取 host 的最后两段，如
 *   www.example.com → example.com；IP、localhost、单段 host 原样）。
 * - 只存 Cookie 的名和值；日志只记个数和域名，绝不记 Cookie 内容
 *   （SpiderLog 只写 "cookies saved N for domain=..." 这类行）。
 * - 持久化：SharedPreferences "reading_cookies"，init(Context) 时自动 load 一次；
 *   没调 init 也能用（纯内存）。Context 只用来拿 SharedPreferences，内部存的是
 *   ApplicationContext，绝不存 Activity 引用。
 * - 保存策略：每次写操作（set/remove/clear）后立即 save（量小可接受，不记 dirty）。
 * - 过期：Max-Age<=0 或 Expires 已过期时删除对应 key；未过期的 Expires/Max-Age
 *   记到期时间戳，读取时惰性丢弃过期项。会话/持久分桶（Legado 的 DB/内存两桶）
 *   本批不做：内存里同一张表，持久化时只存名和值、到期时间不落盘（重启后
 *   曾带过期时间的 Cookie 变会话 Cookie），后续批次再分桶。
 * - 超 4096 字节的 Cookie：Legado 是随机丢 key；本批不做截断，后续项。
 * - 纯 Java 8，不引新依赖；不用 android.net，用 java.net（URL、HttpCookie 语义
 *   手工解析，不直接用 java.net.HttpCookie 存取以便按域名归一）。
 */
public class ReadCookieStore {
    private static final String PREFS_NAME = "reading_cookies";
    private static final String KEY_COOKIES = "cookies";

    /** domain -> (key -> value)，LinkedHashMap 保序，拼 header 时顺序稳定。 */
    private static final Map<String, LinkedHashMap<String, String>> STORE =
            new LinkedHashMap<String, LinkedHashMap<String, String>>();
    /** domain + "\n" + key -> 到期时间戳毫秒，0 表示会话 Cookie（无到期时间）。 */
    private static final Map<String, Long> EXPIRY = new LinkedHashMap<String, Long>();
    private static final Object LOCK = new Object();

    private static SharedPreferences prefs;

    // ================= 初始化 / 持久化 =================

    /**
     * 可选初始化持久化。内部只存 ApplicationContext，不存 Activity 引用。
     * init 时自动 load 一次；没调 init 也能用（纯内存）。
     */
    public static void init(Context ctx) {
        try {
            if (ctx == null) return;
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            synchronized (LOCK) {
                prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            }
            load(ctx);
        } catch (Throwable ignored) {
        }
    }

    /** 把内存 Map 写成 JSON 存 SharedPreferences（只存名和值，不存到期时间）。 */
    public static void save(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            JSONObject root = new JSONObject();
            synchronized (LOCK) {
                purgeExpiredLocked(System.currentTimeMillis());
                for (Map.Entry<String, LinkedHashMap<String, String>> e : STORE.entrySet()) {
                    JSONObject one = new JSONObject();
                    for (Map.Entry<String, String> c : e.getValue().entrySet()) {
                        one.put(c.getKey(), c.getValue());
                    }
                    root.put(e.getKey(), one);
                }
            }
            sp.edit().putString(KEY_COOKIES, root.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 从 SharedPreferences 读回内存（到期时间不落盘，读回的 Cookie 一律当会话 Cookie）。 */
    public static void load(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            String text = sp.getString(KEY_COOKIES, "");
            if (text == null || text.length() == 0) return;
            JSONObject root = new JSONObject(text);
            synchronized (LOCK) {
                STORE.clear();
                EXPIRY.clear();
                Iterator<String> domains = root.keys();
                while (domains.hasNext()) {
                    String domain = domains.next();
                    JSONObject one = root.optJSONObject(domain);
                    if (one == null) continue;
                    LinkedHashMap<String, String> map = new LinkedHashMap<String, String>();
                    Iterator<String> keys = one.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        String v = one.optString(k, null);
                        if (v != null) map.put(k, v);
                    }
                    if (!map.isEmpty()) STORE.put(domain, map);
                }
            }
            SpiderLog.log("reading cookie store loaded domains=" + STORE.size());
        } catch (Throwable ignored) {
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        if (prefs != null) return prefs;
        if (ctx == null) return null;
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
        }
        return prefs;
    }

    /** 写操作后立即持久化（量小可接受；prefs 未初始化时只留内存）。 */
    private static void saveIfReady() {
        try {
            if (prefs == null) return;
            save(null);
        } catch (Throwable ignored) {
        }
    }

    // ================= 域名归一 =================

    /**
     * 按二级域名归一：取 host 的最后两段，如 www.example.com → example.com。
     * IP、localhost、单段 host 原样返回；空 host 返回 ""。
     */
    public static String getSubDomain(String host) {
        if (host == null) return "";
        try {
            String h = host.trim().toLowerCase(Locale.US);
            if (h.length() == 0) return "";
            // 去掉端口与 IPv6 方括号
            if (h.startsWith("[")) {
                int end = h.indexOf(']');
                if (end > 0) h = h.substring(1, end);
                return h;
            }
            int colon = h.indexOf(':');
            if (colon >= 0) h = h.substring(0, colon);
            if (h.length() == 0) return "";
            if (isIpLiteral(h) || "localhost".equals(h)) return h;
            String[] parts = h.split("\\.");
            if (parts.length <= 2) return h;
            return parts[parts.length - 2] + "." + parts[parts.length - 1];
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isIpLiteral(String h) {
        if (h.indexOf(':') >= 0) return true; // IPv6
        boolean allDigitDot = true;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (!(c >= '0' && c <= '9' || c == '.')) {
                allDigitDot = false;
                break;
            }
        }
        return allDigitDot;
    }

    /** 从 URL 取归一化域名；URL 非法时返回 ""。 */
    public static String domainOf(String url) {
        if (url == null) return "";
        try {
            String host = new URL(url).getHost();
            return getSubDomain(host);
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ================= 读 =================

    /**
     * 按 url 的域名取存量 Cookie，拼成 "k=v; k2=v2" 返回；无存量返回 ""。
     * 过期项惰性丢弃。归一化域名查不到时再按完整 host 查一次。
     */
    public static String getCookieHeader(String url) {
        try {
            String domain = domainOf(url);
            if (domain.length() == 0) return "";
            synchronized (LOCK) {
                purgeExpiredLocked(System.currentTimeMillis());
                LinkedHashMap<String, String> map = cookiesForLocked(url, domain);
                if (map == null || map.isEmpty()) return "";
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : map.entrySet()) {
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(e.getKey()).append("=").append(e.getValue());
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 同 getCookieHeader（供 JS 的 cookie.getCookie 用）。 */
    public static String getCookie(String url) {
        return getCookieHeader(url);
    }

    /** 取指定 key 的 Cookie 值，没有返回 ""。 */
    public static String getKey(String url, String key) {
        try {
            if (key == null) return "";
            String domain = domainOf(url);
            if (domain.length() == 0) return "";
            synchronized (LOCK) {
                purgeExpiredLocked(System.currentTimeMillis());
                LinkedHashMap<String, String> map = cookiesForLocked(url, domain);
                if (map == null) return "";
                String v = map.get(key);
                return v == null ? "" : v;
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 该域名下存了几个 Cookie（只记个数，供日志/诊断用，不暴露值）。
     */
    public static int countCookies(String url) {
        try {
            String domain = domainOf(url);
            if (domain.length() == 0) return 0;
            synchronized (LOCK) {
                purgeExpiredLocked(System.currentTimeMillis());
                LinkedHashMap<String, String> map = cookiesForLocked(url, domain);
                return map == null ? 0 : map.size();
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    // ================= 写 =================

    /**
     * 解析 Cookie 文本并按域名合并保存（同名 key 覆盖）。
     * 两种输入都接受：
     *  (a) 请求头式 "k=v; k2=v2"（多条 k=v，直接全存）；
     *  (b) 单条 Set-Cookie 行 "k=v; Domain=.example.com; Path=/; Max-Age=3600"
     *      （第一段是 k=v，其后含 Domain/Path/Expires/Max-Age/Secure/HttpOnly/
     *      SameSite 任一属性名时按 Set-Cookie 解析，只存第一段的 k=v）。
     * Domain 属性存在时按它归一（去掉前导点再取最后两段）；否则用 url 的域名。
     * Max-Age<=0 或 Expires 已过期时删除对应 key。
     */
    public static void setCookie(String url, String cookie) {
        try {
            if (cookie == null) return;
            String text = cookie.trim();
            if (text.length() == 0) return;
            String domain = domainOf(url);
            String[] parts = text.split(";");
            if (parts.length == 0) return;
            boolean isSetCookieLine = false;
            for (int i = 1; i < parts.length; i++) {
                String attr = parts[i].trim();
                int eq = attr.indexOf('=');
                String attrName = (eq >= 0 ? attr.substring(0, eq) : attr).trim().toLowerCase(Locale.US);
                if ("domain".equals(attrName) || "path".equals(attrName)
                        || "expires".equals(attrName) || "max-age".equals(attrName)
                        || "secure".equals(attrName) || "httponly".equals(attrName)
                        || "samesite".equals(attrName)) {
                    isSetCookieLine = true;
                    break;
                }
            }
            if (!isSetCookieLine) {
                // (a) 请求头式：每段都是 k=v
                synchronized (LOCK) {
                    for (int i = 0; i < parts.length; i++) {
                        putOneLocked(domain, parts[i], 0L);
                    }
                }
            } else {
                // (b) Set-Cookie 行：只存第一段，解析 Domain / Max-Age / Expires
                String domAttr = null;
                Long maxAge = null;
                Long expiresAt = null;
                for (int i = 1; i < parts.length; i++) {
                    String attr = parts[i].trim();
                    int eq = attr.indexOf('=');
                    String attrName = (eq >= 0 ? attr.substring(0, eq) : attr).trim().toLowerCase(Locale.US);
                    String attrVal = eq >= 0 ? attr.substring(eq + 1).trim() : "";
                    if ("domain".equals(attrName)) {
                        domAttr = attrVal;
                    } else if ("max-age".equals(attrName)) {
                        try {
                            maxAge = Long.parseLong(attrVal);
                        } catch (Throwable ignored) {
                        }
                    } else if ("expires".equals(attrName)) {
                        expiresAt = parseHttpDate(attrVal);
                    }
                }
                if (domAttr != null && domAttr.length() > 0) {
                    if (domAttr.startsWith(".")) domAttr = domAttr.substring(1);
                    String d = getSubDomain(domAttr);
                    if (d.length() > 0) domain = d;
                }
                long expiry = 0L;
                if (maxAge != null) {
                    if (maxAge.longValue() <= 0) {
                        // Max-Age<=0：删除对应 key
                        removeOneLocked(domain, parts[0]);
                        saveIfReady();
                        return;
                    }
                    expiry = System.currentTimeMillis() + maxAge.longValue() * 1000L;
                } else if (expiresAt != null) {
                    if (expiresAt.longValue() <= System.currentTimeMillis()) {
                        removeOneLocked(domain, parts[0]);
                        saveIfReady();
                        return;
                    }
                    expiry = expiresAt.longValue();
                }
                synchronized (LOCK) {
                    putOneLocked(domain, parts[0], expiry);
                }
            }
            SpiderLog.log("reading cookie store set domain=" + domain
                    + " count=" + countCookies(url));
            saveIfReady();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 逐条调 setCookie；Max-Age<=0 或 Expires 已过期的由 setCookie 删除对应 key。
     */
    public static void applySetCookieHeaders(String url, List<String> setCookieHeaders) {
        try {
            if (setCookieHeaders == null) return;
            for (int i = 0; i < setCookieHeaders.size(); i++) {
                setCookie(url, setCookieHeaders.get(i));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 先清该域名的全部 Cookie 再 setCookie。 */
    public static void replaceCookie(String url, String cookie) {
        try {
            removeCookie(url);
            setCookie(url, cookie);
        } catch (Throwable ignored) {
        }
    }

    /** 清该域名全部 Cookie（JS 的 removeCookie 语义按 Legado 是按 url 清全部）。 */
    public static void removeCookie(String url) {
        try {
            String domain = domainOf(url);
            if (domain.length() == 0) return;
            synchronized (LOCK) {
                STORE.remove(domain);
                removeExpiryForDomainLocked(domain);
                // 完整 host 下可能也存过（setCookie 时 Domain 属性与 url 域名不一致的情况）
                String host = hostOf(url);
                if (host != null && !host.equals(domain)) {
                    STORE.remove(host);
                    removeExpiryForDomainLocked(host);
                }
            }
            SpiderLog.log("reading cookie store removed domain=" + domain);
            saveIfReady();
        } catch (Throwable ignored) {
        }
    }

    /** 清该域名下指定 key 的 Cookie。 */
    public static void removeCookie(String url, String key) {
        try {
            if (key == null) return;
            String domain = domainOf(url);
            if (domain.length() == 0) return;
            synchronized (LOCK) {
                LinkedHashMap<String, String> map = cookiesForLocked(url, domain);
                if (map != null) {
                    map.remove(key);
                    EXPIRY.remove(domain + "\n" + key);
                    String host = hostOf(url);
                    if (host != null && !host.equals(domain)) {
                        EXPIRY.remove(host + "\n" + key);
                    }
                    if (map.isEmpty()) STORE.remove(domain);
                }
            }
            saveIfReady();
        } catch (Throwable ignored) {
        }
    }

    /** 清全部 Cookie。 */
    public static void clear() {
        try {
            synchronized (LOCK) {
                STORE.clear();
                EXPIRY.clear();
            }
            SpiderLog.log("reading cookie store cleared");
            saveIfReady();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 静态工具：把存量 Cookie 与请求头里显式写的 Cookie 按 key 合并，显式优先
     * （供 ReadEngine.fetch 用：stored 是 getCookieHeader(url) 的结果，
     * explicit 是源头 / URL 选项里写的 Cookie 头）。
     * 两边都为空返回 ""；任一为空返回另一边原样。
     */
    public static String mergeCookieHeader(String stored, String explicit) {
        try {
            LinkedHashMap<String, String> map = new LinkedHashMap<String, String>();
            putHeaderPairs(map, stored);
            putHeaderPairs(map, explicit);
            if (map.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append("=").append(e.getValue());
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ================= 内部工具 =================

    /** 归一化域名优先；若该 key 下无表，再按完整 host 查一次。 */
    private static LinkedHashMap<String, String> cookiesForLocked(String url, String domain) {
        LinkedHashMap<String, String> map = STORE.get(domain);
        if (map != null) return map;
        String host = hostOf(url);
        if (host != null && !host.equals(domain)) return STORE.get(host);
        return null;
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost().toLowerCase(Locale.US);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** "k=v" 一段存入 domain 表；domain 为空时不存。value 可含 '='（只切第一个）。 */
    private static void putOneLocked(String domain, String pair, long expiry) {
        if (domain == null || domain.length() == 0) return;
        if (pair == null) return;
        String p = pair.trim();
        if (p.length() == 0) return;
        int eq = p.indexOf('=');
        if (eq <= 0) return; // 无 '=' 或 key 为空：不是合法 k=v，丢弃
        String k = p.substring(0, eq).trim();
        String v = p.substring(eq + 1).trim();
        if (k.length() == 0) return;
        LinkedHashMap<String, String> map = STORE.get(domain);
        if (map == null) {
            map = new LinkedHashMap<String, String>();
            STORE.put(domain, map);
        }
        map.put(k, v);
        if (expiry > 0) {
            EXPIRY.put(domain + "\n" + k, Long.valueOf(expiry));
        } else {
            EXPIRY.remove(domain + "\n" + k);
        }
    }

    /** 按 "k=v" 一段删除对应 key（用于 Max-Age<=0 / Expires 已过期）。 */
    private static void removeOneLocked(String domain, String pair) {
        if (domain == null || domain.length() == 0 || pair == null) return;
        String p = pair.trim();
        int eq = p.indexOf('=');
        if (eq <= 0) return;
        String k = p.substring(0, eq).trim();
        LinkedHashMap<String, String> map = STORE.get(domain);
        if (map != null) {
            map.remove(k);
            if (map.isEmpty()) STORE.remove(domain);
        }
        EXPIRY.remove(domain + "\n" + k);
    }

    private static void removeExpiryForDomainLocked(String domain) {
        Iterator<String> it = EXPIRY.keySet().iterator();
        while (it.hasNext()) {
            String k = it.next();
            if (k.startsWith(domain + "\n")) it.remove();
        }
    }

    /** 丢弃已过期的项（调用方须已持 LOCK）。 */
    private static void purgeExpiredLocked(long now) {
        if (EXPIRY.isEmpty()) return;
        List<String> dead = new ArrayList<String>();
        for (Map.Entry<String, Long> e : EXPIRY.entrySet()) {
            if (e.getValue() != null && e.getValue().longValue() > 0
                    && e.getValue().longValue() <= now) {
                dead.add(e.getKey());
            }
        }
        for (int i = 0; i < dead.size(); i++) {
            String ek = dead.get(i);
            int sep = ek.indexOf('\n');
            if (sep < 0) continue;
            String domain = ek.substring(0, sep);
            String key = ek.substring(sep + 1);
            LinkedHashMap<String, String> map = STORE.get(domain);
            if (map != null) {
                map.remove(key);
                if (map.isEmpty()) STORE.remove(domain);
            }
            EXPIRY.remove(ek);
        }
    }

    /** "k=v; k2=v2" 解析进 map（后写的覆盖先写的；value 可含 '='）。 */
    private static void putHeaderPairs(LinkedHashMap<String, String> map, String header) {
        if (header == null) return;
        String[] parts = header.split(";");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.length() == 0) continue;
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String k = p.substring(0, eq).trim();
            String v = p.substring(eq + 1).trim();
            if (k.length() == 0) continue;
            map.put(k, v);
        }
    }

    /** 解析 HTTP 日期（Expires 用，如 "Wed, 21 Oct 2015 07:28:00 GMT"），失败返回 null。 */
    private static Long parseHttpDate(String s) {
        if (s == null) return null;
        String[] patterns = new String[] {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy"
        };
        for (int i = 0; i < patterns.length; i++) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(patterns[i], Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("GMT"));
                return Long.valueOf(f.parse(s.trim()).getTime());
            } catch (ParseException ignored) {
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
