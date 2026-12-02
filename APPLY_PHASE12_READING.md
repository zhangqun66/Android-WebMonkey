# Phase 12：阅读模块（菜单「阅读」，在影视下面）— 完整解析引擎移植

## 背景

用户要把开源阅读整合进来，确认用 `refgd/legado`（阅读R，Legado 的 fork）。
`gedoor/legado` 上游已删库，只剩公告，没法直接用；`refgd/legado` 代码是全的，
但它是 Kotlin 2.3.10、AGP 8.13.2、compileSdk 36、全套 AndroidX、Room 等，
和 WebMonkey（Java 8、无 AndroidX、无 Kotlin、AGP 9.1.1、compileSdk 37、
老式 buildscript）硬拼等于把两个完整 App 合成一个，冲突大、包体大。
用户后来明确：轻量版解析不全没意义，要把完整解析引擎整个搬过来。
所以改为纯 Java 移植：不引 Kotlin/AndroidX/协程，把 Legado 解析核心
（AnalyzeRule / AnalyzeByJSoup / AnalyzeByJSonPath / AnalyzeByXPath /
AnalyzeByRegex / RuleAnalyzer / AnalyzeUrl / WebBook）的逻辑按 Java 8
重写进 `ReadRule` + `ReadEngine`，分两阶段做。

## 改了什么

### 入口（3 处）
- `res/values/strings.xml`：加 `menu_reading` = “阅读”。
- `res/menu/impl_menu.xml`：在 `menu_spider`（影视）下面加 `menu_reading`。
- `BrowserActivity_Base.java`：`onOptionsItemSelected` 里 `menu_reading`
  直接进 `ReadingHomeActivity`（不用选线路，和影视不同）。
- `AndroidManifest.xml`：注册 5 个阅读 Activity。

### 新代码（`.../webmonkey/reading/`，Java 8、无 lambda、无 AndroidX）
- `ReadSource.java`：书源模型，兼容 Legado JSON 字段
  bookSourceUrl/Name/Group/Type、searchUrl/exploreUrl/header/enabled、
  loginUrl/loginUi/loginCheckJs、
  ruleSearch/ruleBookInfo/ruleToc/ruleContent/ruleExplore（对象或 JSON 字符串都接受）。
  `parseMany()` 接受单个对象或数组。
- `ReadBook.java`：书 + 章节模型（Serializable，Activity 间 Intent 传）。
- `ReadStore.java`：SharedPreferences "reading" 存书源 / 书架 / 阅读进度 /
  字号，不建数据库、不引 Room。
- `ReadRule.java`（新增，完整移植第一阶段）：Legado 规则语法。
  @json:/@css:/@xpath:/@regex: 前缀（不写前缀按内容自动判断：$. 走 JSON、
  // 走 XPath，其余走 CSS）；&&/||/%% 组合（括号/引号内不切）；
  {{...}} 内嵌规则；Jayway JsonPath 全语法；JsoupXpath 全语法；
  @text/@href/@src/@html/@attr 后缀；replaceRegex（每行“正则##替换”）；
  字段规则里的 "规则1##规则2" 只取第一段。
- `ReadEngine.java`：五步解析（搜索/详情/目录/正文/发现）。
  网络用 HttpURLConnection（和 SpiderCms 同一套做法）；
  搜索/详情/目录/正文都走 ReadRule，不再是轻量版的简单 JsonPath/CSS；
  目录和正文支持 nextTocUrl / nextContentUrl 下一页（最多跟 5 页防死循环）；
  正文支持 ruleContent.replaceRegex；发现页用 exploreUrl + ruleExplore。
  searchUrl 支持 Legado 的 `url,{"method":"POST","body":...}` 写法，
  body 里的 searchKey / searchPage 会替换；
  相对链接按书源/当前页补全；正文 <br>/<p> 换行保留。
  依赖：Jsoup 1.15.3（和 catvod 同版本）+ Jayway json-path 2.10.0
  + JsoupXpath 2.5.3（都是纯 Java，和 Legado 用的版本一致），
  显式加进 WebMonkey 的 build.gradle。
- `ReadJs.java`（新增，第二阶段）：@js: 用 Rhino 1.7.14 跑，java.ajax/
  connect/get/post、source/book/chapter 的 get/put、base64/hex/md5/
  urlEncode/timeFormat、@put:/@get: 变量、<js> URL、loginUrl +
  loginCheckJs 都接了；loginUi / webJs / webView 不支持。
  依赖：org.mozilla:rhino:1.7.14（纯 Java，和 Legado 同款引擎）。
- `ReadingHomeActivity.java`：书架首页。书架列表（点书继续读、长按继续读/
  看目录/移除）、搜索框、书源、导入本地 TXT。
- `ReadingSearchActivity.java`：多书源并行搜索，结果陆续追加，点一本进详情。
- `ReadingDetailActivity.java`：书详情 + 目录。进页按 ruleBookInfo 补简介/
  目录地址，再按 ruleToc 拉目录；本地书直接用自带章节。
- `ReadBookActivity.java`：阅读页。ScrollView + TextView 滚动阅读，
  上一章/下一章/目录/字号 +/-，换章自动存进度。
- `ReadingSourceActivity.java`：书源管理。粘贴 Legado 格式 JSON 导入，
  点一条启用/停用，长按删除；用了 JS 规则的书源导入时提示。
- `ReadLocalTxt.java`：本地 TXT 按“第X章/回/节”分章，正文存
  getFilesDir()/reading/ 下，章节只记起止偏移，读时现取。

## 日志（和原来一样）
- 阅读每一步都用 SpiderLog.log 写进 Download/spider-debug.txt（和影视
   spider 用的同一个日志文件，带时间，异步落盘不卡主流程）：
  搜索开始/结果数、详情/目录/正文结果、每次 fetch 的方法/地址/HTTP 码/
  字节数、JS 开始/成功/失败、书源导入开始/结果、TXT 导入开始/字节数/
  章数/失败、书架/书源存取结果。出错时记 err=异常，不再静默吞掉。
  出问题时先看这个文件，就知道卡在哪一步。
  注意：日志里不记书源 JSON 全文和正文内容，只记地址、数量、错误。

## 修复（2026-12-01，用户实测反馈）
- TXT 导入闪退重启：原来在主线程整本读 + 正则分章，大文件直接 ANR
  被系统杀掉重启。改成后台线程导入（先 Toast“正在导入，请稍等…”），
  读章节时也不再整本读进内存，改按字符偏移流式跳过再读本章。
- 搜不到/不知道在哪输入：书架顶上的输入框提示改成“点这里输入书名，
  再点‘搜索’”，键盘上的搜索键也能直接搜；书源页加了“回书架搜索”
  按钮和提示，导入完点它回书架搜。
- 避开系统状态栏：targetSdk 35 下 Android 15 强制 edge-to-edge，
  状态栏会盖住阅读页顶部。5 个阅读页面都在 setContentView 前调
  ReadUi.avoidStatusBar，按系统 status_bar_height 预留顶边距，
  再按 WindowInsets 报上来的真实高度重算一次，不叠加。
- 书源规则里的 webJs / webView（要 WebView 跑页面 JS，本模块没有
  WebView 登录流程）：遇到就报错 + Toast，不静默失败。导入时也会提示
  有几个书源用了 webJs/webView。
- @js: 已接（第二阶段，见 ReadJs）：用 Legado 原版同款 Rhino 1.7.14
  跑，java.ajax/connect/get/post、source/book/chapter 的 get/put、
  base64/hex/md5/urlEncode/timeFormat、@put:/@get: 变量、<js> URL、
  loginUrl + loginCheckJs 都接了；loginUi（要弹 WebView 登录页）
  不支持。JS 执行 15 秒超时中断，避免死循环卡住搜索线程。
  注意：没用 QuickJS——项目里的 QuickJS wrapper 只被 catvod 的 jar
  内部用，Java 侧没有公开桥接 API，而 Legado 的 JS 本来就是按 Rhino
  的 Java 互调写的，用 Rhino 才能原样跑。
- 不支持音频书、漫画、视频、RSS、订阅、AI、EPUB（只支持 TXT 本地导入）。
- 阅读页是滚动阅读，不做仿真翻页；没有夜间模式以外的主题切换，
  颜色走 SpiderTheme（和影视页一致）。
- 不内置任何书源：第一次用书架是空的，用户自己导入书源 JSON，
  或导入本地 TXT。

## 验收清单
1. 主菜单里影视下面有“阅读”，点进去是书架页。
2. 书源页粘贴一个 Legado 格式 JSON（不含 JS 规则的）能导入，列表里出现，
   点一下能启用/停用，长按能删除。
3. 书架页搜书名，多书源能出结果，点一本进详情，目录能拉出来。
4. 详情页点“开始阅读”能读正文，上一章/下一章能切，字号 +/- 生效，
   退出再进能从上次章节继续。
5. 导入一个本地 TXT，能分章，书架里显示“（本地）”，能读。
6. 用了 webJs/webView 规则的书源：搜索/正文会明确提示不支持，不闪退、不卡死。
   用了 @js: 规则的书源：能正常搜、读（java.ajax/connect、加密/解密等常用写法）。
7. 其余照旧：影视、播放器、线路、蜘蛛都不受影响。
8. （第一阶段新增）用了 @xpath:、@json:、&&/||、{{...}}、replaceRegex、
   nextTocUrl/nextContentUrl、发现页的书源也能解析，不只纯 CSS/简单 JSON 的能跑。

## 验证
- 本机没有 Java/Android SDK，没法本地编。照例由 Actions 验编：
  `./gradlew assembleWithAllLanguageTranslationsWithAdBlockDebug`。
- 代码层面已自查：新文件花括号/圆括号平衡、无 lambda、无 AndroidX、
  Intent extra 的 key（book/chapter/keyword）和调用方一致、
  Manifest 注册的 5 个 Activity 和类名一致。
- 已知风险：新增的 json-path 2.10.0 和 JsoupXpath 2.5.3 是新依赖，
  如果 Actions 报重复类（比如 json-smart / jackson 冲突）或版本冲突，
  以日志为准再调（优先 exclude 冲突的传递依赖，不降版本）。

## 2026-12-01 修复（f2244dd 之后）
- 点 TXT 退出：原来整本书（几百上千章）用 Intent 序列化传，超 Binder 1MB 就闪退。改成
  ReadBookHolder 内存缓存，Intent 只传 bookUrl + 章节下标；缓存没了按 bookUrl 去书架找。
- 超长章闪退：一章就是整本时（TXT 没分出章），一次塞进 TextView 会卡死。改成按 3 万字
  一段显示，顶部出现“上页/下页”翻段。
- 搜索没结果：修了 `{{searchKey}}` 占位没替换干净的 bug（原来会变成 `{{%E4%...}}` 发出去，
  书源返回空）；搜索页现在逐个书源显示“源名：N 条 / 失败（原因）”，不用再猜是哪个源的问题。
- 仍需用户提供：搜的书名、用的哪个书源、Download/spider-debug.txt 的尾部，才能定位个别书源搜不到。

## 2026-12-01 修复（搜索日志定位后）
日志（搜“大明”，21 个书源）显示搜索失败的三个真原因，都已修：
- 相对地址：多数书源 searchUrl 是相对路径（/search.php?...），以前直接 new URL 报
  no protocol，整源搜不到。现在 fetch 按书源地址补全相对地址。
- 占位不对：这些书源用的是 {{key}} 不是 searchKey，以前没替换，地址里还留着 {{key}}。
  现在 URL 里 {{key}}/{{searchKey}}/searchKey 都替换（URL 编码），POST body 里用原文；
  且先切开 url 和 ,{"method":...} 再分别替换，body 里的关键词不再被错编码。
- URL 里的 JS 段：{{cookie.removeCookie(source.getKey())}} 这类段以前直接当地址发。
  现在当 Rhino JS 跑（补了 cookie 对象和 source.getKey()），跑失败替换成空串继续。
- CSS 简写：class.bookbox@class.p10 这类规则以前直接扔给 Jsoup 报 SelectorParseException。
  现在 class.xxx->.xxx、id.xxx->#xxx、tag.xxx->xxx，@class.p10 取点前一段当属性名。
- 仍有个别源搜不到是源本身问题：八足 HTTP 403（站方拦了）、梧桐中文没有 searchUrl。
- TXT 自动分章节：标题格式扩充（第X章/回/节/篇/卷/集/话、卷X、Chapter X、序章/楔子/
  番外、数字序号 1、xxx 等，标题行限长防误切）；一行标题都找不到时整本按约 5000 字
  自动切成“第1章/第2章…”；某章超过 3 万字时再按约 5000 字切开（原标题后加（2）（3））。
  注意：已导入的那本不会自动变，要先从书架移除再重新导入。

## 2026-12-01 修复（第二份日志定位后）
日志（21:25 搜“大明”）显示新进展和新问题：
- 相对地址、{{key}}、URL 里 JS 段都好了，多数源能拿到 200 响应。但三类新错：
  1. @ 链式规则：h3@a、hidden-xs@img、@onclick@js:... 这类写法以前只剥最后一层 @，
     剩下的 h3@a 扔给 Jsoup 报 SelectorParseException，整源搜不到。现在 ReadRule 按 @
     链式解析：每段或是子选择器（h3、a、img、class.p10、.hidden-xs）、或是属性名
     （text/href/src/onclick/class）、或是 @js:（result 是上一步的值），h3@a 就是
     “h3 里找 a 取文本”。裸词不是已知标签时当 class 名（hidden-xs -> .hidden-xs）。
  2. POST 小写：有的书源写 "method":"post"，HttpURLConnection 只认大写，报
     ProtocolException。现在解析时转大写。
  3. Rhino 在手机上跑不起来：1.7.14 的 JavaMembers 引用了 javax.lang.model.SourceVersion，
     安卓没有这个类，JS 一跑就 NoClassDefFoundError。降到 1.7.13（安卓上能用的版本）。
- TXT 目录：21:24 日志里那本《大明极品书生》还是旧导入的 1 章（144 万字一章），
  日志里没有新的导入记录。自动分章只在重新导入时生效：装新 APK 后，先长按旧书从书架
  移除，再重新导入，导入完会提示“已导入：XXX（N 章）”，日志里也有 import txt ok。

## 2026-12-01 修复（第三份日志定位后）
- 搜索有进展：JS 能跑了（Rhino 1.7.13 生效），阅友小说 5 条、永远的神小说 9 条。
  但同模板的几个源（滋滋读书等）拿到 200 响应还是 0 条。加了诊断：日志里现在记
  listItems（列表找到几条）和第一条的书名/地址取值，下次看日志就知道是列表没找到
  还是字段规则不对；单个字段失败只记日志、不拖垮整次搜索/目录/详情。
- 目录拿不到：详情页一个字段规则坏了会拖垮整个目录（报 String must not be empty）。
  现在详情/目录/搜索的每个字段都单独隔离，坏字段只记日志；空选择器不再传给 Jsoup。
- 本地 TXT 目录：不用再删了重导。书架长按本地书多了“重新分章”，直接按新规则重切；
  打开本地书的目录页时，如果只有 1 章也会自动重切。旧书重切后章数会变成一两百章。
- 书源管理长按多了“复制书源 JSON”：哪个源搜不到/目录拿不到，长按它复制 JSON 发给我，
  我按它的实际规则修，不用再猜。

## 2026-12-01 修复（## 替换语法 + 日志刷屏）
- 目录 0 章的原因：章节名规则是 Legado 的 `text##正则` 写法，意思是“取文本，再删掉
  正则匹配的部分”（比如去掉“正文卷.”“VIP章节.”这些卷标）。引擎之前不认 `##`，
  把整串当 CSS 选择器扔给 Jsoup，每章都报 String must not be empty，章节名全空，
  目录就 0 章。现在 `##` 按 Legado 语义支持：前面取值，后面每段正则从结果里删掉；
  括号/引号/{{...}} 里的 `##` 不切；正则写坏了跳过那段。
- 日志刷屏：同一个字段同一种错只记一次（最多记 200 种），几百章的目录不会再把
  日志刷爆；其余重复失败不再重复记。

## 2026-12-02 修复（带序号的选择器 a.0/a.1）
- 00:45 日志的诊断起了作用：滋滋读书等 8 个同模板源列表都找到 20 条，书名也取到了，
  但地址全空，bookUrlRule 是 `a.0@href`。Legado 里 `a.0` 是“第 1 个 a”、
  `a.1` 是“第 2 个 a”，Jsoup 会把 `a.0` 当成 class 名叫 0 的 a，永远选不到，
  书就被过滤掉，搜出来 0 条。现在链式解析支持 `tag.N`（a.0、div.list.2 这类），
  先按前半段选出所有元素再取第 N 个；列表规则里也一样。
- 同一个问题也影响梧桐中文（规则是 a.1@text / a.1@href，列表 10 条但书名地址全空）。
- TXT 重新分章已验证：00:44 日志里《大明极品书生》重切成 288 章，正在读第 54 章。

## 2026-12-02 修复（目录拉不到：裸属性规则 text/href）
- 00:54 日志：搜索全通了（8 个模板源各 20 条、梧桐中文 10 条），但点进书拉不到目录，
  阅友和永远的神小说都是 chapters=0。抓了两家的目录页看过：页面里章节都在
  （阅友 813 章、神小说 27 章），问题在规则本身：章节名规则就是单独一个 `text`
  （取当前元素的文本），引擎把它当成“选 class 名叫 text 的元素”，永远选不到，
  章节名全空，目录就 0 章。现在整条规则就是 text/href/src/ownText 这类裸属性名时，
  直接取当前元素自己的文本或属性。同样问题也可能出在别的字段规则上，一并修了。
- 目录也加了和搜索一样的诊断：日志记 listItems 和第一条的章节名/地址，下次再 0 章
  一眼就能看出是列表没找到还是字段规则不对；下一页规则（nextTocUrl）坏了也不再
  拖垮整个目录。

## 2026-12-02 修复（目录分页 + 正文诊断）
- 目录没拉全：滋滋读书那本 100 章的书其实有 5 页目录，只抓了第 1 页。
  原因有两个：一是 JS 里用的 `src` 变量引擎没给（Legado 里 src 就是当前页 HTML），
  下一页 JS 直接报 src is not defined；二是下一页规则返回的可能是好几个地址，
  引擎以前只跟一个。现在 JS 里补了 src（页面 HTML），result 是本页已取到的章节地址；
  目录改按队列跟下一页，最多抓 10 页；规则算不出下一页时，再按页面里的
  index_2.html / xxx_2.html 这类分页链接兜底（第 1 页的链接跳过，不会重复加章节）。
- 正文乱码：章节页只有 8 千多字节，正文却算出 41 万字，明显是取值不对。
  这轮在正文每抓一页记一条诊断（规则、每页取到的字数、下一页地址），下次看日志
  就能定位是哪一步把正文算大了；下一页规则坏了也不再拖垮整章。

## 2026-12-02 修复（正文乱码：替换规则暴涨防护 + 规则日志）
- 用户截图：章节正文显示的是书源自己的清理正则（本章未完.*|第.*[(1/2)]页|(?:...），
  一章被算成 28 段（约 83 万字）。最可能的放大器是 replaceRegex：某一行正则能匹配
  空串（或行首就是 ##，正则部分为空），replaceAll 会在每个字符间隙都插入替换文本，
  正文被撑大几百倍。现在 applyReplace 跳过空正则；单行替换后正文暴涨超 3 倍就
  撤销这行并记日志，不让一章变成几十万字乱码。
- 正文每次抓取先记一条规则日志（content 规则 + replaceRegex 前 200 字），下次再有
  正文不对，直接看日志就知道是规则本身不对还是替换那步出的问题。

## 2026-12-02 修复（构建失败：正则转义）
- fix9 提交 7c4bd38 的 Actions 构建失败（Build debug APK 步骤）。
  原因：fix8 的目录分页兜底里，正则字符串写成了 `\.` / `\d`（单反斜杠），
  Java 字符串里这是非法转义，编译直接报错。已改成 `\\.` / `\\d`。
  教训：以后经脚本批量改 Java 文件，改完要用 Java 语法解析器过一遍再打包。

## 2026-12-02 修复（目录 404：假地址过滤 + 单页失败不拖垮目录）
- 用户日志：滋滋读书/E眼小说网的书，目录只抓到第 1 页的 100 章就报 HTTP 404，
  整个目录直接失败（已抓到的 100 章也丢了）。日志显示下一页 JS 返回了 109 字，
  随后去抓 `目录地址/undefined` 404：JS 里 `url = result[0]` 没取到值，
  数组里全是 undefined，转成字符串就是 "undefined"，当成下一页地址去抓就 404。
  三处修：JS 数组转字符串时丢掉 undefined/null 元素；目录下一页地址过滤掉
  "undefined"/"null"/以 /undefined 结尾的假地址（过滤时把规则记进日志）；
  某一页目录抓失败只记日志跳过，已抓到的章节保留。规则算不出下一页时，
  分页链接兜底（index_2.html 这类）会接上，目录能拉全。
- 同一条日志确认：正文已修好，第五十八章 partLen=818、chars=818，是正常正文；
  replaceRegex 字段本身就是 `##本章未完...`（正则部分为空），fix9 的空正则跳过正好对上。

## 2026-12-02 修复（目录缓存 + 正文分页兜底）
- 目录每次进书都重拉：以前详情页每次都联网拉完整目录，没存下来。
  现在目录拉完存到文件（getFilesDir()/reading/chapters/，按书存，文件里带完整
  bookUrl 校验防串书），进书先用缓存直接显示，不再每次联网；详情页加了
  “刷新目录”按钮，书更新了新章节点它重拉；书架移除一本书时连缓存一起删。
- 一章多页只读了第 1 页：nextContentUrl 规则没算出下一页（日志里 nextUrl 为空），
  循环直接停了。现在规则算不出时按页面里的同章节 xxx_2.html / xxx_3.html
  链接兜底（只认同目录、同章节前缀、页码更大的链接，上一章/下一章不会误跟），
  正文最多跟 10 页；规则日志里也加上 nextContentUrl，方便下次定位。

## 2026-12-02 修复（没目录的书 + 目录多线程）
- 没目录读不了：梧桐中文《大河之西》127 个章节项全被丢掉，章节名规则是
  textNodes（取元素的直接文本节点），引擎不认，当成 class 名去选，名全空；
  现 textNodes 按 Legado 语义取直接子文本（没有时退回整段文本）。
  永远的神小说《风华神女录》《仙子的修行》章节地址规则是
  a@href##.*?(\d+).*?(\d+).*##/go/$1/$2.html，## 后面是成对的“正则##替换文本”，
  以前是把每段都当成要删的正则，正则把整个地址删空；现按成对处理，替换文本里
  的 $1/$2 分组引用保留。拉到 0 章不再存空缓存。
- 目录太慢：以前一页一页串行等，每页 2~5 秒，977 章的书要将近 1 分钟。
  现 4 个线程并行抓目录页，抓完按页码拼回顺序（发现顺序不等于页码顺序，
  比如第 12 页可能比第 4 页先被发现），最多抓 20 页；JS 上下文是 ThreadLocal、
  日志和字段去重都已加同步，并行是安全的。

## 2026-12-02 新功能（导入方式 + 发现 + 封面）
- 导入书源不再只能粘贴 JSON：书源管理里多了“导入书源（本地文件）”（系统文件
  选择器里浏览目录、点一个 .json 文件导入）和“导入书源（网络地址）”（输入
  一个书源 JSON 的网址，下载下来导入），粘贴还在，三种最后走同一个解析。
- 发现（分类浏览）：书架顶上多了“发现”按钮。三级：有发现功能的书源 →
  该书源的分类（exploreUrl 里 “分类名::地址” 或 JSON 对象）→ 该分类的书列表。
  点一本进详情页。没有 exploreUrl / ruleExplore 的书源不出现在这里。
- 封面图片：搜索结果、发现列表、书架都改成带封面的行（封面 + 书名 + 作者/书源），
  详情页顶部也显示封面。封面异步下载 + 8MB 内存缓存，不加 Glide/Picasso 依赖；
  没封面地址的书只显示文字。注意：书架刷新是清掉重填同一个 list（适配器拿的
  就是这个 list 对象，重赋值会不同步）。

## 2026-12-02 修复（构建失败：explore 方法重复定义）
- fix14 构建失败：ReadEngine 里本来就有一个 explore（phase12 就写好的，
  按 exploreUrl + ruleExplore 取书单），fix14 又加了一个同签名的 explore，
  Java 不允许两个同名同参的方法，编译直接报错。这轮把重复的删了，留原来那个，
  只给它补上登录（loginIfNeeded）和规则检查（checkSupported，和 search 一致）。
  另外：本机装了 JDK 17 + 真实依赖 jar（jsoup/Rhino/json-path/JsoupXpath），
  17 个阅读文件已通过真 javac 编译检查，不再只靠语法解析。

## 2026-12-02 修复（正文第 2 页失败整章 + 发现没有下一页）
- 《仙子的修行》（永远的神小说）正文规则是 class.readcontent@tag.div.3@html：
  第 1 页能取到（2618 字），第 2 页的 .readcontent 里不到 4 个 div，链式取到
  空；正文的兜底又把整条规则当选择器扔给 Jsoup（firstSegment 只去 ## 尾巴，
  不切 @ 链），SelectorParseException 直接杀掉整章，第 1 页的 2618 字也丢了。
  这轮：正文每页单独隔离（抓取、解析、兜底都包一层），某一页失败只结束分页、
  保留已拉到的页；兜底改成第一段选择器（新 firstChainSegment，只取 @ 链第 1
  段，再 translateCss）取整块内容，再取不到才结束分页；第一页就失败仍抛错。
  注意：firstSegment 不能改成切 @ 链——field() 靠它去 ## 尾巴，改了会把
  h3@a@href 这类字段规则截断成 h3。
- 发现只有一页：阅友小说这类分类地址是 …/1103/1.html，explore 只拉第 1 页。
  这轮：ReadEngine.explore 加了带页码的重载，{{page}}/{{searchPage}} 由 fetch
  替换，尾巴是数字页码的地址（…/1.html）换成对应页码；发现页书单下方多了
  “上一页 / 下一页”，状态栏显示“第 N 页 · 共 M 本”。没有页码的地址只能拉
  第 1 页。

## 2026-12-02 修复（发现无限滚动 + JSON 数组分类 + 目录 8 线程）
- 发现不要上一页/下一页按钮：改成无限滚动——滑到底自动拉下一页往下追加，
  不清空；一页拉空说明到底了，不再拉；拉失败不推进页码，再往下翻一次重试。
  书不够一屏时首次布局会自动补下一页，直到铺满屏幕为止。
- 好几个发现页没东西：鬼书集网的 exploreUrl 是 JSON 数组
  [{"title":"男生","url":"",...}]，以前没解析，整串 JSON 被当成地址去抓，
  直接 404。现在 exploreCategories 解析这种数组（title/name + url，url 为空
  的是分组标题，跳过）；再加上原来就有的 JSON 对象、"分类名::地址" 行、单个
  地址四种格式都支持。解析不到有效分类时不再拿原串去抓。
- 目录下载久：以前 4 个线程一批一批等齐，最慢的一页（8 秒）拖住整批，7 页
  目录要 28 秒。现在 8 个线程 + CompletionService 流式补位：哪个跑完马上补
  下一页，不等整批；同样 7 页大约 12 秒。瓶颈主要还是站本身慢（每页 3~8 秒），
  线程只是把等待重叠起来，再多加线程也快不了多少。

## 2026-12-02 新版阅读器（整合用户提供的 NovelUiManager）
- 用户说旧阅读界面难看，发来一个 WebView 阅读器 NovelUiManager（1749 行，
  自带 TTS 朗读、谷歌翻译双语对照、划词翻译、字体/行距/背景/夜间模式、阅读
  进度续读、章节列表搜索、章节进度条），要求只整合接口。
- 整合方式：原文件整个拷进 reading 包，只改了 3 处适配——(1) 它用的
  Init.getActivity() 是 TVBox 猫影视的静态 Activity 持有类，本项目没有，
  改成从传进来的 Context 取 Activity；(2) initTTS 加空保护；(3) 加了
  openAt(bookId, title, cover, chapterIndex)，详情页点某章、书架继续阅读时
  能直接落到那一章（原文件只会按自己的历史续读或从第 0 章开始）。另补了它
  引用但没给的 INovelSource 接口（Chapter{id,title} + Callback + 两个方法），
  以及 ReadNovelSource 适配器（目录/正文走已有的 ReadEngine/ReadStore/
  ReadLocalTxt，本地书和网络书都支持，后台线程抓，回调由阅读器自己贴回主线程）。
- 入口：详情页点章节、“开始阅读”、书架点书、长按“继续阅读”都进新版阅读器；
  详情页长按章节进旧版阅读器（退路）。关掉新版阅读器后只关阅读器，不会像原
  文件默认那样再模拟一次返回键把详情页也退掉（注册了一个空的 BackHandler）。
- 注意：新版阅读器的星标收藏、阅读历史、字体等设置存在它自己的文件里
  （novel_collect_legado_integrated.json 等），和书架页的 ReadStore 是两套，
  星标不会同步到书架；翻译走谷歌免费接口（clients5.google.com），要联网，
  翻不出来时会显示“[翻译丢失]”或“[请求异常]”。

## 2026-12-02 原生阅读器（fix19：去掉 WebView）
- 用户装上 fix18 反馈：接进去了，但目录不对、TTS 冲突，要求改成原生界面、不用 WebView。
- 目录不对的原因：目录侧栏用 ArrayAdapter<Chapter> 显示章节，默认调 Chapter.toString()，
  INovelSource.Chapter 没重写 toString()，每行显示的是 INovelSource$Chapter@xxxx 而不是
  章节名。已加 toString() 返回 title。
- TTS 冲突的原因：closeReader 只 stop 不 shutdown，每打开一次书就新建一个 TextToSpeech
  引擎，旧的还在后台占着；而且 ttsInitialized 只在异步 onInit 回调里置位，连续两次
  startTTS 会建出两个引擎。现在 initTTS 加 ttsInitializing 标志防重复创建，closeReader
  调 shutdownTTS() 彻底关掉引擎。
- 原生改法：WebView 换成 ScrollView + TextView（内容本来就是纯文本，不需要 HTML 渲染）。
  保留了原来文件里的菜单、设置、TTS 面板、翻译引擎、历史、收藏，只换渲染层：
  renderHtml() -> renderText()，用 Spannable 拼：标题居中灰色、每段首行缩进 2 字、两端
  对齐（JUSTIFICATION_MODE_INTER_WORD，安卓 8+）、双语译文灰色小字跟在每段下面；
  选词翻译走系统选词菜单（加“翻译”项），结果用 PopupWindow 气泡显示（复制原文/复制译文
  都在）；滑到底自动下一章走 ScrollView 滚动监听（要确实滚过 100px 以上才触发，短章节
  不会连跳）；朗读高亮用 BackgroundColorSpan 标当前段并滚到屏幕中间；自动滚屏用
  Handler 循环 smoothScrollBy 替代 JS 定时器；点按分区（中间呼出菜单、上部上一页、
  下部下一页）和原来一样。
- 状态栏：阅读器 Dialog 原来是全屏沉浸、内容画在状态栏下面。现在取消 FLAG_FULLSCREEN
  让状态栏正常显示，内容顶部按 ReadUi.avoidStatusBar() 留出状态栏高度，和其它 5 个
  阅读页一样的做法。
- 校验：20 个 reading 文件 javalang 全过；grep：createReaderView=2、renderText=6、
  shutdownTTS=2、avoidStatusBar=1、webView（小写字段）=0，剩下 5 处 WebView 都是注释。

## 2026-12-02 fix20：原生阅读器构建失败修复
- fix19 推上去构建失败（run 46690532380，提交 bfb7b9c）。原因：translateSingleWord 里
  划词翻译结果 result 在上面被重新赋值过（result = resBuilder.toString()），不是
  effectively final，lambda 里不能直接引用——mHandler.post(() -> showTranslatePopup(text, result))
  编译不过。原来那段代码用的是 final 的 safeOriginal/safeResult（给 JS 做转义用的），
  改原生时顺手换成了 text/result，没注意 result 被改过。已改成先拷两份 final 的
  finalOrig/finalTrans 再进 lambda；原来给 JS 转义的两行也删了（原生气泡不需要转义）。
- 教训：改掉 JS 调用点时，凡是进 lambda 的变量都要确认是 final / effectively final；
  javalang 只查语法，查不出这类错误。

## 2026-12-02 fix21：TTS 提示、字体设置、点按唤出、选词菜单
- 用户 03:35 反馈（fix20 日志，内容加载都正常：奇人小说网 1~3 章、一流书院
  5/262/263 章，分 3 页抓全了）：(1) 提示 TTS 架构冲突；(2) 界面字体设置了没反应，
  下面的设置也不理；(3) 唤起功能界面不稳定；(4) 界面上有一个固定的透明方框。
- (1) TTS 架构冲突：initTTS 原来读系统默认引擎名硬传给 TextToSpeech 构造器，
  手机上那个引擎不可用时系统换一个能用的，同时弹“架构冲突被降级”的提示。
  已改成不传引擎名，让系统自己挑默认引擎，警告提示整个删了；语言不支持中文时
  仍有单独的提示。
- (2) 字体设置没反应：renderText 里正文用的是 setTextSize(COMPLEX_UNIT_PX, 24)，
  24 物理像素在高密度屏上只有约 7sp，A+ 一次只大 2 像素，根本看不出来；原 WebView
  版的 24px 是按密度换算的，相当于 24sp。已改成 COMPLEX_UNIT_SP（正文两处），
  标题/译文的 AbsoluteSizeSpan 也从 px 改成 dip。设置里的数字现在就是 sp，24 是
  正常阅读大小，点一次 A+ 大 2sp，看得见。
- (3) 唤起（点按呼出菜单）不稳定：点按监听只挂在 TextView 上，短章节正文盖不满
  一屏时，点正文下面的空白区落到 ScrollView 上，什么都不发生——有时有点反应有时
  没有。已把点按监听抽成共用字段，TextView 和 ScrollView 都挂上；再加
  setFillViewport(true) + 正文高度 MATCH_PARENT，让正文区永远盖满整个屏幕。
- (4) 透明方框：最可能的是选词时系统浮出来的选词工具条。原来 WebView 版是把系统
  菜单清空、只用自己的气泡；原生版漏了这一层，系统菜单会掺进来。已在
  onCreateActionMode 里 menu.clear()，只留“翻译”和“复制”两项。如果装上以后那个
  框还在，需要用户说一下它在屏幕什么位置（上/中/下/右边）、什么时候出现、最好截个图。

## 2026-12-02 fix22：点按没反应、进来自动滚屏、系统默认 TTS
- 用户 03:50 反馈（fix21 已装）：点按没反应——原来 WebView 版点一下就唤出菜单
  （设置字体、翻译等），原生版点了没反应；进来会自动滚动；又问别的阅读器都能调
  默认系统 TTS，我们为啥不行。
- 点按没反应：原来手写的 15px/400ms 点按判定，在可选词的 TextView 上不可靠——
  点按经常被当成选词/滚动，菜单出不来。已改成系统手势识别（GestureDetector 的
  onSingleTapUp），只观察不消费事件，滚动、长按选词都不受影响；点按分区不变
  （中间呼出菜单、上部上一页、下部下一页）。
- 进来自动滚动：loadSettings 默认 scrollSpeed=5，isPageAutoScroll=(scrollSpeed>0)
  就是 true，open() 里又调了 applyAutoScroll()，等于每次打开都在自动滚。原来
  WebView 版的自动滚屏只在设置里拖动滑杆时才启动，进来并不自动滚。已把 open() 里
  的 applyAutoScroll() 去掉，自动滚屏只由设置滑杆控制（关阅读器时也会停掉）。
- 系统默认 TTS：本来就可以调，fix21 已经改了——initTTS 原来读系统默认引擎名硬
  传给构造器，手机上那个引擎的本地库和 App 架构对不上，系统换了一个能用的，
  代码还弹“架构冲突被降级”的提示，看起来像不行。别的阅读器就是不传引擎名、
  让系统自己挑默认引擎，我们现在也是这样（new TextToSpeech(act, listener)，
  不带引擎名）。如果默认引擎不支持中文，仍会提示“不支持中文朗读”，那是系统
  引擎缺中文语音数据，要去系统设置里装中文语音。
- 移植完整度：功能上都搬过来了（菜单、字体、翻译、朗读、双语、目录、设置、
  背景、自动续读），出问题的是点按判定和自动滚屏启动时机这两个交互细节，
  不是缺功能。

## 2026-12-02 fix23：底部导航栏、TTS 默认语音、目录侧栏刷新+简介
- 用户 04:06 三点反馈：(1) 阅读界面没考虑底部状态栏；(2) TTS 不是系统默认的，
  语调奇怪，感觉被改了；(3) 界面改了，刷新目录是不是该整合到阅读器目录里。
  用户 04:08 又问：目录上部能不能显示简介。
- (1) 底部导航栏：原来 ReadUi.avoidStatusBar 只留了顶部，底部菜单/最后一行
  正文会被三键导航栏或手势条盖住。已改成上下都留：按 navigation_bar_height
  预留底边距，再挂 WindowInsets 监听按系统真正报的底部高度重算。其它 5 个
  阅读页（书架/搜索/详情/书源/发现）也一起受益，底部不再被导航栏盖住。
- (2) TTS 默认语音：fix21 只改了引擎（不传引擎名=系统默认引擎），但朗读时
  又调了 setLanguage(Locale.CHINA)，引擎会按它自己的默认挑一个中文语音，
  未必是用户在系统设置里设的那个，所以语调听着不对。已改成：优先用
  tts.getDefaultVoice()（系统默认语音），只有默认语音不是中文时，才按中文
  去要一个中文语音。另外每次初始化成功都把实际用的引擎和语音名记到日志
  （native reading tts engine=... voice=...），下次发日志能看到底是哪个
  引擎在读。
- (3)(4) 目录侧栏：标题行右边加了“刷新”按钮（不走缓存重抓目录：本地书重新
  分章，网络书清缓存重抓，和详情页的“刷新目录”一个意思；抓回来尽量留在
  当前章，当前章找不到了回第 1 章）。标题行下面加了书名、作者·共 N 章、
  简介：简介默认只显示 4 行，点一下展开全文，再点收起来；没有简介的书
  （本地 TXT、没简介规则的源）整个不显示，不留空位。

## 2026-12-02 fix24：发现 0 结果、TTS 语音手动选择
- 用户 04:30 日志（fix23 已装，navbar=132 说明底部留白生效了）：发现页两个问题——
  38文学网 list4/list8 报 HTTP 521；滋滋读书 list4/1.html 200、21252 字节但 results=0。
  另：TTS 还是原来的声音，系统已经设了默认，没去调用。
- 发现 0 结果：滋滋读书的列表页明明有 20 个 div.col-12.col-md-6（和搜索页同一个
  结构，搜索能出 20 条）。原因是发现只拿 ruleExplore 的字段规则，ruleExplore 里
  没有 name/bookUrl 这类字段时（有些源只写了 bookList，字段全靠搜索规则），每条
  的名字和地址都取空，全被“名字和地址都非空才收”那道过滤筛掉了。已改成：发现的
  每个字段规则（name/author/intro/coverUrl/bookUrl）ruleExplore 里没有就用
  ruleSearch 的；bookList 抓不到东西时也用搜索的 bookList 再试一次；并加了
  诊断日志（explore list rule=... listItems=N，0 结果时附首条的名字/地址）。
  38文学网的 521 是站那边拦了（Cloudflare 之类），代码修不了。
- TTS 还是原来的声音：日志证实引擎是 com.google.android.tts（谷歌引擎）、语音是
  zh-CN-language，语速 1.0——但这只是引擎给中文的通用语音，不一定是用户在系统里
  设的那个。系统默认语音不一定是中文（手机系统语言是英文时默认语音就是英文），
  getDefaultVoice() 拿不到用户在系统里设的中文语音。已在朗读面板加了“朗读语音”
  一行，点一下列出引擎的全部中文语音，选中的记下来，下次打开还用它；初始化时
  优先用手动选过的语音，再用系统默认语音，最后才按中文去要。日志也加了系统默认
  引擎（defSynth）、全部中文语音清单（zhVoices）和语速，下次发日志能看到底有
  哪些语音可选。

## 2026-12-02 fix25：TTS 终于用系统默认引擎（搜狗）
- 用户 04:40 日志（fix24 已装）证实了问题：tts engine=com.google.android.tts，
  但 defSynth=org.nobody.sgtts——系统默认引擎是搜狗，App 实际用的却是谷歌。
  fix21 以来“不传引擎名让系统挑”这个假设是错的：Android 11 之后包可见性限制，
  App 不声明查询就看不到非谷歌的语音引擎，框架直接退回谷歌引擎；原来硬传名字
  也一样绑不上，还弹“架构冲突”提示，缺的就是 Manifest 里这个声明。
- 已改两处：(1) AndroidManifest 的 <queries> 里加 TTS_SERVICE 查询声明；
  (2) initTTS 读系统设置里的默认引擎名（tts_default_synth）直接传给构造器，
  读不到才不传名字。装上后日志里 engine= 应该变成 org.nobody.sgtts，朗读面板
  的语音列表也会变成搜狗的语音。
- 顺带说明：日志里那 16 个中文语音（cmn-cn-x-...、zh-CN-language 等）全是
  谷歌引擎的，不是 16 个引擎；系统里只有谷歌和搜狗两个引擎。
- 发现仍有源没内容：fix24 的诊断日志（explore list rule=... listItems=N，
  0 结果附首条名字/地址）已经在了，需要用户说具体是哪个源、发那几行日志才能定位。

## 2026-12-02 fix26：外围界面统一浅色暖纸主题（第 1+2 步）
- 用户 05:00：界面不好看，按流行界面改外围界面（不改小说阅读器），统一风格；
  已给规划，用户选了“浅色暖纸”。第 1+2 步先做：token + 通用组件 + 书架 + 搜索。
- 新文件 ReadTheme.java：颜色（页面底暖纸白 #F7F3EC、卡片白、主字 #1F1B16、
  次字 #8A8378、分割线 #E8E0D2、主色陶土红 #C75B39）、圆角（卡片 12dp、
  按钮 20dp、输入框 10dp、chip 16dp、封面 6dp）、间距、字号，全集中在这里，
  改一行全站生效。
- ReadUi 加通用组件：主按钮（主色底白字）、次按钮（白底主色描边）、文字按钮、
  分组头、空状态（居中标题+灰字提示）、卡片列表（透明分割线+8dp 间距）、
  圆角对话框（AlertDialog 弹出来后窗口底换白底 16dp 圆角）、列表菜单。
- 书架：顶栏“书架 + 共 N 本”；搜索框白底圆角带清除“×”；搜索是主按钮，
  书源/发现/导入 TXT 是次按钮；书行改卡片式（白底圆角、56×76 圆角封面、
  书名 16sp、作者·书源·本地、副文追加“已读到第 N 章”、右箭头）；空书架
  显示空状态（原来常驻的提示行只在空时出现）；长按菜单换圆角对话框。
- 搜索：顶部加搜索框（可换关键词再搜，不用回书架；重搜时旧线程结果用
  generation 计数丢弃，不会串）；结果按书源分组（分组头写书源名和条数）；
  失败和 0 条只在小字里写一行，不再弹失败 Toast；没搜到显示空状态。
- ReadBookAdapter：书行抽成静态 buildCardRow（卡片式），书架和搜索分组列表
  共用；老的三参构造留着（theme 参数已不用），发现页还没改，仍能编译。
- 下一步（第 3 步）：详情 + 书源 + 发现；第 4 步：对话框、空状态、细节打磨。

## 2026-12-02 fix27：外围界面统一浅色暖纸主题（第 3 步：详情 + 书源 + 发现）
- 用户 05:13 专门指出书源界面最难看。第 3 步把剩下三个页都换上暖纸主题，
  书源是重点。
- 书源：原来四个大按钮上下堆着占半屏，改成一张导入卡片里的三行入口
  （粘贴 JSON / 本地文件 / 网络地址，每行标题+副文+右箭头，行间浅色
  分割线，点按有涟漪反馈）；“回书架搜索”是陶土红主按钮；书源列表改成
  卡片行（名字+地址+分组，右边一个启用圆点，陶土红=启用、浅灰=停用，
  停用的名字也变灰）；顶栏“书源管理 + 共 N 个 · M 个已启用”；没书源时
  显示空状态；两个导入弹框和长按菜单全部圆角。
- 详情：顶部一张卡片（书名 + 110×150 圆角封面 + 作者/书源/共 N 章 +
  简介，简介 3 行点一下展开）；“开始阅读”主按钮 + “加入书架/刷新目录”
  次按钮；目录是带分割线的清单，当前读到的章用主色加粗高亮（从阅读器
  回来会刷新）。
- 发现：书源/分类列表改成卡片行；“返回上一级”改成顶栏小箭头“‹ 返回”；
  书单页顶部加横向可滑的分类 chip 栏（当前分类主色底白字，点一个直接
  换分类，不用退回上一级）；书行复用卡片式 ReadBookAdapter。
- 防御：三个页换适配器时 ListView 复用池可能混进别种行，buildCardRow
  和 LabelAdapter 的 getView 先校验 tag 类型再复用，校验不过就重建。

fix27 构建：第一次推上去 run 46712919913 失败（只跑了 31 秒，死在很早期，
不是 Java 编译）。真 javac 验过 21 个阅读文件全过，推上去的文件和本地
逐字节相同，ReadTheme 也在仓库里；GitHub 日志要登录才能看（403）。
用户重跑后 run 46712919913 变成 success，apk 已生成（34.7MB）。
结论：是偶发的早期失败（依赖下载/配置阶段），不是代码错。教训：构建
失败先看跑了多久，31 秒就死说明没到编译阶段，别先怀疑代码。

## 2026-12-02 fix28：顶部标签栏（浏览/影视/阅读）+ TXT 多选导入
- 用户要求把影视和阅读放到浏览器标签页。做法：三页共用一排标签栏
  （浏览/影视/阅读），点一下切换，当前页主色加粗高亮。不是 Fragment
  重构（影视那侧太复杂，风险大），是每个页面顶上都放一排，外观像
  标签页，切换是换 Activity。
- 新文件 MainTabs.java（主包 com.github.warren_bank.webmonkey）：
  buildTabBar（建标签栏，竖向：上面一行三个标签，下面一条 1dp 分割线）、
  styleTabBar（换主题时重新上色）、switchTab（CLEAR_TOP|SINGLE_TOP
  切页面，目标已在栈里就提到前面，不重建；点当前页不做事）。
  颜色由各页自己传：浏览器和影视用 SpiderTheme（深色），阅读用
  ReadTheme（暖纸白卡片底）。
- 浏览器：BrowserActivity_Base 重写 setContentView，只有浏览器主视图
  （scriptBrowser.getBrowser()，父类 ScriptManagerActivity 的 protected
  字段）才包一层 LinearLayout（上面标签栏，下面网页）；脚本列表、
  脚本编辑器那两个子页面不加标签栏。
- 影视：SpiderHomeActivity 在 onCreate 里把标签栏插到顶栏上面
  （headerBar 的父布局第 0 位），标签栏自己留状态栏高度
  （setPadding(0, statusBarHeight(), 0, 0)）；applyTheme 里顶栏的上
  padding 从“状态栏高+6dp”改成只留 6dp，并调 styleTabBar 让标签栏
  跟着主题换色。
- 阅读：ReadingHomeActivity 在根布局最前面加标签栏（暖纸白卡片底，
  当前页“阅读”陶土红加粗）。搜索/详情/书源/发现这些子页不加，只在
  三个主页面有标签栏，回书架再切。
- TXT 多选：导入 TXT 的选择器加了 EXTRA_ALLOW_MULTIPLE；onActivityResult
  里 ClipData 多个文件都收进 list，单选走 getData()；一个后台线程里
  顺序导完，最后统一刷新书架并报“已导入 N 本（名字）”或“已导入 N 本，
  M 本失败”。单选流程不变。
- 校验：javalang 4 个改动文件全过；真 javac（--release 8）阅读包
  21 文件 + MainTabs 全过。BrowserActivity_Base / SpiderHomeActivity
  单机 javac 编不过是缺 Gradle 才有的东西（com.github.catvod.crawler、
  com.google.gson、生成的 R 类），不是这轮改的代码错——报错里没有一
  行提到 MainTabs/setContentView/mainTabBar。最终以 GitHub Actions 为准。

## 2026-12-02 fix29：菜单去掉影视/阅读 + 浏览器界面现代化
- 用户：标签栏已经有了，菜单里就别再放影视和阅读了，菜单留给浏览器
  自己用；浏览器界面太土，改现代一点。
- 菜单：app 的 impl_menu.xml 删了 menu_spider、menu_reading 两项；
  BrowserActivity_Base 的 onOptionsItemSelected 删了对应的两个分支
  （选线路进影视、直接进阅读），以及用不上的 import
  （SpiderHomeActivity、ReadingHomeActivity、SpiderLine、SpiderSheet、
  java.util.List）。SpiderTheme 的 import 留着（setContentView 里包
  浏览器视图用它取主题色）。menu_spider/menu_reading 两个字符串还留在
  strings.xml 里，没删（没人引用也不报错，省得动多余文件）。影视的
  入口现在只剩顶部标签栏；阅读同理。
- 浏览器界面：原来 script_browser.xml 里就是一个光秃秃的 EditText
  地址栏（系统默认样式）+ WebView，难怪显土。改成现代浏览器工具栏：
  白底工具栏（上下 8dp、左右 12dp 内边距）+ 圆角地址栏（40dp 高、
  左右圆角 20dp 的浅灰 #F1F3F4 pill，里面是透明底 EditText，提示
  “搜索或输入网址”，字 15sp、深灰 #202124）+ 右边一个刷新按钮
  （↻，22sp，点一下 webView.reload()，带无边框涟漪反馈）+ 工具栏
  下面一条 1dp 浅灰分割线，再下面才是 WebView。地址栏的 id、输入
  方式、Go 键行为都没变，ScriptBrowser 的代码只按 id 找 EditText，
  所以只改布局 + 加一个刷新按钮接线（ScriptBrowser.init 里
  findViewById(R.id.btnReload) 挂点击），没动别的逻辑。
- 新文件：libs/webview-gm-ui 的 res/drawable/address_pill.xml
  （圆角矩形，#F1F3F4，半径 20dp）。
- 注意：这次改到了 libs/webview-gm-ui 这个库模块（布局、drawable、
  ScriptBrowser.java），打包时要把这三个文件也带上，pack_reading.sh
  已加。浏览器工具栏是静态浅色（白底+浅灰 pill，像 Chrome 浅色模式），
  没跟 SpiderTheme 的深色走——上面标签栏是深色的，工具栏白的，对比
  明显，像个正经浏览器；如果用户想要深色工具栏，再改成代码里按主题着色。
- 校验：javalang 两个改动 Java 文件全过；三个改动 XML 都合规；
  菜单里没 spider/reading 了；BrowserActivity_Base 里也没引用了；
  btnReload 在 ScriptBrowser.java 和布局里各有 1 处。阅读包 + MainTabs
  真 javac 仍全过。ScriptBrowser/BrowserActivity_Base 单机编不过是缺
  Gradle 才有的东西（catvod、gson、生成的 R 类），不是这轮的代码错。

## 2026-12-02 fix30：地址栏融入深色主题 + 浏览器画中画
- 用户：fix29 的白底地址栏太突兀，没有融入的感觉；问浏览器有没有
  Chrome 那样的小窗播放。
- 地址栏融入：fix29 的白底工具栏 + 浅灰 pill 是错的，上面深色标签栏
  下面白工具栏，对比太强。改成深色：工具栏底、地址 pill、字、提示、
  分割线、刷新按钮全部按 SpiderTheme 着色（工具栏底=顶栏底 topBg、
  地址 pill=输入框底 inputBg、字=主字 text、提示=次字 textSub、
  分割线=边框色 border、刷新=次字），跟标签栏一个色系。
  做法分两层：布局 XML 里先给静态深色默认值（工具栏 #1A1A1A、pill
  #2C2C2C、字 #E0E0E0、提示 #8A8A8A、分割线 #333333、刷新 #B0B0B0），
  再在 BrowserActivity_Base.setContentView 里按当前主题精确着色一次
  （新方法 applyBrowserToolbarTheme，pill 的圆角底用 SpiderTheme.rounded
  现做，20dp 半径；包 try/catch，着色失败也不能把浏览器弄崩）。
  为此布局里给工具栏、pill、分割线加了 id（browserToolbar、addressPill、
  toolbarDivider），地址栏和刷新按钮本来就有 id。
- 画中画：浏览器之前确实没有，影视播放器（SpiderPlayerActivity、
  SpiderMpvPlayerActivity）早就有。按播放器同一个做法给浏览器加的：
  (1) AndroidManifest 给 .BrowserActivity 加
  android:supportsPictureInPicture="true"（configChanges 本来就有了，
  跟播放器一样）；(2) 菜单加一项“小窗播放”（menu_pip，strings.xml
  加了“小窗播放”），点一下 enterPictureInPictureMode，16:9 比例
  （常见视频比例），失败时退回无参版本；(3) BrowserActivity_Base 重写
  onPictureInPictureModeChanged：进小窗时标签栏和工具栏都藏（GONE），
  只留网页（视频）铺满小窗，出小窗恢复。为此把标签栏存成字段 tabBarView。
  注意：这不是 Chrome 那种按 Home 键自动进小窗——那个要检测网页里
  有没有视频在播，检测不准会乱进小窗，所以这轮只做手动进（菜单点一下）。
  网站自带的画中画按钮（比如 YouTube 播放器上的）有了 Manifest 声明
  也能用了。如果用户想要按 Home 自动进，下轮再加视频检测。
- 校验：javalang BrowserActivity_Base 全过；五个改动 XML 都合规；
  supportsPictureInPicture=3（浏览器+两个播放器）、menu_pip 在菜单/
  字符串/代码里各有 2/1/1 处、PiP 相关 8 处、工具栏三个新 id 各 1 处；
  阅读包 + MainTabs 真 javac 仍全过。BrowserActivity_Base 单机编不过
  是缺 Gradle 才有的东西（catvod、gson、生成的 R 类），不是这轮的代码错。

## 2026-12-02 fix31：阅读改深色（跟影视一个色系）+ 去掉第一行大标题
- 用户：界面还要改，整体按影视界面样子，最上面是浏览/影视/阅读，
  浏览器和阅读界面都如此，不要再写一个名字放第一行了，一起改。
- 深色：阅读外围页原来是浅色暖纸（fix26 定下的），现在整个改成深色，
  跟影视（SpiderTheme 的 oled 曜黑）一个色系。做法只改 ReadTheme.java
  一个文件（颜色全集中在那）：页面底 #080808 近黑、卡片 #141416 深灰、
  主字白、次字中灰、分割线深灰、主色亮绿 #00E676（oled 的 accent，
  主色上的字改黑）、输入框底和封面占位 #1E1E1E 深灰。圆角、间距、字号
  没动。书架/搜索/详情/书源/发现五个页和 ReadUi、ReadBookAdapter 都是
  走 ReadTheme 的颜色，所以改这一个文件全站就变深色了。小说阅读器
  （NovelUiManager）有自己的背景/夜间设置，不走这套，没动；旧版
  阅读器也没动。
  注意：这里是写死的深色，不会跟着 SpiderTheme 的换肤走——换肤只
  影响影视那边。如果用户在影视里换了别的主题（比如琥珀），阅读这边
  还是曜黑那套深色，不会跟着变；要跟换肤走得把 ReadTheme 改成动态
  读 SpiderTheme，那是大改，下轮再说。
- 去标题：书架页删了第一行“书架 + 共 N 本”的标题行，书源页删了
  “书源管理 + 共 N 个 · M 个已启用”的标题行，连 tvCount 字段和
  刷新时改数量的代码一起删了（数量不显示了，列表里能看到）。现在
  第一行下面直接是搜索框（书架）/说明文字（书源）。搜索页本来就没
  大标题（只有搜索框）；详情页的书名是内容不是页名，留着；发现页
  的标题是当前分类/来源（导航用），留着。浏览器本来就没标题。
- 校验：javalang 三个改动文件全过；真 javac 阅读包 21 文件 + MainTabs
  全过；书架/书源里没 tvCount、“书架”、“书源管理”了。

## 2026-12-02 fix32：修构建失败——App 侧不能直接写库布局的 R.id
- 用户 06:27、06:32 两次说“失败”：合并提交 23a22ee（fix30+fix31）
  的 run 46726202173 失败，重跑也失败。成功那次 fix29 是 96 秒，
  这次 69 秒，死在 "Build debug APK"。日志要登录 GitHub 才能看，
  拿不到具体报错行。
- 定位到的原因：fix30 让 BrowserActivity_Base（App 模块）直接写
  R.id.browserToolbar、R.id.addressPill、R.id.toolbarDivider、
  R.id.addressField、R.id.btnReload——这五个 id 都定义在库模块
  libs/webview-gm-ui 的 script_browser.xml 里。AGP 9.1.1 默认是
  非传递 R（non-transitive R）：每个模块的 R 里只有自己的资源，
  App 的 R 里没有库的 id，所以编不过（cannot find symbol）。
  之前 App 从来没直接引用过库的 id（fix29 的 btnReload 是在库
  自己的 ScriptBrowser.java 里用的，用的就是库的 R），fix30 是
  第一次，所以之前都没暴露。
- 修法：库那边加五个公开的 getter（ScriptBrowser.java，
  getToolbar/getAddressPill/getAddressField/getToolbarDivider/
  getReloadButton，库里能用自己的 R.id），App 侧（BrowserActivity_Base）
  改成调 scriptBrowser.getToolbar() 这类 getter，不再写 R.id。
  applyBrowserToolbarTheme 的签名从 (View, SpiderTheme) 改成
  (SpiderTheme)，里面直接用 scriptBrowser；onPictureInPictureModeChanged
  里藏工具栏也改成走 getter（加了 scriptBrowser 空判断）。
- 校验：App 里再没有库 id 的引用（只剩注释里提了一句）；javalang
  两个改动文件全过；阅读包 + MainTabs 真 javac 仍全过。ScriptBrowser
  是库文件，单机 javac 编不过是缺库的依赖，只能靠 GitHub Actions。

## 2026-12-02 fix33：藏掉浏览器和阅读的标题栏，让标签栏成第一行
- 用户发截图：浏览器第一行显示 "WebMonkey"，阅读第一行写着 "阅读"。
  确认了：这是 Activity 的标题栏（Manifest 里 android:label），
  影视页没有标题栏是因为 SpiderHomeActivity 在 onCreate 里调了
  requestWindowFeature(Window.FEATURE_NO_TITLE)，浏览器和阅读没调，
  所以标题栏还在，标签栏被顶到了第二行。
- 修法：BrowserActivity_Base.onCreate 和全部 6 个阅读页
  （ReadingHome/Search/Detail/ReadBook/Source/Explore）的 onCreate
  里都加 requestWindowFeature(Window.FEATURE_NO_TITLE)，
  放在 super.onCreate 之前（浏览器那边父类可能先调 setContentView，
  必须放前面才保险）。Manifest 的 label 不用改（标题栏藏了就
  不显示，label 只留在最近任务列表里）。
  注意：全部阅读子页的 label 都是 "阅读"，不藏的话点进搜索/详情/
  书源/发现也会在第一行看到 "阅读"，所以 6 个页一起藏了。
- 校验：真 javac 阅读包 21 文件 + MainTabs 全过；
  BrowserActivity_Base 括号平衡、有 Window import 和
  FEATURE_NO_TITLE。javalang 这轮在虚拟机里找不到了（模块丢了），
  没跑成，以 GitHub Actions 为准。

## 2026-12-02 fix34：浏览器工具栏加 ⋮ 菜单按钮（标题栏藏了，设置菜单不能丢）
- 用户：浏览器设置的三个点图标忘记了？还有阅读第一行和影视不一样？
- ⋮ 菜单：fix33 藏了标题栏，但原来标题栏右边的 ⋮（overflow 菜单，
  设置、备份、退出都在里面）也跟着没了。补一个：工具栏刷新按钮
  右边加一个 ⋮ 按钮（btnMenu，40×40dp，跟刷新按钮一样大一样色），
  点一下调 activity.openOptionsMenu() 弹出原来的菜单。
  接线在库的 ScriptBrowser.init() 里（跟 btnReload 一块），
  另加 getMenuButton() getter，App 侧 applyBrowserToolbarTheme 里
  按主题给它着色（跟刷新按钮一样是次字色）。这样标题栏藏了，
  设置菜单还在工具栏里。
- 阅读第一行：fix33 已经把 "阅读" 标题栏藏了，装上 fix33 后阅读
  第一行就是标签栏（浏览/影视/阅读），跟影视一样。标签栏本身
  两边都是 MainTabs.buildTabBar 同一个做法，只是颜色参数不同
  （影视用 SpiderTheme.topBg，阅读用 ReadTheme.CARD，都是近黑，
  肉眼基本看不出差别）。如果装上 fix33+fix34 后阅读第一行还跟
  影视不一样，截个图发来，我再对。
- 校验：XML 合规；btnMenu 在布局/库/App 里各有 1/4/2 处；
  openOptionsMenu 已接线；阅读包 + MainTabs 真 javac 全过。

## 2026-12-02 fix35：阅读标签栏沾满屏幕（根布局不留边距）
- 用户：阅读标签不一样，第一行有背景框，宽度没有沾满屏幕，
  其他两个（浏览器、影视）都沾满。
- 原因：ReadingHomeActivity 的根布局 root 留了 16dp 边距
  （setPadding(pad,pad,pad,pad)，PAD_PAGE=16），标签栏是直接
  加在 root 里的，左右各缩 16dp，顶上也缩，看起来像个卡片
  背景框，不沾满。浏览器和影视的标签栏是加在没边距的容器里的，
  所以沾满。
- 修法：root 改成不留边距，标签栏直接加在 root 上（沾满宽度）；
  内容（搜索框、按钮行、空状态、书单）另外包一层 content
  LinearLayout 再留 16dp 边距，content 占满标签栏下面剩下的
  空间（高 0、权重 1）。搜索框、按钮、空状态、书单那四处
  root.addView 改成 content.addView。avoidStatusBar 还是调在
  root 上（状态栏/导航栏留白不变）。
- 校验：root 上只有标签栏和 content 两个子项，content 带 16dp
  边距，四个内容项都在 content 里；阅读包 + MainTabs 真 javac 全过。

## 2026-12-02 fix36：浏览器基础功能——收藏管理 + 提取 Cookie + 复制/分享
- 用户：浏览器基本功能都没有？收藏管理？提取 Cookie，等等加进去。
  另：⋮ 菜单第二次点没东西了，估计是被盖住了。
- 现状：菜单里只有浏览/脚本列表/更新脚本/删 Cookie/设置/备份/恢复/
  测试/小窗/退出，没有收藏、没有提取 Cookie、没有复制/分享。
- 收藏管理（新）：
  - 新文件 BrowserBookmarks.java：存在 SharedPreferences
    "browser_bookmarks"，一条 {title, url, time}（org.json，不用数据库）。
    add/load/save/remove/exists；重复加返回 false。
  - 新文件 BrowserBookmarkActivity.java：收藏列表页（SpiderTheme 深色，
    藏标题栏，顶栏“‹ 返回 + 收藏管理 + 共 N 条”，空状态有提示）。
    点一条在浏览器里打开（ACTION_VIEW + BrowserActivity.class，
    CLEAR_TOP|SINGLE_TOP，processIntent 会 loadUrl）；长按“打开/复制
    网址/删除”。
  - 菜单“收藏当前页”：取当前 WebView 的标题+网址加进去，已收藏过提示
    “已经收藏过了”；菜单“收藏管理”进列表页。
- 提取 Cookie（新）：菜单“提取Cookie”，CookieManager.getInstance()
  .getCookie(当前网址) 取出来，弹框显示（可选中、能滚动），点“复制”
  拷到剪贴板；当前站没 Cookie 提示“当前站没有 Cookie”。
- 顺带两个基础功能：菜单“复制网址”（当前网址拷到剪贴板）、
  菜单“分享”（ACTION_SEND 分享当前网址）。
- ⋮ 菜单第二次点弹不出：fix34 的 openOptionsMenu() 在藏了标题栏之后
  第二次点经常弹不出来（疑似被 WebView 盖住）。修法：不用
  openOptionsMenu()，改成 PopupMenu 直接挂在 ⋮ 按钮上，每次点都新建
  一个。接线从库的 ScriptBrowser.init() 挪到 App 的
  BrowserActivity_Base.setupMenuButton()（onCreate 里 super 之后调，
  库里不能直接引 App 的 R.menu.impl_menu，非传递 R 的教训同 fix32）。
  PopupMenu 的点击直接调 onOptionsItemSelected(item)，走同一套分支。
  库里 openOptionsMenu 的接线已删，只留注释说明。
- 清单：AndroidManifest 加 .BrowserBookmarkActivity；impl_menu.xml
  加 5 项（menu_bookmark_add/bookmarks/extract_cookie/copy_url/share）；
  strings.xml 加 5 条；pack_reading.sh 加 BrowserBookmarks.java、
  BrowserBookmarkActivity.java（34 个文件）。
- 校验：阅读包 + MainTabs + BrowserBookmarks + BrowserBookmarkActivity
  真 javac 全过（BrowserActivity_Base/ScriptBrowser 单机编不过是缺
  Gradle 才有的东西，以 GitHub Actions 为准）；三个 XML 合规。

## 2026-12-02 fix37：收藏加编辑 + 删除更明显
- 用户：网址管理（收藏）为啥没有删除修改的？
- 其实删除一直有（长按一条 → 打开/复制网址/删除），但长按太隐蔽，
  用户没发现；修改（编辑）是真没有。
- 改动（只改两个文件）：
  - BrowserBookmarks.java：加 update(ctx, oldUrl, newTitle, newUrl)，
    按原网址找到并替换（标题和网址都能改，网址不能为空，标题空了就用网址）。
  - BrowserBookmarkActivity.java：长按菜单加“编辑”（打开/编辑/
    复制网址/删除）；新 showEditDialog()：标题和网址两个输入框，
    预填当前值，点“保存”调 update，网址空了提示“网址不能为空”；
    顶栏下面加一行小字提示“长按一条：打开 / 编辑 / 复制网址 / 删除”，
    不然长按没人知道。
- 校验：阅读包 + MainTabs + BrowserBookmarks + BrowserBookmarkActivity
  真 javac 全过。

## 2026-12-02 fix38：阅读器进度 + TTS 跟读 + 提速 + 预读 + 防崩（step 4 另做）
- 用户：先不要改 step 4（等会一起改）；另提阅读器几处问题，一起解决：
  看小说不记录看到哪里（原始 java 有记录）、TTS 翻页后应从翻到那页
  的中间段落开始读、优化加快反应速度、预读下一集切集秒出、几千章
  的书听小说时程序会崩然后重起。
- 进度（两处根因）：
  (1) 新阅读器从来不调 ReadStore.saveProgress（只有旧 ReadBookActivity
  调），书架“已读到第 N 章”一直是旧值，“继续阅读”也进错章。
  已在 loadChapter 里调 ReadStore.saveProgress(mContext, currentBookId,
  index)；currentBookId 就是 book.bookUrl（ReadNovelSource.openReader
  传的），和 ReadStore 用的 key 一致。
  (2) fetchChapterList 里 startChapterIndex 有值时直接 pendingScrollY=0，
  把章内位置全丢了，重开永远回章首。已改：startChapterIndex 和
  historyMap 里存的那章一致时恢复存的 scrollY，点新章才从头读。
  （historyMap 本身一直存 {chapter, scrollY}，存没坏，是读的时候丢了。）
- TTS 跟读：新 syncTTSPositionToScreen()——用 Layout 把屏幕中点的 Y
  换算成字符偏移，再在 segmentRanges 里找包含它的段，把
  currentSegmentIndex 指过去。点播放（startTTS）时先同步一次，从
  当前屏幕中间段起读；朗读中滚动时 onScrollChange 调 scheduleTTSSync()
  防抖 400ms，停稳后下标变了就停掉当前句、从新段起读。朗读自己的
  跟读滚动也会触发这里，但那时中间段就是当前段，下标不变，不重起。
- 提速：highlightCurrentSegment 以前每句都调一次
  readerText.setText(readerSpannable)，整章重排版一次，听几千章
  越听越卡、甚至崩掉重起。改成只改 span + readerText.invalidate()，
  readerSpannable 就是 TextView 正在显示的那份文本，改 span 它自己
  会重画，不用重排版。
- 预读下一章：本章渲染完调 prefetchNextChapter()，后台拉下一章缓存
  起来（只缓存一章）；切到下一章时命中缓存直接渲染，秒出，不走网络。
  换到别的章旧缓存作废；closeReader 时清掉。loadChapter 抽出
  renderChapterContent()，缓存命中和网络拉到都走它。
- 防崩（几千章）：目录 updateSideMenu 以前每次刷新都 new 一个
  ArrayAdapter，几千行反复建又卡又占内存。改成只建一次、之后
  notifyDataSetChanged；注意 ListView 每次打开阅读器都会重建，
  所以每次都要确认当前 ListView 挂上了适配器（getAdapter() !=
  chapterAdapter 就 setAdapter）。加上面的高亮提速，听几千章的
  主因（每句整章重排版）已去掉。没有崩溃日志，无法定位到某一个
  具体异常；若还崩，把 Download/spider-debug.txt 发来再看。
- 视频预取下一集：两个播放器都做了。本集开始播后，后台调
  api.playerContent 把下一集的播放地址先取好缓存（PlayInfo）；
  切到下一集时命中缓存直接播，秒出。原生 SpiderPlayerActivity：
  只缓存直链（parse==0），parse==1 不缓存走正常流程；MPV
  SpiderMpvPlayerActivity：缓存 PlayInfo，切集时照常走
  playCandidateUrl，直链直接播、parse==1 该嗅探还嗅探。
  换到别的集旧缓存作废；取失败不影响，下次正常取。
- 清单：pack_reading.sh 加 SpiderPlayerActivity.java、
  SpiderMpvPlayerActivity.java（36 个文件）。step 4（fix38 原计划）
  按用户要求另做，不捆这次。
- 校验：阅读包 + MainTabs + BrowserBookmarks + BrowserBookmarkActivity
  真 javac 全过；grep：ReadStore.saveProgress 调用 1 处、
  syncTTSPositionToScreen 3 处、prefetchNextChapter 3 处、
  renderChapterContent 3 处、setText(readerSpannable) 只剩注释 1 处、
  两播放器 prefetch 各 9 处。播放器单机编不过是缺 Gradle 才有的
  东西（catvod/gson/R 类），以 GitHub Actions 为准。

## 2026-12-02 fix39：收藏管理页顶栏被系统状态栏盖住
- 用户：收藏管理页占用了顶部系统状态栏。
- 根因：BrowserBookmarkActivity 是全屏无标题栏的，根布局顶部只留
  了 16dp 内边距，状态栏本身约 24dp 高，顶栏“‹ 返回 收藏管理”
  那行就被状态栏（时间/电量那行）盖住了。
- 已改：新增 statusBarHeight()（读系统 status_bar_height，读不到
  退回 24dp），根布局顶部内边距改成 16dp + 状态栏高度。
- 清单：只改 BrowserBookmarkActivity.java 一个文件（pack 里已有它）。
- 校验：阅读包 + MainTabs + BrowserBookmarks + BrowserBookmarkActivity
  真 javac 全过；grep：statusBarHeight 2 处（定义 + 调用）。
