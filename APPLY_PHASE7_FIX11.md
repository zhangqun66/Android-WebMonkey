# Phase 7 fix11：loadfile 之前补调 attachSurface（修 MPV 有声没画面）

## 背景（根因已读代码确认）

- 用户反馈 MPV 有声音没画面，而且 tgvidio 的 Go 流（H.264 MP4，老播放器能出画面）同样没画面——两条流同症，问题在 MPV 渲染不在流。
- 根因：详情页进 MPV 是先解析地址（约 1 秒）再建 MPV，而 SurfaceView 的 surface 在 onCreate 后十几毫秒就建好了。`surfaceCreated` 里是 `if (mpv != null) mpv.attachSurface(...)`——触发时 mpv 还是 null，直接跳过；之后 `initMpv` 只调 init + `maybeStart`，`maybeStart` 只管 loadfile，没有任何地方补调 attachSurface。所以 MPV 从头到尾没拿到画面输出口：音频照播，画面没地方画。
- 老播放页「MPV 播放」按钮那条直传路径没这问题——它在 onCreate 里同步建 MPV，surface 后建，surfaceCreated 时 mpv 已存在，attach 正常。
- fix9 的 TLS 修复、fix10 的诊断都还在：文件是全量替换，fix10 的 FILE_LOADED 诊断（视频属性 + mpv 日志）也在这一个包里。

## 改了什么（只改 1 个文件）

### SpiderMpvPlayerActivity.java（maybeStart() 里，第 640–652 行）

在 url 为空判断之后、loadfile 的 try 之前，插入补调 attachSurface：

```java
if (surfaceReady && holder != null) {
    try {
        mpv.attachSurface(holder.getSurface());
        SpiderLog.log("native mpvplayer attach surface before loadfile");
    } catch (Throwable e) {
        SpiderLog.log("native mpvplayer fail attachSurface before loadfile " + e);
    }
}
```

覆盖所有时序：surface 先建的情况在这里补上；surface 后建的情况 surfaceCreated 里已经 attach 过，这里重复 attach 同一个 surface 是无害的。surfaceCreated、initMpv、loadfile 本身、重试嗅探、对话框、小窗、tls-verify、fix10 的诊断代码全部没动。

## 限制

- 校验通过：改过的文件 javalang 解析 0 失败；diff 对 fix10 暂存只有这 13 行新增；无 AndroidX、无 lambda、无 `com.github.catvod.spider` import；manifest、build.gradle、workflow 都没动。
- 本机无法编译 Android 工程，照例由 Actions 验编。

## 重要：直接解压一次就行，不用先推 fix10

这个包是在 fix10 暂存上打的，文件是全量替换——fix10 的诊断和 fix11 的修复都在里面。你现在的仓库树是 fix9 的状态，**不用先推 fix10，直接在当前树上解压这个包一次就行**。

## push 命令（Termux 里执行）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix11.zip; git add -A; git commit -m "phase7 fix11: attach surface before loadfile"; git push
```

覆盖安装，别先卸载（卸载会清掉所有文件访问权限）。

## 验收清单

1. **再播界影视和 tgvidio 任意一条，画面应该直接出来**（声音、画面都有）。
2. 日志应有 `native mpvplayer attach surface before loadfile`，以及 fix10 的 `native mpvplayer video w=... h=...`（w/h 大于 0）。
3. 若仍黑屏，把 `native mpvlog` 里带 VO 的行贴出来。
4. 照旧：PiP、小窗、选择框三个按钮、重试嗅探，都应和之前一样正常。
