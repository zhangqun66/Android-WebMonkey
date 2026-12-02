# APPLY_PHASE12_FIX46.md — 书源管理页：加操作提示 + 批量删除已停用的书源

## 背景

用户反馈：书源管理页里删不掉不能用的源。

实际情况：删除功能一直是有的——**长按一条**弹菜单（“复制书源 JSON / 删除”），点“删除”就删掉并保存。但长按太隐蔽，用户没发现（跟之前收藏页 fix37 一模一样的问题）。

用户刚测出 13 个不能用的源要删，一个个长按删太麻烦，所以这轮加两样东西：看得见的提示 + 一键批量删除。

## 改了什么（只改 1 个文件）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingSourceActivity.java`（476 行 → 532 行，+56 行）

### 1. 加了一行操作提示

在“已导入的书源”分区标题下面、列表上面：

> 点一条：启用 / 停用；长按一条：复制书源 JSON / 删除

用 `ReadTheme.TEXT_SUB` 颜色、`ReadTheme.SIZE_HINT` 字号，跟页面现有的 hint 风格一致（跟 fix37 收藏页顶栏下的那行提示一个意思）。

### 2. 加了“删除已停用的书源”按钮

放在提示行下面、ListView 上面（ListView 是 MATCH_PARENT 高占满剩余空间，按钮必须放它前面才看得见）。样式用页面现有的 `ReadUi.primaryButton`，跟“回书架搜索”按钮一样。

点一下的流程：

1. 先数已停用（`enabled == false`）的有几个；**0 个就 Toast“没有已停用的书源”，不弹框**。
2. 有就弹确认框（AlertDialog，圆角，跟页面其他弹框一样）：
   - 标题：`删除已停用的书源`
   - 内容：`将删除 N 个已停用的书源，删了就找不回来了`
   - 按钮：`删除` / `取消`
3. 点“删除”就把所有 `enabled == false` 的从 `sources` 里去掉（用 `Iterator.remove()`，不会抛 ConcurrentModificationException），调 `ReadStore.saveSources(...)` 保存，再 `refresh()`，Toast 告诉用户删了几个（`已删除 N 个书源`）。
4. `refresh()` 是从 ReadStore 重新加载再填进原来的 list 对象（不能直接 `sources = loadSources()`，适配器拿的是原来那个 list），跟现有的长按删除一个做法。

### 没动的

- 点一条启用/停用、长按菜单（复制书源 JSON / 删除）、导入（粘贴 / 本地文件 / 网络地址）、回书架搜索，全部原样保留。
- 没改 ReadStore、ReadSource、ReadUi。

## 怎么用（删掉那 13 个不能用的源）

1. 进阅读 → 书源管理。
2. 把不能用的源**点一下**（点一条就停用，名字变灰、圆点变浅灰），13 个都点成停用。
3. 点 **“删除已停用的书源”** 按钮。
4. 确认框里看个数（应该是 13 个），点“删除”，一次全删掉。
5. 只想删某一个的话，还是长按那一条 → 删除。

注意：**删之前先确认**——删了就找不回来了，不想删的别点成停用。误点了的话，点一下能重新启用，删之前都来得及。

## 校验

- 真 javac 0 错误（JDK 17 + Android API 35，reading 包 + MainTabs + stubs 全编过；改后的 `ReadingSourceActivity.java` 单独编也是 0 错误，新增的匿名类都编出来了）。
- diff 只有两处新增（提示行 + 按钮接线 23 行，`deleteDisabledSources()` 方法 33 行），0 删除。

## 已知限制

- 批量删除只删**已停用**的，不会动启用的源。想批量删启用的源得先点成停用（防误删）。
- 没做“全选/反选”和“按组删除”，只做这一种批量删；以后需要再加。
- 未在真机验证：提示行、按钮、确认框、批量删完的数量和 Toast，都需用户实测。
