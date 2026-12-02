# APPLY_PHASE12_FIX48 — 阅读引擎系统审计第一批（只修 6 条）

## 范围（按 GAPS.md §1 编号，只修这 6 条）

| # | 条目 | 改了什么 |
|---|---|---|
| 1 | **A1 响应 charset 三级解码** | `ReadEngine.decodeBody()` 等：原始字节 → 去 UTF-8 BOM → 响应头 charset → 前 16KB 按 ISO-8859-1 扫 `<meta charset>` / `http-equiv` → 源声明的 charset（`ReadSource.charset` 新字段）→ UTF-8。修掉手机看书/精品小说发现页书名乱码。注意：URL 选项里的 `charset` 只管请求编码，不管响应解码；ICU 内容嗅探用源 charset 代替（无 ICU 依赖），优先级低于 meta。 |
| 2 | **A2 Cookie 全套** | 新 `ReadCookieStore.java`（内存 Map，按二级域名，持久化到 SharedPreferences "reading_cookies"，全部静态、永不抛异常）；`fetch()` 发请求前按域名取存量 Cookie，与显式 Cookie 合并（显式优先）进请求头；响应 `Set-Cookie` 写回；`ReadJs.JsCookie` 接到真实现；`JsJava` 补 `getCookie(tag[,key])`。 |
| 3 | **A3 URL 选项的 `headers` 字段** | `fetch()` 解析选项 JSON 时读 `headers`（`header` 键也认，headers 优先；对象，或字符串再按 JSON 解析一次），在 `applyHeader(src, conn)` 之后应用。 |
| 4 | **A4 POST form 体逐字段 percent-encode** | `ReadEngine.encodeFormParams()`：POST 且 body 不是 JSON 且源没显式写 `contentType` 时，按 `&` / `=` 切分，key 和 value 各自按源 charset 编码；整个 body 已是 percent-encoded 的原样保留防双重编码；`charset=escape` 走 JS `escape()`；显式 contentType 或 JSON 体直发。 |
| 5 | **A5 GET 查询串编码** | `ReadEngine.encodeUrlQuery()`：占位替换完成后，只编 `?` 后 `#` 前的部分，Legado 式 RFC3986 编码（空格编 `%20`，保留界定符，已编码段跳过）；不编 `:` / `/` / `?`。 |
| 6 | **A6 loginCheckJs 改成“请求后检查”** | `fetch()` 内部响应解码后跑一次 `checkLogin(src, text, code, finalUrl)`：result 传 `JsResponse`（body 为本次响应文本、code 为真实状态码、url 为最终 URL）；返回 false/空且 `loginUrl` 非空时 `doLogin()` 登录一次，再重发一次本次请求并返回重发结果（不再二次检查）。`loginUrl` 以 `@js:` / `<js>` 开头时一次 eval 完成“定义 + 调用 `login()`”；纯 URL 时走 fetch 一次。防递归用 `ThreadLocal LOGIN_GUARD`。`loginIfNeeded()` 保留签名但改成空操作，`search()` / `explore()` 开头那两次空跑已删掉。 |

## 文件（4 个，按仓库相对路径）

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java`（1044 → 1461 行，底子为 fix47 版，含 fix45+fix47）
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadJs.java`（500 → 557 行，底子为 webmonkey-ri 版；只加了 JsCookie 接线 + `getCookie` + JsResponse 的 code 构造器与 `code()/url()/headers()/message()/isSuccessful()`）
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadSource.java`（127 → 131 行，只加了一个 `charset` 字段，进 fromJson/toJson）
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadCookieStore.java`（新建，593 行）

**明确不在本批**：ReadRule、ReadBook、加解密整套、`java.log`、hex 改名、日期格式、`source` 对象补全、jsLib、ClassShutter、t2s/s2t、toURL、A7–A19（SSL/重试/超时/gzip/N 分支/`@js:` 串联等）、`enabledCookieJar` 开关——全部在 fix49。

## 关键发现：Rhino 里同名方法会盖住同名 public 字段

`JsResponse` 原来 `body` 字段是 public，又有同名 `body()` 方法，Rhino 里 `typeof result.body == "function"`，所以 `result.body.indexOf(...)` 会抛错。已核实真实书源的 loginCheckJs 用的全是方法式（`result.body()` / `result.url()` / `result.code()`），和 Legado 的 StrResponse 用法一致。因此本批把 JsResponse 的字段改成 private，只走 JavaBean getter + 同名方法（`body()/url()/code()/headers()/message()/isSuccessful()` + 带 code 的构造器）。

## 实测结果（引擎实测，`-Djava.net.preferIPv4Stack=true`，21 个源 `sources_0_brif.json`）

最终轮 **33 pass / 0 fail / 0 skip**：

- **搜索回归（fix45）**：手机看书/精品小说/PO18 搜“斗罗”各 20 条；阅友小说 5 条、滋滋读书 20 条不变。
- **发现分页回归（fix47）**：手机看书/精品小说发现最新第 1/2 页各 20 条；PO18 发现 30 条。
- **A1 乱码**：上述 5 个发现页标题均无 U+FFFD/乱码（首标题均为正常中文）。
- **A3/A4/A5（httpbin 回显）**：GET 中文参数编成 `%E5%A4%A7%E6%98%8E`、空格编 `%20`；POST form `wd=大明` 正确发出；已编码 body 不双重编码；JSON 体原样直发；选项 headers 对象式与字符串式都真实发出。
- **A2（本地 ServerSocket 服务）**：Set-Cookie 后第二请求带上 Cookie；显式 Cookie 与存量合并且显式优先；JsCookie set/get、`java.getCookie(tag)`、`java.getCookie(tag,key)` 都通。
- **A6（本地服务）**：`@js:` login 与纯 URL login 都是 protected 命中 2 次、登录 1 次后拿到正常结果；无 loginCheckJs 的源行为不变（1 次、不登录）；已登录时不重复登录。loginCheckJs 用方法式 `result.code() == 200 && result.body().indexOf('欢迎') >= 0`。
- **端到端**：阅友小说搜→详情→目录 733 章→正文 410 字；手机看书 175 章→正文 3736 字。
- **波动说明**：中间轮次滋滋源站抽风——个别详情页 curl 直测同样 502、正文页 502/读超时；最后一轮滋滋搜索一度读超时，前三轮均为 20 条。最终轮 33/33 是在该波动后重跑得到的；滋滋端到端未计入通过项。

## 回归 grep（解压后自查）

```
grep -c "applyPageBranch" .../reading/ReadEngine.java        # 应为 2（fix47 还在）
grep -c "x-www-form-urlencoded" .../reading/ReadEngine.java  # 应为 2（fix45 还在）
grep -c "checkLogin" .../reading/ReadEngine.java             # 应为 13 左右（A6）
grep -c "ReadCookieStore" .../reading/ReadEngine.java        # 应为 4（A2）
grep -c "decodeBody" .../reading/ReadEngine.java             # 应为 4 左右（A1）
```

## 已知限制 / 留给 fix49 的项

- `enabledCookieJar` 开关没做（minimal ReadSource 没这个字段；fetch 目前无条件存/带 Cookie）。
- A1 的 ICU 嗅探用源声明 charset 代替（无 ICU 依赖），优先级低于 meta。
- `JsResponse.headers()` 返回空 Map（真实响应头接线是 fix49 的事）；`message()` 返回 `""`。
- HTTP 错误（code ≥ 400）时 fetch 仍直接抛错，checkLogin 跑不到错误响应——这是 A9（重试/错误体）的范畴，本批没动。
- `loginCheckJs` 返回 JsResponse 时只当成“已登录”（body 替换是 fix49 的事）；loginCheckJs 本身跑失败只记日志、不拖垮本次请求。
- `loginUi` 仍不支持：checkLogin 里只记日志返回 false，不在 fetch 里抛错（避免详情/目录/正文也被拖垮；旧行为只在搜索开头抛错）。
- 未在真机验证；文件与报告里不含任何 Cookie、账号信息。

## 解压方法（Termux，一行一个命令，顺序解压）

```sh
cd ~/webmonkey
unzip -o ~/Download/reading-fix48.zip
git add -A && git commit -m "phase12 fix48: 阅读引擎 A1-A6（charset 三级解码/Cookie/选项 headers/form 编码/GET 编码/loginCheckJs 请求后检查）" && git push
```

**只解这一个包。** fix49 另交，不要和本包一起解。
