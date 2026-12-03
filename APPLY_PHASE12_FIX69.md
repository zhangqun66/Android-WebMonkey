# APPLY_PHASE12_FIX69 — jar 初始化通用化（Init.init 不再只认 DexNative）

## 一、根因

2026-12-04 03:14 真机日志：嗷呜线路（aowu.json，85 站）首页默认源
Douban 的 homeContent 失败，第一次
`InvocationTargetException caused by ExceptionInInitializerError`，
之后每次
`InvocationTargetException caused by java.lang.NoClassDefFoundError: com.github.catvod.spider.NativeAmns`，
首页是空的。且全线 85 个源全是 `*Amns` 家族，全都会一样失败。

链条是这样的：

1. `*Amns` 源的底座 `NativeAmns`，静态初始化第一步就调
   `Init.context().getCacheDir()`；
2. WebMonkey 从没调过这个 jar 的 `Init.init(Context)`，所以
   `Init.context()` 一直是 null → 空指针 → 静态初始化炸掉；
3. fix63 的 `initGuardJar()` 只在 jar 含 `DexNative` 时才调
   `Init.init`（wexguard 方案）。嗷呜这个 jar 没有 `DexNative`
   （用的是另一套 woshinidie 机制），于是被整个跳过。

一句话：**初始化的门控认错了东西**——该认的是“jar 有没有
`Init.init`”，不是“jar 有没有 `DexNative`”。

## 二、改动（2 个文件）

### 1. `libs/catvod/.../crawler/JarLoader.java`（基底：fix67 版）

`initGuardJar()` 改名为通用化的 `initJar()`，新逻辑（每个已加载的
jar 只执行一次，换 jar 重置）：

1. **先排除 sojar 式 jar**：jar 里有 `Init$JsServer` 或
   `Init$PyServer` 内部类 → 跳过不调，记
   `native jar init skipped: sojar-style jar (has Init$JsServer/Init$PyServer), servers already builtin`，
   返回 true。见第三节——调它的 `Init.init` 会抢端口。
2. **否则有 `Init.init(Context)` 就调一次**，记
   `native jar init called: <jar>`，返回 true。
3. **没有 `Init` 类、或 `Init` 没有 `init(Context)` 方法** → 跳过，
   各记一行 `native jar init skipped: ...`，返回 true（不是错，
   很多普通 jar 本来就没有 Init）。
4. **`Init.init` 抛错** → 记 `jar Init.init failed: <e>`，返回
   **false**（fix63 的既有语义：SiteApi 直接抛错，homeContent 记
   fail、返回 `{}`，不走到后面的 native 调用去崩进程，也不留一个
   半初始化状态让后面报看不懂的错）。

新增 `hasJarClass(name)` helper：`loadClass` 只加载不初始化
（不跑静态块），检测本身是安全的；只有 `ClassNotFoundException`
算“没有”，其它任何结果（加载成功、或加载时抛了别的错）都算
“类存在”。

`initJarServers()`（调试用、显式拉起 jar 自带服务）没动。
`load()` 的 early-return 逻辑没动，只把守卫字段改名
`guardJarInitFor/guardJarInitDone` → `jarInitFor/jarInitDone`。

### 2. `WebMonkey/.../spider/SiteApi.java`（基底：fix67 版）

调用点 `initGuardJar()` → `initJar()`，报错文案
`"guard jar init failed: ..."` → `"jar init failed: ..."`，
注释同步更新（直跑分支注释里的 `initGuardJar` 也一并改名）。
其余一字不动：fix62 的 `SpiderJarCache.resolve`、fix67 的直跑
路由和 TTL 缓存、fix63 的 `SpiderJsServer.start` 顺序都在。

## 三、三类 jar 怎么兼顾（查过 sojar 的 Init.java 才定的）

sojar 的 `Init.init(Context)`（`/tmp/sojar-amns/Init.java`
第 172–250 行，读过源码确认）会做这些事：

- 幂等守卫（调多次也只执行一次）；
- 设 `Application`、注册 `ActivityLifecycleCallbacks`；
- 写 `/storage/emulated/0/lz/port.txt`、生成本地文件列表、恢复环境；
- **起 MusicBridgeServer（8084）、PyServer（8082）、JsServer（8083）**；
- **载入 ServerManager（18080/18088）**，还反射起 `MySpider.autoStart`
  （18082 代理）。

这些服务 fix63 已经固化成 `Wm*` 类在 App 里起了（App.onCreate 起
WmServerManager，`SpiderJsServer.start` 起 WmJsServer，fix51 起
MusicBridgeServer）。**再调 sojar 的 `Init.init` 会抢端口、重复注
册回调、重复写文件**，所以 sojar / bb.jar 必须跳过。识别信号是
jar 里有没有 `Init$JsServer` / `Init$PyServer` 内部类——sojar 的
`Init.java` 里就有这两个静态内部类（第 429、743 行），远程精简
jar 没有（fix63 已确认 Guard jar 没有 `Init$JsServer`）。

| jar | Init.init 做什么 | fix69 行为 |
| --- | --- | --- |
| sojar / bb.jar（用户自己的） | 起 8082/8083/18080/18088/8084 全套服务 + 回调 + 写文件 | **跳过**（有 `Init$JsServer`/`Init$PyServer`），服务已固化在 App 里 |
| wexguard jar（有 DexNative） | 只设 Application + loader，不启动服务 | **调**（和 fix63 一样） |
| aowu 等远程 jar（有 Init.init、无 DexNative） | context / loader 装配 | **调**（原来被跳过，就是本次的 bug） |
| 无 Init 的普通 jar | — | 跳过，返回 true |

边界情况（已想过，没实测到，不影响本次）：某个远程 jar 万一既有
`Init$JsServer` 又需要 `Init.init` 做 context 装配，本轮会按
sojar 式跳过、它的源可能仍失败——到时看日志里的
`sojar-style jar` 那行就能定位，再另想办法。

## 四、验证

### 真 javac（JDK 17 + Android API 35 + tools/libs + stubs，`--release 8`）

- **JarLoader（fix69 vs fix67 基线）**：都是 17 行（4 个错误，
  全是 `Spider.java` 缺 okhttp3 的旧错，与本次无关），归一化逐行
  diff 完全一致，**0 个新错误**；无任何错误提到
  initJar / hasJarClass / jarInit。
- **SiteApi + JarLoader 一起编（fix69 vs fix67 基线）**：都是
  **89 个错误**，归一化逐行 diff 完全一致，**0 个新错误**；无任何
  错误提到 initJar / initGuardJar / hasJarClass。
  - 注意：只编 SiteApi 单文件时，两边各多 2 行
    `cannot find symbol: method initGuardJar()/initJar()`，是因为
    sourcepath 里的 JarLoader 是原版基线（没有这两个方法）——把
    同轮的 JarLoader 一起编就消失，两边一致。这是对比搭建的问题，
    不是代码问题。

### JVM 实测：17/17 全过（`/tmp/fix69test/jvm/TestMain.java`）

跑的是**真实的 `JarLoader.initJar()`**（不是逻辑镜像），用 6 个
自己写的假 jar（假 `Init` 类，同签名 `init(Context)`；没用嗷呜
jar 本身）：

- A 远程/普通 jar（有 Init、无 JsServer）：initJar 返回 true，
  Init.init 被调 **1 次**；第二次 initJar 返回 true、不再调。
- B sojar 式（`Init$JsServer`）：返回 true，Init.init **0 次**。
- B2 只有 `Init$PyServer`：返回 true，Init.init **0 次**。
- C 无 Init：返回 true。
- D Init 无 `init(Context)`：返回 true，Init.init **0 次**。
- E Init.init 抛错：返回 **false**、不崩、只调 1 次；第二次仍
  返回 false、不再重调（失败也只记一次）。
- F 换 jar 后守卫重置：重载 A，Init.init 在新 loader 上再调 1 次。

测试桩（只在 `/tmp/fix69test/jvm`，不进包）：`dalvik.system.DexClassLoader`
（URLClassLoader 实现）、`android.util.Log` 空实现、最小 `Spider`
桩（只为让真实 JarLoader.java 编过；initJar/load 不碰 Spider，
类型安全以真 javac 对比为准）、`TestContext`
（ContextWrapper 子类；android.jar 的构造器是 Stub!，用 Unsafe
绕过构造器分配实例，只重写 `getApplicationContext`/`getDir`）。

## 五、解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59
→ fix60 → fix61 → fix62 → fix63 → fix64 → fix65 → **fix67**
→ fix68 → **fix69**（**fix66 跳过**，已回退；fix69 最后解）

## 六、真机验收

1. 切嗷呜线路，首页默认源 Douban：日志应有
   `native jar init called: ...spider-jars/2d23179e....jar`，
   之后 `homeContent Douban ok`、首页出内容，不再有
   `NoClassDefFoundError: NativeAmns`。
2. 切王二小线路，Guard 源照旧：`guard` 加载、`homeContent ok`；
   日志里同样应有 `native jar init called`（wexguard 路径没变，
   只是换了个名字和日志文案）。
3. 主线路（bb.jar）：日志应有
   `native jar init skipped: sojar-style jar ... servers already builtin`，
   且 **Init.init 一次也不调**；影视、py/js 直跑、18080/18088、
   8083 都照旧，不应出现端口抢占报错。
4. 无 Init 的普通 jar：`native jar init skipped: no Init`，照旧工作。

## 七、已知限制

- 本轮只把“调不调 Init.init”的门控通用化了；调完之后嗷呜
  jar 内部还要去作者服务器下 `woshinidie.jar`、提 `.so`（这是该
  jar 自身的设计），如果那一步在真机上失败，日志会变成
  `jar Init.init failed`（明确报错，不再是看不懂的
  NoClassDefFoundError），再按新日志定位。
- fix67 的直跑路由、TTL 缓存，fix68 的线路纯净/滚动/IDN，
  播放器——都没动。
