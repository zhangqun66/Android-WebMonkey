# Phase 11 fix6：筛选点了没反应（列表追加不是替换）

## 根因

筛选的完整链路本身是通的：parseFilters 解析首页 filters → 右下角“筛”悬浮按钮 →
showFilterSheet 底部抽屉 → 点芯片调 onFilterSelected → loadCategory →
api.categoryContent 带 extend。TVBox 同源正常，说明源的 filters 没问题。

问题在结果处理那一行（SpiderHomeActivity.java 约 971 行）：

```java
if (reset) videos.clear();
videos.addAll(list);
```

onFilterSelected / onFiltersReset 调的是 `loadCategory(tid, name, false)`，
reset=false 时不执行 videos.clear()，筛选后的第 1 页被追加到原来未筛选的
列表下面，屏幕顶上看到的还是旧内容，用户感觉就是“点了筛选没反应”。

附带一个小 bug：onFiltersReset 只清了 extend，没把 page 置回 1、noMore 置
false，翻到第 3 页后点重置会拿第 3 页当第 1 页。

## 改了什么（只改 SpiderHomeActivity.java 一个文件，+19 行，0 行删除）

1. extend 字段附近新增一次性标志 `clearListOnce`（主线程读写，和 extend 一样）。
2. onFilterSelected：extend.put 之后、loadCategory 之前加 `clearListOnce = true;`，
   加日志 `native filter select key=... value=...`。原有的 page = 1、noMore = false 保留。
3. onFiltersReset：extend.clear() 之后加 `page = 1; noMore = false; clearListOnce = true;`，
   加日志 `native filter reset`。
4. loadCategory 的 dup skip 和 burst skip 两个提前 return 之前各加
   `clearListOnce = false;`——被去重跳过的请求不能把列表清掉，标志也要消费掉，
   不然下次调用会误清。
5. loadCategory 里 `inFlightKey = reqKey;` 之后、现有的 `if (reset) {...}` 块后面加：

```java
        } else if (clearListOnce) {
            videos.clear();
            adapter.notifyDataSetChanged();
        }
        clearListOnce = false;
```

reset=true 时 extend.clear() 本来就清筛选，clearListOnce 只在 reset=false 的
筛选路径上生效。`__home__` 分支在 skip 检查之前就 return，筛按钮在推荐 tab 下
是隐藏的，走不到那里。

没改的：parseFilters、showFilterSheet、SiteApi、extendToJson 都没动；没加顶栏
按钮；没动播放器。

## 验收

1. 进一个带筛选的 py 源，点“筛”选一个条件，列表立即换成筛选后的第 1 页，
   不再是旧内容在上、新内容追加在下。
2. 点抽屉里的“重置”，回到未筛选第 1 页。
3. 翻页到第 3 页再点“重置”，回到第 1 页（不是第 3 页）。
4. 如果还不行，贴日志：有 `native sheet filter show` 说明抽屉打开了；
   有 `native filter select` 说明芯片点到了、请求发了；两行都没有是按钮没打开，
   只有前一行是列表没换。

## push

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix6.zip; git add -A; git commit -m "phase11 fix6: filter select replaces list"; git push
```

## 已知限制

暂存是增量副本，未全量编译，以 Actions 编译为准。
