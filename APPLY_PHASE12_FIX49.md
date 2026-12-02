# APPLY_PHASE12_FIX49.md — fix49：Legado 规则引擎系统审计，第二批（剩下的全部 A 类）

> **这是 fix49，第二批。** fix48（A1–A6：响应 charset 三级解码、Cookie 全套、URL 选项 headers、POST form 逐字段编码、GET 查询串编码、loginCheckJs 请求后检查）已先交。
> **fix49 包含 fix48 的全部 6 条**：fix49 的 ReadEngine/ReadJs/ReadSource/ReadCookieStore 是在 fix47 底子上全量重写过的，A1–A6 已包含在其中（不是只含 fix48 的补丁）。解压顺序：**先解 fix48，再解 fix49**（fix49 覆盖同名文件，顺序反了会把新版盖回旧版）。只解 fix49 一个包也能用，但按顺序解最稳妥。

## 一、这包是什么

对照 refgd/legado 的规则引擎源码（AnalyzeUrl / AnalyzeRule / AnalyzeByJSoup / AnalyzeByJSonPath / AnalyzeByXPath / AnalyzeByRegex / JsExtensions / WebBook / SearchModel / BookList / BookInfo / BookChapterList / BookContent / HttpHelper）做的系统审计，见 `tools/legado-audit/GAPS.md`。

fix48 修了 A 类里最影响用的 6 条；**fix49 修剩下的全部 A 类差距**（GAPS.md §1–§4 的 A 类，约 90 条）。B 类（webJs / webView / loginUi、发现筛选器、文件操作、TTF 等）**不修**，C 类不动。

## 二、改了什么（8 个文件）

| 文件 | 之前 | 之后 | 内容 |
|---|---|---|---|
| `reading/ReadSource.java` | 127 行 | 206 行 | 补 13 个标量字段 + 4 个 Object 透传字段：`bookUrlPattern`、`jsLib`、`enabledCookieJar`（默认 true）、`concurrentRate`、`enabledExplore`（默认 true）、`customOrder`、`weight`、`respondTime`（默认 0）、`lastUpdateTime`、`coverDecodeJs`、`charset`、`variableComment`、`bookSourceComment`；`exploreScreen` / `ruleReview` / `eventListener` / `customButton` 按原始 JSON Object 存着（不解析、不丢）。 |
| `reading/ReadBook.java` | — | 173 行 | 补 `kind` / `lastChapter` / `updateTime` / `wordCount` / `downloadUrls` / `totalChapterNum` / `latestChapterTitle` / `lastCheckCount` / `lastCheckTime`；`tocHtml` / `infoHtml` 为 `transient`（运行时缓存，**不**进 toJson 序列化）。`ReadChapter` 补 `isVolume` / `isVip` / `isPay` / `updateTime` / `wordCount` / `tag` / `index`。 |
| `reading/ReadCookieStore.java` | 无 | 593 行（新） | Cookie 全套（fix48 A2 的完整版）：内存 Map 按二级域名、持久化到 SharedPreferences `"reading_cookies"`；`init` / `getSubDomain` / `domainOf` / `getCookieHeader` / `getCookie` / `getKey` / `countCookies` / `setCookie` / `applySetCookieHeaders` / `replaceCookie` / `removeCookie`×2 / `clear` / `mergeCookieHeader` / `save` / `load`；只记 Cookie 个数和域名，**不记值**；每次写都存盘。 |
| `reading/ReadRule.java` | 780 行 | 1844 行 | 25 项（见 §三）。`firstSegment` / `splitHash` / `applyReplace` 与原版逐字相同（fix13 的教训守住了）。 |
| `reading/ReadJs.java` | 500 行 | 3140 行 | 加解密整套、JS 接口补齐、jsLib、缓存、超时、JsResponse 真值（见 §四）。 |
| `reading/ReadEngine.java` | 1044 行（fix47 版） | 2966 行 | fetch 层全量（A1–A19 + B8，见 §五）+ 流程层全量（搜索/详情/目录/正文/发现，见 §六）。 |
| `reading/ReadingSearchActivity.java` | — | 626 行 | 跨源去重合并、四档相关性排序、关键词预处理 +“精确”开关、有界线程池（见 §七）。 |
| `reading/ReadingExploreActivity.java` | — | 360 行 | `enabledExplore` 过滤；**不再要求 `ruleExplore` 非空**（引擎已让 explore() 在 ruleExplore==null 时回退搜索规则）。 |

## 三、ReadRule 修了 25 项

1. `getString` / `evalHtml`：取**全部**命中，用 `\n` 连接（以前只取第一个）。
2. `@put` 的值先求值再存（带 ThreadLocal 防自递归）；`@put` JSON 解析失败时宽松回退（不抛错）。
3. `##` 的 `###` 是 replaceFirst（只替换首个匹配子串内的一处，不是全局）。
4. `##` 每段立即应用；空体（`##` 后无内容）对上一步结果替换。
5. `##` 在列表规则里也生效。
6. 规则前缀大小写不敏感（`@JSON:`、`@Css:` 都认）。
7. XPath 的 `@attr` 剥离删除：规则原样交给 JsoupXpath（以前把 `//a@href` 里的 `@href` 剥掉是错的）。
8. 去掉强制 DOTALL（以前所有正则都加 `(?s)`，Legado 只在规则里写了才加）。
9. `html` 改为 clone 去 script/style 后的 outerHtml，并补 `all`（整页原文）。
10. `textNodes` 按 TextNode 逐个取（以前整段取会把多个节点拼错）。
11. HTML 实体反转义（约 80 个常用命名实体；evalHtml 路径保持原文不转义）。
12. `{{...}}` 模板：求值失败时按字面拼接（不抛错）。
13. `splitRule` 支持 `\` 转义分隔符。
14. `%%` 取第一个分组的长度（以前取整个匹配的长度）。
15. `@CSS:` 只剥最后一个 `@`（以前剥掉所有 `@` 会把 `a@href` 剥坏）。
16. JSON 标量值按 `\n` 切分。
17. XPath 片段自动补全（`</td>`→`<tr>`，`</tr>` / `</tbody>`→`<table>`）。
18. 各入口吞异常（单条规则坏了不炸整页）。
19. 新 `applyContentReplace(content, replaceRegex, indentTxt)`：按行 trim + 在线 TXT 行首 `　　` 缩进 + 规则求值语义；旧格式仍走 `applyReplace`。
20. CSS 索引全套移植（`findIndexSet` / `applyIndexSet`，含 `[]` 范围/步长）。
21. `{{JS}}` 非规则段走 JS 求值。
22. `{$.}` 内层展开。
23. `<js>` 段支持 `@result` 链式（前一段结果传给下一段）。
24. `applyReplace` 接 `@js:`：替换文本以 `@js:` 开头时，对每一个正则匹配调一次 `ReadJs.evalReplaceJs(js, matcher.group(), book, chapter)`；JS 失败保留原匹配文本并记日志；非 `@js:` 行走旧 `replaceAll` 路径，保留原有的 >3x+10000 增长保护。
25. `:` 语义按 Legado 源码纠正：非 `[]` 里的 `:` 只分隔单个索引（`tag.div.0:3` = 第 0 个**和**第 3 个），范围+步长只在 `[]` 里。

## 四、ReadJs 修了这些

- **加解密整套**：`createSymmetricCrypto`（4 重载，JsSymmetricCrypto 带 encrypt/decrypt/decryptStr/encryptBase64/encryptHex）、`digestHex` / `digestBase64Str` / `HMacHex` / `HMacBase64`、`aes*` / `des*` / `tripleDES*` 废弃包装全套；`createAsymmetricCrypto` / `createSign` 用 `java.security` 实现（RSA 加解密、SHA256withRSA 签名/验签，往返实测通过；支持 PEM/base64/DER 密钥）。
- `java.log` / `logType` / `toast` / `longToast`；hex 改名（`hexEncodeToString` 等，旧名留别名）。
- `timeFormat` 改 `yyyy/MM/dd HH:mm`；`timeFormatUTC` 的 sh 参数是**毫秒**（见 §九风险）。
- `JsCookie` 接到 ReadCookieStore 真实现；`java.getCookie(tag[,key])`。
- chapter 的 put/get + `chapter → book → source` 变量链 + `bookName` / `title` 特殊键。
- `JsSource` 继承 JsJava + `login()` / `putLoginHeader` / `getVariable` 等。
- jsLib 共享作用域（按 md5 的 16 项 LRU、原型链、`preventExtensions`）+ 脚本编译缓存（16 项 LRU）；`{name: URL}` 形式的 jsLib 会下载（走 `ReadEngine.fetch`，15 秒超时）+ 磁盘缓存（`getFilesDir()/reading/jslib/md5(url)`）。
- 绑定 `cache` / `nextChapterUrl` / `page` / `key` / `infoMap`；ClassShutter（Legado 的名单）+ 递归上限 10 + 墙钟超时 15→30 秒。
- `JsResponse` 的 `code()` / `url()` / `headers()` / `message()` / `isSuccessful()`；失败语义：ajax 失败返 `""`，connect 失败 code 0。
- 新 `JsHttpResponse`：get/head/post 的返回类型由 JsResponse 改为 JsHttpResponse；补 `head` + 3 参数 `post`。
- `toURL` / `toNumChapter` / `htmlFormat` / `strToBytes` / `bytesToStr` / `base64DecodeToByteArray` / `getWebViewUA` / `getSource` / `getTag` 及重载；t2s/s2t（约 330 个常用字，**不是**全量映射）；`toJavaString(NativeObject)` 经 `NativeJSON.stringify`；Double 整数去掉 `.0`；`evalReplaceJs` 辅助（供 replaceRegex 的 `@js:` 用）。
- `JsResponse` 填真实值：connect/ajax/post 改调 `fetchWithMeta`，真实 code、重定向后 finalUrl、响应头都填入（message 仍空，FetchResult 不带 reason phrase）。
- timeout 重载全部真透传（毫秒，不换算；≤0 用 fetch 默认 60 秒）；get/head 带 timeout 时走 `fetchWithMeta(..., followRedirects=false, timeout)`。
- `source.put/get` 持久化（与 ReadStore 同一个 SharedPreferences 文件 `"reading"`，键 `v_<sourceKey>_<key>`，懒加载，写时 `apply()`；`@put` / `@get` 自动受益；BOOK_VARS / CHAPTER_VARS 仍只放内存）。
- cache 的 `putFile` / `getFile` 落磁盘（`getFilesDir()/reading/jscache/md5(key).bin`，key 已做 `/`、`\`、`..` 清洗）。
- `getLoginInfo` / `putLoginInfo`（androidId 前 16 字节作 AES 密钥，**ECB/PKCS5Padding**，无 IV，与 Legado 的 SymmetricCryptoAndroid 一致；密文存 SharedPreferences `"reading_login_info"`，按源 key 分；无 Context / androidId 时返 null/false，不抛错）。
- `refreshExplore()` 改为返回 `true` 的空操作（记一行日志）。
- **`result.body` 写法（重要，已实测定论）**：Rhino 1.7.13 里，同名方法会遮住同名 public 字段 / bean getter，`typeof result.body` 是 `"function"`。所以 loginCheckJs 里**只有方法式 `result.body()` / `result.code()` / `result.url()` 可用，属性式 `result.body` 不可用**。用户 21 个源里 `result.body` / `result.body()` / `result.code` 出现 0 次；Legado 默认源用的是方法式 `result.body()`。`ReadEngine.LoginCheckResponse` 的类注释已按此修正（只改注释，逻辑没变）。

## 五、ReadEngine fetch 层（A1–A19 + B8）

- **A1** 响应 charset 三级解码（fix48 已有，本批全量重写保留）：原始字节 → 去 BOM → 响应头 charset → 扫描前 16KB 的 `<meta charset>` / `http-equiv` → 源声明的 charset → UTF-8；选项 charset 不参与响应解码。修掉手机看书/精品小说发现页书名乱码。
- **A8** `FetchResult` / `fetchWithMeta`（3 重载）：最终 URL（`conn.getURL()`）、真实状态码、响应头。
- **A2** Cookie（fix48 已有，本批全量）：请求头按 默认 → 源级 → 选项 → 单次头 拼，再与存量合并，显式优先；`enabledCookieJar=false` 时不读存量、不回写。
- **A3** 选项 `headers`（fix48 已有）：对象或 JSON 字符串两种形式，`applyHeader(src, conn)` 之后应用。
- **A4** `encodeFormParams`（fix48 已有）：POST form 体逐字段 percent-encode（含 `escape`、已编码保留、JSON/XML 直发）。
- **A5** `encodeUrlQuery`（fix48 已有）：GET 查询串 RFC3986 编码，空格 → `%20`，只编 `?` 后部分。
- SSL trust-all（只对本次连接，不改全局）；重试（选项 `retry`，错误体放进异常里）；读超时 60 秒 + timeoutMs 重载；gzip/deflate；N 分支分页（`<a,b,c>`，顺序：`{{key}}` → `{{}}` JS → `<...>` → `{{page}}`，page≤0 时尖括号原样保留；另修了一个旧 bug：无逗号的分支会把前缀重复一遍）。
- `@js:` / `<js>` 大小写不敏感 + `@result` 链式（含 Legado 的怪癖：不带 `@result` 的纯文本会丢弃上一段结果）；URL-JS 失败记录（`URL_JS_FAILURES` + `getUrlJsFailure`）。
- 选项 JSON 切分正则 `\s*,\s*(?=\{)`（从后往前试，只有能解析成 JSON 的切分点才算）+ 宽松解析；header 里的 `@js:` 求值 + `proxy` 键剥掉 + `"null"` 值的 header 删除；`data:` URI；XML 声明头；MAX_BODY 32MB；选项 `js` / `bodyJs`。
- `checkLogin`（fetch 层一半；`loginRetry` 标志放 FetchResult 里，由调用方重试——**不**自动重发）；`fetchNoRedirect`；ReadJs 的 get/head 两行接线。

## 六、ReadEngine 流程层（搜索/详情/目录/正文/发现）

1. search/detail/toc/content/explore 全部改走 `fetchWithMeta` 拿 finalUrl；新增 `fetchWithLoginRetry()`（loginRetry==true 时重发一次，并用 `takeCheckLoginBody()` 取替换体）。删了 `loginIfNeeded()`（旧空跑入口，全项目无调用方）。
2. **A1（bookUrlPattern）**：search 先判 finalUrl 全串匹配 `bookUrlPattern`（`Pattern.matcher.matches()`，非法正则记日志当不命中），命中走 `parseDetailBody(..., canReName=false)` 且 `infoHtml=body`；列表为空且 pattern 为空时同样回退详情解析。
3. **A12**：`fillBookFromItem` 里 bookUrl 为空时回退为本次搜索的最终 URL；content 里 `applyReplace` 改为 `applyContentReplace(all, replaceRegex, isOnlineTxt)`，`isOnlineTxt` 判断：首页 body 去空白后首字符不是 `<` / `{` / `[` 即为在线 TXT（见 §九）。
4. **A2/A3**：search/explore 补读 kind（多值逗号拼）、lastChapter、updateTime、wordCount（`wordCountFormat`：数字 >10000 → `#.#万字`，否则 `N字`，非数字原样）；detail 先跑 `ruleBookInfo.init` 重选作用域再取值，canReName 门控（规则非空且调用方允许，或已有书名/作者为空时才覆盖），type==3 读 downloadUrls（为空抛 `下载链接为空`，不走 tocUrl），简介按 `<usehtml>` / `<md>` / `<useweb>` 前缀分流（三前缀原样存，否则 HTML→文本）。
5. **A20**：detail 在 tocUrl==bookUrl 时把 body 存 `book.tocHtml`；toc 在 `bookUrl==tocUrl` 且 tocHtml 非空时直接解析不发请求；detail 在 infoHtml 非空时直接解析不发请求。
6. **A22**：单链 nextTocUrl 串行 while 跟到底（visited 集防环，排除 redirectUrl 自身，上限提到 200 并记日志报实际页数）；多链并发时页序号随任务带上（队列里第 k 个地址即第 k 页，page 1=首页，k-th 发现=第 k+2 页，多链页不跟自己的 next 链接，Legado `getNextUrl=false` 语义）；删了 `tocPageNumber()` / `fetchTocPage()`。
7. **A23**：toc 合并后按 url（回退 name）去重，首次出现顺序。
8. **A13/A24**：新增 `stripListRulePrefix` helper（`-` 倒序、`+` 只剥前缀），search/explore/toc 在 evalList 前剥前缀并按标志反转；未改 `ReadRule.evalList`。
9. **A26**：isVolume 章节保留，无链接时 url = title + index 合成；content 遇卷章节（`isVolume && url.startsWith(name)`）直接返回 tag，不抓取。
10. **A27**：toc 补读 isVip/isPay/updateTime；updateTime 字数拆分照 Legado 正则精确做（数字进 wordCount、余文进 tag）。
11. **A28**：toc 前跑 preUpdateJs（失败只记日志），拉完后 formatJs 用 ReadJs 逐章改标题（失败记日志继续；因 ReadJs 不绑 `index`，前面拼 `var index = N;`）。
12. **A25**：全部页都空抛 `Exception("目录为空…")`；部分页失败只记日志（`toc incomplete... failedPages=X/Y`）。
13. **A29**：toc 加 `TOC_JOBS`（`ConcurrentHashMap<String, Future<List<ReadChapter>>>`，key=源+bookUrl+tocUrl），后到的调用方等第一个的结果（`ExecutionException` 解包 cause，`InterruptedException` 重置中断位）。
14. **A30**：toc 返回后回写 totalChapterNum/latestChapterTitle/lastCheckCount（仅增长时）/lastCheckTime。
15. **A31**：contentRule.content 为空直接返回章节 URL 本身，不发请求。
16. **A32**：content 加 visited 集；新增 `content(src, chapter, nextChapterUrl)` 重载（旧签名委托传 null），命中下一章 URL 即停；nextContentUrl 改 evalList 取列表，>1 按列表顺序拉取拼接（顺序拉取，并发未做）；单链上限 50 页。
17. **A5**：content 补 subContent 拼接（取到后拼在正文后；是 URL 时再抓一次）和 title 回写（正文页取章节名回写 chapter.title；标题含 `<img>` 时拆出 URL 存 `chapter.tag`——ReadChapter 无 imgUrl 字段，已注明）。
18. **A33**：正文拼完为空（且非卷章节）抛 `Exception("内容为空")`。
19. **A36**：JSON 分支规则取空时 part = `""`（走 A33 报错，不回退整段原始 JSON）；JSON 分支调 6 参 `evalString(..., unescape=false)`。
20. **A6**：type 分支——音频/视频（1/4）跳过 HTML 净化取链接；图片型（2）正文后附绝对 img URL；文件型（3）见第 4 条 downloadUrls。
21. **A37**：explore 允许 ruleExplore==null（`exploreRule()` 按字段回退搜索规则，删了原先的 throw）；ReadingExploreActivity 的 `ruleExplore != null` 源过滤行已同步去掉。

## 七、搜索/发现界面层

- **跨源去重合并**：`mergeAndSort()` 按规范化后的书名+作者合并（`LinkedHashMap`，首个来源的书作代表，累积来源名），结果改扁平列表；行底加一行小字“来源：N 个源”。
- **四档相关性排序**：书名/作者等于关键词 → kind 含关键词 → 书名/作者包含关键词 → 其他；每档内按来源数倒序（稳定排序）。kind 档依赖流程层第 4 条把 kind 读出来（已接线，实测生效）。
- **关键词预处理 +“精确”开关**：`preprocessKeyword()` 剥 `X:` / `X：` 前缀和 `@...` 后缀；搜索框旁“精确”小字 Toggle（默认关，开启主色加粗，点后自动重搜），精确开时丢弃 other 档。
- 有界线程池 `newFixedThreadPool(6)` + CompletionService + 30 秒单源超时（超时取消并标失败，其他源继续）；page 参数透传到 `ReadEngine.search(src, key, page)`（新 `searchAll(key, int page)` 重载；“加载更多”按钮没加，page 仍为 1）。
- `formatBookName` / `formatBookAuthor`（去 `《》`、空白、`作者：` 前缀，另去尾部“ 作者xxx” / “ X 著”、作者尾部“ 著”）；`enabledExplore` 过滤已加，`ruleExplore != null` 过滤已去掉（只留 exploreUrl 非空）。

## 八、验证

### 真 javac：PASS
JDK 17，`--release 8`，json-20240303.jar 在 android.jar 之前，webmonkey-ri 的 reading 包 + fix49 全部 8 个文件 + MainTabs 一起编：**EXIT=0，0 错误**（只有 deprecation 提示）。

### 各批本地测试（分批做时跑的）
- ReadSource/ReadBook/ReadCookieStore：**68/68 pass**
- ReadRule：**54/54 pass**
- ReadJs：**70/70 pass**；ReadJs 后续项：**49/49 pass**
- ReadEngine fetch 层：**58/58 pass**（本地回环服务器 + 真网回归）
- 搜索/发现界面：**18/18 pass**（逻辑单测）
- 流程层本地：**70/70 pass**（内嵌 HttpServer + 手工书源；测出并修了 2 个真 bug：kind 多值取法未把列表项元素传进 evalStringList；`parseContentPage` 对 evalList 返回的 Element 直接 `String.valueOf` 会得到 outer HTML 而非 URL——已加 `nextUrlToString`）

### 最终集成实测（组装后的 fix49 全部文件，25/25 pass）
源：`sources_0_brif.json`（21 个源），关键词“斗罗”，`-Djava.net.preferIPv4Stack=true`：

| 检查 | 结果 |
|---|---|
| 搜索 手机看书 | 20 条 PASS |
| 搜索 精品小说 | 20 条 PASS |
| 搜索 PO18 | 20 条 PASS（首次调用；见 §九波动说明） |
| 搜索 阅友小说 | 5 条 PASS |
| 搜索 滋滋读书 | 20 条 PASS |
| 发现 手机看书 p1/p2 | 各 20 条 PASS |
| 发现 精品小说 p1/p2 | 各 20 条 PASS |
| 发现 PO18 p1 | 30 条 PASS |
| 发现页标题无乱码（A1） | 手机看书/精品小说/PO18 首标题均为正常中文，无 U+FFFD PASS |
| 发现 kind 字段读到 | 手机看书 20/20、精品小说 20/20 PASS |
| 端到端 阅友小说 | 详情 kind=`分类：玄幻奇幻,完结`（多值逗号拼在真数据上生效）；目录 733 章，index 严格递增、无重复 URL；正文第 366 章长 2270 PASS |
| 端到端 手机看书（gb2312 源） | 详情 kind=`同人,2026-11-12`；目录 175 章，index 递增、无重复 URL；正文第 88 节长 3820 PASS |

### 回归检查（fix45 / fix47 / fix48 都在）
- fix45 搜索：手机看书/精品小说/PO18 各 20 条、阅友 5 条、滋滋 20 条——PASS。
- fix47 发现分页：手机看书/精品小说 p1/p2 各 20 条、PO18 30 条——PASS。
- fix48：`applyPageBranch` 3 处、`x-www-form-urlencoded` 2 处、`decodeBody` 3 处、`ReadCookieStore`（ReadEngine 5 处）、`checkLogin` 15 处、`encodeFormParams` 2 处、`encodeUrlQuery` 2 处——全部在。
- fix49 关键标记：`fetchWithMeta` 15 处、`createSymmetricCrypto` 16 处、`mergeAndSort` 2 处、`applyContentReplace` 3 处、`TOC_JOBS` 3 处。

## 九、已知限制 / 有意偏离 / 未完成项

- **A24 未完全对齐**：JsoupXpath 2.5.3 对 `//a@href` 仍返回 `a` 元素本身（outerHtml），不是 Legado 的空；`//a/@href` 正常。严格的空值需要单独的非法 XPath 检测，没做。
- **timeFormatUTC 的 sh 是毫秒**：源里传小时数会算错（Legado 同名参数也是毫秒，按 Legado 写的源没问题）。
- **isOnlineTxt 目前是 body 判断**（首页 body 首字符非 `<` / `{` / `[` 即 TXT）；Legado 本义是书级（`!isLocal && type==text`）。HTML 承载的纯文本章节在本版拿不到 `　　` 缩进；如要 Legado 的书级规则，是一行改动。
- 非卷章节 URL 为空时直接丢弃（旧行为）；Legado 会代入 baseUrl，但那样会把目录页当正文抓，故意没跟。
- 多链卷章节的 URL 合成下标基数用 `(pageNo-1)*100000`（并行解析时各页大小未知）；串行用累计章数。
- subContent 对所有 type 都直接拼在正文后；Legado 把音频/视频的 subContent 存 lyric/danmaku——本项目无此字段。
- formatJs 返回空时不覆盖标题（防空白标题；Legado 会设空）。
- 标题 `<img>` 拆出的 URL 存在 `chapter.tag`（无 imgUrl 字段）。
- 内容单链上限 50 页（旧代码 10 页；Legado 无上限，visited 集是真正的防环保护）。
- **loginCheckJs 的旧写法风险**：按 Legado 语义，loginCheckJs 在每次请求后都跑；如果某源的 loginCheckJs 写成旧的布尔式、在正常页上恒返 false，会**每次请求都触发一次登录**。防递归保护在（不会死循环），但重复登录拦不住。这是 Legado 的语义本身，旧代码只在搜索/发现前跑一次所以没暴露。
- POST 的 query string 原样保留（Legado 在 POST 时会丢掉 query，没对齐）。
- ReadCookieStore 未做：4096 字节截断、session/持久分桶、父域回退。
- t2s/s2t 约 330 个常用字，不是全量映射。
- 搜索/发现界面：前缀剥离放宽到 1–2 字符（Legado 只剥单字母；任务测试要求 `xx:斗罗`→`斗罗`。副作用：“Re:从零开始”这类书名也会被剥前缀，代码里有注释）。
- 波动说明：PO18 搜索首次调用 20 条，紧接着的重复调用返 0 条（疑似站方限速；各批单独测时 PO18 均为 20 条）。滋滋正文端到端在流程批实测时因站方 Cloudflare 502 未测通（搜索 20 条、详情+目录 110 章在重试时走通，正文又 502），本次最终集成只测了滋滋搜索，未重测其正文；待站恢复后重测。
- **未在真机验证**；未做 webJs / sourceRegex / imageStyle / payAction / callBackJs、发现筛选器、搜索/正文缓存、UA 可配（任务明确不做，属 B 类）。

## 十、解压方法（Termux，一整块复制）

```sh
cd ~/webmonkey
unzip -o ~/Download/reading-fix48.zip
unzip -o ~/Download/reading-fix49.zip
grep -c "applyPageBranch" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java
grep -c "fetchWithMeta" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java
grep -c "mergeAndSort" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingSearchActivity.java
git add -A && git commit -m "phase12 fix49: legado audit batch 2 (rule/js/fetch/flow/search-ui)" && git push
```

- `applyPageBranch` 应输出 **3**（fix47 在）
- `fetchWithMeta` 应输出 **15**（fix49 fetch 层在）
- `mergeAndSort` 应输出 **2**（fix49 搜索界面在）
- **顺序：先 fix48，后 fix49。** 两个包都含 ReadEngine.java 等同名文件，fix49 的是新版，必须后解。
