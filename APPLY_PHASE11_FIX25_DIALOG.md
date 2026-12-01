# APPLY — 第 11 期 fix25-dialog：宿主 Java 对话框桥接（self.dialog）

## 目标

fix24 的 `self.dialog`（py）和 `this.dialog`（js）都是明桩（调了就抛
NotImplementedError / 明错）。本轮给 **py 侧**接上真正的 Java 桥接：
爬虫调 `self.dialog(options, callback)` 时，宿主在 UI 线程弹一个
AlertDialog，等用户选完，把 `{button, values}` 返给爬虫。**js 侧
`this.dialog` 仍是桩**——原因见“已知缺口”。

基底：fix24 树（`~/workspace/webmonkey-phase11-fix24/`）原样复制，
fix24 未动。本包只改 5 个文件（4 改 + 1 新），另附不打进包的桌面测试
`tests-dialog/`。

## 一、改动的文件

| 文件 | 改动 |
|---|---|
| `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderDialogBridge.java` | **新增**（896 行）。宿主对话框桥接，见下。 |
| `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/App.java` | +2 行：import + `onCreate` 里 `SpiderDialogBridge.install(this)`（在 `Runtime.init(this)` 之后）。 |
| `android-studio-project/WebMonkey/src/main/python/base/net.py` | `DialogAdapter` 由明桩改成调宿主桥接（照抄 FongMi 结构，类名换成宿主桥接）；文件头注释更新。 |
| `android-studio-project/WebMonkey/src/main/python/base/spider.py` | 仅注释更新（dialog 不再是桩）。 |
| `android-studio-project/WebMonkey/src/main/assets/spider-js-net-shim.js` | `__zakaDialog` 仍是桩，但报错文案和文件头注释改成写清真实原因（见“已知缺口”）。 |

`tests-dialog/`（不打进包，只在 staging 里）：
- `test_dialog.py` — DialogAdapter 桌面测试（stub `java` 模块），14/14 通过。
- `test_fix24_regression.py` — fix24-py 原套测试在 fix25 树上重跑，18/18 通过
  （其中 dialog 那一项按新行为改写：桌面无 `java` 模块，应抛 ModuleNotFoundError，
  而不是旧的 NotImplementedError）。

## 二、读过的源文件（合同来源）

读之前先说明：用户的 tvbox 仓库（zhangqun66/tvbox，FongMi/TV，最新提交
5e292ceb）是**旧快照**——它的 `catvod/utils/` 里没有 Dialog.java，App.java
里也没有 setDialog 调用。新版运行时的对话框接线在 FongMi/TV 的 fongmi
分支，合同以 fongmi 分支为准。

| 仓库 / 路径 | 证实了什么 |
|---|---|
| FongMi/TV fongmi `chaquo/src/main/python/runtime/dialog.py` | Python 侧合同：`DialogAdapter.__call__(options, callback=None)` 校验 options 是 dict、callback 可调用；用 `from java import jclass` + `dynamic_proxy` 实例化 `jclass("com.github.catvod.utils.Dialog")()`，调 `native.show(JSONObject(options_json), callback_proxy)`；返回 `None if result is None else json.loads(str(result))`；`close()` 置 closed 并调 native.close()；`_callback` 把 Python callback 包成 `Dialog$Callback` 的 dynamic_proxy，`onAction(event)` 解析 event JSON、调 Python callback、把返回的更新 dict 转 JSONObject（非 dict 抛 TypeError）。 |
| FongMi/TV fongmi `catvod/src/main/java/com/github/catvod/utils/Dialog.java` | Java 门面合同：`final class Dialog implements AutoCloseable`；`show(JSONObject)` / `show(JSONObject, Callback)`；**主线程调 show 抛 IllegalStateException**（"Dialog.show requires a worker thread"）；options 为 null 抛 IllegalArgumentException；已 close 抛 IllegalStateException；内部调 `Runtime.dialog(options.toString(), callback)` 拿 CompletableFuture<String>，工作线程在 BlockingQueue<Runnable> actions 循环里等（take 前后有 CallTimeout 挂起/恢复），回调在工作线程上跑、更新喂回去；`close()` 取消所有挂起请求；嵌套 `interface Callback { JSONObject onAction(JSONObject event) throws Exception; }`。 |
| FongMi/TV fongmi `catvod/src/main/java/com/github/catvod/Runtime.java` | 注册表：`setDialog(BiFunction<String, Function<String, CompletableFuture<String>>, CompletableFuture<String>>)`；无 handler 时 `dialog()` 返回失败 future（"Dialog requires a compatible App"）；另有 setActivity/setToast/set(context)。 |
| FongMi/TV fongmi `app/src/main/java/com/fongmi/android/tv/App.java` | 注册点：`Runtime.setDialog(SpiderDialog::show)`。 |
| FongMi/TV fongmi `app/src/main/java/com/fongmi/android/tv/ui/dialog/SpiderDialog.java`（约 37KB） | 真实 UI 实现，**不可移植**：依赖 Material / Glide / view binding，WebMonkey 都没有。本轮的 UI 是按它的 options 合同重写的平台 AlertDialog 版。 |
| zhangqun66/tvbox（用户仓库）`catvod/.../utils/`、`app/.../App.java` | 确认是旧快照：utils/ 只有 Asset/Json/Path/Prefers/Shell/Trans/UriUtil/Util/ZhuToPin，无 Dialog.java；App.java 无 setDialog。所以桥接不能照抄用户仓库，得按 fongmi 分支的合同在宿主侧重写。 |
| sojar 源码 `/tmp/sojar-orig/JsExternalSpider.java`（已验证，不再推导） | jar 的 QuickJS 上下文是**封闭的**：jar 自己建上下文，只绑自己的函数（`_nativeHttp`/`_http`/`httpGet`/`httpPost`、`__resolveUrl`、`pdfa`/`pdfx`/`pdfh`/`pd`、`console`、`md5`/`sha1`/`sha256`、`base64Encode`/`base64Decode`、`aesDecrypt`/`aesEncrypt`、`log`/`print`、`__proxyBase`），没有任何公开 API 能往里注入一个 Java 支撑的全局变量。宿主唯一的干预点是预处理后的文件文本。所以 JS 调不到 Java 桥接（见“已知缺口”）。 |
| 宿主 `libs/catvod/.../Runtime.java`（已移植） | 宿主有 `init(Application)`、`activity()`/`getActivity()`（WeakReference）、`setActivity(Activity)`、`run(Runnable)`（post 到主线程 handler）。但 **`Runtime.setActivity()` 在宿主代码里从未被调过**，`Runtime.activity()` 恒为 null——所以桥接必须自己跟踪前台 Activity，不能依赖它。 |

## 三、对话框合同（按 FongMi 实现提取）

调用：`self.dialog(options, callback=None)` / `await this.dialog(options, callback)`。
callback 可选；options 只放数据；callback 收 `{button, values}`，可返回
更新 dict 或 None；最终返回 `{button, values}`；取消返回 null/None。

### options 字段

- `title`（string）、`message`（string）、`cancelable`（默认 true）、
  `copyable`（默认 false，FongMi 专属，本轮不实现）、`qrcode` /
  `qrcodeSize` / `image`（FongMi 专属，本轮不实现）。
- `buttons`：JSONArray，1–3 个；不传时默认 OK（id `"ok"`）+ Cancel
  （取消，返回 null）。每个按钮：`id`（必填，唯一）、`label`（必填）、
  `close`（默认 true；false 时必须传 callback，否则点完不关）、
  `validate`（JSONArray，输入名；默认全部）、`enabled`（默认 true）。
- `inputs`：JSONArray。每个输入：`name`（必填，唯一）、`type`
  （`"text"` 默认、`"textarea"`、`"select"`、`"multiselect"`，
  另有 inputType 映射的类型）、`label`（默认 name）、`helperText`、
  `required`（默认 false）、`minLength`/`maxLength`（text 类）、
  `minItems`/`maxItems`（multiselect）、`options`（select/multiselect
  必填，字符串数组或 `{value, label}`）、`value`（初始值）、
  `enabled`（默认 true）。

### 返回

- 正常：`{"button": <id>, "values": {<name>: <value>}}`；multiselect 的
  value 是 JSONArray。
- 取消 / 返回键 / Activity 销毁 → null。

### callback 更新（patch，可含以下字段）

`message`、`values`（name→新值）、`inputs`（`[{name, enabled}]`）、
`buttons`（`[{id, enabled}]`）、`errors`（{name: 错误串}——有任何错误
就拦住不关）、`close`（默认取该按钮的 close 标志）。

## 四、实现说明

### SpiderDialogBridge.java（宿主桥接，Java 8，无 AndroidX，无 lambda）

- **Activity 跟踪**：`install(Application)` 注册 ActivityLifecycleCallbacks；
  `onActivityResumed` 记下前台 Activity，`onActivityPaused` /
  `onActivityDestroyed` 清掉。show 时若无前台 Activity，抛
  IllegalStateException（"No Activity available for dialog"）。
- **线程模型**（照抄 FongMi Dialog.java 的结构）：`show()` 必须在工作
  线程调（主线程调抛 IllegalStateException）；内部用
  BlockingQueue<Runnable> actions 循环阻塞等结果——这正是 Python 侧
  `self.dialog(...)` 同步调用所需要的。UI 线程上建 AlertDialog，用户
  点按钮后把结果塞进队列，工作线程醒来返回。`Runtime.run()` 负责把
  UI 操作 post 到主线程。
- **UI**：平台 `android.app.AlertDialog` + `LinearLayout` 纵向排输入
  控件；输入类型 text / textarea / password / number / select（Spinner）
  / multiselect（CheckBox 组）；按钮 1–3 个映射到 positive / negative /
  neutral；默认 OK（id `"ok"`）+ Cancel（返回 null）；按钮点击监听在
  `show()` 之后覆盖 `getButton()` 的监听，先跑校验/回调再决定关不关。
- **校验**：required / minLength / maxLength / minItems / maxItems，
  失败时在对应输入下方显示红色错误行（EditText 另加 setError），不关
  对话框。
- **callback 路径**：`close=false` 的按钮点下后，工作线程上调
  `Callback.onAction({button, values})`，把返回的更新 patch 回 UI 线程
  应用（message / values / inputs / buttons / errors / close）；有
  errors 时不关；按钮在回调期间置 busy（禁用控件，按钮文字变
  "请稍候…"）。
- **取消**：返回键 / 点对话框外（cancelable 时）/ Cancel 按钮 / Activity
  销毁 / `close()` → 全部返回 null。`close()` 另置 closed，后续 show
  抛错。
- **一次只弹一个**：同一实例 show 进行中再调 show，抛 IllegalStateException。
- UI 字符串是硬编码中文（"确定"、"取消"、"此项为必填"、"最少 X 个字符/项"、
  "最多 X 个字符/项"、"请稍候…"），与项目现有中文日志一致。

### base/net.py — DialogAdapter

结构照抄 FongMi runtime/dialog.py，只把 Java 类名换成
`com.github.warren_bank.webmonkey.spider.SpiderDialogBridge`：
`__call__` 校验 options 是 dict、callback 可调用；用
`from java import jclass` 实例化桥接（Lock 保护，单例复用），
`native.show(JSONObject(json.dumps(options)), callback_proxy)`；
返回 `None if result is None else json.loads(str(result))`。
`_dialog_callback` 把 Python callback 包成
`SpiderDialogBridge$Callback` 的 dynamic_proxy，`onAction(event)`
解析 event JSON、调 Python callback、非 dict 返回抛 TypeError、
返回的更新 dict 转 JSONObject。`close()` 置 closed 并调 native.close()。
（`from java import jclass` / `dynamic_proxy` 的 Chaquopy 用法在
base 里已有先例，JsAdapter 就是这么调 QuickJS 的。）

### spider-js-net-shim.js — __zakaDialog

仍是桩，只改了报错文案和注释，写清真实原因（见“已知缺口”）。
py 侧能调 Java 是因为 Chaquopy 让 Python 直接调 Java（jclass）；
JS 侧没有任何 Java 调用路径。

## 五、已知缺口（未做 / 做不了）

1. **JS 的 `this.dialog` 仍是桩。** jar 的 QuickJS 上下文是封闭的
   （见上表 sojar JsExternalSpider.java），宿主没有任何办法往里注入
   一个 Java 支撑的全局变量；宿主唯一的干预点是预处理后的文件文本。
   唯一的理论出路是宿主本地 HTTP 对话端点（JS 用 http 调宿主服务弹
   对话框——和 9978 轨道同类的本地服务，尚未建）或改 jar。
   **不要假装它能用**：调 `this.dialog` 会抛明确的错。
2. **qrcode / qrcodeSize / image / copyable 未实现。** FongMi 专属
   （二维码、图片、复制），宿主没有对应能力；爬虫传了这些字段会被
   忽略，不报错。
3. **inputType 映射的类型未全实现。** 合同里 type 除 text/textarea/
   select/multiselect 外还有 inputType 映射的类型；本轮只做了
   text / textarea / password / number / select / multiselect，
   其它 type 会按 text 处理。
4. **Local 的 siteKey 隔离仍未做。** 与 fix24 相同：jar 不往 Python 里
   传 siteKey，local 全站共用一个 default.json；需要 Java 侧注入
   siteKey 才能真隔离（不在本轮范围）。
5. **对话框需要前台 Activity。** 应用在后台、或所有 Activity 都
   destroy 时，show 抛 IllegalStateException（"No Activity available
   for dialog"），爬虫会看到异常而不是 null。FongMi 的 SpiderDialog
   同样依赖 App 的 Activity；这是合同外的边界情况。
6. **主线程调 `self.dialog` 会抛错。** 这是 FongMi 合同本身的要求
   （Dialog.show requires a worker thread）——爬虫总是在工作线程跑，
   正常流程不会触发；直接在 UI 线程调才会遇到。

## 六、验证（桌面已做）

- javalang：SpiderDialogBridge.java、App.java 均为 0 failures；
  0 androidx、0 真 lambda（`->` 计数 0）、0 宿主 `package com.github.catvod.spider`。
- py_compile：base/net.py、base/spider.py 通过。
- node --check：spider-js-net-shim.js 通过。
- 桌面测试 `tests-dialog/test_dialog.py`（stub `java` 模块，假桥接）：
  **14/14 通过**——show 返回 {button, values}、options JSON 原样透传、
  无 callback 时传 None、取消返回 None、callback 收到 event 并返回
  更新 dict（更新 JSON 回到桥接）、callback 返回 None 透传、callback
  返回非 dict 抛 TypeError、options 非 dict / callback 不可调用抛
  TypeError、close() 调 native.close()、close 后再调抛 RuntimeError、
  二次 close 无操作。
- 回归 `tests-dialog/test_fix24_regression.py`：fix24-py 原套 18 项，
  **18/18 通过**（dialog 那一项按新行为改写，见文件内注释）。
- **真实 AlertDialog UI 只能在真机上验**，见下。

## 七、装机验收清单（on-device checklist）

找一个调 `self.dialog` 的 py 爬虫（或用测试爬虫），逐项确认：

1. 对话框能弹出来（标题、message、按钮都显示），应用不 ANR、不死锁。
2. 点 OK 按钮：爬虫拿到 `{"button": "ok", "values": {...}}`，
   button id 是传的 id。
3. 带输入框的对话框：填值后点确定，values 里是填的值（text / select /
   multiselect 各测一个）。
4. 点取消 / 按返回键：爬虫拿到 null（None）。
5. 必填输入留空点确定：对话框不关，出现红色错误提示。
6. `close=false` 的按钮 + callback：点下后对话框不关，callback 返回的
   更新（例如改 message / 改某个输入的值 / 置 errors）生效；再点确定
   正常返回。
7. 对话框打开时把应用切后台再回来 / 销毁 Activity：爬虫拿到 null，
   不崩溃。
8. 连续调两次 dialog：第二次正常弹出（第一次的 showing 锁已释放）。
9. 确认 `this.dialog`（js 侧）仍抛明确的错，而不是静默失败或崩溃。
10. 日志里不应出现 "No Activity available for dialog"（除非应用确实
    在后台时调了 dialog）。
