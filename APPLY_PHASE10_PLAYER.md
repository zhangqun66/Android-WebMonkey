# Phase 10：播放器改内嵌图标 + 设置弹窗 + 沉浸式全屏 + 智能小窗

## 背景

Phase 9（run #47 绿了）把播放页改成了上视频下详情、按钮换图标，用户装机后反馈：
按钮排一排感觉怪，应该是内嵌在播放器上的图标；全屏应该是播放器占满整个界面；
小窗要按视频比例智能——竖屏视频就是竖屏小窗，横屏就是横屏小窗。引擎仍是 MPV，不换。

## 改了什么（只改 1 个文件）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`
（1903 行 → 2074 行）。manifest、build.gradle、workflow、SpiderDetailActivity 一个字没动。
布局全部代码建，不加 layout xml，不加新依赖。

### 1. 控制条改内嵌图标（不要一排按钮框）

- 删掉 Phase 9 的两行按钮条（makeCtlButton 那套、btnRow1/btnRow2 及全部按钮字段）。
- 视频窗口上只剩一行内嵌图标，全部是 TextView 显示 Unicode 符号、背景透明、
  无按钮边框、白字、左右留 8dp 触摸边距：
  `[▶/❚❚ 播放暂停] [当前时间] [细 SeekBar，可拖，flex 占满] [总时间] [⚙ 设置] [⛶ 全屏] [❐ 小窗]`
  盖在画面底部，半透明黑底；点画面显/隐、4 秒自动隐藏的逻辑原样保留。
- 暂停时画面中央显示一个半透明大 ▶，播起来就藏；点它恢复播放。
- 原来的下一集、倍速、后台、换播放器、查看信息按钮全部从画面上拿掉，挪进设置弹窗。
  选集本来就在下面详情区，不用动。
- 动作方法（playEpisode、toggleFullscreen、enterPip、startBackground、
  showPlayerChoiceDialog、showVideoInfoDialog、速度设置）全部保留复用，只改触发方式。

### 2. 设置弹窗（⚙）

点 ⚙ 弹一个 framework AlertDialog（标题“播放设置”），每次点开时动态生成条目（带当前值），
用 setItems 列表；弹窗本身可返回键/点外面取消，不暂停播放：

- “清晰度：<当前 from>” → 点开二级单选框，列出全部 sources 的 from（当前打勾）；
  选一个就切源：eps 换成该源的 eps、flag 换成该源的 from、epIndex 不变、重新 resolve 播放、
  刷新下面选集网格和线路高亮；只有一个源时显示“清晰度：仅一个”，点一下 Toast“只有一个清晰度”。
- “声道：<当前音轨名/默认>” → 点开二级单选框，列出现场读的 MPV track-list 里 type=audio
  的轨道（名字取 title → lang → codec，当前 aid 打勾）；选一个就 command set aid <id>；
  读不到 track-list 或只有一条音轨时显示“声道：仅一个声道”，点一下 Toast“只有一个声道”。
- “倍速：1.0x” → 二级单选框 [0.5, 0.75, 1.0, 1.25, 1.5, 2.0]，选一个 setPropertyDouble("speed", 值)。
- “下一集” → 直接 playEpisode(epIndex+1)，关弹窗。
- “查看信息” → 直接打开已有的视频信息框（ⓘ 的内容），关弹窗。
- “换播放器” → 直接打开已有的换播放器选择框，关弹窗。
- “后台播放” → 直接走已有的 bgMode + moveTaskToBack 逻辑，关弹窗。

### 3. 全屏改成真正沉浸式

进全屏时（宽视频横屏、竖视频竖屏直接放大两种模式都一样），decorView 设
IMMERSIVE_STICKY | FULLSCREEN | HIDE_NAVIGATION | LAYOUT_STABLE |
LAYOUT_FULLSCREEN | LAYOUT_HIDE_NAVIGATION，藏状态栏和导航栏，藏下面详情 ScrollView，
视频容器 MATCH_PARENT 铺满全屏；退全屏时恢复 SYSTEM_UI_FLAG_VISIBLE + 原来的
状态栏着色和详情区显示。日志 `native mpvplayer fullscreen mode=...` 原样保留。

### 4. 小窗按视频比例智能

enterPip() 里如果 videoW/videoH 已知，用 PictureInPictureParams.Builder()
.setAspectRatio(new Rational(...)) 传参进 enterPictureInPictureMode(params)；
比例钳在 [1/2.39, 2.39] 之间（Android 限制，超了会抛错）；拿不到尺寸时回落到
原来的无参调用。打日志 `native mpvplayer pip aspect=w:h`。
进小窗仍隐藏全部控制条和详情区（Phase 9 已有），只剩画面。

### 保留不动

resolve 流程（playerContent + header）、tls-verify、attach surface、嗅探重试、
失败选择框、FILE_LOADED 诊断、进度轮询、选集网格/线路切换/简介/信息区、
bgMode 通知、playEpisode 切集逻辑、状态栏设置（非全屏时）。

## 解压方法（Termux）

```
cd ~/webmonkey; unzip -o ~/webmonkey-phase10-player.zip; git add -A; git commit -m "phase10: inline player icons + settings popup"; git push
```

## 验收清单

1. 画面上只剩播放/全屏/小窗/设置四个内嵌图标 + 进度条，没有按钮框；暂停时中央有大 ▶。
2. 点 ⚙ 弹窗里：清晰度切换（多线路时换源播同一集）、声道切换（多音轨时）、倍速、下一集、
   查看信息、换播放器、后台播放；只有一个清晰度/声道时点一下 Toast 提示。
3. 全屏沉浸式：状态栏导航栏都藏、视频铺满整个界面；退全屏恢复。
4. 小窗竖视频竖窗、横视频横窗；小窗里只有画面，没有按钮。
5. 其余照旧：tls-verify、attach surface、失败框、选集/线路/简介区、进度拖动。

## 已知限制

- 图标是 Unicode 符号，极少数系统字体缺字可能显示方框（不影响播放）。
- 声道切换依赖 MPV 的 track-list 属性；有的流只有一个音轨或读不到列表时会显示“仅一个声道”。
- 清晰度切换本质是换线路（from），只有多线路的片子才能切；单线路的片子没有可切的清晰度。
- 后台靠 Activity 活着，系统杀进程就停；Android 13+ 需通知权限才显示后台通知。
- 竖视频全屏是容器直接放大，mpv 按比例居中，左右留黑边是正常效果。
