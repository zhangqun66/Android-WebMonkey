# APPLY — Phase 11 fix29：MPV 处理中显示转圈

## 背景

用户：MPV 在处理（解析地址 / 嗅探）的时候要显示转圈，不然黑屏
不知道在干嘛。

根因：`activity_spider_player.xml` 里其实有个 `ProgressBar`
（`@+id/progress`），但本页 UI 全是代码建的，那个 XML 从没被
inflate，圈是死的，代码里也从来没人碰过它。

## 改动（1 个文件）

`WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`
- 加 `private ProgressBar spinner;` 字段 + `import android.widget.ProgressBar;`。
- onCreate 里在 `ivCover` 之后建一个大号转圈
  （`new ProgressBar(this, null, android.R.attr.progressBarStyleLarge)`），
  居中盖在 surface 上面，默认 GONE。
- 加 `showSpinner()` / `hideSpinner()`。
- 显示：`resolveEpisode()` 开始（取播放地址）和 `startSniff()` 开始
  （parse=1 嗅探）时 `showSpinner()`。
- 隐藏：MPV `FILE_LOADED`（播起来）和 `showFailDialog()`（失败弹框）时
  `hideSpinner()`。失败路径（解析失败、嗅探超时）都走 showFailDialog，
  所以都会藏圈。
- 嗅探器的 onFound 是 `runOnUiThread` 回来的，startSniff 里调
  showSpinner() 在主线程，安全。

## 覆盖安装 / 验收

1. 覆盖安装（不要卸载），打开任意一部片播放。
2. 解析/嗅探那几秒，画面中间应该有个转圈在转；
   播起来以后圈消失；播不了弹框时圈也消失。
3. 4kvm 那站还是播不了的话，问题不在圈——嗅探超时那条线另查。

## 回滚

把本文件用 fix28 版覆盖即可（只改了这一个文件）。
