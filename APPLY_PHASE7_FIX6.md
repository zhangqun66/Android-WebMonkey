# Phase 7 fix6：MPV 做默认播放器 + 网页播放器修 + 诊断

## 为什么做这一轮

用户 2026-11-30 10:54 的原话：“我要去用mpv做默认播放器，目前感觉还是原来的，外部播放器也是浏览器可以播放 我们的网页播放器不行”。

同时间贴的 10:49–10:52 日志已经证实了三件事：

1. MPV 本身能播 Go 推流 1080P（`native mpvplayer open` 6 秒后 `native mpvplayer started`），但当时它只是个按钮，老播放器还是默认。
2. MPV 在播的时候，老播放器（MediaPlayer）还在后台准备，30 秒超时对话框照样弹了出来——因为从播放页跳 MPV/网页时没停掉本地播放器。
3. 网页播放器两次只打出 `native webplayer open url=...`，之后没有任何结果行——它没有任何报错上报，黑盒一个，失败了也不知道为什么。

## 改了什么（4 个文件，都是 Java，没有 manifest 改动）

### 1. `SpiderDetailActivity.java`——详情点剧集直接进 MPV

`openPlayer()` 原来起 `SpiderPlayerActivity`，现在起 `SpiderMpvPlayerActivity`。传的 extras 一模一样（siteKey / flag / epUrl / title / epName / eps / epIndex），什么都没少。

### 2. `SpiderMpvPlayerActivity.java`——升级成真正的默认播放页（重写）

- **先解析、再建 MPV**：进页后先在后台线程调 `SiteApi.playerContent(siteKey, flag, epUrl, "[]")`（和老播放页 `loadPlayUrl` 同一个写法）拿到直链地址和 header，再 create → 设 option → init → loadfile。顺序不能反，header 必须在 init 之前设进去。
- **header 传递**：playerContent 返回的 header 里如果有 User-Agent / Referer（key 大小写都认），init 前用 `setOptionString("user-agent", ...)` / `setOptionString("referrer", ...)` 设进 mpv；没有就不设。其它 header 不管。
- **底部控制条常驻**：画面底部一个半透明条，两个按钮——「下一集」「换播放器」。点画面还是暂停/继续，控制条不用显隐切换。
  - 「下一集」：epIndex+1 越界就 Toast“已经是最后一集”；否则取下一集的 epUrl 重新走 playerContent 解析，成功后 `mpv.command("loadfile", 新地址)`。解析时两个按钮先置灰防连点，失败恢复。
  - 「换播放器」：直接弹下面的选择框（标题“换个播放器试试”，不带错误内容）。
- **失败选择框**：loadfile 抛错 / 播到一半 error（eventEndFile reason==ERROR，比如界影视 m3u8 那次的 -13）/ 解析失败 / 拿不到地址 / parse==1（需解析的地址，不硬播），第一次失败弹一次 AlertDialog，标题“MPV 播不了”，内容带错误码/原因，四个选项：[内置播放] [网页播放] [外部播放器] [知道了]。
  - 内置播放 = 回老播放器 `SpiderPlayerActivity`，extras 照原样全传；
  - 网页播放 = 起 `SpiderWebPlayerActivity`，带当前已解析到的 playUrl（没有就 Toast）；
  - 外部播放器 = 系统 ACTION_VIEW 打开当前 playUrl；
  - 知道了 = 关掉本页。
  - 失败框选完就关本页（MPV 已经坏了，没必要留着）；换播放器框选完不关（返回还能继续看 MPV，onPause/onResume 会自动暂停/恢复）。原来的失败 Toast 去掉了，只留对话框，不吵两次。弹过一次后不再重复弹（布尔 guard，返回键关框会复位）。
- **老播放页跳过来的兼容**：老播放页的「MPV 播放」按钮只带 playUrl（没有源信息），这种情况下直接播、不解析；失败框里的「内置播放」会直接关本页回到老播放器（因为没有源信息，没法新起一页）。
- 其它不变：点画面暂停/继续、返回键销毁关闭、onPause/onResume 的暂停恢复。

### 3. `SpiderPlayerActivity.java`——跳 MPV/网页前先停掉本地的

`openMpvPlayer()` / `openWebPlayer()` 开头先调 `releasePlayer()`（它内部本来就会 `removeCallbacks(prepareTimeout)`，所以超时计时器也一起取消了）。`releasePlayer()` 是幂等的（player 为空直接 return），onDestroy 里还会再调一次，不会二次释放崩溃。之前验证过：`togglePlay()` / `startPlaybackIfReady()` / `onResume()` 都有 `player == null` 的保护，从 MPV/网页返回后老播放页只是停在那，不会闪退（再点“下一集”会重新解析播放）。

老播放页的「MPV 播放」「网页播放」按钮保留不动，还是 fallback 入口。

### 4. `SpiderWebPlayerActivity.java`——修 + 加诊断（只改这个文件，不改 manifest）

manifest 里本来就有 `android:usesCleartextTraffic="true"` 和 networkSecurityConfig，http://127.0.0.1:8765 被拦不是原因，不往这个方向修。

- settings 加 `setDomStorageEnabled(true)` 和 `setMixedContentMode(MIXED_CONTENT_ALWAYS_ALLOW)`。
- 加 `WebViewClient`：`onReceivedError`（新老两个签名都接）和 `onReceivedHttpError` 都打 SpiderLog（`native webplayer error ...` 带错误码和描述）+ Toast 一句“网页播放出错：...”。
- `WebChromeClient` 加 `onConsoleMessage`：console 消息打进 SpiderLog（`native webplayer console ...`）。
- `<video>` 加 id 和一小段 JS：`video.onerror` / `video.onstalled` 时 `console.error("video error code=" + ...)`；页面加载完调一次 `video.play()`，被拒也 `console.error`。JS 最简，没引任何库。
- 其它不动（loadDataWithBaseURL 的写法、转义、全屏处理、生命周期转发都保留）。

## 解压 + push（Termux）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix6.zip; git add -A; git commit -m "phase7 fix6: mpv as default player + webplayer fixes"; git push
```

## 验收清单

1. 点详情里的剧集，直接进 MPV 开始播，不用再点「MPV 播放」按钮。
2. 油管推流 1080P 用 MPV 播起来；MPV 在播的时候，老播放器的 30 秒超时对话框不再弹出来。
3. 点「下一集」能切到下一集播；最后一集点「下一集」提示“已经是最后一集”。
4. MPV 播不了（比如界影视那种 m3u8）时弹出选择框，点「内置播放」能回到老播放器；点「网页播放」/「外部播放器」能打开。
5. 点「换播放器」弹出选择框，不带错误内容。
6. 网页播放失败时，`Download/spider-debug.txt` 里能看到 `native webplayer error` 或 `native webplayer console` 行（带错误码/原因）。
7. 点画面暂停/继续；返回键关闭不闪退。

## 已知风险 / 局限

- MPV 做默认后，老播放器的倍速、后台播放、小窗只在内置播放（点失败框里的「内置播放」回去）里有；MPV 页这轮只有暂停、下一集、换播放器。
- header 只传了 User-Agent / Referer 这两个 mpv 原生 option，别的 header 仍不传；如果某个源还要别的 header 才能播，下轮再加。
- 网页播放器如果还不行，下轮看日志里的 `native webplayer error` / `native webplayer console` 行再定位——这轮已经把诊断加上了，不用再猜。
- UVod 仍空、JS聚合仍没测到，都不在本轮范围，没碰。
