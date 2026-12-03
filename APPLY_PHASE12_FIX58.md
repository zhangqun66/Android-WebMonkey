# fix58：分集头部预取（多线程）——点开一集立刻起播

## 改了什么

用户要的：影视里凡是分集的，预先下载一部分内容，起播变快；多线程。fix38 只预取了下一集的**播放地址**（不下载媒体字节），这次把媒体内容的前一部分也预先下载下来。

### 两个新文件（都在 `spider/` 包）

**`SpiderEpisodePrefetch.java`（新，599 行）——预取管理器**
- 线程池：3 路并行（`POOL_SIZE = 3`），后台下载分集头部。
- 头部大小：`HEAD_BYTES = 2MB`（写死常量，以后想调改这一个数）。
- 窗口（按用户定的范围）：播放时只预取当前集往后 **3 集**（下一集、下下集、再往后一集，`WINDOW_AHEAD = 3`），窗口跟着当前集滑动；详情页刚打开还没播时，只预取第 1、2 集（`DETAIL_COUNT = 2`）。**不缓存全部集。**
- 滑动清理：窗口滑走后，离当前集远了的旧头部文件自动删掉（只清本剧的，不动别的剧）；当前集的头部留着（正在播，中继可能还在读它）。
- 缓存：`getCacheDir()/episode-prefetch/`，文件名 = md5(源 key + 换行 + 剧集 url)，另有 `.meta` 侧栏（第一行整文件总字节数，第二行媒体地址 md5——切音质换了地址就对不上，自动不用旧头部）。总上限 `CACHE_MAX_BYTES = 100MB`，超了按最后修改时间删最旧的。
- 只下 parse==0 的直链；m3u8 播放列表不预取（列表本身是小文本，头部的概念不适用）；parse==1 要嗅探的跳过。
- 下载用 `Range: bytes=0-2097151` 只拿开头 2MB，Content-Type 是 text/html / mpegurl 的拒绝，失败只记日志不弹错；切集/退出播放用 `cancelAll()` 停掉在跑的下载（不断已缓存好的文件）。
- 移动数据：没有做 WiFi 判断（App 里本来就没有网络状态判断的代码）。先用写死的上限控制：每集只下 2MB、窗口只 3 集、总缓存 100MB；想省流量就把 `ENABLED` 改 false（整个功能关掉）或把 `HEAD_BYTES` 改小。

**`SpiderPrefetchServer.java`（新，552 行）——本地中继服务**
- App 内极简 HTTP 服务，只绑 `127.0.0.1`，端口在 17900–17920 里找空的（和 9978 代理服务各用各的端口，不冲突；参考落雪.py 那个本地字幕小服务的思路）。
- 播放器播 `http://127.0.0.1:端口/ep/<key>`，服务先吐本地头部、再去源地址边下边吐，中间不断、不卡在头部末尾。头部没缓存好就不登记，播放器直接走源地址（退路）。
- Range 支持（播放器 seek / mp4 找 moov 都靠它）：没带 Range 从 0 吐到尾（200）；`bytes=N-` 从 N 吐到尾（206）；**`bytes=N-M`（闭区间）只吐 [N, M]**，不多吐；整个区间在头部里时不连源地址；超文件尾的止按 RFC 夹到文件尾，起超文件尾回 416；整文件都在头部里（短音频/小文件）时不碰源地址，全从本地吐。源地址不支持 Range（回 200）时自己跳过前面那段字节再吐。**JVM 实测时抓到一个真 bug 修掉了：第一版只解析 Range 的起、不解析止，闭区间请求会多吐字节。**
- 只记 key 前 8 位和状态，不记完整 URL 和内容。

### 三个现有文件（只加钩子，没动播放逻辑）

**`SpiderMpvPlayerActivity.java`（3317 → 3399 行，+82）**
- `playCandidateUrl`：直链分支先算 `resolveLoadUrl(url)`——这集头部已缓存好且属于正在播的这个媒体地址，就播本地中继地址，否则走源地址。`currentPlayUrl` 还是源地址（重试嗅探、歌词文件名都用它，别动）；实际交给 loadfile 的是新字段 `currentLoadUrl`。
- `maybeStart`：第一次起播也走 `currentLoadUrl`（没算好时回退源地址）。
- 切集（`playEpisode` / 解析成功 / 预取命中）后调 `updateHeadWindow()` 把窗口滑到新一集，并清 `relayBypass`。
- `eventEndFile` 出错时：如果正在播中继地址，先退回源地址直接播一次（只退一次，`relayBypass` 防循环）；源地址也失败再走原有的嗅探重试。
- `onDestroy`：`cancelAll()` 停预取线程 + `unregisterRelay` 清掉本集中继登记。

**`SpiderPlayerActivity.java`（1335 → 1393 行，+58）**
- 同一套钩子，原生播放器版：`startPlayer` 里算中继地址（中继是本机地址，不带源站 header）；`onError` 里中继失败退回源地址播一次；切集后 `updateHeadWindow()`；`onDestroy` 停预取 + 清登记。

**`SpiderDetailActivity.java`（432 → 439 行，+7）**
- `renderEps` 末尾调 `prefetchDetailHeads`：详情页刚打开只预取第 1、2 集头部；换线路切到别的源时也一样（只预取这个源的前两集）。

**`SpiderHelper.java`（592 行，没改）**：包里一起带上，和 fix55/fix57 版一模一样（diff 为空），只是为了让 zip 里的文件齐。

## 怎么验证（日志）

看 `Download/spider-debug.txt`，搜 `native prefetch`：
- `native prefetch ep head len=...`——某一集的头部下好了（len 是字节数，2MB 是 2097152）。
- `native prefetch play local key=... head=... total=...`——这集在播本地中继地址（先吃本地头部立刻起播）。
- `native prefetch relay fail, fallback to source`——中继失败，退回源地址播（只退一次）。

试法：打开一个多集的剧，详情页等几秒（第 1、2 集头部在下），点第 1 集——应该比原来起播快（先吃本地头部）；播着第 1 集时第 2、3、4 集头部在后台下，切到第 2 集应该秒出声；再切到第 5 集，第 1 集的头部文件应该已经被清掉（缓存不攒）。

## 验证（已做）

- **真 javac 对照**：fix57 原版 4 文件 vs fix58 改版 6 文件，同一命令编（JDK 17、`--release 8`、API 35 android.jar + 9 个依赖 jar + stubs）。两边都是 100 个错误（缺 MPVLib / catvod / R 这些本来就编不过的依赖），归一化（去路径/行号）后错误集合**完全相同**（各 159 条），**0 个与本次改动有关的新错误**（没有一条报错提到 `SpiderEpisodePrefetch` / `SpiderPrefetchServer` / `resolveLoadUrl` / `updateHeadWindow` / `relayBypass` / `currentLoadUrl` / `parseRange`）。
- **新文件单独编**：`SpiderEpisodePrefetch.java` + `SpiderPrefetchServer.java` + 真 `SpiderHelper.java`（+ 最小 SiteApi/SpiderRuntime/SpiderConfig/SpiderSources 桩，签名和真文件一致）单独编，**EXIT=0，0 个错误**。
- **JVM 集成实测 36/36**（真跑，不是只编过）：假源地址服务器（5MB + 500KB，支持 Range）+ 真的预取管理器和中继服务。结果：
  - 头部下载：2MB 头部字节和源地址前 2MB 完全一致；500KB 小文件整文件都在头部里；meta 总字节数对；媒体地址 md5 对不上时不用旧头部。
  - 中继拼接：整段、Range 尾段、**闭区间（头部内 / 跨头部尾边界 / 止在头部末尾 / 起在头部开头）**、超文件尾 416，全部字节和源地址一致。
  - 整文件在头部里时中继** 0 次**请求源地址。
  - 窗口滑动：滑到第 3 集后第 2 集的头部被删，第 3、4 集的留着；详情页只预取第 1、2 集，第 3 集不下。

## 已知限制

- 只在 MPV 和原生两个播放器上接了；WebView 播放退路、后台播放服务没接（它们不走 `playCandidateUrl` / `startPlayer`）。
- 头部是 2MB 写死：高码率视频 2MB 可能只够几秒，低码率音频 2MB 可能够一分多钟；中继会接着从源地址流式吐，所以播起来不会断，只是“立刻起播”的那段本地内容有多长而已。
- 移动数据下没有自动停：上限是写死的（每集 2MB、窗口 3 集、总缓存 100MB），想彻底关把 `SpiderEpisodePrefetch.ENABLED` 改 false。
- m3u8 不预取（列表是小文本，分段预取是另一回事，没做）。
- 预取失败、没网、源地址要嗅探时只记日志，不弹错、不影响正常播放。
- **没在真机上验证过**（JVM 实测只覆盖了预取 + 中继服务本身；播放器里实际起播、切集、退回源地址那几处要真机试）。

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → **fix58**（从小到大，fix58 最后解）。
