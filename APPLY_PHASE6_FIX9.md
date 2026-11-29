# Phase 6 fix9：JsServer Init 字段只认精确的 Application 类型

## 这包修了什么（只修这一件）

**JsServer 设 Init 字段又挑错了**：fix8 把 `setJarInitApp` 改成枚举 Init 全部字段、按“Application 或 Context 类型”挑，结果 07:53 日志里还是失败：

```
native jsserver init fields: [$_6cbT45Xo36Ts3WC:ExecutorService, UqYxUoTIm7Y8fIkHdf2Q:Handler, k3UYInYKWw_U8Dq_V2i:Activity, n7TcMmxK4yibAm:Application, pnjK4pf13e:AtomicBoolean]
native jsserver jar Init.app failed java.lang.IllegalArgumentException: field com.github.catvod.spider.Init.k3UYInYKWw_U8Dq_V2i has type android.app.Activity, got com.github.warren_bank.webmonkey.App
```

根因：手机上的 sojar.jar 是 ProGuard 混淆过的构建，字段名全是随机串。fix8 的条件 `Application.class.isAssignableFrom(t) || Context.class.isAssignableFrom(t)` 把 Activity 也放进来了——Activity 本身就是 Context 的子类，声明顺序在前的 Activity 字段 `k3UYInYKWw_U8Dq_V2i` 先被挑中，往 Activity 类型字段里塞 Application 实例，直接报 IllegalArgumentException。正确的目标只有一个：`n7TcMmxK4yibAm:Application`。

修法（只改 `SpiderJsServer.java` 一个文件）：`pickInitAppField` 只认类型**精确等于** `Application.class` 的字段（`f.getType() != Application.class` 直接跳过），有多个时优先名字含 app，否则取第一个。设成功打 `native jsserver jar Init.<字段名> set`；一个都没有打 `native jsserver jar Init.app not found fields=[...]`。字段清单日志 `native jsserver init fields: [...]` 不变。`JsServer.start` 其余行为不变——这行失败时服务照样起了（`native jsserver started`），所以这只是把 `Init.context()` 真正补上，让 jar 里不防 null 的路（Init.readAsset、SoLoader.load）不再撞上 null。

## 安装（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix9.zip
git add -A
git commit -m "phase6 fix9: jsserver init field must be exactly Application"
git push
```

等 Actions 变绿后下载 APK（运行页底部 Artifacts → apk），解压出 APK **直接覆盖安装，别先卸载**（卸载会把“所有文件访问”权限清掉）。

## 验收

1. **JsServer**：启动日志里应该有 `native jsserver init fields: [...]`，紧接着是 `native jsserver jar Init.n7TcMmxK4yibAm set`，不再有 `IllegalArgumentException` 那行。
2. **JS聚合请这次实测一次**：进 JS聚合，点一个分类，看出不出数据——之前几轮日志里一次都没测到，JsServer 是不是真的在给 JS 分类供数据，全靠这一次验证。

## 已知限制（这轮不修）

- **华视影院 TG 分类未修**：fix8 的 ext 保留没起作用——07:53 日志里没有 `py ext kept` 行，说明 bb.json 里该站的 ext 本来就是空的，TG 分类是 tg_api.py 脚本自身返回的，不是从配置里丢的。想继续查需要用户提供 tg_api.py 文件（`/storage/emulated/0/lz/py/sy/tg_api.py`），看它的 homeContent 到底从哪拿分类。
- **UVod 还是空的**：`categoryContent PY聚合 tid=0@@UVod pg=1 ok len=0`，jar 里 PY.java 把异常吞了，宿主侧看不到原因。请在 Termux 跑 `ls -l /storage/emulated/0/lz/py/sy/ | grep -i uvod` 看 UVod.py 文件在不在，把结果告诉我们。
- **推流播放卡顿未修**：油管推流 1080P 这次 10 秒就 prepared（07:54:10，1920x1080），说明 Go 中继时好时坏；用户还问“数据能出来为什么播不了、是不是直播流”——需要用户做 curl 诊断（对 127.0.0.1:8765 的播放地址 curl -I 看响应头，确认是不是分片直播流），这一轮不动播放器。
- **JsServer 换 jar 仍需重启**：服务每个进程只起一次，服务的是 `/lz/js`，如果中途换了别的 jar，服务里缓存的还是第一个 jar 的 `JsExternalSpider`；要换就重启 App（fix7 已有）。
- **播放器还是 MediaPlayer**：exo/media3 那条线已停，这包没动。
