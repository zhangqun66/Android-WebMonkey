# APPLY — Phase 11 fix24-js：class 写法 JS 蜘蛛转译

## 背景

迁移文档（JS《JavaScript 爬蟲舊 API 遷移》）说的下一版写法是
`export default class X extends Spider` + 方法名 homeContent /
categoryContent / … + 资源挂在 `this` 上（this.net / this.local /
this.js / this.dialog / this.siteKey）。fix23-js 只处理 factory
形式（`export default function() { return {init, home, …} }` + 全局
net）；class 写法在 jar 的 JsExternalSpider 里跑不起来——jar 只认
factory 形式，也不提供 `catvod` 模块和 `this.net`。

验证样例是用户发的真实 class 蜘蛛：独播库
`workspace/user/files/duboku_spider_new_0.js`（点播站，
api.dbokutv.com，带签名 getSignedUrl，playerContent 返
{parse:0, url, header}）。

## 改了什么（diff vs fix23：正好 2 个文件 + tests-js/ + 本文档）

### 1. `WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderJsPreprocess.java`

- `preprocess()`：内联（inlineFile）之后，如果入口是 class 写法
  （`isClassStyle`），再跑 `transpileClass` 转译成 factory 形式；
  转译失败（返回 null）时回退到原始路径（fail-open，不比原来更差）。
- `transpileClass(source)`：把 `export default class [Name] [extends X]`
  整个 class 转成 `export default function() { … return {init, home, …} }`：
  - **方法名映射**：homeContent→home、homeVideoContent→homeVod、
    categoryContent→category、detailContent→detail、searchContent→search、
    playerContent→play、liveContent→live、proxy→proxy、danmaku→danmaku、
    action→action、destroy→destroy、init→init。只放 class 里有的方法；
    class 没有 init 时补一个空操作 `init: function(ext) {}`（jar 调 init 不会炸）。
    辅助方法（request / detailItem / toVideo …）不进返回对象，只挂在 self 上。
  - **this 绑定**：造一个 `self` 对象挂上资源（net / local / js /
    dialog / siteKey:"" / proxyUrl / danmakuUrl），每个 class 方法都
    以 `self.<name> = <async>function(<params>) <body>;` 挂上去，再
    `.bind(self)`。这样 `this.detailItem` 传给 `net.map` 时 `this` 不丢，
    方法里调 `this.requestJson` / `this.net` 都能解析。
  - **constructor**：体用 `(function(<params>) <body>).call(self)` 跑，
    `this` 就是 self；里面的 `super(...)` 调用去掉（base Spider 的
    constructor 是空操作）。
  - **字段**：`self.<field> = (function() { return (<init>); }).call(self);`
    （IIFE 包一层，让初始化器里的 `this` 指向 self；对象字面量里
    `this` 不对，所以不用字面量写法），在 constructor 体之前初始化。
  - **转译失败（返回 null，fail-open）的情况**：#私有成员、get/set
    访问器、static 成员/块、方法体里用 `super`、constructor 里除
    `super(...)` 调用外的 super 用法（super.x）、字段/方法名撞上资源名
    （net / local / js / dialog / siteKey / proxyUrl / danmakuUrl）、
    extends 后面不是简单名字。字符串/注释/正则里的 "super" /
    "export default class" 不会误报（stripLiterals 先抹掉字面量再扫描）。
  - 解析器是手写的迷你扫描器（skipString / skipTemplate / skipRegex /
    findMatching / parseClassBody）：跳过字符串、模板字面量（含 ${}）、
    注释、正则字面量（用前一个 token 启发式区分正则和除法），再按花括号
    配对找方法体。能处理模板字面量 `${}`、带花括号的正则（如 `/\d{2,4}/`）、
    除法斜杠、注释里的花括号。
- `handleImport`：`import {...} from "catvod"` 特殊处理（`catvodBindings`）：
  解析成 shim 全局的绑定——net→globalThis.net、js→globalThis.js、
  local→globalThis.__zakaLocal、dialog→globalThis.__zakaDialog、
  proxyUrl→globalThis.getProxyUrl、danmakuUrl→globalThis.getDanmakuUrl；
  Spider 不绑定（入口 class 转译后不再引用它）；`import * as ns` 绑一个
  同名对象；未知名字只留注释（用到时会 ReferenceError）。
- factory 形式（game_live.js）不受影响：`isClassStyle` 对它返回 false，
  走原来的内联路径；`isNewStyle` 不用改（class 文件本来就有 export
  default，已经算新版）。

### 2. `WebMonkey/src/main/assets/spider-js-net-shim.js`（只加两段）

- `globalThis.__zakaLocal`：class 蜘蛛 `this.local` 的后端——内存 JSON
  store，get(key, defaultValue) / set(key, value) / delete(key)，值按
  JSON round-trip（和原生存 JSON 文本一致）。一个 QuickJS 上下文就是
  一个蜘蛛一个站点，所以内存隔离即站点隔离。jar 自带的 classic `local`
  全局是另一个对象，不动它。
- `globalThis.__zakaDialog`：`this.dialog` 的桩——调了就抛明确错误
  （"dialog 需要 Java 对话框桥接，当前版本未实现"），不假装成功。
- 其余 shim 内容不动（net/js.eval/crypto/TextEncoder/getProxyUrl/
  getDanmakuUrl/htmlQuery 全是 fix23 的）。

### 3. `tests-js/`（不打进包，只做验证）

- `transpile.js`：Java 转译的 Node 逐行移植（本沙箱没有 javac，Java
  本体跑不了；用这个移植版验转译逻辑，Java 文件是交付物，两边保持同步）。
- `transpile_test.js`：55 个检查（独播库样例转译、constructor+字段、
  fail-open 诸项、误报防护、game_live/demo.js 否定、语法检查）。
- `duboku_canned_test.js`：shim + 转译后独播库 + 模拟 jar http
  （canned JSON），33 个检查（含 detailContent 双 id 顺序、this.* 绑定）。
- `duboku_real_test.js`：同上，http 经 curl 走真实 api.dbokutv.com，
  15 个检查。
- `inline_test.js` / `home_test.js` / `game_live_combined.example.js`：
  fix23 的回归测试（shim 路径改指 fix24 树），确认 factory 形式不受影响。

SiteApi.java 不用改（.js 分支本来就调 SpiderJsPreprocess.preprocess）。
py base 不动。9978 不做。

## 验证结果（全部在本沙箱跑过）

- javalang：SpiderJsPreprocess.java 0 failures；node --check：shim 通过。
- transpile_test.js：55/55 通过。
- duboku_canned_test.js：33/33 通过——homeContent 4 分类、homeVideoContent
  3 条、categoryContent 2 条 + pagecount 42、detailContent(["/vod/1001",
  "/vod/1002"]) 返回 2 条且**顺序与输入一致**（this.detailItem 绑定有效，
  否则 `this.requestJson is not a function`）、detailContent([]) 空、
  search 1 条、playerContent parse:0 + url + header 对象；this.local
  set/get/delete 全通、this.siteKey ""、this.proxyUrl 把参数编进 9978 URL、
  this.danmakuUrl ""、this.dialog 抛明确错误、this.net.req / this.js.eval 存在。
- duboku_real_test.js：15/15 通过，真实 api.dbokutv.com——home 4 分类；
  homeVideoContent 81 条（首条 "兰香如故"）；categoryContent(1,1) 48 条、
  pagecount 7；detailContent 用分类里的 2 个真实 id（/voddetail/151191、
  /voddetail/151080）返回 2 条且顺序一致（"极限逃生"、"八仙！"）；
  search "庆余年" 2 条（首条 "庆余年 第二季"）；playerContent 用详情
  play_url 里的集 id（/vodplay/151191-1-1）拿到真实 m3u8：
  https://vid.dbokutv.com/…/chunklist.m3u8。
  注意：playerContent 必须传**集 id**（/vodplay/…），传详情 id
  （/voddetail/…）拿不到 HId、url 为空——这是蜘蛛本身的约定，不是转译问题。
- 回归：inline_test.js + home_test.js 全过（game_live.js factory 形式，
  9 个函数齐，home(true) 三平台 filter 全出）。

## 明桩 / 仍堵

- `this.dialog` 是抛错的桩：缺 Java 对话框桥接（宿主弹对话框、回
  {button, values}）。用 dialog 的 class 蜘蛛会明确失败，不会静默。
- 方法体里用 `super` 的 class 蜘蛛转译失败（fail-open，回原始路径，
  在 jar 里同样跑不起来）。constructor 里的 `super(...)` 调用已去掉，
  不受影响。
- #私有成员、get/set、static 成员不支持（转译失败、fail-open）。
- helper 文件里 `export default class`（非入口）不转译：helper 的 class
  仍引用 Spider（undefined），helper 应保持纯函数/对象写法。
- `assets://js/vendor/*.js` 的 import（如 crypto-js）解析不了（文件不在
  /lz/js，也不在我们包里），仍留 "bare import not resolved" 注释；用
  vendor 库的 class 蜘蛛需要把 vendor 文件放进 spider 目录再改 import。
- net.openStream / net.stream / net.connect 仍是 fix23 的桩（要 9978
  本地代理服务，单独立项）；`this.local` 只放内存（进程重启丢）；
  `this.siteKey` 恒 ""（和 py 侧一致，jar 从不设它；Local 因此未真隔离，
  需 Java 侧注入 siteKey 才能分站）。
- JsServer（8083）聚合里的 class JS 不在本轮（只覆盖直接 type 3 的 .js 站点）。
- 桌面无 Chaquopy / QuickJS：转译后的文件在**真机 QuickJS** 里的表现
  仍需装机验（jar 的 prepareScript 把 export default 转 __biz_export、
  再调 factory 的流程与 Node 模拟一致，但 QuickJS 的 Promise/await
  细节只能装机确认）。

## 合包说明

本树是 fix24-js（fix23 树拷贝，只改上面 2 个文件）。fix24-py 已由
另一路完成（base/net.py、base/spider.py、build.gradle +1 行
websocket-client）。合包时把两边的改动并进同一棵树、打一个 fix24 包，
不要分开发。
