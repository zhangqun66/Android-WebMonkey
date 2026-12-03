# APPLY_PHASE12_FIX72 — 启动 8082 PyServer

## 用户报的问题

调用 8082 的 API 显示没有启动（`8082调用api会显示没有启动`）。

## 根因

fix63 把 sojar 的 PyServer 搬进来叫 `WmPyServer.java`（381 行，端口 8082），
但当时没起——`WmServerManager.start` 只拉了 JarApiServer（18080）+
SjblApiServer（18088）+ WmJsServer（8083），PyServer 不在里面；启动汇总日志
还写死了 `Py=not-started(WebMonkey py 源走 Chaquopy)`。8083/18080/18088
是 App 启动时就起的，8082 是唯一没起的。所以调 8082 必然显示没启动，
不是网络/权限问题，是根本没监听。

## 改动（2 个文件，基底都是 fix63 版，之后没人动过这两个文件）

### 1. `spider/WmServerManager.java`（唯一的功能改动）

`start()` 里和 JsServer 并排加一行：

```java
safeStart("PyServer", () -> WmPyServer.start(context));
```

启动汇总日志改成报真实状态：

```java
+ " Py=" + (WmPyServer.isRunning() || WmPyServer.isStarting()));
```

原来写死的 `Py=not-started(WebMonkey py 源走 Chaquopy)` 删掉；
“PyServer 不拉”那两处注释同步改掉。

### 2. `spider/WmPyServer.java`（只改头注释，逻辑一行未动）

把“WmServerManager 启动时不拉它……所以没起”改成 fix72 已起的说明。
`start()`、`initPythonEnv()`、请求处理、`shutdown()` 全都没动。

### 为什么放在 WmServerManager.start 里，而不是 App.java

App.java 的 `wm-servers` 线程里只调了 `WmServerManager.start(appSelf)`；
WmJsServer（8083）本身也是在 `WmServerManager.start` 内部用
`safeStart("JsServer", ...)` 拉起来的，不是在 App.java 里。
所以把 PyServer 加进 `WmServerManager.start`，就是和 JsServer 真正并排：
所有固化服务都在一个地方起，启动汇总日志也在同一个地方报 Py 状态。
App.java 不用改（它调的 `WmServerManager.start` 本来就在 `wm-servers`
后台线程里跑，PyServer 照样是 App 启动时起）。

## 为什么安全起（起它不冲突、不缺条件）

- `WmPyServer.start(Context)` 本来就是现成的静态入口，有
  `isRunning`/`starting` 单飞标志，重复调是 no-op；它自己起
  `WmPyServer-boot` 后台线程就返回，不阻塞启动线程。
- 它用反射找 Chaquopy（`Class.forName("com.chaquo.python.Python")`），
  `SpiderPython.start(this)` 在 onCreate 主线程里早就把 Python
  运行时预启动了，所以 `initPythonEnv` 里 `isStarted()` 为 true，
  只取实例，不另起 Python 运行时，不和 Chaquopy 冲突。
- App 自己的 py 源仍走 Chaquopy 进程内跑（WmPySpider），不走 8082；
  8082 只是多一个 HTTP 入口（jar 的 Ui、csp_PY 的 py 模式、外部调 API），
  两边共享同一个 Python 运行时，互不干扰（sojar 原版就是这么并存的）。
- `tryKillOldOccupant()` 只有在 8082 已有监听者时才发 shutdown；
  用户确认现在 8082 没人在听，所以是个 no-op。
- `safeStart` 把每个服务包起来：PyServer 起失败只记一条
  `[boot] PyServer 启动失败`，不影响 18080/18088/8083；反过来也一样。

## 验证

- 真 javac（JDK 17 + Android API 35 android.jar + tools/libs 依赖 +
  tools/stubs/src 桩）：改后版与 fix63 基线同命令编译，
  **两边都是 100 个错误、归一化后逐行 diff 完全一致，0 个新错误**；
  没有任何错误提到 WmPyServer/PyServer/start()。
  （100 个全是缺依赖的旧错：okhttp3、gson、quickjs wrapper、
  universalchardet、缺 app 类。）
- JVM 实测 5/5（桩 Chaquopy + 桩 okhttp3 + 桩 android.util.Log，
  真跑 `WmPyServer.start` + 真绑 8082）：
  1. `start()` 调两次，`isRunning=true`（单飞标志有效，第二次 no-op）；
  2. 新 boot 日志表达式 `isRunning() || isStarting()` 得 `Py=true`；
  3. `GET /` 回 `HTTP 200 {"code":500,"msg":"Missing sp"}`；
  4. `GET /?sp=nonexistent_xyz` 回 `HTTP 200`（整条请求链路通，走到底）；
  5. `GET /?do=shutdown` 回 `OK`，8082 释放，`isRunning=false`。

## 解压顺序

…→fix69→fix70→fix71→**fix72 最后解**。
fix72 只动上面 2 个文件，和 fix71（MusicBridgeServer +
SpiderMpvPlayerActivity）不重叠；App.java 不在包里，不用动。

## 真机验收

1. 重启 App，`Download/spider-debug.txt`（或 logcat）里启动汇总变成
   `[boot] 启动结果: Jar=true Sjbl=true Js=true Py=true`
   （原来 Py 那项是 `not-started(...)`）。
2. 手机上 `curl http://127.0.0.1:8082/` 有响应（无参回
   `{"code":500,"msg":"Missing sp"}` 即证明在听）；之前调 API
   显示“没有启动”的地方现在不再报。
3. 8083/18080/18088 照旧（JsServer、线路载入、?sites 都正常）。
4. py 源照旧（本地 py 文件直接跑，走 Chaquopy，不走 8082，不受影响）。
5. `/storage/emulated/0/lz/py_port.txt` 里是 `8082`。

## 已知限制

- 8082 和 18080/18088 一样绑的是通配地址（局域网可达），不是只绑本机。
- 如果 8082 已被别的进程占着，`tryKillOldOccupant()` 会先给占位者发
  shutdown（sojar 原版行为）；正常情况没人占，是 no-op。
- `?sp=` 请求要的 .py 文件在 `/storage/emulated/0/lz/py/sy/` 下，
  文件不在就回 `{"code":404,"msg":"Load failed"}`（和原来设计一致）。

## grep 检查（解压后在 ~/webmonkey 里跑）

```
grep -c 'safeStart("PyServer"' android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmServerManager.java
# 期望：1
grep -c 'not-started' android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmServerManager.java android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmPyServer.java
# 期望：0
grep -c 'WmPyServer\.start(context)' android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/WmServerManager.java
# 期望：1（代码里 1 处；再加注释里 1 处提到 WmPyServer.start，不计）
```

## 提交信息

```
phase12 fix72: start PyServer 8082 at boot
```
