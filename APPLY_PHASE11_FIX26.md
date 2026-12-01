# APPLY — Phase 11 fix26：嗅探器认 /m3u8/ 路径段

## 背景（实测根因）

4kvm 修好后分类/列表/详情全通，只剩播放：playerContent 回 parse=1，
嗅探器加载播放页 10 秒没抓到地址，用户关了播放器。

查播放页 JS（app.ultra.min.js）证实：m3u8 地址不以 `.m3u8` 结尾，
而是 `/m3u8/` 路径段（如 `https://oss.douyinbit.com/m3u8/xxx`），
播放页自己就是用 `e.includes('/m3u8/')` 来认的，播前还会把 hostname
换成 `window._pdf` 里 base64 的两个域名（oss.douyinbit.com /
myoss.douyinbit.top）。

嗅探器 `SpiderSniffer.isMediaUrl` 只看后缀（endsWith .m3u8/.mp4/...），
这种地址永远认不出来，所以 20 秒超时也抓不到。

## 改动（1 个文件）

`WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`
- `isMediaUrl` 增加 `|| lower.contains("/m3u8/")`（去查询串/锚点之后再判断，
  与原有后缀判断同一条 return，不动其它逻辑）。
- 注释补了 fix26 说明。

## 影响

只放宽了嗅探的命中条件：原来能嗅到的地址照旧能嗅到；多认一种
`/m3u8/` 路径段的地址。不会误伤普通网页请求（URL 里含 `/m3u8/` 的
基本就是媒体播放列表）。

## 覆盖安装 / 验收

1. 覆盖安装（不要卸载，保住全部文件访问权限），打开应用。
2. 选 新4K影视（或 4K影视），进任意分类，打开任意一部片，第 1 集播放。
3. 预期：嗅探器几秒内抓到 m3u8 地址，MPV 开始播放（hwdec=mediacodec）。
4. 若仍播不了：贴 `native mpvplayer` 那几行日志（尤其 `parse=1 sniff start`
   之后有没有 `onFound` / 超时框），以及播放页是否要先点一下才出画面。

## 回滚

把本文件用 fix25 版覆盖即可（只改了这一个方法）。
