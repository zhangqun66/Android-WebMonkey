# APPLY — Phase 11 fix33：嗅探器对标原版 TVBox（拦广告统计 + 补 WebSettings + 超时放宽到 45 秒）

## 背景（为什么做这次改动）

fix32 的探针已经给出决定性证据（用户 2026-12-01 19:20–19:21 日志，两次嗅探）：

- `native sniffer start v32` 出现了——装的包是对的，不是旧包。
- `native sniffer page finished` 一次都没出现——页面加载完的回调从没触发。
- 两次探针（启动后 6 秒和 14 秒）结果完全相同：Alpine 是 `undefined`，剧集链接还没进 DOM，
  `readyState` 一直是 `"loading"`——页面 14 秒了还在解析中，defer 的 app.js/alpine.js 到 10–11 秒
  才开始下载。页面可见（`vis=visible`），也没有 JS 报错。
- 用户原话：“不要怀疑源，哪个源在 tvbox 可以播放，是我们播放器有问题”——源没问题。

对照原版 TVBox（CustomWebView + ParseJob）核实：原版解析超时只有 15 秒，比我们的 20 秒还短，
原版 15 秒内就能播——原版是加载得比我们快，不是在等。最关键的差别：原版 `shouldInterceptRequest`
里 `isAd(host)` 直接返回空响应，广告/统计域名根本不下载；我们的嗅探器什么都拦，慢的广告资源
拖住 load 事件，页面永远走不完。原版另有我们没有的 WebSettings 和第三方 Cookie 设置。

## 改了什么（只改一个文件）

把本包里的

```
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java
```

覆盖到仓库里的同名文件：

```
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java
```

其余文件不动。本包是 fix32 整棵树的拷贝 + 这一个文件，别的文件和 fix32 完全一致。

1. **拦广告/统计域名（对标原版 isAd）**：`shouldInterceptRequest` 两个重载开头先取 host，
   为空或命中内置表（googletagmanager、googletagservices、google-analytics、analytics.google、
   doubleclick、googlesyndication、googleadservices、connect.facebook.net、facebook.net、hotjar、
   hm.baidu、umeng、cnzz；等于或以 `.` + 表项结尾都算）就直接返回空响应（text/plain 空体），
   并记一行 `native sniffer blocked <host>`；被拦的请求不再走 logUrl/checkHit。
   （原版查线路配置的 ads 列表，宿主侧没有那份列表，改用内置常见表；视频地址不可能来自这些域名。）
2. **补齐原版的 WebSettings**：`setUseWideViewPort(true)`、`setLoadWithOverviewMode(true)`、
   `setDatabaseEnabled(true)`、`setSupportZoom(true)`、`setBuiltInZoomControls(true)`、
   `setDisplayZoomControls(false)`、`setJavaScriptCanOpenWindowsAutomatically(false)`，
   再加 `CookieManager.setAcceptThirdPartyCookies(webView, true)`。
3. **超时 20 秒 → 45 秒**：`TIMEOUT_MS` 改 45000；驱动最多次数 12 → 30（30×1.5 秒 = 45 秒，
   和超时对齐）；探针加第三次（start 后约 30 秒）；logUrl 上限 40 条 → 60 条。
4. **指纹日志保持 `native sniffer start v32` 不变**（不要改成 v33——用户装机日志里认的就是 v32
   这一行；本包仍打 v32 指纹，靠 commit 区分构建）。

## 验收步骤

1. 解压本包到仓库根目录覆盖（只覆盖上面那一个 Java 文件），提交、推送，等 Actions 变绿。
2. 覆盖安装 APK（不要卸载重装），选 4KVM（或新4K影视），播一集。
3. 贴 spider-debug.txt 里嗅探相关的行，重点看：
   - 有没有 `native sniffer start v32`（没有 = 装的还是旧包，先重装）；
   - 有没有 `native sniffer blocked ...` 的行（广告/统计被拦的证据；4kvm 至少会拦掉
     `www.googletagmanager.com` 那一次）；
   - `native sniffer probe` 三行（约 6 秒 / 14 秒 / 30 秒）——重点看第三行：`ready` 是不是变成
     `"complete"`、`alpine` 是不是不再是 `"undefined"`、`em`/`link` 是不是变成 true；
   - 有没有 `native sniffer page finished`（这次页面若能在 45 秒内走完，就该出现）；
   - 有没有 `nbmovie_wasm.426511b7.js`（WASM JS 动态 import，加载链跑起来的标志）；
   - 45 秒内有没有嗅到媒体地址开始播放（转圈应在解析/嗅探期间一直转，播起来或失败框出现时消失）。
4. 预期：超时从 20 秒变成 45 秒——如果 45 秒还是超时，日志里会多一行 30 秒探针，
   凭它的 `ready`/`alpine`/`em` 再定下一步（不要只贴“还是播不了”）。

## 回滚

只改了一个文件。把仓库里的 SpiderSniffer.java 恢复到 fix32 的版本即可（git checkout 那个文件）。
