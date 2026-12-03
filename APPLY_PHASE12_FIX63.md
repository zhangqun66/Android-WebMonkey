# fix63：Guard jar 崩进程修复 + JsServer/PyServer/ServerManager 固化进 App

## 一、问题（用户 2026-12-03 20:47 日志）

fix62 的远程 jar 下载/缓存本身没问题：

```
native jar download ok key=de85a4e7 attempt=1 len=1049962
native jar cache hit key=de85a4e7 md5 ok len=1049962
```

但随后 App 反复重启（20:46:20、20:46:29、20:46:35、20:46:48、20:46:56），
AiQwMkv 的 homeContent 一次都没走完（没有 `native home homeContent done`）。

## 二、根因（两个，都是实测确认的）

### 根因 A：远程 jar 是 wexguard 加密 jar，native loader 是空的 → 崩进程

- 远程 jar（1,049,962 字节，md5 与 `;md5;` 一致）解开只有 5 个文件：
  `classes.dex`（40KB，107 个 `*Guard` 壳类）+ 两个 `wexguard_v7/v8.so` +
  `wexshinidie.guard`（986KB 加密体）。里面**没有** `Init$JsServer`，
  也没有 `JsExternalSpider`/`PyExternalSpider`/`PyServer`/`ServerManager`。
- 它的 `Init` 只有 3 个混淆字段（ClassLoader / DexClassLoader / Application），
  `getSpider(name)` 走 native `DexNative.getSpider(loader(), name)`。
  `DexNative` 的静态块把 `wexguard_v8.so` 解到缓存目录并 `System.load()`，
  `.so` 解密 `wexshinidie.guard` 后通过 JNI 提供真正的 spider。
- **崩的原因**：`Init.loader()`（DexClassLoader 字段）是 null，因为**没人调过
  这个 jar 的 `Init.init(Context)`**。WebMonkey 的 `JarLoader.load()` 故意不调
  （sojar 的 Init.init 会拉起它的 8082/8083/18080/18088 服务，不能和宿主抢端口），
  `SpiderJsServer.setJarInitApp` 只设了 Application 字段，没设 loader 字段。
  于是 `JarLoader.getSpider` → `new AiQwMkvGuard()` →
  `BaseSpiderGuard` 字段初始化调 `DexNative.getSpider(null, ...)` →
  **native 层崩进程**。Java 的 catch 抓不到 native 崩溃，所以日志里既没有
  `loaded api=` 也没有 `homeContent fail`，只有重启。
- 另外：AiQwMkv 是 `csp_AiQwMkvGuard`（Java Guard 源），**不是** JS 聚合源。
  aiwex.json 里所有源都是 `csp_*Guard`，没有 csp_PY。所以之前报的
  `ClassNotFoundException: Init$JsServer` 对 AiQwMkv 只是个干扰项——
  真正拖住它的是上面这个 null loader 崩溃。JsServer 缺失只影响 JS 聚合源。

### 根因 B：JsServer/PyServer/ServerManager 只在用户自己的 jar 里，App 没有

- 宿主 App 自己**没有** `com.github.catvod.spider.Init$JsServer`（fix6 的
  Class.forName 失败已证明，本轮又确认一次）。
- 远程 jar（wexguard）里也没有。所以 JS 聚合源（csp_PY，ext 是 js）要走的
  8083 JsServer 在哪都找不到，JS 聚合源起不来。
- 用户方向（2026-12-03 21:03）：**不再运行时从外部 jar/zip 里找，直接把
  JsServer/PyServer/ServerManager 从 sojar 源码固化进 WebMonkey 项目**，
  编进 App。以后不管加载哪个线路的 jar，这些服务都是 App 自带的。

## 三、修法

### 1. Guard jar 初始化（JarLoader + SiteApi，2 处）

- `libs/catvod/.../JarLoader.java`：新增 `initGuardJar()`。
  用 jar 自己的 DexClassLoader 试加载 `com.github.catvod.spider.DexNative`：
  有 → 是 Guard jar，调 jar 的 `Init.init(appContext)`（只设两个字段，
  不起任何服务，安全）；没有 → 不是 Guard jar，直接返回 true，sojar 不动。
  结果按 jar 缓存（成功失败都记，不反复调 native 初始化）；换了 jar 时重置。
- `spider/SiteApi.java`：`getSpider` 里 `jarLoader.load()` 成功后调
  `initGuardJar()`；返回 false 时抛 `IllegalStateException("guard jar init failed: ...")`，
  让 homeContent 记 fail、返回 `{}`，**不要走到 native 调用崩进程**。

### 2. 固化（新文件 Wm*，包名 `com.github.warren_bank.webmonkey.spider`）

全部来自用户发过的 sojar 源码 `~/workspace/user/files/spider_0_4atf.zip`
（`/tmp/sojar-check/`，只搬 JsServer/PyServer/ServerManager 这一条线，
Init.java 其他东西、MusicUiManager 那些都没搬）：

| 新文件 | 行数 | 来源 | 作用 |
|---|---|---|---|
| `WmProxy.java` | 113 | sojar `Init$Proxy` | OkHttp 代理（含 m3u8 改写），JsServer/PyServer 共用 |
| `WmJsServer.java` | 500 | sojar `Init$JsServer` | **8083**，JS 聚合源（csp_PY）跑 js 脚本 |
| `WmPyServer.java` | 381 | sojar `Init$PyServer` | **8082**，已搬进项目，**没起**（见下） |
| `WmJsSpider.java` | 773 | sojar `JsExternalSpider` | QuickJS 跑 js 蜘蛛，只供固化的 WmJsServer 用 |
| `WmServerManager.java` | 2574 | sojar `ServerManager.java` | **18080 + 18088** API 服务（见下） |

改动点（相对原版）：
- 类名/包名加 `Wm` 前缀，避免和 jar 里的同名类冲突；TAG 改名。
- `WmServerManager` 不再 `extends Spider`，静态 `start(Context)` 代替 `init()`；
  `SERVICE_BOOTED` 守卫，只起一次。
- `ObfuscationRegistry`（TVBox 宿主探测）没搬——WebMonkey 没有 TVBox 宿主类可探，
  下游全部按 null 优雅降级；`SjblHostAppReflector` 改成空桩。
- `WmSpiderInvoker`（新内部类）：读共享 SiteApi（`SpiderHelper.getApi`），
  线路切换后 `SpiderLine.applyLine` 会重建共享 api，所以 invoker 永远看到当前线路。
- `push_config` 改了：原版是往 TVBox 内存配置里推；这里是把推送的地址追加到
  `/storage/emulated/0/lz/lines.json`（http/clan 记 `url`，本地路径记 `file`，
  去重、临时文件+重命名，**不自动切换**——用户在浏览器 ⋮ → 选择线路里点一下就行，
  那里会调 fix60 的 `refreshLocalLines`）。
- 沙盒 jar 的 `bootSandboxInit` 是 Guard 感知的：Guard jar 调它的 Init.init
  （只设字段）；非 Guard jar 只设 Application 字段，**不调** Init.init
  （会拉起 jar 自己的服务、抢 8082/8083/18080/18088 端口）。
- `triggerUIRefreshByFeature`（TVBox EventBus/HomeActivity 反射）删了。
- `HttpGateway.LOOPBACK_ONLY=false` 保持原版（绑 0.0.0.0，局域网可达，见限制）。
- `acquireSystemLocks` 保持原版（PARTIAL_WAKE_LOCK + WIFI_MODE_FULL_HIGH_PERF
  随 App 生命周期持有，见限制）。
- `ConnTask` 的 `catch (Throwable ignored)` 改成记日志 + 回 500 JSON：
  原版静默吞异常、连接直接断开（客户端只看到空回复，没法定位）。

### 3. SpiderJsServer 重写（~60 行）

- `start(SiteApi api)` 不再用 `jarLoader.loadJarClass` 反射找 `Init$JsServer`，
  改成直接调固化的 `WmJsServer.start(api.getAppContext())`。
- `setJarInitApp` 那段反射（给 jar 的 Init 设 Application）**删了**——
  固化的 JsServer 不再需要 jar 的 Init。`attempted` 每进程只试一次的守卫保留；
  新增 `isRunning()`。
- 签名不变，SiteApi 不用改。调用时机不变：`SiteApi.getSpider` 里每次换 jar 都调，
  但 `attempted` 保证每进程只起一次。

### 4. App.java 启动接线（+16 行）

`App.onCreate` 里后台线程 `"wm-servers"` 调
`WmServerManager.start(appSelf)`，在 `SpiderPython.start` 之后。
一次就够（SERVICE_BOOTED 守卫）；绑定失败只记日志、不闪退。
⚠️ **git diff 里 App.java 应该只有这 ~16 行新增**；如果还有别的改动，
不要提交（这个文件上次改动是 fix25/fix51，别带上旧基线差）。

### 5. PyServer：已搬、没起

- App 现在**只起了 JsServer，没起 PyServer**（`SpiderJsServer` 的注释也这么说）。
  读代码确认过：App 的 py 源走 **Chaquopy 进程内**（`PyExternalSpider` +
  `SpiderPython.start`），不走 jar 的 PyServer（8082）。
- jar 的 PyServer（8082）只服务它自己的 `Ui.py_agg` 和 csp_PY 的 py 模式；
  WebMonkey 加载的配置里没有 csp_PY，`PY.java` 的 py 模式也用不到。
  所以 `WmPyServer` 随源码搬进来了、但没起；启动日志会写
  `Py=not-started(WebMonkey py 源走 Chaquopy)`。
- 直接 `.js` 文件源仍走原来的路（`SiteApi.getSpider` → 加载的 jar 的
  `JsExternalSpider`），不受影响；固化的 `WmJsSpider` 只供 8083 的 csp_PY 聚合用。

## 四、18080 / 18088 API 服务

`WmServerManager.start` 一次拉起三个：

| 端口 | 服务 | 主要接口 |
|---|---|---|
| **18080** | JarApiServer | `?ping`（pong）、`?log`/`?clear_log`/`?verbose`、`?sites`、`?site=KEY`（+`wd`/`ids`/`play`/`t`）、`/sy` 沙盒路由、`?inject`/`?overwrite`/`?set_home`/`?probe`/`?export_jar`（拷 jar 到 `/lz/jars/`）、`?push_config`（追加到 lines.json）、`/proxy` 媒体代理 |
| **18088** | SjblApiServer | `?ping`、`?load_config`/`?load_sandbox`、`?sites`、`?set_home`、`?site=KEY`（沙盒源） |
| **8083** | WmJsServer | `?sp=<js 文件绝对路径>` + `&t=`/`&wd=`/`&ids=`/`&play=`（JS 聚合源） |

## 五、验证

### 真 javac（JDK 17 + Android API 35 + stubs + 真依赖 jar）

- 改动版（9 个文件全编）与原版基线（webmonkey-ri）的**错误集合完全一致**：
  只剩 `App.java:10/:43`（缺 webview-gm 库）和 `SpiderPython.java`
  （缺 Chaquopy）——都是 VM 上本就缺的库，与 fix63 无关。
- **Wm*.java、SpiderJsServer.java、SiteApi.java、JarLoader.java：0 个新错误。**
- 依赖不用改：QuickJS 已是 App 依赖（`build.gradle` 有
  `wang.harlon.quickjs:wrapper-android:3.2.3`，AAR 带 arm64/x86_64 等 `.so`）；
  OkHttp 3.12.13 已是 libs/catvod 的依赖；gson / juniversalchardet 已有。

### JVM 实测（/tmp/fix63test/TestMain.java，19/19 全过）

宿主 JVM（无 Android 运行时），手写 `android.util.Log` / `android.util.Base64`
桩（放 classpath 最前面），真 json jar 排在 android.jar 前面：

| 项 | 结果 |
|---|---|
| 18080 `?ping` → pong（含 JarApiServer/18080） | ✅ |
| 18080 `?sites` / `?site=NOPE` / `?probe`（无 SiteApi 时快速失败，不卡住） | ✅ |
| 18080 `?log` | ✅ |
| 18088 `?ping` → pong | ✅ |
| 18088 `?sites` 空沙盒 total=0；`?load_config` 内联配置后 total=1、能查到 | ✅ |
| 8083 缺脚本 → 快速失败（Script not found / 500） | ✅ |
| 8083 五路（home/category/search/detail/play）→ 干净的 "JS 初始化失败" 错误类 | ✅（见限制） |
| WmProxy 转发本地 HTTP 服务（内容 + 200 OK） | ✅ |
| Guard 探测：含 DexNative 的假 jar 能识别、不含的识别不到 | ✅ |

实测中抓到的两个真问题（已修，都在包里）：
1. **类路径顺序**：android.jar 里有 `org.json.JSONObject` 的桩（抛 `Stub!`），
   一开始排在真 json jar 前面，导致 `errorJson` 一调就炸、网关空回复。
   JVM 测试必须把真 json jar 放 android.jar 前面。**真机不受影响**
   （Android 系统提供真的 org.json）。
2. **ConnTask 静默 catch**：原版 `catch (Throwable ignored)` 让请求失败时
   连接直接断开、客户端只看到空回复；已改成记日志 + 回 500 JSON。

### 真机待测（JVM 测不了的）

- **JsServer 真 JS 执行**：QuickJS 的 `.so` 是 Android/Bionic 编译的
  （依赖 `liblog.so`/`libm.so`/`libdl.so`/`libc.so`），桌面 JVM 加载不了
  （`UnsatisfiedLinkError: liblog.so`），所以 8083 上真跑 js 蜘蛛只能真机测。
  JVM 上只测到 HTTP 外壳 + 失败报错路径。真机验收：找个 csp_PY 的 JS 聚合源，
  看 home/category/search/detail/play 能不能走通。
- **Guard jar 全链路**：`JarLoader.initGuardJar` 的 DexClassLoader + native
  ARM `.so` 在 x86 JVM 上跑不了。真机验收：切到王二小线路，打开 AiQwMkv，
  应该不再重启、homeContent 能走完（`native home homeContent done`）。
  ⚠️ 残留风险：Guard 的 native 层仍可能拒绝 WebMonkey 的环境，
  Java 侧拦不住；如果还重启，把 `Download/spider-debug.txt` 里
  `guard jar init` 前后的行发来。
- 18080/18088 的 `?sites`/`?site=` 真机走共享 SiteApi（JVM 上无 SiteApi，
  只测到快速失败）。

## 六、已知限制

- 18080/18088 绑 **0.0.0.0**（跟原版一致），局域网内其他设备能访问；
  要只本机访问得把 `HttpGateway.LOOPBACK_ONLY` 改 true（没改，怕改了别的调用方）。
- 唤醒锁（PARTIAL_WAKE_LOCK + WIFI_MODE_FULL_HIGH_PERF）随 App 生命周期持有，
  原版行为；费电介意的话可以只在服务运行时持有（没改）。
- 18080 的 `?sites`/`?site` 在真机上走共享 SiteApi；线路切换后
  `SpiderLine.applyLine` 会重建共享 api，invoker 永远看到当前线路。
- `?inject`/`?overwrite`/`?set_home` 在 WebMonkey 上返回“不支持”
  （原版是 TVBox 内存配置操作，WebMonkey 没有那套）。
- `NonTvSpiderInvoker` 的 TVBox 穿透在 WebMonkey 上永远走不通
  （`getGlobalSiteList` 需要 TVBox 的类），沙盒源用 `load_config` 的内联配置。
- `WmJsSpider` 的 `js/lib/http.js` / `crypto-js.js` 是可选的
  （没有就去 `/storage/emulated/0/lz/js/lib/` 找，找不到就跳过，不影响启动）。
- 直接 `.js` 文件源仍走加载的 jar 的 `JsExternalSpider`（现有行为不变）。
- fix62 的下载/缓存/MD5 没动；播放器没动。

## 七、解压顺序与文件清单

**解压顺序：fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60 → fix61 → fix62 → fix63**
（fix63 不依赖 fix60/fix61 的文件，但按号从小到大解总没错；只解这一个包也行。）

包内 9 个文件（相对 webmonkey 根目录的 `android-studio-project/` 路径）：

```
APPLY_PHASE12_FIX63.md
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/App.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SiteApi.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderJsServer.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmJsServer.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmJsSpider.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmProxy.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmPyServer.java
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmServerManager.java
android-studio-project/libs/catvod/src/main/java/com/github/catvod/crawler/JarLoader.java
```

## 八、日志（真机验收看这些）

- 启动（`Download/spider-debug.txt`，经 GatewayLog）：`[boot] 启动结果: Jar=true Sjbl=true Js=true Py=not-started(WebMonkey py 源走 Chaquopy)`；失败时 `[boot] <名字> 启动失败: <原因>`。
  各服务监听成功时还有 `[JarApiServer] 已监听 0.0.0.0:18080` / `[SjblApiServer] 已监听 0.0.0.0:18088`。
- JsServer（spider-debug.txt，经 SpiderLog）：`native jsserver started from builtin WmJsServer`（成功）或 `native jsserver failed ...`（失败）。
- Guard jar（logcat，TAG=JarLoader）：成功 `guard jar Init.init called: <jar 路径>`；失败 `guard jar Init.init failed: ...`，随后 SiteApi 抛错，homeContent 记 fail、返回 `{}`（不崩进程）。
- 网关请求失败：`[JarApiServer] ConnTask 异常: ...`（带堆栈）。
