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

    private static final String[] KNOWN_TAGS = {"a","div","span","p","h1","h2","h3","h4","h5","h6","ul","ol","li","table","tr","td","th","thead","tbody","tfoot","img","input","button","form","body","html","head","title","meta","link","script","style","section","article","header","footer","nav","main","aside","figure","figcaption","blockquote","pre","code","em","strong","b","i","u","small","br","hr","label","select","option","textarea","dl","dt","dd","video","audio","source","iframe","svg","path","caption","fieldset","legend","address","cite","abbr","sub","sup","mark","time","data","wbr","details","summary","dialog","menu","picture","map","area","object","embed","param","track","canvas","noscript","template","slot","hgroup","search"};
    private static final String[] KNOWN_ATTRS = {"text","html","href","src","allText","ownText","textNodes","onclick","class","id","title","alt","value","content","style","name","rel","target","width","height","data","datetime","poster","placeholder","action","method","type","charset","lang","dir","role"};

    private static boolean isKnownTag(String s) {
        for (int i = 0; i < KNOWN_TAGS.length; i++) if (KNOWN_TAGS[i].equals(s)) return true;
        return false;
    }

    private static boolean isAttrWord(String s) {
        if (s == null) return false;
        String t = s.trim();
        for (int i = 0; i < KNOWN_ATTRS.length; i++) if (KNOWN_ATTRS[i].equals(t)) return true;
        return t.startsWith("data-") || t.startsWith("aria-");
    }

    /** 按 @ 切链：括号 [] () 和引号里的 @ 不切（JS 段里的括号、正则里的 @ 不会误切）。 */
    private static List<String> splitChain(String r) {
        List<String> out = new ArrayList<String>();
        int depthSquare = 0, depthParen = 0;
        boolean inSingle = false, inDouble = false;
        int start = 0;
        for (int i = 0; i < r.length(); i++) {
            char c = r.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (!inSingle && !inDouble) {
                if (c == '[') depthSquare++;
                else if (c == ']') depthSquare--;
                else if (c == '(') depthParen++;
                else if (c == ')') depthParen--;
                else if (c == '@' && depthSquare == 0 && depthParen == 0) {
                    out.add(r.substring(start, i));
                    start = i + 1;
                }
            }
        }
        out.add(r.substring(start));
        return out;
    }

    /** 链里一段选择器转 Jsoup 选择器：class.xxx->.xxx、id.xxx->#xxx、tag.xxx->xxx，
     * 裸词（不是已知标签、不是属性名）当 class 名，比如 hidden-xs -> .hidden-xs。 */
    private static String chainSelector(String seg) {
        String t = seg.trim();
        if (t.length() == 0) return t;
        if (t.contains(".") || t.contains("#") || t.contains("[") || t.contains(" ") || t.contains(">") || t.contains("+") || t.contains("~") || t.contains(",") || t.contains(":")) {
            return translateCss(t);
        }
        if (t.startsWith("class.") || t.startsWith("id.") || t.startsWith("tag.")) return translateCss(t);
        if (isKnownTag(t)) return t;
        return "." + t;
    }

    /** 带序号的选择器：a.0 取第 1 个 a、a.1 取第 2 个 a、div.list.2 取第 3 个 div.list。
     * Legado 的写法，Jsoup 的 a.0 会被当成 class 名叫 0 的 a，永远选不到。 */
    private static int indexOf(String seg) {
        int dot = seg.lastIndexOf('.');
        if (dot <= 0 || dot == seg.length() - 1) return -1;
        String tail = seg.substring(dot + 1);
        for (int i = 0; i < tail.length(); i++) {
            if (tail.charAt(i) < '0' || tail.charAt(i) > '9') return -1;
        }
        try { return Integer.parseInt(tail); } catch (Throwable ignored) { return -1; }
    }

    /** 在某个元素（或整页）里按一段链选择器取值：带 .N 时只取第 N 个。 */
    private static Elements selectScope(Element scopeEl, Document doc, String seg) {
        int idx = indexOf(seg.trim());
        String base = idx >= 0 ? seg.trim().substring(0, seg.trim().lastIndexOf('.')) : seg;
        String sel = chainSelector(base);
        if (sel.length() == 0) return new Elements();
        Elements all = scopeEl != null ? scopeEl.select(sel) : doc.select(sel);
        if (idx < 0) return all;
        Elements one = new Elements();
        if (idx < all.size()) one.add(all.get(idx));
        return one;
    }

    /** 链式 CSS 取值：h3@a（h3 里找 a 取文本）、class.bookbox@class.p10、@onclick@js:...、
     * hidden-xs@img@src 这类写法。以前只剥最后一层 @，h3@a@text、@onclick@js:... 直接
     * 扔给 Jsoup 报 SelectorParseException，整源搜不到。 */
    private static String evalChainString(String body, String baseUrl, String rule, Element htmlEl) throws Exception {
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        List<String> segs = splitChain(stripPrefix(rule));
        Element cur = null;
        String curText = null;
        int i = 0;
        if (segs.size() > 0 && segs.get(0).trim().length() == 0) {
            cur = htmlEl != null ? htmlEl : doc.body();
            i = 1;
        } else if (segs.size() > 0 && isAttrWord(segs.get(0).trim()) && !"title".equals(segs.get(0).trim())) {
            // 整条规则就是 text / href / src：取当前元素自己的文本或属性，
            // title 除外：它既是属性名也是 <title> 标签，仍按选择器走。
            // 不是去选 class 名叫 text 的元素（Jsoup 选不到，整批章节会变空）。
            cur = htmlEl != null ? htmlEl : doc.body();
            String a0 = segs.get(0).trim();
            if ("text".equals(a0)) curText = cur.text();
            else if ("html".equals(a0)) curText = cur.html();
            else if ("allText".equals(a0)) curText = cur.wholeText();
            else if ("ownText".equals(a0)) curText = cur.ownText();
            else if ("textNodes".equals(a0)) curText = textNodesOf(cur);
            else if ("href".equals(a0) || "src".equals(a0)) curText = cur.absUrl(a0);
            else curText = cur.attr(a0);
            i = 1;
        } else if (segs.size() > 0) {
            Elements els = selectScope(htmlEl, doc, segs.get(0));
            if (els.isEmpty()) return "";
            cur = els.first();
            curText = cur.text();
            i = 1;
        }
        for (; i < segs.size(); i++) {
            String seg = segs.get(i).trim();
            if (seg.length() == 0) continue;
            if (seg.startsWith("js:")) {
                String result = curText != null ? curText : (cur == null ? "" : cur.outerHtml());
                curText = ReadJs.evalToString("@js:" + seg.substring(3), result, baseUrl, body);
                cur = null;
                continue;
            }
            boolean isLast = (i == segs.size() - 1);
            boolean attrStep = isAttrWord(seg) && (isLast || (i + 1 < segs.size() && segs.get(i + 1).trim().startsWith("js:")));
            if (attrStep) {
                if (cur == null) return curText == null ? "" : curText;
                if ("text".equals(seg)) curText = cur.text();
                else if ("html".equals(seg)) curText = cur.html();
                else if ("allText".equals(seg)) curText = cur.wholeText();
                else if ("ownText".equals(seg)) curText = cur.ownText();
                else if ("textNodes".equals(seg)) curText = textNodesOf(cur);
                else if ("href".equals(seg) || "src".equals(seg)) curText = cur.absUrl(seg);
                else curText = cur.attr(seg);
                continue;
            }
            if (cur == null) return curText == null ? "" : curText;
            Elements els = selectScope(cur, null, seg);
            if (els.isEmpty()) return "";
            cur = els.first();
            curText = cur.text();
        }
        return curText == null ? "" : curText;
    }

    /** 链式 CSS 取列表：每段都是选择器时一路选下去，尾部是属性名/@js: 时忽略，只返回元素。 */
    private static List<Object> evalChainList(String body, String baseUrl, String rule) {
        List<Object> out = new ArrayList<Object>();
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        List<String> segs = splitChain(stripPrefix(rule));
        Elements els = null;
        for (int i = 0; i < segs.size(); i++) {
            String seg = segs.get(i).trim();
            if (seg.length() == 0) continue;
            if (seg.startsWith("js:")) break;
            if (isAttrWord(seg)) break;
            if (els == null) {
                els = selectScope(null, doc, seg);
            } else {
                Elements next = new Elements();
                for (int j = 0; j < els.size(); j++) next.addAll(selectScope(els.get(j), null, seg));
                els = next;
            }
            if (els.isEmpty()) return out;
        }
        if (els != null) out.addAll(els);
        return out;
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
    /** 按顶层 ## 切分规则：前面是取值规则，后面每段都是要删掉的正则（Legado 的 replace 写法）。
     *  括号/引号/大括号/{{...}} 里的 ## 不切，避免正则里的括号被误拆。 */
    private static List<String> splitHash(String rule) {
        List<String> out = new ArrayList<String>();
        if (rule == null) { out.add(""); return out; }
        int start = 0, depthP = 0, depthB = 0, depthC = 0, depthCurl = 0;
        boolean inS = false, inD = false;
        for (int i = 0; i + 1 < rule.length(); i++) {
            char c = rule.charAt(i);
            if (c == '\\') { i++; continue; }
            if (inS) { if (c == '\'') inS = false; continue; }
            if (inD) { if (c == '"') inD = false; continue; }
            if (c == '\'') { inS = true; continue; }
            if (c == '"') { inD = true; continue; }
            if (c == '(') depthP++;
            else if (c == ')') depthP--;
            else if (c == '[') depthB++;
            else if (c == ']') depthB--;
            else if (c == '{') depthCurl++;
            else if (c == '}') depthCurl--;
            else if (c == '#' && rule.charAt(i + 1) == '#'
                    && depthP == 0 && depthB == 0 && depthCurl == 0 && depthC == 0) {
                out.add(rule.substring(start, i));
                i++;
                start = i + 1;
            }
        }
        out.add(rule.substring(start));
        return out;
    }

    /** ## 后面的部分按 Legado 成对出现：正则##替换文本；落单的一段就是只删不换。
     *  替换文本里的 $1/$2 是正则分组引用，不能转义掉（永远的神小说的章节地址规则
     *  a@href##.*?(\d+).*?(\d+).*##/go/$1/$2.html 就是靠它拼地址的）。
     *  以前是把每段都当成要删的正则，带替换文本的规则会把结果整个删空。 */
    private static String applyHashReplace(String v, List<String> hashParts) {
        if (v == null) return "";
        String out = v;
        for (int i = 1; i < hashParts.size(); i += 2) {
            String re = hashParts.get(i);
            if (re == null || re.length() == 0) continue;
            String rep = (i + 1 < hashParts.size()) ? hashParts.get(i + 1) : "";
            if (rep == null) rep = "";
            try { out = out.replaceAll(re, rep); } catch (Throwable ignored) {}
        }
        return out;
    }

    public static String evalString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        String withVars = processPutGet(rule);
        String expanded = expandInner(withVars, body, baseUrl, jsonRoot, htmlEl);
        // 整条就是 @js:：直接跑 JS，result 是当前文本/节点
        String trimmed = expanded.trim();
        if (trimmed.startsWith("@js:")) {
            Object cur = htmlEl != null ? htmlEl.outerHtml() : (jsonRoot != null ? jsonRoot : body);
            return ReadJs.evalToString(trimmed, cur, baseUrl, body);
        }
        String[] found = new String[1];
        List<String> parts = splitRule(expanded, new String[]{"&&", "||"}, found);
        if (parts.size() == 1) return applyHashReplace(evalSingleString(body, baseUrl, splitHash(parts.get(0)).get(0), jsonRoot, htmlEl), splitHash(parts.get(0)));
        List<String> got = new ArrayList<String>();
        for (int i = 0; i < parts.size(); i++) {
            List<String> hp = splitHash(parts.get(i));
            String v = applyHashReplace(evalSingleString(body, baseUrl, hp.get(0), jsonRoot, htmlEl), hp);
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
        // CSS：走 @ 链式解析（h3@a、@onclick@js:、hidden-xs@img@src），
        // 旧的只剥最后一层 @ 会把 h3@a 整个扔给 Jsoup 报错。
        if (MODE_CSS.equals(mode)) return evalChainString(body, baseUrl, rule, htmlEl);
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
        // CSS：走 @ 链式解析；规则尾部是 @html 或没写属性时返回 inner HTML。
        List<String> hp = splitHash(rule);
        if (hp.size() > 1) rule = hp.get(0);
        String v = evalChainString(body, baseUrl, rule, null);
        v = applyHashReplace(v, hp);
        if (v.length() > 0 && !rule.contains("@html") && !rule.contains("@text") && !rule.contains("@js:")) {
            // 链式返回的是文本；正文默认要 HTML 时重新按链取元素
            List<Object> els = evalChainList(body, baseUrl, rule);
            if (!els.isEmpty() && els.get(0) instanceof Element) return ((Element) els.get(0)).html();
        }
        return v;
    }

    private static String attrOf(Element el, String attr, String baseUrl) {
        if ("href".equals(attr) || "src".equals(attr)) return el.absUrl(attr);
        if ("html".equals(attr)) return el.html();
        if ("text".equals(attr)) return el.text();
        if ("allText".equals(attr)) return el.wholeText();
        if ("textNodes".equals(attr)) return textNodesOf(el);
        return el.attr(attr);
    }

    /** Legado 的 textNodes：取元素直接子文本节点的文本（不含子元素里的字），
     *  没有直接文本时退回整段文本。梧桐中文的章节名规则就是 textNodes。 */
    private static String textNodesOf(Element el) {
        if (el == null) return "";
        String own = el.ownText();
        if (own != null && own.trim().length() > 0) return own;
        return el.text();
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
            String json = ReadJs.evalJsonString(trimmed, body, baseUrl, body);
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
                out.addAll(ReadJs.evalToStringList(trimmed, body, baseUrl, body));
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
        // CSS：走 @ 链式解析（h3@a、class.bookbox@class.p10），每段都是选择器时一路选下去。
        out.addAll(evalChainList(body, baseUrl, rule));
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
            // 空正则会匹配每个字符间隙：本来是删东西的规则，一旦带上替换文本，
            // 正文会被撑大几百倍（8K 的章节页能算出 40 万字），直接跳过这行。
            if (kv[0].length() == 0) continue;
            String rep = kv.length > 1 ? kv[1] : "";
            try {
                String before = out;
                out = out.replaceAll(kv[0], Matcher.quoteReplacement(rep));
                // 单行替换后正文暴涨（超过原来的 3 倍 + 1 万字）说明规则写错了，
                // 撤销这行，别让一章正文变成几十万字的乱码。
                if (out.length() > before.length() * 3 + 10000) {
                    com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading replace skip growth rule=" + kv[0] + " before=" + before.length() + " after=" + out.length());
                    out = before;
                }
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

    /** 链式规则的第一段选择器（class.readcontent@tag.div.3@html -> class.readcontent），
     *  正文兜底时用它取整块内容。注意和 firstSegment 的区别：firstSegment 只去 ## 尾巴，
     *  是给 field() 用的，不能改——改了会把 h3@a@href 这类字段规则截断。 */
    public static String firstChainSegment(String rule) {
        if (rule == null) return "";
        List<String> segs = splitChain(stripPrefix(firstSegment(rule)));
        if (segs.isEmpty()) return "";
        return segs.get(0).trim();
    }
}
