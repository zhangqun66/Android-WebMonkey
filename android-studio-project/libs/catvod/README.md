# :libs:catvod — spider 运行时模块（方案 B，第 0 期）

宿主侧提供给 sojar jar 的 `com.github.catvod` 包：Spider 抽象、bean、OkHttp 封装、
JarLoader。jar 里的 `com.github.catvod.spider.*` 不要放进这个模块（包名红线，
见实施清单第 2 节）。

## 供体（2026-11-29 核对后修正）

清单初稿说按 FongMi/TV 的 `catvod/` 模块抄，但实测 FongMi/TV 的 catvod
已经演进太多，不适合当最小宿主：

- 它的 `Spider` 依赖 Proxy / Runtime / Net / Dialog / Js / Local 整套闭包，
  而且是 Java 21 语法；`net/` 拖进 smbj / sardine / zxing / guava 等一堆依赖；
  `bean/` 里也没有 sojar 要的 Result / Vod（它们被移走了）。
- 所以第 0 档改按**经典版**抄，供体是 `bizhangjie/CatVodSpider`
 （经典 CatVodSpider 布局），Danmaku 一个文件来自 `FongMi/CatVodSpider`。
- 只有 `JarLoader` / `Runtime` / `SpiderNull` 是给 WebMonkey 新写的
  （见下）。

## 本模块文件来源

| 文件 | 来源 |
|---|---|
| crawler/Spider.java、SpiderDebug.java | bizhangjie/CatVodSpider（经典版，72 行最小版） |
| bean/Result.java、Vod.java、Class.java、Filter.java、Sub.java | 同上 |
| bean/bili/*.java（Wbi/Resp/Page/Media/Data/Dash） | 同上（Bili spider 用） |
| bean/Danmaku.java | FongMi/CatVodSpider |
| net/OkHttp.java、OkRequest.java、OkResult.java、SSLCompat.java | bizhangjie/CatVodSpider |
| utils/Json.java、Util.java、Image.java、Path.java | 同上；Util.java 里原来调 jar 的 `Init.context()/getActivity()/run()` 已改成调宿主的 `Runtime`（见下） |
| Runtime.java（`com.github.catvod.Runtime`） | 新写：宿主侧 Application / Activity 持有者。不要和 jar 的 `com.github.catvod.spider.Init` 混淆 |
| crawler/SpiderNull.java | 新写：加载失败时的空实现 |
| crawler/JarLoader.java | 新写：最小版 DexClassLoader 加载器（见下） |

## JarLoader 的取舍（重要）

- FongMi/TV 的 JarLoader 依赖 App / RuntimeModule / JsHost / Net / Local，
  没法直接抄；这份是按经典行为新写的：`load(jar)` → `getSpider(key, api, ext, jar)`。
- `load()` **故意不调** jar 的 `Init.init(Context)`：它会拉起 jar 自带的
  8082/8083/18080/18088 服务；宿主走 SiteApi 直接调 Spider，两套入口不能
  并行。调试需要时显式调 `initJarServers()`。

## 暂缓的东西（第 1 期以后再说）

- `bean/webdav/*`（Sorter、Drive）：要 `sardine-android` 依赖，WebDAV spider 先停用。
- `bean/mqitv/*`（Data、Config）：要 FongMi 的 `Net` 门面，且 Config.java
  用了 Java 16 的 `instanceof` 模式匹配，WebMonkey 是 Java 8 编不过；
  MQiTV spider 先停用。
- 以上两个 spider 不影响第 1 期验证（用 CntvSpider，只依赖
  Spider + bean.Class/Filter/Result/Vod + net.OkHttp）。

## 第 0 期状态

- 模块已接线，25 个 Java 文件语法检查通过（javalang）。
- 下一步（第 1 期）：写最小版 `SiteApi` + `SpiderConfig`，Application 里
  `JarLoader.load`，用 `spider-config.json`（csp_CntvSpider）验 `homeContent`。
