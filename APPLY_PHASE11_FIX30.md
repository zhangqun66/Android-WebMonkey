# APPLY — Phase 11 fix30：嗅探器注入自动点播驱动（4kvm 根因二）

## 根因（真机浏览器对照证实）

4kvm 播放页加载完**并不自动播**：中央是个大播放按钮，进度 00:00，
总时长 02:15:47，等用户点一下才加载视频。视频地址是 WASM 现算的，
点之前根本没有媒体请求。

所以 fix28 的一次性 `video.play()` 没用——onPageFinished 时播放器
还没建好，连 `<video>` 都没有。播放页的加载链是：
剧集链接带 `dataid` → episodeManager.autoLoadCurrentEpisode()
→ 动态 import WASM → `build_play_url(dataid, secretKey, quality, userlink)`
算出地址 → fetch 取 JSON → updatePlayer → ArtPlayer 建播放器
→ **要点一下播放按钮**才请求 m3u8。
18:39 的嗅探日志里 WASM JS 动态 import 从没发生，说明这条链在
隐形 WebView 里没跑起来。

## 改动（1 个文件，含 fix26–fix29）

`WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`
- `onPageFinished` 里改成注入一个驱动（每 1.5 秒试一次、最多 12 次
  = 18 秒，在 20 秒超时内；嗅探到地址或超时销毁 WebView 时定时器
  跟着页面一起没了）：
  1. 调 `window.episodeManagerInstance.autoLoadCurrentEpisode()`
     （触发 WASM 算地址 + 取数；没这对象时是空操作）；
  2. 所有 `<video>` 都 `play()`；
  3. `window.artPlayerInstance.player.play()`；
  4. 还没播起来时点一下 `.video-player` 区域（ArtPlayer 点画面
     就是播/停）；播起来就不再点，避免反复点把视频暂停了。
- fix26 的 `/m3u8/` 判断、fix27 的 `native sniffer url` 诊断、
  fix28 的 `setMediaPlaybackRequiresUserGesture(false)` 都在。
- 驱动 JS 用 `node --check` 验过语法。

## 覆盖安装 / 验收

1. 覆盖安装（不要卸载），打开应用。
2. 选 新4K影视 / 4KVM，打开任意一部片，第 1 集播放。
3. 预期：几秒内开始播，不再 20 秒超时。
   如果还超时，把 `native sniffer url` 那几行贴回来——
   看 WASM JS（`nbmovie_wasm.426511b7.js`）到底有没有被加载。

## 回滚

把本文件用 fix29 版覆盖即可（只改了这一个文件；注意 fix29 的
转圈在另一个文件 SpiderMpvPlayerActivity.java，不受影响）。
