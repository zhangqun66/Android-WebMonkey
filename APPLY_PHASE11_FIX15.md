# Phase 11 fix15：小窗只剩一半——告诉 MPV 新 surface 尺寸

## 诊断结论（用户 2026-11-30 19:29 贴的 fix14 日志，已钉死）

- enter：`win=1080x2400 box=1080x600 surfView=1080x600 surfFrame=1080x600 video=1920x818`
- surfaceChanged + settled：`win=760x324 box=760x324 surfView=760x324 surfFrame=760x324 video=1920x818 aspect=全框`
- **小窗稳定后，窗口、videoBox、SurfaceView、surface 帧四层全都跟上了（760x324，正好是视频 1920:818 的比例），布局层没有问题。**所以“只剩下一半”不是 View/布局的错，是 MPV 的 VO 还拿着挂 surface 时的旧尺寸（1080x600）在画，画进已经缩到 760x324 的 buffer 里被裁掉——只剩大约下半截。这也解释了 fix11（只改 View）为什么没用。
- fix12 的 detach/attach 已证明不能碰（会把画面彻底弄死），这轮绝对没碰。

## 先验再写（已验过，不是猜的）

- 项目用的 libmpv 是 `io.github.midasvo:libmpv:1.4.0`（build.gradle 里有）。从 Maven Central 下了这个 AAR（53,115,309 字节），解出 arm64 的 `libmpv.so`，`strings` 搜 `android-surface-size`：**命中 1 处，选项存在**（周围是其他 mpv 选项名，确认是注册的选项）。
- AAR 的 `classes.jar` 里 `MPVLib` 有 `setPropertyString` 方法（项目里已有 `setPropertyBoolean` / `setPropertyDouble` 的用法，同路）。
- 官方做法（mpv-android 自己的 `BaseMPVView.surfaceChanged`，已在 GitHub 上核对过原文）：

  ```kotlin
  override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
      MPVLib.setPropertyString("android-surface-size", "${width}x$height")
  }
  ```

  格式就是 `"WxH"`，和本轮用的写法一致。

## 改动（只改 `SpiderMpvPlayerActivity.java` 一个文件，3 处，全是新增）

1. 新增 `setMpvSurfaceSize(int w, int h)`：`mpv == null` 或尺寸 <= 0 时直接返回；`mpv.setPropertyString("android-surface-size", w + "x" + h)`，打一行日志 `native mpvplayer pip surface-size set WxH`；try/catch 包住（和 `applyAspectMode` 同一路写法，失败只记日志不崩）。
2. `surfaceChanged()` 里小窗且尺寸真的变了时（已有 `lastPipSurfaceW/H` 防抖），`logPipDiag("surfaceChanged")` 之后调 `setMpvSurfaceSize(width, height)`。
3. 500ms settled 延迟任务里，`layoutSurfaceToVideoAspect()` + `logPipDiag("settled")` 之后，如果还处在小窗里（`isPipNow()`，防 500ms 内已退小窗），调 `setMpvSurfaceSize(surfaceView.getWidth(), surfaceView.getHeight())`。

## 没动

- 不 detach、不 attach、不 loadfile；正常播放、全屏、退出小窗的路径一个字没动；比例按钮、扫一次、fix14 的诊断日志照常。
- diff vs fix14：只有 `SpiderMpvPlayerActivity.java` 一个文件 + 本文档，全是新增行，0 删除改写。

## 验证（亲自验过）

- javalang：`SpiderMpvPlayerActivity.java` 0 failures。
- 禁项：0 androidx、0 lambda（`->`）、0 宿主 `package com.github.catvod.spider`。
- `detachSurface` / `attachSurface` 没有新增调用点（fix12 的教训）。

## 验收

- 播视频，进小窗：画面是不是完整了（不再只有下半截）。
- 退出小窗、切集、比例四档、切源照常。
- 如果还是一半，贴 `native mpvplayer pip surface-size set` 和 `native mpvplayer pip diag settled` 两行。

## Push

```
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix15.zip; git add -A; git commit -m "phase11 fix15: tell mpv new surface size in pip via android-surface-size"; git push
```
