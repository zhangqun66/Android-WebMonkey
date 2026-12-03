package com.github.warren_bank.webmonkey.spider;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * SpiderConfigDecode：fix61，线路配置的 TVBox 式载入/解码。
 *
 * 背景：有些线路做了伪装——浏览器打开看着像一个站点或一张图片，
 * 实际内容是编码/加密过的配置。TVBox 的做法不是让用户在配置里
 * 声明“这是什么格式”，而是按内容自动识别、一路试解（见
 * ysc-helper 的 TvBoxPayloadParser，它复刻了 Android 版
 * TvBoxPayloadParser.kt；以及 TVBox 配置生成器的
 * “8 位随机字符**Base64 内容”地址写法）。
 *
 * 支持的 5 种形式（按顺序试，命中即停；只记类型和长度，不记内容）：
 *   1. 明文 JSON：响应体就是 {"spider":...,"sites":[...]}。
 *   2. 宽松 JSON：包在 HTML 里、或带 // 与 /* *\/ 注释、尾随逗号
 *      ——先剥注释/尾逗号，再从第一个 { 起取一个完整对象
 *      （括号匹配，字符串里的 { } 不算）。
 *   3. 图片隐写：二进制文件（BMP/JPG/PNG 等）末尾拼 "**" + Base64(JSON)
 *      ——取最后一个 "**" 之后的尾巴解 base64。浏览器打开就是一张图。
 *   4. CatVod 2423：整段是 "2423" 开头的 hex 串，格式
 *      2423 + key(hex) + "2324" + 密文(hex) + IV(hex)，
 *      AES-128-CBC 解密，key/IV 各补 "0" 到 16 字节，PKCS7 去填充；
 *      IV 有两种：13 位时间戳（26 个 hex 字符）或 16 字节（32 个 hex 字符）。
 *   5. 纯 Base64：整段是 base64（标准或 URL-safe）编码的 JSON。
 * 另外支持地址本身就是配置的写法（TVBox 配置生成器的做法）：
 *   url 写成 "8位随机字符**Base64(JSON)"，** 后面的部分就是配置，
 *   不用联网。见 decodeAddressPayload()。
 *
 * 为什么 lines.json 不用加字段（fix61 的结论，见 APPLY）：
 *   识别全靠内容特征，不靠声明；2423 的 key/IV 在密文本身里；
 *   ** 地址形式的载荷就在 url 字符串里；都不需要额外字段。
 *   所以 url 条目怎么写和以前一样，只是一个 url 字符串。
 *
 * 只用到 java.util.Base64（minSdk 26，API 26 起有）和 javax.crypto
 * （Android 全版本自带），不引新依赖。解不开返回 null，调用方记
 * 日志、不弹错、不闪退。
 */
public class SpiderConfigDecode {

    /** 一条线路的“长相”：至少含一个有意义的配置节点（和参考实现一致）。 */
    private static final String[] CONFIG_KEYS = {"spider", "sites", "lives", "parses"};

    // ==================== 入口 ====================

    /**
     * 解码一份原始响应字节（loadFromUrl 取回来的整段内容）。
     * 成功返回配置 JSON 文本（可直接交给 SpiderConfig.parse），
     * 5 种形式都解不开返回 null。
     */
    public static String decodeConfigBytes(byte[] raw) {
        if (raw == null || raw.length == 0) return null;
        String text = new String(raw, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        text = text.trim();
        if (text.length() == 0) return null;

        // 1a. 明文标准 JSON 快速通道
        if (text.startsWith("{")) {
            String json = parseConfigObject(text);
            if (json != null) {
                SpiderLog.log("native config decode format=plain len=" + raw.length);
                return json;
            }
        }

        // 1b. 宽松 JSON：剥注释/尾逗号，包在 HTML 里的也从第一个 { 起取
        if (text.indexOf('{') >= 0) {
            String stripped = stripCommentsAndTrailingCommas(text);
            String json = parseConfigObject(stripped);
            if (json == null) json = extractConfigObject(stripped);
            if (json != null) {
                SpiderLog.log("native config decode format=relaxed len=" + raw.length);
                return json;
            }
        }

        // 2. 图片隐写：二进制末尾 "**" + Base64(JSON)
        String stego = decodeStegoAfterDoubleStar(raw);
        if (stego != null) {
            String json = tryDecodedJson(stego);
            if (json != null) {
                SpiderLog.log("native config decode format=stego len=" + raw.length);
                return json;
            }
        }

        // 3. CatVod 2423 AES-128-CBC Hex 加密
        if (text.toLowerCase(Locale.ROOT).startsWith("2423")) {
            String decrypted = decryptCatvodAesHex(text);
            if (decrypted != null) {
                String json = tryDecodedJson(decrypted);
                if (json != null) {
                    SpiderLog.log("native config decode format=aes2423 len=" + raw.length);
                    return json;
                }
            }
        }

        // 4. 纯 Base64 编码 JSON
        String b64 = decodePureBase64(text);
        if (b64 != null) {
            String json = tryDecodedJson(b64);
            if (json != null) {
                SpiderLog.log("native config decode format=base64 len=" + raw.length);
                return json;
            }
        }

        SpiderLog.log("native config decode fail len=" + raw.length);
        return null;
    }

    /**
     * 地址本身就是配置（TVBox 的 “8位随机字符**Base64” 写法）：
     * url 里含 "**" 时取 ** 之后的部分解 base64，解出来是配置就返回
     * JSON 文本，否则返回 null（调用方继续按普通 URL 去下载）。
     * base64 字母表里没有 *，所以第一个 ** 就是分隔符。
     */
    public static String decodeAddressPayload(String urlText) {
        if (urlText == null) return null;
        int idx = urlText.indexOf("**");
        if (idx < 0) return null;
        String tail = urlText.substring(idx + 2).trim();
        if (tail.length() < 16) return null;
        String decoded = decodePureBase64(tail);
        if (decoded == null) return null;
        return tryDecodedJson(decoded);
    }

    // ==================== 解码出来的文本 → 配置 JSON ====================

    /** 解码得到的文本：先按整段解析，不行再剥注释/取第一个完整对象。 */
    private static String tryDecodedJson(String text) {
        if (text == null) return null;
        String clean = text;
        if (clean.startsWith("\uFEFF")) clean = clean.substring(1);
        clean = clean.trim();
        if (clean.length() == 0) return null;
        String json = parseConfigObject(clean);
        if (json != null) return json;
        String stripped = stripCommentsAndTrailingCommas(clean);
        json = parseConfigObject(stripped);
        if (json != null) return json;
        return extractConfigObject(stripped);
    }

    /** 整段文本解析成配置对象：必须是 JSON 对象，且至少含一个配置节点。 */
    private static String parseConfigObject(String text) {
        if (text == null) return null;
        String clean = text.trim();
        if (!clean.startsWith("{")) return null;
        try {
            JSONObject obj = new JSONObject(clean);
            if (!looksLikeConfig(obj)) return null;
            return clean;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 从一段文本里取出第一个完整的 JSON 对象（括号匹配，字符串里的
     * { } 不算），并要求它像个配置。包在 HTML 中间的配置就靠这一步。
     * 参考实现只会取“从第一个 { 到文末”，尾部还有 HTML 时就解析失败；
     * 这里按括号匹配取对象，同样能解，且多一种“夹在中间”的情况。
     */
    private static String extractConfigObject(String text) {
        if (text == null) return null;
        int start = text.indexOf('{');
        if (start < 0) return null;
        int depth = 0;
        boolean inStr = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return parseConfigObject(text.substring(start, i + 1));
                }
            }
        }
        return null;
    }

    /** 像个 TVBox 配置：spider/sites/lives/parses 至少一个有意义（非空）。 */
    private static boolean looksLikeConfig(JSONObject o) {
        if (o == null) return false;
        for (String key : CONFIG_KEYS) {
            if (o.isNull(key)) continue;
            Object v = o.opt(key);
            if (v == null) continue;
            if (v instanceof String) {
                if (((String) v).trim().length() > 0) return true;
            } else if (v instanceof org.json.JSONArray) {
                if (((org.json.JSONArray) v).length() > 0) return true;
            } else if (v instanceof JSONObject) {
                if (((JSONObject) v).length() > 0) return true;
            } else {
                return true;
            }
        }
        return false;
    }

    // ==================== 2. 图片隐写 ====================

    /** 从后向前找最后一个 "**"，避免图片前半段二进制偶然出现 "**"。 */
    private static String decodeStegoAfterDoubleStar(byte[] data) {
        if (data == null) return null;
        int pos = -1;
        for (int i = data.length - 2; i >= 0; i--) {
            if (data[i] == '*' && data[i + 1] == '*') {
                pos = i;
                break;
            }
        }
        if (pos < 0) return null;
        int tailStart = pos + 2;
        if (tailStart >= data.length) return null;
        // 尾巴按 ISO-8859-1 转字符串（字节与字符一一对应）。
        String tail = new String(data, tailStart, data.length - tailStart,
                StandardCharsets.ISO_8859_1);
        // 取尾巴开头连续的 base64 字符（A-Za-z0-9+/=_-）：base64 正常在
        // 文件末尾；如果后面还跟了 </body> 之类的 HTML 标签，到第一个
        // 非 base64 字符就停——比参考实现“整段尾巴必须是 base64”多容
        // 一种“base64 后面还跟标签”的情况，解出来不是 JSON 照样返回 null。
        int end = 0;
        while (end < tail.length()) {
            char c = tail.charAt(end);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/'
                    || c == '=' || c == '-' || c == '_';
            if (!ok) break;
            end++;
        }
        String run = tail.substring(0, end);
        if (run.length() < 8) return null;
        return decodePureBase64(run);
    }

    // ==================== 4. 纯 Base64 ====================

    /** 整段 base64（标准或 URL-safe）→ UTF-8 文本；不是 base64 返回 null。 */
    private static String decodePureBase64(String candidate) {
        if (candidate == null) return null;
        String trimmed = candidate.trim().replace("\n", "").replace("\r", "").replace(" ", "").replace("\t", "");
        if (trimmed.length() < 16) return null;
        if (trimmed.startsWith("{") || trimmed.startsWith("<")) return null;
        // 先标准字母表，再 URL-safe（- 代 +，_ 代 /）。
        for (int mode = 0; mode < 2; mode++) {
            try {
                byte[] decoded = b64decode(trimmed, mode == 1);
                return new String(decoded, StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
                // 换一种字母表再试
            }
        }
        return null;
    }

    /** 严格 base64 解码：先去掉填充再按 4 的倍数补齐（和参考实现一致）。 */
    private static byte[] b64decode(String s, boolean urlSafe) {
        String t = s;
        while (t.endsWith("=")) t = t.substring(0, t.length() - 1);
        int pad = (4 - (t.length() % 4)) % 4;
        StringBuilder sb = new StringBuilder(t);
        for (int i = 0; i < pad; i++) sb.append('=');
        if (urlSafe) {
            return Base64.getUrlDecoder().decode(sb.toString());
        }
        return Base64.getDecoder().decode(sb.toString());
    }

    // ==================== 3. CatVod 2423 AES ====================

    /**
     * 解密 CatVod / 影视仓标准 2423（$#key#$密文+IV）AES-128-CBC Hex 密文。
     * 格式：2423 + key(hex) + "2324" + 密文(hex) + IV(hex)。
     * IV 两种：13 位时间戳（26 个 hex 字符）或 16 字节（32 个 hex 字符）。
     * key/IV 各补 "0" 到 16 字节，AES-128-CBC 解密，PKCS7 去填充。
     */
    public static String decryptCatvodAesHex(String hexInput) {
        try {
            String h = hexInput.trim().toLowerCase(Locale.ROOT);
            if (!h.startsWith("2423") || h.length() < 40) return null;
            int keyEnd = h.indexOf("2324", 4);
            if (keyEnd < 4) return null;
            byte[] keyBytes = hexDecode(h.substring(4, keyEnd));
            if (keyBytes == null) return null;
            String keyStr = new String(keyBytes, StandardCharsets.UTF_8);

            int restLen = h.length() - (keyEnd + 4);
            int ivLen;
            if (restLen > 26 && restLen % 32 == 26) {
                ivLen = 26;
            } else if (restLen > 32 && restLen % 32 == 0) {
                ivLen = 32;
            } else {
                return null;
            }
            byte[] ivBytes = hexDecode(h.substring(h.length() - ivLen));
            if (ivBytes == null) return null;
            String ivStr = new String(ivBytes, StandardCharsets.UTF_8);

            byte[] cipherBytes = hexDecode(h.substring(keyEnd + 4, h.length() - ivLen));
            if (cipherBytes == null || cipherBytes.length == 0) return null;

            byte[] key = pad16(keyStr);
            byte[] iv = pad16(ivStr);
            if (key == null || iv == null) return null;

            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] plain = cipher.doFinal(cipherBytes);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 字符串补 "0" 到 16 个字符再截断，UTF-8 编码后必须正好 16 字节。 */
    private static byte[] pad16(String s) {
        if (s == null) return null;
        String t = s;
        while (t.length() < 16) t += "0";
        if (t.length() > 16) t = t.substring(0, 16);
        byte[] b = t.getBytes(StandardCharsets.UTF_8);
        return b.length == 16 ? b : null;
    }

    /** hex 文本 → 字节；含非 hex 字符或奇数长度返回 null。 */
    private static byte[] hexDecode(String hex) {
        if (hex == null || hex.length() == 0 || (hex.length() % 2) != 0) return null;
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    // ==================== 1b. 宽松 JSON：剥注释与尾随逗号 ====================

    /**
     * 词法状态机：安全剥离 // 行注释、/* *\/ 块注释以及尾随逗号，
     * 绝不误伤双引号字符串内部的 http:// 或 /* 序列。
     * （和参考实现的 strip_comments_and_trailing_commas 同款逻辑。）
     */
    public static String stripCommentsAndTrailingCommas(String text) {
        if (text == null) return text;
        StringBuilder out = new StringBuilder(text.length());
        int n = text.length();
        int i = 0;
        boolean inStr = false;
        boolean escaped = false;
        while (i < n) {
            char c = text.charAt(i);
            if (inStr) {
                out.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inStr = false;
                }
                i++;
                continue;
            }
            if (c == '"') {
                inStr = true;
                out.append(c);
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && text.charAt(i) != '\r' && text.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) i++;
                i += 2;
                continue;
            }
            out.append(c);
            i++;
        }
        String clean = out.toString();
        StringBuilder res = new StringBuilder(clean.length());
        inStr = false;
        escaped = false;
        int m = clean.length();
        i = 0;
        while (i < m) {
            char c = clean.charAt(i);
            if (inStr) {
                res.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inStr = false;
                }
                i++;
                continue;
            }
            if (c == '"') {
                inStr = true;
                res.append(c);
                i++;
                continue;
            }
            if (c == ',') {
                int j = i + 1;
                while (j < m && Character.isWhitespace(clean.charAt(j))) j++;
                if (j < m && (clean.charAt(j) == '}' || clean.charAt(j) == ']')) {
                    i++;
                    continue;
                }
            }
            res.append(c);
            i++;
        }
        return res.toString();
    }
}
