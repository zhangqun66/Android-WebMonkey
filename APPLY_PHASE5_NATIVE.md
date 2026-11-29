# Phase 5：原生 Spider 界面（XML 布局 + MediaPlayer）

## 为什么换原生

网页版有三个绕不过去的问题，日志里都证实了：

1. **慢**：点详情、点播放都要等 WebView 的 `hashchange` 事件，实测详情等 4 秒、播放等 17 秒才动——spider 本身不到 1 秒就回了，慢的是页面跳转。原生用 Intent 直接跳，没有这个等待。
2. **站内播不了**：`<video>` 发不出 playerContent 里带的自定义请求头（User-Agent / Referer），央视 HLS 拿不到数据。原生用 `MediaPlayer.setDataSource(Context, Uri, headers)` 把头原样带上。
3. **分类堆积**：69 个分类在网页里换行堆成一片。原生分类是单行横滑条，只占一行，左右拉动。

## 这一包是什么

真 Android XML 布局 + 三个 Activity，不用 WebView，不用 AndroidX，不加任何 Gradle 依赖：

| 文件 | 作用 |
|---|---|
| `res/layout/activity_spider_home.xml` | 首页：顶栏（logo+搜索）、站点横滑条、分类横滑条（单行）、筛选组、海报墙（GridView 3 列）、加载更多 |
| `SpiderHomeActivity.java` | 首页逻辑：homeContent → 分类；categoryContent → 海报墙 + 分页；筛选；searchContent → 搜索；点视频进详情 |
| `res/layout/activity_spider_detail.xml` + `SpiderDetailActivity.java` | 详情：海报+信息、可展开简介、播放源横滑条、选集按钮（自动换行，超宽独占一行） |
| `res/layout/activity_spider_player.xml` + `SpiderPlayerActivity.java` | 播放：SurfaceView + MediaPlayer（带 header）、播放/暂停、进度条、时间、外部播放器；parse=1 只显示提示 + 外部播放器 |
| `SpiderHelper.java` | 共享小帮手：取 SiteApi（和桥同一套逻辑）、解析 spider JSON、Vod/Source/Episode bean（和网页版切分规则一模一样：`$$$` 分源、`#` 分集、第一个 `$` 分集名和地址） |
| `PosterLoader.java` | 最小版异步海报加载：4 线程池 + 内存 LRU 缓存 + 降采样，不堵主界面 |
| `AndroidManifest.xml` | 注册三个新 Activity；WebView 版 SpiderActivity 留着备用，不删 |
| `BrowserActivity_Base.java` | 菜单「影视」改成进原生首页 |
| `res/drawable/bg_spider_*.xml` | 深色样式：和网页版同一套颜色（底 #0d1017、红 #e5484d） |

WebView 版的 `SpiderActivity.java` 和 `assets/spider-ui/index.html` 都还在，只是不再从菜单进了，留着当备用。

## 本地已验证（本机没有 Android SDK，不能全编译）

- 6 个 Java 文件 javalang 语法通过；
- 13 个 XML 文件（3 个页面布局 + 1 个海报格 + 8 个 drawable + Manifest）XML 格式通过；
- 数据处理和网页版逐项对过：分类/筛选/分页/搜索、详情字段、切源规则、parse 标志、header 透传。
- 没法验证的：真机编译、MediaPlayer 在这台手机上的 HLS 表现（见“已知限制”）。

## 安装步骤（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase5-native.zip
git add -A
git commit -m "phase5: native spider UI with MediaPlayer"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载），打开菜单 → 「影视」。

## 验收步骤

1. 首页：顶栏 + 央视站点，69 个分类在**一行里左右拉动**（不再堆积），第一个分类（今日说法）30 张海报 1-3 秒出来。
2. 点一个分类：海报墙换内容；点「加载更多」：往下追加；有筛选的站会出筛选行。
3. 点一张海报进详情：海报、标题、年份/地区/导演/演员、简介（能展开）、播放源、选集按钮都在；点一集进播放页。
4. 播放页：央视直链应该**站内直接播出来**（以前播不了）；播的时候能暂停、拖进度条；播不了时页面会显示原因 + 大大的「外部播放器打开」。
5. 搜索框输个词搜一下，出结果；点「返回」回到分类。
6. 出问题看 Download/spider-debug.txt，行首带 `native` 的就是原生界面的记录。

## 已知限制

- **MediaPlayer 的 HLS 各家手机表现不一样**：有的机型播 m3u8 会卡、会黑屏一会儿才出画面，这是系统播放器的老毛病，不是 spider 的问题；播不了时点「外部播放器打开」就行。
- **header 只保证发在首个请求上**：个别机型后续的 m3u8 分片请求可能不带头，如果某条直链站内播不了但外部播放器能播，就是这个原因。
- **海报是固定高度 150dp**：3:4 左右的海报看着正，特别宽/特别窄的海报会被裁切（centerCrop），不影响点开看。
- **直播流没有总时长**：进度条会显示“直播”，不能拖动，这是正常的。
- **parse=1 的源站内不播**：那是解析地址不是直链，只能外部播放器打开，和网页版一样。
- 旋转屏幕不会重建页面（manifest 配了 configChanges），Surface 重建后会接着播。
