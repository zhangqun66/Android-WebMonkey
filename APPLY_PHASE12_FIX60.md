# fix60：线路选择挪到浏览器菜单，影视 [线路] tab 直接列这条线路的源

## 用户反馈的问题

fix59 之后用户选了“主线路”，发现影视里只看到三条线路（主线路/备用
线路/内置线路），看不到主线路里的 40 个源：“这个 40 个源本来应该在
下拉菜单里面吧？不是就三条线路，感觉这个设计有问题。”

用户定的新方案：**线路选择放到浏览器的功能菜单（⋮）里，加一个
“选择线路”，选好之后再进影视，影视里的线路就是这 40 个源。**

## 根因（先查清楚再动手，确认用户说得对）

选了主线路后，`SpiderHomeActivity.loadHome()` 确实把 40 个源读进来了
（`applyLine()` → `sites = api.getConfig().getSites()`），首页也显示了
第一个源的内容——**配置切换本身没坏**。坏的是“看到 40 个源”的入口：

- 源弹窗的 4 个 tab 是 [线路][Py][Js][采集源]，40 个配置源所在的宿主组
  （HOST，`SpiderSources.scanGroups` 里有）**根本没有 tab**；
- [线路] tab 只列 3 条线路名；
- fix59 的一键切换又删掉了原来“点进线路看源”的二级，所以 40 个源在
  弹窗里无处可点。

也就是说 fix59 把“选线路”和“选源”混在同一个 tab 里了，线路名顶替了
源列表——设计确实是反的。

## 改了什么

### 1. 浏览器 ⋮ 菜单加“选择线路”（选线路的新家）

- `res/menu/impl_menu.xml`：`menu_share` 下面加 `menu_select_line`。
- `res/values/strings.xml`：`menu_select_line` = “选择线路”。
- `BrowserActivity_Base.java`：`onOptionsItemSelected` 加分支，点它调
  `showLinePicker()`：
  - 列表就是 lines.json 里的线路 + 内置线路，复用
    `SpiderLine.scanLocalLines()`，不另起一套读取；
  - 打开前先调新增的 `SpiderLine.refreshLocalLines()` 清一次缓存，
    改了 lines.json 不用重启 App 就能看到新线路；
  - 弹的是现成的 `SpiderSheet.showLineSheet`（第 6 期留下的选线路抽屉，
    之前没人调，这次复用它；当前线路打 ✓，没找到 lines.json 有提示，
    还能“输入配置链接…”）；
  - 点一条线路 = 立即选定，只点一下（`applyPickedLine`）：后台线程里
    先 `saveLine` 再 `applyLine`（读配置、换共用 SiteApi），成功弹
    “已切到主线路”；点的已经是当前线路只提示、不重做。

### 2. 进影视就显示这条线路的 40 个源

- 影视首页本来就会在 `loadHome()` 里 `applyLine()` 再拿 40 个源，不用改；
  但补了一个之前漏的刷新：tab 切换是 CLEAR_TOP|SINGLE_TOP，影视页已
  在返回栈里时不走 `onCreate`，浏览器切完线路回来首页会停在旧线路。
  `SpiderHomeActivity` 新增：
  - 字段 `lastAppliedLinePref`（上次 `loadHome` 应用的线路 pref 串，
    `volatile`，后台线程写、主线程读）；
  - `loadHome()` 里 `applyLine()` 之后记下它；
  - 新增 `onResume()`：保存的线路和它比，变了就 `loadHome()` 重载。
  第一次 `onResume` 时它是 null，不重载（`onCreate` 里那次 `loadHome`
  还在跑，别打架）。

### 3. 影视源弹窗的 [线路] tab：改成直接列当前线路的源（选了方案 A）

二选一时选了 **A：[线路] tab 列当前已选线路的 40 个源**，没选 B（去掉
这个 tab）。因为首页本身没有源列表，只有一个源药丸，点药丸开的就是
这个弹窗；把 tab 去掉，40 个源就没地方可点了。A 正好就是用户要的
“下拉菜单里是 40 个源”：

- `SpiderSheet.showSourcePicker`：
  - 签名去掉 `lines` 参数（调用方不用再扫线路列表）；
  - [线路] tab 的列表改成宿主组（`groupSites(groups, TYPE_HOST)`），
    计数、标题数都跟着变；tab 名显示当前线路名，如“主线路 (40)”；
  - 子 tab 栏（已选源/全部源）不再藏起来，排除开关（✅/⭕）、搜索过滤
    对线路 tab 的源行一样生效（排除按 `host` 类型存）；
  - 行渲染删掉线路文件行的分支（徽章不再写“线路”、不再加“（当前线路）”
    后缀），当前源照旧打 ✓；
  - 删掉 fix59 那段“点线路行立即切换”的分支和没人用的
    `buildLineSources` / `buildHostSources`；
  - 选线路抽屉 `showLineSheet` 本身没动（现在是浏览器菜单在调它），
    只改了它上面那段过时的注释。
- `SpiderSources.java`：`TYPE_LINE` 上面那段“两级 tab”的旧注释改掉
  （只改注释，`TYPE_LINE` 还是这个 tab 的 id）。
- 播放器里的“线路”chips 和 ⚙ 清晰度弹窗（fix53 的音质线路 + 源线路）
  **没动**。
- `SpiderHomeActivity.openSourcePicker`：不再扫线路列表，`showSourcePicker`
  调用去掉 `lines` 参数；`onSourcePicked` 里的 `src.line` 分支留着当兜底。

### 4. 切换失败不卡死（fix59 的兜底保留 + 收紧）

- 浏览器菜单里选线路时 `applyLine()` 失败（lines.json 没了、配置读不
  出）：把保存的线路改回原来那条，再调一次 `applyLine()` 让缓存和保存
  的线路对上，弹“线路加载失败，已留在XXX”，留在原线路继续用。
  （`applyLine()` 失败时本来就没动共用 SiteApi。）
- lines.json 缺失/损坏时只剩内置线路（fix59 的兜底没变）。

## lines.json 不变

还是只读专用文件 `/storage/emulated/0/lz/lines.json`，不扫目录。
格式不变：`{"lines": [{"name", "file" | "url" | "builtin", "enabled"}]}`。

## 怎么验证

1. 浏览器点 ⋮ → 选择线路：列表里是 lines.json 里的线路 + 内置线路，
   当前那条打 ✓；改一下 lines.json 再打开，不用重启就能看到新线路。
2. 点“主线路”：弹“已切到主线路”，只点一下。
3. 点底栏“影视”进影视：首页是主线路的第一个源；点顶部源药丸，弹窗
   默认打开的 tab 叫“主线路 (40)”（数字是你那条线路的源数），里面是
   40 个源，点一个进首页。Py/Js/采集源三个 tab 不变。
4. 在影视里时回浏览器切到另一条线路，再点“影视”回来：首页自动重载
   成新线路（不用杀 App）。
5. 把 lines.json 改坏/删掉再选线路：弹“线路加载失败，已留在XXX”，
   还在原线路，不卡死。
6. 日志（`Download/spider-debug.txt`）：
   - `native line browser switch ok: file:/storage/emulated/0/lz/aa.json`
   - `native home resume line changed builtin -> file:/storage/emulated/0/lz/aa.json`

## 验证（已做）

- **真 javac 对照**：基线（fix59 版 SpiderLine/SpiderSheet + 原版
  SpiderHomeActivity/SpiderSources + fix43 版 BrowserActivity_Base）
  vs fix60 版 5 个文件，同一命令编（JDK 17、`--release 8`、API 35
  android.jar + 9 个依赖 jar + stubs，不含 SpiderHomeActivity 空桩，
  因为这次编的是真的 SpiderHomeActivity）。两边错误总数 **1224 →
  1223**（少 1 条是删掉的死代码原来带出来的），错误种类完全相同，
  **0 个新错误种类**。
  - 多出来的几条都是老种类的重复出现：`R.id.menu_select_line`（R 是
    Gradle 编译时生成的，单机编不过是已知情况；impl_menu.xml 和
    strings.xml 里都已加好）；`Toast` / `runOnUiThread`（基线文件里本
    来就有 28 条同样的错——单机编时父类 WebViewGmImpl 缺失导致级联，
    真机 Gradle 编译不受影响）；`onResume` 的 override 报错和基线里
    `onCreate` / `onDestroy` 的同一对报错一模一样（单机编时 Activity
    父类没解析出来），用最小测试验证过 `onResume` + `super.onResume()`
    在这套工具链上能编过。
- 没在真机验证过：菜单入口、线路切换、回影视自动重载、[线路] tab 的
  40 个源，都要用户实测。

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → **fix60**。
fix60 不依赖 fix58 的文件（改的是浏览器菜单 + 线路 + 影视首页/弹窗，
fix58 改的是预取和播放器），fix58 还没装也可以单独装 fix60；但如果
两个都要装，按上面的顺序来。

## 已知限制

- 切线路后进影视显示的是新线路的第一个源（或和当前同 key 的站），
  不是上次在这条线路里看的站；“每条线路记住上次的站”得另做。
- 从影视详情页按返回键回首页时也会走 `onResume`，但线路没变就不重载，
  不会打断正在看的东西；只有线路真的变了才重载（重载会回到首页顶级，
  文件夹栈清掉，和原来点“影视”重进一样）。
- 浏览器菜单里“输入配置链接…”选的远程线路只记在 prefs 里，不写回
  lines.json（沿用第 6 期的原有行为）。
- 线路列表打开时清缓存重读 lines.json，但 `applyLine` 的线路缓存还在
  （文件没改过就沿用已建好的 SiteApi，不重复读配置、拷 jar）。
