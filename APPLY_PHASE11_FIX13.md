# Phase 11 fix13：回滚 fix12 的 detach/attach 重挂（小窗画面死掉）

## 用户原话（2026-11-30 19:07）

> “小窗播放还是没解决 而且点了小窗播放，连换面都不动了 只有声音 即使返回原来的界面，还是画面死的，只有声音。”

结论：fix12 的 detach/attach 重挂把 MPV 的画面彻底弄死了——进小窗后画面
不动、只有声音，退出小窗回正常界面画面也不恢复。必须立刻回滚重挂逻辑。

## 回滚了什么（只改 `SpiderMpvPlayerActivity.java` 一个文件）

| 删掉的东西 | 位置 |
|---|---|
| `reattachSurfaceForPip()`（detach 再 attach，强迫 VO 重协商） | 整段删掉 |
| `schedulePipReattach()`（300ms 防抖约重挂） | 整段删掉 |
| `pipReattachRunnable`（防抖任务字段） | 删掉 |
| onPictureInPictureModeChanged 里 500ms 延迟任务中的 `schedulePipReattach()` 调用 | 只留 `layoutSurfaceToVideoAspect()` 重算布局 |
| surfaceChanged 里小窗时 `if (isPipNow()) schedulePipReattach();` | 删掉，只留重算布局 |
| onDestroy 里 `handler.removeCallbacks(pipReattachRunnable)` | 删掉（字段已不存在） |

全仓 `.java` 里已无 `reattach` / `pipReattach` / `schedulePipReattach`
残留引用（grep 确认 0 处）。

## 保留了什么（一个字没动）

- `logPipDiag()` 诊断行：进小窗的 `logPipDiag("enter")` 留着，下轮查
  一半问题要用。
- `isPipNow()`（标志位 + 系统实时状态一起看）、`showControls()` 开头
  的小窗保护、applyFullscreenLayout 的 `!inPip` 保护。
- fix11 的小窗 View 布局（MATCH_PARENT）原样保留。
- fix12 的另外两件：**源扫描只进应用扫一次**（SpiderSources 一次性缓存）、
  **比例按钮**（自动/4:3/16:9/全框，档位存 `spider_ui` 的 `mpv_aspect_mode`）
  ——用户没抱怨这两件，一个字没动。

## attach/detach 路径复核（确认没有别的口子）

删完之后，全文件只剩这几处 attach/detach，全是 fix10/fix11 原样：

- `surfaceCreated()`：surface 建好时 `mpv.attachSurface()`（原有）。
- `maybeStart()`：loadfile 之前补一次 attach（fix10/fix11 原有；已播
  文件只补 attach、不 loadfile，进小窗不从头重播）。
- `surfaceDestroyed()`：surface 销毁时 `mpv.detachSurface()`（SurfaceView
  正常生命周期，原有）。
- `destroyMpv()`：销毁实例时 detach + destroy（原有）。

没有“attach 两次”或“attach 了个旧 surface”的新口子；surfaceChanged
现在只重算 View 布局，不碰 MPV。

## 回滚后的行为（= fix11）

- 小窗画面**可能还是一半**（那是另一个问题，下轮凭日志再查），
  但画面是**动的**、退出小窗回正常界面画面**正常**。
- 比例按钮、扫一次，两件照常。

## 验收标准

1. 播一个视频，点小窗：画面动着播（哪怕还是一半），有声音。
2. 退出小窗回正常界面：画面恢复正常、继续动，不是从头重播。
3. 比例按钮点一点：自动 → 4:3 → 16:9 → 全框，四档切换正常。
4. 切源：还是只进应用扫一次，切源快。

## 下轮查一半问题要的日志

进小窗后贴这一行：

```
native mpvplayer pip diag enter ...
```

一行里有窗口尺寸、videoBox 尺寸、surfaceView 尺寸、surface 实际帧尺寸
（surfFrame）、inPip、视频尺寸、当前比例档位——凭它看窗口/videoBox/
surface 三层里哪一层没跟上，再定下一轮怎么修。

## 验证

- javalang：`SpiderMpvPlayerActivity.java` 0 failures。
- 禁项：0 androidx、0 lambda（`->`）、0 宿主 `package com.github.catvod.spider`。
- diff vs fix12：只有 `SpiderMpvPlayerActivity.java` 一个文件 + 本文档。

## push

```
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix13.zip; git add -A; git commit -m "phase11 fix13: rollback pip surface reattach, back to fix11 behavior"; git push
```
