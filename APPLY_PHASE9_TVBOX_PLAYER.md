# Phase 9：MPV 播放页改成 TVBox 式上下结构

## 背景

Phase 8 是全屏视频 + 悬浮控制条（run #46 已绿），但用户要改成 TVBox 那种
布局：上半部分是视频窗口，下半部分是选集 / 线路 / 简介 / 地区 / 演员。
播放器引擎仍是 MPV，不换。

## 改了什么（只改 2 个文件）

### 1. `SpiderMpvPlayerActivity.java`（1418 行 → 1825 行）

- **上下结构**：根布局改成竖直 LinearLayout。上面是视频窗口 FrameLayout
  （SurfaceView + 悬浮控制条），默认高度按屏宽 16:9；FILE_LOADED 拿到
  video w/h 后按视频实际比例改高度（夹在 200dp 到屏高 60% 之间）。
  下面是 ScrollView + 竖直 LinearLayout，依次是：
  - **选集**：标题「选集 (N)」+ 流式按钮网格（按行排、超宽换行，和详情页
    同一套做法），点哪集跳哪集，当前集高亮（accent 底）；
  - **线路**：标题「线路」+ 横向一排线路 chips（只有多条线路才显示），
    点一下切线路：剧集列表换成该源的、从第 1 集重新解析播放、刷新高亮；
  - **简介**：标题「简介」+ 正文（vod_content，没有就整区隐藏）；
  - **信息行**：地区 / 年份 / 导演 / 演员（各一个 TextView，有值才显示，
    全空就整区隐藏）。
  - 各区之间细分隔线，标题 15sp 加粗，内容 13sp，颜色走 SpiderTheme
    （和详情页一致）。
- **控制条改图标按钮**（不再有中文词，不会遮画面）：播放 ▶、暂停 ❚❚、
  下一集 ⏭、选集 ▦（点一下滚到下面选集区并刷新当前集高亮）、倍速显示
  当前值如 1.0x（数值保留）、全屏 ⛶、小窗 ❐、后台 ☾、换播放器 ⇄、
  视频信息 ⓘ（fix1 新增，放在换播放器旁边）；
  顶部返回也改成只有 ←。符号都是普通 Unicode 字符串常量，不是 emoji。
  点画面显/隐、4 秒自动隐藏的逻辑原样保留。
- **全屏智能判断**：点全屏读 FILE_LOADED 存的 videoW/videoH——宽视频
  （w>h）旋转横屏 + 藏状态栏 + 藏详情区，视频铺满全屏；竖屏视频
  （h>=w）不旋转，保持竖屏，同样藏状态栏和详情区，视频容器改
  MATCH_PARENT 直接放大铺满；再点一次恢复（回竖屏、显示详情区和
  状态栏）。打日志 `native mpvplayer fullscreen mode=landscape|portrait-fill
  w=.. h=..`。还没拿到尺寸时默认按宽视频处理。
  返回键在全屏时先退全屏，再按一次才退出。
- **视频信息按钮（fix1 新增）**：控制条第 2 行末尾加 ⓘ 按钮，点一下弹
  framework AlertDialog「视频信息」，现场从 MPV 属性读：分辨率
  （video-params/w × h）、视频编码（video-codec）、视频格式
  （video-format）、帧率（container-fps，读不到试 estimated-vf-fps）、
  硬解（hwdec-current）、音频编码（audio-codec）、声道
  （audio-params/channel-count）、采样率（audio-params/samplerate）、
  视频码率 / 音频码率（bps 换算成 kbps）、时长（duration，fmtTime 格式，
  直播显示“直播”）、链接（currentPlayUrl，前 300 字符）。读不到显示 ?，
  不崩；框只有一个 [知道了] 按钮，弹开不暂停播放；信息按钮属于控制条，
  小窗时跟着控制条一起隐藏。
- **小窗只留画面**：`onPictureInPictureModeChanged(true)` 时隐藏全部控制条
  （顶部条、底部区）、隐藏下面详情 ScrollView，视频容器 MATCH_PARENT
  只剩画面；退出小窗时全部恢复。onPause 里的 PiP 保护原样保留。
- **嗅探 WebView 改挂视频窗口**：SpiderSniffer 要求父布局是 FrameLayout，
  根布局改成 LinearLayout 后，嗅探改挂 videoBox（还是 FrameLayout）。
- 保留不动：resolve 流程（playerContent + header）、tls-verify、attach
  surface、嗅探重试、失败选择框、FILE_LOADED 诊断、倍速 / 进度轮询 /
  后台 bgMode + 通知、选集切集逻辑（playEpisode）、状态栏设置。

### 2. `SpiderDetailActivity.java`（只加 Intent extra，不改别的逻辑）

`openPlayer` 在原有 extra 基础上再加：`sources`（整条线路列表，
`ArrayList<SpiderHelper.Source>`，Source 本来就是 Serializable）、
`srcIdx`（当前线路下标）、`vodContent`、`vodArea`、`vodActor`、
`vodYear`、`vodDirector`、`vodPlayFrom`。

## 没动的东西

manifest、build.gradle、workflow 一个字没动。老播放页进 MPV 的直传路径
（只有 playUrl，没有详情数据）也能跑：下面各区全部隐藏，只剩视频窗口。

## 安装（Termux 里跑）

```
cd ~/webmonkey; unzip -o ~/webmonkey-phase9-tvbox-player.zip; git add -A; git commit -m "phase9: tvbox-style player page"; git push
```

等 Actions 变绿后下载 Artifacts 里的 apk，覆盖安装（别卸载，权限会丢）。

## 验收清单

1. 进播放页是上视频、下详情的布局（视频默认 16:9，开播后按实际比例变高）。
2. 下面选集网格能点，点哪集播哪集，当前集高亮；▦ 按钮滚到选集区。
3. 多线路时下面线路能切，切完从第 1 集开始播，选集跟着换；单线路时不显示线路区。
4. 简介 / 地区 / 年份 / 导演 / 演员都显示；没数据的区直接不出现。
5. 控制条全是图标，没有中文按钮字；点画面显/隐，4 秒自动隐藏。
6. 宽视频点 ⛶ 旋转横屏铺满；竖屏视频点 ⛶ 不旋转、直接放大铺满；再点恢复；
   返回键先退全屏。
7. 小窗里只有画面，没有任何按钮和详情区；出小窗恢复。
8. 后台（☾）切出去回来继续播；换播放器（⇄）选择框照旧。
9. 点 ⓘ 弹出视频信息（分辨率/编码/声道/码率/链接），点 [知道了] 关框，
   播放不暂停。
10. 其余照旧：tls-verify、attach surface、失败框、嗅探重试。

## 已知限制

- 后台播放靠 Activity 实例活着，系统杀进程就停（MPV 方案本身的限制）；
  Android 13+ 需通知权限才显示后台通知。
- 直播流进度定位不生效（SeekBar 置灰），倍速照常可调。
- 图标是 Unicode 符号（不是 emoji），极少数系统字体缺字时可能显示成方框；
  出现的话换个符号即可，不影响播放。
- 竖视频全屏是容器 MATCH_PARENT 直接放大，mpv 按视频比例在画面里居中，
  左右会留黑边（这是竖视频在竖屏上放大的正常效果，不是 bug）。
