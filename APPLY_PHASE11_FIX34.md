# APPLY_PHASE11_FIX34.md — Phase 11 fix34：嗅探 WebView 改成脱离窗口（对标原版）

## 背景

fix33 装机日志（2026-12-01 19:31–19:33，两次嗅探，构建 #77 已变绿）证明：
广告拦了（`native sniffer blocked www.googletagmanager.com` 出现），资源加载变快了
（第二次全部 21 条 URL 在 1 秒内到齐），但探针在 6 秒、14 秒、30 秒三次结果完全
相同——`{"alpine":"undefined","em":false,"link":false,"videos":0,"ap":false,
"wasmCfg":true,"errShown":false,"errMsg":"","vis":"visible","ready":"loading"}`。
即：所有字节 1 秒就到了，页面 30 秒了还在解析中（readyState 一直是 "loading"），
Alpine 从没初始化；`native sniffer page finished` 依然一次都没出现。
用户分别在约 36 秒和约 42 秒手动关了播放器（没等到 45 秒超时）。

桌面取证已排除页面本身问题（curl 1.5 秒下完 104KB、内联脚本正常、文档正常结尾、
无 document.write/同步 XHR/死循环）。

用户新要求（2026-12-01 19:34）：“还是找原始的tvbox的嗅探方法吧”。

原版 TVBox（zhangqun66/tvbox）核实：`ParseJob.startWeb` 里
`App.post(() -> webViews.add(CustomWebView.create(App.get()).start(key, from, headers,
url, click, this, !url.contains("player/?url="))));`——**CustomWebView 是用
Application context（App.get()）创建的，只放进一个 List 里，永远不加到任何布局/
窗口上**。它是一个完全脱离窗口的 WebView。原版就是这么播 4kvm 的，15 秒内搞定
（TIMEOUT_PARSE_WEB = 15 秒）。

我们和原版现在唯一剩下的结构性差别，就是 WebView 的挂法：原版是脱离窗口的
（Application context，不加进布局），我们是挂在播放页根布局里的 1x1 VISIBLE
WebView（Activity context）。fix33 已经把设置、拦广告都对齐原版了，页面还是
走不完，所以就剩这一处差别最可疑——照原版改成脱离窗口。

## 本包改动（只改一个文件）

文件：`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`

1. **脱离窗口的 WebView（核心改动）**：`start()` 里改成用
   `activity.getApplicationContext()` 创建 WebView（判空保护，为空回退用 activity），
   **删掉 `parent.addView(webView)`**（LayoutParams 和 setVisibility 一起删掉；
   `parent` 构造参数保留不动，调用方不用改）。注释写明对标原版 ParseJob.startWeb。
   cleanupWebView() 里的 `getParent()/removeView` 逻辑保留（getParent() 为空时直接
   跳过，已有判空，不用改）；destroy() 流程不动。
2. **指纹改成 v34**：`SpiderLog.log("native sniffer start v32")` →
   `"native sniffer start v34"`（结构性改动，必须能从日志一眼区分是不是新包）。
3. **补原版的 onReceivedSslError**：WebViewClient 里加
   `onReceivedSslError → handler.proceed()`（对标原版 CustomWebView，证书有问题
   也继续，避免个别资源证书问题卡住加载）。新增 import
   `android.net.http.SslError` 和 `android.webkit.SslErrorHandler`；
   删掉不再用的 `android.view.View` import。
4. 其余全部保留：fix26（isMediaUrl 的 `/m3u8/`）、fix27（logUrl 上限 60 条）、
   fix28（gesture=false）、fix31（console 抓取、探针 JSON）、fix32（page finished
   日志、injectDriver 双通道、__zakaSniffTriggered 触发一次）、fix33（拦广告 13 个
   域名、原版 WebSettings、第三方 Cookie、45 秒超时、驱动 30 次、探针 6/14/30 秒）。
   超时保持 45 秒不变。驱动/探针 JS 没改（和 fix33 的 /tmp/sniff_driver33.js、
   /tmp/sniff_probe33.js 逐字一致，只差文件末尾换行）。

## 应用方法

```bash
cd ~/Android-WebMonkey
unzip -o ~/Download/webmonkey-phase11-fix34.zip
git add -A
git commit -m "phase11 fix34: detached WebView like original, ssl proceed, fingerprint v34"
git push
```

## 验收步骤

1. 等 Actions 变绿，下载 APK，**覆盖安装**（不要卸载重装，会丢全部文件访问权限）。
2. 打开 4kvm，播第 1 集（任意线路）。
3. 先看日志有没有 **`native sniffer start v34`**——没有就是旧包，别往下验。
4. 贴这几样：
   - 三行 `native sniffer probe`（6 秒 / 14 秒 / 30 秒）——看 `ready` 是不是
     变成 `interactive`/`complete`、`alpine` 是不是不再是 `undefined`；
   - `native sniffer page finished` 有没有出现；
   - `nbmovie_wasm.426511b7.js` 有没有出现在 `native sniffer url` 里；
   - 播没播起来（MPV 画面/声音）。
5. 注意：**这次 WebView 不再挂进布局，播放页里看不到 1 像素的 WebView 是正常的**——
   原版也是完全脱离窗口的，看不见不代表没在工作，看日志为准。
6. 45 秒超时仍在：如果 45 秒后还是 `MPV 播不了`，把完整日志贴回来（重点是三行
   probe + 有没有 page finished + 有没有 console 行）。

## 验证记录（本包交付前已亲自验过）

- javalang parse SpiderSniffer.java：0 failures。
- grep：`->` 0 处；`androidx` 只在注释里 1 处；`com.github.catvod` 0 处；
  `parent.addView` 0 处；`getApplicationContext` 在位；`native sniffer start v34`
  在位；`onReceivedSslError` 在位；`new WebView(activity)` 0 处。
- `node --check /tmp/sniff_driver33.js`、`node --check /tmp/sniff_probe33.js` 通过；
  Java 里 DRIVER_JS / PROBE_JS 字符串与这两个文件逐字一致（只差文件末尾换行）。
- `diff -r` 对比 fix33 树：只改了 SpiderSniffer.java 一个文件，其余 0 差异。
