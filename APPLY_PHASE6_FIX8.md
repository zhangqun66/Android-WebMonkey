# Phase 6 fix8：py ext 保留 + JsServer Init 字段自发现 + 播放超时弹框 + 分类连发合并

## 这包修了什么

1. **华视影院拉错分类（A，用户报的 bug）**：bb.json 里华视影院是 py 路径源（api 是 `../py/sy/tg_api.py`），首页 class=12，第一分类 AVYYguoji5，和 tgvidio（Java 的 csp_TgVideo）一模一样，用户说“把 tg 的分类拉进来了，分类列表是 tg 的数据”。根因在 `SiteApi.getSpider`：路径 api 分支原来把站点的 JSON ext 整个丢掉、只传解析后的文件路径当 ext。但 jar 的 `PyExternalSpider.ExtendConfig.parse` 支持 JSON 格式的 ext：`{"path": "...", "extend": <配置>}`，其中 extend 会原样传给 py 脚本的 init(cfg)。bb.json 里华视影院的 ext 如果带配置（频道列表之类），丢掉它 py 脚本 init("") 就回落到内置默认 TG 频道，首页就成了 TG 分类。现在：`.py` 且原始 ext 非空时传 JSON 形式——`path` 是解析后的绝对路径，`extend` 是原始 ext 原样（对象/数组直接嵌，普通字符串当字符串）；原始 ext 为空时保持老行为，只传纯路径。还加了一行日志 `native line: py ext kept site=<站名> ext=<原始 ext 前 200 字符>`，下次看日志就能验证这个假设到底对不对。`.js` 不动：读 jar 源码核对过，`JsExternalSpider.normalizePath` 不解析 JSON、只把 ext 当纯路径。
2. **JsServer Init 字段找不到（B）**：fix7 的 `setJarInitApp` 写死 `getDeclaredField("app")`，但手机上实际的 sojar.jar 是比我们手里源码更新的构建，它的 Init 类里没有 `app` 这个字段，每次启动都多一行 `native jsserver jar Init.app failed java.lang.NoSuchFieldException: No field app in class Lcom/github/catvod/spider/Init`。现在改成枚举 Init 的全部字段：先打一行日志列出字段名和类型（`native jsserver init fields: [name:type, ...]`），再挑一个类型是 `android.app.Application` 或 `android.content.Context` 的字段设成宿主 Application，优先名字含 app，其次含 context，其次第一个匹配的；设成功打 `native jsserver jar Init.<字段名> set`，一个匹配的都没有就打 `native jsserver jar Init.app not found fields=[...]`，不再打 NoSuchFieldException 的堆栈。`JsServer.start` 的其余行为不变——之前那行失败时服务照样起了（`native jsserver started`），所以这只是清掉报错行 + 尽量把 Init.context() 补上。
3. **播放超时给个出口（C）**：`SpiderPlayerActivity` 的 30 秒 prepare 超时原来只有 Toast（fix6 加的），用户在播放页等 30 秒才看到一句提示、还没有出口。现在改成弹系统 AlertDialog（framework 的 `android.app.AlertDialog`，不引新依赖）：标题“播放超时”，内容写清当前源和清晰度、30 秒没反应、可能是 Go 中继太慢或服务没起来；按钮两个——[外部播放器] 用当前 URL 调外部播放器打开，[知道了] 只关闭。超时后播放器本身不释放（保持 fix6 的行为，晚到的 prepared 还能接着播）；Toast 不再弹，免得框和 Toast 一起吵两次。Activity 正在退出时不弹框（防闪退）。
4. **分类连发再收一收（D）**：fix7 的在途去重只挡“还在跑”的，不管“刚跑完”的：07:05 日志里华视影院 AVYYguoji5 8 秒连发 10 次 `loadCategory(pg=1, reset=false)`，每次 1 秒就回来了，去重只挡掉其中 2 次。现在加两点：(1) `loadCategory` 的日志行里加上 extJson（截断 200 字符），即 `native home loadCategory tid=... pg=... reset=... ext=... seq=...`，下次看日志就能分清连发到底是同一个筛选值被重复点了，还是每次换了不同的筛选值；(2) 轻量合并——同一个 `(tid|pg|extJson|reset)` 键，如果上一次相同请求已经完成且不到 800ms，再次请求直接跳过并打 `native home loadCategory burst skip tid=... pg=...`。人正常点筛选两次间隔远大于 800ms，只有连点/滚动抖动才会撞上。在途去重的逻辑不动。

## 安装（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix8.zip
git add -A
git commit -m "phase6 fix8: py ext preserved + jsserver init field discovery + player timeout dialog + loadCategory burst guard"
git push
```

等 Actions 变绿后下载 APK（运行页底部 Artifacts → apk），解压出 APK **直接覆盖安装，别先卸载**（卸载会把“所有文件访问”权限清掉）。

## 验收

1. **华视影院**：切到 bb.json 的华视影院，首页分类不再是 TG 那套（AVYYguoji5 / DuanJuDM / DYPD_3……）。启动/切站日志里应该有 `native line: py ext kept site=华视影院 ext=...`，看 ext 里到底带了什么配置——如果分类还是 TG 的，把这行日志贴回来。
2. **JsServer**：启动日志里应该有 `native jsserver init fields: [...]` 和 `native jsserver jar Init.<字段名> set`，不再有 `NoSuchFieldException` 那行。JS聚合点分类应该出数据。
3. **播放超时**：油管推流 1080P 等 30 秒，应该弹出“播放超时”对话框，不再只是 Toast；点[外部播放器]能打开外部播放器，点[知道了]只关闭对话框。
4. **连发**：华视影院里快速连点筛选，不再刷出连续的 `loadCategory`，日志里应该出现 `native home loadCategory burst skip tid=... pg=...`；正常点筛选、换分类不受影响。

## 请用户先查一件事（UVod，这轮没修）

PY聚合的 UVod 还是空（`categoryContent PY聚合 tid=0@@UVod pg=1 ok len=0`）：jar 里 PY.java 把异常吞了，宿主侧看不到原因，这轮修不了。请在 Termux 跑：

```bash
ls -l /storage/emulated/0/lz/py/sy/ | grep -i uvod
```

看 UVod.py 文件在不在，把结果告诉我们——文件缺失是最可能的解释。

## 已知限制（这轮不修）

- **UVod 还是空的**：见上面，等用户查完文件再说。
- **JsServer 换 jar 仍需重启**：服务每个进程只起一次，服务的是 `/lz/js`，如果中途换了别的 jar，服务里缓存的还是第一个 jar 的 `JsExternalSpider`；要换就重启 App（fix7 已有）。
- **2160P / Go 中继慢**：不在这一轮。07:04 日志里油管推流 1080P 30 秒超时就是 Go 中继那次很慢，fix8 只给了超时一个出口（对话框 + 外部播放器按钮），没动播放器本身；内置播放器还是看 1080P/720P，2160P 用外部播放器。
- **ok.json 的 WexlaobaitingshuGuard**：sojar.jar 里没有这个类，是配置和 jar 对不上，代码修不了，换 jar 或改配置。
- **type=4 的站**（爱瓜、数据暴露、独播库py-t4）还是不支持，需要一个站的完整配置样本才能做。
- **播放器还是 MediaPlayer**：exo/media3 那条线已停，这包没动。
