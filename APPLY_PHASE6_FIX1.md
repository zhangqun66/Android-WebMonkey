# Phase 6 fix1：抽屉 + 播放器 overlay + 小窗/后台不断播 + 滑动加载 + 全屏

只修 bug，不换播放器、不加依赖、不碰 media3。基线是 Phase 6（仓库 commit cdc0705）。

## 改了什么（逐条对应用户反馈）

### 1. 抽屉太窄——`SpiderSheet.java`
根因：`makeBottomDialog` 里在 `show()` 之前设的 window 尺寸（MATCH_PARENT）在部分机型上不生效，抽屉缩成窄长条。
改法：三个抽屉（全部分类 / 主题设置 / 选集）共用一个收尾 `finishSheet()`：
- 先量内容高度，封顶到屏幕高的 70%，超了就让里面的 ScrollView 滑，抽屉是个方正的盒子而不是通天长条；
- `show()` 之后再补设一次 window 属性：宽 = 屏幕宽像素、高 = WRAP_CONTENT、贴底、背景透明。

### 2. 控制条叠到画面上——`activity_spider_player.xml` + `SpiderPlayerActivity.java`
之前是上下结构（上面画面、下面控制条），画面被压小。现在改成 FrameLayout：
画面区铺满全屏，控制条（标题/来源/进度条/倍速/后台/小窗/全屏/下一集/外部播放器/返回）做成半透明 overlay 贴在画面底部（背景是主题 topBg 加透明度）。
点画面一下切换控制条显/隐（默认显示）。加载圈和报错框继续居中叠在画面上。

### 3. 小窗停播——`SpiderPlayerActivity.java`
根因：`onPause()` 里无条件 `player.pause()`，而进小窗也会触发 `onPause`。
改法：`onPause()` 里先判断 API 26+ 且 `isInPictureInPictureMode()` 为真就直接 return（不暂停、不记 wasPlaying）；按 Home 等非小窗情况才暂停并记 wasPlaying。
另外 `onPictureInPictureModeChanged(true)` 里加了兜底：进小窗后如果没在播就调 `player.start()` 接着播。

### 4. 后台停播——`SpiderPlayerActivity.java` + `SpiderPlaybackService.java`
根因：以前点“后台播放”就立刻释放本地播放器、再等 bind 回调让 Service 建新播放器，中间有断档；Service 那边 prepare 失败还静默无声。
改法：
- Service 的 `play()` 里 `startForeground()` 提最前面（通知先显示“正在准备…”，再建播放器），不再等 `prepareAsync` 之后；
- 无缝交接：Activity 点“后台播放”后先不释放本地播放器（本地继续播），等 Service 开始准备后用 Handler 每 300ms 查一次 `bgService.isPrepared()`，看到准备好才释放本地播放器并切 UI 到“后台播放中”；Service 回调了 `onError`（新增 `hasFailed()`）或 10 秒还没好，就放弃交接、本地继续播、Toast 提示失败；
- 通知文字跟着状态走：正在准备… / 正在播放 / 已暂停 / 播放失败；
- 交接全程加了 SpiderLog 埋点（`startBackground` / `bg bound` / `bg handover done` / `bg handover failed` / `bg handover timeout` / `bgplayer startForeground` / `bgplayer prepared` / `bgplayer error`），都写进 `Download/spider-debug.txt`。

### 5. 滑动加载更多——`activity_spider_home.xml` + `SpiderHomeActivity.java`
“加载更多”按钮去掉了点按翻页，改成滑到底自动加载下一页：GridView 加了 `OnScrollListener`，滑到最后一行就调现有的 `loadMore()`（防重入的 loading 标志和分类切换的 seq 保护都沿用原来的）。
底部只剩状态文字：`上滑加载更多` / `正在加载…` / `— 已加载全部 —`。5 种排版共用同一个 GridView，一处监听全覆盖。搜索模式下不自动加载。

### 6. 全屏——`SpiderPlayerActivity.java`（manifest 不用改，播放页本来就有 configChanges）
- 控制条改成 overlay 后（第 2 条），横屏时画面占满整个屏幕，不再被下面的控制条压成细条；
- 新增 `onConfigurationChanged`：旋转不重建，重算 Surface 尺寸（调两次，第二次在 `videoBox.post` 里兜底）；
- 横屏隐藏状态栏（FLAG_FULLSCREEN），竖屏恢复；全屏按钮文字跟着横竖屏同步；
- 如果你说的全屏问题不在这几项里，把具体现象（比如画面变形、黑边、转不过去）再描述一下。

## 安装步骤（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix1.zip
git add -A
git commit -m "phase6 fix1: sheet + player overlay + pip/bg keep playing + infinite scroll + fullscreen"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载）。

## 验收步骤

1. 首页点「☰ 全部分类」和右上角 🎨：抽屉是不是方正的盒子（满宽、高度不超过大半屏、内容多能上下滑），不再是窄长条。
2. 进一个节目点播放：控制条是不是叠在画面底部、半透明；点画面一下控制条消失，再点一下回来。
3. 播着点「小窗」：小窗里声音和画面继不继续；点回全屏恢复。
4. 播着点「后台播放」：按 Home 回桌面，声音继不继续；通知栏能不能暂停/停止；回页面点「停止后台播放」能不能从断点续播。
5. 首页往下滑动到底：自动加载下一页，底部状态文字变化，不用再点按钮。
6. 播放页点「全屏」：横屏画面占满全屏；再点回来；旋转手机不重播。

## 已知限制

- 后台交接时本地和 Service 的播放器最多有约 0.3 秒同时出声（轮询间隔），听感上是一下重叠，很快就只剩 Service 在播。
- 后台交接如果还是停，把 `Download/spider-debug.txt` 里带 `bgplayer` / `startBackground` / `bg handover` 的行贴回来定位。
- 全屏如果仍有上面没覆盖的现象，请描述一下具体是什么。
- 本机无 Android SDK、无真机编译，只有静态自查（见下）；最终以 Actions 编译 + 真机为准。

## 自查结果（本机）

- javalang parse 全部 Java 文件通过
- grep：无 androidx、无 lambda `->`、无新增依赖
- 用到 app R 的文件都有 `import com.github.warren_bank.webmonkey.R;`
- manifest 里播放页 configChanges 已齐（orientation|screenSize 等）
- `unzip -t` 干净
