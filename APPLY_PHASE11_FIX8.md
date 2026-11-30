# APPLY — Phase 11 fix8：播放界面重排 + 源选择器滚到当前源

## 怎么用（覆盖安装，别卸载）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase11-fix8.zip
git add -A
git commit -m "phase11 fix8: player order + picker scroll to current"
git push
```

等 Actions 变绿后下载唯一的 `apk` 产物，覆盖安装。

## 底

以 `webmonkey-phase11-fix7` 暂存为底（已含 fix7 的搜索 tab、筛选颜色、小窗 label），只改下面两个文件。

## A. 播放界面重排（SpiderMpvPlayerActivity.java）

原来详情区顺序：选集网格 → 线路 → 简介 → 信息（地区/年份/导演/演员）。
现在顺序：**播放器 → 信息 → 线路 → 选集 → 简介**。

- `buildDetailSections()`：四个区先建好，最后统一按新顺序 `detailInner.addView`：infoSection → 分隔线 → srcSection → 分隔线 → epsSection → 分隔线 → descSection。infoSection 原来的顶部 padding（8dp）保留。
- 选集从流式多行网格改成横向滚动行：`epsSection` 里是 `HorizontalScrollView`（滚动条关掉）+ 横向 `epsRow`；剧集 Button 的样式、当前集高亮、点哪集 `playEpisode(idx)` 全保留；`epsTitle` 还是“选集 (N)”。
- 选集行尾部加一个“全部”按钮（和剧集按钮同高同字号，accent 色边框 + accent 色字），点它调现成的 `SpiderSheet.showEpisodesSheet(this, theme, eps, epIndex, listener)` 打开全集抽屉（抽屉本身会定位到当前集，点哪集跳哪集）。
- 选集行渲染完后滚到当前集可见：`epsScroll.post(...)` 里取 `epsRow.getChildAt(epIndex)`，只在它落在可视区外面时 `smoothScrollTo` 刚好滚到可见；epIndex 越界时不滚。
- 线路区、简介区、信息区的填充逻辑（`renderSrcRow` / `renderDescInfo`）没动；全屏/小窗时 `detailScroll` 的显隐逻辑没动；控制条、设置弹窗没动。
- 删掉了只给旧网格用的 `addFlowButtons` / `newFlowRow`（本文件里没有别的调用点了）。

## B. 源选择器打开时滚到当前源（SpiderSheet.java 的 showSourcePicker）

原来：列表项会算 `isCurrent`（当前源 accent 边框 + accent 字 + ✓），但打开弹窗后不滚动，Py 源一多当前源在下面得自己翻。模板打开源弹窗和切 tab 时都会 scrollIntoView 到当前项。

- 加 `currentItem[0]`：每次 `refresh` 重建列表前置 null，建到 `isCurrent` 的那项时记下来。
- `d.show()` 之后 `listScroll.post(scrollToCurrent)`：用文件末尾现成的 `scrollIntoView(listScroll, currentItem[0])` 滚过去；当前项为空（被搜索滤掉 / 被排除）时不滚。
- 切 4 个 tab（线路一级/二级、Py、Js、采集源）时：tab 点击处理调 `refresh` 之后同样 `listScroll.post(scrollToCurrent)`。
- 搜索框输字触发的 `refresh` 不滚（搜的时候当前项可能已被滤掉）；单源开关、全部选中触发的 `refresh` 也不滚（别打断正在点的那行）。
- 没改 `isCurrent` 判断、没改筛选/排除逻辑、没改 fix7 的筛选抽屉颜色。

## 验收

1. 进详情页，播放器下面依次是：信息（地区/年份/导演/演员，有值才显示）→ 线路 → 选集横排 → 简介。
2. 选集横着滑，当前集高亮可见；点行尾“全部”弹出全集抽屉，定位到当前集，点哪集跳哪集。
3. 打开源选择器（点顶栏源药丸），Py 页直接停在当前源那行；切到 Js/采集源/线路 tab 也一样停在当前项。
4. 其余照旧（全屏/小窗、控制条、设置弹窗、筛选、搜索 tab）。

## 已知限制

- 暂存是增量副本，未全量编译，以 Actions 编译为准。
- 本包只含上面两个文件；和 fix7 不同文件（fix7 改的是 SpiderHomeActivity / SpiderSheet 筛选抽屉颜色 / manifest / 播放页 label），顺序无关，但底必须用 fix7 的暂存（已做到）。
