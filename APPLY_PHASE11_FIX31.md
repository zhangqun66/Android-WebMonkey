# APPLY — Phase 11 fix31：嗅探器只触发一次加载 + console 抓取 + 状态探针 + 1x1 VISIBLE

只改一个文件：`SpiderSniffer.java`。

## 背景（为什么做 fix31）

fix30 装机失败（2026-12-01 18:53–18:56，四次尝试全 20 秒超时）：
嗅探到的 URL 只有静态 JS/CSS/图片/wasm 预加载，`nbmovie_wasm.426511b7.js`
（WASM JS 动态 import）一次都没出现、没有任何 API/fetch 请求——播放页
自己的加载链在嗅探 WebView 里根本没跑起来。

fix30 另有一个设计缺陷：它每 1.5 秒重复调 `autoLoadCurrentEpisode()`，
而 `loadPlayUrl` 里有取消机制（`this.A` 计数，旧请求看到 `f.A!==u` 就以
`'__CANCELLED__'` 拒绝）——等于每 1.5 秒把进行中的 WASM 加载/fetch 掐断
重来，永远跑不完。

另外两个嫌疑只做了防御性处理 + 探针验证，没有当结论写进代码：
(1) 嗅探 WebView 是 `View.INVISIBLE` 1x1，Chrome 可能把页面当 hidden
处理从而节流 setInterval/rAF；(2) fix30 驱动到底跑没跑、Alpine 到底
初始化没有，日志里完全没有证据。

## 改动（全部在 SpiderSniffer.java 里）

1. **WebChromeClient 抓 console**：新增 `setWebChromeClient`，
   `onConsoleMessage` 把 JS console 记进 SpiderLog，
   格式 `native sniffer console <level>: <message>`，只记前 30 条
   （consoleCount 上限）。Alpine 初始化报错、未处理的 Promise 拒绝
   （WASM 加载失败会以 Uncaught (in promise) 出现）都会出现在这里。
2. **状态探针**：onPageFinished 注入驱动后，在约 4 秒和约 12 秒各跑一次
   `evaluateJavascript` 探针，回调记 `native sniffer probe <JSON>`。
   探针返回：alpine（typeof window.Alpine）、em（episodeManagerInstance
   在不在）、link（剧集链接 `a[data-line="1"][data-episode="1"]` 在不在）、
   videos（video 元素数）、ap（artPlayerInstance 在不在）、wasmCfg
   （#wasm-cfg 在不在）、errShown/errMsg（#player-error-overlay 有没有
   显示 + 文案）、vis（document.visibilityState）、ready
   （document.readyState）。两次 postDelayed 任务在 cleanupWebView()
   里一并 removeCallbacks，避免 WebView 销毁后还跑。
3. **驱动只触发一次加载**：第 1 次 drive() 时调
   `em.autoLoadCurrentEpisode()`（如果 em 在），并用
   `window.__zakaSniffClicked` 标志保证整个嗅探周期只点一次剧集链接
   `a[data-line="1"][data-episode="1"]`（触发 Alpine 的
   handleEpisodeClick → loadPlayUrl）。第 2 次及以后的 drive() 不再调
   autoLoad、不再点剧集链接，只做：播所有 video、调
   `window.artPlayerInstance.player.play()`、没任何 video 在播时点一下
   `.video-player`。总次数仍是最多 12 次、每 1.5 秒一次。
4. **WebView 改 VISIBLE**：`webView.setVisibility(View.INVISIBLE)` 改成
   `View.VISIBLE`，仍保持 1x1 像素（LayoutParams 不动）。INVISIBLE 时
   页面可能被当作 hidden，Chrome 会节流定时器；1x1 VISIBLE 肉眼基本
   看不见，但页面按可见处理。

保留：fix26（isMediaUrl 的 `/m3u8/` 判断）、fix27（logUrl 前 40 条）、
fix28（gesture=false）。没动：超时 20 秒、checkHit、header 透传。
fix29（转圈）是另一个文件 SpiderMpvPlayerActivity.java，本包不动。

## 复制到仓库

仓库分支 `phase0-catvod`，在手机 Termux 里（假设已在仓库根目录）：

```sh
unzip -o ~/storage/downloads/webmonkey-phase11-fix31.zip
```

包里只有一个改动的文件，覆盖这个路径：

```
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java
```

然后正常提交 + push，等 Actions 变绿，下载 APK **覆盖安装**（不要卸载，
否则会丢全部文件访问权限）。

## 验收步骤

1. 打开应用，选 新4K影视（或 4KVM），播一集（第 1 集即可）。
2. 转圈：解析/嗅探期间转圈应正常转，播起来或失败框出现时消失
   （fix29 的行为，本包没动）。
3. 贴日志里这几类行：
   - `native sniffer probe` 两行（约 4 秒、约 12 秒各一行）；
   - `native sniffer console` 相关行（有就贴）；
   - `native sniffer url` 里有没有 `nbmovie_wasm.426511b7.js`；
   - 有没有嗅到媒体地址 / 有没有超时。

## 根据探针结果分流判断

- `em=false`：Alpine 没初始化（episodeManagerInstance 不存在）——
  问题在页面 JS 初始化本身，不在驱动；看 `native sniffer console`
  里有没有 Alpine 报错。
- `link=false`：剧集链接没找到（`a[data-line="1"][data-episode="1"]`
  不存在）——可能是这一集的 line/episode 编号不是 1/1，或页面结构变了；
  看 `native sniffer console` 和页面实际结构。
- `errShown=true`：播放器自己报了错，看 `errMsg` 的文案是什么。
- `vis=hidden`：可见性仍有问题（1x1 VISIBLE 没起效）——需要换别的办法
  让页面按可见处理（比如嗅探期间把 WebView 放大/临时显示）。
- `em=true, link=true, vis=visible, errShown=false` 但
  `nbmovie_wasm.426511b7.js` 仍没出现：加载链在 loadPlayUrl/WASM
  import 这一步卡住，看 `native sniffer console` 里有没有
  Uncaught (in promise) 之类的错误。
- 如果 `nbmovie_wasm.426511b7.js` 出现了，随后应该有 fetch 和 m3u8
  请求，嗅探器命中后 MPV 开始播——那就是 fix31 修好了。

## 验证（已做）

- javalang 解析改后 SpiderSniffer.java：0 failures。
- grep：`->` 0 处；`androidx` 只在类注释里 1 处（基线原有，无引用）；
  `com.github.catvod` 0 处。
- 驱动 JS、探针 JS 各写成独立文件并 `node --check` 通过；把 Java 文件里
  拼出来的字符串抽出来逐字比对，与两个文件完全一致，抽出来的版本再
  `node --check` 也通过。
- `diff -r` 对比 fix30 树：只改了 SpiderSniffer.java 一个文件。
- zip 经 `unzip -t` 校验通过。
