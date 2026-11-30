# Phase 11 fix14：小窗一半问题——只加诊断日志，不改任何行为

## 用户原话（背景）

用户贴了 fix13（#60 包）的日志。小窗一半问题还在，但日志已证明：扫一次生效
（19:18:01 `native sources scan once done`，切源时 `merge dynamic added=0` +
`line apply cache hit`，切源约 1 秒）、比例按钮生效（aspect=全框）、回滚生效
（画面动、进出小窗干净，`pip=false` 回 portrait）。

关键诊断行（19:18:26）：

```
native mpvplayer pip diag enter inPip=true win=1080x2400 box=1080x607 surfView=1080x607 surfFrame=1080x607 video=1920x1080 aspect=全框
```

进小窗那一刻三层尺寸一致，但窗口还是 1080x2400 全屏尺寸——窗口缩小发生在
之后，而那之后没有任何日志，所以看不出是哪一层没跟上。本轮只补日志，不动行为。

## 改动（1 个文件）

### `SpiderMpvPlayerActivity.java`（3 处新增，0 行行为改动）

1. 500ms 延迟任务里，`layoutSurfaceToVideoAspect()` 跑完后加
   `logPipDiag("settled")`——窗口尺寸稳定后的数。
2. `surfaceChanged()` 里，小窗时（`isPipNow()`）且尺寸真的变了时才打
   `logPipDiag("surfaceChanged")`；新增 `lastPipSurfaceW / lastPipSurfaceH`
   两个字段（初值 -1）做对比，窗口动画里 surfaceChanged 连调多次不刷屏。
3. 没有动：`layoutSurfaceToVideoAspect`、`applyVideoAspect`、`maybeStart`、
   `enterPip`、比例按钮、扫一次——任何播放/布局行为都不改。

## 怎么用（验收步骤）

1. 推包、装机，播一个视频，进一次小窗，等两秒，退出小窗。
2. 把 `native mpvplayer pip diag` 开头的几行贴回来，按时间顺序应该是：
   - `enter`——进小窗那一刻（窗口还是全屏尺寸，三层一致是正常的）
   - `surfaceChanged`（若干行，每次 surface 尺寸一变记一次）
   - `settled`——500ms 后窗口稳定时的数
3. 凭 `settled` 那行的 `win / box / surfView / surfFrame` 四个数，下轮一眼定
   是哪一层没跟上窗口：
   - `win` 已变小但 `box` 还是 1080x607：videoBox 没跟窗口走
   - `box` 已变小但 `surfView` / `surfFrame` 还是大的：surface 没跟 videoBox 走
   - 四个全变小但画面还是一半：MPV 的 VO 没跟 surface 走（渲染窗口的问题）

## 验证

- javalang：`SpiderMpvPlayerActivity.java` 0 failures
- 禁项：0 androidx、0 lambda、0 宿主 `package com.github.catvod.spider`
- diff vs fix13：正好 1 个 `.java` 文件 + 本文档；diff 全是 `>` 新增行，
  没有任何删除或改写。

## push 命令

```
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix14.zip; git add -A; git commit -m "phase11 fix14: pip diag settled + surfaceChanged logs only"; git push
```
