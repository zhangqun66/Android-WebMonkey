# APPLY — Phase 11 fix19：小窗 vo null→gpu 切换，强制 VO 按小窗尺寸重建

## 改了什么（只有 1 个文件）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`

## 为什么是这个办法（调研结论，不是再猜）

前面三条路都走死过，原因在 mpv 0.42.0 源码里钉死了：

1. **只设 `android-surface-size` 没用**：属性能写进去、读回也对，但对已建好的 VO 不触发 reconfig；而且 `android_reconfig` 从不重建 EGL surface（EGL surface 只在 VO 初始化时建一次），所以即使 reconfig 跑了也换不掉已建好的 surface 尺寸。
2. **vid 切 no/on 没用**：它根本不重建 VO（`player/video.c` 的 reinit 只在 `video_out` 为 NULL 时才建新 VO；uninit 只拆解码器/滤镜链，注释写明不释放 VO；同尺寸参数跳过 `vo_reconfig2`）——视频回来还是老尺寸，这就是“视频在但一半”。fix16/17 的 vid 切换本轮已整段删掉。
3. **detach/attach 冻画面**：fix12 已证明，解码器握着 surface，重挂就死画面。

真正能强制 VO 重算的运行时调用是切 **`vo` 属性**：`vo` 选项带 UPDATE_VO 标志，处理器调 `uninit_video_out`（vo_destroy，video_out=NULL），随后 `reinit_video_chain` 建全新 VO；新 VO 的 `android_init` 把 buffer 几何重置为窗口当前尺寸并新建对应尺寸的 EGL surface，选项缓存从核心配置继承已设好的 `android-surface-size`。这正是官方 mpv-android 在 surface 销毁/重建时做的事（surfaceDestroyed：vo=null + detach；surfaceCreated：attach + 恢复 vo）——小窗里 surface 只改尺寸不销毁，所以那个循环从不触发；这里用 vo 切换模拟它，但**全程不 detach、不 attach surface**。

## 具体做法

- 删掉 fix16/17 的 vid 重建整套逻辑（轨号保存、500ms 确认、check2/check3）。
- 新增 `switchVoForPip(w, h)`，复用原来的小窗触发点（surfaceChanged 尺寸变化时、进小窗 500ms 稳定后）和节流（每种尺寸一次、800ms 间隔、进小窗重置、纯音频跳过）：
  1. 调用点先 `setMpvSurfaceSize(WxH)`（顺序关键：尺寸先行），再进切换；先读回 `android-surface-size` + `dwidth/dheight` 打 `pip surface-size check`（VO 没跟上才继续）。
  2. 记下当前 vo 值（一般是 gpu，读不到回落 gpu），`vo` → `null`，打 `pip vo switch off vo=<原值>`。
  3. 300ms 后先读 `dwidth/dheight` 确认 VO 已销毁（应为 null，打 `pip vo switch confirmed off`），再 `vo` → 原值，打 `pip vo switch on vo=<原值>`。
  4. 1200ms 后读回属性 + `dwidth/dheight`，打 `pip vo switch check set=.. dw=.. dh=.. want=WxH`——这就是最终结论：dw/dh 等于 want 说明新 VO 跟上了小窗尺寸；还是视频尺寸说明切换没生效；null 说明视频链没回来。
- （B）只加诊断不改行为：确认 `onDestroy()` 本来就调 `destroyMpv()`，补一行 `native mpvplayer onDestroy destroyMpv called` 日志，方便定“关小窗后声音还在”到底走没走到销毁。

## 代价

VO + 解码器完整重建，进小窗时画面黑约 1-3 秒（fix17 日志已证明链重建要 1 秒以上）；音频链不动；不碰 surface。

## 验收

1. 进小窗：视频铺满整个小窗，不是一半/三分之二。
2. 还是一半：贴 `pip vo switch` 的 off / confirmed off / on / check 四行 + `surface-size check` 行。
3. 点小窗右上角 X 关闭：声音立刻停；如果还响，贴关闭前后的日志，尤其 `onDestroy` 行。
4. 正常退小窗（点小窗回全屏）：画面回来，全屏正常。
5. 全屏 / 切集 / 比例按钮 / 切源 / 后台播放不受影响。

## 推送

```
cd Android-WebMonkey
unzip -o webmonkey-phase11-fix19.zip
git add -A
git commit -m "phase11 fix19: pip vo null->gpu switch to force VO resize (researched)"
git push
```
