# Phase 11 fix23：新版 py/js 兼容（game_live 斗鱼/虎牙/YY）

基底：fix22（已含 fix21 + fix20 + fix19）。推这一个，fix22 不用再单独推。

## 样例

用户 2026-12-01 12:28 发来 game-live-py / game-live-js（游戏直播：斗鱼/虎牙/YY，
type 3）。确认是新版（FongMi 新运行时）写法：
- py 用 self.net（cached/json/req/map/openStream/stream/sleep/connect/clearCache）、
  self.js.eval、self.getProxyUrl(dict)、self.getDanmakuUrl、self.loadModule。
- js 用全局 net、js.eval、ES import、export default function 返回
  {init, home, homeVod, category, detail, search, play, proxy, danmaku}。

## 改了什么（5 个文件，仓库相对路径）

### py（base/）
- `android-studio-project/WebMonkey/src/main/python/base/net.py`（新增，约 19KB）：
  requests 版 NetAdapter + QuickJS 版 JsAdapter。
  - NetAdapter：req 返新版 dict {code,headers,contentType,content}（content 恒为文本；
    网络错也返带 error 的 dict）；json 返解析后的对象；map 顺序执行；
    cached 内存 TTL（persist=True 也只放内存，重启重取）；openStream 真实现
    （reader 有 .code/.close()/.read()）；stream 只包形状；sleep/clearCache/peek；
    connect（弹幕 websocket）是明确报错的桩，不装成功。
  - JsAdapter：QuickJS wrapper 真 AAR（wrapper-java-3.2.3）API 核实过
    （create/evaluate/getGlobalObject/setProperty/stringify/parseJSON/destroy）；
    md5X 按 FongMi Global.java（MD5 十六进制小写），用 Chaquopy dynamic_proxy
    包 JSCallFunction，里面走 Python hashlib；每次 eval 建新 context，用完销毁；
    options["globals"] 在 eval 前设到全局对象上。
- `android-studio-project/WebMonkey/src/main/python/base/spider.py`（改）：
  - `__init__` 里绑 self.net = NetAdapter()、self.js = JsAdapter()。
    jar 加载器从不给 net/js（只注入 getProxyUrl/proxyUrl），所以自己绑；
    __init__ 在实例化时跑，jar 的两次 injectProxy（sojar 源码
    PyExternalSpider.java:218、220）都在它之后，且注入只碰
    getProxyUrl/proxyUrl，不动 net/js。样例的 init() 不调 super().init()，
    不能指望 init 里再绑。
  - `__setattr__` 挡注入遮蔽：两次 injectProxy 都调 Python 助手 set_proxy 做
    setattr(实例, 'getProxyUrl', 零参函数)。不拦的话实例属性会遮住类方法，
    样例调 self.getProxyUrl({"live": ...}) 会对零参函数传参直接 TypeError。
    这里只记下注入的代理地址（供 getProxyUrl 用），不设实例属性。
    若装机仍 TypeError，说明注入没走 Python __setattr__，退路是把
    getProxyUrl 做成数据描述符。
  - loadModule 改成 importlib 走 sys.path（jar 把蜘蛛文件目录插 sys.path[0]），
    同目录的兄弟模块（game_live_protocol / game_live_stream / game_live_yy）
    直接找得到。不用 os.getcwd()（Chaquopy 下 cwd 不是蜘蛛目录）。
    坑：两个蜘蛛各带一个同名兄弟模块时会共用 sys.modules 里的第一个，
    样例的名字够独特，暂不处理。
  - getProxyUrl 认 dict：self.getProxyUrl({"live":"douyu:123"}) →
    http://127.0.0.1:9978/proxy?do=py&siteKey=&live=douyu%3A123；
    无参仍是 ...?do=py（经典形状不变）。
  - 补 getDanmakuUrl(id)（样例调它；原来只有 danmakuUrl）。
  - siteKey 目前是 ""（jar 不设它；9978 服务建起来后按 live/replay 参数路由）。

### js（宿主预处理 + shim）
- `android-studio-project/WebMonkey/src/main/assets/spider-js-net-shim.js`（新增，386 行）：
  net（req/json/http/map/cached/sleep/clearCache，基于 jar 的同步 http，另做
  postType 翻译）、js.eval（支持 {globals} 注入，斗鱼签名用）、
  crypto.randomUUID、TextEncoder/TextDecoder（UTF-8）、定时器桩（setTimeout
  走微任务，setInterval 永不触发）、getProxyUrl(dict)（覆盖 jar 的零参版，
  参数编进 query 串）、getDanmakuUrl → ""、htmlQuery（基于 pdfa）。
  桩：net.openStream/net.stream/net.connect（直播流/弹幕，未实现）。
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderJsPreprocess.java`（新增）：
  判定新版（import / export default / net.* / js.eval）、递归内联 ES import
  （命名/default/namespace/side-effect，同文件只内联一次）、helper 去
  `export ` 前缀、写展开文件到
  <filesDir>/spider-js-preprocessed/<sha1>-<mtime>-<size>.js；
  任何失败回退原路径。
  做法的原因：跑 JS 的是 sojar.jar 里的 JsExternalSpider，宿主改不了；
  宿主唯一能干预的位置是 SiteApi.getSpider 交给 jar 的那个文件路径。
  jar 原有的 export default → __biz_export 和
  home/category/detail/search/play/proxy 调用约定一个没动。
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SiteApi.java`（改 1 处，+9 行）：
  .js 分支先调预处理再交给 jar；classic JS 或预处理失败时返回原路径。

## 样例现在能做到哪一步（已验证）

py（本机对直播间真实接口，非只读代码）：
- init("") 加载 3 兄弟模块；homeContent(False) 出斗鱼/虎牙/YY 3 分类；
  homeContent(True) 3 平台各 2 组 filter；categoryContent 斗鱼 120 条、
  虎牙 120 条、YY 60 条；searchContent("英雄联盟") 3 条；detailContent
  三平台各 1 条；playerContent 虎牙/YY 成功（parse=0，url 是带参数的
  9978 代理地址，danmaku URL 正常）。

js（Node 验证，真实文件 + mock http）：
- 内联后 80,389 字节，4 个文件全进，9 个蜘蛛函数齐全；init()、
  home(false)（3 分类）、home(true)（3 平台 filter 全出）、homeVod()、
  category/detail/search 都通。play() 能返回，但直播播不了（见下）。

## 还堵着（不在本轮，9978 是最大的一块）

1. **9978 本地代理服务**：播放地址全是
   http://127.0.0.1:9978/proxy?do=py&siteKey=&live=...，现在没东西监听
   9978，MPV 连不上。需要宿主实现本地 HTTP 服务，把 /proxy 分发给对应蜘蛛的
   localProxy(params) 并把结果喂给播放器；另外 jar 的 proxyLocal 会把
   Promise 结果当字符串返回，FLV 流送不出来，得另想办法。单独立项。
2. **斗鱼 js.eval 装机验证**：本机没有 Chaquopy/QuickJS，js.eval 在
   `from java import` 处停下（属预期，桌面限制）。create()/evaluate/
   dynamic_proxy(JSCallFunction) 这条链是按真 jar API + FongMi 写法实现的，
   但未经真机跑通。装机验收：进斗鱼房间点播，看签名那步过不过；
   若报 md5X / QuickJSContext 相关错，把日志贴回。
3. **虎牙多线路 play 结果**：url 是 {values:[{n,v}...], position:0} 对象，
   宿主 SpiderHelper.parsePlay 只认字符串 url（optString 返 ""），
   9978 建好后还得让 parsePlay 认 values/position。
4. **弹幕**：net.connect 是桩（pip 列表无 websocket 客户端），另立项。
5. **cached 的 persist=True 只放内存**，重启重取；net.req 的 buffer==3
   （bytes，jar 的 http 只返文本）；JsServer（8083）聚合里的新版 JS
   不在本轮覆盖范围。

## 验收（推完、构建变绿、覆盖安装后）

1. 把 game_live 的 py 和 js 两个版本分别放到手机上（config.json + vod 文件夹
   相对位置不变），按 type 3 导入。
2. 首页出斗鱼/虎牙/YY 3 个分类；点分类出房间列表（斗鱼 120 / 虎牙 120 / YY 60
   左右）；搜“英雄联盟”出结果；进房间详情正常。
3. 点播：虎牙/YY 详情能出 9978 播放地址——但现在播不了（9978 没服务），
   这是预期的，先确认地址能出来；斗鱼回看（直接 m3u8）可以播；
   斗鱼直播要过 js.eval 签名，装机看签名那步过不过。
4. classic 的 py/js（UVod、demo.js 这类）不受影响，照常跑。

## Push

```
cd Android-WebMonkey
unzip -o webmonkey-phase11-fix23.zip
git add -A
git commit -m "phase11 fix23: new-runtime py/js compat (net/js adapters + js preprocess, includes fix22)"
git push
```
