# fix61：线路载入按 TVBox 做法——网址伪装配置自动解码

## 用户要的

1. 载入线路要和 TVBox 的载入方式一样：本地 JSON 和网址都可以。
2. 有些线路做了伪装——浏览器打开看着像一个站点或一张图片，
   实际内容是编码/加密过的（用户说“好像搞了 base64 之类的”），
   要去开源里看载入过程是怎么解密的，然后照着做。
3. （用户 20:22 补）加载 url 需要修改 lines.json 的定义，要一并解决：
   如果 url 载入/解密需要 lines.json 多加字段，就连定义带代码一起改。

## 查到的 TVBox 载入流程（先研究，再动手）

### sojar 自己的载入：没有解码，只认明文

`~/workspace/user/files/spider_0_4atf.zip` 里的
`ServerManager.MemorySandboxRegistry.resolvePayload()`：

- 内容以 `{` 或 `[` 开头 → 当明文 JSON 直接用；
- 以 `http(s)://` 开头 → `downloadUrlDirectly()`（OkHttp 原样下载，
  不做任何解码）→ 交给 `new JSONObject(jsonContent)`；
- 否则当本地文件路径读。

也就是说 sojar 这一路**没有任何 base64/HTML/图片/AES 处理**——
伪装线路在它手里直接解析失败。解密不在 sojar，在 TVBox 本体
的 `ApiConfig` / 影视仓的解码器那一层。

### TVBox / 影视仓的解码器：按内容自动识别，一路试解

参考实现是开源的 `ysc-helper`（sp00ny/ysc-helper）的
`ysc_helper/parser/tvbox_payload_parser.py`，它复刻了 Android 版
`TvBoxPayloadParser.kt`，解码流程（`parse_payload`）如下，
本 fix 按它实现（Java 版，见 `SpiderConfigDecode.java`）：

| 顺序 | 形式 | 识别办法 | 解码步骤 |
|---|---|---|---|
| 1a | 明文 JSON | 响应体以 `{` 开头 | 直接解析成 JSON 对象 |
| 1b | 宽松 JSON | 文本里出现 `{` | 词法状态机剥 `//` 行注释、`/* */` 块注释、尾随逗号（字符串里的 `http://` 不伤），再从第一个 `{` 起解析 |
| 2 | 图片隐写 | 二进制文件末尾有 `**` | 取**最后一个** `**` 之后的尾巴（≥8 字符），base64 解码 → JSON。浏览器打开就是一张图（唐三的线路就是远程 BMP 文件里藏 base64） |
| 3 | CatVod 2423 | 文本以 `2423` 开头（不分大小写） | 格式 `2423 + key(hex) + "2324" + 密文(hex) + IV(hex)`，AES-128-CBC 解密，key/IV 各补 `"0"` 到 16 字节，PKCS7 去填充；IV 两种：13 位时间戳（26 个 hex 字符）或 16 字节（32 个 hex 字符） |
| 4 | 纯 Base64 | 整段 ≥16 字符，不以 `{` 或 `<` 开头 | 先标准 base64，再 URL-safe base64（`-` 代 `+`，`_` 代 `/`，缺 `=` 自动补齐）→ UTF-8 → JSON |

另外还有一种**地址本身就是配置**的写法（TVBox 配置生成器的做法，
见 17NAS 的 TVBox 配置生成器文档）：
`8 位随机字符**Base64(JSON)` 直接当作配置地址用，`**` 后面的部分
就是 base64 配置，不用联网。

关键点：**识别全靠内容特征，不靠字段声明**——TVBox 的配置地址
就是一个 URL 字符串，没有“这是什么格式”的参数。2423 的 key/IV
嵌在密文本身里；`**` 地址形式的载荷就在 URL 字符串里。

## lines.json 的定义：不用改（结论）

用户 20:22 要求“加载 url 需要修改 lines.json 的定义，要一并解决”。
查完 TVBox 的做法，结论是**定义不用改，现有定义就够用**，没有硬加字段：

- `url` 字段就是一个字符串，四种网址写法都装得下，不用新字段区分：
  - 明文配置地址：`"url": "https://example.com/c.json"`
  - 伪装成站点/图片的地址：写法一模一样，`"url": "https://example.com/pic.png"`
    或 `"url": "https://example.com/page.html"`——解码器按内容自己认，
    不用你在 lines.json 里标明“这是图片”还是“这是站点”。
  - 地址本身就是配置：`"url": "a1b2c3d4**eyJzcGlkZXIiOi..."`（8 位随机字符 + `**` + base64），
    同样只是一个 `url` 字符串。
- 解密不需要额外字段：2423 的 key/IV 在密文本身里，不用在 lines.json 里
  另写密钥；base64 不需要密钥；图片隐写不需要密钥。
- 不需要“请求头”字段：TVBox 的载入就是普通 GET + 一个 UA，本 fix 沿用
  原来的 `User-Agent: Mozilla/5.0`，没遇到要特殊请求头才能取到的线路。
- **旧格式完全兼容**：已有的 lines.json 一行不用改；`name/file/url/builtin/enabled`
  五个字段含义不变，`enabled` 默认 true 不变；`file`（本地 JSON）还是明文，
  本 fix 没动本地载入。

### lines.json 完整格式（fix61 版，和 fix59 一样，一个字没变）

路径固定：`/storage/emulated/0/lz/lines.json`

```json
{
  "lines": [
    { "name": "主线路", "file": "aa.json", "enabled": true },
    { "name": "远程明文线路", "url": "https://example.com/c.json" },
    { "name": "伪装线路", "url": "https://example.com/pic.png" },
    { "name": "地址即配置", "url": "a1b2c3d4**eyJzcGlkZXIiOi..." },
    { "name": "内置线路", "builtin": true }
  ]
}
```

- `name`（字符串，必填）：列表里显示的名字。
- `file` / `url` / `builtin`（三选一，必填其一）：配置来源。
  `file` 是配置 JSON 文件（相对路径按 `/storage/emulated/0/lz/` 解析）；
  `url` 是远程配置链接（明文、伪装、`**` 地址三种写法都行）；
  `builtin` 写 `true` 就是内置线路。
- `enabled`（布尔，可选，默认 true）：`false` 就隐藏这条线路。

## 改了什么

### 新文件 `spider/SpiderConfigDecode.java`（457 行）

TVBox 式解码器，纯 Java，不引新依赖（只用 `java.util.Base64`，
minSdk 26 起有；`javax.crypto` 是 Android 自带的；`org.json` 本来就是
项目依赖）。入口：

- `decodeConfigBytes(byte[] raw)`：上面表格里的 5 种形式按顺序试，
  命中返回配置 JSON 文本，5 种都解不开返回 null。
- `decodeAddressPayload(String urlText)`：`8位随机字符**Base64` 地址形式，
  解出来是配置就返回 JSON 文本，否则返回 null（调用方继续按普通 URL 下载）。
- `decryptCatvodAesHex(String)`：2423 AES 解密（公开方法，方便单测）。
- `stripCommentsAndTrailingCommas(String)`：剥注释/尾逗号的词法状态机
  （公开方法，方便单测）。

和参考实现的两处有意不同（只会多解、不会少解，APPLY 里写明）：

1. 参考实现取“从第一个 `{` 到文末”再解析——JSON 后面还跟了 HTML
   （比如 `</script></body></html>`）就解析失败。这里改成**括号匹配**
   取第一个完整对象（字符串里的 `{` `}` 不算），夹在 HTML 中间的
   配置也能解。
2. 参考实现要求隐写尾巴整段都是 base64。这里取尾巴开头连续的
   base64 字符——base64 后面还跟了 `</body>` 之类闭合标签也能解；
   解出来不是 JSON 照样返回 null，不会误认。

安全/稳妥：

- 解出来的东西必须“像个配置”（含 `spider` / `sites` / `lives` / `parses`
  至少一个有意义的节点）和参考实现同款判断，否则不认——HTML 页面里
  一段无关的 `{...}` JS 对象不会被误当成配置；接口报错 JSON
  （比如 `{"code":404}`）也不会被当成空配置悄悄载入。
- 解不开只记日志（类型和长度，不记内容），不弹错、不闪退，
  调用方留在旧线路。
- 只认内容，不认响应头：伪装成图片/站点的响应，`Content-Type` 是
  假的，解码器根本不看它。

### `spider/SpiderConfig.java`（只改 `loadFromUrl`，+39/-12 行）

- 先试 `decodeAddressPayload()`：url 里含 `**` 且 ** 后面是 base64 配置，
  直接解析，不联网。
- 再 HTTP GET（超时、UA 和原来一样），响应体上限 **4MB**（和 TVBox 探测
  工具一致，防超大图片/炸弹撑爆内存；超了记一行 `truncated at 4MB` 日志）。
- 取回的整段字节过 `decodeConfigBytes()`，解不开抛错（只写类型和长度），
  调用方 `SpiderLine.applyLine()` 本来就会留在旧线路。
- `loadFromFile`（本地 JSON）和 `parse()` 没动：本地还是明文，`file` 线路
  行为不变。`loadFromUrl` 的签名没变，`SpiderLine.loadConfig()` 不用改；
  fix60 调的接口一个没变，互不影响。

## 怎么验证（日志）

看 `Download/spider-debug.txt`，搜 `native config`：

- `native config decode format=plain|relaxed|stego|aes2423|base64 len=...`
  ——解出来了，format 就是认出来的形式。
- `native config url embedded base64 len=...`——`**` 地址形式，不用联网。
- `native config decode fail len=...`——5 种都解不开，留在旧线路。
- `native config url truncated at 4MB: ...`——响应超过 4MB 被截断。

试法：lines.json 里加一条伪装线路（url 指向一张藏了配置的图片、
或一个返回 base64 的地址），进影视切到这条线路——能进、源列表出来了，
就是解出来了；解不开就留在旧线路，日志里有 `decode fail`。

## 验证（已做）

- **真 javac 对照**：基线（原版 `SpiderConfig.java` + `Site.java`）vs
  fix61 版（`SpiderConfig.java` + 新 `SpiderConfigDecode.java` + `Site.java`），
  同一命令编（JDK 17、`--release 8`、API 35 android.jar + 9 个依赖 jar + stubs）。
  两边都是 7 个错误（全是缺 Gson 的旧错），归一化（去路径/行号）后错误集合
  **完全相同**，**0 个新错误**；没有任何一条报错提到
  `SpiderConfigDecode` / `decodeConfigBytes` / `decodeAddressPayload` /
  `MAX_CONFIG_BYTES` / `decryptCatvod` 这些新标识符。
- **JVM 解码实测 21/21**（真的 `SpiderConfigDecode`，不联网）：
  明文 / 标准 base64 / URL-safe base64 / 注释+尾逗号 / HTML 中间夹 JSON /
  HTML 尾 `**`base64 / 假图片（PNG 头 + 中间一个 `**` + 末尾 `**`base64）/
  2423 AES（13 位时间戳 IV + 16 字节 IV，直接解密也对）/ `**` 地址形式 /
  strip 注释不伤字符串里的 `http://` / 只有 lives 的配置也认；
  反例 7 个全返回 null 不崩：普通站点 HTML、没 `**` 的图片、乱文本、
  `{"code":404}`、空、base64 解出来不是 JSON、2423 太短。
  （中途抓到一个测试本身的 bug：注释样本只写了一个源，断言要两个源；
  解码器没问题，样本补上后 21/21。）
- **JVM 端到端实测 8/8**（真的 `SpiderConfig.loadFromUrl` 对着本地 HTTP
  服务器跑；Gson 是测试桩，org.json + 反射，只为验证 HTTP 取 + 解码集成）：
  明文 / base64 / HTML 夹 JSON / 图片隐写 / 2423 AES 五种都载入成功
  （2 个源，spider 字段对）；`**` 地址形式不联网载入成功；404 抛错；
  5MB 垃圾响应抛解码失败、快速返回（读循环停了，没撑爆）。
  （中途遇到 VM 出口代理拦 127.0.0.1：`http -1`；加
  `-Dhttp.nonProxyHosts=127.0.0.1` 后全过——是测试环境问题，真机上没有
  这个代理。）

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60 → **fix61**。
fix61 不依赖 fix60 的文件（改的是 `SpiderConfig` / 新增 `SpiderConfigDecode`，
fix60 改的是浏览器菜单 / `SpiderLine` / `SpiderSheet` / `SpiderHomeActivity`），
fix60 还没装也可以单独装 fix61；但如果两个都要装，按上面的顺序来。

## 已知限制

- **多仓配置（`storeHouse` / `urls`）不处理**：解码器能把多仓 JSON 解出来，
  但 WebMonkey 的 `SpiderConfig` 本来就只读 `spider` + `sites`，多仓配置
  解出来也是 0 个源——这是老早就有的缺口，不是 fix61 改坏的；多仓递归
  展开要另做。
- 图片隐写要求 `**` + base64 在文件末尾附近（base64 后面跟少量 HTML 标签也行，
  解码器取开头连续的 base64 字符）；如果 base64 藏在图片二进制中间、没有
  `**` 标记，解不出来。
- 2423 要求 key/IV 就嵌在密文里（标准格式）；另有约定的密钥（比如 key 写在
  别的什么地方）解不出来。
- 响应体上限 4MB：超过 4MB 的图片隐写（base64 在 4MB 之后）会被截断、解不出来；
  正常配置都是几 KB 到几十 KB，这个上限只防炸弹。
- 本地 `file` 线路还是只认明文 JSON：本地文件如果也是 base64/加密的，
  现在解不出来（要的话可以把 `loadFromFile` 也过一遍解码器，是个小改动）。
- 未在真机验证：五种形式都是 JVM 实测，真机上第一次切伪装线路要看日志
  里 `native config decode format=...` 那一行。
