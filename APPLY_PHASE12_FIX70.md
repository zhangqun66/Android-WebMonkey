# APPLY_PHASE12_FIX70 — 阅读源管理加“全选”按钮

## 一、改了什么

用户要求：阅读源管理里加一个全选按钮，免得一个一个点。

只改 1 个文件：`ReadingSourceActivity.java`（基底是 fix46 包里的版本；fix47
之后没动过它，改前已用 `unzip -l` / `grep` 核对过；没有动原版基线）。

改动（共 +39 行，全部是新增，没有改动任何现有行）：

1. **新增“全选”按钮**（`onCreate`，放在操作提示行下面、“删除已停用的
   书源”按钮上面）：用现有的 `ReadUi.primaryButton` 全宽按钮样式，和
   页面里“回书架搜索”“删除已停用的书源”同一套样式、同一边距，深色主
   题 `ReadTheme` 不变，没有另起样式。
2. **切换逻辑**（新方法 `toggleSelectAll()`）：点一下 = 全部启用；如果已
   经全部启用，再点一次 = 全部停用。空列表时只弹“还没有书源”，不做任何
   事。启用状态的保存走单条点选同一条路：`ReadStore.saveSources(this,
   sources)`，然后 `refresh()` 刷新列表；不另写存储。
3. **按钮文字跟着状态走**（`refresh()` 里同步）：全部已启用时显示
   “取消全选”，否则显示“全选”。单条点选改了状态后，下一次刷新也会
   跟着变，不会“文字和实际对不上”。
4. **没动的东西**：`deleteDisabledSources()`（删除已停用的书源）一字
   未动；长按复制/删除一字未动；单条点选启用/停用一字未动；阅读引擎
   （ReadEngine/ReadJs/ReadRule）、书架、阅读器、影视/线路（fix51–69）
   一概没动。

日志行：`native reading source select all enabled=<true|false> count=<N>`
（只记个数和目标状态，不记书源内容）。

## 二、怎么验证的

- **真 javac（JDK 17 + Android API 35）0 个新错误**：改后版与 fix46 基
  线同命令编译（全部 21 个 reading 文件 + 5 个桩文件一起编），错误都
  是 3 个，归一化逐行 diff 完全一致。这 3 个是旧错，都在
  `ReadingHomeActivity.java` 里（缺主程序的 `MainTabs` 类），和本次改
  动无关，`ReadingSourceActivity.java` 本身 0 个错误。
  - 注意：只编单个文件时两边都会多出一堆 `cannot find symbol`
    （ReadStore/ReadUi/ReadTheme 等解析不到），那是单文件编译搭
    建问题，不是代码问题；按上面全量编译的方式对比才是准的。
- **JVM 实测 23/23 全过**（`/tmp/fix70test/jvm/TestMain.java`，用真实
  的 `ReadSource` 类编译运行；`allEnabled()` 方法体和切换核心两行
  是从改后文件逐字拷过来的，已用 diff 核对过一字不差）：
  混合态（2 开 1 关）→ 点一次全开、按钮变“取消全选”；全开 → 点一
  次全关；全关 → 点一次全开；空列表不崩；单个源来回切换正常；连点
  三次翻转正常；`toJson → JSONArray → fromJson` 往返后启用状态保持
  不变（这正是 `ReadStore.saveSources/loadSources` 的持久化路径）；
  `parseMany` 解析出的真实源对象同样能全选。
- 未真机验证（UI 排版、按钮手感以真机为准）。

## 三、解压顺序

fix70 只动阅读源管理这 1 个文件，和 fix51–69 的影视/线路文件不重
叠。解到最后就行：

```
… → fix64 → fix65 → fix67 → fix68 → fix69 → fix70
```

（fix66 跳过，已回退。）

## 四、Termux 操作

```
cd ~/webmonkey
unzip -o ~/Download/reading-fix70.zip
grep -c "btnSelectAll" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingSourceActivity.java
grep -c "toggleSelectAll" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingSourceActivity.java
grep -c "deleteDisabledSources" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingSourceActivity.java
git add -A
git commit -m "phase12 fix70: select-all toggle in reading source manager"
git push
```

grep 应该输出 6、2、2（btnSelectAll 出现 6 次：字段声明、创建、点
击监听、设 LayoutParams、加进 root、刷新时改文字；toggleSelectAll
出现 2 次：点击调用、方法定义；deleteDisabledSources 出现 2 次：
点击调用、方法定义——确认 fix46 的删除逻辑还在）。

## 五、真机验收

1. 进阅读 → 书源管理，操作提示行下面多了一个“全选”按钮。
2. 点“全选”：全部书源一次全启用（圆点全变启用色），按钮文字变成
   “取消全选”，并弹“已全选 N 个书源”。
3. 再点一次（“取消全选”）：全部停用，按钮文字变回“全选”。
4. 单条点选一个源：只改那一条；按钮文字跟着变（比如全选后单点一
   条停用，按钮变回“全选”）。
5. “删除已停用的书源”和长按复制/删除照旧能用。
6. 退出重进书源管理，全选状态还在（已持久化）。
