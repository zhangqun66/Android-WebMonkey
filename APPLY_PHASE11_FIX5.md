# Phase 11 fix5：全屏/小窗顶部留空——清掉残留的 padding

## 原因

fix1 之后用户还报：全屏时画面没有占满，顶部空一截；小窗也一样。

根因（读代码确认）：`onCreate` 里 `root.setFitsSystemWindows(true)`，系统会把状态栏
高度当成 padding 加在 root 上。fix1 进全屏/小窗时只关了 `fitsSystemWindows`
开关——关开关不会把已经加上去的 padding 清掉，root 顶部一直留着约 25dp 的
padding，视频窗口就被顶下去一截。退全屏时开关重新打开、`requestApplyInsets`
又把 padding 加回来，所以平时看着正常，只有全屏/小窗露出来。

## 改了什么

只改 1 个文件，1 个方法：

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`
  的 `setFitsSystemWindowsAll`：关的时候（fits=false）顺手把 root 和 videoBox 的
  padding 清零（它俩代码建布局时本来就没设过 padding，清零是安全的）；开回来时
  照旧走 `requestApplyInsets`，状态栏那段 padding 会重新加上。

全屏和小窗都走这个方法，一次修好两处。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix5.zip; git add -A; git commit -m "phase11 fix5: clear stale padding in fullscreen and PiP"; git push
```

## 验收

- Actions 变绿，产物 apk 出现。
- 装机：播一个视频进全屏，画面顶满到屏幕顶边，顶部没有空条；退全屏后状态栏
  那块恢复正常（顶栏不压状态栏）。
- 进小窗，画面铺满整个小窗，顶部没有空条；出小窗恢复正常。

## 已知限制

- 本地只验了 javalang 语法，以 Actions 编译为准。
- mpv 自己的黑边不算：视频比例和屏幕不一致时，mpv 会按比例居中、上下或左右留
  黑边，那是正常效果；本轮修的是布局留出来的空条（视频还没开始播、播 16:9
  视频时也能看出来）。
