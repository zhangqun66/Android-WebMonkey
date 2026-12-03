# APPLY_PHASE12_FIX66.md — fix66：py/js 源在远程 Guard jar 下报 ClassNotFoundException，固化 PyExternalSpider + 回退到内置类

## 问题（2026-12-03 21:44 真机日志）

fix63+fix64 已通：远程 Guard jar 能下载/缓存（`native jar cache hit`）、
Guard 源 AiNewGuanYing（`csp_AiNewGuanYingGuard`）和蜗牛
（`csp_AiNewWoNiu4KGuard`）能加载、homeContent 返回 36/48 条、不再重启。
但点 py 源 `/storage/emulated/0/lz/py/sy/红果多分辨率完善版.py` 时报：

```
SiteApi homeContent /storage/emulated/0/lz/py/sy/红果多分辨率完善版.py fail:
java.lang.ClassNotFoundException: Didn't find class "com.github.catvod.spider.PyExternalSpider"
on path: DexPathList[[zip file ".../app_spiders/de85a4e7785a51bfe9e300ac21901931.jar"],...]
```

## 根因

`SiteApi.getSpider` 把 `.py` / `.js` 的 api 改写成 `csp_PyExternalSpider` /
`csp_JsExternalSpider`，再由 `JarLoader.getSpider` 用**当前加载的 jar 的
DexClassLoader**去 load（`loader.loadClass("com.github.catvod.spider." + cls)`）。
远程 Guard jar 是 wexguard 精简版，里面没有这两个“运行时类”。
它们是跑 `.py` / `.js` 文件的运行时，不属于某条线路，
不应依赖线路 jar（自己的 sojar.jar 里有，远程精简 jar 里没有）。

## 本轮改动（2 个文件）

### 1. 新文件 `WmPySpider.java`（`com.github.warren_bank.webmonkey.spider` 包）

sojar `PyExternalSpider.java`（296 行）的原样复制，只改 2 行：
包名 `com.github.catvod.spider` → `com.github.warren_bank.webmonkey.spider`，
类名 `PyExternalSpider` → `WmPySpider`，逻辑一字未动
（diff 只有这两行）。它 extends App 自带 catvod 库的
`com.github.catvod.crawler.Spider`，只用反射调 Chaquopy 类
（`com.chaquo.python.Python/AndroidPlatform/PyObject`，都是 App 依赖），
不依赖 jar 里的任何类，可以干净固化。

### 2. `SiteApi.java`（**以 fix64 包里的版本为底**，fix62 的
`SpiderJarCache.resolve` 和 fix63 的 `initGuardJar` 都在，改前已 grep 确认）

只改 `getSpider` 里调 `jarLoader.getSpider(site.getKey(), api, ext)` 的那一处，
包一层 try/catch：

```java
try {
    spider = jarLoader.getSpider(site.getKey(), api, ext);
} catch (ClassNotFoundException e) {
    if ("csp_PyExternalSpider".equals(api)) {
        spider = new WmPySpider();
    } else if ("csp_JsExternalSpider".equals(api)) {
        spider = new WmJsSpider();   // fix63 已固化，本轮不重复打包
    } else {
        throw e;   // 其它 csp_Xxx（Guard 等）缺失仍原样抛错，不吞
    }
    spider.init(appContext, ext == null ? "" : ext);
    SpiderLog.log("native py/js spider fallback builtin: " + api + " -> " + spider.getClass().getSimpleName());
    SpiderLog.log("native py/js spider fallback builtin: jar lacks " + api + ", using built-in " + spider.getClass().getSimpleName());
}
// 之后照常 spiders.put(...) + "loaded api=" 日志
```

jar 加载流程（`SpiderJarCache.resolve` → `jarLoader.load` → `initGuardJar`）
和 `SpiderJsServer.start` 保持不动、先跑；回退只在最后一步加载类时触发。

## 验证

- 真 javac：改后版与 fix64 基线**同命令、同文件集**编译，
  错误行数都是 91 行，路径+行号归一化后逐行 diff **完全一致，0 个新错误**
  （91 行全是单机缺项目文件的既有报错，如 `SpiderConfig` /
  `SpiderProxyServer` / `SpiderJsPreprocess` 不在 staging 目录里）。
  其中 `WmPySpider.java` **0 个错误**、`WmJsSpider.java` **0 个错误**，
  回退代码块（SiteApi.java 155–175 行）**0 个错误**。
  （注：第一次比对时误把 QuickJS 的 `quickjs-aar/classes.jar`
  当 wrapper 用，导致 WmJsSpider 多出 83 行报错；改用
  `/tmp/fix63test/wrapper-java.jar`（真正的 `com.whl.quickjs.wrapper`）
  + 实际存在的 tools/libs 版本后，WmJsSpider 归零，两边仍完全一致。）
- JVM 实测：**16/16 全过**（`/tmp/fix66test/jvm/TestMain.java`）：
  `new WmPySpider()`、是 Spider 子类、init 不存在的脚本不崩、
  init(null ext) 不崩、homeContent/homeVideoContent/categoryContent/
  detailContent/searchContent/playerContent 全回 `""`、proxyLocal 回 null、
  destroy 不崩；回退分支：`csp_PyExternalSpider` 缺失 → 内置 WmPySpider、
  homeContent 回 `""`；`csp_AiQwMkvGuard` 缺失 → 仍抛
  ClassNotFoundException（没被吞）；js 分支与 py 分支是不同字符串匹配。
  （JVM 上没有 Chaquopy，init 走“静默忽略”路径——和原版
  PyExternalSpider 在脚本缺失时的行为一致；真机上有 Chaquopy 才会真跑脚本。）

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60
→ fix61 → fix62 → fix63 → fix64 → fix65 → **fix66**（fix66 最后解）

包里只有 APPLY 文档 + `WmPySpider.java`（新）+ `SiteApi.java`（改）。
`WmJsSpider.java` **不在包里**——它已在 fix63 包里、用户项目里已经有了，
不要重复打包。

## 真机验收

1. 切王二小线路，点 **红果多分辨率完善版.py**：日志应出现
   `native py/js spider fallback builtin: csp_PyExternalSpider -> WmPySpider`，
   然后 homeContent 走完（不再是 `ClassNotFoundException`）。
2. 再点一个 **.js 源**：应出现
   `native py/js spider fallback builtin: csp_JsExternalSpider -> WmJsSpider`，
   同样走完。
3. Guard 源（AiQwMkv、蜗牛）不受影响，仍走 jar 里的 Guard 类；
   若某个 Guard 类缺失，仍按原来报 ClassNotFoundException，不会静默变成 py/js。

## 没动的东西

fix62 的下载/缓存/MD5、fix63 的服务器（WmJsServer/WmPyServer/WmServerManager）、
fix65 的线路名、播放器；fix64 版 SiteApi 里已有的 resolve/initGuardJar 逻辑原样保留。
