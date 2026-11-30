# Phase 11 fix10：全屏压扁 + 小窗无画面

基底：fix9（run #56 已绿）。只改一个文件：

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`

fix9 的 arm64、切源缓存、封面、选集搜索一个字没动。

## 一、根因（截图定量 + 读代码，fix9 的修法是错的）

用户截图 `1000163925_0_n309.jpg`（2048x921，2400x1080 的屏等比缩放）逐像素量过：

- 视频区 x 514..1533（宽约 1019）、y 236..812（高约 576），宽高比 1.76 ≈ 16:9——**视频本身比例是对的，没有被拉伸**。用户说的“压扁”是视频窗口太小：只占屏幕一半宽、六成高。
- 视频窗口（黑底，`videoBox` 的 0xFF000000）y 234..809、高 575，横向铺满、纵向只占中间一条；上下露出深绿底——逐像素取色是 (18,51,44) = emerald 主题的 `theme.bg`（`SpiderTheme` 第 127 行 `0xFF12332B`），即 `root` 的底色。
- 换算回物理像素：videoBox 高 674px，顶部空 274px、底部空 132px。274 + 674 + 132 = 1080 = 整屏高。**videoBox 是 MATCH_PARENT 没错，但 root 的 padding 把它上下各顶掉一截。**

代码里的根因在 `setFitsSystemWindowsAll()`（约 2249 行）：

- `onCreate` 里 `root.setFitsSystemWindows(true)`，系统把状态栏/导航栏高度以 padding 形式加在 root（和 videoBox）上。
- 全屏/小窗调用 `setFitsSystemWindowsAll(false)` 时，代码只改了 `fitsSystemWindows` 开关 + `requestApplyInsets()` + `requestLayout()`，**从来不清 padding**。Android 里关开关不会自己清掉已加上的 padding，274px + 132px 就一直留着。
- 全屏：videoBox = 1080 − 274 − 132 = 674px 高，视频只能缩在中间一条，上下露绿底——和截图一像素不差。
- 小窗：窗口本身才几百 px 高，几百 px 的 padding 一扣 videoBox 高度直接归零——小窗里没视频。
- fix9 的 `layoutSurfaceToVideoAspect()` 没错（实测 surface 1022x575，正好是按当前 videoBox 2048x575 算出的最大矩形），错在它算的时候 videoBox 本身已经被 padding 压扁了。只修 surface 不修 padding，治标不治本。

补充：fix5 当年加过一次清 padding（“关开关时顺手把 root 和 videoBox 的 padding 清零”），但现在的 `setFitsSystemWindowsAll()` 里已经没有清 padding 的行——在 fix6~fix9 的增量覆盖里丢了，和当年 fix3/fix6/fix7 丢失是同一类事故。本次基底直接取 fix9 已推的树，不会再丢。

## 二、改了什么（三处，都在播放页）

1. **`setFitsSystemWindowsAll()`（核心修法）**：`fits=false` 时把 root 和 videoBox 的 padding 一起清零（它俩本来就没设计 padding）；`fits=true` 时才 `requestApplyInsets()` 让系统重新加上。退全屏/出小窗走 `fits=true`，内边距恢复，正常模式不受影响。
2. **`surfaceChanged()`（第二道保险）**：原来是空实现。`applyVideoAspect()` 里 `videoBox.post()` 的回调可能跑在重布局之前、拿到旧尺寸；surface 尺寸一变就按当前 videoBox 重算一次。尺寸没变时 `layoutSurfaceToVideoAspect()` 内部直接返回，不会死循环。
3. **`maybeStart()`（小窗相关）**：surface 重建（如进小窗时 surface 销毁重建）会再调到这里；已经播起来的文件（`fileLoaded==true`）只补 `attachSurface`、不再 `loadfile`，不然进一次小窗就从头重播。切集时 `fileLoaded` 已在换地址前置 `false`，不受影响。

## 三、验证

- javalang：改过的 `SpiderMpvPlayerActivity.java` 0 failures。
- 禁用项：0 androidx、0 lambda（`->`）、0 宿主 `package com.github.catvod.spider`。
- diff vs fix9：只有这一个文件，三处改动；`layoutSurfaceToVideoAspect` / `keepaspect` / `ivCover` / arm64 / 切源缓存 / 选集搜索全部原样。

## 四、push

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix10.zip; git add -A; git commit -m "phase11 fix10: clear stale fitsSystemWindows padding in fullscreen and PiP"; git push
```

覆盖安装，别卸载。

## 五、验收

- 全屏播 16:9 的片子：画面铺满整屏、比例正常，上下不再有绿边；竖视频全屏同样铺满。
- 进出全屏、旋转、换集后画面都不变形、不缩小。
- 小窗：画面正常显示，不再是黑窗；进小窗不从头重播。
- 退全屏/出小窗：详情区和状态栏恢复正常，列表不错位。
