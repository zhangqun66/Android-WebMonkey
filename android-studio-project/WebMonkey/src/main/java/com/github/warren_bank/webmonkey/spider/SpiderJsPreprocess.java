package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SpiderJsPreprocess：fix23-js —— 新版（FongMi 新运行时）JS 蜘蛛预处理。
 *
 * 背景（2026-12-01，game_live 样例：斗鱼/虎牙/YY 直播，type 3）：
 * 新版 JS 蜘蛛用的是新运行时接口：全局 `net`（json/http/map/cached/
 * openStream/stream/sleep/connect/clearCache）、全局 `js.eval`、ES module
 * `import`、以及 `export default function()` 返回 {init, home, homeVod,
 * category, detail, search, play, proxy, danmaku}。而实际跑脚本的是 jar
 * 里的 JsExternalSpider（sojar.jar，QuickJS），它只提供 classic 接口：
 * http/local/pdfa/pdfh/md5/sha/base64/aes/console；它会把 `import` 行
 * 直接丢掉（prepareScript）、把 `export default` 转成 __biz_export。
 * 所以新版 JS 在 jar 里跑不起来：import 的同目录 helper（subscribe、
 * flvStream、createYyFlvNormalizer）全是 undefined，net/js/crypto/
 * TextEncoder 也全都不存在。
 *
 * 约束（已核实，见 APPLY 文档）：
 * 1. jar 里的 JsExternalSpider 不能改（sojar.jar 是编译好的、混淆过的，
 *    我们不重编 jar）。宿主能干预的唯一位置是 SiteApi.getSpider 交给
 *    jar 的那个文件路径：.js 站点的 ext 就是解析后的绝对路径。
 * 2. 所以这里的做法是“预处理”：宿主在交出路径之前，把新版 .js 文件
 *    展开成一个自包含的 classic 兼容文件（ES import 内联 + 前面贴上
 *    spider-js-net-shim.js），再把展开后的路径交给 jar。jar 原有的
 *    prepareScript（export default -> __biz_export）和
 *    home/homeVod/category/detail/search/play/proxy 调用约定都不用动，
 *    classic JS 源（不含 import/net./js.eval 的）原样通过、不预处理。
 * 3. 预处理失败时一律回退到原始路径（fail-open），绝不比原来更差。
 *
 * 处理步骤（preprocess）：
 *  a. 读入口 .js，isNewStyle 判定（见下）。
 *  b. 读 asset spider-js-net-shim.js（net/js/crypto/TextEncoder/
 *     定时器桩/getProxyUrl(dict)/getDanmakuUrl/htmlQuery），贴在最前面。
 *  c. 递归内联 ES import：import {a, b as c} / import def / import def,
 *     {a} / import * as ns / import "./x.js"，按相对路径找同目录文件，
 *     同一个文件只内联一次（ES module 单例语义），循环引用靠 inlined
 *     集合截断。helper 里的 `export ` 前缀去掉（export default function
 *     NAME -> function NAME；export default <表达式> -> 记名变量），
 *     入口文件的 export default 留给 jar 的 prepareScript 处理。
 *  d. 写到 <filesDir>/spider-js-preprocessed/<sha1(源路径)>-<mtime>-<size>.js，
 *     同源旧文件清掉；返回展开后的路径。
 *
 * 不在本轮（见 APPLY 文档）：
 *  - net.openStream / net.stream / net.connect 只是 shim 里的桩（抛错），
 *    它们要 9978 本地代理服务 + 流式 proxyLocal，那是大工程单独立项。
 *    所以 game_live 的直播播放（斗鱼/虎牙/YY 全走 getProxyUrl -> proxy）
 *    在本轮之后仍然播不了；浏览（home/category/detail/search）和斗鱼
 *    回看（直接 m3u8）可以。
 *  - JsServer（8083，csp_PY 聚合）走的不是 SiteApi.getSpider，聚合里
 *    的新版 JS 不在本轮覆盖范围；只覆盖直接 type 3 的 .js 站点。
 *
 * fix24-js（2026-12-01，独播库样例：最新写法 class 蜘蛛）：
 * 迁移文档说的下一版写法是 `export default class X extends Spider`
 * + 方法名 homeContent/categoryContent/... + 资源挂在 this 上
 * （this.net / this.local / this.js / this.dialog / this.siteKey）。
 * jar 的 JsExternalSpider 只认 factory 形式（export default function
 * 返回 {init, home, homeVod, category, detail, search, play, ...}），
 * 所以这里在内联之后再加一步转译（transpileClass）：把 class 转成
 * factory 函数——方法名映射、this 绑到一个 self 对象（net/local/js/
 * dialog/siteKey/proxyUrl/danmakuUrl 都挂在 self 上）、每个方法都
 * .bind(self)（这样 this.detailItem 传给 net.map 时 this 不丢）、
 * constructor 体用 .call(self) 跑、class 里没有的 init 补一个空操作。
 * 转译遇到不支持的语法（#私有成员、get/set、static、方法体里用 super、
 * 字段/方法名撞上资源名）一律返回 null，preprocess 回退到原始路径
 * （fail-open，不比原来更差）。factory 形式（game_live.js）不受影响。
 * `import {...} from "catvod"` 在 handleImport 里特殊处理：解析成
 * shim 全局的绑定（net -> globalThis.net 等；Spider 不绑定，class
 * 转译后不再引用它）。
 */
public class SpiderJsPreprocess {

    private static final String TAG = "SpiderJsPreprocess";

    private static final String SHIM_ASSET = "spider-js-net-shim.js";
    private static final String OUT_DIR = "spider-js-preprocessed";

    // ---- 新版判定（启发式；classic CatVod JS 不用这些） ----
    private static final Pattern IMPORT_LINE = Pattern.compile("^\\s*import\\s", Pattern.MULTILINE);
    private static final Pattern EXPORT_DEFAULT = Pattern.compile("^\\s*export\\s+default\\b", Pattern.MULTILINE);
    private static final Pattern NET_CALL = Pattern.compile("\\bnet\\.(json|http|map|cached|req|sleep|openStream|stream|connect|clearCache)\\b");
    private static final Pattern JS_EVAL = Pattern.compile("\\bjs\\.eval\\s*\\(");

    // import 语句解析
    private static final Pattern FROM_MODULE = Pattern.compile("from\\s+[\"']([^\"']+)[\"']");
    private static final Pattern SIDE_EFFECT_IMPORT = Pattern.compile("^\\s*import\\s+[\"']([^\"']+)[\"']");
    private static final Pattern IMPORT_CLAUSE = Pattern.compile("^\\s*import\\s+(.*?)\\s+from\\s+[\"'][^\"']+[\"']", Pattern.DOTALL);

    /**
     * 预处理一个 .js 站点文件。返回交给 jar 的 JsExternalSpider 的路径：
     * 新版文件返回展开后的文件路径；classic 文件或任何失败返回原始路径。
     */
    public static String preprocess(Context context, String jsPath) {
        if (context == null || jsPath == null || jsPath.isEmpty()) return jsPath;
        File entry = new File(jsPath);
        if (!entry.isFile()) return jsPath;
        String source;
        try {
            source = readFile(entry);
        } catch (Throwable t) {
            return jsPath;
        }
        if (!isNewStyle(source)) return jsPath;
        try {
            String shim = readAsset(context, SHIM_ASSET);
            if (shim == null || shim.isEmpty()) {
                SpiderLog.log("native js preprocess shim asset missing, skip " + jsPath);
                return jsPath;
            }
            Set<String> inlined = new HashSet<String>();
            Map<String, Map<String, String>> exportsByPath = new HashMap<String, Map<String, String>>();
            int[] defaultCounter = new int[]{0};
            String body = inlineFile(entry, source, true, inlined, exportsByPath, defaultCounter);
            // fix24-js：class 写法（export default class X extends Spider）
            // 转译成 jar 认得的 factory 形式；转译失败回退到原始路径。
            if (isClassStyle(body)) {
                String transpiled = transpileClass(body);
                if (transpiled == null) {
                    SpiderLog.log("native js class transpile unsupported, using original " + jsPath);
                    return jsPath;
                }
                body = transpiled;
                SpiderLog.log("native js class transpiled " + jsPath);
            }
            StringBuilder out = new StringBuilder(shim.length() + body.length() + 256);
            out.append(shim);
            out.append("\n/* ---- spider-js-preprocess: expanded from ").append(jsPath).append(" ---- */\n");
            out.append(body);
            String outPath = outFilePath(context, entry);
            writeFile(new File(outPath), out.toString());
            SpiderLog.log("native js preprocessed " + jsPath + " -> " + outPath + " (" + out.length() + " chars)");
            return outPath;
        } catch (Throwable t) {
            SpiderLog.log("native js preprocess failed, using original " + jsPath + " : " + t);
            return jsPath;
        }
    }

    /** 新版判定：含 ES import，或 export default，或 net./js.eval 调用。 */
    static boolean isNewStyle(String source) {
        if (source == null || source.isEmpty()) return false;
        if (IMPORT_LINE.matcher(source).find()) return true;
        if (EXPORT_DEFAULT.matcher(source).find()) return true;
        if (NET_CALL.matcher(source).find()) return true;
        if (JS_EVAL.matcher(source).find()) return true;
        return false;
    }

    // ==================== fix24-js: class -> factory 转译 ====================

    /** Class 写法判定：`export default class ...`（在字符串/注释里出现的不算）。 */
    static boolean isClassStyle(String source) {
        if (source == null || source.isEmpty()) return false;
        String stripped = stripLiterals(source);
        return Pattern.compile("export\\s+default\\s+class\\b").matcher(stripped).find();
    }

    /** class 方法名 -> factory 返回对象的方法名；null 表示只是 self 上的辅助方法，不进返回对象。 */
    private static String factoryName(String classMethod) {
        if ("homeContent".equals(classMethod)) return "home";
        if ("homeVideoContent".equals(classMethod)) return "homeVod";
        if ("categoryContent".equals(classMethod)) return "category";
        if ("detailContent".equals(classMethod)) return "detail";
        if ("searchContent".equals(classMethod)) return "search";
        if ("playerContent".equals(classMethod)) return "play";
        if ("liveContent".equals(classMethod)) return "live";
        if ("proxy".equals(classMethod)) return "proxy";
        if ("danmaku".equals(classMethod)) return "danmaku";
        if ("action".equals(classMethod)) return "action";
        if ("destroy".equals(classMethod)) return "destroy";
        if ("init".equals(classMethod)) return "init";
        return null;
    }

    /** self 上挂的资源名；class 的字段/方法撞上这些名字会盖掉资源，转译直接失败（fail-open）。 */
    private static boolean isResourceName(String name) {
        return "net".equals(name) || "local".equals(name) || "js".equals(name)
                || "dialog".equals(name) || "siteKey".equals(name)
                || "proxyUrl".equals(name) || "danmakuUrl".equals(name);
    }

    /** class 的一个成员：方法 / constructor / 字段。body 含外层花括号；params 不含括号。 */
    private static class JsMember {
        String kind;       // "method" | "constructor" | "field"
        String name;
        boolean async;
        boolean generator;
        String params;     // 方法/constructor 的参数表文本
        String body;       // 方法/constructor 的体（含外层 {}）
        String init;       // 字段初始化器文本（不含结尾 ;），无初始化器为 null
    }

    private static class ClassParseResult {
        java.util.List<JsMember> members = new java.util.ArrayList<JsMember>();
        int classEnd;      // class 右花括号之后的位置
    }

    /**
     * 把 class 写法的文件转译成 factory 形式。
     * 返回新源码；class 用了不支持的语法时返回 null（调用方 fail-open，回原始路径）。
     * 不支持：#私有成员、get/set 访问器、static 成员、方法体里用 super、
     * 字段/方法名撞上资源名（net/local/js/dialog/siteKey/proxyUrl/danmakuUrl）、
     * constructor 里除 super(...) 调用外的 super 用法、extends 后面不是简单名字。
     */
    static String transpileClass(String source) {
        if (source == null || source.isEmpty()) return null;
        String stripped = stripLiterals(source);
        Matcher m = Pattern.compile("export\\s+default\\s+class\\b").matcher(stripped);
        if (!m.find()) return null;
        int declStart = m.start();
        int i = skipWsComments(source, m.end());
        // 可选的类名——但如果下一个词就是 extends，说明是匿名 class（export
        // default class extends Spider），不能把 extends 当成类名吃掉。
        if (i < source.length() && isIdentStart(source.charAt(i)) && !matchWord(source, i, "extends")) {
            while (i < source.length() && isIdentChar(source.charAt(i))) i++;
            i = skipWsComments(source, i);
        }
        // 可选的 extends 子句：只接受简单名字（Spider、a.b.C 这类）
        if (matchWord(source, i, "extends")) {
            i = skipWsComments(source, i + 7);
            while (i < source.length()) {
                char c = source.charAt(i);
                if (c == '{') break;
                if (isIdentChar(c) || c == '.') { i++; continue; }
                i = skipWsComments(source, i);
                if (i < source.length() && source.charAt(i) == '{') break;
                return null; // extends 后面不是简单名字
            }
        }
        if (i >= source.length() || source.charAt(i) != '{') return null;
        ClassParseResult parsed = parseClassBody(source, i + 1);
        if (parsed == null) return null;

        String ctorBody = null;
        String ctorParams = "";
        java.util.List<JsMember> methods = new java.util.ArrayList<JsMember>();
        java.util.List<JsMember> fields = new java.util.ArrayList<JsMember>();
        for (JsMember member : parsed.members) {
            if (isResourceName(member.name)) return null; // 撞上资源名
            if ("constructor".equals(member.kind)) {
                if (ctorBody != null) return null;
                ctorParams = member.params;
                String body = stripSuperCalls(member.body);
                if (body == null) return null; // constructor 里有 super.x 这类用法
                ctorBody = body;
            } else if ("method".equals(member.kind)) {
                if (containsSuper(member.body)) return null; // 方法体里用 super
                methods.add(member);
            } else {
                if (member.init != null && containsSuper(member.init)) return null;
                fields.add(member);
            }
        }

        StringBuilder out = new StringBuilder(source.length() + 1024);
        out.append(source.substring(0, declStart));
        out.append("export default function() {\n");
        out.append("    /* spider-js-preprocess fix24-js: class transpiled to factory form */\n");
        out.append("    var self = {\n");
        out.append("        net: globalThis.net,\n");
        out.append("        local: globalThis.__zakaLocal,\n");
        out.append("        js: globalThis.js,\n");
        out.append("        dialog: globalThis.__zakaDialog,\n");
        out.append("        siteKey: \"\",\n");
        out.append("        proxyUrl: globalThis.getProxyUrl,\n");
        out.append("        danmakuUrl: globalThis.getDanmakuUrl\n");
        out.append("    };\n");
        // 方法：挂在 self 上
        for (JsMember method : methods) {
            out.append("    self.").append(method.name).append(" = ");
            if (method.async) out.append("async ");
            if (method.generator) out.append("function*");
            else out.append("function");
            out.append("(").append(method.params).append(") ").append(method.body).append(";\n");
        }
        // 字段：先于 constructor 体初始化（class 字段语义）；用 IIFE 包一层，
        // 让初始化器里的 this 指向 self（对象字面量里 this 不对，所以不用字面量写法）。
        for (JsMember field : fields) {
            if (field.init != null) {
                out.append("    self.").append(field.name).append(" = (function() { return (")
                   .append(field.init).append("); }).call(self);\n");
            }
        }
        // constructor 体：this 就是 self（base Spider 的 constructor 是空操作，
        // 里面的 super(...) 调用在 stripSuperCalls 里已经去掉）。
        if (ctorBody != null) {
            out.append("    (function(").append(ctorParams).append(") ").append(ctorBody).append(").call(self);\n");
        }
        // 绑定：每个方法都 .bind(self)，这样 this.detailItem 传给 net.map 时 this 不丢。
        for (JsMember method : methods) {
            out.append("    self.").append(method.name).append(" = self.").append(method.name).append(".bind(self);\n");
        }
        // 返回对象：只放 class 里有的方法（init 没有时补一个空操作，jar 调 init 不会炸）。
        out.append("    return {\n");
        boolean hasInit = false;
        for (JsMember method : methods) {
            if ("init".equals(method.name)) { hasInit = true; break; }
        }
        if (hasInit) {
            out.append("        init: function() { return self.init.apply(self, arguments); },\n");
        } else {
            out.append("        init: function(ext) {},\n");
        }
        for (JsMember method : methods) {
            String fname = factoryName(method.name);
            if (fname == null || "init".equals(fname)) continue;
            out.append("        ").append(fname).append(": function() { return self.")
               .append(method.name).append(".apply(self, arguments); },\n");
        }
        out.append("    };\n");
        out.append("}");
        out.append(source.substring(parsed.classEnd));
        return out.toString();
    }

    /**
     * 解析 class 体（bodyStart 是左花括号之后的位置）。
     * 返回成员列表 + class 右花括号之后的位置；遇到不支持的语法返回 null。
     */
    private static ClassParseResult parseClassBody(String s, int bodyStart) {
        ClassParseResult result = new ClassParseResult();
        int n = s.length();
        int i = skipWsComments(s, bodyStart);
        while (i < n) {
            i = skipWsComments(s, i);
            if (i >= n) return null; // class 没闭合
            char c = s.charAt(i);
            if (c == '}') {
                result.classEnd = i + 1;
                return result;
            }
            if (c == ';') { i++; continue; }
            if (c == '#') return null; // #私有成员：不支持
            boolean async = false;
            if (matchWord(s, i, "async")) {
                int after = skipWsComments(s, i + 5);
                if (after < n && (isIdentStart(s.charAt(after)) || s.charAt(after) == '*')) {
                    async = true;
                    i = after;
                }
            }
            boolean generator = false;
            if (i < n && s.charAt(i) == '*') {
                generator = true;
                i = skipWsComments(s, i + 1);
            }
            if (i >= n || !isIdentStart(s.charAt(i))) return null;
            int nameStart = i;
            while (i < n && isIdentChar(s.charAt(i))) i++;
            String name = s.substring(nameStart, i);
            int afterName = skipWsComments(s, i);
            if ("static".equals(name) && (afterName >= n || s.charAt(afterName) != '(')) return null; // static 成员/块
            if (("get".equals(name) || "set".equals(name)) && afterName < n && isIdentStart(s.charAt(afterName))) {
                return null; // get/set 访问器
            }
            i = afterName;
            if (i < n && s.charAt(i) == '(') {
                // 方法（或 constructor）
                int closeParen = findMatching(s, i, '(', ')');
                if (closeParen < 0) return null;
                String params = s.substring(i + 1, closeParen);
                int b = skipWsComments(s, closeParen + 1);
                if (b >= n || s.charAt(b) != '{') return null;
                int closeBrace = findMatching(s, b, '{', '}');
                if (closeBrace < 0) return null;
                JsMember member = new JsMember();
                member.kind = "constructor".equals(name) ? "constructor" : "method";
                member.name = name;
                member.async = async;
                member.generator = generator;
                member.params = params;
                member.body = s.substring(b, closeBrace + 1);
                result.members.add(member);
                i = closeBrace + 1;
                continue;
            }
            if (i < n && (s.charAt(i) == '=' || s.charAt(i) == ';')) {
                // 字段
                JsMember member = new JsMember();
                member.kind = "field";
                member.name = name;
                if (s.charAt(i) == '=') {
                    int semi = findFieldEnd(s, i + 1);
                    if (semi < 0) return null;
                    member.init = s.substring(i + 1, semi).trim();
                    i = semi + 1;
                } else {
                    member.init = null;
                    i = i + 1;
                }
                result.members.add(member);
                continue;
            }
            return null; // 解析不出的成员
        }
        return null;
    }

    /** 字段初始化器结尾的 `;`（括号/花括号嵌套内不算）。-1 表示没找到。 */
    private static int findFieldEnd(String s, int start) {
        int n = s.length();
        int depthParen = 0, depthBracket = 0, depthBrace = 0;
        int i = start;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int e = skipString(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '`') {
                int e = skipTemplate(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) return -1;
                i = end + 2;
                continue;
            }
            if (c == '/' && isRegexStart(s, i)) {
                int e = skipRegex(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '(') depthParen++;
            else if (c == ')') depthParen--;
            else if (c == '[') depthBracket++;
            else if (c == ']') depthBracket--;
            else if (c == '{') depthBrace++;
            else if (c == '}') depthBrace--;
            else if (c == ';' && depthParen == 0 && depthBracket == 0 && depthBrace == 0) return i;
            i++;
        }
        return -1;
    }

    /** 代码里（字符串/注释/正则之外）有没有出现 `super` 这个词。 */
    private static boolean containsSuper(String code) {
        if (code == null) return false;
        String stripped = stripLiterals(code);
        return Pattern.compile("\\bsuper\\b").matcher(stripped).find();
    }

    /**
     * 去掉 constructor 体里的 `super(...)` 调用（base Spider 的 constructor
     * 是空操作）。返回去掉后的体；如果还有别的 super 用法（super.x）返回 null。
     */
    private static String stripSuperCalls(String body) {
        String cur = body;
        while (true) {
            String stripped = stripLiterals(cur);
            Matcher m = Pattern.compile("\\bsuper\\b").matcher(stripped);
            if (!m.find()) return cur;
            int at = m.start();
            int after = skipWsComments(cur, m.end());
            if (after >= cur.length() || cur.charAt(after) != '(') return null;
            int close = findMatching(cur, after, '(', ')');
            if (close < 0) return null;
            int end = close + 1;
            int e2 = skipWsComments(cur, end);
            if (e2 < cur.length() && cur.charAt(e2) == ';') end = e2 + 1;
            cur = cur.substring(0, at) + cur.substring(end);
        }
    }

    /**
     * 把字符串字面量、模板字面量、注释和正则字面量的内容换成空格（长度不变，
     * 下标对齐），供关键字扫描用。模板里 ${...} 的代码也一并抹掉——
     * super 写在 ${} 里的情况极罕见，漏检可以接受；但字符串里的 "super"
     * 绝不能误报。
     */
    private static String stripLiterals(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int e = skipString(s, i);
                if (e < 0) { out.append(s.substring(i)); break; }
                for (int k = i; k < e; k++) out.append(' ');
                i = e;
                continue;
            }
            if (c == '`') {
                int e = skipTemplate(s, i);
                if (e < 0) { out.append(s.substring(i)); break; }
                for (int k = i; k < e; k++) out.append(' ');
                i = e;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                int e = i + 2;
                while (e < n && s.charAt(e) != '\n') e++;
                for (int k = i; k < e; k++) out.append(' ');
                i = e;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int e = s.indexOf("*/", i + 2);
                if (e < 0) e = n; else e += 2;
                for (int k = i; k < e; k++) out.append(' ');
                i = e;
                continue;
            }
            if (c == '/' && isRegexStart(s, i)) {
                int e = skipRegex(s, i);
                if (e < 0) { out.append(c); i++; continue; }
                for (int k = i; k < e; k++) out.append(' ');
                i = e;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /** 跳过空白和注释，返回新下标。 */
    private static int skipWsComments(String s, int i) {
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B') { i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) return n;
                i = end + 2;
                continue;
            }
            break;
        }
        return i;
    }

    /** 字符串字面量（' 或 " 开头）之后的位置；未闭合返回 -1。 */
    private static int skipString(String s, int i) {
        char q = s.charAt(i); // 开头的引号，闭合必须是同一个
        int n = s.length();
        i++;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == q) return i + 1;
            if (c == '\n') return -1;
            i++;
        }
        return -1;
    }

    /** 模板字面量（` 开头）之后的位置；未闭合返回 -1。${...} 按表达式扫描。 */
    private static int skipTemplate(String s, int i) {
        int n = s.length();
        i++;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == '`') return i + 1;
            if (c == '$' && i + 1 < n && s.charAt(i + 1) == '{') {
                int end = skipTemplateExpr(s, i + 2);
                if (end < 0) return -1;
                i = end;
                continue;
            }
            i++;
        }
        return -1;
    }

    /** ${...} 内部：扫到与之配对的 } 之后的位置；失败返回 -1。 */
    private static int skipTemplateExpr(String s, int i) {
        int n = s.length();
        int depth = 1;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int e = skipString(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '`') {
                int e = skipTemplate(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) return -1;
                i = end + 2;
                continue;
            }
            if (c == '/' && isRegexStart(s, i)) {
                int e = skipRegex(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i + 1;
            }
            i++;
        }
        return -1;
    }

    /** i 处的 / 是正则字面量的开头（而不是除法）吗？按前一个有效 token 启发式判断。 */
    private static boolean isRegexStart(String s, int i) {
        int j = i - 1;
        while (j >= 0) {
            char c = s.charAt(j);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') { j--; continue; }
            break;
        }
        if (j < 0) return true;
        char c = s.charAt(j);
        if (c == '(' || c == ',' || c == '=' || c == ':' || c == '[' || c == '!' || c == '&'
                || c == '|' || c == '?' || c == '{' || c == '}' || c == ';'
                || c == '+' || c == '-' || c == '*' || c == '%' || c == '<' || c == '>'
                || c == '^' || c == '~') return true;
        if (isIdentChar(c)) {
            int start = j;
            while (start >= 0 && isIdentChar(s.charAt(start))) start--;
            String word = s.substring(start + 1, j + 1);
            return "return".equals(word) || "typeof".equals(word) || "case".equals(word)
                    || "delete".equals(word) || "void".equals(word) || "in".equals(word)
                    || "of".equals(word) || "instanceof".equals(word) || "new".equals(word)
                    || "yield".equals(word) || "await".equals(word) || "throw".equals(word)
                    || "else".equals(word) || "do".equals(word);
        }
        return false;
    }

    /** 正则字面量（/ 开头）之后的位置（含 flags）；失败返回 -1。 */
    private static int skipRegex(String s, int i) {
        int n = s.length();
        i++;
        boolean inClass = false;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == '\n') return -1;
            if (c == '[') inClass = true;
            else if (c == ']') inClass = false;
            else if (c == '/' && !inClass) {
                i++;
                while (i < n && isIdentChar(s.charAt(i))) i++;
                return i;
            }
            i++;
        }
        return -1;
    }

    /**
     * openIdx 处的开括号（{ 或 (）所配对的右括号位置；失败返回 -1。
     * 字符串/模板/注释/正则都跳过。
     */
    private static int findMatching(String s, int openIdx, char open, char close) {
        int n = s.length();
        int depth = 0;
        int i = openIdx;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int e = skipString(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '`') {
                int e = skipTemplate(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) return -1;
                i = end + 2;
                continue;
            }
            if (c == '/' && isRegexStart(s, i)) {
                int e = skipRegex(s, i);
                if (e < 0) return -1;
                i = e;
                continue;
            }
            if (c == open) depth++;
            else if (c == close) {
                depth--;
                if (depth == 0) return i;
            }
            i++;
        }
        return -1;
    }

    /** s 从 i 起是不是单词 word（后面不能紧跟标识符字符）。 */
    private static boolean matchWord(String s, int i, String word) {
        if (i + word.length() > s.length()) return false;
        if (!s.startsWith(word, i)) return false;
        int after = i + word.length();
        return after >= s.length() || !isIdentChar(s.charAt(after));
    }

    private static boolean isIdentStart(char c) {
        return c == '_' || c == '$' || Character.isJavaIdentifierStart(c);
    }

    private static boolean isIdentChar(char c) {
        return c == '_' || c == '$' || Character.isJavaIdentifierPart(c);
    }

    // ==================== 内联 ====================

    /**
     * 处理一个文件的全部行：内联它的 import；helper 文件去掉 `export ` 前缀，
     * 入口文件（isEntry）的 export 留给 jar 的 prepareScript。
     * 返回处理后的代码；同一个文件只内联一次（inlined 集合，返回 ""）。
     */
    private static String inlineFile(File file, String source, boolean isEntry,
                                     Set<String> inlined,
                                     Map<String, Map<String, String>> exportsByPath,
                                     int[] defaultCounter) throws IOException {
        String canonical = file.getCanonicalPath();
        if (inlined.contains(canonical)) return "";
        inlined.add(canonical);
        File dir = file.getParentFile();
        Map<String, String> exports = new HashMap<String, String>();
        exportsByPath.put(canonical, exports);

        String[] lines = source.split("\n", -1);
        StringBuilder out = new StringBuilder(source.length() + 128);
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            // --- import 语句（可能跨多行） ---
            if (trimmed.startsWith("import ") || trimmed.startsWith("import{") || trimmed.equals("import")) {
                StringBuilder stmt = new StringBuilder(line);
                while (!isImportComplete(stmt.toString()) && i + 1 < lines.length) {
                    i++;
                    stmt.append("\n").append(lines[i]);
                }
                i++;
                out.append(handleImport(stmt.toString(), dir, inlined, exportsByPath, defaultCounter));
                continue;
            }

            // --- export ... from "..."（re-export）：内联那个模块，行本身丢掉 ---
            if (trimmed.startsWith("export ") && trimmed.contains(" from ")) {
                String mod = extractModulePath(trimmed);
                if (mod != null) {
                    File modFile = resolveModule(dir, mod);
                    if (modFile != null && modFile.isFile()) {
                        String code = inlineFile(modFile, readFile(modFile), false, inlined, exportsByPath, defaultCounter);
                        out.append("\n/* spider-js-preprocess: re-export inlined ").append(mod).append(" */\n");
                        out.append(code);
                        if (!isEntry) {
                            // helper 里 re-export 的名字也算本文件的导出
                            Map<String, String> modExports = exportsByPath.get(modFile.getCanonicalPath());
                            if (modExports != null) exports.putAll(modExports);
                            if (trimmed.startsWith("export * as ")) {
                                String ns = parseNamespaceName(trimmed);
                                if (ns != null) {
                                    out.append(namespaceBinding(ns, modExports));
                                    exports.put(ns, ns);
                                }
                            }
                        }
                    }
                }
                i++;
                continue;
            }

            // --- helper 文件：去掉 export 前缀（export default 特殊处理） ---
            if (!isEntry && (trimmed.startsWith("export ") || trimmed.startsWith("export{"))) {
                // export {a, b} 可能跨多行，先拼完整
                StringBuilder stmt = new StringBuilder(line);
                if (trimmed.startsWith("export {") && !trimmed.contains("}")) {
                    while (i + 1 < lines.length) {
                        i++;
                        stmt.append("\n").append(lines[i]);
                        if (lines[i].contains("}")) break;
                    }
                }
                i++;
                String processed = stripExport(stmt.toString(), exports, defaultCounter);
                if (processed != null && !processed.isEmpty()) out.append(processed).append("\n");
                continue;
            }

            out.append(line).append("\n");
            i++;
        }
        return out.toString();
    }

    /** import 语句是否已完整（已出现 from "模块" 或 side-effect 形式）。 */
    private static boolean isImportComplete(String stmt) {
        String t = stmt.trim();
        if (SIDE_EFFECT_IMPORT.matcher(t).find()) return true;
        Matcher m = FROM_MODULE.matcher(t);
        if (!m.find()) return false;
        String after = t.substring(m.end()).trim();
        return after.isEmpty() || after.equals(";");
    }

    /** 处理一条 import：内联模块文件 + 发出绑定（别名/default/namespace）。 */
    private static String handleImport(String stmt, File dir,
                                       Set<String> inlined,
                                       Map<String, Map<String, String>> exportsByPath,
                                       int[] defaultCounter) throws IOException {
        String modulePath = extractModulePath(stmt);
        if (modulePath == null) {
            return "\n/* spider-js-preprocess: unparsable import skipped: " + singleLine(stmt) + " */\n";
        }
        // fix24-js：`import {...} from "catvod"` 不是文件模块，解析成 shim 全局的绑定。
        // Spider 不绑定（入口 class 转译后不再引用它）；net/js/local/dialog/
        // proxyUrl/danmakuUrl 绑到 shim 提供的 globalThis.*。
        if ("catvod".equals(modulePath)) {
            return catvodBindings(stmt);
        }
        if (!modulePath.startsWith("./") && !modulePath.startsWith("../")) {
            return "\n/* spider-js-preprocess: bare import not resolved: " + modulePath + " */\n";
        }
        File modFile = resolveModule(dir, modulePath);
        if (modFile == null || !modFile.isFile()) {
            return "\n/* spider-js-preprocess: module not found: " + modulePath + " */\n";
        }
        String code = inlineFile(modFile, readFile(modFile), false, inlined, exportsByPath, defaultCounter);
        StringBuilder out = new StringBuilder();
        out.append("\n/* spider-js-preprocess: import from ").append(modulePath).append(" */\n");
        out.append(code);
        out.append(importBindings(stmt, modFile, exportsByPath));
        return out.toString();
    }

    /** 按 import 子句发出绑定。plain 命名导入不用绑定（名字已是顶层声明）。 */
    private static String importBindings(String stmt,
                                         File modFile,
                                         Map<String, Map<String, String>> exportsByPath) throws IOException {
        Matcher clauseMatcher = IMPORT_CLAUSE.matcher(stmt.trim());
        if (!clauseMatcher.find()) return ""; // side-effect import: 无绑定
        String clause = clauseMatcher.group(1).trim();
        if (clause.isEmpty()) return "";
        Map<String, String> modExports = exportsByPath.get(modFile.getCanonicalPath());
        if (modExports == null) modExports = new HashMap<String, String>();

        StringBuilder out = new StringBuilder();
        // namespace: import * as ns from "..."
        Matcher nsMatcher = Pattern.compile("^\\*\\s+as\\s+(\\w+)$").matcher(clause);
        if (nsMatcher.find()) {
            out.append(namespaceBinding(nsMatcher.group(1), modExports));
            return out.toString();
        }
        // default + named: import def, {a, b as c} from "..."
        String namedPart = null;
        String defaultName = null;
        Matcher mixed = Pattern.compile("^(\\w+)\\s*,\\s*\\{(.*)\\}$", Pattern.DOTALL).matcher(clause);
        if (mixed.find()) {
            defaultName = mixed.group(1);
            namedPart = mixed.group(2);
        } else if (clause.startsWith("{")) {
            Matcher named = Pattern.compile("^\\{(.*)\\}$", Pattern.DOTALL).matcher(clause);
            if (named.find()) namedPart = named.group(1);
        } else if (Pattern.compile("^\\w+$").matcher(clause).find()) {
            defaultName = clause;
        }
        if (defaultName != null) {
            String local = modExports.get("default");
            if (local != null) {
                out.append("var ").append(defaultName).append(" = ").append(local).append(";\n");
            } else {
                out.append("/* spider-js-preprocess: no default export for ").append(defaultName).append(" */\n");
            }
        }
        if (namedPart != null) {
            for (String item : namedPart.split(",")) {
                String it = item.trim();
                if (it.isEmpty()) continue;
                Matcher alias = Pattern.compile("^(\\w+)\\s+as\\s+(\\w+)$").matcher(it);
                if (alias.find()) {
                    out.append("var ").append(alias.group(2)).append(" = ").append(alias.group(1)).append(";\n");
                }
                // plain 名字不用绑定
            }
        }
        return out.toString();
    }

    /**
     * fix24-js：`import {...} from "catvod"` 的绑定。
     * catvod 模块不是文件，名字解析到 shim 提供的 globalThis.*：
     * net/js/local/dialog/proxyUrl/danmakuUrl；Spider 不绑定（入口 class
     * 转译后不再引用它）。未知名字只留注释（用到时会 ReferenceError）。
     */
    private static String catvodBindings(String stmt) {
        Matcher clauseMatcher = IMPORT_CLAUSE.matcher(stmt.trim());
        StringBuilder out = new StringBuilder();
        out.append("\n/* spider-js-preprocess: catvod import resolved to shim globals */\n");
        if (!clauseMatcher.find()) return out.toString(); // side-effect import：无绑定
        String clause = clauseMatcher.group(1).trim();
        if (clause.isEmpty()) return out.toString();
        Matcher nsMatcher = Pattern.compile("^\\*\\s+as\\s+(\\w+)$").matcher(clause);
        if (nsMatcher.find()) {
            out.append("var ").append(nsMatcher.group(1)).append(" = {net: globalThis.net, js: globalThis.js, local: globalThis.__zakaLocal, dialog: globalThis.__zakaDialog, proxyUrl: globalThis.getProxyUrl, danmakuUrl: globalThis.getDanmakuUrl};\n");
            return out.toString();
        }
        String namedPart = null;
        String defaultName = null;
        Matcher mixed = Pattern.compile("^(\\w+)\\s*,\\s*\\{(.*)\\}$", Pattern.DOTALL).matcher(clause);
        if (mixed.find()) {
            defaultName = mixed.group(1);
            namedPart = mixed.group(2);
        } else if (clause.startsWith("{")) {
            Matcher named = Pattern.compile("^\\{(.*)\\}$", Pattern.DOTALL).matcher(clause);
            if (named.find()) namedPart = named.group(1);
        } else if (Pattern.compile("^\\w+$").matcher(clause).find()) {
            defaultName = clause;
        }
        if (defaultName != null) {
            catvodBinding(out, defaultName, defaultName);
        }
        if (namedPart != null) {
            for (String item : namedPart.split(",")) {
                String it = item.trim();
                if (it.isEmpty()) continue;
                Matcher alias = Pattern.compile("^(\\w+)\\s+as\\s+(\\w+)$").matcher(it);
                if (alias.find()) {
                    catvodBinding(out, alias.group(1), alias.group(2));
                } else if (Pattern.compile("^\\w+$").matcher(it).find()) {
                    catvodBinding(out, it, it);
                }
            }
        }
        return out.toString();
    }

    /** 一个 catvod 导入名 -> shim 绑定；Spider 和未知名字只留注释。 */
    private static void catvodBinding(StringBuilder out, String exported, String local) {
        if ("Spider".equals(exported)) {
            out.append("/* catvod Spider import dropped (class is transpiled away) */\n");
            return;
        }
        String target = catvodTarget(exported);
        if (target == null) {
            out.append("/* catvod import '").append(exported).append("' has no shim binding */\n");
            return;
        }
        out.append("var ").append(local).append(" = ").append(target).append(";\n");
    }

    /** catvod 导出名 -> shim 全局；null 表示没有对应绑定。 */
    private static String catvodTarget(String name) {
        if ("net".equals(name)) return "globalThis.net";
        if ("js".equals(name)) return "globalThis.js";
        if ("local".equals(name)) return "globalThis.__zakaLocal";
        if ("dialog".equals(name)) return "globalThis.__zakaDialog";
        if ("proxyUrl".equals(name)) return "globalThis.getProxyUrl";
        if ("danmakuUrl".equals(name)) return "globalThis.getDanmakuUrl";
        return null;
    }

    /** var ns = {exported: local, ...}; */
    private static String namespaceBinding(String ns, Map<String, String> modExports) {
        StringBuilder out = new StringBuilder();
        out.append("var ").append(ns).append(" = {");
        boolean first = true;
        if (modExports != null) {
            for (Map.Entry<String, String> e : modExports.entrySet()) {
                if (!first) out.append(", ");
                first = false;
                out.append(e.getKey()).append(": ").append(e.getValue());
            }
        }
        out.append("};\n");
        return out.toString();
    }

    /**
     * helper 文件里去掉一行 export 前缀，并登记导出名 -> 本地名。
     * 返回处理后的行（null/空表示丢掉该行）。
     */
    private static String stripExport(String stmt, Map<String, String> exports, int[] defaultCounter) {
        String trimmed = stmt.trim();
        // export default function NAME(...) / export default class NAME
        Matcher defFunc = Pattern.compile("^export\\s+default\\s+(?:async\\s+)?function\\s*(\\w+)").matcher(trimmed);
        if (defFunc.find()) {
            String name = defFunc.group(1);
            exports.put("default", name);
            return stmt.replaceFirst("export\\s+default\\s+", "");
        }
        Matcher defClass = Pattern.compile("^export\\s+default\\s+class\\s+(\\w+)").matcher(trimmed);
        if (defClass.find()) {
            String name = defClass.group(1);
            exports.put("default", name);
            return stmt.replaceFirst("export\\s+default\\s+", "");
        }
        // export default <表达式>（匿名函数/对象/值）-> 记名变量
        if (trimmed.startsWith("export default")) {
            String rest = trimmed.substring("export default".length()).trim();
            String varName = "__zaka_default_" + (defaultCounter[0]++);
            exports.put("default", varName);
            return "var " + varName + " = " + rest;
        }
        // export async function[*] NAME / export function NAME / export class NAME
        Matcher decl = Pattern.compile("^export\\s+((?:async\\s+)?function\\*?\\s+(\\w+)|class\\s+(\\w+))").matcher(trimmed);
        if (decl.find()) {
            String name = decl.group(2) != null ? decl.group(2) : decl.group(3);
            exports.put(name, name);
            return stmt.replaceFirst("export\\s+", "");
        }
        // export const/let/var NAME ...
        Matcher varDecl = Pattern.compile("^export\\s+(const|let|var)\\s+(\\w+)").matcher(trimmed);
        if (varDecl.find()) {
            String name = varDecl.group(2);
            exports.put(name, name);
            return stmt.replaceFirst("export\\s+", "");
        }
        // export {a, b as c, ...}
        if (trimmed.startsWith("export {")) {
            Matcher list = Pattern.compile("^export\\s+\\{(.*)\\}\\s*;?\\s*$", Pattern.DOTALL).matcher(trimmed);
            StringBuilder out = new StringBuilder();
            if (list.find()) {
                for (String item : list.group(1).split(",")) {
                    String it = item.trim();
                    if (it.isEmpty()) continue;
                    Matcher alias = Pattern.compile("^(\\w+)\\s+as\\s+(\\w+)$").matcher(it);
                    if (alias.find()) {
                        exports.put(alias.group(2), alias.group(1));
                        out.append("var ").append(alias.group(2)).append(" = ").append(alias.group(1)).append(";\n");
                    } else if (Pattern.compile("^\\w+$").matcher(it).find()) {
                        exports.put(it, it);
                    }
                }
            }
            return out.toString();
        }
        // export * ...（不带 from 的已在外层处理；这里兜底丢掉）
        if (trimmed.startsWith("export *")) return "";
        // 其他 export 形式：去掉前缀，尽力保留
        if (trimmed.startsWith("export ")) {
            return stmt.replaceFirst("export\\s+", "");
        }
        return stmt;
    }

    // ==================== 小工具 ====================

    private static String extractModulePath(String stmt) {
        Matcher m = FROM_MODULE.matcher(stmt);
        if (m.find()) return m.group(1);
        Matcher s = SIDE_EFFECT_IMPORT.matcher(stmt.trim());
        if (s.find()) return s.group(1);
        return null;
    }

    private static String parseNamespaceName(String stmt) {
        Matcher m = Pattern.compile("^export\\s+\\*\\s+as\\s+(\\w+)").matcher(stmt.trim());
        return m.find() ? m.group(1) : null;
    }

    private static File resolveModule(File dir, String modulePath) {
        File f = new File(dir, modulePath);
        if (f.isFile()) return f;
        if (!modulePath.endsWith(".js")) {
            File withExt = new File(dir, modulePath + ".js");
            if (withExt.isFile()) return withExt;
        }
        return null;
    }

    private static String singleLine(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) + "..." : t;
    }

    private static String outFilePath(Context context, File source) throws Exception {
        File dir = new File(context.getFilesDir(), OUT_DIR);
        if (!dir.exists()) dir.mkdirs();
        String hash = sha1Hex(source.getCanonicalPath());
        String name = hash + "-" + source.lastModified() + "-" + source.length() + ".js";
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                if (f.getName().startsWith(hash + "-") && !f.getName().equals(name)) {
                    try { f.delete(); } catch (Throwable ignored) {}
                }
            }
        }
        return new File(dir, name).getAbsolutePath();
    }

    private static String sha1Hex(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) out.append(String.format("%02x", b));
        return out.toString();
    }

    static String readFile(File file) throws IOException {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
            return text;
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
        }
    }

    private static String readAsset(Context context, String assetPath) {
        InputStream in = null;
        try {
            in = context.getAssets().open(assetPath);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
        }
    }

    private static void writeFile(File file, String text) throws IOException {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file);
            OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
            writer.write(text);
            writer.flush();
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) {} }
        }
    }
}
