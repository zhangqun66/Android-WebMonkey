# APPLY_PHASE12_FIX67.md — fix67：本地 py/js 直跑 + JSON 站只走系统 + URL 线路缓存

## 背景（用户 21:58、21:59 两次纠正）

1. **fix66 设计错了，不要解（已用重解 fix64 回退）**。别人没有 py/js
   服务、TVBox 也没有，py/js 服务只是用户自己做的；载入的 JSON 要按
   系统原样处理，用户的 py/js 仅仅为了直接读文件运行，和系统是两回事。
   正确分法：本地 py/js 文件直接读文件跑、不经过 jar；JSON 里的站只
   走系统（jar），不兜底。WmPySpider 这个类本身没错（它就是直接跑文件
   的那个），错的是 fix66 的路由（让 JSON 站也走内置、让本地文件先走 jar）。
2. **点一个源为啥一直重新载入 jar**（21:41–21:56 日志）。DexClassLoader
   其实没重建（JarLoader.load() 同路径同 mtime/大小直接 return），但
   URL 线路在 applyLine 里明确不缓存（fix9 留的口子，“url 线路不缓存，
   每次都重新下载”），所以每次点源都重新拉配置、new 一个 SiteApi
   （蜘蛛缓存跟着旧 SiteApi 一起丢）、重新实例化蜘蛛（Guard 初始化每
   个源 1–12 秒）；“loading jar”那行日志每次都打、误导人。

## 本轮改动（3 个文件）

### 1. SiteApi.java（以 fix64 版为底，改前 grep 确认过 resolve=1、initGuardJar 在、fallback=0）

getSpider 里，现有 .py/.js 的 ext 计算（resolved、buildPyExtJson、
SpiderJsPreprocess）保持不动；算完 ext 之后、调 SpiderJarCache.resolve
之前，加直跑分支：

```java
if (name != null && name.startsWith("/")) {
    String lower = name.toLowerCase(java.util.Locale.US);
    if (lower.endsWith(".py") || lower.endsWith(".js")) {
        Spider direct = lower.endsWith(".py") ? new WmPySpider() : new WmJsSpider();
        direct.init(appContext, ext);
        spiders.put(site.getKey(), direct);
        SpiderLog.log("native py/js direct run: " + site.getKey() + " -> WmPySpider/WmJsSpider");
        return direct;
    }
}
```

分信号：SpiderSources 扫出来的本地文件建成
`new Site(absPath, name, 3, "csp_" + absPath)`，strip 掉 "csp_" 后
name 就是以 "/" 开头的绝对路径；JSON 站的 api 是类名（csp_Xxx）
或相对路径，不进这个分支。本地文件跳过全部 jar 逻辑（不 resolve、
不 load、不 initGuardJar、不起 SpiderJsServer）。JSON 站走下面
jar 流程，一字不动，**缺类就按系统原样抛错，不兜底**
（fix66 的 fallback 已随 fix64 回退删掉，不要再加回来）。

WmPySpider（fix66 留下）和 WmJsSpider（fix63 固化）都已在项目里，
本包不重复打包。

### 2. SpiderLine.java（以 fix65 版为底，改前 grep 确认过 withDisplayName 在）

applyLine() 现有 file/builtin 缓存逻辑一字不动；只给 URL 线路加
TTL 缓存：

```java
private static long cachedUrlAppliedAt = 0;
private static final long URL_LINE_TTL_MS = 600_000L; // 10 分钟

if (KIND_URL.equals(line.kind) && pref.equals(cachedLinePref)
        && System.currentTimeMillis() - cachedUrlAppliedAt < URL_LINE_TTL_MS) {
    SpiderLog.log("native line apply cache hit url ttl: " + pref);
    return true;
}
```

成功应用后更新 `cachedUrlAppliedAt`（失败不延长 TTL）。
同 pref 且上次应用在 10 分钟内，直接复用当前共用 SiteApi，
蜘蛛是热的；TTL 过了或换线路（pref 变了）照旧重拉重建。
远程配置本身会变，TTL 不能太长，10 分钟是折中。

### 3. JarLoader.java（以 fix63 版为底）

`load()` 返回是否真重建了 DexClassLoader（boolean：true = 新加载，
false = 同路径同 mtime/大小直接复用）。early-return 逻辑本身一字
不动；忽略返回值的调用方照旧能编过（本项目唯一真实调用方是
SiteApi.getSpider，JarLoader 内部 getSpider 里那次也照旧忽略）。

SiteApi 里原来那行日志在 load() 之前无条件打 "loading jar"，现在
按返回值说实话：

```java
boolean jarRebuilt = jarLoader.load(jarPath);
SpiderLog.log("SiteApi getSpider " + site.getKey() + ": "
        + (jarRebuilt ? "loading jar " : "jar already loaded, reuse ") + jarPath);
```

JarLoader 在 catvod 库里，够不到 App 的 SpiderLog（库不能引用
App 的类），所以由它返回布尔值、SiteApi 记日志；真重建时
JarLoader 原有的 logcat "loaded jar:" 还在。

## 验证

- **真 javac：0 个新错误**。三处各自与基线同命令编译、错误集合逐行
  对比：SiteApi（fix67 vs fix64）都是 15 个错误、归一化后完全一致；
  SpiderLine（fix67 vs fix65）都是 56 行、完全一致；
  JarLoader（fix67 vs fix63）都是 0 个错误、exit=0。
  （注：SiteApi 对比时把 catvod 库源码也放进 sourcepath，否则
  WmPySpider/WmJsSpider 的 Spider 基类找不到；多出来的
  juniversalchardet 缺失报错补上 /tmp/fix63test/juniversalchardet.jar
  后归零；剩下的 2 行只是 Util.java 的 deprecated Note，不是错误。）
- **JVM 实测：29/29 全过**（/tmp/fix67test/jvm/TestMain.java，逻辑
  镜像 + 真类实例化）：new WmPySpider/WmJsSpider、是 Spider 子类、
  init 不存在脚本不崩、init(null) 不崩、全部内容方法回 ""、proxyLocal
  回 null、destroy 不崩；绝对路径 .py → WmPySpider 且 homeContent 回
  ""；绝对路径 .js → WmJsSpider 分支；相对路径 .py、csp_Xxx、绝对
  路径非 py/js、.PY 大写——路由判定全对；JSON Guard 缺失仍抛错
  （无 fallback）；URL TTL：同 pref 5 分钟内命中、11 分钟后失效、
  换 pref 失效、file 线路不进 url 分支、恰好 600000ms 失效。
  限制：WmJsSpider.init 触 QuickJS 原生 .so，桌面 JVM 跑不了（和
  fix63 一样），只测了构造；真机验收时以 .js 源实际跑通为准。
  SiteApi.getSpider 本体没法在 JVM 上全量跑（要 Context/SpiderConfig/
  SpiderHelper 全套桩），路由判定用的是与真实代码逐行对过的镜像，
  真实代码的改动本身由上面 javac 对比覆盖。

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60
→ fix61 → fix62 → fix63 → fix64 → fix65 → **fix67**
（**fix66 跳过**：设计错了，用户已用重解 fix64 回退；不要解 fix66 包。
WmPySpider.java / WmJsSpider.java 已在项目里，本包不含它们。）

## 真机验收

1. 切王二小线路，点红果多分辨率完善版.py：应出
   `native py/js direct run: ... -> WmPySpider`，homeContent 走完，
   且这条之前**没有任何** "loading jar" / jar cache 行（根本没碰 jar）。
2. 再点一个本地 .js 源：应出 `... -> WmJsSpider`，同样走完。
3. 点 Guard 源（AiNewGuanYing / 蜗牛 / AppV7）：照旧走 jar，
   `jar already loaded, reuse ...`（第二次起不再有 "loading jar"）。
4. 连点两个源：第二次 loadHome 不应再有 config decode（10 分钟内
   应出 `native line apply cache hit url ttl`），切回之前点过的源，
   蜘蛛是热的、不应再等 Guard 初始化那几秒。
5. 线路 tab 仍显示“王二小线路 (296)”（fix65 不受影响）。
