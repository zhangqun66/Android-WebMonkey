package com.github.warren_bank.webmonkey.reading;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReadEngine：阅读模块的书源解析引擎，Java 8、无 lambda、无 AndroidX。
 *
 * 完整移植（纯 Java，不引 Kotlin/AndroidX，见 ReadRule）：
 *  - 搜索 / 详情 / 目录 / 正文 / 发现五步，每步都是：按模板拼 URL（支持 GET 和
 *    searchUrl 里 ",{\"method\":\"POST\",\"body\":...}" 这种 Legado 写法，
 *    body 里 searchKey / searchPage 会被替换），发请求，拿回 JSON 或 HTML，
 *    再按规则取字段。
 *  - 规则语法见 ReadRule：@json:/@css:/@xpath:/@regex: 前缀、&&/||/%%
 *    组合、{{...}} 内嵌规则、Jayway JsonPath 全语法、JsoupXpath 全语法、
 *    replaceRegex 替换、nextTocUrl/nextContentUrl 下一页。
 *  - JS 见 ReadJs（第二阶段）：@js: 用 Rhino 跑，java.ajax/connect、
 *    source/book/chapter 的 get/put、base64/hex/md5 等都接了；
 *    不支持 webJs/webView（要 WebView 跑页面）。
 *  - 登录：书源有 loginUrl + loginCheckJs 时先跑检查 JS，失败就先请求
 *    一次 loginUrl 再继续；loginUi（要弹 WebView 登录页）不支持。
 *
 * 网络用 HttpURLConnection（和 SpiderCms 同一套做法），不引 OkHttp，
 * 避免和 catvod 的 okhttp 3.12 版本纠缠；Jsoup 用 catvod 已带进来的
 * org.jsoup:jsoup:1.15.3（api 依赖，app 模块可直接用）。
 */
public class ReadEngine {
    private static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 15000;
    private static final int MAX_BODY = 8 * 1024 * 1024;

    public static void checkSupported(String rule) throws Exception {
        ReadRule.checkSupported(rule);
    }

    /** 登录检查：有 loginCheckJs 就跑一次，返回 false/空就先请求 loginUrl 再继续。 */
    public static void loginIfNeeded(ReadSource src) throws Exception {
        if (src == null || src.loginCheckJs == null || src.loginCheckJs.trim().length() == 0) return;
        if (src.loginUi != null && src.loginUi.trim().length() > 0) {
            throw new UnsupportedOperationException("该书源要 WebView 登录（loginUi），当前版暂不支持");
        }
        ReadJs.setContext(src, null, null);
        try {
            String ok = ReadJs.evalToString(src.loginCheckJs, "", src.url);
            if (ok == null || ok.trim().length() == 0 || "false".equalsIgnoreCase(ok.trim())) {
                if (src.loginUrl != null && src.loginUrl.trim().length() > 0) {
                    fetch(src, src.loginUrl, "", 1);
                }
            }
        } finally {
            ReadJs.clearContext();
        }
    }

    /** 发请求。urlTemplate 里可含 searchKey / {{key}} / {{searchPage}} / {{page}} 占位，<js>...</js> 先跑 JS。 */
    public static String fetch(ReadSource src, String urlTemplate, String keyword, int page) throws Exception {
        String spec = urlTemplate == null ? "" : urlTemplate.trim();
        if (spec.contains("<js>")) {
            spec = ReadJs.evalUrlJs(spec, src == null ? "" : src.url);
        }
        // 先按 Legado 写法把 url 和 ,{"method":...} 切开，关键词在 URL 里要 URL 编码，
        // 在 POST body 里是原文；以前是整段一起替换，body 里的关键词也被编码错了。
        String urlPart = spec;
        String optPart = null;
        int comma = spec.indexOf(",{");
        if (comma > 0) {
            urlPart = spec.substring(0, comma).trim();
            optPart = spec.substring(comma + 1);
        }
        // 先解析选项：method / body / charset / contentType。URL 里的关键词编码
        // 要用源声明的 charset（比如 gb2312 的站，关键词也要按 gb2312 编码），
        // 所以选项解析要放在 replaceUrlPlaceholders 之前。
        String method = "GET";
        String body = null;
        String reqCharset = "UTF-8"; // 请求用的 charset（源选项里声明的），别和后面响应解码的 charset 重名
        String contentType = null; // 源明确写了才用；没写按 body 形式推断
        if (optPart != null) {
            try {
                JSONObject opt = new JSONObject(optPart);
                // 有的书源写 "method":"post" 小写，HttpURLConnection 只认大写，
                // 不转就报 ProtocolException，整源搜不到。
                method = opt.optString("method", "GET").trim().toUpperCase();
                if (opt.has("charset")) {
                    String c = opt.optString("charset", "").trim();
                    if (c.length() > 0) reqCharset = c;
                }
                if (opt.has("body")) {
                    Object b = opt.get("body");
                    body = b instanceof JSONObject || b instanceof JSONArray ? b.toString() : String.valueOf(b);
                    body = replaceBodyPlaceholders(body, keyword, page);
                }
                if (opt.has("contentType")) contentType = opt.optString("contentType");
            } catch (Throwable ignored) {
            }
        }
        String url = replaceUrlPlaceholders(urlPart, src, keyword, page, reqCharset);
        // 很多书源的 searchUrl 是相对地址（/search.php?...），要按书源地址补全，
        // 否则 new URL 直接报 no protocol，整源搜不到。
        if (src != null) url = resolveUrl(src.url, url);
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestMethod(method);
            conn.setRequestProperty("User-Agent", DEFAULT_UA);
            conn.setRequestProperty("Accept", "application/json, text/html, */*; q=0.01");
            conn.setRequestProperty("Accept-Encoding", "identity");
            applyHeader(src, conn);
            if ("POST".equalsIgnoreCase(method) && body != null) {
                conn.setDoOutput(true);
                // Content-Type：源明确写了就用源的；没写时按 body 形式推断——
                // JSON 体（{ 或 [ 开头）发 application/json，form 体（key=value）
                // 发 application/x-www-form-urlencoded。以前默认 application/json，
                // PHP 站不认，$_POST 是空的，搜不到东西。
                String ct = contentType;
                if (ct == null || ct.trim().length() == 0) {
                    String t = body.trim();
                    ct = (t.startsWith("{") || t.startsWith("[")) ? "application/json" : "application/x-www-form-urlencoded";
                }
                conn.setRequestProperty("Content-Type", ct);
                // body 按源声明的 charset 编码（比如 gb2312），不支持的 charset 回退 UTF-8。
                byte[] data;
                try {
                    data = body.getBytes(reqCharset);
                } catch (Throwable e) {
                    data = body.getBytes("UTF-8");
                }
                conn.setRequestProperty("Content-Length", String.valueOf(data.length));
                OutputStream os = conn.getOutputStream();
                os.write(data);
                os.flush();
                os.close();
            }
            int code = conn.getResponseCode();
            in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            byte[] data = readAll(in, MAX_BODY);
            String charset = "UTF-8";
            String ct = conn.getContentType();
            if (ct != null) {
                Matcher m = Pattern.compile("charset=([^;]+)").matcher(ct);
                if (m.find()) charset = m.group(1).trim();
            }
            String text = data == null ? "" : new String(data, charset);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            SpiderLog.log("native reading fetch " + method + " " + url + " code=" + code + " bytes=" + (data == null ? 0 : data.length));
            if (code < 200 || code >= 400) throw new Exception("HTTP " + code);
            return text;
        } catch (Exception e) {
            SpiderLog.log("native reading fetch fail " + method + " " + url + " err=" + e);
            throw e;
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    /** Legado <A,B> 分页语法：第 1 页用逗号前的部分，第 2 页起用逗号后的部分。
     *  比如 /latest/<,index_{{page}}.html>：第 1 页 → /latest/，第 2 页 → /latest/index_2.html。
     *  没逗号或没闭合的 <...> 不是这写法，保留原样（连尖括号一起），不炸。
     *  搜索和发现都走 replaceUrlPlaceholders，所以两边都生效。 */
    private static String applyPageBranch(String url, int page) {
        if (url == null) return "";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < url.length()) {
            int lt = url.indexOf('<', i);
            if (lt < 0) {
                sb.append(url.substring(i));
                break;
            }
            sb.append(url.substring(i, lt));
            int gt = url.indexOf('>', lt + 1);
            if (gt < 0) {
                sb.append(url.substring(lt));
                break;
            }
            String inside = url.substring(lt + 1, gt);
            int comma = inside.indexOf(',');
            if (comma < 0) {
                sb.append(url.substring(i, gt + 1));
            } else {
                String a = inside.substring(0, comma);
                String b = inside.substring(comma + 1);
                sb.append(page <= 1 ? a : b);
            }
            i = gt + 1;
        }
        return sb.toString();
    }

    /** URL 里的占位：{{key}} / {{searchKey}} / searchKey（URL 编码）、{{searchPage}} / {{page}} / searchPage；
     * 剩下的 {{...}} 是 JS 段（比如 {{cookie.removeCookie(source.getKey())}}），跑 Rhino，
     * 跑失败就替换成空串继续，不让一个 JS 段拖垮整次请求。 */
    private static String replaceUrlPlaceholders(String urlPart, ReadSource src, String keyword, int page, String charset) throws Exception {
        // 关键词在 URL 里要 URL 编码，按源声明的 charset 编（gb2312 的站要 gb2312 编码的关键词）；
        // 不支持的 charset 回退 UTF-8。
        String cs = (charset == null || charset.trim().length() == 0) ? "UTF-8" : charset.trim();
        String enc;
        try {
            enc = keyword == null ? "" : URLEncoder.encode(keyword, cs);
        } catch (Throwable e) {
            enc = keyword == null ? "" : URLEncoder.encode(keyword, "UTF-8");
        }
        String out = urlPart;
        // Legado <A,B> 分页语法：第 1 页用逗号前，第 2 页起用逗号后。先选分支，
        // 再替换 {{page}}，这样 B 里的 {{page}} 才能换成页码。
        out = applyPageBranch(out, page);
        out = out.replace("{{key}}", enc);
        out = out.replace("{{searchKey}}", enc);
        out = out.replace("searchKey", enc);
        out = out.replace("{{searchPage}}", String.valueOf(page));
        out = out.replace("{{page}}", String.valueOf(page));
        out = out.replace("searchPage", String.valueOf(page));
        // 剩下的 {{...}} 当 JS 算
        int start = out.indexOf("{{");
        while (start >= 0) {
            int end = out.indexOf("}}", start + 2);
            if (end < 0) break;
            String js = out.substring(start + 2, end).trim();
            String v = "";
            if (js.length() > 0) {
                try {
                    if (src != null && ReadJs.context() == null) ReadJs.setContext(src, null, null);
                    v = ReadJs.evalToString(js, "", src == null ? "" : src.url);
                } catch (Throwable t) {
                    SpiderLog.log("native reading fetch url js fail js=" + js + " err=" + t);
                    v = "";
                }
            }
            out = out.substring(0, start) + v + out.substring(end + 2);
            start = out.indexOf("{{");
        }
        return out.trim();
    }

    /** POST body 里的占位：关键词用原文（不 URL 编码）。 */
    private static String replaceBodyPlaceholders(String body, String keyword, int page) {
        String k = keyword == null ? "" : keyword;
        String out = body;
        out = out.replace("{{key}}", k);
        out = out.replace("{{searchKey}}", k);
        out = out.replace("searchKey", k);
        out = out.replace("{{searchPage}}", String.valueOf(page));
        out = out.replace("{{page}}", String.valueOf(page));
        out = out.replace("searchPage", String.valueOf(page));
        return out;
    }

    /** 书源 header 字段：支持 JSON {"User-Agent":"..."}，也支持 "Key: Value" 多行。 */
    private static void applyHeader(ReadSource src, HttpURLConnection conn) {
        if (src == null || src.header == null) return;
        String h = src.header.trim();
        if (h.length() == 0) return;
        try {
            if (h.startsWith("{")) {
                JSONObject o = new JSONObject(h);
                JSONArray keys = o.names();
                if (keys != null) {
                    for (int i = 0; i < keys.length(); i++) {
                        String k = keys.getString(i);
                        conn.setRequestProperty(k, o.optString(k, ""));
                    }
                }
                return;
            }
            for (String line : h.split("\n")) {
                int idx = line.indexOf(':');
                if (idx > 0) conn.setRequestProperty(line.substring(0, idx).trim(), line.substring(idx + 1).trim());
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] readAll(InputStream in, int max) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > max) throw new Exception("响应过大");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static boolean isJson(String text) {
        if (text == null) return false;
        String t = text.trim();
        return t.startsWith("{") || t.startsWith("[");
    }

    /** 简单 JsonPath：$.a.b、$.a[0]、$.a[*]、a.b。返回 JSONObject / JSONArray / String / null。 */
    public static Object jsonPath(Object root, String rule) {
        if (root == null || rule == null) return null;
        String r = rule.trim();
        if (r.length() == 0) return root;
        if (r.startsWith("$")) r = r.substring(1);
        if (r.startsWith(".")) r = r.substring(1);
        if (r.length() == 0) return root;
        Object cur = root;
        for (String part : r.split("\\.")) {
            if (cur == null) return null;
            // a[0] / a[*]
            Matcher m = Pattern.compile("^([^\\[\\]]+)(\\[(\\d+|\\*)\\])?$").matcher(part);
            if (!m.find()) return null;
            String key = m.group(1);
            String idx = m.group(3);
            if (cur instanceof JSONObject) {
                cur = ((JSONObject) cur).opt(key);
            } else {
                return null;
            }
            if (idx != null && cur instanceof JSONArray) {
                JSONArray a = (JSONArray) cur;
                if ("*".equals(idx)) {
                    // [*] 后面还有字段时在外层处理不了，这里直接返回数组本身
                    return a;
                }
                int i = Integer.parseInt(idx);
                cur = (i >= 0 && i < a.length()) ? a.opt(i) : null;
            }
        }
        return cur;
    }

    public static String jsonString(Object root, String rule) {
        Object v = jsonPath(root, rule);
        if (v == null) return "";
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) sb.append("\n");
                sb.append(String.valueOf(a.opt(i)));
            }
            return sb.toString();
        }
        return String.valueOf(v);
    }

    /** HTML 规则：CSS 选择器，可带 @text/@href/@src/@html；"##" 后面的丢弃。 */
    public static String htmlString(String html, String baseUrl, String rule) {
        if (html == null || rule == null) return "";
        String r = rule.trim();
        if (r.length() == 0) return Jsoup.parse(html).text();
        int hash = r.indexOf("##");
        if (hash >= 0) r = r.substring(0, hash).trim();
        String attr = "text";
        int at = r.lastIndexOf('@');
        if (at > 0) {
            attr = r.substring(at + 1).trim();
            r = r.substring(0, at).trim();
        }
        try {
            Document doc = Jsoup.parse(html, baseUrl == null ? "" : baseUrl);
            Elements els = doc.select(r);
            if (els.isEmpty()) return "";
            Element el = els.first();
            if ("href".equals(attr) || "src".equals(attr)) return el.absUrl(attr);
            if ("html".equals(attr)) return el.html();
            if ("text".equals(attr)) return el.text();
            return el.attr(attr);
        } catch (Throwable t) {
            return "";
        }
    }

    public static List<Element> htmlList(String html, String baseUrl, String rule) {
        List<Element> out = new ArrayList<Element>();
        if (html == null || rule == null) return out;
        String r = rule.trim();
        int hash = r.indexOf("##");
        if (hash >= 0) r = r.substring(0, hash).trim();
        int at = r.lastIndexOf('@');
        if (at > 0) r = r.substring(0, at).trim();
        try {
            Document doc = Jsoup.parse(html, baseUrl == null ? "" : baseUrl);
            out.addAll(doc.select(r));
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 正文分页兜底：nextContentUrl 规则没算出下一页时，跟页面里同章节的 xxx_2.html 这类链接。
     *  只认同目录、同章节前缀、页码更大的链接，上一章/下一章的链接不会误跟。 */
    private static String contentPaginationFallback(String body, String curUrl) {
        try {
            Document doc = Jsoup.parse(body == null ? "" : body, curUrl == null ? "" : curUrl);
            String dir = curUrl;
            int slash = dir.lastIndexOf('/');
            if (slash < 0) return "";
            dir = dir.substring(0, slash + 1);
            String tail = curUrl.substring(slash + 1);
            String prefix = tail;
            int curPage = 1;
            int us = tail.lastIndexOf('_');
            int dot = tail.lastIndexOf('.');
            if (us > 0 && dot > us) {
                try {
                    curPage = Integer.parseInt(tail.substring(us + 1, dot));
                    prefix = tail.substring(0, us);
                } catch (Throwable ignored) {
                }
            } else if (dot > 0) {
                prefix = tail.substring(0, dot);
            }
            String best = "";
            int bestPage = Integer.MAX_VALUE;
            Elements links = doc.select("a[href]");
            for (int i = 0; i < links.size(); i++) {
                String href = links.get(i).attr("href");
                if (href == null || href.length() == 0) continue;
                String abs = resolveUrl(curUrl, href);
                if (abs.length() == 0 || !abs.startsWith(dir)) continue;
                String t2 = abs.substring(dir.length());
                int us2 = t2.lastIndexOf('_');
                int dot2 = t2.lastIndexOf('.');
                if (us2 <= 0 || dot2 <= us2) continue;
                if (!t2.substring(0, us2).equals(prefix)) continue;
                int p2;
                try {
                    p2 = Integer.parseInt(t2.substring(us2 + 1, dot2));
                } catch (Throwable ignored) {
                    continue;
                }
                if (p2 > curPage && p2 < bestPage) {
                    bestPage = p2;
                    best = abs;
                }
            }
            if (best.length() > 0) SpiderLog.log("native reading content pagination fallback nextUrl=" + best);
            return best;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 取单个字段：走 ReadRule（@json/@css/@xpath/@regex、&&/||、{{...}} 内嵌）。 */
    public static String field(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        ReadRule.checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        String r = ReadRule.firstSegment(rule);
        if (isJson(body) && jsonRoot != null) {
            return ReadRule.evalString(body, baseUrl, r, jsonRoot, htmlEl);
        }
        if (htmlEl != null) {
            return ReadRule.evalString(body, baseUrl, r, jsonRoot, htmlEl);
        }
        return ReadRule.evalString(body, baseUrl, r, jsonRoot, null);
    }

    /** 字段规则取完后应用 replaceRegex（字段级替换，格式同 ReadRule.applyReplace）。 */
    public static String fieldWithReplace(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, String replaceRegex) throws Exception {
        return ReadRule.applyReplace(field(body, baseUrl, rule, jsonRoot, htmlEl), replaceRegex);
    }

    private static final java.util.Set<String> loggedFieldFails = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** 单个字段取值：失败只记日志、返回空串，不让一个坏字段拖垮整次搜索/目录/详情。
     *  同一个字段同一种错只记一次，否则几百章的目录会把日志刷爆。 */
    public static String safeEval(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, String where) {
        try {
            return ReadRule.evalString(body, baseUrl, rule, jsonRoot, htmlEl);
        } catch (Throwable t) {
            String key = where + "|" + rule + "|" + t.getClass().getName();
            if (loggedFieldFails.size() < 200 && loggedFieldFails.add(key)) {
                SpiderLog.log("native reading field fail where=" + where + " rule=" + rule + " err=" + t);
            }
            return "";
        }
    }

    public static Object parseJson(String body) throws Exception {
        String t = body.trim();
        if (t.startsWith("[")) return new JSONArray(t);
        return new JSONObject(t);
    }

    public static String resolveUrl(String base, String url) {
        if (url == null || url.length() == 0) return "";
        url = url.trim();
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        if (url.startsWith("//")) return "https:" + url;
        try {
            return new URL(new URL(base), url).toString();
        } catch (Throwable ignored) {
            return url;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 四步解析：搜索 / 详情 / 目录 / 正文
    // ---------------------------------------------------------------------------------------------

    public static List<ReadBook> search(ReadSource src, String keyword, int page) throws Exception {
        if (src.searchUrl == null || src.searchUrl.trim().length() == 0) {
            throw new Exception("该书源没有 searchUrl");
        }
        ReadJs.setContext(src, null, null);
        loginIfNeeded(src);
        ReadJs.setContext(src, null, null);
        String body = fetch(src, src.searchUrl, keyword, page);
        String listRule = ReadSource.ruleString(src.ruleSearch, "bookList");
        checkSupported(listRule);
        List<ReadBook> out = new ArrayList<ReadBook>();
        Object jsonRoot = null;
        if (isJson(body)) jsonRoot = parseJson(body);
        List<Object> items = ReadRule.evalList(body, src.url, listRule, jsonRoot);
        SpiderLog.log("native reading search src=" + src.name + " key=" + keyword + " listItems=" + items.size() + " listRule=" + listRule);
        for (Object itemObj : items) {
            ReadBook b = new ReadBook();
            ReadJs.setContext(src, b, null);
            if (itemObj instanceof JSONObject) {
                JSONObject item = (JSONObject) itemObj;
                b.name = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "name"), item, null, "search.name");
                b.author = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "author"), item, null, "search.author");
                b.intro = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "intro"), item, null, "search.intro");
                b.coverUrl = resolveUrl(src.url, safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "coverUrl"), item, null, "search.coverUrl"));
                b.bookUrl = resolveUrl(src.url, safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "bookUrl"), item, null, "search.bookUrl"));
            } else if (itemObj instanceof Element) {
                Element el = (Element) itemObj;
                b.name = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "name"), null, el, "search.name");
                b.author = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "author"), null, el, "search.author");
                b.intro = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "intro"), null, el, "search.intro");
                b.coverUrl = resolveUrl(src.url, safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "coverUrl"), null, el, "search.coverUrl"));
                b.bookUrl = resolveUrl(src.url, safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "bookUrl"), null, el, "search.bookUrl"));
            } else if (itemObj != null) {
                b.name = String.valueOf(itemObj);
            }
            b.sourceUrl = src.url;
            b.sourceName = src.name;
            if (b.name.length() > 0 && b.bookUrl.length() > 0) out.add(b);
        }
        if (out.isEmpty() && !items.isEmpty()) {
            // 列表找到了，书名/地址却全空：把第一条的取值记下来，下次看日志就知道是哪个字段的规则不对
            Object first = items.get(0);
            if (first instanceof Element) {
                Element el = (Element) first;
                String n = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "name"), null, el, "search.diag.name");
                String u = safeEval(body, src.url, ReadSource.ruleString(src.ruleSearch, "bookUrl"), null, el, "search.diag.bookUrl");
                SpiderLog.log("native reading search empty src=" + src.name + " firstName=" + n + " firstBookUrl=" + u + " nameRule=" + ReadSource.ruleString(src.ruleSearch, "name") + " bookUrlRule=" + ReadSource.ruleString(src.ruleSearch, "bookUrl"));
            } else {
                SpiderLog.log("native reading search empty src=" + src.name + " firstItem=" + String.valueOf(first));
            }
        }
        SpiderLog.log("native reading search src=" + src.name + " key=" + keyword + " results=" + out.size());
        return out;
    }

    /** 发现分类：解析书源的 exploreUrl。支持三种写法：
     *  JSON 对象 {"玄幻":"https://...","都市":"https://..."}；
     *  多行 "分类名::地址"；
     *  单个地址（没有分类名时用书源名当分类名）。返回每项 {分类名, 地址}。 */
    public static List<String[]> exploreCategories(ReadSource src) {
        List<String[]> out = new ArrayList<String[]>();
        String raw = src == null ? "" : src.exploreUrl;
        if (raw == null) return out;
        raw = raw.trim();
        if (raw.length() == 0) return out;
        if (raw.startsWith("{")) {
            try {
                JSONObject o = new JSONObject(raw);
                java.util.Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String name = keys.next();
                    String url = o.optString(name, "");
                    if (url.length() > 0) out.add(new String[]{name, url});
                }
                return out;
            } catch (Throwable ignored) {
            }
        }
        if (raw.startsWith("[")) {
            // exploreUrl 是 JSON 数组：[{"title":"男生","url":"..."}, ...]，常见于
            // 鬼书集网这类源。以前没解析，整串 JSON 被当成地址去抓，直接 404。
            // url 为空的是分组标题，跳过；解析不到有效分类时退回下面的行解析。
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String name = o.optString("title", "");
                    if (name.length() == 0) name = o.optString("name", "");
                    String u = o.optString("url", "");
                    if (name.length() > 0 && u.length() > 0) out.add(new String[]{name, u});
                }
                if (!out.isEmpty()) return out;
            } catch (Throwable ignored) {
            }
        }
        String[] lines = raw.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.length() == 0) continue;
            int sep = line.indexOf("::");
            if (sep > 0) {
                out.add(new String[]{line.substring(0, sep).trim(), line.substring(sep + 2).trim()});
            } else {
                out.add(new String[]{src.name, line});
            }
        }
        return out;
    }

    /** 发现的字段规则：ruleExplore 里没有就用 ruleSearch 的（发现本来就是复用搜索的
     *  字段解析；有些源的 ruleExplore 只写了 bookList，字段全靠搜索规则）。 */
    private static String exploreRule(ReadSource src, String key) {
        String r = ReadSource.ruleString(src.ruleExplore, key);
        if (r.length() == 0) r = ReadSource.ruleString(src.ruleSearch, key);
        return r;
    }

    /** 发现页：按 exploreUrl + ruleExplore 取书单，复用 search 的字段解析。 */
    public static List<ReadBook> explore(ReadSource src, String exploreUrl) throws Exception {
        return explore(src, exploreUrl, 1);
    }

    /** 发现分页：page>1 时把地址里的 {{page}} 或尾巴的数字页码（…/1.html）
     *  换成对应页码；没有页码的地址只能拉第 1 页。 */
    public static List<ReadBook> explore(ReadSource src, String exploreUrl, int page) throws Exception {
        if (src.ruleExplore == null) throw new Exception("该书源没有 ruleExplore");
        String url = exploreUrl == null || exploreUrl.length() == 0 ? src.exploreUrl : exploreUrl;
        if (url == null || url.trim().length() == 0) throw new Exception("该书源没有 exploreUrl");
        url = explorePageUrl(url, page);
        ReadJs.setContext(src, null, null);
        loginIfNeeded(src);
        ReadJs.setContext(src, null, null);
        String body = fetch(src, url, "", page);
        String listRule = ReadSource.ruleString(src.ruleExplore, "bookList");
        if (listRule.length() == 0) listRule = ReadSource.ruleString(src.ruleSearch, "bookList");
        checkSupported(listRule);
        List<ReadBook> out = new ArrayList<ReadBook>();
        Object jsonRoot = null;
        if (isJson(body)) jsonRoot = parseJson(body);
        List<Object> items = ReadRule.evalList(body, src.url, listRule, jsonRoot);
        if (items.isEmpty()) {
            // 发现的 bookList 抓不到东西时，用搜索的 bookList 再试一次：
            // 有些源的 ruleExplore.bookList 是写给别的页面的，或者根本不对。
            String searchListRule = ReadSource.ruleString(src.ruleSearch, "bookList");
            if (searchListRule.length() > 0 && !searchListRule.equals(listRule)) {
                SpiderLog.log("native reading explore list fallback src=" + src.name + " rule=" + listRule);
                listRule = searchListRule;
                checkSupported(listRule);
                items = ReadRule.evalList(body, src.url, listRule, jsonRoot);
            }
        }
        SpiderLog.log("native reading explore list src=" + src.name + " rule=" + listRule + " listItems=" + items.size());
        String firstName = "";
        String firstUrl = "";
        for (Object itemObj : items) {
            ReadBook b = new ReadBook();
            ReadJs.setContext(src, b, null);
            if (itemObj instanceof JSONObject) {
                JSONObject item = (JSONObject) itemObj;
                b.name = ReadRule.evalString(body, src.url, exploreRule(src, "name"), item, null);
                b.author = ReadRule.evalString(body, src.url, exploreRule(src, "author"), item, null);
                b.intro = ReadRule.evalString(body, src.url, exploreRule(src, "intro"), item, null);
                b.coverUrl = resolveUrl(src.url, ReadRule.evalString(body, src.url, exploreRule(src, "coverUrl"), item, null));
                b.bookUrl = resolveUrl(src.url, ReadRule.evalString(body, src.url, exploreRule(src, "bookUrl"), item, null));
            } else if (itemObj instanceof Element) {
                Element el = (Element) itemObj;
                b.name = field(body, src.url, exploreRule(src, "name"), null, el);
                b.author = field(body, src.url, exploreRule(src, "author"), null, el);
                b.intro = field(body, src.url, exploreRule(src, "intro"), null, el);
                b.coverUrl = resolveUrl(src.url, field(body, src.url, exploreRule(src, "coverUrl"), null, el));
                b.bookUrl = resolveUrl(src.url, field(body, src.url, exploreRule(src, "bookUrl"), null, el));
            }
            if (firstName.length() == 0) { firstName = b.name; firstUrl = b.bookUrl; }
            b.sourceUrl = src.url;
            b.sourceName = src.name;
            if (b.name.length() > 0 && b.bookUrl.length() > 0) out.add(b);
        }
        SpiderLog.log("native reading explore src=" + src.name + " results=" + out.size()
                + (out.isEmpty() ? " firstName=" + firstName + " firstUrl=" + firstUrl : ""));
        return out;
    }

    private static String explorePageUrl(String url, int page) {
        if (url == null) return "";
        if (page <= 1) return url;
        if (url.contains("{{page}}") || url.contains("{{searchPage}}")) return url;
        int slash = url.lastIndexOf('/');
        String tail = slash >= 0 ? url.substring(slash + 1) : url;
        if (tail.contains("?") || tail.contains("#")) return url;
        int dot = tail.lastIndexOf('.');
        String num = dot > 0 ? tail.substring(0, dot) : tail;
        if (num.length() == 0) return url;
        for (int i = 0; i < num.length(); i++) {
            if (num.charAt(i) < '0' || num.charAt(i) > '9') return url;
        }
        String nt = String.valueOf(page) + (dot > 0 ? tail.substring(dot) : "");
        return (slash >= 0 ? url.substring(0, slash + 1) : "") + nt;
    }

    /** 详情页：补全简介/封面/目录地址；规则缺失时原值不动。 */
    public static ReadBook detail(ReadSource src, ReadBook book) throws Exception {
        if (book.bookUrl == null || book.bookUrl.length() == 0) return book;
        if (src.ruleBookInfo == null) return book;
        ReadJs.setContext(src, book, null);
        String body = fetch(src, book.bookUrl, "", 1);
        String tocRule = ReadSource.ruleString(src.ruleBookInfo, "tocUrl");
        Object jsonRoot = null;
        if (isJson(body)) jsonRoot = parseJson(body);
        String v;
        v = safeEval(body, book.bookUrl, ReadSource.ruleString(src.ruleBookInfo, "name"), jsonRoot, null, "detail.name");
        if (v.length() > 0) book.name = v;
        v = safeEval(body, book.bookUrl, ReadSource.ruleString(src.ruleBookInfo, "author"), jsonRoot, null, "detail.author");
        if (v.length() > 0) book.author = v;
        v = safeEval(body, book.bookUrl, ReadSource.ruleString(src.ruleBookInfo, "intro"), jsonRoot, null, "detail.intro");
        if (v.length() > 0) book.intro = v;
        v = safeEval(body, book.bookUrl, ReadSource.ruleString(src.ruleBookInfo, "coverUrl"), jsonRoot, null, "detail.coverUrl");
        if (v.length() > 0) book.coverUrl = resolveUrl(book.bookUrl, v);
        v = safeEval(body, book.bookUrl, tocRule, jsonRoot, null, "detail.tocUrl");
        if (v.length() > 0) book.tocUrl = resolveUrl(book.bookUrl, v);
        if (book.tocUrl == null || book.tocUrl.length() == 0) book.tocUrl = book.bookUrl;
        SpiderLog.log("native reading detail src=" + src.name + " book=" + book.name + " tocUrl=" + book.tocUrl);
        return book;
    }

    public static List<ReadBook.ReadChapter> toc(ReadSource src, ReadBook book) throws Exception {
        String url = (book.tocUrl != null && book.tocUrl.length() > 0) ? book.tocUrl : book.bookUrl;
        ReadJs.setContext(src, book, null);
        final List<ReadBook.ReadChapter> out = new ArrayList<ReadBook.ReadChapter>();
        // 目录分页多线程抓：每页站点响应要 2~5 秒，一页一页等太慢（977 章的书要将近 1 分钟）。
        // 8 个线程并行抓，抓完按页码拼回顺序——发现顺序不等于页码顺序（比如第 12 页
        // 可能比第 4 页先被发现），最多抓 20 页。流式补位：用 CompletionService 等
        // 任意一个跑完就马上补下一页，不等整批都跑完——以前是 4 个一批等齐，最慢的
        // 一页（8 秒）会拖住整批，7 页目录要 28 秒；现在 8 个槽位轮流补，同样 7 页
        // 大约 12 秒。瓶颈主要还是站本身慢（每页 3~8 秒），线程只是把等待重叠起来。
        final java.util.concurrent.ConcurrentLinkedQueue<String> queue = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        final java.util.Set<String> visited = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
        final java.util.Map<String, List<ReadBook.ReadChapter>> pageChapters = new java.util.concurrent.ConcurrentHashMap<String, List<ReadBook.ReadChapter>>();
        final java.util.List<String> pageOrder = java.util.Collections.synchronizedList(new ArrayList<String>());
        final java.util.concurrent.atomic.AtomicInteger fetched = new java.util.concurrent.atomic.AtomicInteger(0);
        final ReadSource fsrc = src;
        final ReadBook fbook = book;
        queue.add(url);
        visited.add(url);
        pageOrder.add(url);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            java.util.concurrent.ExecutorCompletionService<Object> ecs = new java.util.concurrent.ExecutorCompletionService<Object>(pool);
            int submitted = 0;
            while (fetched.get() < 20 && (!queue.isEmpty() || submitted > 0)) {
                while (submitted < 8 && !queue.isEmpty() && fetched.get() < 20) {
                    String u = queue.poll();
                    if (u == null || u.length() == 0) continue;
                    fetched.incrementAndGet();
                    final String pageUrl = u;
                    ecs.submit(new java.util.concurrent.Callable<Object>() {
                        @Override
                        public Object call() {
                            fetchTocPage(fsrc, fbook, pageUrl, pageChapters, queue, visited, pageOrder);
                            return null;
                        }
                    });
                    submitted++;
                }
                if (submitted == 0) break;
                try { ecs.take(); } catch (Throwable ignored) {}
                submitted--;
            }
        } finally {
            pool.shutdown();
        }
        // 按页码拼回顺序：目录页地址 index_N.html 里的 N，没有序号的是第 1 页
        java.util.List<String> ordered = new ArrayList<String>(pageOrder);
        java.util.Collections.sort(ordered, new java.util.Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int pa = tocPageNumber(a);
                int pb = tocPageNumber(b);
                if (pa != pb) return pa - pb;
                return pageOrder.indexOf(a) - pageOrder.indexOf(b);
            }
        });
        for (int i = 0; i < ordered.size(); i++) {
            List<ReadBook.ReadChapter> cs = pageChapters.get(ordered.get(i));
            if (cs != null) out.addAll(cs);
        }
        SpiderLog.log("native reading toc src=" + src.name + " book=" + book.name + " chapters=" + out.size());
        return out;
    }

    /** 目录页码：index_12.html -> 12，没有序号的（第 1 页）-> 1。 */
    private static int tocPageNumber(String url) {
        if (url == null) return 1;
        int slash = url.lastIndexOf('/');
        String tail = slash >= 0 ? url.substring(slash + 1) : url;
        int us = tail.lastIndexOf('_');
        int dot = tail.lastIndexOf('.');
        if (us > 0 && dot > us) {
            try { return Integer.parseInt(tail.substring(us + 1, dot)); } catch (Throwable ignored) {}
        }
        return 1;
    }

    /** 抓一页目录（在线程池里跑）：取章节、算下一页、把新发现的分页地址放进队列。
     *  单页失败只记日志，不拖垮整个目录。 */
    private static void fetchTocPage(ReadSource src, ReadBook book, String pageUrl,
            java.util.Map<String, List<ReadBook.ReadChapter>> pageChapters,
            java.util.Queue<String> queue, java.util.Set<String> visited, java.util.List<String> pageOrder) {
        ReadJs.setContext(src, book, null);
        try {
            String body = fetch(src, pageUrl, "", 1);
            String listRule = ReadSource.ruleString(src.ruleToc, "chapterList");
            checkSupported(listRule);
            Object jsonRoot = null;
            if (isJson(body)) jsonRoot = parseJson(body);
            List<Object> items = ReadRule.evalList(body, pageUrl, listRule, jsonRoot);
            SpiderLog.log("native reading toc src=" + src.name + " book=" + book.name + " listItems=" + items.size() + " listRule=" + listRule);
            List<ReadBook.ReadChapter> chapters = new ArrayList<ReadBook.ReadChapter>();
            java.util.List<String> chapterUrls = new ArrayList<String>();
            for (Object itemObj : items) {
                ReadBook.ReadChapter c = new ReadBook.ReadChapter();
                if (itemObj instanceof JSONObject) {
                    JSONObject item = (JSONObject) itemObj;
                    c.name = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterName"), item, null, "toc.chapterName");
                    c.url = resolveUrl(pageUrl, safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterUrl"), item, null, "toc.chapterUrl"));
                } else if (itemObj instanceof Element) {
                    Element el = (Element) itemObj;
                    c.name = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterName"), null, el, "toc.chapterName");
                    c.url = resolveUrl(pageUrl, safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterUrl"), null, el, "toc.chapterUrl"));
                }
                if (c.name.length() > 0 && c.url.length() > 0) {
                    chapters.add(c);
                    chapterUrls.add(c.url);
                }
            }
            pageChapters.put(pageUrl, chapters);
            if (chapters.isEmpty() && !items.isEmpty() && items.get(0) instanceof Element) {
                Element el = (Element) items.get(0);
                String n = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterName"), null, el, "toc.diag.chapterName");
                String u = safeEval(body, pageUrl, ReadSource.ruleString(src.ruleToc, "chapterUrl"), null, el, "toc.diag.chapterUrl");
                SpiderLog.log("native reading toc empty src=" + src.name + " book=" + book.name + " firstName=" + n + " firstUrl=" + u + " chapterNameRule=" + ReadSource.ruleString(src.ruleToc, "chapterName") + " chapterUrlRule=" + ReadSource.ruleString(src.ruleToc, "chapterUrl"));
            }
            java.util.List<String> nexts = nextTocUrls(src, body, pageUrl, chapterUrls, jsonRoot);
            if (nexts.isEmpty()) nexts = paginationFallback(body, pageUrl, chapterUrls);
            for (int i = 0; i < nexts.size(); i++) {
                String abs = resolveUrl(pageUrl, nexts.get(i));
                if (abs.length() > 0 && visited.add(abs)) {
                    queue.add(abs);
                    pageOrder.add(abs);
                }
            }
        } catch (Throwable t) {
            SpiderLog.log("native reading toc page fail src=" + src.name + " url=" + pageUrl + " err=" + t);
            pageChapters.put(pageUrl, new ArrayList<ReadBook.ReadChapter>());
        }
    }

    /** 目录下一页地址：JS 规则返回的可能是地址数组（result 是本页章节地址，src 是本页 HTML），
     *  普通规则返回单个地址；算不出就返回空列表，外面再用分页链接兜底。 */
    private static java.util.List<String> nextTocUrls(ReadSource src, String body, String pageUrl, java.util.List<String> chapterUrls, Object jsonRoot) {
        java.util.List<String> out = new ArrayList<String>();
        String nextRule = ReadSource.ruleString(src.ruleToc, "nextTocUrl");
        if (nextRule == null || nextRule.trim().length() == 0) return out;
        try {
            String t = nextRule.trim();
            if (t.startsWith("@js:")) {
                String[] arr = chapterUrls.toArray(new String[chapterUrls.size()]);
                out.addAll(ReadJs.evalToStringList(nextRule, arr, pageUrl, body));
            } else {
                String next = safeEval(body, pageUrl, nextRule, jsonRoot, null, "toc.nextTocUrl");
                if (next.length() > 0) {
                    for (String part : next.split("\n")) {
                        String p2 = part.trim();
                        if (p2.length() > 0) out.add(p2);
                    }
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("native reading toc next fail src=" + src.name + " err=" + e);
        }
        // JS 里 url 没取到时会返回 undefined/null 之类的假地址（比如 "undefined"），
        // 拼到目录地址后面就变成 .../undefined，直接 404；这种地址丢掉，
        // 外面再用页面里的分页链接兜底。
        java.util.List<String> clean = new ArrayList<String>();
        for (int i = 0; i < out.size(); i++) {
            String u = out.get(i);
            if (u == null) continue;
            u = u.trim();
            if (u.length() == 0 || "undefined".equals(u) || "null".equals(u)) continue;
            if (u.endsWith("/undefined") || u.endsWith("/null")) continue;
            clean.add(u);
        }
        if (clean.size() != out.size()) {
            SpiderLog.log("native reading toc next filtered src=" + src.name + " rule=" + (nextRule.length() > 200 ? nextRule.substring(0, 200) + "..." : nextRule) + " dropped=" + (out.size() - clean.size()));
        }
        return clean;
    }

    /** 目录分页兜底：书源规则没算出下一页时，跟页面里同目录的 index_2.html / xxx_2.html
     *  这类分页链接。只认同目录 + 分页形态的链接，章节链接不会误跟。 */
    private static java.util.List<String> paginationFallback(String body, String pageUrl, java.util.List<String> chapterUrls) {
        java.util.List<String> out = new ArrayList<String>();
        try {
            Document doc = Jsoup.parse(body == null ? "" : body, pageUrl == null ? "" : pageUrl);
            java.util.Set<String> chapterSet = new java.util.HashSet<String>(chapterUrls);
            String dir = pageUrl;
            int slash = dir.lastIndexOf('/');
            if (slash >= 0) dir = dir.substring(0, slash + 1);
            Elements links = doc.select("a[href]");
            for (int i = 0; i < links.size(); i++) {
                String href = links.get(i).attr("href");
                if (href == null || href.length() == 0) continue;
                String abs = resolveUrl(pageUrl, href);
                if (abs.length() == 0 || abs.equals(pageUrl) || chapterSet.contains(abs)) continue;
                if (!abs.startsWith(dir)) continue;
                String tail = abs.substring(dir.length());
                // 第 1 页的链接（index_1.html / xxx_1.html）就是当前页本身，跳过，不然同一批章节会重复加两遍
                if (tail.matches("(?i)(index|page)[_-]?1\\.html?") || tail.matches("(?i)[^/]*_1\\.html?")) continue;
                if (tail.matches("(?i)(index|page)[_-]?\\d+\\.html?") || tail.matches("(?i)[^/]*_\\d+\\.html?")) {
                    if (!out.contains(abs)) out.add(abs);
                }
            }
            if (!out.isEmpty()) SpiderLog.log("native reading toc pagination fallback pages=" + out.size());
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 正文：返回纯文本段落，<br>/<p> 换行保留；规则为空时取全文。支持 replaceRegex 和 nextContentUrl 下一页。 */
    public static String content(ReadSource src, ReadBook.ReadChapter chapter) throws Exception {
        String rule = ReadSource.ruleString(src.ruleContent, "content");
        checkSupported(rule);
        ReadJs.setContext(src, null, chapter);
        String replaceRegex = ReadSource.ruleString(src.ruleContent, "replaceRegex");
        String nextRule = ReadSource.ruleString(src.ruleContent, "nextContentUrl");
        String rr = replaceRegex == null ? "" : replaceRegex;
        SpiderLog.log("native reading content rule src=" + src.name + " chapter=" + chapter.name + " rule=" + rule + " nextContentUrl=" + (nextRule.length() > 200 ? nextRule.substring(0, 200) + "..." : nextRule) + " replaceRegex=" + (rr.length() > 200 ? rr.substring(0, 200) + "..." : rr));
        StringBuilder all = new StringBuilder();
        String nextUrl = chapter.url;
        for (int p = 0; p < 10 && nextUrl != null && nextUrl.length() > 0; p++) {
            String curUrl = nextUrl;
            String body;
            try {
                body = fetch(src, nextUrl, "", 1);
            } catch (Throwable t) {
                // 某一页抓失败（超时、500 等）：已拉到的页保留，只结束分页；
                // 第一页就失败才抛错，让阅读页显示失败而不是空白。
                SpiderLog.log("native reading content page fail src=" + src.name + " chapter=" + chapter.name + " url=" + curUrl + " err=" + t);
                if (all.length() > 0) break;
                if (t instanceof Exception) throw (Exception) t;
                throw new Exception(t);
            }
            String part;
            if (isJson(body)) {
                Object root = parseJson(body);
                String v = "";
                try {
                    v = ReadRule.evalString(body, nextUrl, rule, root, null);
                } catch (Throwable t) {
                    SpiderLog.log("native reading content eval fail src=" + src.name + " chapter=" + chapter.name + " err=" + t);
                }
                part = v.length() > 0 ? v : body;
                if (all.length() > 0) all.append("\n");
                all.append(part);
                String next = "";
                try {
                    next = nextRule.length() > 0 ? ReadRule.evalString(body, nextUrl, nextRule, root, null) : "";
                } catch (Throwable t) {
                    SpiderLog.log("native reading content next fail src=" + src.name + " err=" + t);
                }
                nextUrl = next.length() > 0 ? resolveUrl(nextUrl, next) : "";
                if (nextUrl.length() == 0) nextUrl = contentPaginationFallback(body, curUrl);
                SpiderLog.log("native reading content page src=" + src.name + " chapter=" + chapter.name + " rule=" + rule + " partLen=" + part.length() + " nextUrl=" + nextUrl);
                continue;
            }
            if (rule.length() == 0) {
                part = Jsoup.parse(body).text();
            } else {
                // CSS / XPath / Regex 统一走 ReadRule，取第一块 HTML 再转文本
                String html = "";
                try {
                    html = ReadRule.evalHtml(body, nextUrl, rule, null);
                } catch (Throwable t) {
                    SpiderLog.log("native reading content eval fail src=" + src.name + " chapter=" + chapter.name + " err=" + t);
                }
                if (html.length() == 0) {
                    // 链式规则在这一页没取到（比如 tag.div.3 这一页只有 3 个 div）：退回第一段
                    // 选择器取整块内容，总比整章失败强；再取不到就结束分页，保留已拉到的页。
                    try {
                        Document doc = Jsoup.parse(body, nextUrl);
                        String sel = ReadRule.translateCss(ReadRule.firstChainSegment(rule));
                        if (sel.length() > 0) {
                            Elements els = doc.select(sel);
                            if (!els.isEmpty()) html = els.first().html();
                        }
                    } catch (Throwable ignored) {
                    }
                    if (html.length() == 0) break;
                }
                html = html.replaceAll("(?i)<br[^>]*>", "\n");
                html = html.replaceAll("(?i)</p>\\s*<p[^>]*>", "\n\n");
                html = html.replaceAll("(?i)<p[^>]*>", "");
                html = html.replaceAll("(?i)</p>", "\n\n");
                part = Jsoup.parse(html).text();
                String whole = Jsoup.parse(html).wholeText();
                if (whole != null && whole.trim().length() > part.length()) part = whole.trim();
            }
            if (all.length() > 0) all.append("\n");
            all.append(part.trim());
            String next = "";
            try {
                next = nextRule.length() > 0 ? ReadRule.evalString(body, nextUrl, nextRule, null, null) : "";
            } catch (Throwable t) {
                SpiderLog.log("native reading content next fail src=" + src.name + " err=" + t);
            }
            nextUrl = next.length() > 0 ? resolveUrl(nextUrl, next) : "";
            if (nextUrl.length() == 0) nextUrl = contentPaginationFallback(body, curUrl);
            SpiderLog.log("native reading content page src=" + src.name + " chapter=" + chapter.name + " rule=" + rule + " partLen=" + part.length() + " nextUrl=" + nextUrl);
        }
        String result = ReadRule.applyReplace(all.toString().trim(), replaceRegex);
        SpiderLog.log("native reading content src=" + src.name + " chapter=" + chapter.name + " chars=" + result.length());
        return result;
    }
}
