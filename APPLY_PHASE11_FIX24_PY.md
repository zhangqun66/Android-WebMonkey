# APPLY — Phase 11 fix24-py：PY 兼容新版写法（FongMi 迁移文档下一版 API）

## 目标

把 PY 侧兼容性从 fix23（game_live 用的已发布新版）扩展到《Python 爬蟲舊 API 遷移》说的**下一版**写法：`self.local`、`self.dialog`、`net.session/batch/ws/connect/getCookie/setCookie/getUserAgent/peek/refresh/cachedText`、`loadSpider` 修好、`net.json` 抛错对齐、`req` 的 `redirect/callTimeout/cookie` 选项。

基底：fix23 树（未动 fix23）。只改 Python，不动 Java。

## 改动文件（共 3 个 + 本文档 + 测试）

### 1. `android-studio-project/WebMonkey/src/main/python/base/net.py`（核心）

新增/改动：

- **LocalAdapter（新增，`self.local`）**：纯 Python 版小型持久化 JSON 键值。`get(key, default)` / `set(key, value)` / `delete(key)`，set/delete 返回 None，值必须 JSON 可序列化。内存 dict + JSON 文件落盘：文件在 App 的 `filesDir/spider-local/<siteKey>.json`（拿 `Runtime.activity().getFilesDir()`）；拿不到 filesDir 时（桌面测试 / 没有 Activity）只放内存。线程安全（Lock），写文件用 tmp + os.replace（防写一半）。
- **DialogAdapter（新增，`self.dialog`）**：**明桩**。调它抛 `NotImplementedError`，写明缺 Java 桥接；`close()` 是空操作。没有假装成功。
- **SocketAdapter（新增，`net.connect` 的返回值）**：包一层 websocket-client 连接。`send(data)`（str/bytes）、`close()`、`cancel()`、上下文管理器。`_replace(conn)` 供 connect 的重连用。
- **NetAdapter.session()**：返回新的 NetAdapter（自己的 `requests.Session` + 自己的缓存）。`with self.net.session() as s:` 可用；关闭只释放自己的请求/Cookie/缓存，不关父站点的。
- **NetAdapter.batch(requests, limit=4)**：顺序执行，返回结果按输入顺序；每笔 `{"url", "options"}` 都校验（url 必须是 str，options 必须是 dict）；limit 必须是正整数。空批次返回 `[]`。
- **NetAdapter.ws(url, options)**：单次 WebSocket 交换。连上等首条完整消息，返回和 req 一样的 dict 形状，`code` 为 101，`content` 是首条消息（str 或 bytes）。需要 `websocket-client`（pip）；没装时抛明确错误。**不先发数据**：FongMi 的 `wsParts`（Net.java `socket()` → `openSocket` → `NetExchange`）也是只连上等首条消息，options 只带 headers/cookies/timeout，不发订阅。
- **NetAdapter.connect(url, options, callback)**：持续 WebSocket。立即回传 socket，读线程把事件发给 callback：`open` / `message`（`content` 是 str 或 bytes，`binary` 标明是否二进制）/ `close` / `error`。`reconnect: True` 时意外断开重连（最多 5 次，间隔 1 秒，成功后重新发 `open`）。连接结束（本地关 / 对端关 / 出错）一定发一次 `close`；本地关和对端干净关不报 `error`，其它错误（超时、断连）先报 `error` 再报 `close`。**没有 FongMi 那种心跳管理**（`pingInterval`）：websocket-client 的 `create_connection` 不自动发 ping；要心跳得另加，见“仍有限制”。
- **NetAdapter.getCookie(url) / setCookie(url, cookie)**：session Cookie jar 版。getCookie 返回该 URL 的 Cookie 头（没有返回 `""`）；setCookie 用 `SimpleCookie` 解析 Set-Cookie 串，按 morsel 的 domain/path（缺省用 URL 的）存进 session jar，返回 True，非法输入抛错。**注意：这是 requests 的 session jar，不是 Android WebView 的 Cookie**——要读 WebView 的 Cookie 得 Java CookieManager 桥接，没做（见“仍有限制”）。
- **NetAdapter.getUserAgent()**：返回固定 Chrome UA 字符串。拿不到 App 的真实 UA（要 Java 桥接），已在注释里说明。
- **NetAdapter.peek(key)**：改成返回过期值（原来过期返回 None）。没有这项才返回 None。
- **NetAdapter.refresh(key, options, loader)**：改成立即返回 None、后台线程跑 loader 更新缓存（原来同步跑 loader 并返回新值）。失败时旧值保留。
- **NetAdapter.cachedText(key, options, loader)**：`ttl=0` 时不写缓存（直接返回，不存）。
- **NetAdapter.json(url, options)**：非 2xx 抛 `ValueError`（带状态码和 URL），无效 JSON 抛错，网络异常直接抛。原来非 2xx 返回空成功，已改掉。
- **NetAdapter.req 选项**：
  - `redirect: 0`：不跟随重定向（`allow_redirects=False`）；其它整数值抛错（目前只支持 0）。
  - `callTimeout`（毫秒）：和 `timeout` 取最小值作为 requests 超时。**这是近似**：FongMi 的 callTimeout 是整个请求的截止时间（包括重试/重定向），requests 的 timeout 是每次 socket 操作的超时；两者不等价，已在注释里说明。
  - `cookie: True`（默认）：自动带 session Cookie 并保存响应 Cookie；`cookie: False` 时用一次性 `requests.request`，不带也不存 Cookie。
  - `buffer` 0–3：0/缺省=str，1=有号 byte list，2=Base64，3=bytes；非法值抛错。已核对 FongMi `_parts`（buffer 3=bytes，其它非 str 转 list）。
  - `body`：str 或 0–255 整数 list；和 `data` 互斥（同时给抛错）。`postType` 支持 `json`（默认）/`form`/`form-data`（multipart 文本字段，`files=(None, value)`）。
  - `_timeout_seconds` 默认 15000ms → **10000ms**（迁移文档新默认值）。
  - `close()` 顺带清空缓存（原来只关 session）。
- **StreamReader**：`read(size=65536)` 带缓冲（size 校验 1..1048576，至多返回 size 字节，EOF 返回 None）；加了 `__enter__`/`__exit__`。

### 2. `android-studio-project/WebMonkey/src/main/python/base/spider.py`

- import 加 `DialogAdapter, LocalAdapter`。
- `__init__` 里绑 `self.local = LocalAdapter(self.siteKey)`、`self.dialog = DialogAdapter()`。注意：`__init__` 时 `siteKey` 还是 `""`（jar 不往 Python 里传），所以 local 目前所有站共用一个 `default` 文件（见“仍有限制”）。
- **loadSpider(name) 纯 Python 重写**：原来调 `self.runtime.spider(name)`，但 jar 加载器从不设 `self.runtime`，调它必 `AttributeError`。现在用 fix23 的 `loadModule` 载入同目录兄弟模块，取它的 `Spider` 类，实例化后把当前站点的 `net/local/js/dialog` 共享过去（不另建站资源），**不自动调子蜘蛛的 init**（迁移文档：调用方在 `init` 里显式调 `self.child.init(extend)`）。和 FongMi 的差别：没有 Runtime 注册表（不跟踪子蜘蛛的释放；子蜘蛛共用父站点的资源，随父站点一起释放），也不设 `runtime`。不是 Spider 子类的模块抛 `TypeError`。

### 3. `android-studio-project/WebMonkey/build.gradle`（1 行）

pip 块末尾加：

```
      install "websocket-client"
```

`websocket-client` 1.9.2 已核实是**纯 Python**（py3-none-any wheel，43 个文件，无编译扩展），Chaquopy 的 pip 安装不会有问题。只影响打包，不影响已装应用。

### 4. `tests-py/test_fix24.py`（不打进给用户的 zip）

桌面测试（18 个），跑法：`python3 tests-py/test_fix24.py`（需要 `websocket-client`，沙箱里用 `/tmp/ws-venv` 的 Python；系统 Python 没有 websocket-client，会跳过 ws 的真测）。结果：**18/18 通过**。

覆盖：local get/set/delete（+ 非法键/值抛错）、local 桌面内存模式、dialog 明桩、session 隔离（Cookie/缓存/关闭）、batch 顺序与校验、peek 读过期值、refresh 后台更新、cached ttl=0 不缓存、loadSpider 共享 net 且不自动 init、json 非 2xx/无效 JSON 抛错、req buffer 0–3、redirect 0、cookie False、body/postType、getCookie/setCookie/getUserAgent、ws 单次交换（本机回显服务器，server-push 场景）、connect 收发往返（open/message/close 事件）。

桌面测不了的：JsAdapter.eval（要 Chaquopy/QuickJS）、LocalAdapter 的 filesDir 落盘（要 Java Activity）、真实站点的端到端（4kvm 的 www.4kvm.top 从沙箱连不上，与 base 无关）。

## 仍有限制 / 明确是桩的（不要当成已实现）

1. **`self.dialog` 是明桩**。`com.github.catvod.utils.Dialog` **不在 sojar jar 里**（sojar 源码没有 Dialog.java，也没有 utils/ 包），宿主也没有可供 Python 调的对话框桥接。要实现：宿主侧加一个 Java 桥接（例如 `SpiderDialogBridge`），在 UI 线程弹 `AlertDialog`、等用户选完后把 `{button, values}` 以 JSON 返给 Python；再把 `DialogAdapter` 改成调它。这是 Java 工作，本轮没做（任务要求 Python only）。
2. **Local 按站隔离还没真隔离**。`siteKey` 在 `__init__` 时恒为 `""`（jar 不往 Python 里传 site key），所以目前所有站共用一个 `default.json` 文件。要真按站隔离，需要 Java 侧把 siteKey 注入进来（例如 JarLoader 在建 Spider 实例后设 `spider.siteKey = <key>`，或在 `__init__` 之后调一次 `local` 重绑）。这是 Java 工作，本轮没做；文件落盘本身已实现。
3. **getCookie/setCookie 是 session jar，不是 WebView Cookie**。要读/写 Android WebView 的 Cookie，需要 Java 桥接（`android.webkit.CookieManager`，或 com.github.catvod 的 Java 类）。本轮没做。
4. **getUserAgent 是固定字符串**，不是 App 的真实 UA。要拿真实 UA 需要 Java 桥接（WebView/UserAgent 工具类）。本轮没做。
5. **connect 没有心跳管理**。FongMi 的 `NetSocket` 有 `pingInterval`（options 的 `ping`）；websocket-client 的 `create_connection` 不自动发 ping。弹幕连接如果服务器要求心跳，蜘蛛得自己在 callback 里定时 `send` 心跳（game_live 的弹幕逻辑里如果有心跳，照常走 `socket.send`）。
6. **batch 是顺序执行**，不是并行。FongMi 用 Java 并行（limit 控制并发数）；我们顺序执行，limit 只校验。批次小的蜘蛛没区别；大批量会慢一些。
7. **callTimeout 是近似**。见上面：取 `min(timeout, callTimeout)` 当 requests 超时，不是真正的整请求截止时间。
8. **cached 的 `persist=True` 只放内存**（不落盘），下次启动重取。`cachedText` 同理。`refresh` 的后台更新失败时旧值保留。
9. **ws/connect 需要 `websocket-client`**。如果 build.gradle 那一行没加上，`ws`/`connect` 会在运行时抛明确错误（“needs the websocket-client pip package”），不会静默失败。`websocket-client` 1.9.2 已在沙箱 venv 里验证过（纯 Python，`create_connection` / `recv` / `send` / `close` 均可用）。

## 和 FongMi 原版核对过的点（GitHub connector，fongmi 分支）

- `runtime/net.py`（12,781 字节）：NetAdapter（session/batch/ws/connect/getCookie/setCookie/getUserAgent/refresh/peek/json/req/map/cached/cachedText）、LocalAdapter（get/set/delete，JSON 值，native 支撑）、JsAdapter、SocketAdapter、StreamAdapter、`_parts`（buffer 3=bytes，其它转 list）、`_cache_options`（ttl 必填，stale/persist 是 bool）、`_milliseconds`。
- `runtime/dialog.py`（1,842 字节）：DialogAdapter 调 `com.github.catvod.utils.Dialog` 的 `native.show(JSONObject, callback)` / `native.close()`，callback 收 `{button, values}`。
- `app.py`（4,817 字节）：bindNet 绑 ru.net/local/js/dialog；proxy 返回 `[status, mime, body, headers]`；danmaku 返回 stop 函数。
- `base/spider.py`（3,690 字节）：loadSpider 用 `self.runtime.spider(name)` + 共享 net/local/js/dialog；loadModule 用 `self.runtime.load_reference`。
- `runtime/loader.py`（17,874 字节）：Runtime.spider(name) 载模块、取 Spider 子类、设 `cls.runtime` / `cls.siteKey`、实例化、bind()；bind_helpers 把 net/local/js/dialog 共享给子蜘蛛。
- `runtime/` 里只有 dialog.py、format.py、loader.py、net.py——**没有 local.py**（LocalAdapter 在 net.py 里）。
- `catvod/.../net/Net.java`：`wsParts` → `parts(url, json, true)` → `socket()` → `openSocket` → `NetExchange`，等首个结果后返回；不先发数据。`connect` → `NetSocket`（有 `pingInterval`）。

## 验收（装机后）

1. 新版 py（例如 4kvm）能正常进首页/分类/详情/播放（已在桌面用 fix24 base 验过 4kvm 的 init + 全部新方法存在；真实站端到端等装机）。
2. 用 `self.local` 的 py：切源/重启后设置还在（filesDir 落盘）。
3. 用 `self.net.session()` 的 py：子 session 的 Cookie 不串到主站。
4. 用 `self.net.batch` 的 py：批量请求顺序正确。
5. 用 `self.net.json` 的 py：404/无效 JSON 时抛错，不再静默空成功。
6. 用 `self.net.ws` / `connect` 的 py（弹幕）：能连上，`websocket-client` 已打进包（如果报 “needs the websocket-client pip package”，说明 build.gradle 那一行没打进去）。
7. 用 `loadSpider` 的 py：子蜘蛛能调，不再 `AttributeError: runtime`。
8. 用 `self.dialog` 的 py：**会明确报错**（NotImplementedError），这是预期的——dialog 要等 Java 桥接。

## 不在本轮

- 9978 代理服务（单独立项）。
- JS 的 class 写法（fix24-js，另委派）。
- Java 改动（dialog 桥接、siteKey 注入、CookieManager 桥接、UA 桥接）——上面“仍有限制”里列了，见各条。
