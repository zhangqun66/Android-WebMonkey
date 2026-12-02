# APPLY_PHASE12_FIX41 — 阅读页顶部标签栏去掉“方框”

## 问题
用户截图对比：影视页的顶栏（浏览/影视/阅读）跟页面融为一体，阅读页的顶栏却像放在一个方框里，背景明显比页面浅。

## 原因（已定位）
- 影视页 `SpiderHomeActivity`：标签栏背景传 `theme.topBg`，跟下面顶栏一个色，融进去了。
- 浏览器 `BrowserActivity_Base`：同样传 `theme.topBg`。
- 阅读页 `ReadingHomeActivity`：标签栏背景传的是 `ReadTheme.CARD`（#141416，深灰），而页面底是 `ReadTheme.BG`（#080808，近黑）。标签栏是一条比页面浅的色带，放在近黑页面上，看着就是个方框。

## 改动（1 个文件，1 行）
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingHomeActivity.java`
  - `buildTabBar(...)` 的背景参数由 `ReadTheme.CARD` 改成 `ReadTheme.BG`，标签栏跟页面底同色。
  - 下面那条 1dp 分割线（`ReadTheme.BORDER` #2A2A2E）还在，照样分得清标签栏和内容。
  - 文字颜色、高亮色（亮绿 #00E676）都不动；当前页“阅读”还是绿字加粗。

## 校验
- 真 javac（JDK 17 + API 35 + 桩）：阅读包 + MainTabs，EXIT=0。
- grep：`ReadTheme.BG, ReadTheme.TEXT, ReadTheme.TEXT_SUB, ReadTheme.ACCENT` 在 ReadingHomeActivity 里应为 1；`ReadTheme.CARD, ReadTheme.TEXT` 作为 buildTabBar 参数应为 0。

## 解压
解到 `~/webmonkey`（只覆盖这 1 个文件），提交推送即可。fix40 暂缓，不用一起解。
