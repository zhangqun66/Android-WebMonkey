# APPLY — 第 11 期 fix25-9978：宿主侧 9978 本地代理服务

## 这轮修什么

之前 `Proxy.getUrl()` 是个空壳：返回 `http://127.0.0.1:9978/proxy`，
但没有任何服务监听 9978。py/js 蜘蛛凡是返回 9978 播放地址的
（game_live 直播、斗鱼回看），MPV 连过去都没人接，播不了。
本轮把原版（FongMi/TV）的 9978 服务按最小规模搬到宿主：
本地起 HTTP 服务 → 按 siteKey 找到蜘蛛 → 调它的 proxyLocal →
把 `[status, contentType, body, headers]` 写回 HTTP 响应。

**基底**：fix24 树（`~/workspace/webmonkey-phase11-fix24/`）原样拷贝，
fix24 未动。本轮不碰 mpv 播放器、不改 jar、不建对话桥（另一条线）。

## 改了哪些文件（相对 fix24，正好 4 个）

| 文件 | 改动 |
|---|---|
| `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/ProxyHttpServer.java` | **新增**（396 行）。纯 JDK 的最小 HTTP 服务器（ServerSocket 实现，不引 NanoHTTPD、不加 Gradle 依赖）。端口扫描 9978..9998、accept 线程 + 每连接一个线程、请求头逐字节读到 `\r\n\r\n`（不超读进 body）、参数合并（query → headers → POST 表单，后者覆盖前者）、Dispatcher 分流、响应写回：InputStream 用 `Transfer-Encoding: chunked` 边读边写（8KB 块，绝不整段读进内存），byte[]/String 写 Content-Length，来源的 Content-Length/Transfer-Encoding 不转送。 |
| `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderProxyServer.java` | **新增**（135 行）。宿主侧服务入口：`start(SiteApi)` 每个进程只起一次（AtomicBoolean 守卫），绑上端口后调 `Proxy.set(port)`，失败只记日志（SpiderLog + Log.w，不崩应用）。内含 ProxyDispatcher：`do=ck` 直接回 200 "ok"（健康检查，不等 jar）；`do=py`/`do=js` 按 siteKey 找站点 → `SiteApi.getSpider(site)` → `spider.proxyLocal(params)`；其余 do（mqitv/bili/webdav/local）走 `JarLoader.proxy(params)`（jar 的 `Proxy.proxy`）。缺 siteKey/找不到站点/proxyLocal 回 null 一律抛异常，HTTP 层回 500（与原版“出错 500”一致）。 |
| `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SiteApi.java` | **只 +1 行调用**：`getSpider` 里 `SpiderJsServer.start(this)` 后面加 `SpiderProxyServer.start(this)`。和 JsServer 同一个启动点、同一个道理：App.onCreate 时还没有 SiteApi/jar，起不了。 |
| `android-studio-project/libs/catvod/src/main/java/com/github/catvod/Proxy.java` | **加端口状态**：`private static int port = 9978` + `set(int)`/`getPort()`，`getUrl(local)` 改用实际端口；`local=false` 时返回局域网 IP（纯 JDK 的 `NetworkInterface` 枚举，原版 `Util.getIp()` 的最小版，拿不到回 127.0.0.1）。服务未起之前默认 9978，和以前行为一致。 |

**不打进用户包的东西**（都在 staging 树里，仅供核对）：
- `tests-9978/TestProxyHttp.java`：桌面测试（见“验证”）。
- 为核对 API 签名从仓库临时取回的 `Spider.java` / `SpiderNull.java` /
  `SpiderLog.java` 已从树里删掉（它们是仓库原文件，不是改动）。

## 原版依据（读过的源文件，先写结论再写代码）

仓库：`zhangqun66/tvbox`（FongMi/TV，提交 5e292ceb）。
GitHub 搜索索引对这个仓库滞后，全部是直接 `get_file_contents` 读的。

| 源文件 | 建立的事实 |
|---|---|
| `app/src/main/java/com/fongmi/android/tv/server/Server.java` | `start()` 扫端口 9978..9998，`Nano(i)` 起服务，`Proxy.set(i)`。`getAddress(local)` = `"http://" + (local ? "127.0.0.1" : Util.getIp()) + ":" + Proxy.getPort()`。 |
| `app/src/main/java/com/fongmi/android/tv/server/Nano.java` | NanoHTTPD 子类；`serve()` 按 URL 前缀路由，`/proxy` → `server.process.Proxy`。 |
| `app/src/main/java/com/fongmi/android/tv/server/process/Proxy.java` | **响应契约的权威来源**。params = query 参数 + HTTP 头 + POST 体文件合并（后者覆盖前者）；调 `BaseLoader.get().proxyLocal(params)`；`rs[0]` 是 Response 就直接回，否则按 `[status:int, contentType:String, body:InputStream, headers:Map?]` 组分块响应，`rs[3]` 的头逐条加上；任何异常 → 500。 |
| `app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java` | `proxyLocal(params)` 按 `do` 分流："js"→JsLoader，"py"→PyLoader，其余→JarLoader。`getSpider(params)` 按 siteKey 在 VodConfig/LiveConfig 里找站点，找不到回 SpiderNull。 |
| `app/src/main/java/com/fongmi/android/tv/api/loader/PyLoader.java` | `proxyInvoke(params)`：没 siteKey 用最近那个蜘蛛，有 siteKey 按站点找。 |
| `catvod/src/main/java/com/github/catvod/Init.java` | 本仓库的 Init 只是 Context holder（WeakReference），**不是**老版带 `Proxy.handle` 的 Init；代理启动在 app 的 Server，不在 catvod Init。 |
| `catvod/src/main/java/com/github/catvod/Proxy.java` | 只是端口 holder：set(port)/getPort()/getUrl(local)。 |
| sojar 源码 `com.github.catvod.spider.Proxy.proxy(Map)` | `do` 分流："ck"→`[200, "text/plain", "ok"]`；"mqitv"→MQiTV.proxy；"bili"→Bili.proxy；"webdav"→WebDAV.vod；"local"→Local.proxy；默认 null。`init()` 先反射宿主 `com.github.catvod.Proxy.getPort()`，拿不到才扫 8964..9998 探 `http://127.0.0.1:<p>/proxy?do=ck`。 |
| sojar 源码 `PyExternalSpider.proxyLocal`（:486）/ `toProxyResponse`（:521）/ `toBytes`（:591） | py 的 localProxy 结果 → `toBytes(body)`：先 `toJava(pyObj, byte[].class)`，失败则 `toText(pyObj, "")` → UTF-8。**生成器/流对象转不成 byte[]，只能 str() 成垃圾**（见“已知缺口”）。 |
| sojar 源码 `JsExternalSpider.proxyLocal`（:1145）/ `doProxyLocal`（:1163） | JS 的 proxy 结果一律转成 `byte[]` 再包 `ByteArrayInputStream`（数组/对象/byte[]/其他都一样）；JS 流对象被 `String.valueOf(body)` 串化。同 py 一样的限制。 |
| `/tmp/gamelive/py/vod/game_live.py` `:627` localProxy | 回看分支回 `[200, "application/json", json.dumps(self._replay(...)), {"Cache-Control": "no-store"}]`；直播分支回 `[200, "video/x-flv", response["stream"], {...}]`，其中 `response["stream"]` 是 **Python 生成器**（`self.net.stream(stream)`，fix23/fix24 的 NetAdapter.stream 原样透传生成器）。 |
| `PY.java:701` `rewritePortOnly` / `:597` | m3u8 的 9978→10001 端口重写是 **PY 聚合器**的（"把 9978 换回 sProxyPort，保证 TS 也回代理"），**不是**基础 9978 服务的。基础服务不改 m3u8 正文。 |

## 请求/响应契约

**请求**（MPV/播放器发起）：
```
GET http://127.0.0.1:<port>/proxy?do=py&siteKey=<key>&<params>
GET http://127.0.0.1:<port>/proxy?do=js&siteKey=<key>&<params>
GET http://127.0.0.1:<port>/proxy?do=ck
```
- 参数合并顺序：query → HTTP 头 → POST 表单体（后者覆盖前者），与原版一致。
- game_live 用的参数：`live=douyu:<id>` / `live=huya:<id>` / `live=yy:<id>`（直播）、
  `replay=douyu:<id>&time=<unix秒>`（斗鱼回看）。js 蜘蛛的 proxy 同理（do=js）。
- 本服务也接受 POST（表单体当参数），播放器实际用 GET。

**响应**（按蜘蛛 `proxyLocal` 回的 `Object[]`）：
- `[0]` Integer 状态码（默认 200）；`[1]` String MIME（默认
  `application/octet-stream`）；`[2]` body：InputStream → chunked 流式写回，
  byte[]/String → Content-Length 写回，null → 空 body；`[3]` 可选
  `Map<String,String>` 响应头（Content-Length/Transfer-Encoding 除外，由服务器定）。
- 分流失败：缺 siteKey、站点不存在、蜘蛛为 null、proxyLocal 回 null、
  jar proxy 回 null → 500；非 `/proxy` 路径 → 404；不支持的方法 → 405。
- 每次响应都带 `Connection: close`，处理完关连接（播放器下次请求重连）。

**启动**：不在 App.onCreate（那时没 SiteApi、没 jar）。在
`SiteApi.getSpider` 里 jar 加载成功后、和 `SpiderJsServer.start(this)`
同一位置调 `SpiderProxyServer.start(this)`。每个进程只起一次，
但 SiteApi 引用每次都更新。绑端口 9978..9998 扫，绑上哪个就
`Proxy.set(哪个）`，所以 `Proxy.getUrl()` 返回的永远是真实在听的地址。
绑不上（9978..9998 全占）只记日志，不崩应用；那时 `Proxy.getUrl()`
还是 9978 的地址，但没人听——和以前一样。

## 实现了什么 / 已知缺口

### 本轮已实现
- 9978 本地服务真实监听（端口扫描 + Proxy.set 实际端口）。
- `/proxy` 分流：ck 健康检查、py/js 按 siteKey 调蜘蛛 proxyLocal、
  其余 do 走 jar 的 Proxy.proxy。
- 流式 body：InputStream 用 chunked 边读边写，不整段进内存；
  byte[]/String 用 Content-Length；响应头透传（除长度类）。
- game_live 的回看分支（JSON 文本）能走通：`do=py&siteKey=game_live&replay=...`
  → 蜘蛛回 `[200, "application/json", json, {Cache-Control: no-store}]` → 原样回。
- m3u8 文本原样回：里面若是 9978 绝对地址会自己回来，若是相对地址则按
  m3u8 自身的 9978 地址解析，也会回来（不需要改写正文）。

### 已知缺口 1：直播 FLV 串流在 jar 的 proxyLocal 里就被毁了（最大缺口）
game_live 的直播分支回的是 **Python 生成器**（不是字节）。jar 的
`PyExternalSpider.toProxyResponse` 先 `toBytes(body)`：
`toJava(pyObj, byte[].class)` 对生成器抛错 → 回落 `toText(pyObj, "")`
→ `str(生成器)`。本机实测（模拟 jar 的 toBytes 两步）：
```
toBytes(generator) -> b'<generator object flv_stream at 0x7e24a6410b40>'
```
即直播 FLV 字节还没到本服务就已经被串化成 `"<generator object ...>"`
这种垃圾字节。本服务只能原样转发 jar 给回来的东西，**修不了这一步**。
所以：回看（JSON）、m3u8、字节/文本能通；**直播 FLV 经 spider.proxyLocal()
目前仍回垃圾**。JS 同理（`doProxyLocal` 对流对象 `String.valueOf`）。

后续轮次的修法（二选一，都不在本轮，因为要改蜘蛛加载架构、
桌面无 Chaquopy 验不了，只能装机验）：
- **A. 反射直调**：从 `PyExternalSpider` 的 `pyModule` 字段
  （private Object，唯一 Object 类型实例字段，混淆后仍可按类型发现，
  同 SpiderJsServer 的做法）拿到 Chaquopy PyObject 蜘蛛实例，
  直接 `callAttr("localProxy", params)`，再用 Chaquopy 把生成器
  逐个 `next()` 出来写进 HTTP 响应。
- **B. 宿主第二实例**：宿主自己用 Chaquopy 再加载一份同名 py，
  直接调它的 localProxy（不走 jar 的 PyExternalSpider），生成器
  在宿主侧迭代。代价是同站点两份 py 实例（内存、状态各一份）。

### 已知缺口 2：m3u8 正文重写不在本轮（按设计，不算 bug）
原版把 m3u8 里的 9978 换成 10001 的那段（PY.java `rewritePortOnly`）
是 **PY 聚合器**的端口映射，聚合器本身不在本轮范围（任务明确排除）。
基础服务不改 m3u8 正文；9978 绝对地址和相对地址都能自己回来。
聚合器以后做的时候再加这段。

### 已知缺口 3：没 siteKey 不 fallback 到“最近蜘蛛”
原版 PyLoader 没 siteKey 时用最近那个蜘蛛；我们的 SiteApi 不记这个，
缺 siteKey 直接 500。我们的 py/js base 每次都带 siteKey（getProxyUrl
里拼的），实际走不到这条路。以后若有不带 siteKey 的调用再补。

### 其他（不在本轮）
- PY 聚合器（9978→10001-10003 重写、sp= 戳记）：不建。
- 对话桥（self.dialog / this.dialog）：另一条线。
- JsServer（8083）聚合里的新版 JS：不在本轮。

## 验证

### 桌面已验（本沙箱）
- **javalang**：`ProxyHttpServer.java`、`SpiderProxyServer.java`、
  `Proxy.java`、`SiteApi.java` 全部解析通过，0 失败；0 androidx；
  0 宿主 `package com.github.catvod.spider`；`->` 只有 SiteApi 里
  一处原有日志字符串（不是 lambda）。`tests-9978/TestProxyHttp.java`
  同样解析通过。
- **diff 范围**：相对 fix24 正好是上述 4 个文件（2 新增 + SiteApi 1 行
  + Proxy 端口状态），其余文件逐字节一致。
- **jar 的生成器串化**：本机 Python 模拟 jar 的 toBytes 两步
  （`bytes(gen)` 抛错 → `str(gen).encode()`），确认回
  `b'<generator object flv_stream at 0x...>'`——直播 FLV 缺口的机制已实证。

### 桌面没法验（沙箱无 javac/Android SDK）
- `tests-9978/TestProxyHttp.java` 是写好的桌面测试（纯 JDK 层）：
  假 Dispatcher 模拟分流，验 ck 200、回看 JSON+头透传、InputStream
  慢流 chunked 到齐、m3u8 原样回、缺 siteKey/未知站点/未知 do → 500、
  非 /proxy → 404、URL 编码参数。编译运行方法写在文件头注释里
  （需要 JDK：`javac -d /tmp/proxy-test …/ProxyHttpServer.java
  tests-9978/TestProxyHttp.java && java -cp /tmp/proxy-test TestProxyHttp`，
  期望 10/10 通过）。**本沙箱没有 javac，没跑起来**——有 JDK 的机器
  或 Actions 上可以跑；它测的只是纯 JDK 的 HTTP 层，不依赖 Android。
- POST 表单体解析在测试里没覆盖（只测了 GET；播放器实际用 GET）。

### 必须装机验（桌面验不了）
1. **服务起来没**：装机后进任意蜘蛛（先触发一次 `SiteApi.getSpider`），
   看 `spider-debug.txt` 有没有 `native proxy started port=9978`
   （若 9978 被占，会是 9979..9998 里的某一个）。
2. **ck 通没通**：手机浏览器或 Termux `curl
   "http://127.0.0.1:9978/proxy?do=ck"` 应回 `ok`。
   （若服务绑了别的端口，把 9978 换成日志里的端口。）
3. **斗鱼回看**：game_live 里斗鱼直播间详情 → 回看，应能拿到
   m3u8 播放地址并播（走的是 JSON 分支，不受 FLV 缺口影响）。
4. **直播 FLV**：预期仍失败（缺口 1），看日志/抓包确认回来的
   是 `"<generator object ...>"` 还是真 FLV——这一步是给后续
   绕过 jar 的轮次留证据。
5. **原有功能回归**：py/js 站分类、详情、播放（直连地址）不受影响；
   `Proxy.getUrl()` 变了但默认值仍是 9978，旧调用点不受影响。

## 应用方法

在 fix24 的基础上，把本轮 4 个文件按原路径覆盖/新增（2 个新增文件
在 `.../webmonkey/spider/` 下，1 个在 `libs/catvod/.../catvod/` 下），
其余文件不动；不要把 `tests-9978/` 打进包。推上去、Actions 变绿、
覆盖安装（别卸载，保住全部文件权限），按上面 5 条验收。
