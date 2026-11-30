# Phase 7 fix7：parse=1 走内置 WebView 嗅探 + 状态栏修复

## 背景（为什么做这一版）

上一版 fix7（“parse=1 直接试播”）已经打好包但还没发出去，用户改了方向，
原话：“先不急，遇到parse为1的，启动内部的webview进行嗅探，然后把地址给播放器”。
这一版从 fix6 重新做，上一版作废，不发。

用户贴的 fix6 日志（11:08–11:09）里，详情点界影视剧集三次都走到
`playerContent done hasUrl=true parse=1` → `parse=1 skip mpv` → 弹“MPV 播不了”。
MPV 默认路由本身是通的，是 parse==1 被直接跳过了。
另外用户报：播放窗体压住了系统状态栏。

## 改了什么

### (A) parse==1 走内置 WebView 嗅探（核心）

- 新增 `SpiderSniffer.java`（独立小类，Java 8、无 lambda、无 androidx）：
  建一个 1x1 像素、不可见的 WebView，挂在 MPV 页的根布局里
  （必须挂在布局里 JS 才能正常跑，不要用 GONE）；JavaScript + DOM 存储开；
  用 playerContent 的 header 当初始请求头 `loadUrl(地址, headers)` 加载解析页；
  `WebViewClient` 的 `shouldInterceptRequest`（API 21+ 版和老 String 版都重写）
  和 `shouldOverrideUrlLoading`（两个签名）拦截其中的媒体地址，只取第一个；
  20 秒没嗅到就超时。所有回调都在主线程回；页面退出/返回键时销毁，不留 WebView。
- `SpiderMpvPlayerActivity`：拿到候选地址后统一走新入口 `playCandidateUrl()`：
  地址本身是媒体（去掉 `?` 查询串后以 .m3u8 / .mp4 / .flv / .mkv / .mov 结尾）
  就直接按现有流程播（带 header）；不是就启动嗅探，嗅到真地址再播，
  20 秒嗅不到走现有的失败选择框。解析路径和老播放页直传路径都走这里，
  下一集切集也一样。`parse=1 skip mpv` 那段跳过逻辑已删掉。
- 日志（都在 spider-debug.txt 里）：
  嗅探启动 `native mpvplayer parse=1 sniff start`；
  嗅到 `native mpvplayer sniff found url=...`（只打前 120 字符）；
  超时 `native mpvplayer sniff timeout`。

### (B) 直传路径也带 header

- `SpiderPlayerActivity.openMpvPlayer()` 起 Intent 时，除了 playUrl，
  再把 playHeaders 里的 User-Agent / Referer 带过去（extras 名 userAgent / referer）。
- `SpiderMpvPlayerActivity.onCreate` 读这两个 extras 进 playHeaders，
  直传路径也走到 initMpv 里同一套 user-agent/referrer 设置。
  （之前 10:52 那条 m3u8 在 MPV 里报 -13，很可能就是缺 Referer/User-Agent。）

### (C) 状态栏：播放页不再压住系统状态栏

- `SpiderMpvPlayerActivity` 和 `SpiderWebPlayerActivity` 的 onCreate 里，
  加上和家里三个 XML 页（home/detail/player）完全相同的那段窗体设置：
  clearFlags(FLAG_FULLSCREEN | FLAG_TRANSLUCENT_STATUS | FLAG_LAYOUT_NO_LIMITS)，
  addFlags(FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS | FLAG_KEEP_SCREEN_ON)，
  SYSTEM_UI_FLAG_VISIBLE，API 21+ 时状态栏/导航栏着色。
  这两个页本身是全黑视频页，颜色用 0xFF000000 纯黑。
  根布局加 `setFitsSystemWindows(true)`，内容从状态栏下面开始排。
  其它页面不动（它们已经是对的）。没有加沉浸式隐藏状态栏——用户要的是
  “不占用状态栏”，不是隐藏它。

### 没动的东西

- MPV 默认路由（详情点剧集直接进 MPV）、下一集、换播放器、失败选择框四个按钮、
  点画面暂停/继续、返回键销毁：全部保留。
- 老播放器的 parse==1 提示不动（它是 fallback 页，进 MPV 失败才回那里）。

## 怎么推

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix7.zip; git add -A; git commit -m "phase7 fix7: webview sniff parse=1 + status bar fix"; git push
```

推完看 Actions 变绿，下载 Artifacts 里唯一的 apk，覆盖安装（别先卸载，
不然所有文件访问权限会被清掉）。

## 验收清单

- [ ] 界影视那条 parse==1 的剧集点开：先嗅探（日志见 `parse=1 sniff start`），
      再 MPV 播起来（日志见 `sniff found url=...`），不用再弹“MPV 播不了”。
- [ ] 本身就是 m3u8 的 parse==1 地址：直接播，不嗅探（日志里没有 sniff start）。
- [ ] 嗅不到的（20 秒）：弹失败选择框，点内置播放能回老播放器。
- [ ] MPV 页和网页播放页顶上不再压状态栏（状态栏正常显示、画面从它下面开始）。
- [ ] 点画面暂停/继续；返回键关闭不闪退；下一集、换播放器不受影响。

## 已知风险

- JS 特别重的解析页（JS 发请求取 JSON 再拼出地址那种）在 1px 隐形 WebView 里
  可能跑不全，网络层嗅不到就走 20 秒超时弹框；下轮看日志里的 sniff 行再定位。
- parse==1 的地址如果本身真不是媒体链接（比如是个网页），嗅探超时后弹选择框，
  和以前一样，只是多了一次尝试。
- header 只传 User-Agent / Referer 这两个 mpv 原生 option，别的 header 仍不传。
- 嗅探时解析页会在后台加载一次（流量和上面那个 WebView 一样），播起来后
  WebView 就销毁了，不会一直挂着。
