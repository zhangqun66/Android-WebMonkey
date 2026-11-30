# Phase 11 — builtin 模板原生移植（不用 WebView）

把 ExperimentUiTemplate 的 builtin（“默认极速流”）Vue 单文件页完整移植成原生 XML + Java。
CSS px = Android dp 1:1 直接照抄；图标全部 Unicode；详情页、播放页、MPV 全部不动。

## 改了什么（16 个文件）

### 后端：源分组 + CMS 源（新增 2 个，改 5 个）
- **新增 `spider/SpiderSources.java`（343 行）**：五组源的后端。host = 当前线路的 sites；py = 现场扫 `/storage/emulated/0/lz/py/sy/` 下 `*.py`；js = 现场扫 `/storage/emulated/0/lz/js/` 下 `*.js`；cj = 读 `/storage/emulated/0/lz/cj.json` 的 `api_site`；xl = SpiderLine 扫到的线路文件（跳过 `cj.json` 本身）。**每次调用都重新扫磁盘，不缓存**。每个 py/js 文件就是一个源：名字 = 文件名去掉后缀，key = 绝对路径，走现有 SiteApi 的 `.py`/`.js` 路径路由（认 `api`，不是 key）。上次选中的源、排除开关存在 SharedPreferences `spider_ui`（`last_source_type/key/name`、`excluded_sites_json`）。每次扫描打日志：`native sources py scan dir=/storage/emulated/0/lz/py/sy/ count=N`（js/cj/xl 同理各一条）。
- **新增 `spider/SpiderCms.java`（181 行）**：纯 HttpURLConnection 的 CMS 源，继承移植模块自己的 `com.github.catvod.crawler.Spider`，不依赖 jar。home 原样 GET；分类 `?ac=videolist&t=&pg=`（有筛选条件加 `&f=`）；详情 `?ac=videolist&ids=`（cj.json 里 `detail` 字段不为空时用它当详情接口）；搜索 `?ac=videolist&wd=&pg=`；播放直接返回 `{"parse":0,"jx":0,"url":id}`。只支持 JSON 格式的 CMS 接口，XML 接口不在本轮范围。
- **改 `spider/Site.java`**：加 `TYPE_CMS = 100`（不用 4，用户线路里的 type 4 是别的意思）+ 无参/4 参/5 参构造器。
- **改 `spider/SiteApi.java`**：`getSpider()` 在 `type != 3` 检查前加 CMS 分支，`TYPE_CMS` 的站直接走 SpiderCms，不进 jar。
- **改 `spider/SpiderLine.java` / `spider/SpiderHelper.java`**：`applyLine()` 和 `getApi()` 的 fallback 里都调 `mergeDynamicSites(config)`，把本次扫到的 py/js/cj 站点并进当前配置（host 在前，按 key 去重），所以换线路、重启后选中的 py/js/cj 源依然找得到。

### 首页 UI（改 8 个，新增 1 个）
- **改 `spider/SpiderTheme.java`（247→301 行）**：11 个主题颜色值按模板 PRESET_THEMES 对齐：9 个彩色主题 card 由 0xD9 改成 0xC7（0.78）；purewhite card 0xF2FFFFFF、topBg 0xF0FFFFFF；新增 `inputBg`（purewhite 0.05、oled 0.45、其余 0.35）和 `running`（purewhite/oled false、其余 true）；emerald 光斑补成 5 个、cyber 补成 4 个（位置/颜色按模板 1:1）；**默认主题改成 purewhite**（原来是 oled），找不到主题时也回 purewhite；新增 `roundedTop()`（上面两个角圆角、下面直角、带边框，给抽屉顶部用）。
- **改 `spider/GlowBackgroundView.java`（65→126 行）**：running=true 的主题光斑缓慢漂移（ValueAnimator，20 秒一个来回，幅度 ±0.03，attached 才跑、detached 停）；running=false 保持静态。
- **改 `res/layout/activity_spider_home.xml`**：新顶栏（源药丸 + 搜索框/按钮 + 主题 + 关闭）；删掉“▶ 影视”品牌字、站点下拉行、栏目小标题、inline 筛选区；加筛选 FAB（48dp 圆，右 20dp，下 30dp+导航栏高）。
- **改 `res/layout/item_spider_video.xml` / `item_spider_row.xml` / `item_spider_text.xml`**：海报卡加备注渐变遮罩 + 📁 角标；list_img 改成 62dp 行、82×52 图、13sp 加粗标题 + 11sp accent 备注；list_text 改成 52dp 行、行首 ▶/📁 图标、圆角 8dp。
- **新增 `res/drawable/bg_spider_remark.xml`**：备注遮罩（透明 → 黑 85% 竖向渐变）。
- **改 `spider/SpiderSheet.java`（532→1113 行）**：主题抽屉重写（只剩排版布局 2 列网格 + 全光谱主题色系 2 列网格，模板切换那组去掉）；全部分类弹窗（65% 高、标题 + ✕、3 列 40dp 行）；新增筛选抽屉（60% 高、顶部圆角 22dp + 1.5dp accent 边）；**新增源选择弹窗 `showSourcePicker`（返回 Dialog，方便 onDestroy dismiss）**：居中卡片 92% 宽（最大 420dp）、78% 高、圆角 24dp、1.5dp accent 边；5 个 tab（宿主/Py/Js/采集源/额外线路，带各组总数）；已选源/全部源子 tab + 全部选中/取消全选；搜索框；每项有类型徽章 + 名字 + 当前源 ✓ + ⭕/✅ 开关（只切排除状态，不切源）。
- **改 `spider/SpiderHomeActivity.java`（1169→1418 行）**：顶栏（padding 上=状态栏高+6dp；源药丸点开弹窗；关闭=finish()）；分类 chip + 末尾“🔍 搜索” chip；网格左右滑切分类（dx>55dp 且横向为主）；5 种布局（poster 3 列 170dp / compact 2 列 250dp / feed 单列图 54% 屏宽 180~260dp / list_img 62dp / list_text 52dp，切布局回顶部）；推荐 tab（home 的 list 非空时最前面加“推荐”，不发网络）；筛选 FAB（只在当前分类有 filters 时显示）；源弹窗接线（每次打开先在工作线程 `scanGroups` 现场重扫再弹；选 xl 存线路后 loadHome，选别的记 pendingPick 再 loadHome；找不到已删的源回落到第一个宿主源并 Toast；首次启动按上次选中的源恢复）。旧的源下拉 PopupWindow、`renderFilters`、inline 筛选区全部删掉。loadCategory 的在途去重、burst 去重、seq 保护、文件夹栈、loadMore、搜索、详情逻辑原样保留。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-builtin-native.zip; git add -A; git commit -m "phase11: native port of builtin template"; git push
```

## 验收清单

- [ ] 默认 purewhite + poster 布局（第一次打开就是白底）；主题抽屉里 11 个主题、5 种布局都能切，切完立即生效
- [ ] 顶栏：源药丸（徽章 + 源名 + ▼）/ 搜索框 + 🔍 / 🎨 / ✕，✕ 点一下回浏览器
- [ ] 分类条：chip 选中态 accent 色；最右 ▦ 打开全部分类弹窗（65% 高，3 列）；末尾“🔍 搜索” chip
- [ ] 5 种布局都试一遍（poster 3 列 / compact 2 列 / feed 大图 / list_img 图文 / list_text 纯文字），文件夹 📁 点进去继续进子分类
- [ ] 网格左右滑动能切分类；底部“正在加载更多…”/“- 已经到底啦 -”正常
- [ ] 有筛选条件的分类右下角出现“筛” FAB，点开抽屉能选筛选、能重置
- [ ] **源选择弹窗（核心验收）**：打开就有 5 个 tab（宿主/Py/Js/采集源/额外线路，带数量）；**在 Termux 里刚放一个 .py 到 `/storage/emulated/0/lz/py/sy/`，不用重装/重启，重新打开弹窗就能在 Py tab 看见**，选它就能播；js（`/lz/js/`）和 cj.json 同理每次打开重读；cj tab 只有放了 `/lz/cj.json` 才有内容，选一个采集源能出分类和列表；xl tab 选一个线路能切过去
- [ ] 源弹窗里：已选源/全部源切换、⭕/✅ 开关、全部选中/取消全选、搜索框过滤都正常；关掉重开，排除状态还在
- [ ] 上次选中的 py 文件删掉后，打开首页不崩，自动回落到第一个宿主源并 Toast
- [ ] 其余照旧：详情页、选集/线路/简介、MPV 播放、小窗、后台、嗅探、失败框

## 已知限制

- 本轮只在暂存里做了 javalang 语法 + XML 解析检查（见下），没做全量编译：`SpiderLog`、`SpiderRuntime`、catvod 的 `Spider.java` 不在暂存副本里（它们在真实仓库里），合入后以 Actions 编译为准。
- cj 只支持 JSON 格式的 CMS 接口（`?ac=videolist` 那套），XML 格式的 CMS 接口不在本轮范围，选了会返回空列表。
- `showSourcePicker` 的返回类型是 `Dialog`（不是任务原定的 void），为的是 onDestroy 里能 dismiss，首页已按这个接线。
- 源药丸最大宽度：LinearLayout 本身没有 maxWidth，做法是源名 TextView 限 30% 屏宽，徽章 + ▼ 约占 8%，药丸总宽约 38% 屏宽。
- list_img 的副标题按模板只显示备注（11sp accent 色），原来拼的“年份 · 地区 · 备注”不再显示。
- 光晕漂移只在 running=true 的主题（9 个彩色主题）生效，幅度很小（±0.03）；purewhite/oled 保持静态。
- 图标是 Unicode 符号，极少数系统字体缺字可能显示方框。

## 本轮验证（已做）

- `diff -rq` 对 phase10-fix1：正好 16 个文件不同（13 改 + 3 新增），没有多余改动。
- javalang 检查 11 个改过/新增的 Java 文件：**全部通过，0 failures**。
- XML 解析检查 5 个文件（4 个 layout + 1 个 drawable）：**全部通过**。
- 禁用项检查：无 lambda、无 AndroidX、无 `import com.github.catvod.spider`。
- 接口对齐：后端 SpiderSources 的全部公开方法签名与 UI 的调用逐项对过，一致；主题颜色值抽查了 purewhite/emerald/cyber，与模板 PRESET_THEMES 逐值对过。
