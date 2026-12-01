# APPLY — Phase 11 fix28：嗅探器按原版 TVBox 补两行（4kvm 播放根因）

## 根因（已核对原版代码）

用户指出：原版 TVBox 能正常播 4kvm，我们的不行。
对照原版 `app/.../ui/custom/CustomWebView.java`（zhangqun66/tvbox），
找到我们漏的两行：

1. **`settings.setMediaPlaybackRequiresUserGesture(false)`**
   WebView 默认要求用户手势才能播媒体。我们的嗅探器是 1 像素隐形
   WebView，没人能点它，播放页的 ArtPlayer 永远不开始加载，
   m3u8 请求根本不发——所以嗅探 20 秒超时，跟地址 pattern 无关。
   fix26 的 `/m3u8/` 判断没错，只是请求从来没发出来。
   原版 CustomWebView.initSettings() 里就有这一行。

2. **`onPageFinished` 里执行自动播放脚本**
   原版 onPageFinished 会 `evaluate(getScript(url))`（按站配的自动点击脚本）。
   我们没有按站配的脚本，改成一条通用兜底：让页面里所有 `<video>`
   都 `play()`，多一次触发加载的机会；没有 video 元素时什么也不做。

原版 Sniffer.isVideoFormat 的 pattern（`.m3u8/.mp4/...` 后缀 + `video/tos`）
和我们的 isMediaUrl（后缀 + fix26 的 `/m3u8/`）等价，pattern 不是问题。

## 改动（1 个文件，含 fix26 + fix27）

`WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`
- `start()` 里加 `setMediaPlaybackRequiresUserGesture(false)`（+ 注释）。
- WebViewClient 里加 `onPageFinished`，`evaluateJavascript` 播放所有 video。
- fix26 的 `/m3u8/` 判断、fix27 的 `native sniffer url` 诊断日志都在。

## 覆盖安装 / 验收

1. 覆盖安装（不要卸载），打开应用。
2. 选 新4K影视 / 4KVM，打开任意一部片，第 1 集播放。
3. 预期：几秒内开始播，不再 20 秒超时。
   如果还超时，把 `native sniffer url` 那几行贴回来——
   那说明这站还要别的触发条件，再按原版对。

## 回滚

把本文件用 fix27 版覆盖即可（只改了这一个文件）。
