# Phase 7 fix8：MPV 日志 + -13 嗅探重试 + 选择框按钮 + 小窗

## 改了什么、为什么

fix7 装机日志（11:26–11:28）暴露四个问题，本轮一次修完：

### (A) parse==0 永远不嗅探
油管3601 那条 `playerContent done parse=0`，地址是 YouTube 的 googlevideo
videoplayback 直链（没有 .mp4/.m3u8 后缀），结果被送进嗅探白等 18 秒。
parse==0 表示 spider 已经解析出直链，根本不该嗅探。
改法：`playCandidateUrl` 里 `parse == 0` 就直接播（不管长什么样），只有
parse==1 且地址本身不是媒体地址时才启动嗅探。parse==1 的媒体地址继续直接播。

### (B) MPV 日志捕获（头等大事，-13 的真因要看这个）
界影视三条 + 中视新闻一条全部 `fail end file error=-13`，但 TLS/HLS 的猜想
已经排除了（mbedTLS 静态链进 libavformat.so，协议含 http,https,tls，HLS
解复用器也在）——真因未知，必须看 MPV 自己的日志。
改法：`initMpv` 里 create 之后、init 之前加
`log-file`（写进 `getFilesDir()/mpv.log`）+ `msg-level all=v`。
新增 `dumpMpvLog()`：读该文件最后 40 行（每行截 200 字符），用
`native mpvlog ` 前缀打进 spider-debug.txt，最后打
`native mpvplayer log dumped lines=N`。在 end-file ERROR 分支（打完 fail
行之后）和两个 loadfile 抛错的 catch 里都调。文件不存在或读失败也不崩，
只打一行 `native mpvplayer log dump failed ...`。
另外 resolveEpisode 的 UI 回调里，playerContent 成功后多打一行 header 的
key 清单（只打 key 名，值里可能有 token）：`native mpvplayer headers keys=[...]`。

### (C) -13 失败后嗅探重试一次（抓浏览器请求头）
`SpiderSniffer.Listener.onFound` 改成 `onFound(String url, Map<String,String> requestHeaders)`；
API 21+ 的 shouldInterceptRequest 用 `request.getRequestHeaders()` 把浏览器发
请求时的 header（里面有 Referer、User-Agent）抓下来传给 onFound，老 String
版传空 Map。MPV 页 eventEndFile ERROR 分支改成：本集第一次失败（`retrySniffed`
标志，新一集解析成功时清零）不立刻弹框，先打 `native mpvplayer retry sniff url=...`，
启动一次嗅探（复用 startSniff，传当前 currentPlayUrl + playHeaders）；嗅到后把
抓到的 header 合并进 playHeaders（抓到的优先覆盖），再 loadfile 试一次。
重试最多一次，不循环；嗅探超时或第二次失败再弹失败框。
为让合并的 header 真正生效，initMpv 里设 header 的代码抽成 `applyPlayHeaders()`，
切集 / 重试 loadfile 前都重设一遍（user-agent/referrer 是运行时可改的 option）。

### (D) 选择框改成三个显式按钮 + 全程打日志
日志里 `choice dialog: 换个播放器试试` 出现四次，但用户说看不到选择界面、
连点四次没反应——无法区分“框没弹”和“弹了点了没反应”。
改法：`showPlayerChoiceDialog` 的 `setItems` 列表改成三个显式按钮
（内置播放 / 网页播放 / 外部播放器），各调现有的 open 方法（finishAfter
逻辑不变）；每个按钮 onClick 第一行打 `native mpvplayer choice pick=...`；
onCancel 打 `native mpvplayer choice cancelled`，onDismiss 打
`native mpvplayer choice dismissed`。对话框保持可取消，返回键 = 知道了
（和以前点“知道了”一样关本页）。标题、消息、dialogShown guard 不变。

### (E) MPV 页加「小窗」按钮
“缩写界面”按“缩小界面”= 小窗理解：控制条从两个按钮（下一集、换播放器）
改成三个（下一集、小窗、换播放器，各占三分之一，样式一致）。
点「小窗」：API 26+ 调无参 `enterPictureInPictureMode()`，低版本 Toast
“当前系统不支持小窗”。onPause 里加 PiP 保护（照搬老播放页）：
API 26+ 且 `isInPictureInPictureMode()` 时不暂停。manifest 给
SpiderMpvPlayerActivity 加 `android:supportsPictureInPicture="true"`。
onPictureInPictureModeChanged 不用特别处理。

状态栏那项这轮用户没再提，fix7 的修法默认生效，本轮没动它。

## 文件清单（只含改动文件）

- `android-studio-project/WebMonkey/src/main/AndroidManifest.xml`（MPV 页加 supportsPictureInPicture）
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`

## 安装（Termux）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix8.zip; git add -A; git commit -m "phase7 fix8: mpv log + retry sniff + dialog buttons + pip"; git push
```

等 Actions 变绿后下载唯一的 apk 产物，**覆盖安装，不要先卸载**（卸载会清掉
所有文件访问权限）。

## 验收清单

- 油管3601 那种 parse=0 的直链直接播，不再进嗅探（日志不再有对它的 sniff start）。
- 界影视 -13 后自动嗅探重试一次（日志见 `retry sniff` / `sniff found`，成功就播起来）。
- MPV 还是播不了时，日志里能看到 `native mpvlog` 开头的 MPV 原生日志行
  （下次把这段贴给我，就能定 -13 的原因）；同时看一眼
  `native mpvplayer headers keys=[...]` 那行，确认这条到底给了哪些 header。
- 换播放器弹出来的是三个按钮（内置播放 / 网页播放 / 外部播放器），点了有反应；
  点了按钮后日志里有 `native mpvplayer choice pick=...`。
- 小窗按钮能进画中画，回来继续播；返回键退出小窗不闪退。
- 播放页状态栏保持正常（和 fix7 一样不压状态栏）。

## 已知风险

- MPV 日志量可能较大，只取最后 40 行；日志文件在应用私有目录，卸载就没了。
- 重试嗅探同样 20 秒超时，失败两次才弹框；重试时嗅的是当前这条播失败的地址
  本身（比如直接就是 m3u8），WebView 抓到的请求头不一定比原来多——真正的新
  信息主要看 `native mpvlog` 那段。
- 小窗在 MPV 页是新功能，横竖屏切换时的行为以下轮实测为准。
- 本轮没有动 media3/ExoPlayer；UVod、JS聚合、华视影院 TG 分类都不在本轮。
