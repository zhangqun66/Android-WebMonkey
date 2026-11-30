# Phase 11 fix11：小窗只剩画面下半截 + 简介 HTML 标签

基底：fix10（run #57 已绿）。只改三个文件：

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java`
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderDetailActivity.java`
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHelper.java`

fix10 的 padding 清理、aspect-fit、全屏/小窗逻辑一个字没动（只在小窗分支里绕过它）。

## 一、根因（截图定量 + 读代码）

用户截图 `1000163935_0_dbvf.jpg`（921x2048，1080x2400 的屏等比缩放）逐像素量过：

- 小窗 x 383..875、y 约 991..1286（宽 492、高 295，比例 1.67，接近 16:9）。
- 画面只在小窗下半截：y 约 1135..1286（高约 151，不到窗口一半）；上半截 y 991..1135 是均匀的 (26,27,32) 纯色——采样 1042 个点，1025 个一模一样、总共只有 6 种颜色，**是实色 view/surface 区，不是视频内容**（视频区同法采样有 469 种颜色）。下面详情页的简介同时露着原始 HTML：`<p>&nbsp;一个虔诚的…`。
- 代码里的根因在 `layoutSurfaceToVideoAspect()`（fix9 加的）：它按 `videoBox.getWidth()/getHeight()` 给 SurfaceView 算固定像素尺寸。进小窗时窗口尺寸是系统随后才改的，`surfaceChanged` / `videoBox.post()` 的回调可能拿到进小窗前的旧 videoBox 尺寸（fix9/fix10 的注释自己也承认这条路存在“回调跑在重布局之前、拿到旧尺寸”的竞态），surface 就被定成旧尺寸的固定像素、再也不跟着小窗变——窗口一缩，画面只剩下一半。老播放页（`SpiderPlayerActivity`）进小窗只藏控制条、不动 surface 尺寸，没这毛病。
- 同一条路上还有第二个确认的毛病：`applyFullscreenLayout()` 里退全屏那支无条件把详情区和控制条重新显示（`detailScroll.setVisibility(VISIBLE)` + `showControls()`，只有 fits 恢复有 `!inPip` 保护）。manifest 声明了 `orientation|screenSize`，进小窗本身就是一次尺寸变化，会走 `onConfigurationChanged` → 这里——回调顺序随系统而定，详情区和控制条随时可能在小窗里重新冒出来，把画面顶掉/盖住。
- 坦白说：单凭一张截图算不出 surface 当时到底被定成了哪个旧尺寸（居中还是贴底差几十像素），所以这次不赌具体数字——**把小窗里固定像素算尺寸这条路整个绕掉**，下面验收 + 新增的日志行会验证。

## 二、改了什么（四处）

1. **`layoutSurfaceToVideoAspect()`（核心修法）**：`inPip` 时直接把 SurfaceView 改回 `MATCH_PARENT x MATCH_PARENT`、居中，不再算固定像素。小窗根本不需要这套算术：`enterPip()` 已经按视频比例定了小窗窗口比例，surface 跟着 `videoBox` 走就行，MPV 的 `keepaspect=yes` 会在 surface 里自己留黑边、绝不拉伸。改动时打一条日志：`native mpvplayer pip surface match_parent box=WxH video=WxH`。正常/全屏模式还走原来的 aspect-fit，一点没动。
2. **`onPictureInPictureModeChanged()`（第二道保险）**：进小窗后 500ms 再调一次 `layoutSurfaceToVideoAspect()`，等系统把窗口尺寸改完、按最终尺寸算（小窗里直接回 `MATCH_PARENT`，重复调无害；surface 尺寸变了 `surfaceChanged` 也会再算一次）。
3. **`applyFullscreenLayout()`**：退全屏那支的 `detailScroll` 显示 + `showControls()` 也包进 `!inPip` 判断里，小窗里保持隐藏；出小窗时由 `onPictureInPictureModeChanged` 恢复，不丢状态。
4. **简介去 HTML 标签**：`SpiderHelper` 新增 `stripHtml()`（`<br>`/`</p>`/`</div>`/`</li>` 先换行、再去所有标签、再解 `&nbsp; &amp; &lt; &gt; &quot; &#39;` 和数字实体 `&#123;`/`&#x1F;`、最后折叠空白；没标签的纯文本原样返回；纯字符串处理，不用 `android.text.Html`）；`SpiderDetailActivity.render()` 和播放页 `renderDescInfo()` 两处显示简介的地方都改成 `SpiderHelper.stripHtml(...)`。全仓查过，`vod_content` 只在这两处显示。

## 三、验证

- javalang：spider 目录 20 个 `.java` 全过，0 failures。
- 禁用项：0 androidx、0 lambda（`->`）、0 宿主 `package com.github.catvod.spider`。
- diff vs fix10：正好 3 个文件（上面列的），无新增 import。
- 逻辑验算：示例 `"<p>&nbsp;一个虔诚的…</p>"` → 去标签解实体后是 `"一个虔诚的…"`；多段 `"<p>第一段</p><p>第二段</p>"` → `"第一段\n第二段"`，不粘在一起。

## 四、push

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix11.zip; git add -A; git commit -m "phase11 fix11: PiP match_parent surface + strip HTML in synopsis"; git push
```

覆盖安装，别卸载。

## 五、验收

- 小窗：进小窗画面铺满整个小窗、比例正常，上半截不再是纯色区；进出小窗、旋转、换集都不变形、不从头重播；出小窗详情区和控制条恢复正常。
- 简介：详情页和播放页的简介都不再显示 `<p>`、`&nbsp;` 这类标签/实体，纯文本简介原样显示。
- 如果小窗还是只有一半：贴 logcat 里 `native mpvplayer pip surface match_parent` 那行（带 box 和 video 尺寸），再往下查——这次修法之后它应该只出现一次、尺寸就是小窗尺寸。
