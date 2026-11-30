# Phase 11 fix2：线路先行 + 选源闪退根因修复

## 一、闪退根因（已钉死，不是猜的）

用户 15:13 贴的堆栈：

```
java.lang.StackOverflowError
栈里全是同一行无限重复：
SpiderHomeActivity$15$1$1.onSourcePicked(SpiderHomeActivity.java:709)
```

第 709 行是 `openSourcePicker` 里那个匿名 `SourcePickerListener`：

```java
public void onSourcePicked(SpiderSources.Source src) {
    onSourcePicked(src);   // ← 错在这里
}
```

Java 里这个无限定调用解析到的是匿名类自己的方法，不是外层 Activity 的
`onSourcePicked`——自己调自己，无限递归，栈爆了。死在点选的瞬间、
`loadHome()` 之前，对得上日志：15:00:16 切到 py tab 后没有任何 pick /
loadHome 行，15:00:23 进程重启（python prestart + verify 又跑了一遍）。

而且这不是 py 专属：任何源一点就死，只是用户先点的 py。

修法就一行：第 709 行改成 `SpiderHomeActivity.this.onSourcePicked(src);`

全仓扫过一遍：别的匿名 Listener（onLayoutSelected / onThemeSelected /
onCategorySelected / onEpisodeSelected / onLineSelected）都没有这种无限定
同名调用——它们要么自己干活，要么调的是不同名的方法（loadCategory /
openPlayer / playEpisode），只有 709 这一处是错的。SpiderSniffer 里的
`onTimeoutInner()` 也查过：那是外层类的方法，Runnable 里调一次，不是递归。

## 二、层级改对：线路先行（用户 15:03 反馈）

原来 5 个平级 tab 是错的。现在 4 个 tab：[线路] [Py] [Js] [采集源]，
“额外线路”这个源 tab 没了。

- [线路] tab 一级先列线路文件：内置线路永远第一行，后面是扫到的 *.json
  （cj.json 不是线路配置，排除在外）。当前线路打 ✓ 并标“当前线路”。
- 点一个线路文件 = 选中它（存线路），弹窗不关，内容切到二级——该线路的
  源列表（就是宿主源），二级顶部有“‹ 返回线路（bb.json）”可回一级。
  读线路配置在工作线程做，读的时候列表先显示“正在读取线路…”，读失败
  只弹提示、停在一级。
- 点二级里的源 = 选中它（关弹窗 + 换源，和原来一样）。
- 宿主源的定义不变：当前线路配置里的 sites；顶栏药丸徽章照旧（host）。
- Py/Js/采集源三 tab 保持原样，每次打开现扫；已选/全部子 tab、搜索框、
  单源开关全部保留（开关只对 py/js/cj/host 列表里的站生效，线路文件行
  没有开关；一级里的“全部选中/取消全选”藏起来了，线路文件没有排除概念）。
- 进入影视时的线路选择入口、详情页、播放页、MPV、5 种布局、主题抽屉都不动。

## 三、选源链加固（防后放的 .py 选不到 + 再死也有日志）

15:00:03 的日志证明：换 bb.json 时 `merge dynamic added=190，setApi
sites=243`——动态源在换线路时已经并进配置了。所以“新 .py 不在配置里”
只对换线路之后才放进来的文件成立，对这次闪退不是主因（主因是上面的递归）；
但 loadHome 里先 merge 再定位的做法仍然做了，防后放的文件：

- `loadHome` 工作线程里，按 pendingPick / 上次选中定位站点之前，先对当前
  `api.getConfig()` 调一次 `SpiderSources.mergeDynamicSites`（现场重扫、
  无缓存、异常不抛），打日志 `native home pick merge done sites=N`；
  定位到/没定位到各打一行（`native home pick target found/missing`）。
- `onSourcePicked` 整段包 try/catch，出错 Toast“切换失败：原因”，绝不闪退；
  每步打日志：`native home pick tap / extend ok / exit search ok / saved last
  / pill ok / loadHome called`。弹窗里点源那一下也包了 try/catch 并记了
  `native sheet source pick tap`。

## 四、崩溃嫌疑检查结论（按任务要求逐项查过）

(a) `getSpider → jarLoader.getSpider → PyExternalSpider.init(ext)` 这条链：
这次闪退和它无关——日志里连 `SiteApi homeContent <py> start` 都没出现，
进程死在 `loadHome()` 之前，根本没走到 py 蜘蛛。链本身是收口的：
`SiteApi.homeContent` 里 `catch (Throwable)`、loadHome 工作线程外层也有
`catch (Throwable)`，Java 层面的异常（包括 jar 里抛的 Error）都会被接住，
只会显示“首页没有栏目”，不会闪退。唯一接不住的是 Chaquopy/libpython
里的原生崩溃（native fault），那种死法不留 crash.txt——但这次堆栈证明
不是它。

(b) `updateSitePill` / `loadHome` 回主线程的 Runnable：查过，Phase 11
的布局里 26 个 id 和 `findViewById` 一一对得上，`extend` 在声明处就
`new HashMap` 初始化、没有地方会置空，这条路上没有空指针。

(c) 全应用的 UncaughtExceptionHandler：已经有了，不用加。第 1 期就有的
`CrashHandler`，`App.onCreate` 里最先装，任何线程没接住的异常/错误都把
堆栈写进 Download/crash.txt（MediaStore，API 29+；写失败再退到应用
私有目录的 crash.txt），再交给系统原来的处理器。这次的堆栈就是这么
留下的。注意：它只接 Java 异常，原生崩溃接不住。

## 改了什么（vs phase11-fix1，正好 3 个文件）

- `spider/SpiderHomeActivity.java`（1418→1467 行）：709 行递归修复；
  `openSourcePicker` 多扫线路文件、传新参数；`onSourcePicked` 包 try/catch
  + 分步日志；`loadHome` 先 merge 再定位 + 定位日志。
- `spider/SpiderSheet.java`（1114→1260 行）：`showSourcePicker` 改 4 tab
  + 线路两级（`buildLineSources` / `buildHostSources` 两个新方法、返回行、
  线路文件点击切二级、源点击记日志+try/catch）。
- `spider/SpiderSources.java`（343→348 行）：新增 `TYPE_LINE = "line"`，
  线路行徽章色 0xFF607D8B。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix2.zip; git add -A; git commit -m "phase11 fix2: line-first source picker + py pick fix"; git push
```

## 验收清单

- 点任何源都不闪退（重点：py 选一个程序能进首页；之前是任何源一点就死）。
- 弹窗 4 个 tab：[线路] [Py] [Js] [采集源]，没有“额外线路”。
- [线路] 一级是线路文件（内置第一行，bb.json 在列，当前线路打 ✓ 标
  “当前线路”）；点 bb.json → 二级是它里面的源；点“‹ 返回线路”回一级；
  点二级里一个源 → 切过去，首页出数据。
- py 新文件现扫现选不闪退不回落：Termux 刚放进 /lz/py/sy/ 的 .py，
  重新打开弹窗就能看见，选了直接进它首页（不用先换线路）。
- 其余照旧：详情、播放、MPV、小窗、后台、5 种布局、主题抽屉。
- 日志对照（Download/spider-debug.txt）：点源后应有
  `native sheet source pick tap` → `native home pick tap` →
  `native home pick loadHome called` → `native home pick merge done` →
  `native home pick target found`，再往后是 homeContent。

## 已知限制

- 本地只验了 javalang 语法（全 spider 目录 0 failures）+ 禁用项
  （0 androidx / 0 lambda / 0 宿主 `package com.github.catvod.spider`）
  + 全仓扫过同类无限定同名调用（只有 709 这一处）；真正编译以 Actions 为准。
- 线路文件列表来自 `SpiderLine.scanLocalLines()`（/lz/ 和 Download 下
  的 *.json），没有“所有文件访问”权限时只剩内置线路，和进入影视时的
  选线路窗口同一规矩。
- 切线路文件时只读配置、不重建 SiteApi；真正换线路生效在选了二级里的源、
  走 `loadHome → applyLine` 那一步。
