# Phase 11 fix16：小窗 VO 没跟上时 vid 重建 + 关小窗后声音停掉

只改一个文件：`SpiderMpvPlayerActivity.java`（加本说明）。

## 背景

fix15 设了 `android-surface-size`（774x324），日志里 `pip surface-size set
774x324` 打了两次，四层 View 尺寸也全是 774x324，视频 1920x802——小窗里
画面还是只有一半/三分之二。mpv 0.42.0 源码：这个选项只在
`android_reconfig()`（video/out/opengl/context_android.c）里读，设属性
理论上应触发 VOCTRL_EXTERNAL_RESIZE 让 VO 重算 viewport，但手机上显然
没生效（属性没生效 / reconfig 没跑，两环缺读回无法区分）。

第二个症状：点小窗 X 关闭后视频没了、声音还在播，只有关闭整个浏览器才停。

## 改了什么

### （A）小窗 viewport：先验证，验证不过就重建视频链

- 新增 `checkSurfaceSizeAndMaybeReinit(w, h)`，在 `surfaceChanged`（小窗、尺寸变了）
  和 500ms `settled` 任务里，`setMpvSurfaceSize` 之后调用。
- 设完立刻读回：`getPropertyString("android-surface-size")` 原值 +
  `getPropertyInt("dwidth")` / `getPropertyInt("dheight")`（VO 当前显示尺寸），
  打一行 `native mpvplayer pip surface-size check set=.. dw=.. dh=.. want=WxH`。
  读失败记 `fail`，当未知处理，绝不崩。
- VO 尺寸已知且和目标不一致时，强制视频链重建：`vid` 切 `no`，300ms 后切回
  `auto`，打 `pip vid reinit off` / `on`，切回后立刻再读一次 dwidth/dheight，
  打 `pip surface-size check2 dw=.. dh=..`。只动视频轨，音频不停。
- 节流：每种尺寸只做一次（`lastVidReinitW/H`），两次尝试至少隔 800ms；
  进小窗时重置，允许每个小窗会话做一次。纯音频（`fileLoaded` 为 false 或
  `videoW/videoH` 为 0）不碰 vid，只记 `pip vid reinit skipped no video track`。
- 全程不 detach、不 attach surface（fix12 证明那会把画面彻底弄死）。
  fix15 的 `setMpvSurfaceSize` 调用原样保留，新逻辑是包在它外面。

### （B）关小窗后声音还在播

- 新增 `onStop()`：打 `native mpvplayer onStop inPip=.. bgMode=.. finishing=..`；
  `isFinishing()` 时立刻 `destroyMpv()`；不在小窗、不是后台模式时补暂停
  （和 `onPause` 同样的 `pause=true` + `pausedByLifecycle=true`）。
  后台模式（bgMode）和小窗里不暂停，正常退出小窗也不经过 onStop。
- `onPictureInPictureModeChanged(false)` 分支开头打
  `pip exit finishing=..`，`isFinishing()` 时立刻 `destroyMpv()`。
- `onPause()` 开头和 `onDestroy()` 开头各加一行状态日志
  （`onPause inPip=.. bgMode=..` / `onDestroy finishing=..`），
  下轮日志定回调顺序。其余行为不动：后台播放和小窗继续播照常工作。

## 验收

1. 播视频 → 进小窗：画面铺满整个小窗，不是一半/三分之二。
2. 还是一半：贴 `native mpvplayer pip surface-size check` 和 `check2` 两行
   （看 dw/dh 读回是多少、vid 重建后变没变）。
3. 点小窗 X 关闭：声音立刻停；再打开浏览器没有残留声音。
4. 退出小窗回正常界面：视频回来，画面正常；全屏/切集/比例按钮/切源照常；
   后台播放照常（切后台继续播，回来继续看）。
