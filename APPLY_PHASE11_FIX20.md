# Phase 11 fix20：播完自动播下一集（内含 fix19）

## 改了什么

只改 `SpiderMpvPlayerActivity.java` 的 `eventEndFile` 一个地方，加了一个 EOF 分支（约 20 行）：

- 之前：`eventEndFile` 只处理 `MPV_END_FILE_REASON_ERROR`（失败时嗅探重试一次，否则弹失败框）。正常播完时 mpv 发 end-file，reason 是 EOF，没有任何分支处理，播完就停住了——自动播下一集这个功能从来没写过，不是坏了。
- 现在：reason 是 `MPV_END_FILE_REASON_EOF` 时打日志 `native mpvplayer eof, auto next`，然后在主线程调现成的 `playNext()`（同源下一集，没有就提示；切集走 `playEpisode`，和手动点“下一集”同一条路）。observer 回调不在主线程，`playNext()` 碰 UI（Toast、标题、选集渲染），所以必须 `runOnUiThread`，并按老办法加 `!destroyed && !isFinishing()` 保护。ERROR 分支原样不动。

为什么只按 EOF 触发是安全的，不用再加保护：

- 手动切集（点“下一集”或选某集）时，`loadfile` 会让旧文件以 `STOP` 结束，不是 EOF，不会多跳一集。
- 用户按返回/退出时 observer 已摘掉，`destroyed`/`isFinishing()` 保护也兜底。
- 小窗里不屏蔽自动下一集；没有选集列表（直接播链接）或已经是最后一集时，`playNext()` 自己会弹“没有选集列表”/“已经是最后一集”，不用特殊处理。

本包基底是 fix19，所以**内含 fix19 的 vo 切换**（小窗尺寸稳定后先设尺寸，再 `vo` → null → gpu 重建 VO）。用户直接推这一个包，不用再去重跑 fix19 失败的 run #65。

## 常量核对

`MPV_END_FILE_REASON_EOF` 已从 Maven Central 的 libmpv 1.4.0 AAR（`io.github.midasvo:libmpv:1.4.0`）里核实：解出 `classes.jar`，`dev/jdtech/mpv/MPVLib$MpvEndFileReason.class` 的 strings 里有 `MPV_END_FILE_REASON_EOF`、`MPV_END_FILE_REASON_STOP`、`MPV_END_FILE_REASON_QUIT`、`MPV_END_FILE_REASON_ERROR`、`MPV_END_FILE_REASON_REDIRECT`，和文件里已有的 `MPV_END_FILE_REASON_ERROR` 是同一个枚举的成员，写法一致。

## 验收

1. 播一集到结尾：下一集自动开始播（同源、下一序号），不用手动点。
2. 播到最后一集结尾：弹“已经是最后一集”，停住，不循环、不跳回第一集。
3. 手动点“下一集”：正常切集，不会多跳一集。
4. 播到一半手动换集：只换到点的那集，不会再自动多跳。
5. 小窗里播完：同样自动播下一集。
6. 全屏 / 选集 / 比例按钮 / 切源 / 后台播放不受影响。

## 推送命令

```
cd Android-WebMonkey
unzip -o webmonkey-phase11-fix20.zip
git add -A
git commit -m "phase11 fix20: auto-play next episode on EOF (includes fix19 vo switch)"
git push
```
