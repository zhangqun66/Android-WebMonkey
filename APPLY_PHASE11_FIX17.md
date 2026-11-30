# Phase 11 fix17：小窗 vid 重建做扎实 + 重建后补设尺寸读 check3

只改一个文件：`SpiderMpvPlayerActivity.java`（加本说明）。

## 背景

fix16 的日志是决定性证据（2026-11-30 20:11，三次小窗会话都一样）：

```
pip surface-size check set=575x347 dw=1930 dh=1158 want=575x347
pip vid reinit off
pip vid reinit on
pip surface-size check2 dw=null dh=null
```

- 属性读回是对的（set=575x347），但 VO 的 dwidth/dheight 还是视频尺寸
  （1930x1158）而不是小窗尺寸（575x347）——reconfig 根本没跑，属性
  设了也没用。
- vid 切 no/on 都跑了，而且 off 之后立刻读到 dw/dh 为 null，证明视频
  链确实被拆掉了。但小窗画面还是一半。
- check2 读得太早（刚把 vid 开回来、视频链还没建好），读了个 null，
  对最终状态什么也证明不了。

所以问题不在“vid 没切”，而在“切回来之后到底发生了什么”不知道。
fix17 把这一段做扎实，拿到最终结论。

## 改了什么（只在 `checkSurfaceSizeAndMaybeReinit` 里）

1. **关之前先记轨号**：`mpv.getPropertyInt("vid")` 读当前视频轨号
   （读不到或 <= 0 就回落到 "auto"），恢复时按原轨号开，不用 auto
   乱选。日志行带上轨号：`pip vid reinit off track=<id>` /
   `pip vid reinit on track=<id>`。
2. **等 500ms 确认拆干净再开**：关 vid 后等 500ms，先读一次 dwidth/
   dheight 打 `pip vid reinit confirmed off dw=.. dh=..`（应为 null，
   证明链拆掉了），确认之后再按原轨号把视频开回来。
3. **开回来 1200ms 后再设一次尺寸并读 check3**：VO 重建时可能丢了
   `android-surface-size` 选项值，这里按当前 surface 的实时尺寸
   （`surfaceView.getWidth()/getHeight()`）补设一次，再读回属性 +
   dwidth/dheight，打 `pip surface-size check3 set=.. dw=.. dh=..
   want=WxH`。check3 就是最终结论：有数字 = 视频链回来了（和 want
   对比就知道 VO 这次跟上没有）；null = 视频链没回来。
4. 其余不动：check/check2 日志原样保留；每种尺寸只做一次
   （`lastVidReinitW/H`）、两次尝试至少隔 800ms、进小窗重置、纯音频
   跳过，全部保留；全程不 detach、不 attach surface（fix12 证明那会
   把画面弄死）；onStop / 出小窗 finishing 销毁 / onPause / onDestroy
   （fix16 的 B 部分）一字未动——本次日志里那部分行为本来就是对的
   （onStop 在小窗里正确没暂停，正常出小窗 finishing=false）。

## 验收

1. 进小窗：画面铺满整个小窗，不是一半/三分之二。
2. 还是一半：贴 `surface-size check`、`check2`、`check3` 三行，并说
   一句小窗里是“有画面但只有一半”还是“全黑没画面”。
   - check3 有数字且等于 want，但画面还是一半 → VO 尺寸对了但渲染
     还是旧的，下一轮换方向查。
   - check3 还是 null → 视频链重建后没回来，下一轮查重建失败的原因。
3. 点小窗 X 关闭：声音立刻停。
4. 正常退出小窗：画面回来，正常。
5. 全屏 / 切集 / 比例按钮 / 切源 / 后台播放：不受影响。
