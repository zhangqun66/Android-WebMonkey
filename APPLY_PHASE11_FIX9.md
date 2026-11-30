# Phase 11 fix9 — 全屏/小窗压扁 + 只要 arm64 + 音频封面 + 切源提速 + 选集“更多”

基底：fix8 暂存 + catch-up（fix3 bs4 / fix6 筛选 / fix7 搜索 tab/小窗 label）的 4 个文件。
改动文件（共 6 个 + 本文档，不含 catch-up 已推内容）：
`WebMonkey/build.gradle`、`SpiderMpvPlayerActivity.java`、`SpiderDetailActivity.java`、
`SpiderLine.java`、`SpiderSources.java`、`SpiderHomeActivity.java`。

## A：全屏/小窗视频被压扁（横向拉扁）

**根因（读代码钉死的）：** `applyVideoAspect()` 在全屏/小窗时把 videoBox 的宽高都设成
MATCH_PARENT，SurfaceView 跟着铺满整个窗口；MPV 的画面就按窗口比例拉伸——16:9 的视频
在 2400x1080（2.22:1）的横屏全屏里被横向拉扁，小窗窗口比例由系统定、不等于视频比例时
同样拉伸。normal 模式也有同款问题：窗口高被夹在 200dp~屏高 60% 之间，夹住的那一刻
窗口比例就不等于视频比例了。MPV 侧没设过 `keepaspect`/`video-aspect`，只靠默认；
`enterPip()` 的 Rational 比例本身是对的（视频真实宽高，钳在 [1/2.39, 2.39]），
所以光修 PiP 参数没用，病根在窗口/ surface 被拉满。

**改法（只改 `SpiderMpvPlayerActivity.java`）：**
- 新增 `layoutSurfaceToVideoAspect()`：videoBox 继续铺满窗口当黑底，SurfaceView 本身
  按视频真实宽高比取窗口里能放下的最大矩形、居中（`FrameLayout.LayoutParams` +
  `Gravity.CENTER`）；宁可留黑边，绝不拉伸。还没拿到视频尺寸时保持铺满。
- `applyVideoAspect()` 末尾 `videoBox.post(...)` 调它（布局完成后再量窗口尺寸）——
  全屏/小窗/转屏/换集都走 `applyVideoAspect()`，全覆盖；尺寸没变时不重复设参，
  不会触发循环布局。
- `initMpv()` 再显式加 `mpv.setOptionString("keepaspect", "yes")`，双保险。

**验收：** 任意 16:9 视频进全屏横屏，画面比例正常、左右留黑边不拉扁；竖视频全屏竖放
不拉扁；小窗画面比例正常；切集后比例跟着新视频变；normal 模式超宽/超竖视频也不变形。

## B：只要 arm64

**改法（只改 `WebMonkey/build.gradle`，pip 8 行一个字没动）：**
- `ndk { abiFilters "arm64-v8a", "armeabi-v7a" }` 改成只留 `"arm64-v8a"`，加注释。
- `packaging.jniLibs` 里 `armeabi-v7a` 的 `libc++_shared.so` pickFirst 行删掉
  （随 abiFilters 变死代码）；arm64 那行保留（libmpv 和 Chaquopy 都有这个库，
  仍需 pickFirst）。QuickJS 注释里那句“AAR 里有四种 ABI”是陈述 AAR 内容的事实，
  不是死代码，保留。

**验收：** Actions 绿后 APK 体积明显变小（原生库只打一份）；arm64 手机正常安装播放。
注意：老 32 位手机装不了这个 APK。

## C：纯音频播放时屏幕显示封面图

**查到的事实：** 详情页传给播放页的 Intent 里没有封面 extra；项目里已有现成图片加载
`PosterLoader`（HttpURLConnection + BitmapFactory，异步下载 + LRU 缓存，详情页和
列表都在用，不用引新依赖）；FILE_LOADED 回调里已有“无视频轨”的判断
（`video-params/w` 为空/`?`/`0` 时打 `video no video track`）。

**改法：**
- `SpiderDetailActivity.openPlayer()` 多传一个 extra：`poster = vod.vod_pic`
  （没有就传空串）。
- `SpiderMpvPlayerActivity`：onCreate 读 `poster` extra；videoBox 里 surface 上面加
  一个 `ImageView ivCover`（`FIT_CENTER` 按比例居中、不拉伸，默认 GONE）；
  每次 FILE_LOADED 时按 `videoW/videoH` 决定：有视频轨 `hideCover()`，
  无视频轨 `showCover()`（调 `PosterLoader.loadInto`，有缓存直接显，没图/下载失败
  它自己保持隐藏，不闪退、不弹错）；音频继续正常播。老播放页跳过来没有 poster
  extra，空着就行，保持黑屏。

**验收：** 播 tggmusic 这类纯音频，画面中央出现封面图（比例正常不拉伸）；切到有画面的
集，封面消失、视频正常出；没封面的音频保持黑屏、不弹错。

## D：切源卡顿（用户指定：最卡的是切源）

先说结论：主线程从来没被 spider 堵住（loadHome/loadCategory/homeContent 全在工作
线程，源弹窗的磁盘扫描也在工作线程）。卡的是**切源后新内容出来之前那段串行等待**，
点源 → 新分类+新列表出现，要依次做完下面几件重复劳动；期间旧列表还被立刻清掉，
只剩转圈，看着就更慢。

**卡点 1（证据）：`SpiderLine.applyLine()` 每次切源都重建 SiteApi。**
`loadHome` 每次都调它，不管线路变没变：重读重解析 bb.json（243 个站）→
`mergeDynamicSites` 全量扫盘 → `new SiteApi` → `setApi()`。新 SiteApi 自带全新的
spider 缓存和全新的 `JarLoader`（`JarLoader.load()` 的“同路径跳过”只对同一实例
有效，新实例每次都重新拷 jar、建 DexClassLoader、重新加载类），切一次源就把
jar 加载和 spider 初始化全重做一遍。`applyLine` 里旧注释说的“重建代价只是重新
解析配置，spider 是懒加载的，没问题”是错的——spider 是懒加载，但缓存跟着旧
SiteApi 一起丢了。
**改法（`SpiderLine.java`）：** 记静态缓存（线路 pref + 文件签名 mtime|长度；内置
线路签名为空串；url 线路不缓存，每次重下）。线路没变直接返回 true，沿用当前共用
SiteApi——配置解析、jar 加载、spider 实例全省掉，切回之前用过的源连 spider 都是
热的。换线路（pref 变了）或文件被改过（签名变了）就重新建；第一次调用（缓存为空）
和失败时（不记缓存）都和以前一样。

**卡点 2（证据）：`mergeDynamicSites()` 一次切源扫两遍盘。**
`applyLine` 里并一次，`loadHome` 里紧接着又并一次（77 个 py + 30 个 js 列目录 +
cj.json 全读全解析 86 个站），第二次的 `added=0` 证明纯属重复劳动。
**改法（`SpiderSources.java`）：** 缓存上次并进去的 Site 列表，缓存键 = py/js 目录
mtime + 各自文件个数 + cj.json mtime + 长度；没变直接复用（Site 没有 setter，
复用安全），变了（新文件放进来、文件删掉、cj.json 改了）就重新扫。**源弹窗的
`scanGroups` 不走这里，照旧每次现场重扫**——用户刚放进来的 .py 打开弹窗就能看见，
这条要求没动；loadHome 的合并只是兜底，mtime 校验足够。

**卡点 3（证据）：`loadCategory(reset=true)` 请求一发就 `videos.clear()`。**
点源后旧列表立刻变空白，只剩转圈，等 homeContent + categoryContent 两轮回来才有
新内容。`showLoading` 的转圈是盖在列表上的 overlay（布局里居中 ProgressBar），
列表本身不用清。
**改法（`SpiderHomeActivity.java`，只动 loadCategory）：** reset / clearListOnce
的清表挪到结果回来那一刻（结果处理里按 `clearOnResult` 清，空结果也清——筛选后
0 条时旧列表不能留着）；请求失败不清，旧列表留着、只弹错误框。`__home__` 推荐
tab（本地数据、瞬间返回）和搜索 tab 的清表逻辑不动。

**验收（就一条）：** 点一个源到新源分类+列表出来，体感明显变快；旧列表在切换时先
留着、新数据一到才换，不再是点完立刻白屏转圈。另验：Termux 刚放进 /lz/py/sy/ 的
.py，打开源弹窗能看见、选中能播（动态扫描没被缓存吃掉）；换线路文件后首页跟着变。

## E：播放页分集后面的“更多”入口看不到

**根因（读代码钉死的）：** fix8 的“全部”按钮是横向滚动行 `epsRow` 里的**最后一个子项**，
跟着内容一起滚——集一多就被滚出屏幕右边；`renderEpsGrid()` 还会自动滚到当前集
（一般在中间），按钮更到不了眼前；滚动条又关了（`setHorizontalScrollBarEnabled(false)`），
连个“后面还有”的提示都没有。按钮本身样式没问题（accent 边框+accent 字，看得见
的前提是它在屏幕里），纯粹是位置问题。

**改法（只改 `SpiderMpvPlayerActivity.java`）：**
- 选集行改成 `[横向滚动行（weight=1）+ 行尾固定“更多”按钮]`：按钮放滚动条外面，
  不管怎么滑都在行尾看得见；字是 accent 色描边按钮，不和背景糊。旧“全部”按钮
  从 `epsRow` 里删掉。
- 点“更多”开**带搜索的全集抽屉**（播放页本地实现，不动 `SpiderSheet`——那份抽屉
  详情页/老播放页也在用，改它会影响别处；样式照抄它：底部弹窗、圆角卡片、把手条、
  同款分集 chip、最高 70% 屏高）：顶部一个搜索框，输集名或集号即滤——集名含输入
  （不分大小写）或集号正好等于输入的才留，不匹配的隐藏；有匹配滚到第一个匹配，
  清空恢复全部并滚回当前集；不输时显示全部，打开自动滚到当前集。键盘默认不自动弹，
  点搜索框再输。搜索只重建分集 chip（没有 IO），搜索框在流式区外面，重建不丢输入焦点。

**验收：** 选集行尾一直能看到“更多”按钮（集多滑到哪都在）；点开抽屉，顶部有搜索框，
输“12”只剩含 12 的集并滚到第一个，清空回全部并回到当前集；点某集直接跳播。
