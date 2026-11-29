# Phase 6：主题 + 安全区 + 详情优化 + 播放器功能按钮

在 Phase 5 原生蜘蛛 UI 的基础上，把用户给的两个网页（index_1_rtur.html / media_2_lhsv.html）
的设计语言移植到原生界面上，并修安全区、优化详情页、给播放器加功能按钮。
WebView 版 SpiderActivity / index.html 不动，留作备用。

## 这一包是什么

| 文件 | 作用 |
|---|---|
| `SpiderTheme.java`（新增） | 11 款主题表原样移植成 Java 常量（bg/card/topBg/border/text/textSub/accent/accentText/pillBg/baseColor + 三个光斑颜色与位置；rgba 按 alpha×255 取整）；默认 oled（accent #00E676）。主题 key + 排版模式存 SharedPreferences `"spider_ui"`；还提供代码动态着色的圆角背景帮手（chip/按钮/卡片） |
| `GlowBackgroundView.java`（新增） | 自定义 View，onDraw 用 RadialGradient 在背景上画 2~3 个柔和光斑（颜色取当前主题光斑色，alpha 很低），静态不做动画；没有光斑的主题（oled / purewhite）只画底色 |
| `SpiderSheet.java`（新增） | 底抽屉（framework Dialog，window 贴底 Gravity.BOTTOM、宽 match_parent）：首页设置抽屉（📐 排版模式 5 种 + ✨ 全光谱流光主题 11 款，每款一个色点 + 名字，当前款高亮）、全部分类抽屉（标题“☰ 全部分类 (N)”）、选集抽屉（全部剧集，集数多时靠抽屉内 ScrollView 滑） |
| `SpiderPlaybackService.java`（新增） | 后台播放前台 Service：startForeground + 常驻通知（播放/暂停/停止三个动作，Android 8+ 走通知渠道）；Service 持有 MediaPlayer，Activity 通过 bindService 绑定并把 Surface 交给它；Activity 退出/按 Home 后 Service 继续播声音；用户从通知点停止或回 Activity 点停止才释放。同一时间只存在一个 MediaPlayer（交接时 Activity 先释放自己的） |
| `SpiderHomeActivity.java` | 首页按 HTML 重做：顶栏品牌 ▶ 影视 + 圆角搜索框 + 搜索按钮 + 主题按钮 🎨（点开底抽屉）；分类栏单行横滑 chips（保持）+ 右侧“☰ 全部分类”按钮（点开底抽屉列出全部，点即切换并关闭）；5 种排版：3列海报 / 2列画报 / 巨幕大图（GridView 列数 3/2/1 + 海报 item，海报高度 150/200/300dp）/ 图文快选（1 列行式 item，56dp 缩略图 + 标题 + 副标题）/ 极速文字流（1 列纯文字 item，只有标题行）。主题/排版动态着色全部在代码里做（根背景、header、chip 选中/未选中、按钮主色、文字主/次色、卡片背景都跟随主题）；切主题保存后重建 Activity 生效，切排版即时生效 |
| `SpiderDetailActivity.java` | 详情页照 HTML 剧场优化：顶部导航条（← 返回 + 标题 + ✕ 关闭）；海报 + 标题 + meta 信息行（备注/类型/演员，颜色用主题 accent）；线路区：多源时显示线路 chips（⚡ 源名），当前线路加一个 tag 显示“⚡ 当前线路名”，单源时只显示 tag 不显示列表；选集区标题“选集 (N)”+ 右侧“更多 >”（点开底抽屉列出全部剧集）；简介区标题“简介”+ 可展开/收起的正文。进播放器时把整条源的剧集列表 + 当前集下标一起传过去（下一集功能需要）。数据解析与 SpiderLog 埋点和第 5 期一样 |
| `SpiderPlayerActivity.java` | 播放页控制条加一排功能按钮：倍速（0.5/0.75/1/1.25/1.5/2 循环，`setPlaybackParams`，API 23+ 才调，低版本点按提示不支持）、后台播放（交给 SpiderPlaybackService，见上；回前台点“停止后台播放”可从断点续播）、小窗 PiP（API 26+ 才调，manifest 已加 `supportsPictureInPicture`，进小窗隐藏控制条，出小窗恢复）、全屏切换（横竖屏切换）、下一集（同源下一集，没有就提示“已经是最后一集了”）、外部播放器（已有，保持）。parse=1 时不给播，只显示提示 + 外部播放器按钮（已有行为，保持；此时倍速/后台/小窗按钮禁用） |
| `res/layout/activity_spider_home.xml` / `activity_spider_detail.xml` / `activity_spider_player.xml` | 三个页面根布局加 `fitsSystemWindows="true"` + 流光背景 View；首页加主题按钮和“☰ 全部分类”按钮；详情页加导航条、线路 tag、选集标题行；播放页加功能按钮行和“停止后台播放”按钮 |
| `res/layout/item_spider_row.xml` / `item_spider_text.xml`（新增） | 图文快选行式 item / 极速文字流纯文字 item；`item_spider_video.xml` 的海报容器加了 `poster_box` id（供巨幕模式改高度） |
| `AndroidManifest.xml` | 只加了两处：播放 Activity 加 `android:supportsPictureInPicture="true"`；注册 `SpiderPlaybackService`（`foregroundServiceType="mediaPlayback"`，`exported=false`）。另补了前台服务必需的两个权限（`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`），其他注册不动 |

没动的文件：`SiteApi.java`、`SpiderRuntime.java`、`SpiderLog.java`、`SpiderBridge.java`、
Gradle 文件、`spider-config.json`；`SpiderHelper.java` / `PosterLoader.java` 原样复用；
所有蜘蛛数据调用继续走后台线程 + `runOnUiThread`，关键步骤继续
`SpiderLog.log("native ...")` 埋点。只用 framework 控件，NO AndroidX、NO RecyclerView、
NO Glide、NO ExoPlayer、NO 新 Gradle 依赖；Java 8，不用 lambda；minSdk 24，
PiP / 倍速 / 状态栏着色等都有版本保护。

## 本地已验证（本机没有 Android SDK，不能全编译）

- 全部 Java 文件 javalang 语法通过（见自查结果）；
- 全部 XML 文件格式通过；
- grep 全仓确认没有 androidx / support / recyclerview / glide / exo / lambda `->`；
- 三个 Activity + Service + 其他用到 R 的文件都有 `import com.github.warren_bank.webmonkey.R;`；
- manifest 里 PiP + Service 注册齐了；
- zip `unzip -t` 干净。
- 没法验证的：真机编译、MediaPlayer 在这台手机上的 HLS 表现（见“已知限制”）。

## 安装步骤（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-theme.zip
git add -A
git commit -m "phase6: theme + safe area + detail + player controls"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载），打开菜单 → 「影视」。
**注意：**因为新增了前台服务权限和 PiP，覆盖安装后如果通知栏没有出现后台播放通知，
去系统设置 → 应用 → WebMonkey → 通知，确认通知是开着的。

## 验收步骤

1. **安全区**：首页、详情、播放三个页面，顶部内容不压进状态栏，底部“加载更多”、
   详情选集末尾、播放控制条不被底部导航栏遮住；旋转到横屏再回来也不遮。
2. **主题抽屉**：点首页右上角 🎨，底抽屉出现“📐 排版模式”和“✨ 全光谱流光主题”两段；
   逐个点 11 款主题，页面立刻变色（背景、header、chip、按钮、文字都跟着变）；
   退出重进后仍是上次选的主题。纯白主题下文字是深色的，能看清。
3. **排版 5 种**：抽屉里逐个点“3列海报 / 2列画报 / 巨幕大图 / 图文快选 / 极速文字流”，
   列表分别变成 3 列、2 列、1 列大图、带 56dp 缩略图的行、只有标题的文字流；点一张都能进详情。
4. **分类抽屉**：点“☰ 全部分类”，标题是“☰ 全部分类 (69)”（央视站 69 个），点其中一个分类，
   列表切换成该分类且抽屉关闭。
5. **详情**：顶部有 ← 返回 + 标题 + ✕ 关闭（两个都能回列表）；meta 行是主题 accent 色；
   多源节目有“⚡ 源名”chips + “⚡ 当前线路名”tag，点 chips 切源、tag 跟着变；
   单源节目只有 tag 没有 chips 列表；“选集 (N)”右边的“更多 >”点开抽屉列出全部剧集，
   点一集进播放；简介能展开/收起。
6. **播放器按钮**：倍速点一下变 0.75x，再点 1.25x……一圈回到 1x，画面速度跟着变；
   点“下一集”跳到同源下一集，最后一集点按提示“已经是最后一集了”；
   点“全屏”横过来，再点竖回来；点“小窗”（Android 8+）变成桌面小窗浮着播，
   点小窗回来看控制条恢复；parse=1 的节目只显示提示 + 外部播放器，不硬播。
7. **后台播放**：正在播时点“后台播放”，出现“停止后台播放”按钮；按 Home 回桌面，
   声音继续，通知栏出现“影视后台播放”通知，点通知的暂停/播放能切状态，点停止后声音停；
   回播放页点“停止后台播放”，本地播放器从断点续播。
8. 搜索、筛选、加载更多、报错重试和第 5 期一样能用；出问题看 Download/spider-debug.txt，
   行首带 `native` 的就是原生界面的记录（后台播放的记 `native bgplayer`）。

## 已知限制

- **PiP 需 Android 8+，倍速需 Android 6+**：低版本点按只会提示不支持，不会崩。
- **后台播放依赖前台 Service 通知**：系统如果关了这个应用的通知，后台播放的通知就看不到，
  但声音照常继续；要停播就回播放页点“停止后台播放”。
- **流光背景是静态光斑不是动画**：网页版光斑会动，原生为了省电只画静态光斑。
- **MediaPlayer 的 HLS 表现看机型**：有的机型播 m3u8 会卡、会黑屏一会儿才出画面，
  这是系统播放器的老毛病，不是 spider 的问题；播不了时点“外部播放器打开”就行。
- **后台播放交接时会重新建播放器**：从当前进度续播，中间有约 1 秒的重新缓冲，
  不是无缝接管；切回前台同理。
- **换主题会重建首页**：切主题后页面会重新加载一次（列表回到第一页），切排版不会。
