# APPLY_PHASE12_FIX45 — 修阅读引擎 POST 请求（手机看书 / 精品小说 / PO18 能搜了）

## 问题（已实测确认，不是猜测）

用户 21 个书源里，手机看书、精品小说、PO18 这三个站明明有数据，但引擎搜出 0 条。
根因在 `ReadEngine.fetch` 两处：

1. **Content-Type 默认错**：POST 时默认发 `application/json`。这三个站是 PHP 站，
   body 是 `searchkey=大明` 这种 form 形式，站方不认 JSON，`$_POST` 是空的，
   站就回“没有搜索到相关的内容”。
2. **body 编码写死 UTF-8**：`body.getBytes("UTF-8")`，不认源里声明的 `charset`。
   手机看书和精品小说的 searchUrl 选项里声明了 `"charset": "gb2312"`，
   gb2312 的站收到 UTF-8 字节就查不到。
   实测：只改编码不改 Content-Type 仍是 0 条，两处都得改。

PO18 的规则 `#hism` 本身没问题，引擎的规则解析也没问题，是请求发错了。
`@css/@xpath/@json/&&/%%/{{...}}` 这些语法点本次实测都没出问题，没动它们。

## 改了什么（只改 `ReadEngine.java`，`fetch` 方法 + `replaceUrlPlaceholders`）

文件：`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java`

1. **Content-Type 默认改 form**：POST 时决定顺序：
   - 源的选项 JSON 里明确写了 `contentType` → 用源写的（最高优先）。
   - 没写时：body 以 `{` 或 `[` 开头（JSON 体）→ `application/json`；
     否则（`key=value` 形式）→ `application/x-www-form-urlencoded`。
   - JSON 接口的源不受影响，form 的源能正常搜。
2. **body 按源声明的 charset 编码**：从选项 JSON 里读 `charset`
   （比如 `"charset": "gb2312"`），POST body 按它编码；没声明默认 UTF-8。
   不支持的 charset 包 try/catch 回退 UTF-8，不让整个请求炸了。
3. **GET 的关键词编码也按源 charset**：选项解析移到 `replaceUrlPlaceholders`
   之前，URL 里的 `{{key}}` 按源声明的 charset 做 URL 编码
   （gb2312 的站要 gb2312 编码的关键词）；没声明默认 UTF-8，
   不支持的 charset 回退 UTF-8。
   注意：请求用的变量名叫 `reqCharset`，和后面响应解码的 `charset`
   变量区分开（同名会编不过）。

没改的：规则解析（ReadRule）、响应解码（仍按响应头 Content-Type 的 charset 解）、
登录、目录、内容、其他文件。

## 实测结果（真机引擎实测，不是只编过）

用修好的引擎调 `ReadEngine.search(src, "大明", 1)`：

| 源 | 修前 | 修后 | 前 3 本 |
|---|---|---|---|
| 💠 手机看书 | 0 条 | **20 条** | 大明：一周一能力，唯我独法 / 大明草包国公 / 大明草包探花 |
| PO18文学⑮ | 0 条（超时） | **20 条** | 大明文魁 / 我老婆是大明星 / 这个大明太凶猛 |
| 精品小说 | 0 条 | **20 条** | 穿越大明：我能接收现代物资 / 家侄崇祯，打造大明日不落 / 大明每日一问：殿下，今日可反？ |

回归抽查（原来就能用的，没被改坏）：
- 🎉 阅友小说：修前 5 条，修后 5 条（大明圣皇 / 大明：我打造无敌帝国 / 大明：我太祖父是朱元璋！）
- 🌟滋滋读书：修前 20 条，修后 20 条（大明永乐 / 大明：皇子的我还不能享受享受？ / 大明征服者）

请求层验证（httpbin.org 回显）：
- form 体 → `Content-Type: application/x-www-form-urlencoded`，form 字段正常解析
- JSON 体 → `Content-Type: application/json`，json 字段正常解析
- gb2312 form 体 → `Content-Length: 34`（gb2312 字节数；UTF-8 会是 36），编码正确

校验：真 javac（JDK 17 + Android API 35）0 错误。校验时抓到一个真错并已修：
请求 charset 变量和响应解码的 `charset` 变量同名，编不过，已改名 `reqCharset`。

## 解压方法

```
cd ~/webmonkey
unzip -o ~/Download/reading-fix45.zip
grep -c "reqCharset" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java
git add -A && git commit -m "phase12 fix45: 阅读引擎 POST 按源 charset 和 form 发" && git push
```

校验：`grep -c` 应该输出 **4**。

## 已知限制

- 只测了搜索，没测详情/目录/正文（POST 修复对详情/目录同样生效，原理一样）。
- JSON 分支是用 httpbin 回显验证的，21 个源里没有 JSON 体的源可实测；
  真有 JSON 接口的源时，body 以 `{` 或 `[` 开头会继续发 `application/json`。
- PO18 的搜索本身比较松散（20 条里混进少量不含“大明”的书），那是站方行为，
  不是引擎问题。
- 超时/403/521 这类站方结论是在机房网络测的，手机上个别源可能不同；
  本次修的是请求，不是绕过站方拦截。
