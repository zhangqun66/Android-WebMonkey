# 第 6 期 fix4：PY 源能跑了，路径型 api 的站也能进了

基线：phase6-fix3（仓库 commit 389ec8d，run #28 已绿）。
根因全部来自用户 2026-11-29 21:52–21:54 贴的 `Download/spider-debug.txt`。

## 一、改了什么

### (A) App 启动时先把 Python 预启动（`SpiderPython.java` 新文件 + `App.java`）
- 日志铁证：PY演示返回的 error 栏目原文是
  `PY加载失败: 初始化失败: ClassNotFoundException: com.chaquo.python.PythonPlatform`。
  jar 里的 `PyExternalSpider.ensureRuntime` 先调 `Python.isStarted()`，没启动才走自己的启动流程，
  而启动流程里写死了 `Class.forName("com.chaquo.python.PythonPlatform")`——这个类在 Chaquopy 17.2.0
  里根本不存在，改成了嵌套类 `Python$Platform`，`AndroidPlatform` 继承的也是它。
  jar 里其他反射用到的方法（`getModule` / `isStarted` / `getInstance`、`PyObject.callAttr` /
  `toJava` / `asList`）在 17.2.0 里都还在，只坏了这一个类名。
- 修法（**不用重编 jar**）：新增 `spider/SpiderPython.java`，`start(Context)` 里
  `Python.isStarted()` 为 false 时调 `Python.start(new AndroidPlatform(appContext))`；
  已启动就只记一行日志直接返回；启动失败只记日志、不抛异常、不让 App 崩。
  `App.onCreate` 里在 `SpiderRuntime.init(this)` **之前**调 `SpiderPython.start(this)`——
  顺序不能换：第一个 `PyExternalSpider.init` 跑起来的时候 Python 必须已经就绪，
  这样 jar 的 `ensureRuntime` 开头 `isStarted()` 一查是 true，直接跳过那段坏掉的反射。
  Chaquopy 的类由第 2 期加的 Gradle 插件提供，不用加新依赖。
- 日志：启动成功记 `native python prestart started`，已启动记 `native python prestart already`，
  失败记 `native python prestart failed <原因>`。
- 顺带：`sojar-patch/PyExternalSpider-ensureRuntime.md` 给了 jar 侧的根治写法（按名字+参数个数
  找 `start` 方法，不按类名找），**只是个补丁说明，不用放进工程**——只有以后重新编译 sojar.jar
  时才需要它，fix4 不靠它也能跑。

### (B) api 是文件路径的站走外部蜘蛛（`SiteApi.java` 的 getSpider，`SpiderConfig.java`）
- 日志铁证：aa.json 里 `文件解析`、`小精灵py` 这类站的 api 是 `csp_../py/sy/文件.py`，
  原代码去掉了 `csp_` 就直接拼类名 `com.github.catvod.spider../py/sy/文件.py` 去加载，
  报 `ClassNotFoundException`。路径不是类名。
- 现在 getSpider 里（只改这一处，JarLoader 不动）：去掉 `csp_` 后，名字以 `.py`
  （大小写不敏感）结尾就走 jar 里的 `PyExternalSpider`，以 `.js` 结尾就走
  `JsExternalSpider`，ext 传解析后的绝对路径。相对路径按配置文件所在目录解析
  （和 fix3 的 spider 解析同一规矩，`SpiderConfig` 里新增 `resolveApiPath`；
  配置文件在 `/lz/aa.json`，`../py/sy/文件.py` 解析成 `/storage/emulated/0/py/sy/文件.py`；
  URL 线路没有本地目录，相对路径按 `/storage/emulated/0/lz/` 解析；绝对路径和 http(s) 不动）。
  记一行日志：`native line: py/js api resolved ../py/sy/文件.py -> /storage/emulated/0/py/sy/文件.py`。
  jar 里没有 `PyExternalSpider` / `JsExternalSpider` 时，`ClassNotFoundException`
  会原样报出来（带类名），不吞掉——到时看日志就知道缺的是哪个类。
- `测试` 站（api=`csp_Youtube1`）报的错不是代码问题：yt.jar 里确实没有 Youtube1 这个类，
  是配置和 jar 对不上，本轮不修——要么把 yt.jar 换成含 Youtube1 的版本，要么把这条站从 aa.json 里去掉。

### 本轮没动的东西
- 没动 SpiderRuntime 启动验证、SpiderLog、SpiderBridge、SpiderLine、Gradle 文件、界面和播放器；
  没加新依赖；demo.py / demo.js 没改（还是 fix3 那版），所以本轮 zip 里没有 `spider-demo/`。

## 二、安装（Termux 里）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix4.zip
git add -A
git commit -m "phase6 fix4: python prestart + py/js path api"
git push
```

然后去 GitHub Actions 看新跑出来的 run（绿了再装）。装 APK 时**直接覆盖安装，不要先卸载**
（卸载会把“所有文件访问”权限清掉）。

**装之前先把演示源文件重拷一遍**——上次日志里 js-demo 的 pg=2、3、4 还在返回同样的 3 条，
说明手机上的 demo.js 还是没带 `pg>1 返回 []` 的旧版：

```bash
mkdir -p /storage/emulated/0/lz/py /storage/emulated/0/lz/js
cp ~/webmonkey/spider-demo/demo.py /storage/emulated/0/lz/py/demo.py
cp ~/webmonkey/spider-demo/demo.js /storage/emulated/0/lz/js/demo.js
```

（`spider-demo/` 是 fix3 的 zip 解压出来的；如果 `~/webmonkey/spider-demo/` 不见了，
重新解压一次 fix3 的 zip 就有。）

## 三、验收步骤

1. **PY演示（内置线路）**：点菜单「影视」→ 内置线路 → 站点下拉选 PY演示。
   首页应显示 5 个栏目（今日说法、新闻联播、百家讲坛、焦点访谈、开讲啦），不再出现 `tid=error` 的栏目。
   日志里 App 启动时应有 `native python prestart started`（或 `already`）。
   注意：`/storage/emulated/0/lz/py/demo.py` 必须在（之前已经确认过在），不然还是报“py 文件不存在”。
2. **路径型 api 的站（aa.json 线路）**：选线路窗口选 aa.json → 站点下拉选「文件解析」或「小精灵py」。
   日志里应有 `native line: py/js api resolved ../py/sy/文件.py -> /storage/emulated/0/py/sy/文件.py`
   （小精灵py 同理，`../py/sy/小精灵3.py -> /storage/emulated/0/py/sy/小精灵3.py`）。
   之后分三种情况，都是正常的下一步判断，不用慌：
   - 能出栏目和节目：通了。
   - 报 `py 文件不存在: /storage/emulated/0/py/sy/文件.py`：路径解析对了，是手机上这个位置确实没这个文件——
     按解析出来的绝对路径把 py 文件放过去就行（`../` 是从 `/lz/` 往上一级，指 `/storage/emulated/0/py/`，不是 `/lz/py/`）。
   - 报 `ClassNotFoundException: ...PyExternalSpider`：yt.jar 里没有这个类——把报错行贴回来，
     到时再看是换 jar 还是别的办法。
3. **js-demo 翻页**：进 JS演示，滑到底部只加载一次第 1 页的 3 条，pg=2 起返回空、不再重复出同样的 3 条。
   **这一步只有重拷了 demo.js 才有效**（上面第二步的 cp 命令）；没重拷还是老样子，别当成代码问题。
4. **bb.json 再试一次**：选线路窗口选 bb.json——fix3 的 ext 对象修复上次还没在真机上试过。
   应该不再报 `JsonSyntaxException ... $.sites[16].ext`，能进它的站。如果还报解析错，把新报错行贴回来，
   Gson 报错会指名下一个有问题的字段路径，按同一个办法再修。
5. fix3 已验证过的别回退：aa.json 58 个站正常进（`spider resolved ./yt.jar -> /storage/emulated/0/lz/yt.jar`），
   切回内置线路首页回到 3 个站（`line applied: builtin sites=3`）。

## 四、已知限制

- **type=4 的站不支持**：aa.json 里的“爱瓜”“数据暴露”这类 type=4 的站，点进去仍会报
  `phase 1 only supports type 3`。要支持得先拿到一条 type=4 的站的完整 JSON 样本（之前问过，还没拿到）。
- **`测试` 站（csp_Youtube1）**：yt.jar 里没有这个类，是配置和 jar 对不上，不是代码 bug。
- **URL 线路的相对路径**：从 http(s) 链接下载的配置里，spider 写相对路径仍不支持（fix3 的老限制）；
  api 写相对路径时按 `/storage/emulated/0/lz/` 解析，不一定是用户想要的目录——URL 线路请尽量写绝对路径。
- App 启动时会多一次 Python 初始化（一次性的，启动可能比原来慢一点点）。
