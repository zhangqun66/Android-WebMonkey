# Phase 8：MPV 播放页改成 TVBox 式控制界面

## 背景

fix11 日志证明播放已通（五条全有画面，hwdec=mediacodec，VP9 硬解也通）。
用户新需求：播放界面要像 TVBox 那样功能俱全——各种按钮、类似的界面布置，
小窗、后台、全屏都要有。播放器引擎仍是 MPV，不换。

## 改了什么（只改 1 个文件）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`
（928 行 → 1418 行）。manifest 没动——MPV 那一项本来就有完整的
configChanges（orientation|screenSize 等），旋转不重建。布局全部代码建，
不加 layout xml，不加新依赖。

### 1. 顶部悬浮条（半透明黑底，贴顶部）

- 左「← 返回」按钮，点一下 finish。
- 中间标题 TextView：有集名用集名（epName），没有用片名（title），超出截断；
  切集时同步更新。

### 2. 底部悬浮区（半透明黑底，盖在画面底部）

- 进度行：当前时间 + SeekBar（0–1000）+ 总时间。Handler 每 500ms 轮询
  `getPropertyDouble("time-pos") / getPropertyDouble("duration")` 更新；
  直播流没有总时长时 SeekBar 置灰不可拖、总时间显示“直播”；
  拖动松手时 `command seek <秒数> absolute` 定位；时间格式 mm:ss，
  超 1 小时用 hh:mm:ss。
- 按钮行 1：播放/暂停、倍速、选集、下一集。
- 按钮行 2：全屏、小窗、后台、换播放器。
- 每行 4 个等宽按钮，高 40dp，字 13sp，不挤在一起。

### 3. 点画面显/隐（TVBox 做法）

- 点画面切换全部控制条显/隐（顶部条 + 底部区一起）；无操作 4 秒后自动隐藏；
  点任何按钮都会重新计时。播放/暂停改由按钮控制（按钮文字在
  “▶ 播放 / ❚❚ 暂停”之间切换，以 paused 字段为准）；小窗里点画面不切换。

### 4. 倍速

循环 [0.5, 0.75, 1.0, 1.25, 1.5, 2.0]，`setPropertyDouble("speed", 值)`，
按钮文字显示当前值（如 "1.0x"），Toast 一下，打日志
`native mpvplayer speed=X`。初始 1.0x。

### 5. 选集

调现成的 `SpiderSheet.showEpisodesSheet`（照搬老播放页的调法，传 eps +
epIndex，主题用 `SpiderTheme.load(this)`）；点某一集走新抽出的
`playEpisode(idx)`（和 playNext 同一条路：换集 → 重新取播放地址 → 播；
越界提示、点当前集不重播、没有地址提示，和原来一致）。

### 6. 全屏

横竖屏切换（`setRequestedOrientation` 横屏/竖屏来回切，照搬老播放页）；
`onConfigurationChanged` 里同步状态栏旗子和按钮文字（横屏隐藏状态栏、
按钮变“退出全屏”；竖屏恢复）；打日志
`native mpvplayer fullscreen orient=X`。画面是 MATCH_PARENT 的
SurfaceView，旋转后自动铺满，不用重算尺寸。

### 7. 后台

- 点「后台」：设 bgMode=true，发一个“点此回到播放”的常驻通知，
  再 `moveTaskToBack(true)` 把应用切到后台；Toast
  “已切后台播放，从最近任务回来继续看”。
- onPause 里 bgMode 为真时不暂停（和现有的 PiP 保护并列）；onResume 时
  清掉 bgMode、撤掉通知、继续播。
- 注意：老播放页是把地址交给 SpiderPlaybackService 的 MediaPlayer 重播，
  MPV 的流交不过去——这里不走 Service，本页 MPV 实例留在 Activity 里
  继续播；通知栏只做“点此回到播放”（照搬 Service 的渠道写法，
  Activity 直接发，不用 Service 的播放/暂停动作）。

### 保留不动

小窗按钮、换播放器、下一集、失败选择框、-13 嗅探重试、tls-verify、
FILE_LOADED 诊断（video w/h 行）、状态栏设置、PiP 保护、attach surface。
另外修了一个线程问题：FILE_LOADED 回调不在主线程，开播时同步按钮文字
和显示控制条改成 runOnUiThread 里做（原来直接改 View 会崩）。

## 限制

- 本机无法编译 Android 工程，照例由 Actions 验编。
- 进度轮询的 Handler 在 onDestroy 里 removeCallbacks，不泄漏；所有 MPV
  调用都包 try/catch，seek/speed/后台失败只 Toast，不崩。
- 后台播放靠 Activity 实例活着：如果系统在后台杀掉应用进程，播放就停了
  （老播放页的 Service 方案能顶住系统回收，MPV 这条路做不到，这是
  MPV 方案本身的限制，不是 bug）。
- Android 13+ 需要通知权限才能显示后台通知：没授权时通知不出现，但后台
  播放本身不受影响（Toast 已提示，从最近任务回来一样能继续看）。
- 倍速、进度定位对直播流（无总时长）不生效：SeekBar 置灰，倍速照常可调。
- 全屏切横屏后，顶部条和底部区仍按竖屏时的布局显示（横屏下按钮更宽）；
  画面铺满不变。

## push 命令（Termux 里执行）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase8-player-ui.zip; git add -A; git commit -m "phase8: tvbox-style mpv player controls"; git push
```

覆盖安装，别先卸载（卸载会清掉所有文件访问权限）。

## 验收清单

1. **点画面显/隐**：点一下画面，顶部条 + 底部区一起出来；再点一下藏起来；
   4 秒不动自动隐藏；点按钮后重新计时。
2. **进度条**：播着的时候时间在走、SeekBar 在走；拖动松手定位到对应位置；
   直播流（无总时长）SeekBar 置灰、总时间显示“直播”。
3. **播放/暂停按钮**：文字在“▶ 播放 / ❚❚ 暂停”之间切换，点画面不再直接暂停。
4. **倍速**：每点一次变一档（0.5x → 0.75x → 1.0x → 1.25x → 1.5x → 2.0x →
   回 0.5x），按钮文字和 Toast 跟着变。
5. **选集**：点「选集」出抽屉（当前集高亮），点某一集切过去播；点当前集不重播。
6. **下一集**：点一下切下一集；最后一集提示“已经是最后一集”。
7. **全屏**：点一下切横屏、状态栏藏掉、按钮变“退出全屏”；再点回竖屏。
8. **小窗**：点一下进小窗继续播，回来继续看（照旧）。
9. **后台**：点「后台」，应用切到后台但声音继续；通知栏点通知回到播放页
   继续看；从最近任务回来也一样。
10. **换播放器**：三个按钮照旧；失败框、-13 重试、tls-verify、attach surface
    照旧（日志里 `native mpvplayer attach surface before loadfile` 还在）。
