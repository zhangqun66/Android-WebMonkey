package com.github.warren_bank.webmonkey.reading;

import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.ReadContext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Collector;
import org.jsoup.select.Elements;
import org.jsoup.select.Evaluator;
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
 *    $. 开头走 JSON，// 或 / 开头走 XPath，其余走 CSS；前缀大小写不敏感，
 *    @JSON:/@Css:/@XPATH: 都认，见 GAPS.md §2 A1）
 *  - 组合：A&&B（都取，并起来）、A||B（取第一个非空的）、A%%B（按下标配对取，
 *    以第一组长度为准，见 §2 A3）
 *  - 内嵌：{{规则}} / {$.规则}，先算内嵌规则再拼进外层规则；{{...}} 里不是
 *    规则时走 JS 求值（{{result.length}} 这类，见 §2 B4）
 *  - 后缀：@text / @href / @src / @html / @attr名，CSS/XPath 通用
 *    （@CSS: 模式只剥最后一个 @ 作属性，见 §2 A5）
 *  - 替换：规则里的 ##正则##替换（段数 > 3 即 ### 时只取首匹配子串并在其内
 *    替换，见 §2 A9）；替换每段求值后立即应用，规则体为空时对上一步结果
 *    替换（见 §2 A10）；列表规则也一样（见 §2 A11）
 *  - <js>...</js> / @js: 段：一条规则切成多段，段间传 result（见 §2 B1）
 *  - JSON：Jayway JsonPath 全语法（$.a[?(@.x>1)]、$.a..b、$..* 等都行，
 *    不再是轻量版那个只能走 a.b 的简易实现）
 *  - XPath：JsoupXpath 全语法（@attr 后缀原样交给 JsoupXpath，不再剥离
 *    后冒充文本，见 §2 A24；片段自动补 <tr>/<table>，见 §2 A23）
 *  - Regex：@regex: 或纯正则（不强制 DOTALL，规则自带 (?s) 才跨行，见 §2 A22）
 *  - 取值入口（evalString/evalList/evalHtml）统一吞异常返回 ""/空列表，
 *    只记日志（见 §2 A25）；getString 返回前做 HTML 实体反转义，正文
 *    evalHtml 路径除外（见 §2 A14/A19）
 *
 * fix48 第二阶段第一批（只改本文件）：A1/A4/A19/A7/A9/A10/A11/A2/A3/A5/A8/
 * A14/A6/A16/A17/A18/A22/A23/A24/A25/A12（方法见 applyContentReplace，
 * 供引擎批次接线）/B9/B5/B6/B2。
 */
public class ReadRule {
    public static final String MODE_JSON = "json";
    public static final String MODE_CSS = "css";
    public static final String MODE_XPATH = "xpath";
    public static final String MODE_REGEX = "regex";

    /** Legado AppPattern.JS_PATTERN：<js>...</js> 或 @js:...（大小写不敏感）。 */
    private static final Pattern JS_SEGMENT_PATTERN =
            Pattern.compile("<js>([\\w\\W]*?)</js>|@js:([\\w\\W]*)", Pattern.CASE_INSENSITIVE);

    public static void checkSupported(String rule) throws Exception {
        if (rule == null) return;
        String r = rule.trim();
        // webJs / webView 要 WebView 跑页面 JS，本模块没有 WebView 登录流程，不支持。
        // @js:、java.、source.get 等是第二阶段已接的 Rhino 规则，不再拦截。
        if (r.contains("webJs") || r.contains("webView(") || r.contains("webViewGet")) {
            throw new UnsupportedOperationException("该书源规则用了 webJs/webView（要 WebView 跑页面），当前版暂不支持");
        }
    }

    private static void log(String msg) {
        try {
            com.github.warren_bank.webmonkey.spider.SpiderLog.log(msg);
        } catch (Throwable ignored) {
        }
    }

    private static String snippet(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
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

    private static final String[] KNOWN_TAGS = {"a","div","span","p","h1","h2","h3","h4","h5","h6","ul","ol","li","table","tr","td","th","thead","tbody","tfoot","img","input","button","form","body","html","head","title","meta","link","script","style","section","article","header","footer","nav","main","aside","figure","figcaption","blockquote","pre","code","em","strong","b","i","u","small","br","hr","label","select","option","textarea","dl","dt","dd","video","audio","source","iframe","svg","path","caption","fieldset","legend","address","cite","abbr","sub","sup","mark","time","data","wbr","details","summary","dialog","menu","picture","map","area","object","embed","param","track","canvas","noscript","template","slot","hgroup","search"};
    private static final String[] KNOWN_ATTRS = {"text","html","all","href","src","allText","ownText","textNodes","onclick","class","id","title","alt","value","content","style","name","rel","target","width","height","data","datetime","poster","placeholder","action","method","type","charset","lang","dir","role"};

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

    // ---------------------------------------------------------------------------------------------
    // B9：CSS 索引全套（Legado AnalyzeByJSoup.ElementsSingle.findIndexSet / getElementsSingle）
    // 支持 tag.div.0、tag.div.-1（倒数）、tag.div.0:3 / tag.div.-1:10:2（: 分隔多个
    // 索引）、tag.div!0:3（! 反选）、[...] 写法（tag.div[-1, 3:-2:-10, 2]，区间
    // start:end[:step]，端点可省略，负数倒数，start > end 时反向）、越界自动夹取、
    // 无前置规则时索引直接作用于 children()。
    // 注意：按 Legado 源码，非 [] 写法的 ':' 只是分隔多个单独索引，不是区间；
    // 区间 + 步长只在 [] 写法里（Triple(start, end, step)）。
    // ---------------------------------------------------------------------------------------------

    /** findIndexSet 的解析结果：split '.' 选择、'!' 排除、' ' 无索引。 */
    private static class IndexSpec {
        char split = ' ';
        String beforeRule = "";
        /** 非 [] 写法：逆向扫描压入的单独索引（顺序即扫描顺序）。 */
        List<Integer> indexDefault = new ArrayList<Integer>();
        /** [] 写法：Integer 单个索引，或 Integer[]{start, end, step} 区间（start/end 可为 null 表省略）。 */
        List<Object> indexes = new ArrayList<Object>();
    }

    /** 照抄 Legado ElementsSingle.findIndexSet：逆向扫描尾部索引，失败时返回无索引（整串当选择器）。 */
    private static IndexSpec findIndexSet(String rule) {
        IndexSpec spec = new IndexSpec();
        String rus = rule == null ? "" : rule.trim();
        if (rus.length() == 0) {
            spec.beforeRule = rus;
            return spec;
        }
        try {
            if (rus.charAt(rus.length() - 1) == ']') {
                // [] 写法：[it, ...] 或 [!it, ...]，it 为单个索引或 start:end[:step] 区间
                int len = rus.length();
                len--; // 跳过尾部 ']'
                String l = "";
                boolean curMinus = false;
                List<Integer> curList = new ArrayList<Integer>();
                while (len-- >= 0) {
                    char rl = rus.charAt(len);
                    if (rl == ' ') continue;
                    if (rl >= '0' && rl <= '9') {
                        l = rl + l;
                    } else if (rl == '-') {
                        curMinus = true;
                    } else {
                        Integer curInt = null;
                        if (l.length() > 0) {
                            try {
                                int n = Integer.parseInt(l);
                                curInt = curMinus ? -n : n;
                            } catch (Throwable ignored) {
                                curInt = null;
                            }
                        }
                        if (rl == ':') {
                            curList.add(curInt); // 区间右端或区间间隔
                        } else {
                            // 为保证查找顺序，区间和单个索引都添加到同一集合
                            if (curList.isEmpty()) {
                                if (curInt == null) break; // 是 Jsoup 选择器而非索引列表，跳出
                                spec.indexes.add(curInt);
                            } else {
                                // 列表最后压入的是区间右端，若列表有两位则最先压入的是间隔
                                Integer end = curList.get(curList.size() - 1);
                                Integer step = curList.size() == 2 ? curList.get(0) : 1;
                                spec.indexes.add(new Integer[]{curInt, end, step});
                                curList.clear();
                            }
                            if (rl == '!') {
                                spec.split = '!';
                                do {
                                    rl = rus.charAt(--len);
                                } while (len > 0 && rl == ' ');
                            }
                            if (rl == '[') {
                                // [] 写法成功：split 默认就是 '.'（选择），'!' 时已在上面改成 '!'
                                if (spec.split != '!') spec.split = '.';
                                spec.beforeRule = rus.substring(0, len); // 遇到索引边界，返回结果
                                return spec;
                            }
                            if (rl != ',') break; // 非索引结构，跳出
                        }
                        l = "";
                        curMinus = false;
                    }
                }
            } else {
                // 阅读原本写法：逆向遍历，可以无前置规则
                int len = rus.length();
                String l = "";
                boolean curMinus = false;
                while (len-- >= 0) {
                    char rl = rus.charAt(len);
                    if (rl == ' ') continue;
                    if (rl >= '0' && rl <= '9') {
                        l = rl + l;
                    } else if (rl == '-') {
                        curMinus = true;
                    } else {
                        if (rl == '!' || rl == '.' || rl == ':') {
                            if (l.length() == 0) break; // 尾部没有数字（如 "div."），当无索引
                            int num;
                            try {
                                num = Integer.parseInt(l);
                            } catch (Throwable ignored) {
                                break;
                            }
                            spec.indexDefault.add(curMinus ? -num : num);
                            if (rl != ':') { // rl == '!' || rl == '.'
                                spec.split = rl;
                                spec.beforeRule = rus.substring(0, len);
                                return spec;
                            }
                        } else {
                            break; // 非索引结构，跳出循环
                        }
                        l = "";
                        curMinus = false;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 索引解析失败 → 当普通选择器，不抛错
        }
        spec.split = ' ';
        spec.beforeRule = rus;
        spec.indexDefault.clear();
        spec.indexes.clear();
        return spec;
    }

    /** 照抄 Legado getElementsSingle 的索引筛选：负数转正、越界夹取、区间展开（含反向）、! 反选。 */
    private static Elements applyIndexSet(Elements elements, IndexSpec spec) {
        if (spec.split != '.' && spec.split != '!') return elements;
        int len = elements.size();
        java.util.LinkedHashSet<Integer> indexSet = new java.util.LinkedHashSet<Integer>();
        if (spec.indexes.isEmpty()) {
            // 非 [] 式索引，集合是逆向遍历插入的，所以这里也逆向遍历，好还原顺序
            for (int ix = spec.indexDefault.size() - 1; ix >= 0; ix--) {
                int it = spec.indexDefault.get(ix);
                if (it >= 0 && it < len) indexSet.add(it);
                else if (it < 0 && len >= -it) indexSet.add(it + len);
            }
        } else {
            for (int ix = spec.indexes.size() - 1; ix >= 0; ix--) {
                Object o = spec.indexes.get(ix);
                if (o instanceof Integer[]) {
                    Integer[] t = (Integer[]) o;
                    Integer startX = t[0];
                    Integer endX = t[1];
                    int stepX = t[2] == null ? 1 : t[2].intValue();
                    int start = startX == null ? 0 : startX.intValue(); // 左端省略表示 0
                    if (start < 0) start += len;
                    int end = endX == null ? len - 1 : endX.intValue(); // 右端省略表示 len - 1
                    if (end < 0) end += len;
                    if ((start < 0 && end < 0) || (start >= len && end >= len)) continue; // 同侧越界，无效索引
                    if (start >= len) start = len - 1;
                    else if (start < 0) start = 0;
                    if (end >= len) end = len - 1;
                    else if (end < 0) end = 0;
                    if (start == end || stepX >= len) { // 两端相同，或间隔过大，区间实际上仅有首位
                        indexSet.add(start);
                        continue;
                    }
                    int step = stepX > 0 ? stepX : (-stepX < len ? stepX + len : 1);
                    if (end > start) {
                        for (int i = start; i <= end; i += step) indexSet.add(i);
                    } else {
                        for (int i = start; i >= end; i -= step) indexSet.add(i); // 允许列表反向
                    }
                } else {
                    int it = ((Integer) o).intValue();
                    if (it >= 0 && it < len) indexSet.add(it);
                    else if (it < 0 && len >= -it) indexSet.add(it + len);
                }
            }
        }
        if (spec.split == '!') {
            Elements out = new Elements();
            for (int i = 0; i < elements.size(); i++) {
                if (!indexSet.contains(i)) out.add(elements.get(i));
            }
            return out;
        }
        Elements out = new Elements();
        for (Integer idx : indexSet) out.add(elements.get(idx.intValue()));
        return out;
    }

    /** 在某个元素（或整页）里按一段链选择器取值：带尾部索引（.N / .-1 / .0:3 / ! / [...]）
     * 时按 Legado 索引语义筛选；无索引时走原来的整串选择器。 */
    private static Elements selectScope(Element scopeEl, Document doc, String seg) {
        String s = seg == null ? "" : seg.trim();
        if (s.length() == 0) return new Elements();
        IndexSpec spec = findIndexSet(s);
        if (spec.split == ' ') {
            String sel = chainSelector(s);
            if (sel.length() == 0) return new Elements();
            return scopeEl != null ? scopeEl.select(sel) : doc.select(sel);
        }
        // 有索引：先按 beforeRule 取元素集，再套索引
        String before = spec.beforeRule == null ? "" : spec.beforeRule.trim();
        Elements elements;
        if (before.length() == 0) {
            // 允许索引直接作为根元素，此时前置规则为空，效果与 children 相同
            elements = scopeEl != null ? scopeEl.children()
                    : (doc == null ? new Elements() : doc.children());
        } else {
            String[] rules = before.split("\\.");
            String head = rules.length > 0 ? rules[0] : "";
            if ("children".equals(head)) {
                elements = scopeEl != null ? scopeEl.children()
                        : (doc == null ? new Elements() : doc.children());
            } else if ("class".equals(head) && rules.length > 1) {
                elements = scopeEl != null ? scopeEl.getElementsByClass(rules[1])
                        : doc.getElementsByClass(rules[1]);
            } else if ("tag".equals(head) && rules.length > 1) {
                elements = scopeEl != null ? scopeEl.getElementsByTag(rules[1])
                        : doc.getElementsByTag(rules[1]);
            } else if ("id".equals(head) && rules.length > 1) {
                elements = scopeEl != null ? Collector.collect(new Evaluator.Id(rules[1]), scopeEl)
                        : Collector.collect(new Evaluator.Id(rules[1]), doc);
            } else if ("text".equals(head) && rules.length > 1) {
                elements = scopeEl != null ? scopeEl.getElementsContainingOwnText(rules[1])
                        : doc.getElementsContainingOwnText(rules[1]);
            } else {
                String sel = chainSelector(before);
                if (sel.length() == 0) return new Elements();
                elements = scopeEl != null ? scopeEl.select(sel) : doc.select(sel);
            }
        }
        return applyIndexSet(elements, spec);
    }

    // ---------------------------------------------------------------------------------------------
    // 链式 CSS 取值
    // ---------------------------------------------------------------------------------------------

    /** 链式 CSS 取值：h3@a（h3 里找 a 取文本）、class.bookbox@class.p10、@onclick@js:...、
     * hidden-xs@img@src 这类写法。Legado AnalyzeByJSoup.getResultList：中间段逐级选
     * 元素（全部命中都带上）、最后一段取属性/文本；getString 再把多个命中用 "\n" 连起来
     * （见 §2 A4），所以这里用 Elements 承载当前元素集，而不是只取第一个。
     * @CSS: 模式例外：只按最后一个 @ 切属性（见 §2 A5），走 evalCssPrefixedString。 */
    private static String evalChainString(String body, String baseUrl, String rule, Element htmlEl) throws Exception {
        String stripped = stripPrefix(rule);
        if (stripped == null || stripped.trim().length() == 0) return "";
        if (isCssPrefix(rule)) return evalCssPrefixedString(body, baseUrl, rule, htmlEl);
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        List<String> segs = splitChain(stripped);
        Elements curSet = null;
        String curText = null;
        int i = 0;
        if (segs.size() > 0 && segs.get(0).trim().length() == 0) {
            curSet = new Elements();
            curSet.add(htmlEl != null ? htmlEl : doc.body());
            i = 1;
        } else if (segs.size() > 0 && isAttrWord(segs.get(0).trim()) && !"title".equals(segs.get(0).trim())) {
            // 整条规则就是 text / href / src：取当前元素自己的文本或属性，
            // title 除外：它既是属性名也是 <title> 标签，仍按选择器走。
            // 不是去选 class 名叫 text 的元素（Jsoup 选不到，整批章节会变空）。
            Element ctx = htmlEl != null ? htmlEl : doc.body();
            curText = attrOf(ctx, segs.get(0).trim(), baseUrl);
            i = 1;
        } else if (segs.size() > 0) {
            curSet = selectScope(htmlEl, doc, segs.get(0));
            if (curSet.isEmpty()) return "";
            i = 1;
        }
        for (; i < segs.size(); i++) {
            String seg = segs.get(i).trim();
            if (seg.length() == 0) continue;
            if (startsWithIgnoreCase(seg, "js:")) {
                String input;
                if (curText != null) input = curText;
                else if (curSet == null || curSet.isEmpty()) input = "";
                else if (curSet.size() == 1) input = curSet.first().outerHtml();
                else input = joinTexts(curSet);
                curText = jsResultToString(ReadJs.eval(seg.substring(3), input, baseUrl, body));
                curSet = null;
                continue;
            }
            boolean isLast = (i == segs.size() - 1);
            boolean attrStep = isAttrWord(seg) && (isLast || (i + 1 < segs.size() && startsWithIgnoreCase(segs.get(i + 1).trim(), "js:")));
            if (attrStep) {
                if (curSet == null || curSet.isEmpty()) return curText == null ? "" : curText;
                curText = attrValues(curSet, seg, baseUrl);
                curSet = null;
                continue;
            }
            if (curSet == null || curSet.isEmpty()) return curText == null ? "" : curText;
            Elements next = new Elements();
            for (int j = 0; j < curSet.size(); j++) next.addAll(selectScope(curSet.get(j), null, seg));
            if (next.isEmpty()) return "";
            curSet = next;
        }
        if (curText != null) return curText;
        if (curSet == null || curSet.isEmpty()) return "";
        return joinTexts(curSet);
    }

    /** Legado AnalyzeByJSoup.getStringList 的 isCss 分支：@CSS: 模式只按最后一个 @
     * 切一次：前面是选择器、后面是属性；选择器为空时取元素自身。h3@a 在 @CSS: 下
     * 表示“取 h3 元素的 a 属性”，不是后代选择（见 §2 A5）。 */
    private static String evalCssPrefixedString(String body, String baseUrl, String rule, Element htmlEl) throws Exception {
        String r2 = stripPrefix(rule);
        int at = r2.lastIndexOf('@');
        String sel = at < 0 ? r2 : r2.substring(0, at).trim();
        String attr = at < 0 ? "text" : r2.substring(at + 1).trim();
        if (attr.length() == 0) attr = "text";
        Document doc = Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
        Elements els;
        if (sel.length() == 0) {
            els = new Elements();
            els.add(htmlEl != null ? htmlEl : doc.body());
        } else {
            els = selectScope(htmlEl, doc, sel);
        }
        if (els.isEmpty()) return "";
        if (startsWithIgnoreCase(attr, "js:")) {
            return jsResultToString(ReadJs.eval(attr.substring(3), joinTexts(els), baseUrl, body));
        }
        return attrValues(els, attr, baseUrl);
    }

    /** Legado AnalyzeByJSoup.getResultLast：对一组元素取属性/文本。
     * "html"/"all" 是整组一次性取值；"text" 类跳过空值；普通属性跳过空白且去重。 */
    private static String attrValues(Elements els, String attr, String baseUrl) {
        if (els == null || els.isEmpty()) return "";
        if ("html".equals(attr)) {
            // Legado: clone 后删除 script/style 再取 outerHtml
            Elements clean = els.clone();
            clean.select("script").remove();
            clean.select("style").remove();
            return clean.outerHtml();
        }
        if ("all".equals(attr)) return els.outerHtml();
        boolean plainAttr = !("text".equals(attr) || "ownText".equals(attr)
                || "textNodes".equals(attr) || "allText".equals(attr));
        java.util.Set<String> seen = new java.util.HashSet<String>();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < els.size(); i++) {
            String v = attrOf(els.get(i), attr, baseUrl);
            if (v == null || v.length() == 0) continue;
            if (plainAttr) {
                if (v.trim().length() == 0 || !seen.add(v)) continue;
            }
            if (sb.length() > 0) sb.append("\n");
            sb.append(v);
        }
        return sb.toString();
    }

    /** 一组元素的文本用 "\n" 连接（Legado getString 的多命中连接方式，见 §2 A4），空文本跳过。 */
    private static String joinTexts(Elements els) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < els.size(); i++) {
            String t = els.get(i).text();
            if (t == null || t.length() == 0) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(t);
        }
        return sb.toString();
    }

    private static String joinStrings(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            String s = list.get(i);
            if (s == null || s.length() == 0) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(s);
        }
        return sb.toString();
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
            if (startsWithIgnoreCase(seg, "js:")) break;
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

    /** @put 的值是当规则求值的（见 §2 A7），求值要当前 body/上下文；无上下文时
     * （旧的单参入口）沿用老行为：存原文。@put 嵌套求值用 guard 防自递归。 */
    private static final ThreadLocal<Boolean> PUT_EVAL_GUARD = new ThreadLocal<Boolean>();

    /** @put:{...} 存变量、@get:{key} 取变量。对应 AnalyzeRule 的 putPattern / evalPattern。 */
    public static String processPutGet(String rule) {
        return processPutGet(rule, null, null, null, null);
    }

    private static String processPutGet(String rule, String body, String baseUrl, Object jsonRoot, Element htmlEl) {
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
                org.json.JSONObject o = parsePutJson(json);
                java.util.Iterator<String> keys = o.keys();
                ReadJs.JsContext ctx = ReadJs.context();
                String srcKey = ctx == null || ctx.src == null ? "" : ctx.src.url;
                while (keys.hasNext()) {
                    String k = keys.next();
                    String raw = o.optString(k, "");
                    // Legado putRule：put(key, getString(value))——值先当规则求值，失败回退存原文
                    String value = evalPutValue(raw, body, baseUrl, jsonRoot, htmlEl);
                    ReadJs.putSourceVar(srcKey, k, value);
                }
            } catch (Throwable t) {
                log("native reading put skip json=" + snippet(json) + " err=" + t);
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

    /** @put 的值当规则对当前内容求值（见 §2 A7）；无上下文、求值抛错或求值为空时回退存原文。 */
    private static String evalPutValue(String raw, String body, String baseUrl, Object jsonRoot, Element htmlEl) {
        if (raw == null) return "";
        if (body == null && htmlEl == null && jsonRoot == null) return raw;
        Boolean guard = PUT_EVAL_GUARD.get();
        if (guard != null && guard.booleanValue()) return raw;
        PUT_EVAL_GUARD.set(Boolean.TRUE);
        try {
            String v = evalString(body, baseUrl, raw, jsonRoot, htmlEl);
            return (v != null && v.length() > 0) ? v : raw;
        } catch (Throwable t) {
            return raw;
        } finally {
            PUT_EVAL_GUARD.set(Boolean.FALSE);
        }
    }

    /** @put 的 JSON：先标准解析（见 §2 A8），失败再宽松解析（单引号字符串/无引号 key），
     * 再失败才丢弃并记日志，不再静默丢弃。 */
    private static org.json.JSONObject parsePutJson(String json) throws Exception {
        try {
            return new org.json.JSONObject(json);
        } catch (Throwable strictFail) {
            String lenient = json;
            try {
                // 单引号字符串 → 双引号
                java.util.regex.Matcher mq = java.util.regex.Pattern.compile("'([^']*)'").matcher(lenient);
                StringBuffer qb = new StringBuffer();
                while (mq.find()) {
                    mq.appendReplacement(qb, java.util.regex.Matcher.quoteReplacement("\"" + mq.group(1) + "\""));
                }
                mq.appendTail(qb);
                lenient = qb.toString();
                // 无引号 key → 加引号
                lenient = lenient.replaceAll("([{,]\\s*)([A-Za-z_][A-Za-z0-9_-]*)(\\s*:)", "$1\"$2\"$3");
                org.json.JSONObject o = new org.json.JSONObject(lenient);
                log("native reading put non-standard json fixed json=" + snippet(json));
                return o;
            } catch (Throwable ignored) {
                throw new Exception("put JSON 解析失败: " + strictFail);
            }
        }
    }

    /** 按 && / || / %% 切规则，括号 {} [] () 和引号里的分隔符不切；\ 转义后的分隔符不切
     * （Legado RuleAnalyzer.chompRuleBalanced：引号外的 \ 转义下一个字符，见 §2 A2）。 */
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
            if (c == '\\' && i + 1 < rule.length()) { i++; continue; } // Legado: 转义字符后的分隔符不切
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

    /** Legado AnalyzeRule.SourceRule.isRule：{{...}} 内容以 @、$.、$[、// 开头时是规则，否则是 JS 表达式。 */
    private static boolean isInnerRule(String inner) {
        String t = inner == null ? "" : inner.trim();
        return t.startsWith("@") || t.startsWith("$.") || t.startsWith("$[") || t.startsWith("//");
    }

    /** Legado makeUpRule：JS 的 Double 整数结果格式化为无小数（3.0 → "3"）。 */
    private static String jsResultToString(Object out) {
        if (out instanceof Number) {
            double d = ((Number) out).doubleValue();
            if (!Double.isInfinite(d) && !Double.isNaN(d) && d == Math.floor(d)) return String.valueOf((long) d);
        }
        return ReadJs.toJavaString(out);
    }

    /** {{...}} 里非规则的内容走 JS 求值（见 §2 B4）。ReadJs 现有绑定：java/source/
     * cookie/book/chapter/result/baseUrl/src/title；缺 cache/nextChapterUrl（ReadJs
     * 未绑定，见报告），key/page 也没有（URL 占位层才有）。失败记日志、替成空串。 */
    private static String evalInnerJs(String js, String body, String baseUrl, Object jsonRoot, Element htmlEl) {
        Object result = htmlEl != null ? htmlEl.outerHtml() : (jsonRoot != null ? jsonRoot : body);
        try {
            Object out = ReadJs.eval(js, result, baseUrl, body == null ? "" : body);
            return jsResultToString(out);
        } catch (Throwable t) {
            log("native reading expandInner js fail js=" + snippet(js) + " err=" + t);
            return "";
        }
    }

    /** 把 {{内嵌规则}} / {{JS 表达式}} 先算出来，拼回外层规则。
     * Legado SourceRule.makeUpRule：{{...}} 内容先判 isRule，是规则走 getString，
     * 不是规则走 evalJS（见 §2 B4）。 */
    public static String expandInner(String rule, String body, String baseUrl, Object jsonRoot, Element htmlEl) throws Exception {
        if (rule == null || !rule.contains("{{")) return rule;
        Matcher m = Pattern.compile("\\{\\{([\\w\\W]*?)\\}\\}").matcher(rule);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inner = m.group(1);
            String v;
            if (isInnerRule(inner)) {
                v = evalString(body, baseUrl, inner, jsonRoot, htmlEl);
            } else {
                v = evalInnerJs(inner, body, baseUrl, jsonRoot, htmlEl);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? "" : v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        return s != null && s.length() >= prefix.length()
                && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /** Legado AnalyzeRule.SourceRule.init：前缀大小写不敏感，@JSON:/@Css:/@XPATH: 都认（见 §2 A1）。 */
    private static String modeOf(String rule, String body) {
        String r = rule.trim();
        if (startsWithIgnoreCase(r, "@json:")) return MODE_JSON;
        if (startsWithIgnoreCase(r, "@css:")) return MODE_CSS;
        if (startsWithIgnoreCase(r, "@xpath:")) return MODE_XPATH;
        if (startsWithIgnoreCase(r, "@regex:")) return MODE_REGEX;
        if (r.startsWith("$.") || r.startsWith("$[")) return MODE_JSON;
        if (r.startsWith("//") || r.startsWith("/")) return MODE_XPATH;
        if (ReadEngine.isJson(body)) return MODE_JSON;
        return MODE_CSS;
    }

    private static String stripPrefix(String rule) {
        String r = rule.trim();
        String[] prefixes = new String[]{"@json:", "@css:", "@xpath:", "@regex:"};
        for (int i = 0; i < prefixes.length; i++) {
            if (startsWithIgnoreCase(r, prefixes[i])) return r.substring(prefixes[i].length()).trim();
        }
        return r;
    }

    private static boolean isCssPrefix(String rule) {
        return rule != null && startsWithIgnoreCase(rule.trim(), "@css:");
    }

    /** 单条规则取字符串，支持 && / || 组合。 */
    /** 按顶层 ## 切分规则：前面是取值规则，后面每段都是要删掉的正则（Legado 的 replace 写法）。
     *  括号/引号/大括号/{{...}} 里的 ## 不切，避免正则里的括号被误拆。
     *  注意：fix13 的教训——field() 依赖 firstSegment 只剥 ##，这里不改 firstSegment，
     *  ## 语义的改动只在 applyHashReplace / evalString / evalList 里做。 */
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
     *  以前是把每段都当成要删的正则，带替换文本的规则会把结果整个删空。
     *  段数 > 3（即 规则##正则##替换###）时 replaceFirst=true：取第一个匹配子串
     *  并在其内替换，只返回该匹配子串；没匹配到返回 ""（见 §2 A9，照抄 Legado
     *  AnalyzeRule.replaceRegex 的 replaceFirst 分支）。 */
    private static String applyHashReplace(String v, List<String> hashParts) {
        if (v == null) return "";
        if (hashParts == null || hashParts.size() <= 1) return v;
        if (hashParts.size() > 3) {
            String re = hashParts.get(1);
            String rep = hashParts.get(2) == null ? "" : hashParts.get(2);
            if (re == null || re.length() == 0) return "";
            try {
                Matcher m = Pattern.compile(re).matcher(v);
                if (m.find()) {
                    // Legado：取第一个匹配子串并在其内替换（替换文本里的 $1/$2 仍是分组引用）
                    return m.group().replaceFirst(re, rep);
                }
                return "";
            } catch (Throwable ignored) {
                return rep;
            }
        }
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

    /** Legado AnalyzeRule.getString(unescape=true)：结果含 & 时做 HTML 实体反转义
     * （见 §2 A14）。纯 Java 实现（无 commons-text 依赖）：&amp;/&lt;/&gt;/&quot;/
     * &apos;/&nbsp; 等常见命名实体 + &#123; / &#x1F600; 数字实体；不认识的原样保留，
     * 只解一层（&amp;lt; → &lt;，不再往下解）。 */
    private static String unescapeHtml(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != '&') { out.append(c); i++; continue; }
            int semi = s.indexOf(';', i + 1);
            if (semi < 0 || semi - i > 10) { out.append(c); i++; continue; }
            String ent = s.substring(i + 1, semi);
            String rep = null;
            if (ent.length() > 1 && ent.charAt(0) == '#') {
                try {
                    int cp;
                    if (ent.charAt(1) == 'x' || ent.charAt(1) == 'X') cp = Integer.parseInt(ent.substring(2), 16);
                    else cp = Integer.parseInt(ent.substring(1));
                    rep = new String(Character.toChars(cp));
                } catch (Throwable ignored) {
                }
            } else {
                rep = namedHtmlEntity(ent);
            }
            if (rep == null) { out.append(c); i++; }
            else { out.append(rep); i = semi + 1; }
        }
        return out.toString();
    }

    private static String namedHtmlEntity(String ent) {
        if ("amp".equals(ent)) return "&";
        if ("lt".equals(ent)) return "<";
        if ("gt".equals(ent)) return ">";
        if ("quot".equals(ent)) return "\"";
        if ("apos".equals(ent)) return "'";
        if ("nbsp".equals(ent)) return "\u00a0";
        if ("copy".equals(ent)) return "\u00a9";
        if ("reg".equals(ent)) return "\u00ae";
        if ("trade".equals(ent)) return "\u2122";
        if ("hellip".equals(ent)) return "\u2026";
        if ("mdash".equals(ent)) return "\u2014";
        if ("ndash".equals(ent)) return "\u2013";
        if ("lsquo".equals(ent)) return "\u2018";
        if ("rsquo".equals(ent)) return "\u2019";
        if ("sbquo".equals(ent)) return "\u201a";
        if ("ldquo".equals(ent)) return "\u201c";
        if ("rdquo".equals(ent)) return "\u201d";
        if ("bdquo".equals(ent)) return "\u201e";
        if ("laquo".equals(ent)) return "\u00ab";
        if ("raquo".equals(ent)) return "\u00bb";
        if ("times".equals(ent)) return "\u00d7";
        if ("divide".equals(ent)) return "\u00f7";
        if ("plusmn".equals(ent)) return "\u00b1";
        if ("deg".equals(ent)) return "\u00b0";
        if ("micro".equals(ent)) return "\u00b5";
        if ("para".equals(ent)) return "\u00b6";
        if ("middot".equals(ent)) return "\u00b7";
        if ("bull".equals(ent)) return "\u2022";
        if ("dagger".equals(ent)) return "\u2020";
        if ("Dagger".equals(ent)) return "\u2021";
        if ("permil".equals(ent)) return "\u2030";
        if ("euro".equals(ent)) return "\u20ac";
        if ("pound".equals(ent)) return "\u00a3";
        if ("yen".equals(ent)) return "\u00a5";
        if ("cent".equals(ent)) return "\u00a2";
        if ("curren".equals(ent)) return "\u00a4";
        if ("brvbar".equals(ent)) return "\u00a6";
        if ("sect".equals(ent)) return "\u00a7";
        if ("uml".equals(ent)) return "\u00a8";
        if ("ordf".equals(ent)) return "\u00aa";
        if ("ordm".equals(ent)) return "\u00ba";
        if ("iexcl".equals(ent)) return "\u00a1";
        if ("iquest".equals(ent)) return "\u00bf";
        if ("szlig".equals(ent)) return "\u00df";
        if ("agrave".equals(ent)) return "\u00e0";
        if ("aacute".equals(ent)) return "\u00e1";
        if ("acirc".equals(ent)) return "\u00e2";
        if ("atilde".equals(ent)) return "\u00e3";
        if ("auml".equals(ent)) return "\u00e4";
        if ("aring".equals(ent)) return "\u00e5";
        if ("aelig".equals(ent)) return "\u00e6";
        if ("ccedil".equals(ent)) return "\u00e7";
        if ("egrave".equals(ent)) return "\u00e8";
        if ("eacute".equals(ent)) return "\u00e9";
        if ("ecirc".equals(ent)) return "\u00ea";
        if ("euml".equals(ent)) return "\u00eb";
        if ("igrave".equals(ent)) return "\u00ec";
        if ("iacute".equals(ent)) return "\u00ed";
        if ("icirc".equals(ent)) return "\u00ee";
        if ("iuml".equals(ent)) return "\u00ef";
        if ("ntilde".equals(ent)) return "\u00f1";
        if ("ograve".equals(ent)) return "\u00f2";
        if ("oacute".equals(ent)) return "\u00f3";
        if ("ocirc".equals(ent)) return "\u00f4";
        if ("otilde".equals(ent)) return "\u00f5";
        if ("ouml".equals(ent)) return "\u00f6";
        if ("oslash".equals(ent)) return "\u00f8";
        if ("ugrave".equals(ent)) return "\u00f9";
        if ("uacute".equals(ent)) return "\u00fa";
        if ("ucirc".equals(ent)) return "\u00fb";
        if ("uuml".equals(ent)) return "\u00fc";
        if ("yacute".equals(ent)) return "\u00fd";
        if ("yuml".equals(ent)) return "\u00ff";
        if ("Agrave".equals(ent)) return "\u00c0";
        if ("Aacute".equals(ent)) return "\u00c1";
        if ("Acirc".equals(ent)) return "\u00c2";
        if ("Atilde".equals(ent)) return "\u00c3";
        if ("Auml".equals(ent)) return "\u00c4";
        if ("Aring".equals(ent)) return "\u00c5";
        if ("AElig".equals(ent)) return "\u00c6";
        if ("Ccedil".equals(ent)) return "\u00c7";
        if ("Egrave".equals(ent)) return "\u00c8";
        if ("Eacute".equals(ent)) return "\u00c9";
        if ("Ecirc".equals(ent)) return "\u00ca";
        if ("Euml".equals(ent)) return "\u00cb";
        if ("Igrave".equals(ent)) return "\u00cc";
        if ("Iacute".equals(ent)) return "\u00cd";
        if ("Icirc".equals(ent)) return "\u00ce";
        if ("Iuml".equals(ent)) return "\u00cf";
        if ("Ntilde".equals(ent)) return "\u00d1";
        if ("Ograve".equals(ent)) return "\u00d2";
        if ("Oacute".equals(ent)) return "\u00d3";
        if ("Ocirc".equals(ent)) return "\u00d4";
        if ("Otilde".equals(ent)) return "\u00d5";
        if ("Ouml".equals(ent)) return "\u00d6";
        if ("Oslash".equals(ent)) return "\u00d8";
        if ("Ugrave".equals(ent)) return "\u00d9";
        if ("Uacute".equals(ent)) return "\u00da";
        if ("Ucirc".equals(ent)) return "\u00db";
        if ("Uuml".equals(ent)) return "\u00dc";
        if ("Yacute".equals(ent)) return "\u00dd";
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // 取值入口：evalString / evalSingleString / evalHtml
    // A25：取值入口统一吞异常返回 ""，只记日志（checkSupported 的 webJs 拦截例外，
    // 仍向上抛，让调用方知道是“不支持”而不是“取空”；ReadEngine.safeEval 仍在，
    // 只是 ReadRule 自身不再抛解析异常）。
    // ---------------------------------------------------------------------------------------------

    /** 单条规则取字符串，支持 && / || 组合；返回前做 HTML 实体反转义（见 §2 A14）。
     * 签名保持 throws Exception（调用方照旧编译），但解析异常内部已吞掉返回 ""。 */
    public static String evalString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        return evalString(body, baseUrl, rule, jsonRoot, htmlEl, true);
    }

    /** Legado getString(rule, unescape)：正文层调 unescape=false（见 §2 A14/A19），
     * 引擎批次接线正文 JSON 分支时用这个重载；其余调用方用 5 参版（默认反转义）。 */
    public static String evalString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, boolean unescape) throws Exception {
        try {
            String v = evalStringInner(body, baseUrl, rule, jsonRoot, htmlEl, true);
            return unescape ? unescapeHtml(v) : v;
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (Exception e) {
            log("native reading evalString fail rule=" + snippet(rule) + " err=" + e);
            return "";
        }
    }

    private static String evalStringInner(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl, boolean allowJsSegments) throws Exception {
        checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        String withVars = processPutGet(rule, body, baseUrl, jsonRoot, htmlEl);
        String expanded = expandInner(withVars, body, baseUrl, jsonRoot, htmlEl);
        // 整条就是 @js:：直接跑 JS，result 是当前文本/节点（前缀大小写不敏感）
        String trimmed = expanded.trim();
        if (startsWithIgnoreCase(trimmed, "@js:")) {
            Object cur = htmlEl != null ? htmlEl.outerHtml() : (jsonRoot != null ? jsonRoot : body);
            return jsResultToString(ReadJs.eval(trimmed.substring(4), cur, baseUrl, body));
        }
        // B2：<js>...</js> / @js: 段：切成多段，段间传 result
        if (allowJsSegments && JS_SEGMENT_PATTERN.matcher(trimmed).find()) {
            return evalJsSegmentsString(body, baseUrl, trimmed, jsonRoot, htmlEl);
        }
        boolean hadInterpolation = hasInterpolation(rule);
        String[] found = new String[1];
        List<String> parts = splitRule(expanded, new String[]{"&&", "||"}, found);
        // A10：上一步的结果；首段规则体为空 + 有替换时对它做替换（Legado 里首段的
        // 上一步就是整页内容本身）
        String prev = body != null ? body : (htmlEl != null ? htmlEl.outerHtml() : "");
        if (parts.size() == 1) {
            String v = evalPartString(body, baseUrl, parts.get(0), jsonRoot, htmlEl, prev);
            if ((v == null || v.length() == 0) && hadInterpolation) {
                String lit = literalFallback(expanded, body);
                if (lit.length() > 0) return lit;
            }
            return v == null ? "" : v;
        }
        List<String> got = new ArrayList<String>();
        for (int i = 0; i < parts.size(); i++) {
            String v = evalPartString(body, baseUrl, parts.get(i), jsonRoot, htmlEl, prev);
            prev = v == null ? "" : v;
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

    /** 一段规则求值 + ## 替换（见 §2 A10）：每段求值后立即应用替换；规则体为空
     * 但 replaceRegex 非空时跳过求值、直接对上一步的结果做替换。 */
    private static String evalPartString(String body, String baseUrl, String part, Object jsonRoot, Element htmlEl, String prev) throws Exception {
        List<String> hp = splitHash(part);
        String r0 = hp.get(0);
        if (r0.trim().length() == 0 && hp.size() > 1) {
            return applyHashReplace(prev == null ? "" : prev, hp);
        }
        return applyHashReplace(evalSingleString(body, baseUrl, r0, jsonRoot, htmlEl), hp);
    }

    /** 原规则含 {{...}} 或 @get:（展开前判断，见 §2 A6）。 */
    private static boolean hasInterpolation(String rule) {
        if (rule == null) return false;
        return rule.contains("{{") || rule.toLowerCase().contains("@get:");
    }

    /** §2 A6：{{...}} 纯文本拼接。展开后取不到值，且展开后的字面串本身不是合法
     * 选择器/路径语义时，优先按字面拼接返回（至少不返回空）。
     * 判定用 looksLikeSelectorOrPath：Jsoup 对裸词很宽容（"第3章" 也能解析成
     * 标签选择器），所以只靠“解析失败”不够，还要看有没有选择器结构
     * （. # [ ] > + ~ , : *）或全是已知标签名。 */
    private static String literalFallback(String expanded, String body) {
        if (expanded == null) return "";
        List<String> hp = splitHash(expanded);
        String lit = hp.get(0);
        if (lit == null || lit.trim().length() == 0) return "";
        if (looksLikeSelectorOrPath(lit, body)) return "";
        return applyHashReplace(lit, hp);
    }

    /** 展开后的字面串是不是合法选择器/路径语义。JSON 要求 $ 开头且 JsonPath 能编译；
     * XPath 要求 / 开头且 JsoupXpath 能解析；CSS 要求有选择器结构或全是已知标签，
     * 且 Jsoup 能解析；正则模式不参与字面回退。 */
    private static boolean looksLikeSelectorOrPath(String text, String body) {
        if (text == null) return false;
        String t = text.trim();
        if (t.length() == 0) return false;
        String mode = modeOf(t, body);
        if (MODE_REGEX.equals(mode)) return false;
        if (MODE_JSON.equals(mode)) {
            if (!t.startsWith("$")) return false;
            try { JsonPath.compile(t); return true; } catch (Throwable ignored) { return false; }
        }
        if (MODE_XPATH.equals(mode)) {
            if (!t.startsWith("/")) return false;
            try { JXDocument.create("").selN(t); return true; }
            catch (Throwable ignored) { return false; }
        }
        boolean structural = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '.' || c == '#' || c == '[' || c == ']' || c == '>' || c == '+' || c == '~'
                    || c == ',' || c == ':' || c == '*') { structural = true; break; }
        }
        if (!structural) {
            String[] toks = t.split("[\\s>,+~]+");
            boolean allTags = toks.length > 0;
            for (int i = 0; i < toks.length; i++) {
                if (!isKnownTag(toks[i])) { allTags = false; break; }
            }
            if (!allTags) return false;
        }
        try { Jsoup.parse("").select(t); return true; }
        catch (Throwable ignored) { return false; }
    }

    private static String evalSingleString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        String r = stripPrefix(rule);
        String mode = modeOf(rule, body);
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
            // Legado AnalyzeByXPath 不处理 @attr 后缀：规则原样交给 JsoupXpath，
            // 取不到就是取不到；不要再剥离后返回节点文本冒充 href（见 §2 A24）。
            // 注意：JsoupXpath 2.5.3 对 //a@href 仍宽容地返回 a 元素本身（asString
            // 为 outerHtml），不是 Legado 的空——这是 JsoupXpath 的行为，与旧版
            // “剥离后返回文本”已不同，见 fix48 报告。
            List<String> list = evalXpathStrings(body, baseUrl, r, htmlEl);
            return joinStrings(list);
        }
        // CSS：走 @ 链式解析（h3@a、@onclick@js:、hidden-xs@img@src），
        // 旧的只剥最后一层 @ 会把 h3@a 整个扔给 Jsoup 报错。
        // @CSS: 模式在 evalChainString 里只剥最后一个 @ 作属性（见 §2 A5）。
        return evalChainString(body, baseUrl, rule, htmlEl);
    }

    /** 取规则匹配到的 HTML（正文用）：全部命中元素的 inner HTML 用 "\n" 拼接
     * （见 §2 A19，与 A4 同根）。正文层不做 HTML 实体反转义（Legado
     * BookContent 的 unescape=false，见 §2 A14）。 */
    public static String evalHtml(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        try {
            return evalHtmlInner(body, baseUrl, rule, jsonRoot);
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (Exception e) {
            log("native reading evalHtml fail rule=" + snippet(rule) + " err=" + e);
            return "";
        }
    }

    private static String evalHtmlInner(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        checkSupported(rule);
        if (rule == null || rule.trim().length() == 0) return "";
        String trimmed = rule.trim();
        if (startsWithIgnoreCase(trimmed, "@js:")) return evalStringInner(body, baseUrl, trimmed, jsonRoot, null, true);
        List<String> hp = splitHash(trimmed);
        String ruleBody = hp.get(0);
        String mode = modeOf(trimmed, body);
        if (MODE_JSON.equals(mode) || MODE_REGEX.equals(mode)) {
            return evalStringInner(body, baseUrl, trimmed, jsonRoot, null, true);
        }
        if (ruleBody.trim().length() == 0 && hp.size() > 1) {
            // A10：规则体为空 + 有替换，对整页内容做替换
            return applyHashReplace(body == null ? "" : body, hp);
        }
        if (MODE_XPATH.equals(mode)) {
            List<Element> els = evalXpathElements(body, baseUrl, stripPrefix(ruleBody), null);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < els.size(); i++) {
                if (i > 0) sb.append("\n");
                sb.append(els.get(i).html());
            }
            return applyHashReplace(sb.toString(), hp);
        }
        // CSS：链里有 @js:/js: 段时走 evalStringInner（返回 JS 算出的文本）
        boolean hasJsSegment = false;
        for (String seg : splitChain(stripPrefix(ruleBody))) {
            if (startsWithIgnoreCase(seg.trim(), "js:")) { hasJsSegment = true; break; }
        }
        if (hasJsSegment) {
            return evalStringInner(body, baseUrl, trimmed, jsonRoot, null, true);
        }
        // 尾部是 @text 类属性时要文本而不是 HTML，走链式取值
        List<String> segs = splitChain(stripPrefix(ruleBody));
        String tail = segs.isEmpty() ? "" : segs.get(segs.size() - 1).trim();
        if (isAttrWord(tail) && !"html".equals(tail)) {
            return applyHashReplace(evalChainString(body, baseUrl, ruleBody, null), hp);
        }
        List<Object> els = evalChainList(body, baseUrl, ruleBody);
        if (els.isEmpty()) {
            return applyHashReplace(evalChainString(body, baseUrl, ruleBody, null), hp);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < els.size(); i++) {
            if (!(els.get(i) instanceof Element)) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(((Element) els.get(i)).html());
        }
        return applyHashReplace(sb.toString(), hp);
    }

    private static String attrOf(Element el, String attr, String baseUrl) {
        if ("href".equals(attr) || "src".equals(attr)) return el.absUrl(attr);
        // Legado getResultLast "html"：clone 后删除 script/style 再取 outerHtml（见 §2 A17）
        if ("html".equals(attr)) {
            Element c = el.clone();
            c.select("script").remove();
            c.select("style").remove();
            return c.outerHtml();
        }
        // Legado getResultLast "all"：全部元素的 outerHtml（单元素即自身，见 §2 A17）
        if ("all".equals(attr)) return el.outerHtml();
        if ("text".equals(attr)) return el.text();
        if ("allText".equals(attr)) return el.wholeText();
        if ("ownText".equals(attr)) return el.ownText();
        if ("textNodes".equals(attr)) return textNodesOf(el);
        return el.attr(attr);
    }

    /** Legado 的 textNodes：取每个元素的直接子文本节点，trim 后非空的用 "\n" 连接；
     * 不回退全文（见 §2 A18）。 */
    private static String textNodesOf(Element el) {
        if (el == null) return "";
        StringBuilder sb = new StringBuilder();
        for (TextNode tn : el.textNodes()) {
            String t = tn.text().trim();
            if (t.length() > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(t);
            }
        }
        return sb.toString();
    }

    /** JSON 取值：优先用 Jayway JsonPath，失败回退到轻量版的简单实现。 */
    public static Object evalJson(String body, String rule, Object jsonRoot) {
        String r = rule.trim();
        if (r.length() == 0) return jsonRoot;
        // Legado AnalyzeByJSonPath：JSON 求值前先展开 {$.内嵌规则}（平衡括号扫描，见 §2 B6）
        String expanded = expandJsonInner(body, r, jsonRoot);
        if (expanded != null) {
            // 展开成功：先把展开后的串再当 JsonPath 算一次；算不出时——展开结果
            // 是路径（$ 开头）说明路径本身不存在，返回 null；是模板拼出来的字面
            // 串（如 {$.a}-{$.b}）则把字面串本身当结果。
            try {
                ReadContext ctx = jsonContext(body, jsonRoot);
                if (ctx != null) return ctx.read(expanded);
            } catch (Throwable ignored) {
            }
            return expanded.startsWith("$") ? null : expanded;
        }
        try {
            ReadContext ctx = jsonContext(body, jsonRoot);
            if (ctx == null) return null;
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

    private static ReadContext jsonContext(String body, Object jsonRoot) {
        try {
            if (jsonRoot instanceof ReadContext) {
                return (ReadContext) jsonRoot;
            } else if (body != null && ReadEngine.isJson(body)) {
                return JsonPath.parse(body);
            } else if (jsonRoot != null) {
                return JsonPath.parse(jsonRoot);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Legado AnalyzeByJSonPath.innerRule("{$." )：扫描 {$.xxx} 内嵌规则，平衡括号
     * 配对（{} 嵌套 + 引号 + 转义），逐个求值后拼回。至少一个内嵌求值成功（非空）
     * 才返回展开后的串；一个都没成功返回 null（调用方按原规则继续算）。 */
    private static String expandJsonInner(String body, String rule, Object jsonRoot) {
        if (rule == null || rule.indexOf("{$") < 0) return null;
        StringBuilder out = new StringBuilder();
        int startX = 0;
        boolean any = false;
        int i = 0;
        while (i < rule.length()) {
            int idx = rule.indexOf("{$", i);
            if (idx < 0) break;
            if (idx + 2 >= rule.length() || rule.charAt(idx + 1) != '$' || rule.charAt(idx + 2) != '.') {
                i = idx + 2;
                continue;
            }
            int close = findMatchingBrace(rule, idx);
            if (close < 0) { i = idx + 2; continue; } // 不平衡：当普通文本跳过
            String inner = rule.substring(idx + 1, close); // "$.xxx"
            Object v = null;
            try { v = evalJson(body, inner, jsonRoot); } catch (Throwable ignored) { }
            String vs = "";
            if (v != null) {
                if (v instanceof List) {
                    StringBuilder jb = new StringBuilder();
                    List<?> list = (List<?>) v;
                    for (int k = 0; k < list.size(); k++) {
                        if (k > 0) jb.append("\n");
                        jb.append(String.valueOf(list.get(k)));
                    }
                    vs = jb.toString();
                } else {
                    vs = String.valueOf(v);
                }
            }
            if (vs.length() == 0) { i = idx + 2; continue; } // Legado：内嵌求值为空时原样保留，继续找下一个
            out.append(rule.substring(startX, idx));
            out.append(vs);
            startX = close + 1;
            i = close + 1;
            any = true;
        }
        if (!any) return null;
        out.append(rule.substring(startX));
        return out.toString();
    }

    /** 从 open 处的 '{' 起找配对的 '}'（{} 嵌套 + 引号 + 转义），找不到返回 -1。 */
    private static int findMatchingBrace(String s, int open) {
        int depth = 0;
        boolean inS = false, inD = false;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && !inS && !inD) { i++; continue; }
            if (c == '\'' && !inD) { inS = !inS; continue; }
            if (c == '"' && !inS) { inD = !inD; continue; }
            if (inS || inD) continue;
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /** Legado AnalyzeByXPath.strToJXDocument 的片段补全（见 §2 A23）：以 </td>
     * 结尾的片段包一层 <tr>；以 </tr> / </tbody> 结尾包一层 <table>（两步顺序
     * 执行，</td> 片段最终包两层）。 */
    private static JXDocument jxDocument(String body, String baseUrl, Element htmlEl) {
        if (htmlEl != null) {
            return JXDocument.create(new Elements(htmlEl));
        }
        String html = body == null ? "" : body;
        if (html.endsWith("</td>")) {
            html = "<tr>" + html + "</tr>";
        }
        if (html.endsWith("</tr>") || html.endsWith("</tbody>")) {
            html = "<table>" + html + "</table>";
        }
        return JXDocument.create(html);
    }

    public static List<String> evalXpathStrings(String body, String baseUrl, String xpath, Element htmlEl) {
        List<String> out = new ArrayList<String>();
        try {
            JXDocument doc = jxDocument(body, baseUrl, htmlEl);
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
            JXDocument doc = jxDocument(body, baseUrl, htmlEl);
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

    /** Legado AnalyzeByRegex：Pattern.compile(regs[i])，无 flag，. 不跨行
     * （见 §2 A22；规则自带 (?s) 时自然生效）。 */
    public static String evalRegex(String body, String rule) {
        if (body == null || rule == null) return "";
        try {
            Matcher m = Pattern.compile(rule).matcher(body);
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

    // ---------------------------------------------------------------------------------------------
    // 列表取值：evalList / evalSingleList
    // A25：入口统一吞异常返回空列表，只记日志（签名保持 throws Exception，调用方照旧编译）。
    // ---------------------------------------------------------------------------------------------

    /** 列表规则取元素/对象列表，支持 && / || / %% 组合。 */
    public static List<Object> evalList(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        try {
            return evalListInner(body, baseUrl, rule, jsonRoot, true);
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (Exception e) {
            log("native reading evalList fail rule=" + snippet(rule) + " err=" + e);
            return new ArrayList<Object>();
        }
    }

    private static List<Object> evalListInner(String body, String baseUrl, String rule, Object jsonRoot, boolean allowJsSegments) throws Exception {
        checkSupported(rule);
        List<Object> out = new ArrayList<Object>();
        if (rule == null || rule.trim().length() == 0) return out;
        String withVars = processPutGet(rule, body, baseUrl, jsonRoot, null);
        // 整条就是 @js:：跑 JS，返回值是数组就按数组拆，是 JSON 字符串就解析
        String trimmed = withVars.trim();
        if (startsWithIgnoreCase(trimmed, "@js:")) {
            String code = trimmed.substring(4);
            String json = ReadJs.evalJsonString(code, body, baseUrl, body);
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
                out.addAll(ReadJs.evalToStringList(code, body, baseUrl, body));
                return out;
            }
            return out;
        }
        // B2：<js>...</js> / @js: 段：切成多段，段间传 result
        if (allowJsSegments && JS_SEGMENT_PATTERN.matcher(trimmed).find()) {
            return evalJsSegmentsList(body, baseUrl, trimmed, jsonRoot);
        }
        String expanded = expandInner(withVars, body, baseUrl, jsonRoot, null);
        boolean hadInterpolation = hasInterpolation(rule);
        String[] found = new String[1];
        List<String> parts = splitRule(expanded, new String[]{"&&", "||", "%%"}, found);
        if (parts.size() == 1) {
            List<Object> one = evalSingleList(body, baseUrl, parts.get(0), jsonRoot);
            if (one.isEmpty() && hadInterpolation) {
                String lit = literalFallback(expanded, body);
                if (lit.length() > 0) {
                    for (String line : lit.split("\n")) {
                        if (line.length() > 0) one.add(line);
                    }
                }
            }
            return one;
        }
        List<List<Object>> groups = new ArrayList<List<Object>>();
        for (int i = 0; i < parts.size(); i++) {
            List<Object> g = evalSingleList(body, baseUrl, parts.get(i), jsonRoot);
            if (!g.isEmpty()) {
                groups.add(g);
                if ("||".equals(found[0])) break;
            }
        }
        if ("%%".equals(found[0])) {
            // Legado：以第一组长度为准，超出第一组的多余项直接丢弃（见 §2 A3）
            int limit = groups.isEmpty() ? 0 : groups.get(0).size();
            for (int i = 0; i < limit; i++) {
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
        // A11：列表规则里的 ## 先切出来，取值后再逐项应用替换
        List<String> hp = splitHash(rule);
        String r0 = hp.get(0);
        if (r0.trim().length() == 0 && hp.size() > 1) {
            // A10：规则体为空 + 有替换，对整页内容做替换后按行切分
            String v = applyHashReplace(body == null ? "" : body, hp);
            for (String line : v.split("\n")) {
                if (line.length() > 0) out.add(line);
            }
            return out;
        }
        String r = stripPrefix(r0);
        String mode = modeOf(r0, body);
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
                // Legado AnalyzeRule.getStringList：最终结果是 String 时按 "\n" 切分（见 §2 A16）
                if (v instanceof String) {
                    for (String line : ((String) v).split("\n")) {
                        if (line.length() > 0) out.add(line);
                    }
                } else {
                    out.add(v);
                }
            }
        } else if (MODE_XPATH.equals(mode)) {
            out.addAll(evalXpathElements(body, baseUrl, r, null));
        } else if (MODE_REGEX.equals(mode)) {
            try {
                Matcher m = Pattern.compile(r).matcher(body == null ? "" : body);
                while (m.find()) out.add(m.groupCount() >= 1 ? m.group(1) : m.group(0));
            } catch (Throwable ignored) {
            }
        } else {
            // CSS：走 @ 链式解析（h3@a、class.bookbox@class.p10），每段都是选择器时一路选下去。
            out.addAll(evalChainList(body, baseUrl, r0));
        }
        if (hp.size() > 1) {
            List<Object> replaced = new ArrayList<Object>();
            for (int i = 0; i < out.size(); i++) {
                Object o = out.get(i);
                if (o instanceof String) replaced.add(applyHashReplace((String) o, hp));
                else replaced.add(o);
            }
            return replaced;
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------
    // B2：<js>...</js> / @js: 段（Legado AnalyzeRule.splitSourceRule + AppPattern.JS_PATTERN）
    // 一条规则切成多段（普通段 + JS 段），按顺序求值，上一段的结果是下一段的 result。
    // 普通段对上一段的结果求值；JS 段用 ReadJs.eval 跑（已有 java/source/book/result/
    // baseUrl/chapter/src/title 绑定；cache/nextChapterUrl 未绑定，见报告）。
    // ---------------------------------------------------------------------------------------------

    private static String evalJsSegmentsString(String body, String baseUrl, String rule, Object jsonRoot, Element htmlEl) throws Exception {
        Object result = htmlEl != null ? htmlEl : body;
        Matcher m = JS_SEGMENT_PATTERN.matcher(rule);
        int pos = 0;
        while (m.find()) {
            if (m.start() > pos) {
                String plain = rule.substring(pos, m.start()).trim();
                if (plain.length() > 0) result = evalSegmentPlainString(body, baseUrl, plain, jsonRoot, result);
            }
            String code = m.group(1) != null ? m.group(1) : m.group(2);
            result = ReadJs.eval(code, result, baseUrl, body == null ? "" : body);
            pos = m.end();
        }
        if (pos < rule.length()) {
            String plain = rule.substring(pos).trim();
            if (plain.length() > 0) result = evalSegmentPlainString(body, baseUrl, plain, jsonRoot, result);
        }
        return jsResultToString(result);
    }

    /** JS 分段里的普通段：对上一段的结果求值（allowJsSegments=false，避免再切段自递归）。 */
    private static Object evalSegmentPlainString(String body, String baseUrl, String plain, Object jsonRoot, Object result) throws Exception {
        if (result instanceof Element) {
            return evalStringInner(body, baseUrl, plain, jsonRoot, (Element) result, false);
        }
        if (result instanceof String) {
            String s = (String) result;
            Object jr = jsonRoot;
            if (ReadEngine.isJson(s)) {
                try { jr = ReadEngine.parseJson(s); } catch (Throwable ignored) { }
            }
            return evalStringInner(s, baseUrl, plain, jr, null, false);
        }
        return evalStringInner(body, baseUrl, plain, result, null, false);
    }

    private static List<Object> evalJsSegmentsList(String body, String baseUrl, String rule, Object jsonRoot) throws Exception {
        Object result = body;
        Matcher m = JS_SEGMENT_PATTERN.matcher(rule);
        int pos = 0;
        while (m.find()) {
            if (m.start() > pos) {
                String plain = rule.substring(pos, m.start()).trim();
                if (plain.length() > 0) result = evalSegmentPlainList(body, baseUrl, plain, jsonRoot, result);
            }
            String code = m.group(1) != null ? m.group(1) : m.group(2);
            result = ReadJs.eval(code, result, baseUrl, body == null ? "" : body);
            pos = m.end();
        }
        if (pos < rule.length()) {
            String plain = rule.substring(pos).trim();
            if (plain.length() > 0) result = evalSegmentPlainList(body, baseUrl, plain, jsonRoot, result);
        }
        return toListResult(result);
    }

    private static Object evalSegmentPlainList(String body, String baseUrl, String plain, Object jsonRoot, Object result) throws Exception {
        if (result instanceof String) {
            String s = (String) result;
            Object jr = jsonRoot;
            if (ReadEngine.isJson(s)) {
                try { jr = ReadEngine.parseJson(s); } catch (Throwable ignored) { }
            }
            return evalListInner(s, baseUrl, plain, jr, false);
        }
        if (result instanceof List) {
            // 元素/对象列表：拼成字符串再按规则取
            StringBuilder sb = new StringBuilder();
            List<?> list = (List<?>) result;
            for (int i = 0; i < list.size(); i++) {
                Object o = list.get(i);
                if (i > 0) sb.append("\n");
                sb.append(o instanceof Element ? ((Element) o).outerHtml() : String.valueOf(o));
            }
            return evalListInner(sb.toString(), baseUrl, plain, jsonRoot, false);
        }
        return evalListInner(body, baseUrl, plain, result, false);
    }

    /** JS 分段的最终结果转列表（Legado getStringList：String 按 "\n" 切，List 直接取）。 */
    private static List<Object> toListResult(Object result) {
        List<Object> out = new ArrayList<Object>();
        if (result == null) return out;
        if (result instanceof List) {
            out.addAll((List<?>) result);
            return out;
        }
        String s = jsResultToString(result);
        if (s.length() == 0) return out;
        for (String line : s.split("\n")) {
            if (line.length() > 0) out.add(line);
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------
    // A12：正文 replaceRegex 的规则求值语义（供 ReadEngine.content 接线，本批只提供方法）
    // ---------------------------------------------------------------------------------------------

    /** 正文 replaceRegex：按 Legado BookContent.analyzeContent 的语义执行。
     *  调用前先逐行 trim；在线 TXT（indentTxt=true）再逐行加 "　　" 缩进；然后把
     *  replaceRegex 当成一条规则，对全文调一次 evalString 求值（可含 {{}} /
     *  @get: / ## / JS）。
     *  兼容：现存书源的 replaceRegex 大多是旧格式（每行 "正则##替换"，不以 ## 开头，
     *  也不含 {{}}/@get:/JS），那种仍走旧的 applyReplace 逐行替换，不会被新语义
     *  破坏；Legado 格式（以 ## 开头，如 "##正则##替换"，或含 {{}}/@get:/@js:/
     *  <js>）才走规则求值。
     *  安全：规则求值返回空（求值失败）时回退到旧 applyReplace；仍为空则返回
     *  trim/缩进后的原文——绝不把整章正文抹成空串。
     *  baseUrl 为 JS 绑定用（可传 ""）；正文不做 HTML 实体反转义（Legado unescape=false）。
     *
     * 引擎批次接线（ReadEngine.content，约 1040 行附近）：
     *   String result = ReadRule.applyContentReplace(all.toString().trim(), replaceRegex, isOnlineTxt);
     * 替换现有：
     *   String result = ReadRule.applyReplace(all.toString().trim(), replaceRegex);
     * 其中 isOnlineTxt 由引擎判断（在线 TXT 章节为 true，普通 HTML 章节为 false；
     * 如何判断在线 TXT 由引擎批次定，本方法只负责“为 true 时逐行加缩进”）。
     * 注意：接线后 evalHtml 改动（多命中拼接）已生效，正文规则选中多个 <p>
     * 时不再只取第一段；content() 里的 firstChainSegment 兜底逻辑不用改。 */
    public static String applyContentReplace(String content, String replaceRegex, boolean indentTxt) {
        return applyContentReplace(content, replaceRegex, indentTxt, "");
    }

    public static String applyContentReplace(String content, String replaceRegex, boolean indentTxt, String baseUrl) {
        if (content == null) return "";
        // 先逐行 trim（Legado analyzeContent）
        String[] lines = content.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append("\n");
            String line = lines[i].trim();
            if (indentTxt && line.length() > 0) sb.append("\u3000\u3000"); // 在线 TXT：逐行加 "　　" 缩进
            sb.append(line);
        }
        String text = sb.toString();
        if (replaceRegex == null || replaceRegex.trim().length() == 0) return text;
        String rr = replaceRegex.trim();
        boolean ruleStyle = rr.startsWith("##")
                || rr.contains("{{") || rr.toLowerCase().contains("@get:")
                || rr.toLowerCase().contains("@js:") || rr.toLowerCase().contains("<js>");
        if (!ruleStyle) {
            return applyReplace(text, replaceRegex);
        }
        try {
            String r = evalStringInner(text, baseUrl, rr, null, null, true);
            if (r != null && r.length() > 0) return r;
        } catch (Throwable t) {
            log("native reading content replace fail rule=" + snippet(rr) + " err=" + t);
        }
        String fallback = applyReplace(text, replaceRegex);
        return fallback.length() > 0 ? fallback : text;
    }

    /** 替换规则：每行 "正则##替换"，按顺序应用。
     *  §3 A18：替换文本以 @js: 开头时，对每一个正则匹配调一次
     *  ReadJs.evalReplaceJs(js, matcher.group(), book, chapter)（result 绑当前匹配串，
     *  java 绑轻量 RegexJsBridge）；某次 JS 失败时保留原匹配串继续，不中断整段替换。
     *  旧签名没有 book/chapter：委托到新重载，book/chapter 为空时从当前 ReadJs
     *  上下文里取（content() 流程里上下文有 book/chapter；取不到就是 null，
     *  evalReplaceJs 本身容忍 null）。 */
    public static String applyReplace(String text, String replaceRegex) {
        return applyReplace(text, replaceRegex, null, null);
    }

    public static String applyReplace(String text, String replaceRegex, ReadBook book, ReadBook.ReadChapter chapter) {
        if (text == null || replaceRegex == null || replaceRegex.trim().length() == 0) return text;
        if (book == null && chapter == null) {
            try {
                ReadJs.JsContext ctx = ReadJs.context();
                if (ctx != null) {
                    if (book == null) book = ctx.book;
                    if (chapter == null) chapter = ctx.chapter;
                }
            } catch (Throwable ignored) {
            }
        }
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
                if (startsWithIgnoreCase(rep.trim(), "@js:")) {
                    out = applyReplaceJs(out, kv[0], rep.trim().substring(4), book, chapter);
                } else {
                    out = out.replaceAll(kv[0], Matcher.quoteReplacement(rep));
                }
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

    /** @js: 替换：对正则的每一个匹配调一次 JS，返回值替换该匹配串；JS 失败保留原串继续。 */
    private static String applyReplaceJs(String text, String regex, String js, ReadBook book, ReadBook.ReadChapter chapter) {
        Matcher m;
        try {
            m = Pattern.compile(regex).matcher(text);
        } catch (Throwable t) {
            return text;
        }
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String matched = m.group();
            String v = matched;
            try {
                String r = ReadJs.evalReplaceJs(js, matched, book, chapter);
                if (r != null) v = r;
            } catch (Throwable t) {
                log("native reading replace js fail js=" + snippet(js) + " match=" + snippet(matched) + " err=" + t);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return sb.toString();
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
