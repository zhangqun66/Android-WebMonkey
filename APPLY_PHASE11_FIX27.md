# APPLY — Phase 11 fix27：嗅探器诊断日志（查 4kvm 播放页到底发了什么请求）

## 背景

fix26（嗅探器认 `/m3u8/` 路径段）装机后仍播不了：18:24–18:25 日志里
嗅探器两次 20 秒超时（`native mpvplayer sniff timeout` → `MPV 播不了`
对话框），一次也没抓到媒体地址。

也就是说：WebView 加载播放页 20 秒，期间没有一个请求命中
`.m3u8/.mp4/.flv/.mkv/.mov` 后缀或 `/m3u8/` 路径段。
是播放页根本没发视频请求，还是地址用了别的 pattern，
光看现在的日志分不出来——嗅探器只在命中时才记日志。

## 改动（1 个文件，含 fix26）

`WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`
- 保留 fix26 的 `/m3u8/` 判断。
- 新增 `logUrl`：`shouldInterceptRequest`（两个签名）每次拦截到请求，
  记一条 `native sniffer url <序号> <地址>` 到日志，只记前 40 条
  （避免日志爆炸）。命中媒体地址时 `checkHit` 照旧。
- 这是纯诊断，不改嗅探逻辑、不改超时、不改播放流程。

## 覆盖安装 / 验收

1. 覆盖安装（不要卸载），打开应用。
2. 选 新4K影视，打开任意一部片，第 1 集播放，等它超时（20 秒，
   会弹 `MPV 播不了`，点取消即可）。
3. 把日志里 `native sniffer url` 那几行贴回来（前 40 条）。
   看了就知道：播放页发了哪些请求、有没有带 m3u8/mp4 的地址、
   是地址 pattern 不对还是压根没发视频请求。

## 回滚

把本文件用 fix26 版覆盖即可（只改了这一个文件；fix26 的 `/m3u8/`
判断仍在）。
