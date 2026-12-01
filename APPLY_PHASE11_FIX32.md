# APPLY — Phase 11 fix32：嗅探器构建指纹 + 双通道驱动注入 + 等 Alpine 就绪再触发

## 背景

fix31（构建 #75）加了探针（`native sniffer probe`）和 console 抓取，但用户
2026-12-01 19:08–19:11 的装机日志里**探针一行都没出现**。fix31 代码本身是对的，
只剩两种可能：(A) 装的不是 #75（旧包）；(B) onPageFinished 在嗅探 WebView 里
根本没触发（fix28/30/31 全挂在 onPageFinished 上）。fix32 不再靠猜——先让日志
自己证明装的是哪个包、onPageFinished 触没触发，再把驱动注入和探针改成不依赖
onPageFinished，并修掉 fix31 驱动“第 1 次就点链接、Alpine 没好时可能导航”的隐患。

## 改了什么（只改一个文件）

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSniffer.java`
- 保留：fix26（isMediaUrl 的 `/m3u8/`）、fix27（logUrl 前 40 条）、fix28（gesture=false）、
  fix31（console 抓取、探针 JSON 内容、WebView 1x1 VISIBLE）。不改 20 秒超时、checkHit、header 透传。

改动点：

1. **构建指纹**：`start()` 里 loadUrl 之前记一行 `native sniffer start v32`。
2. **onPageFinished 日志**：`onPageFinished` 开头第一行记 `native sniffer page finished <url>`。
3. **驱动注入双通道**：驱动 JS 抽成 `DRIVER_JS` 常量 + `injectDriver()` 方法；
   onPageFinished 里调一次，`start()` 里再用 handler 在 loadUrl 后约 3 秒调一次
   （`driverTask`，cleanupWebView 里一并 removeCallbacks）。JS 里
   `window.__zakaSniffDriver` 守卫保证只装一次，重复注入无害。
4. **探针改由 start() 调度**：`scheduleProbes()` 改在 `start()` 里调，时间改成
   start 后约 6 秒和约 14 秒各一次；onPageFinished 里不再调（避免一轮出 4 行探针）。
5. **驱动触发改成“等 Alpine 就绪再触发一次”**：每次 drive() 都检查
   `window.episodeManagerInstance`，只有它存在时才触发一次（先置
   `__zakaSniffTriggered` 再调 autoLoad，就算抛错也不重试；链接只在 em 存在时
   才点，Alpine 已绑定 `@click.prevent`，走 handleEpisodeClick，不会导航）。
   其余逻辑不动：播所有 video、调 `artPlayerInstance.player.play()`、n>1 且没播时
   点 `.video-player`；仍最多 12 次、每 1.5 秒。

## 应用

```bash
cd ~/Android-WebMonkey
unzip -o ~/Download/webmonkey-phase11-fix32.zip
git add -A
git commit -m "phase11 fix32: sniffer build fingerprint + dual-channel driver inject + trigger on Alpine ready"
git push
```

等 Actions 变绿后下载 APK，**覆盖安装（不要卸载）**。

## 验收（播 4kvm 第 1 集，贴日志）

按顺序看这几行，先定性、再定位：

1. **有没有 `native sniffer start v32`**？
   - 没有 → 装的还是旧包。先确认下载的是最新一次运行的 artifact（Downloads 里
     全是同名 `apk.zip`，很容易装错），重新下载、覆盖安装后再测。
   - 有 → 装对了，继续看下面。
2. **有没有 `native sniffer page finished`**？
   - 没有 → onPageFinished 在嗅探 WebView 里根本没触发（这是 fix32 重点怀疑的）。
     但驱动和探针现在不依赖它了，继续看探针。
   - 有 → onPageFinished 正常，问题在页面 JS 链里。
3. **贴 `native sniffer probe` 两行**（6 秒和 14 秒各一次）：
   - `em=false` → Alpine 没初始化 episodeManager 组件；
   - `link=false` → 剧集链接没找到（页面结构变了或加载不全）；
   - `errShown=true` → 看 `errMsg`（WASM 加载失败、取地址失败都会写在这里）；
   - `vis=hidden` → 页面仍被当作 hidden（可见性仍有问题）；
   - `ready` 不是 `complete` → 页面 14 秒还没加载完。
4. **贴 `native sniffer console` 相关行**（Alpine 报错、Uncaught (in promise)）。
5. **有没有 `nbmovie_wasm.426511b7.js`**（WASM JS 动态 import 出现 = 加载链跑起来了）。

## 验证（本包已做）

- javalang 解析改后 SpiderSniffer.java：0 failures。
- grep：`->` 0 处；`androidx` 仅类注释 1 处；`com.github.catvod` 0 处。
- 驱动 JS、探针 JS 各 `node --check` 通过；Java 里拼出的 DRIVER_JS / PROBE_JS
  字符串抽出后与源文件逐字比对一致，抽出版本再 `node --check` 通过。
- diff vs fix31 树：只改 SpiderSniffer.java 一个文件。
