package com.github.warren_bank.webmonkey.reading;

import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.ReadContext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.seimicrawler.xpath.JXDocument;
import org.seimicrawler.xpath.JXNode;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReadRule：Legado 规则语法的纯 Java 移植（第一阶段，非 JS）。
 *
 * 对应 refgd/legado 的 AnalyzeRule / AnalyzeByJSoup / AnalyzeByJSonPath /
 * AnalyzeByXPath / AnalyzeByRegex / RuleAnalyzer，只取不依赖协程、Room、
 * Glide、AppConfig 的那部分，JS 相关（@js:、java.、login）由 ReadJs
 * 用 Rhino 接，webJs/webView 仍不支持（要 WebView 跑页面）。
 *
 * 支持的写法：
 *  - 前缀：@json:、@css:、@xpath:、@regex:（不写前缀时按内容自动判断：
 *    $. 开头走 JSON，// 或 / 开头走 XPath，其余走 CSS）
 *  - 组合：A&&B（都取，并起来）、A||B（取第一个非空的）、A%%B（按下标配对取）
 *  - 内嵌：{{规则}} / {$.规则}，先算内嵌规则再拼进外层规则
 *  - 后缀：@text / @href / @src / @html / @attr名，CSS/XPath 通用
 *  - 替换：replaceRegex，格式是每行 "正则##替换"，在正文/字段取完后应用
 *  - JSON：Jayway JsonPath 全语法（$.a[?(@.x>1)]、$.a..b、$..* 等都行，
 *    不再是轻量版那个只能走 a.b 的简易实现）
 *  - XPath：JsoupXpath 全语法
 *  - Regex：@regex: 或纯正则（带 (?<name>) 命名组时取该组，否则取第 1 组）
 */
public class ReadRule {
    public static final String MODE_JSON = "json";
    public static final String MODE_CSS = "css";
    public static final String MODE_XPATH = "xpath";
    public static final String MODE_REGEX = "regex";

    public static void checkSupported(String rule) throws Exception {
        if (rule == null) return;
        String r = rule.trim();
        // webJs / webView 要 WebView 跑页面 JS，本模块没有 WebView 登录流程，不支持。
        // @js:、java.、source.get 等是第二阶段已接的 Rhino 规则，不再拦截。
        if (r.contains("webJs") || r.contains("webView(") || r.contains("webViewGet")) {
            throw new UnsupportedOperationException("该书源规则用了 webJs/webView（要 WebView 跑页面），当前版暂不支持");
        }
    }

    /** Legado 的 CSS 简写转 Jsoup 选择器：class.xxx -> .xxx、id.xxx -> #xxx、tag.xxx -> xxx。
     * 不转的话 Jsoup 会把 class.bookbox 当成标签名，报 SelectorParseException，整源搜不到。
     * 只转出现在选择器开头或空格 / > / + / ~ / , 之后的，属性值里的 class. 不动。 */
    public static String translateCss(String r) {
        if (r == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(^|[\\s>,+~,])(class|id|tag)\\.([A-Za-z_][A-Za-z0-9_-]*)").matcher(r);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String kind = m.group(2);
            String name = m.group(3);
            String rep = "class".equals(kind) ? "." + name : ("id".equals(kind) ? "#" + name : name);
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(1) + rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** CSS 规则尾部的 @attr：纯属性名直接认；带点的（比如 @class.p10）取点前一段当属性名，
     * 剩下的丢掉，总比把整段扔给 Jsoup 报 SelectorParseException 强。 */
    private static String[] splitCssAttr(String r) {
        int at = r.lastIndexOf('@');
        if (at <= 0) return new String[]{r, "text"};
        String tail = r.substring(at + 1).trim();
        if (tail.matches("[A-Za-z][A-Za-z0-9_-]*")) {
            return new String[]{r.substring(0, at).trim(), tail};
        }
        if (tail.matches("[A-Za-z][A-Za-z0-9_-]*(\\.[A-Za-z0-9_-]+)+")) {
            return new String[]{r.substring(0, at).trim(), tail.substring(0, tail.indexOf('.'))};
        }
        return new String[]{r, "text"};
    }

    /** @put:{...} 存变量、@get:{key} 取变量。对应 AnalyzeRule 的 putPattern / evalPattern。 */
    public static String processPutGet(String rule) {
        if (rule == null) return "";
        String out = rule;
        // @put:{"k":"v"}：存进书源变量，从规则里删掉（用平衡括号找，避免内层花括号切错）
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < out.length()) {
            int putIdx = out.toLowerCase().indexOf("@put:{", i);
            if (putIdx < 0) {
                sb.append(out.substring(i));
                break;
            }
            sb.append(out.substring(i, putIdx));
            int braceStart = putIdx + 5;
            int depth = 0;
            int j = braceStart;
            for (; j < out.length(); j++) {
                char c = out.charAt(j);
                if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) break;
                }
            }
            if (j >= out.length()) break;
            String json = out.substring(braceStart, j + 1);
            try {
                org.json.JSONObject o = new org.json.JSONObject(json);
                java.util.Iterator<String> keys = o.keys();
                ReadJs.JsContext ctx = ReadJs.context();
                String srcKey = ctx == null || ctx.src == null ? "" : ctx.src.url;
                while (keys.hasNext()) {
                    String k = keys.next();
                    ReadJs.putSourceVar(srcKey, k, o.optString(k, ""));
                }
            } catch (Throwable ignored) {
            }
            i = j + 1;
        }
        out = sb.toString();
        // @get:{key}：换成存的值
        java.util.regex.Matcher gm = java.util.regex.Pattern.compile("@get:\\{([^}]+?)\\}", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(out);
        StringBuffer gb = new StringBuffer();
        while (gm.find()) {
            String key = gm.group(1).trim().replace("\"", "").replace("'", "");
            ReadJs.JsContext ctx = ReadJs.context();
            String srcKey = ctx == null || ctx.src == null ? "" : ctx.src.url;
            String v = ReadJs.getSourceVar(srcKey, key);
            gm.appendReplacement(gb, java.util.regex.Matcher.quoteReplacement(v));
        }
        gm.appendTail(gb);
        return gb.toString();
    }

    /** 按 && / || / %% 切规则，括号 {} [] () 和引号里的分隔符不切。 */
    public static List<String> splitRule(String rule, String[] ops, String[] foundOp) {
        List<String> out = new ArrayList<String>();
        if (rule == null) return out;
        int depthCurly = 0, depthSquare = 0, depthParen = 0;
        boolean inSingle = false, inDouble = false;
        int start = 0;
        for (int i = 0; i < rule.length(); i++) {
            char c = rule.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            if (inSingle || inDouble) continue;
            if (c == '{') depthCurly++;
            else if (c == '}') depthCurly--;
            else if (c == '[') depthSquare++;
            else if (c == ']') depthSquare--;
            else if (c == '(') depthParen++;
            else if (c == ')') depthParen--;
            if (depthCurly != 0 || depthSquare != 0 || depthParen != 0) continue;
            for (int k = 0; k < ops.length; k++) {
                String op = ops[k];
                if (rule.startsWith(op, i)) {
                    out.add(rule.substring(start, i).trim());
                    if (foundOp != null && foundOp.length > 0) foundOp[0] = op;
                    i += op.length() - 1;
                    start = i + 1;
                    break;
                }
            }
        }
        out.add(rule.substring(start).trim());
        List<String> cleaned = new ArrayList<String>();
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i).length() > 0) cleaned.add(out.get(i));
        }
        return cleaned;
    }

    /** 把 {{内嵌规则}} / {$.内嵌} 先算出来，拼回外层规则。 */
    public static String expandInner(String rule, String body, String baseUrl, Object jsonRoot, Element htmlEl) throws Exception {
        if (rule == null || !rule.contains("{{")) return rule;
        String out = rule;
        Matcher m = Pattern.compile("\\{\\{(.*?)\\}\\}").matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inner = m.group(1);
            String v = evalString(body, baseUrl, inner, jsonRoot, htmlEl);
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? "" : v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String modeOf(String rule, String body) {
        String r = rule.trim();
        if (r.startsWith("@json:")) return MODE_JSON;
        if (r.startsWith("@css:")) return MODE_CSS;
        if (r.startsWith("@xpath:")) return MODE_XPATH;
        if (r.startsWith("@regex:")) return MODE_REGEX;
        if (r.startsWith("$.") || r.startsWith("$[")) return MODE_JSON;
        if (r.startsWith("//") || r.startsWith("/")) return MODE_XPATH;
        if (ReadEngine.isJson(body)) return MODE_JSON;
        return MODE_CSS;
    }

    private static String stripPrefix(String rule) {
        String r = rule.trim();
        for (String p : new String[]{"@json:", "@css:", "@xpath:", "@regex:"}) {
            if (r.startsWith(p)) return r.substring(p.length()).trim();
        }
        return r;
    }

    /** 单条规则取字符串，支持 && / || 组合。 */
    public static String evalString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        String withVars = processPutGet(rule);
        String expanded = expandInner(withVars, body, baseUrl, jsonRoot, htmlEl);
        // 整条就是 @js:：直接跑 JS，result 是当前文本/节点
        String trimmed = expanded.trim();
        if (trimmed.startsWith("@js:")) {
            Object cur = htmlEl != null ? htmlEl.outerHtml() : (jsonRoot != null ? jsonRoot : body);
            return ReadJs.evalToString(trimmed, cur, baseUrl);
        }
        String[] found = new String[1];
        List<String> parts = splitRule(expanded, new String[]{"&&", "||"}, found);
        if (parts.size() == 1) return evalSingleString(body, baseUrl, parts.get(0), jsonRoot, htmlEl);
        List<String> got = new ArrayList<String>();
        for (int i = 0; i < parts.size(); i++) {
            String v = evalSingleString(body, baseUrl, parts.get(i), jsonRoot, htmlEl);
            if (v != null && v.length() > 0) {
                got.add(v);
                if ("||".equals(found[0])) break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < got.size(); i++) {
            if (i > 0) sb.append("\n");
            sb.append(got.get(i));
        }
        return sb.toString();
    }

    private static String evalSingleString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        String r = stripPrefix(rule);
        String mode = modeOf(rule, body);
        // 后缀 @attr：只认行尾的纯属性名，避免 XPath 里 [@class='x'] 被误认；
        // 带点的 @class.p10 取点前一段当属性名。CSS 简写 class./id./tag. 先转成 Jsoup 选择器。
        String attr = "text";
        if (MODE_CSS.equals(mode)) {
            String[] sa = splitCssAttr(r);
            r = sa[0];
            attr = sa[1];
            r = translateCss(r);
        } else if (MODE_XPATH.equals(mode)) {
            int at = r.lastIndexOf('@');
            if (at > 0) {
                String tail = r.substring(at + 1).trim();
                if (tail.matches("[A-Za-z][A-Za-z0-9_-]*")) {
                    attr = tail;
                    r = r.substring(0, at).trim();
                }
            }
        }
        if (MODE_JSON.equals(mode)) {
            Object v = evalJson(body, r, jsonRoot);
            if (v == null) return "";
            if (v instanceof List) {
                List<?> list = (List<?>) v;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append("\n");
                    sb.append(String.valueOf(list.get(i)));
                }
                return sb.toString();
            }
            return String.valueOf(v);
        }
        if (MODE_REGEX.equals(mode)) {
            return evalRegex(body, r);
        }
        if (MODE_XPATH.equals(mode)) {
            List<String> list = evalXpathStrings(body, baseUrl, r, htmlEl);
            if (list.isEmpty()) return "";
            if ("text".equals(attr)) return list.get(0);
            return list.get(0);
        }
        // CSS
        if (htmlEl != null) {
            Elements els = htmlEl.select(r);
            if (els.isEmpty()) return "";
            return attrOf(els.first(), attr, baseUrl);
        }
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        Elements els = doc.select(r);
        if (els.isEmpty()) return "";
        return attrOf(els.first(), attr, baseUrl);
    }

    /** 取规则匹配到的第一块 HTML（正文用），CSS / XPath / JSON 都行。 */
    public static String evalHtml(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        if (rule.trim().startsWith("@js:")) return evalString(body, baseUrl, rule, jsonRoot, null);
        String r = stripPrefix(rule);
        String mode = modeOf(rule, body);
        if (MODE_JSON.equals(mode)) return evalString(body, baseUrl, rule, jsonRoot, null);
        if (MODE_XPATH.equals(mode)) {
            List<Element> els = evalXpathElements(body, baseUrl, r, null);
            if (els.isEmpty()) return "";
            return els.get(0).html();
        }
        // CSS：先去掉可能带的 @attr 后缀（带点的 @class.p10 也去掉）
        r = splitCssAttr(r)[0];
        r = translateCss(r);
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        Elements els = doc.select(r);
        if (els.isEmpty()) return "";
        return els.first().html();
    }

    private static String attrOf(Element el, String attr, String baseUrl) {
        if ("href".equals(attr) || "src".equals(attr)) return el.absUrl(attr);
        if ("html".equals(attr)) return el.html();
        if ("text".equals(attr)) return el.text();
        if ("allText".equals(attr)) return el.wholeText();
        return el.attr(attr);
    }

    /** JSON 取值：优先用 Jayway JsonPath，失败回退到轻量版的简单实现。 */
    public static Object evalJson(String body, String rule, Object jsonRoot) {
        String r = rule.trim();
        if (r.length() == 0) return jsonRoot;
        try {
            ReadContext ctx;
            if (jsonRoot instanceof ReadContext) {
                ctx = (ReadContext) jsonRoot;
            } else if (body != null && ReadEngine.isJson(body)) {
                ctx = JsonPath.parse(body);
            } else if (jsonRoot != null) {
                ctx = JsonPath.parse(jsonRoot);
            } else {
                return null;
            }
            return ctx.read(r);
        } catch (Throwable t) {
            // 回退：简单 $.a.b
            try {
                Object root = jsonRoot;
                if (root == null && body != null) root = ReadEngine.parseJson(body);
                return ReadEngine.jsonPath(root, r);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    public static List<String> evalXpathStrings(String body, String baseUrl, String xpath, Element htmlEl) {
        List<String> out = new ArrayList<String>();
        try {
            JXDocument doc;
            if (htmlEl != null) {
                doc = JXDocument.create(new Elements(htmlEl));
            } else {
                doc = JXDocument.create(body == null ? "" : body);
            }
            List<JXNode> nodes = doc.selN(xpath);
            if (nodes != null) {
                for (int i = 0; i < nodes.size(); i++) out.add(nodes.get(i).asString());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static List<Element> evalXpathElements(String body, String baseUrl, String xpath, Element htmlEl) {
        List<Element> out = new ArrayList<Element>();
        try {
            JXDocument doc;
            if (htmlEl != null) {
                doc = JXDocument.create(new Elements(htmlEl));
            } else {
                doc = JXDocument.create(body == null ? "" : body);
            }
            List<JXNode> nodes = doc.selN(xpath);
            if (nodes != null) {
                for (int i = 0; i < nodes.size(); i++) {
                    JXNode n = nodes.get(i);
                    if (n.isElement()) out.add(n.asElement());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static String evalRegex(String body, String rule) {
        if (body == null || rule == null) return "";
        try {
            Matcher m = Pattern.compile(rule, Pattern.DOTALL).matcher(body);
            if (!m.find()) return "";
            try {
                String g = m.group("result");
                if (g != null) return g;
            } catch (Throwable ignored) {
            }
            return m.groupCount() >= 1 ? m.group(1) : m.group(0);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 列表规则取元素/对象列表，支持 && / || / %% 组合。 */
    public static List<Object> evalList(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        checkSupported(rule);
        List<Object> out = new ArrayList<Object>();
        if (rule == null || rule.trim().length() == 0) return out;
        String withVars = processPutGet(rule);
        // 整条就是 @js:：跑 JS，返回值是数组就按数组拆，是 JSON 字符串就解析
        String trimmed = withVars.trim();
        if (trimmed.startsWith("@js:")) {
            String json = ReadJs.evalJsonString(trimmed, body, baseUrl);
            if (json != null && json.length() > 0) {
                try {
                    if (json.trim().startsWith("[")) {
                        org.json.JSONArray a = new org.json.JSONArray(json);
                        for (int i = 0; i < a.length(); i++) out.add(a.opt(i));
                        return out;
                    }
                    if (json.trim().startsWith("{")) {
                        out.add(new org.json.JSONObject(json));
                        return out;
                    }
                } catch (Throwable ignored) {
                }
                out.addAll(ReadJs.evalToStringList(trimmed, body, baseUrl));
                return out;
            }
            return out;
        }
        String expanded = expandInner(withVars, body, baseUrl, jsonRoot, null);
        String[] found = new String[1];
        List<String> parts = splitRule(expanded, new String[]{"&&", "||", "%%"}, found);
        if (parts.size() == 1) return evalSingleList(body, baseUrl, parts.get(0), jsonRoot);
        List<List<Object>> groups = new ArrayList<List<Object>>();
        for (int i = 0; i < parts.size(); i++) {
            List<Object> g = evalSingleList(body, baseUrl, parts.get(i), jsonRoot);
            if (!g.isEmpty()) {
                groups.add(g);
                if ("||".equals(found[0])) break;
            }
        }
        if ("%%".equals(found[0])) {
            int max = 0;
            for (int i = 0; i < groups.size(); i++) max = Math.max(max, groups.get(i).size());
            for (int i = 0; i < max; i++) {
                for (int j = 0; j < groups.size(); j++) {
                    if (i < groups.get(j).size()) out.add(groups.get(j).get(i));
                }
            }
        } else {
            for (int i = 0; i < groups.size(); i++) out.addAll(groups.get(i));
        }
        return out;
    }

    private static List<Object> evalSingleList(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        List<Object> out = new ArrayList<Object>();
        String r = stripPrefix(rule);
        String mode = modeOf(rule, body);
        if (MODE_JSON.equals(mode)) {
            Object v = evalJson(body, r, jsonRoot);
            if (v instanceof List) {
                out.addAll((List<?>) v);
            } else if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                for (int i = 0; i < a.length(); i++) out.add(a.opt(i));
            } else if (v instanceof JSONObject) {
                out.add(v);
            } else if (v != null) {
                out.add(v);
            }
            return out;
        }
        if (MODE_XPATH.equals(mode)) {
            out.addAll(evalXpathElements(body, baseUrl, r, null));
            return out;
        }
        if (MODE_REGEX.equals(mode)) {
            try {
                Matcher m = Pattern.compile(r, Pattern.DOTALL).matcher(body == null ? "" : body);
                while (m.find()) out.add(m.groupCount() >= 1 ? m.group(1) : m.group(0));
            } catch (Throwable ignored) {
            }
            return out;
        }
        // CSS：列表规则尾部带 @attr（比如 class.bookbox@class.p10）时先去掉再选，
        // 简写 class./id./tag. 转成 Jsoup 选择器。
        r = splitCssAttr(r)[0];
        r = translateCss(r);
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        out.addAll(doc.select(r));
        return out;
    }

    /** 替换规则：每行 "正则##替换"，按顺序应用。 */
    public static String applyReplace(String text, String replaceRegex) {
        if (text == null || replaceRegex == null || replaceRegex.trim().length() == 0) return text;
        String out = text;
        for (String line : replaceRegex.split("\n")) {
            String l = line.trim();
            if (l.length() == 0) continue;
            String[] kv = l.split("##", 2);
            if (kv.length < 1) continue;
            String rep = kv.length > 1 ? kv[1] : "";
            try {
                out = out.replaceAll(kv[0], Matcher.quoteReplacement(rep));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 字段规则里常见的 "规则1##规则2"：第一段是取值，第二段是后处理（这里只取第一段）。 */
    public static String firstSegment(String rule) {
        if (rule == null) return "";
        int idx = rule.indexOf("##");
        return idx >= 0 ? rule.substring(0, idx).trim() : rule.trim();
    }
}
