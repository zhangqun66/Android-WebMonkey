# Phase 7 fix10：MPV 开播时打视频诊断

## 背景（fix9 装机日志已实测）

- TLS 修复生效：`tls-verify off` 后，界影视 ppvod01 m3u8 1 秒就 `native mpvplayer started`，无 -13、无 TLS 失败行、无失败框。文件加载并开始播了，但用户说**没画面**。
- 已排除：MPV 页根布局黑色不透明背景不是原因（老播放页 activity_spider_player.xml 的根布局和 video_box 同样是 #000000 不透明背景，SurfaceView 照常出画面）。MPV 的 surface/attach/loadfile 流程（surfaceCreated→attachSurface→maybeStart，双就绪才 loadfile）与上游 mpv-android 一致，本轮没动。
- 同一条 m3u8 在网页播放器里也是有声没画面（11:51 日志），两个渲染器同症，可能是流本身（视频轨道/编解码器）也可能是 vo。当前日志看不到答案，因为 dumpMpvLog() 只在失败时才调，started 时不打 mpv 日志。

## 改了什么（只改 1 个文件）

### SpiderMpvPlayerActivity.java

在 initMpv() 的 observer.event() 里，MPV_EVENT_FILE_LOADED 分支原来只有三行（fileLoaded=true、打 "native mpvplayer started"、setButtonsEnabled(true)）。现在改成：

1. fileLoaded = true 保持；
2. 打 "native mpvplayer started" 保持；
3. 新增：调一次 dumpMpvLog()（已存在的方法，失败时用的就是它；started 时也打最后 40 行，就能看到 VO 初始化和视频流信息）；
4. 新增：读视频属性并打一行日志，格式固定：
   `native mpvplayer video w=… h=… codec=… fmt=… hwdec=… acodec=…`
   其中 w=video-params/w，h=video-params/h，vcodec=video-codec，vfmt=video-format，hwdec=hwdec-current，acodec=audio-codec。每个属性单独 try/catch，出错或 null 就记 "?"（新加的 private String prop(String name) 小方法）；
5. 新增：如果 w 是 "0"、"?" 或空（没有视频轨道或没解出尺寸），再打一行 `native mpvplayer video no video track w=…`，并 Toast 一句 "MPV 已开播但没有视频画面（可能是视频格式问题）"。Toast 走 runOnUiThread（observer 回调不在主线程）。**不弹失败框、不 finish、不停播**（音频还在播，别打断用户）；
6. setButtonsEnabled(true) 保持。

其余代码一字没动：surface 回调、maybeStart、loadfile、重试嗅探、对话框、小窗、tls-verify 全部保留。

## 限制

- 校验通过：改过的文件 javalang 解析 0 失败；diff 对 fix9 暂存只有这一个文件有改动；无 AndroidX、无 lambda、无 `com.github.catvod.spider` import；manifest、build.gradle、workflow 都没动。
- 本机无法编译 Android 工程，照例由 Actions 验编。
- 本轮只加诊断，不改播放行为；下一次修什么，等这轮日志说了算。

## push 命令（Termux 里执行）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix10.zip; git add -A; git commit -m "phase7 fix10: mpv video diagnostics on started"; git push
```

覆盖安装，别先卸载（卸载会清掉所有文件访问权限）。

## 验收清单

1. **再播一次界影视那条**（PY聚合 → 界影视 → 电影 → 蓝光），把 `native mpvplayer video w=…` 那行贴出来，再把 `native mpvlog` 里带 VO / Video / vo 的行贴出来。
   - 若 w=0 或出现 `no video track`：就是流没有视频轨道 / 解不出来（编解码器问题）。
   - 若 w/h 正常（比如 1920x1080）但仍黑屏：就是 vo / 渲染问题，下一步再看。
2. **另问一句**：tgvidio 那条 Go 流（http://127.0.0.1:8765/stream/…）在 MPV 里有没有画面？用来区分是某条流的问题还是所有流都没画面。
3. **照旧**：tls-verify off、PiP、小窗、选择框、重试嗅探都应和 fix9 一样正常。
