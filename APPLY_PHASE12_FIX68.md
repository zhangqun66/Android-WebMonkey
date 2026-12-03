# APPLY_PHASE12_FIX68.md — 线路只含本线路的站 + 源弹窗自动滚到已选源 + IDN 中文域名转 punycode

## 一、用户原话（2026-12-04 02:37，三点一次提）

1. “选择线路后，它加载的内容仅限刚才载入的，不要把 py、js、采集也加进去”
2. “假设我刚才选择了线路某个源，当我下拉（打开列表）时候，要切到这个源所在位置，不要我们人工找到这个位置”
3. “为啥载入 http://www.嗷呜.cc/tv 会无法载入呢？我们不是已经解密了线路的各种可能”

## 二、每点的根因

### 第 1 点：线路被动态源“污染”了

`SpiderLine.applyLine()` 里调 `SpiderSources.mergeDynamicSites(config)`，把本地 py（87）/ js（31）/ cj 采集（86）共 201 个动态源并进线路配置。线路本身约 95 个站，并完变 296 个——所以 [线路] tab 里混着 201 个不属于这条线路的源。

更关键的是：`SpiderHomeActivity.loadHome()` 里还有**第二处**同样的并入（当初当作“applyLine 失败时的兜底”）。`config.getSites()` 返回的是配置的**同一个 live list 对象**，所以只改 applyLine 那一处、留着 loadHome 那一处，配置照样会被污染、[线路] tab 照样显示 296。**因此两处调用都删了**（任务原文只说了 applyLine 那一处，这里是多删一处的原因，见下文“与任务原文的偏差”）。

那删掉并入后，py/js/cj 源还能点开吗？能。追踪确认：首页/选源/详情/搜索/代理按 key 找 Site 只走 `config.getSite(key)` 一个入口（SiteApi 的 homeContent / categoryContent / detailContent / playerContent / searchContent、SpiderHomeActivity 的选源与恢复、SpiderProxyServer 的分发，全是这一个方法）。所以修法是**配置保持纯净 + 查找时兜底**：`getSite(key)` 先在配置里找，找不到再去动态组缓存（scanGroups 的那批缓存）里找，host 优先（key 冲突时配置里的先赢，和原来并入时的去重顺序一致）。`mergeDynamicSites()` 本身的定义没动（别的路可能还在用），只删了两处调用。

搜索不受影响：`doSearch` 只搜**当前源**（`api.searchContent(siteKey, ...)`），不遍历站列表；`getSite` 能解析就搜得到。

### 第 2 点：弹窗有滚动机制，但 host 源永远匹配不上

SpiderSheet 的源列表本来就有自动滚动（fix8 留下的 `currentItem[0]` + `scrollIntoView`，打开弹窗和切 tab 时都会跑；列表是 ScrollView + LinearLayout，不是 ListView/RecyclerView，所以没有 setSelection/scrollToPosition——按实际控件走的是 `scrollIntoView`）。

但它对 host 源**从不触发**：`isCurrent` 要求 `s.type.equals(currentType)`，而调用方传进来的 currentType 是 **tab 的类型**——host 源所在的 tab 叫 `"line"`，行自己的 `s.type` 是 `"host"`，`"host" != "line"`，于是 currentItem 永远是 null，既不滚动、连 ✓ 标记也没有。py/js/cj 的类型和 tab 名一致，所以那三个 tab 的滚动一直是好的，只有 [线路] tab 坏了。

修法：`isCurrent` 改走新 helper `sameSourceType(s.type, currentType)`，把 host ≡ line 当成同一类；其他类型照旧严格相等。已选源不在当前 tab 的列表里时 currentItem 仍是 null，不滚动、不报错（原有保护不动）。

### 第 3 点：中文域名在 DNS 这步就死了，解码根本没机会跑

实测（2026-12-04，VM 上 curl / Python / JVM 三路一致）：

- `curl http://www.嗷呜.cc/tv` → http=000（DNS 失败）
- Python urllib → UnicodeEncodeError
- 转 punycode `www.xn--nsr30b.cc` 后 → `/tv` 返回 HTTP 302 到首页

Java 的 `HttpURLConnection` 同样不会自动做 IDN 转换，所以 App 在 DNS 解析这步就死了，fix61 的解码（base64 / 2423 / 隐写 / 纯 base64 五种形式）根本没机会跑。修法：`SpiderConfig.loadFromUrl` 里，`new URL(...)` 之前先把 host 用 `java.net.IDN.toASCII(host)` 转成 ASCII 再发请求；显示和日志仍用原始 URL。重定向不需要额外处理：代码里没有手动跟随重定向（用的是 HttpURLConnection 默认跟随），而且实测 302 的 Location 本身已经是 punycode ASCII（`http://www.xn--nsr30b.cc/`）。

**⚠️ 必须如实说的一层（不要假装修了就能用）：即使修了 IDN，`http://www.嗷呜.cc/tv` 这个具体地址仍然载入不了。** 实测：`/tv` 302 到网站首页（4004 字节 HTML），首页里 0 处 "spider" / "sites"，也没有任何 .json 链接——它根本不是一个配置地址。IDN 修的是“中文域名发不出请求”，不是“把一个网页变成配置”。请从该站拿到真正的配置地址（通常是 .json 结尾，或 `8位随机字符**Base64` 形式的地址）再填进 lines.json。

## 三、改了什么（5 个文件）

| 文件 | 基底 | 改动 |
|---|---|---|
| `spider/SpiderLine.java` | fix67 版（含 fix65 withDisplayName + fix67 TTL 缓存） | applyLine() 里删 `SpiderSources.mergeDynamicSites(config)` 调用，配置保持纯净；其余一字不动 |
| `spider/SpiderHomeActivity.java` | fix60 版 | loadHome() 里删同样的并入兜底 try 块（见上文原因）；其余一字不动 |
| `spider/SpiderConfig.java` | fix61 版（含解码） | (1) `getSite(key)`：配置里找不到时回退 `SpiderSources.findDynamicSite(key)`；(2) 新增 `toAsciiUrl(urlText)`（IDN.toASCII host，IPv6/相对路径/ASCII 原样返回，任何异常返回原串），loadFromUrl 在 `**` 嵌入式载荷检查之后、`new URL(...)` 之前调它 |
| `spider/SpiderSources.java` | fix60 版 | 新增 `findDynamicSite(key)`（先 ensureDynamicScanned，再按 py → js → cj 顺序查缓存）+ `findInCached` helper；其余一字不动 |
| `spider/SpiderSheet.java` | fix60 版 | `isCurrent` 改走新 helper `sameSourceType`（host ≡ line）；其余一字不动 |

**没动**：fix62 下载/缓存、fix63 服务器、fix67 直跑路由和 TTL 缓存、播放器、mergeDynamicSites() 定义、fix65 的 withDisplayName、fix61 的解码逻辑。

**与任务原文的偏差（1 处）**：任务说“只改 applyLine 里那次调用”。实际多删了 loadHome() 里的一处并入——因为两处写的是同一个 live list，只删一处配置照样被污染，fix 无效。`mergeDynamicSites()` 的定义本身没动。

## 四、验证

### 真 javac（JDK 17 + Android API 35 + tools/libs + stubs，改后版 vs 对应基线同命令编译）

| 文件 | 基线错误行数 | fix68 错误行数 | 结论 |
|---|---|---|---|
| SpiderLine.java | 146 | 146 | 逐行 diff **完全一致** |
| SpiderHomeActivity.java | 359 | 359 | 逐行 diff **完全一致** |
| SpiderSheet.java | 225 | 225 | 逐行 diff **完全一致** |
| SpiderSources.java | 146 | 146 | 逐行 diff **完全一致** |
| SpiderConfig.java | 30（本文件 2 行） | 146（本文件 2 行） | **本文件自身的错误完全一致**（都是缺 gson 的旧错）；多出的行全是 SiteApi.java / SpiderLine.java 里缺 catvod 库的旧错——getSite() 新调 SpiderSources 后 javac 的 sourcepath 闭包把这两个未改文件也拉进来了，错误种类和之前单编它们时完全相同，没有任何错误提到 findDynamicSite / toAsciiUrl / IDN |

**结论：0 个新错误。**（注：单机 javac 的错误全是缺 Gradle 依赖 + R 类的旧错，主程序文件本来就编不过，只能靠 GitHub Actions；这里比的是“有没有新增”。）

### JVM 实测（28/28，跑的是真实的 SpiderConfig / SpiderSources 代码）

- **IDN（真实 `SpiderConfig.toAsciiUrl`，反射调用）8/8**：`http://www.嗷呜.cc/tv` → `http://www.xn--nsr30b.cc/tv`；带端口+查询串的中文 URL 正确；ASCII 域名、相对路径 `bb.json`、IP、IPv6、null、非法 URL 全部原样不动。
- **getSite 回退（真实 `SpiderConfig.getSite` + 真实 `SpiderSources.findDynamicSite`）8/8**：host 源命中；py/js/cj 源在配置外仍能通过回退找到；key 冲突时 host 优先；查不到返回 null（不崩）；null key 返回 null；配置里始终只有 2 个 host 站（纯净）。
- **滚动类型匹配（SpiderSheet.sameSourceType 方法体逐字复制 + 真实的 SpiderSources 常量）10/10**：host/line 双向互认，host/host、line/line、py/py、cj/cj 认，py/line、host/py 不认，null 处理与原方法一致。注：SpiderSheet 本身单机编不过（缺 catvod 库 + Gson jar），所以这 10 项测的是逐字复制的方法体；该文件的类型正确性由上面 javac 的 0 新错误覆盖。
- **位置查找 2/2**：列表里按 key 找得到返回下标，找不到返回 -1（不滚动）。

### curl 实测（/tv 地址本身）

`http://www.嗷呜.cc/tv` 原始域名 http=000；punycode `http://www.xn--nsr30b.cc/tv` → 302 到首页；首页 200、4004 字节，0 处 "spider"/"sites"，0 处 "json"。结论见第二节第 3 点。

## 五、解压顺序

**… → fix64 → fix65 → fix67 → fix68（fix66 跳过，已回退；fix68 最后解）**

fix68 的 5 个文件分别以 fix67 / fix60 / fix61 版为底，盖掉旧版即是最新版。不要在 fix68 之后再解任何旧包（会把改动盖回去）。

## 六、Termux 操作（整段复制）

```bash
cd ~/webmonkey && unzip -o ~/Download/reading-fix68.zip
grep -c "mergeDynamicSites" app/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderLine.java app/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHomeActivity.java
grep -c "findDynamicSite" app/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderConfig.java app/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSources.java
grep -c "toAsciiUrl" app/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderConfig.java
grep -c "sameSourceType" app/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSheet.java
git add -A && git commit -m "phase12 fix68: pure line sites, picker auto-scroll, idn punycode" && git push
```

期望的 grep 结果（见第七节；若数字对不上先别 push）。

## 七、grep 关键标记（核对用）

| 检查 | 期望 |
|---|---|
| `mergeDynamicSites` in SpiderLine.java | 0（原来 1，已删） |
| `mergeDynamicSites` in SpiderHomeActivity.java | 0（原来 1，已删） |
| `findDynamicSite` in SpiderConfig.java | 1（getSite 里的调用） |
| `findDynamicSite` in SpiderSources.java | 1（方法定义） |
| `toAsciiUrl` in SpiderConfig.java | 2（定义 + loadFromUrl 里的调用） |
| `sameSourceType` in SpiderSheet.java | 2（定义 + isCurrent 里的调用） |
| `mergeDynamicSites` 的定义（SpiderSources.java 里） | 仍在（没动它） |

## 八、真机验收（请逐项回）

1. **线路纯净**：切到“王二小线路”后，[线路] tab 只显示本线路的站数（约 95，不再是 295/296）；Py tab 仍有 87、Js 31、采集源 86。
2. **动态源照旧能用**：点一个 py 源（如红果.py）能打开、能播；点一个 js 源、一个采集源同样能打开（它们走 getSite 回退，不再依赖并入配置）。
3. **自动滚动**：在 [线路] tab 选一个源（比如往下翻很远的那个），关掉弹窗再打开——列表应自动停在已选源那行（带 ✓），不用人工翻找。再切到 Py tab 选一个源，重开弹窗也应停在那行。
4. **中文域名能发请求**：lines.json 里加一条中文域名线路（配置地址要是真正的 .json 配置，不要用 /tv），切过去应能载入（日志里不再是 DNS 失败，而是正常走解码）。`/tv` 这个地址本身没有配置，换了正确配置地址才能用——见第二节第 3 点。
5. **没动的东西**：fix67 的直跑（点 py 源应先出 `native py/js direct run`，之前没有任何 `loading jar` 行）、URL 线路 10 分钟缓存、Guard 源第二次起 `jar already loaded, reuse`，都应照旧。

## 九、已知限制

- key 冲突时 host 优先：假如某条线路里有个站的 key 恰好等于某个 py 文件的绝对路径，配置里的站会赢（和原来并入时的去重顺序一致）。
- 滚动只在**当前 tab**的列表里找已选源：已选源是 py 源时打开 [线路] tab 不滚动（它不在那个 tab 里），反之亦然——这是设计，不是 bug。
- IDN 只处理 loadFromUrl 的初始 URL；重定向由 HttpURLConnection 默认跟随，实测 302 的 Location 已是 ASCII。
- `loadFromFile`（本地 file 线路）不受影响：本地文件路径不走 IDN。
