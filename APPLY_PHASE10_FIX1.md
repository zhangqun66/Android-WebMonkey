# Phase 10 fix1：全屏/小窗顶部不再留空条

## 先说清楚：不是“影视”两字留的

播放页的顶栏标题是片名（`updateTitle` 用的是 epName/title），“影视”这两个字只在**后台播放通知的渠道名**里（“影视后台播放”），屏幕上根本没有它。

上面那截空条真正的来源是 `onCreate` 里的一行：

```java
root.setFitsSystemWindows(true);   // 约 264 行
```

这是正常模式下用的——让内容不压状态栏。但进全屏/小窗时没人把它关掉，根布局仍按状态栏高度在顶部留内边距，`videoBox` 再怎么 `MATCH_PARENT` 也被往下顶，上面就空出一截深色条。`applyVideoAspect()` 全屏/小窗时虽然把 videoBox 高度设成了 `MATCH_PARENT`，但根布局的内边距还在，所以视频还是顶不满。

还有一个次要问题：进全屏时只藏了下面详情区，48dp 的顶栏（返回+片名，半透明黑底）一直盖在画面顶部，直到 4 秒自动隐藏。

## 改了什么（只改了 `SpiderMpvPlayerActivity.java` 一个文件）

1. 新增 `setFitsSystemWindowsAll(boolean)`：root 和 videoBox 的 `setFitsSystemWindows` 一起开关，调用前判空；`requestApplyInsets()` 只在 API >= 20（KITKAT_WATCH）时调，随后 `root.requestLayout()` 让内边距立即生效。
2. `applyFullscreenLayout()`：
   - 进全屏（`fullscreenMode != 0`）：`setFitsSystemWindowsAll(false)`，并立即 `hideControls()`（顶栏+底栏都藏，不等 4 秒自动隐藏）。
   - 退全屏（`fullscreenMode == 0`）：不在小窗里时 `setFitsSystemWindowsAll(true)` 恢复；详情区恢复显示（已有），控制条调 `showControls()` 恢复（自带 4 秒自动隐藏）。
3. `onPictureInPictureModeChanged()`：
   - 进小窗：`setFitsSystemWindowsAll(false)`，画面顶满。
   - 出小窗：只有 `fullscreenMode == 0` 时才恢复 `setFitsSystemWindowsAll(true)`；全屏时保持 false，不抢。

## 没动的东西

沉浸式 flags、videoBox MATCH_PARENT、`applyVideoAspect`、PiP 比例、设置弹窗、内嵌图标、tls-verify、attach surface、嗅探、失败框、选集/线路/简介区全部保留。**没有改视频拉伸**——mpv 保持原比例居中；如果黑边是视频自身比例和屏幕比例不一致造成的，那是正常的，不用修；这轮只修布局留空。

## Push 命令

```
cd ~/webmonkey; unzip -o ~/webmonkey-phase10-fix1.zip; git add -A; git commit -m "phase10 fix1: no top gap in fullscreen and pip"; git push
```

## 验收清单

- [ ] 全屏时视频顶到屏幕最顶上，上面没有深色空条
- [ ] 全屏刚进时顶栏不出现（点画面才出来）
- [ ] 小窗里画面也顶满，没有空条（竖视频竖窗、横视频横窗不变）
- [ ] 退全屏后状态栏、详情区、控制条都恢复
- [ ] 出小窗后状态栏、详情区、控制条都恢复
- [ ] 其余照旧（内嵌图标、⚙ 弹窗、全屏沉浸式、选集/线路/简介区）

## 已知限制

- 图标是 Unicode 符号，极少数系统字体缺字可能显示方框；声道切换依赖 MPV track-list，单音轨时显示“仅一个声道”；清晰度切换本质是换线路，单线路无可切项；后台靠 Activity 活着，系统杀进程就停；Android 13+ 需通知权限才显示后台通知。
- 竖视频全屏左右留黑边是正常效果（mpv 按比例居中），不是本轮修的留空问题。
