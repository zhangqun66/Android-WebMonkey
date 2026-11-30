# Phase 7 fix9：MPV 关 TLS 校验 + 网页播放器加诊断

## 背景（fix8 装机日志已实测）

- MPV 播 https 的 m3u8 全报 `-13`，mpvlog 白纸黑字：
  `[e][curl] error: SSL peer certificate or SSH remote key was not OK`
  `[e][curl] TLS certificate verification failed.`
  还提示 `pass --tls-verify=no`。
  原因是 libmpv 内嵌的 mbedTLS 在 Android 上没有可用 CA 证书包，所以**所有 https 流都会失败**，http 的 Go 中继能播。修复就是关掉 MPV 的 TLS 校验。
- 网页播放器新问题：**有声音没画面**。HTML 已核对过：html,body 高 100%，video 宽高 100% object-fit:contain，没有 CSS 塌陷 bug。所以不改尺寸，改成加诊断：区分“视频轨道没解出来（编解码器不支持）”还是“渲染问题”。
- fix8 已验证通过的别碰：PiP、小窗、选择框三个按钮、parse=0 直播不嗅探、重试嗅探——本轮都没动。

## 改了什么（只改 2 个文件）

### 1. SpiderMpvPlayerActivity.java

`initMpv()` 里，create 之后、init 之前，加：

```java
mpv.setOptionString("tls-verify", "no");
SpiderLog.log("native mpvplayer tls-verify off");
```

注释写清了原因（mbedTLS 无 CA 包，fix8 日志实测）。关掉校验只影响 MPV 自己的流，不影响应用其他网络。
其余代码不动：log-file、msg-level、user-agent/referrer、retrySniffed、对话框、小窗按钮全部保留。

### 2. SpiderWebPlayerActivity.java

- WebView 创建后加一行：`webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);`（View 已 import）——强制硬件层，排除渲染层问题。
- buildHtml 的 `<script>` 里再加三段 JS 诊断，全部走 `console.error`（已有 onConsoleMessage 写进日志）：
  1. `loadedmetadata`：`video meta w=… h=… dur=…`
  2. `playing`：`video playing w=… h=… t=…`
  3. 5 秒定时器：若 `videoWidth===0 && currentTime>0`，报 `video no video track (videoWidth=0) - codec maybe unsupported`
- 其余代码不动：video 尺寸 CSS 不动，onReceivedError / onConsoleMessage / onShowCustomView、DOM 存储、mixed content、状态栏设置全部保留。

## 限制

- 校验通过：两个文件 javalang 解析 0 失败；diff 对 fix8 暂存只有这两个文件有改动；无 AndroidX、无 lambda、无 `com.github.catvod.spider` import；manifest、build.gradle、workflow 都没动。
- 本机无法编译 Android 工程，照例由 Actions 验编。
- `tls-verify=no` 是绕过证书校验，只用于播流；不要把它当成通用做法。

## push 命令（Termux 里执行）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix9.zip; git add -A; git commit -m "phase7 fix9: mpv tls-verify off + webplayer diagnostics"; git push
```

覆盖安装，别先卸载（卸载会清掉所有文件访问权限）。

## 验收清单

1. **界影视那条 m3u8 用 MPV 直接播起来**：日志应有 `native mpvplayer tls-verify off`，且不再出现 `TLS certificate verification failed`；`native mpvplayer started` 出现。
2. **网页播放器再播一次**：把 `native webplayer console` 里的三行贴出来——`video meta w=…` / `video playing w=…` / 有没有 `no video track`。有画面时 meta/playing 的 w/h 应大于 0；若出现 `no video track`，就是视频轨道没解出来（编解码器问题），不是渲染问题。
3. **照旧**：tgvidio Go 流（parse=0 直播不嗅探）、PiP、小窗、选择框三个按钮，都应和 fix8 一样正常。
