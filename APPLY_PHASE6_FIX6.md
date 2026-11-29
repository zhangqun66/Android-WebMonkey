# Phase 6 fix6：base py 包 + JsServer 8083 + 播放准备超时

## 这包修了什么

1. **py 源报 `No module named 'base'`（A）**：华视影院（tg_api.py）、落雪py（LxClient.py）这些 .py 脚本开头都是 `import base` / `from base.spider import Spider`，`base` 是 FongMi/TV 的 Python 包（base/spider.py，py 脚本的基类），第 2 期故意没抄 FongMi 的 chaquo 源码，所以手机里根本没有这个包；jar 的加载器也只把脚本自己那个目录加进 sys.path。现在把 `base` 包打进 APK：`WebMonkey/src/main/python/base/spider.py`（FongMi 原文原样没改）+ 新加 `base/__init__.py`（只有一行 `from .spider import Spider`，所以 `from base.spider import Spider`、`from base import Spider`、`base.Spider` 三种写法都行）。Chaquopy 默认的 Python 源码目录就是 `src/main/python`，build.gradle 不用改。
2. **base/spider.py 要的两个 Java 类补上了（A）**：
   - 新加宿主类 `com.github.catvod.Proxy`（在 libs/catvod 模块里，**不是** jar 那个 `com.github.catvod.spider.Proxy`，包名红线没碰）：只有两个静态方法 `getUrl(boolean)` / `getUrl()`，都返回 `http://127.0.0.1:9978/proxy`——就是 jar 的 PyExternalSpider.detectProxyUrl 兜底的那个值。没有它，`import base.spider` 在 import 那行就失败。
   - libs/catvod 的 `Runtime.java` 加了 `activity()` 别名（就是调已有的 `getActivity()`），因为 base/spider.py 的 `getActivity()` 调的是 `Runtime.activity()`。
3. **sys.path 兜底（B）**：`SpiderPython.start` 启动完 Python 后，再用 jar 同款的 builtins.exec 写法把 `/storage/emulated/0/lz/py` 和 `/storage/emulated/0/lz/py/sy` 插到 sys.path 最前面——jar 的加载器只插脚本自己那个目录，脚本 import `/lz/py/` 下的公共模块会找不到。失败只记一行日志（`native python sys.path failed ...`），不影响 Python 本身。
4. **JsServer 8083 单独拉起来（C）**：JS聚合（csp_PY，ext 是 js）首页能出 class=29，但每个分类都返回空字符串，SiteApi 报 `JSONException: End of input at character 0`——JS 聚合脚本走的是 jar 的 JsServer（8083 端口的本地 HTTP 服务），我们一直没起它。新加 `SpiderJsServer.java`，App 启动时在 `SpiderPython.start` 之后调它，反射调 `com.github.catvod.spider.Init$JsServer.start(Context)`，它自己起后台线程绑 8083、绑不上自己重试 30 次。**没有调 jar 的 Init.init**（那个会把 PyServer、JsServer、JarApiServer、SjblApiServer、生命周期回调、音乐管理一起拉起来，不在这一轮）。
   - 空安全核对过（读 jar 源码）：`JsServer.start(Context)` 里 context 只用来取 SharedPreferences，而且有 `context != null` 的守卫；`getOrCreateSpider` 调的 `s.init(Init.context(), fullPath)` 里 Init.context() 是 null（jar 的 Init.init 没跑过），但 `JsExternalSpider.doInit(null, path)` 是空安全的——`ensureQuickJsLoaded` 根本不用 context，`readCached` 开头就是 `if (context != null)`，null 时直接走 `/lz/js/lib/http.js` 这些本地文件。
   - 尽管如此，起服务之前还是先反射把 jar 的 Init 单例的 `app` 字段（`Init.get()` + declared field `app`）设成宿主的 Application——因为 jar 里还有别的路不防 null（`Init.readAsset` 里的 `Init.context().getAssets().open(path)`、`SoLoader.load(Init.context())`、`Init.context().getFilesDir()`），设上 app 这些路就都不会撞上 null。反射失败只记一行日志（`native jsserver jar Init.app failed ...`）、继续起服务。
   - 日志：`native jsserver started` / `native jsserver already`（重复调）/ `native jsserver failed ...`。
5. **播放准备超时（D）**：127.0.0.1:8765 的地址（油管推流 2160P、Tg 音乐）Go 服务没跑时，prepareAsync 既不 prepared 也不 error，能干转 37 秒、21 秒没反应。现在 `SpiderPlayerActivity` 里 prepareAsync 后起一个 30 秒的定时器：30 秒内还没准备好就记一行 `native player prepare timeout url=...`，弹 Toast“播放超时，请换 1080P/720P 或用外部播放器”。**不释放播放器**——晚到的 prepared 还能接着播。prepared / error 到达、换集、退出页面时定时器都会取消。

## 安装（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix6.zip
git add -A
git commit -m "phase6 fix6: base py package + jsserver 8083 + prepare timeout"
git push
```

等 Actions 变绿后下载 APK（运行页底部 Artifacts → apk），解压出 APK **直接覆盖安装，别先卸载**（卸载会把“所有文件访问”权限清掉）。首次启动 Python 要解压新加的 base 包，第一次打开影视页可能比以前慢几秒，之后就正常了。

## 验收

1. **华视影院 / 落雪py**：切过去首页应该出分类了，不再报 `No module named 'base'`。日志里应该有 `native python sys.path added /lz/py /lz/py/sy`。如果报**下一个** `ModuleNotFoundError: No module named 'xxx'`，把那行贴回来——说明脚本还要别的模块，下一轮再补。
2. **PY聚合**：首页 class=77 不变，点分类应该出列表了（之前全是 len=0）。如果某个分类还是空，把那行的日志贴回来。
3. **JS聚合**：点分类应该出列表了，不再报 `JSONException: End of input at character 0`。日志里启动时应该有 `native jsserver started`。如果分类还是空，把日志贴回来。
4. **播放超时**：播油管推流 2160P（Go 服务没跑时），30 秒左右应该弹出“播放超时，请换 1080P/720P 或用外部播放器”，日志里有 `native player prepare timeout url=...`；换 1080P/720P 应该能播（上次 1080P 15 秒就 prepared 了）。

## 已知限制（这轮不修）

- **2160P 和 Tg 音乐还是播不了**：它们的播放地址是 `http://127.0.0.1:8765/...`，要手机上跑着 Go 服务（8765 端口）才行，现在没跑。这轮只加了个 30 秒超时提示，不再干转。把 Go 服务接进来是下一轮单独的事。
- **9978 代理没人接**：`Proxy.getUrl()` 返回的 `http://127.0.0.1:9978/proxy` 现在只是个地址，WebMonkey 里没有任何服务监听 9978。py 脚本平时走直连，不走这个代理，不影响正常播；只有脚本主动调 `proxyUrl()` 拼代理地址时才会撞上。代理服务以后单独做。
- **FongMi 的 runtime/ 没抄**：`base/spider.py` 里 `loadSpider()` / `loadModule()` 要用宿主的 `runtime` 对象（jar 没给它赋值），调了会在调用时失败；`danmakuUrl()` 要宿主 `Spider` 有静态 `danmakuUrl`（现在没有），弹幕相关调用也会失败。正常看分类、详情、播放不受影响——真有日志报出来再补。
- **type=4 的站**（爱瓜、数据暴露、独播库py-t4）还是不支持，需要一个站的完整配置样本才能做。
- **FLV 直播播不了**：系统自带播放器不支持 FLV，点“外部播放器打开”用别的播放器播。
