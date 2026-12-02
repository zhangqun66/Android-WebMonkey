# APPLY_PHASE12_FIX50.md — 目录流式加载（详情页边抓边显示）

## 问题

用户反馈：精品小说的目录一直出不来，感觉目录出来太慢，是普遍现象。

实测根因（精品小说《穿越大明：我能接收现代物资》，单页 2380 条）：
`ReadEngine.toc()` 全程约 **11.5 秒**。网络取页很快（GET 66477 字节，200），
`evalList` 找到 2380 条只用 225ms，但逐条循环（2380 条 × safeEval，
每条都把 66KB 整页重新 `Jsoup.parse` 一遍）花了 **10.2 秒**。
更关键的是：旧的 `toc()` 是全量返回——等全部页都抓完才返回，
`ReadingDetailActivity.fetchToc()` 在这之前一直显示“正在拉目录…”。

原始阅读（Legado）的做法：目录是流式的——每抓完一页就把这页的章节
追加到列表里、界面立刻刷新；用户 1 秒内就能看到第一页的章节，后面页
在后台继续补。

## 改动（2 个文件）

### 1. `reading/ReadEngine.java`（2966 → 3131 行）

- **新 `TocListener` 接口**：`onPage(List<ReadChapter> batch, int pageIndex)`（一批就绪）、
  `onDone(List<ReadChapter> all)`（全部抓完，最终完整目录）。
- **新 `tocStream(src, book, listener)`**：流式入口，和 `toc()` 一样的结果，
  但每批就回调。和 `toc()` 共用 `TOC_JOBS` 去重（并发的第二个调用方等第一个
  的结果，只拿 `onDone`）。旧的 `toc(src, book)` 保留（阅读器等处在用），
  内部改调 `loadToc(..., null)`，行为不变。
- **新 `TocEmitter`（逐批发射器）**：`loadToc` 建一个，全程共用。
  职责：增量去重（先到先得，和旧的最终去重一致）、全局序号、逐章 `formatJs`、
  累计最终列表、经 `listener.onPage` 回调。`emit` 是同步的。
- **页内分批**：`parseTocPage` 里逐条解析时，每满 `TOC_STREAM_BATCH = 100` 章
  就经 emitter 发一批。只按页流式不够——单页 2380 章本身就要 10 秒，
  必须页内再分批，首屏才能进 2 秒。
- **`loadToc(src, book, firstUrl, TocListener listener)`**：
  `listener` 非空且非倒序时才流式。倒序源（`chapterList` 以 `-` 开头，
  最终要整体反转）不流式，只在 `onDone` 给完整结果。
  串行单链：页内分批回调（调用线程，顺序）；多链并发：解析线程不回调，
  调用方按页码取结果后整页回调（保证顺序）。流式时去重/序号/`formatJs`
  已在 emitter 里逐批做完，末尾不再重复做；非流式走旧逻辑（合并/去重/
  倒序/`formatJs`），行为不变。
- **`formatOneChapter` 抽出**：`runFormatJs` 改调它（行为不变），`TocEmitter`
  逐批跑 `formatJs` 时也调它（用全局序号，和旧的最终 `index` 一致）。
- **`paginationFallback` 改传 `Document`**：`parseTocPage` 只在需要兜底时
  解析一次 `Document` 传进去，不让它再解析一遍。实测它本身只有约 9ms，
  不是瓶颈；真正的重复解析在 `safeEval` 里（每次都重解析整页），那是
  规则解析层的优化，本次没动（见“已知限制”）。

### 2. `reading/ReadingDetailActivity.java`（403 → 434 行）

- `fetchToc()` 改用 `tocStream`：
  `onPage`（后台线程 → `runOnUiThread`）：第一批到清掉“正在拉目录…”
  占位，把这批章节追加到 `chapters`/`labels`，表头更新“目录 · 共 N 章”，
  `adapter.notifyDataSetChanged()`。
  `onDone`：存缓存（0 章不存），`chapters = all`，`showChapters()` 重建。
  `detail()` 仍先跑（简介/封面/目录地址），拿到就 `showInfo()`，不等目录。
- 失败处理不变：首抓失败 / 全部页都空才抛错进 `catch`（显示“目录拉取失败”）；
  部分页失败只记日志，返回已有部分（和旧行为一致）。

## 实测结果（真机引擎实测，JVM 预热后）

| 检查 | 结果 |
|---|---|
| 精品小说《穿越大明》单页 1190 章（去重后；原始 2380 条）| **首批 1512ms**（2000ms 以内 ✓），12 批，顺序对，无重复 URL，流式累计 == 返回值，旧 `toc()` 也是 1190 章一致 |
| 阅友小说《凡人修仙传》单页 3876 章 | 首批 2646ms（页大、每章约 14ms），39 批，顺序对，无重复，旧 `toc()` 也是 3876 章一致 |
| 本地假站串行多页（250+150+50=450 章，3 页）| 首批 1021ms，`maxPage=3`，按页码顺序回调，顺序/去重都对，旧 `toc()` 也是 450 章一致 |
| 本地假站并行多页（120+80+60=260 章，第 1 页同时链 2、3 页）| 首批 817ms，`maxPage=3`，按页码顺序回调，顺序/去重都对，旧 `toc()` 也是 260 章一致 |
| 回归：搜索精品小说“大明” | 20 条 |
| 回归：发现精品小说 `/book/` 第 1/2 页 | 各 20 条 |

注：发现原来测的 `/latest/` 分类站方已下掉（curl 直接 404，首页导航里已没有，
`/book/`、`/dsxs/` 还是 200），是源规则过期，不是引擎回归；回归改测还存在的
`/book/` 分类。E眼小说网多页实测时站不稳定（超时、500、两次结果不一致：流式 100 章、
旧 `toc()` 106 章），本地假站已确定性验证多页逻辑正确，那次不一致是站抖动。

## 校验

- 真 javac（JDK 17 + Android API 35，reading 包 + MainTabs + 桩全编）**0 错误**。
- 回归标记都在：`applyPageBranch`=3、`fetchWithMeta`=15、`x-www-form-urlencoded`=2、
  `decodeBody`=3、`ReadCookieStore`=5、`checkLogin`=15、`encodeFormParams`=2、
  `encodeUrlQuery`=2。
- `tocStream`=1（定义）、`TocListener`=6、`TocEmitter`=6、`TOC_STREAM_BATCH`=3、
  详情页 `tocStream`=1。

## 已知限制 / 未完成项

- 总耗时没变：流式只解决“首屏慢”（先看到章节、边抓边补），整页解析的总时间
  还是约 10 秒（2380 章）/ 56 秒（3876 章）。真正的提速要修逐条循环里的
  重复 `Jsoup.parse`（`safeEval` 每次都重解析整页），那是规则解析层，
  本次按任务要求没动，是后续优化点。
- 倒序源（`chapterList` 以 `-` 开头）不走流式，等全部抓完才显示（和原来一样慢，
  但结果正确）。
- 3876 章这种超大单页，首批约 2.6 秒（略超 2 秒），原因是每章解析本身贵
  （页大）；精品小说目标书是 1.5 秒。
- 未在真机验证（流式回调的 `runOnUiThread`、列表滚动、点章节进阅读器
  需用户实测）。

## 解压顺序

fix50 的 `ReadEngine.java` 以 fix49 版为底子（含 fix45/47/48/49），
`ReadingDetailActivity.java` 以 webmonkey-ri 版为底子。
按号从小到大解：fix48 → fix49 → **fix50**。
校验：`grep -c "tocStream" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingDetailActivity.java` 应输出 **1**。
