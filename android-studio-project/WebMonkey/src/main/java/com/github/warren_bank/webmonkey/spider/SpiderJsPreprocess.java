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
