# Phase 6 fix2 使用说明（3 栏抽屉 + 选线路 + 源下拉 + 背景播放修）

本包在 Phase 6 fix1（commit 46cc382）的基础上改，改动分三组：

- (A) 抽屉改三栏 + 全部分类按钮只留图标
- (B) 进影视先选线路（像 TVBox 点播那样）+ 首页源下拉菜单 + py/js 演示源
- (C) 修背景播放点按就出错（央视直播流 seek 报错 -38）

播放器还是 framework MediaPlayer，没有换 ExoPlayer/media3，没有新依赖。

---

## 一、改了什么

### (A) 抽屉三栏 + 图标按钮

1. **全部分类按钮只剩 ☰ 图标**（`activity_spider_home.xml`）：分类栏末尾的按钮文字去掉，只留 ☰，点开还是分类抽屉。
2. **分类抽屉 3 栏固定格**（`SpiderSheet.java`）：每格等宽 `(屏宽 - 两边留白 - 间距) / 3`，一行 3 个，文字单行、超长截断，选中态保持主题色。69 个分类排 23 行，抽屉里可上下滑。
3. **主题抽屉 3 栏固定格**（`SpiderSheet.java`）：每格一个色点 + 小字名字（单行截断），当前主题高亮。11 款排 4 行（3+3+3+2）。排版模式那 5 项保持原来的整行列表不动。
4. 选集抽屉不动。抽屉 show() 后重设 window 属性（宽=屏宽、高封顶 70%）的收尾保持。

### (B) 选线路 + 源下拉菜单

5. **点菜单「影视」先弹“选择线路”窗口**（`BrowserActivity_Base.java` + 新文件 `SpiderLine.java` + `SpiderSheet.showLineSheet()`）：
   - 第一项永远是 **内置线路**（assets/spider-config.json：央视 + PY演示 + JS演示）；
   - 再扫描手机上 `/storage/emulated/0/lz/` 和 `/storage/emulated/0/Download/` 两个目录里的 `*.json` 文件列出来（文件名即线路名）；
   - 再加一项 **输入配置链接…**（点开一个输入框 + 确定，填 http(s) 链接去下载 JSON）。
   - 选完再进首页加载该线路的全部站点。上次选的线路记在 SharedPreferences `"spider_ui"` 的 `"line"` 字段（`builtin` | `file:<路径>` | `url:<链接>`），下次进影视默认选中上次那条，但窗口还是会弹出来让用户确认/切换。
6. **SpiderConfig 支持从文件和链接加载**（`SpiderConfig.java` 新增 `loadFromFile(path)` / `loadFromUrl(url)`，链接用 HttpURLConnection 在后台线程下载，超时 10 秒；失败 Toast + 回落内置线路）。换线路后建一个新的 SiteApi 交给 `SpiderHelper.setApi()`，新 SiteApi 自带全新的 spider 缓存，旧站点的 spider 实例跟着旧 SiteApi 一起丢掉，不会再用旧配置的数据。线路配置里没写 `spider`（jar 路径）时，沿用内置配置的 jar 路径。
7. **首页站点 tab 改成下拉菜单**（`SpiderHomeActivity.java` + `activity_spider_home.xml`）：原来显示“央视”的位置改成一个下拉选择器（当前站点名 + ▼ 箭头），点开列出当前线路里的全部站点，点一个就切换站点并加载它的首页分类。站点只有一个时下拉里也只有一项，不报错。分类 chips、搜索、排版、主题按钮全部保持。

### (B) py/js 演示源（核实过才加）

8. 先读了 `~/workspace/sojar_review/` 里的 `PyExternalSpider.java` / `JsExternalSpider.java` / `PY.java` / `JS.java` 核实：
   - **py 源**：jar 里的 `PyExternalSpider.init(context, extend)`，extend 是手机上 `.py` 文件的路径（默认 `/storage/emulated/0/lz/py/sy/apple.py`），或 JSON `{"path","extend","proxy","timeout"}`。`.py` 文件要定义 `Spider` 类，方法名：`init(cfg)`、`homeContent(filter)`、`homeVideoContent()`、`categoryContent(tid, pg, filter, extend)`、`detailContent(ids)`、`searchContent(key, quick[, pg])`、`playerContent(flag, id, vipFlags)`；返回 dict/list 由宿主 json 序列化，str 原样返回。走 Chaquopy（第 2 期已接）。
   - **js 源**：`JsExternalSpider.init(context, extend)`，extend 是手机上 `.js` 文件的路径（默认 `/storage/emulated/0/lz/js/独播库.js`）。`.js` 文件要导出 `__JS_SPIDER__`（标准 TVBox JS 源对象），方法名：`init`、`home`、`homeVod`、`category`、`detail`、`search`、`play`；返回 JSON 字符串。走 QuickJS（第 2 期已接）。
   - 两个都加了：内置线路 `spider-config.json` 里新增 **PY演示**（`csp_PyExternalSpider`，ext=`/storage/emulated/0/lz/py/demo.py`）和 **JS演示**（`csp_JsExternalSpider`，ext=`/storage/emulated/0/lz/js/demo.js`）。演示文件在包里的 `spider-demo/demo.py`、`spider-demo/demo.js`，全部返回静态演示数据（5 个央视栏目、每栏 3 个节目、播放地址是 Mux 公开 HLS 测试流），方法签名和返回格式按上面核实的契约写，本地用 python3 / node 按宿主实际调用的参数形状调过一遍（home/category/detail/search/play 全部通过）。**不是真实站点，只用来验证 py/js 通路。**
   - **装之前要先把两个文件拷到手机上**（否则源会报“PY加载失败”/“JS加载失败”，首页会显示一个报错栏目，不会闪退）：
     ```
     cp spider-demo/demo.py /storage/emulated/0/lz/py/demo.py
     cp spider-demo/demo.js /storage/emulated/0/lz/js/demo.js
     ```
     也可以直接在 Termux 里：`unzip -o ~/webmonkey-phase6-fix2.zip` 后，从解压出的 `spider-demo/` 目录拷。
   - 注意：jar 里 `csp_PyExternalSpider` / `csp_JsExternalSpider` 这两个类是否在用户手里的 sojar.jar 新版里，本地无法验证（机器上没有 jar 的副本）；源码里有这两个类。如果下拉菜单里切到 PY演示/JS演示后首页报错，日志（Download/spider-debug.txt）会写明原因。

### (C) 背景播放点按出错（21:07 日志的诊断）

9. **Service 的 onPrepared 改成先播后 seek**（`SpiderPlaybackService.java`）：原来是 `if (pos > 0) mp.seekTo(pos); mp.start();`——无条件先 seek 再播。央视这条 HLS 表现得像直播/不可 seek 的流，seek 一调就报 `-38`（非法操作），prepared 被置回 false、交接失败。现在是先 `mp.start()`，再取 `getDuration()`：只有 `pos > 0 且 dur > 0 且 pos < dur` 时才 `seekTo(pos)`，否则跳过 seek、从直播沿接着播；日志记 `native bgplayer prepared dur=... seek=skipped|done`。
10. **Service 的 onError 多记一行时长**（`SpiderPlaybackService.java`）：`native bgplayer error what=.. extra=.. dur=..`，以后再出问题能一眼看出是不是直播流。
11. **交接失败后本地兜底续播**（`SpiderPlayerActivity.java`）：失败/超时分支里 `cleanupBgServiceOnly()` 之后加检查——本地播放器还活着（prepared 且没在播）就调一次 `player.start()`（记日志 `native player local resume after failed handover`）；本地已经 error 掉了（prepared==false）就别碰它，留着报错框和外部播放器按钮。
12. 全屏：21:07:22 的日志里全屏切换是通的（toggle orient=1 → configChanged orient=2），所以如果全屏还是觉得不对，请描述具体现象（比如画面被裁、按钮不见、横屏后黑屏），不要只说“全屏有问题”。

---

## 二、安装（Termux 里）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix2.zip
git add -A
git commit -m "phase6 fix2: 3-col sheets + line select + site dropdown"
git push
```

然后去 GitHub Actions 看新跑出来的 run（绿了再装）。装 APK 时**直接覆盖安装，不要先卸载**（卸载会把“所有文件访问”权限清掉）。

演示源文件（装之前拷到手机上，见上面第 8 条）：

```bash
mkdir -p /storage/emulated/0/lz/py /storage/emulated/0/lz/js
cp spider-demo/demo.py /storage/emulated/0/lz/py/demo.py
cp spider-demo/demo.js /storage/emulated/0/lz/js/demo.js
```

（`spider-demo/` 在 zip 解压出来的根目录；如果在 Termux 里解压到了 `~/webmonkey`，路径就是 `~/webmonkey/spider-demo/`。）

---

## 三、验收步骤

1. 首页分类栏末尾的按钮只剩 **☰** 图标（没有“全部分类”四个字），点它弹出分类抽屉。
2. 分类抽屉是 **3 栏等宽**（一行 3 个，69 个分类排 23 行，抽屉里可滑），选中态是主题色。
3. 主题抽屉是 **3 栏**（色点 + 小字名字，11 款排 4 行），当前主题高亮；排版模式 5 项还是整行列表。
4. 点菜单「影视」先弹 **选择线路** 窗口：第一项“内置线路”，能选中进首页。
5. 首页原来“央视”的位置是 **下拉菜单**（“央视 ▼”），点开列出 央视 / PY演示 / JS演示，点一个切一个站，分类跟着换。
6. **py/js 源**：先按上面把 demo.py / demo.js 拷到手机上，再进首页下拉切到 PY演示、JS演示：首页应出现 5 个央视栏目，点一个栏目出 3 个演示节目，点节目进详情，点播放能出 Mux 测试流的画面/声音（证明 py/js 通路是通的）。
7. **背景播放**：播央视频道时点“后台播放”，应该继续出声、不报错（直播流从沿接着播）；播一个有明确总时长的点播节目时点“后台播放”，应该从断点续播。

---

## 四、已知限制

- 线路文件扫描依赖“所有文件访问”权限：没给权限时 `/lz/` 和 `Download/` 扫不到，只显示内置项；权限在 设置 → 特殊应用权限 → 所有文件访问 里开。
- 配置链接下载失败（超时 10 秒 / 404 / 不是 JSON）时 Toast 提示并回落内置线路，不会闪退。
- 线路 JSON 里没写 `spider`（jar 路径）时，沿用内置配置的 jar 路径。
- py/js 演示源是静态演示数据，不是真实站点；播放地址是 Mux 公开测试流。真实的 py/js 源文件要用户自己提供（放到 `/storage/emulated/0/lz/py/`、`/storage/emulated/0/lz/js/`，再写一条线路 JSON 或改内置配置的 ext）。
- 换线路、切源、后台播放的关键步骤都写进了 `Download/spider-debug.txt`（`native line ...` / `native home site popup ...` / `native bgplayer ...`），出问题先贴这个文件。
- 本包没有改播放器（还是 MediaPlayer），没有加依赖，没有碰 media3/ExoPlayer。
