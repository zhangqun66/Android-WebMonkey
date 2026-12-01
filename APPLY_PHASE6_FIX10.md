# Phase 6 fix10：播放器加「网页播放」退路

## 改了什么

只做一件事：播放页控制栏加一个「网页播放」按钮，点它就用当前播放地址（playUrl，传给 MediaPlayer 的同一个 URL）另开一个全屏 WebView 页面播。

### 为什么

用户 2026-11-30 08:03 在 Termux 对跑着的 Go 服务做了 curl，结论是决定性的：

```
HTTP/1.1 200 OK
Accept-Ranges: none
Content-Type: video/mp4
ftypiso5iso5iso6mp411moov...avc1...
```

Go 的 `/api/youtube/play` 返回的就是一个普通渐进式 MP4 文件流（H.264，moov 在文件头），不是 HLS、不是 DASH、没有 302 跳转，不用再解析。但 MediaPlayer 播它会卡住：Go 吐数据慢（准备用了 10 秒）+ `Accept-Ranges: none`（不支持断点续传），MediaPlayer 播着播着就没数据了，只能停在那等；浏览器/Chrome 的缓冲大得多，同一个链接播得动。播放器代码已核对过：onPrepared 后会调 start()，没有应用侧自己暂停的 bug。

所以加 WebView（Chrome 内核）当退路。localhost 的 Go 链接不需要自定义 header，Phase 3 那个“WebView 的 `<video>` 带不上 header”的限制在这里不成立。

### 改动清单（4 个文件）

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderPlayerActivity.java`
  - 控制栏加 `btnWeb`（「网页播放」按钮，放在「外部播放器打开」旁边），点它调新加的 `openWebPlayer(playUrl)`；playUrl 为空时 Toast 提示。
  - 主题着色和「外部播放器打开」按钮一样（btnPrimary + accentText）。
  - MediaPlayer 的行为一个字没动。
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderWebPlayerActivity.java`（新建）
  - 全屏一个 WebView（代码里建，不加 layout xml），加载内置 HTML：`<video src="URL" controls autoplay playsinline style="width:100%;height:100%">`，URL 从 Intent extra `"playUrl"` 取，做过 HTML 转义。
  - WebSettings：JavaScript 启用；`setMediaPlaybackRequiresUserGesture(false)`（否则 autoplay 带声音播不出来）；硬件加速按默认，不关。
  - WebChromeClient 处理视频全屏（onShowCustomView / onHideCustomView，custom view 盖到根布局上，退出时还回来）。
  - onPause 调 webView.onPause()，onResume 调 webView.onResume()，onDestroy 调 webView.destroy()；返回键：视频全屏时先退全屏，否则关本页回播放页。
  - 打开时打日志 `native webplayer open url=<url 前 120 字符>`。
  - 没用到 R，所以没有 R 的 import。
- `android-studio-project/WebMonkey/src/main/res/layout/activity_spider_player.xml`
  - 底部按钮行加 `btn_web`（「网页播放」，和「外部播放器打开」同款式）。
- `android-studio-project/WebMonkey/src/main/AndroidManifest.xml`
  - 注册 `.spider.SpiderWebPlayerActivity`（和 SpiderPlayerActivity 同样的 configChanges 写法，不带 PiP）。

## 应用方法（Termux）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase6-fix10.zip; git add -A; git commit -m "phase6 fix10: webview playback fallback for slow relay mp4"; git push
```

推完等 Actions 变绿，按老办法下载 APK 覆盖安装（别先卸载）。

## 验收清单

1. 进油管推流 1080P，内置播放器卡住后点「网页播放」，同一个链接在网页播放里能接着播不卡；日志里有 `native webplayer open url=http://127.0.0.1:8765/...`。
2. 网页播放里点视频的全屏按钮能全屏，返回键先退全屏、再按一次回播放页。
3. 其它源的内置播放不受影响（MediaPlayer 一行没动）。
4. 播放页控制栏里「网页播放」和「外部播放器打开」并排，主题颜色一致。

## 已知限制

- 网页播放是退路，不是换播放器：MediaPlayer 仍是默认，点「网页播放」才走 WebView。
- 如果 Go 服务本身没起，网页播放同样播不了（链接还是同一个 8765）。
- 需要自定义 header 的源（比如央视 HLS）走网页播放还是播不了——那个限制还在，退路只解决 Go 推流这种不需要 header 的链接。
- JsServer 换 jar 仍需重启；华视影院 TG 分类、UVod 不在这一轮；播放器仍是 MediaPlayer（exo 线已停，没碰）。
