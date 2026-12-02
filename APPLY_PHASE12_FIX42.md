# APPLY_PHASE12_FIX42 — WebView 过人机验证 + Cookie 回流到 TVBox 源

## 目标（用户 01:18 定）
TVBox 源常要过人机验证（要点）。合体的价值就是：源遇验证时自动弹出
验证、用户点了、源继续播。之前做不到有两道坎：① WebView 会被认出来
（UA 带 `; wv`、请求头带包名）；② 验证过了，通行 Cookie 也到不了源
（WebView 的 CookieManager 和爬虫的 HttpURLConnection 完全不通）。
fix42 三件套一次补齐：去指纹、搭 Cookie 桥、验证弹窗。

## 改动清单（8 个文件 + 本文档）

### 1. 去指纹
- `.../settings/WebViewSettingsMgr.java`
  - 新增 UA 常量（取自用户 `Aizy_11_w7qo.java` 的常量，Chrome 124）：
    - `UA_MOBILE` = `Mozilla/5.0 (Linux; Android 13; Pixel 7 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Mobile Safari/537.36`
    - `UA_DESKTOP` = `Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36`
  - 新增 `ANTI_WEBDRIVER_JS`（同样取自 Aizy）：把 `navigator.webdriver`
    藏起来、补一个 `window.chrome`。
  - 新增 `stripWvMarker(ua)`：去掉 UA 里的 `; wv` 记号（处理 `; wv`、
    `; wv)`、`; wv;` 三种写法）。
  - 新增 `cleanUserAgent(ua)`：任意 UA 洗成干净的 Chrome UA（空的就用
    UA_MOBILE）。
  - `getDefaultUserAgent()` 不再返回系统默认 WebView UA（带 `; wv`），
    改成直接返回 UA_MOBILE。
  - `updateUserAgent()`：用户没自定义 UA 时（`getUserAgent` 返回 null
    = 用系统默认），改成 UA_MOBILE；用户在设置里选了桌面 UA 或自定
    义 UA 的，原样不动。
- `.../WmScriptBrowserWebViewClient_Base.java`（浏览器主 WebView）
  - `onPageStarted` / `onPageFinished` 都注一次反 webdriver JS
    （`super.onPageFinished` 是父类的脚本注入，先调、不能省）。
  - 新增 `shouldInterceptRequest`：只接手主文档 GET 请求（`isForMainFrame`
    且 GET 且 http/https），重发一遍去掉 `X-Requested-With` 再把响应还
    给 WebView；子资源、POST、非 http(s) 全部放回（返回 null）。
    重发时：原请求头全抄（只摘 `X-Requested-With`）、`Accept-Encoding`
    强制 identity（避免 gzip 解不开）、Cookie 从 CookieManager 拿
    （见桥）、Set-Cookie 写回 CookieManager、非 2xx 不接手、任何一步
    出错都返回 null（= 没拦截，页面照常加载）。
    注意：父类没有重写 `shouldInterceptRequest`，这里是唯一的一处，
    不会打断脚本注入。另：4 参数的 `WebResourceResponse` 构造器不存在，
    用的是 6 参数版（状态码 200 + "OK"）。
- `.../spider/SpiderSniffer.java`（嗅探 WebView）
  - 建 WebView 时 UA 改成 `WebViewSettingsMgr.cleanUserAgent(ua)`：
    源给了 UA 就先洗掉 `; wv` 再用，没给就用 UA_MOBILE；再也不用默认
    WebView UA。
  - `injectDriver()` 里先注反 webdriver JS 再注驱动（两路注入都走这里）。

### 2. Cookie 桥
- 新增 `.../spider/SpiderCookieBridge.java`（小工具类，全静态、都包
  try/catch、永远不抛异常）：
  - `getCookieHeader(url)`：从 CookieManager 取某站 Cookie，拼成可直
    接放进 HttpURLConnection 的 `Cookie` 请求头（`"a=1; b=2"`）。
  - `hasCookies(url)` / `countCookies(url)`：只给判断和日志用（数个数，
    不返回内容）。
  - `setCookie(url, cookie)` / `applySetCookieHeaders(url, headerFields)`：
    把 Set-Cookie 写回 CookieManager（双向同步）。
  - `flush()`：Cookie 落盘（API 21+）。
- `.../spider/SpiderCms.java`（`httpGet`，改动最小，两处）：
  - 发请求前：从桥里拿该站 Cookie，带上 `Cookie` 请求头（没有就跳过）。
  - 拿到响应后：把 `Set-Cookie` 写回 CookieManager。
- `.../spider/SpiderSniffer.java`：
  - 嗅到媒体地址（`checkHit`）和验证弹窗点“完成”后都 `flush()` 一次，
    让爬虫的桥马上能读到通行 Cookie；日志只记 Cookie 个数，不记内容。
  - 注意：嗅探器本来就把浏览器发请求时的 header（含 Cookie）抓下来
    合并进 MPV 的 playHeaders，所以媒体直播那路的 Cookie 早就通了；
    桥补的是 CMS 接口请求那路。

### 3. 验证弹窗 + 系统浏览器退路
- `.../spider/SpiderSniffer.java`
  - 触发条件（`checkVerifyPage`，在 `onPageFinished` 和 6 秒/14 秒/
    30 秒探针时各查一次）：标题或 URL 含 cloudflare / attention /
    verify / verification / captcha / challenge / just a moment /
    “验证”/“人机”，或正文含 checking your browser / verify you are
    human / are you a robot / 人机验证 / 请完成验证 / 安全检查。
    每轮嗅探只弹一次。
  - 交互：Dialog（标题“请完成验证”，WebView 占 65% 屏高，点外面不
    消失）+ “完成”/“取消”两个按钮。
    - 点“完成”：收回 WebView、Cookie 落盘、重新计时 45 秒继续嗅探、
      顺手 reload 一次（挑战页有时验证完了不自动跳，带上刚拿到的通行
      Cookie 重载就能进正文页）。
    - 点“取消”或直接关掉：按失败处理（走超时失败框）。
    - 弹窗期间暂停 45 秒超时（用户要点验证，需要时间）；弹窗弹不出来
      就恢复超时继续嗅探；退出播放页/切集/超时都会先关掉弹窗。
  - 限制：嵌在 iframe 里的 reCAPTCHA 认不出来（跨域拿不到 iframe
    内容），这只管整页挑战（Cloudflare 那种）。
- `.../BrowserActivity_Base.java` + `.../res/menu/impl_menu.xml` +
  `.../res/values/strings.xml`
  - 菜单加“在系统浏览器中打开”（`menu_open_in_browser`，放在“分享”
    下面）：ACTION_VIEW 打开当前 URL。**这个退路 Cookie 回不来，只能
    看**——真 Chrome 里过验证一般能成，但通行 Cookie 锁在 Chrome 沙箱
    里、App 读不到，不能接着在 App 里用；要 Cookie 回流得走嗅探器的
    验证弹窗。没有可用浏览器时弹提示，不崩。

## 三件套怎么串起来（源遇验证的完整流程）
1. 源返回 parse==1，播放器启动嗅探（SpiderSniffer，干净 UA + 反
   webdriver 注入）。
2. 解析页是 Cloudflare 挑战页：`checkVerifyPage` 认出来，弹验证弹窗，
   用户点一下（我是人类复选框等），挑战通过，`cf_clearance` 进
   CookieManager。
3. 用户点“完成”：Cookie 落盘、重新计时、reload，解析页进正文，嗅探
   抓到媒体地址；同时 Cookie 桥让后续 CMS 请求也带上通行 Cookie。
4. 播放器拿媒体地址播；MPV 的 header 里本来就有嗅探时抓到的 Cookie。

## 校验
- 真 javac（JDK 17 + API 35 + 桩 + R 桩 + catvod 桩 + gm-lib 源码）：
  - SpiderCookieBridge + WebViewSettingsMgr + SpiderSniffer：EXIT=0。
  - SpiderCms：EXIT=0（catvod 桩）。
  - WmScriptBrowserWebViewClient_Base：EXIT=0（gm-lib 源码 + R 桩）。
    校验时抓到一个真错并已修：4 参数 `WebResourceResponse` 构造器不
    存在，改成 6 参数版。
  - BrowserActivity_Base：本文件 0 个错误（其余 100 个错误全在经
    sourcepath 拉进来的别的旧文件里——缺 gson、catvod JarLoader、
    SettingsUtils 桩方法不全，是单机桩环境缺依赖，不是本次改动；
    本文件的 `R.id.menu_open_in_browser`、`Uri`、`ActivityNotFoundException`
    都已解析通过）。
- XML：impl_menu.xml、strings.xml 解析通过。
- grep：`menu_open_in_browser` 菜单 2 处 / 字符串 1 处；
  `ANTI_WEBDRIVER_JS` 定义 1 处、两处 WebView 各 1 处引用；
  `SpiderCookieBridge` 被 4 个文件引用；验证弹窗相关 21 处。

## 已知限制 / 没做完的
1. **shouldInterceptRequest 摘头只做了主文档 GET**：子资源请求还带
   `X-Requested-With`（验证主要看主文档，影响小）；POST、媒体流、
   Range 请求一律不接手（重发会坏事）。嗅探器那侧没摘（重发可能打乱
   嗅探流程，UA 已是主要信号）。
2. **UA 钉在 Chrome 124**（用户 Aizy 文件的常量）：以后 Chrome 版本
   要跟进，只改 `WebViewSettingsMgr.UA_MOBILE` / `UA_DESKTOP` 两个常量。
3. **没有 100% 的办法**：就算 UA 干净、全新空白档案的信任分还是比用
   了几年的 Chrome 低，个别站还是会弹；这时用菜单里的“在系统浏览器
   中打开”当退路（Cookie 回不来，只能看）。
4. **iframe 里的 reCAPTCHA 弹窗认不出来**（见上面），只能靠超时后用
   户在浏览器标签页里自己过。
5. **没在真机上验证过**：去指纹、Cookie 桥、弹窗三件套都没在用户手机
   上跑过——装上后请先找一个常弹验证的源试：看弹窗弹不弹、点了之后
   源能不能继续播。`Download/spider-debug.txt` 里会有
   `native sniffer verify dialog show/done/cancel` 和
   `native sniffer hit cookies=N` 这几行（只记个数，不记 Cookie 内容）。

## 解压
解到 `~/webmonkey`（覆盖 7 个旧文件 + 新增 1 个文件），提交推送。
fix40 仍暂缓，不用一起解；fix41 已解过的不用重复解。
