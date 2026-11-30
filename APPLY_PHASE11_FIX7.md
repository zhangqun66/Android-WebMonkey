# APPLY — Phase 11 fix7：搜索变真分类 tab + 筛选颜色 + 小窗去“影视”文字

底：phase11-fix6 暂存。只改 5 个文件（见下）。解压覆盖后按老规矩提交：

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix7.zip; git add -A; git commit -m "phase11 fix7: search tab + filter colors + pip label"; git push
```

## A. 搜索变成真正的分类 tab（照模板 ExperimentUiTemplate_2_zond.java）

模板依据：模板第 178 行分类条末尾有 id 为 chip-__search__ 的搜索 chip
（.search-cat：蓝字 #1E88E5 + 30% 蓝边；active 时蓝底白字）；第 475 行
clickSearchChip：有词直接搜，没词切到 t='__search__' 伪分类（清空列表、
显示“在顶部输入关键词检索「源名」”空态）；第 474 行 doSearch：t='__search__'、
清筛选、结果替换列表、不再翻页。

现状问题：我们的 renderChips 也在末尾加了“🔍 搜索”chip，但它不是真 tab——
点它（没词时）只让输入框拿焦点，不切 tab、不高亮、不换内容；
renderChipsSelected 只处理 i < cats.size() 的子项，搜索 chip 永远得不到
选中态；scrollChipIntoView 在 cats 里找不到 __search__ 就直接 return；
doSearch 藏起整个分类条。

改动（只改 `SpiderHomeActivity.java`）：

- 新增常量 `SEARCH_TID = "__search__"`，字段 `searchPrevTid` /
  `searchPrevTidName`（进搜索前存的上一个真实分类，退出搜索时恢复）。
- 新增 `enterSearchTab()`：已在 __search__ 时直接 return；存恢复位；置
  currentTid = "__search__"、currentTidName = "搜索"；page = 1、noMore = true
  （空态不翻页）；extend.clear()（照模板 doSearch 清筛选）；videos.clear()；
  空态文字“在顶部输入关键词检索「源名」”（源名取 currentSite 的 name，
  没有用 key，没有源就空着）；renderChipsSelected / scrollChipIntoView /
  updateFilterFab / updateMoreButton。**不**动 searchMode（空态 tab 不是
  搜索结果模式），**不**调 loadCategory（__search__ 不是蜘蛛分类）。
- renderChips 里搜索 chip 的点击：etSearch 有词 → doSearch()；没词 →
  enterSearchTab() 再让 etSearch 拿焦点弹键盘（原来那段 requestFocus +
  showSoftInput 保留）。
- doSearch() 开头（searchMode = true 之前）：currentTid 不是 __search__
  时才存 searchPrevTid；然后置 currentTid = __search__、currentTidName =
  "搜索"；其余原样（藏分类条、显示 searchBar 保留；搜完空列表仍显示原来的
  “没有找到相关内容”）。
- exitSearchMode()：取 searchPrevTid（没有就用 currentTid），清掉恢复位，
  exitSearchModeUi()，tid 有效且不是 __search__ 时 loadCategory(tid, name, true)，
  否则 loadHome()。
- openFolder()：压栈用 searchPrevTid（有的话），否则 currentTid——搜索结果
  里点文件夹，返回栈里不能是 __search__。
- renderChipsSelected()：i < cats.size() 的照旧；再单独处理最后一个子项
  （搜索 chip）：currentTid 是 __search__ 时背景实心 0xFF1E88E5 圆角、字白色
  加粗；不是时恢复蓝字 + 蓝边（0x4D1E88E5）。
- scrollChipIntoView()：currentTid 是 __search__ 时 idx = 最后一个子项，
  否则按原来在 cats 里找。
- 回到真实分类时清恢复位：renderChips 分类 chip 的 onClick 开头、以及
  loadCategory 的 `if (reset)` 块开头，各加两行置 null。
- 额外防护（超出原定清单，见下“注意”）：loadHome 完成时 currentTid 是
  __search__（比如同源重选）当成没分类、回第一个真实分类；exitSearchMode
  里 tid 是 __search__ 时走 loadHome()。__search__ 绝不能发给蜘蛛。

其余不动：SiteApi、搜索请求本身、“全部分类”抽屉。

## B. 筛选颜色改清楚（照模板的 .filter-opt / .filter-fab）

模板依据：.filter-opt 未选中是文字主色 + pill 底 + 1px 顶边色边框；
.filter-opt.active 是 accent 底 + accentText 字 + 加粗 + accent 边；
.filter-fab 是 accent 底 + accentText 字 + 1.5px rgba(255,255,255,0.6)
白边 + 阴影。

现状问题：筛选抽屉选中项没加粗（模板有的加粗我们漏了）；未选中项边框用
theme.border，purewhite 下只有 8% 黑，几乎看不见，选项像飘在白底上的散字。

改动：

- `SpiderSheet.java` showFilterSheet chip 循环：选中时 chipOn 背景 +
  accentText 字，再加 `setTypeface(DEFAULT_BOLD)`；未选中时背景改成
  `roundedStroke(activity, t.pillBg, (t.accent & 0x00FFFFFF) | 0x4D000000, 16)`
  （accent 色 30% 透明边框，和搜索 chip 的蓝边做法一致，亮暗主题都看得见），
  字色保持 t.text。chips 每次新建，默认不粗体，不用额外处理。
- `SpiderHomeActivity.java` applyTheme 里“筛”悬浮按钮背景：
  `rounded(this, theme.accent, 24)` → `roundedStroke(this, theme.accent, 0x99FFFFFF, 24)`
  （accent 底 + 60% 白边，照模板 .filter-fab），字色白色不变。
- 其余不动：分组标题 accent 加粗、标题“影视筛选”、重置按钮都不动。

## C. 小窗去掉“影视”文字

根因：SpiderMpvPlayerActivity 在 AndroidManifest 里 android:label="影视"
且 supportsPictureInPicture="true"；部分国产 ROM 的小窗会在窗体上显示
Activity 的 label，就是用户看到的“影视”二字。播放页自己的顶栏标题是片名
（updateTitle，只改 tvTitle 这个 TextView，不碰 Activity 标题），小窗时
顶栏已隐藏，布局里没有任何“影视”文字；通知栏的“影视后台播放”是后台播放
通知，和小窗无关，没动它。

改动：

- `AndroidManifest.xml`：SpiderMpvPlayerActivity 和 SpiderPlayerActivity
  （两个都带 supportsPictureInPicture="true" 且 label 都是“影视”）的
  android:label 改成 ""。SpiderWebPlayerActivity 没有小窗支持，没动；
  SpiderHomeActivity / SpiderDetailActivity 的 label 没动。
- `SpiderMpvPlayerActivity.java` / `SpiderPlayerActivity.java`：onCreate
  开头（super.onCreate 之后）各加 `setTitle("");`，运行时标题也清掉，
  防止按运行时标题显示的 ROM 仍有字。已核对：两处的 updateTitle /
  updateTitleViews 只改顶栏 TextView，不会把 Activity 标题改回来。
- 其余不动：通知、顶栏标题逻辑都没动。

## 改动文件（diff vs fix6 暂存，正好 5 个）

- android-studio-project/WebMonkey/src/main/AndroidManifest.xml
  （2 行 label 改空）
- android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHomeActivity.java
  （A 全部 + B.2；约 +110 行）
- android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSheet.java
  （B.1；约 +10 行）
- android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
  （C.2；+3 行）
- android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderPlayerActivity.java
  （C.2；+3 行）

## 验证

- javalang：4 个改动的 .java 文件全部解析通过，0 failures。
- 禁用项：0 androidx、0 lambda（`->` 全文件 0 命中）、0 宿主
  `package com.github.catvod.spider` import。
- AndroidManifest.xml：python xml 解析通过；Home/Detail/WebPlayer 的 label
  仍是“影视”，只有两个小窗播放页改成 ""。
- unzip -t 干净。
- 未做全量编译（暂存是增量副本），以 Actions 编译为准。

## 注意（多做的一点防护）

原定清单里没写，但读代码时发现一个口子：loadHome 完成时如果当前停在
搜索 tab（比如在搜索 tab 里重选了同一个源），旧代码会把 currentTid =
"__search__" 原样传给 loadCategory 发给蜘蛛。已在 loadHome 完成处和
exitSearchMode 里各加了一行守卫，__search__ 一律当成没分类处理（回第一
个真实分类 / loadHome）。其余逻辑没动。

## 验收

1. 分类条拉到最右点“🔍 搜索”：chip 变蓝底白字加粗选中态，内容区清空，
   显示“在顶部输入关键词检索「源名」”；输入词回车搜完，点“返回”回到进
   搜索前那个分类（不是第一个分类）；搜索结果里点文件夹、按返回，回到
   搜索结果而不是空白。
2. 点“筛”开筛选抽屉：选中的那项加粗、底是 accent 色；没选中的每项都有
   一圈看得见的边框（purewhite 下也能看清）；“筛”悬浮按钮多了一圈白边。
3. 播一个视频进小窗：窗体上没有“影视”二字；退回全屏/正常页，顶栏片名、
   后台播放通知都和原来一样。
