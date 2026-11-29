# 第 1 期：jar 跑通（SiteApi + SpiderConfig + Application 接线）

## 这批文件是做什么的

第 0 期只把 spider 的底层类编进去了，没接线。第 1 期把最小版
SiteApi + 配置接上，App 启动时在后台线程跑一次验证：

| 文件 | 作用 |
|---|---|
| `spider/Site.java` | 配置里的一个站点（key/name/type/api/ext） |
| `spider/SpiderConfig.java` | 读 `assets/spider-config.json`，解析 spider（jar 路径）+ sites |
| `spider/SiteApi.java` | 唯一入口：按 site.api（csp_Xxx）经 JarLoader 从 jar 里实例化 spider，调 `homeContent` |
| `spider/SpiderRuntime.java` | App 启动时调一次：jar 在就走真 CntvSpider，jar 不在就走内置 TestSpider 兜底，打 `[spider-verify]` 日志 |
| `spider/TestSpider.java` | 内置测试站，homeContent 返回照抄 CntvSpider 前 5 个栏目；只在没有 jar 时用 |
| `assets/spider-config.json` | 验证配置：1 个站 cntv（csp_CntvSpider），spider 指向 `/storage/emulated/0/lz/sojar.jar` |
| `App.java`（改） | onCreate 末尾加 `Runtime.init(this)` + `SpiderRuntime.init(this)` |
| `AndroidManifest.xml`（改） | 加 `MANAGE_EXTERNAL_STORAGE` 权限（读 /storage/emulated/0/lz/sojar.jar 用） |

**注意**：故意不调 jar 的 `Init.init`（它会拉起 jar 自带的
8082/8083/18080/18088 服务）。宿主走 SiteApi 直接调 Spider 接口，
两套入口不能并行。

## 应用（和之前一样的流程）

```bash
cd ~/webmonkey
git checkout phase0-catvod
unzip -o ~/storage/downloads/webmonkey-phase1.zip
git add -A
git commit -m "phase1: SiteApi + SpiderConfig + spider verify on startup"
git push
```

## 验证（装新 APK 之后）

App 启动一次，然后在 Termux 里：

```bash
logcat -d | grep "spider-verify"
```

期望看到两种之一：

- **有 jar 时**：`[spider-verify] jar CntvSpider homeContent: class=30...`
  （CntvSpider 静态栏目 30 多个），说明 DexClassLoader + Spider 接口通了。
- **没 jar 时**：`[spider-verify] builtin TestSpider homeContent: class=5 ...`
  （内置测试站 5 个栏目），说明 SiteApi 链路本身通了，只差 jar。

如果看到 `jar not found: /storage/emulated/0/lz/sojar.jar`，就是 jar 还没放。

## 还缺一个东西：sojar.jar

要走真 CntvSpider 那条路，手机上得先有一个编译好的 sojar.jar，
放在 `/storage/emulated/0/lz/sojar.jar`，再到
“设置 → 应用 → WebMonkey”里授予“所有文件访问权限”，重启 App。

之前那份 `sojar_0_dz06.zip` 里只有 .java 源码，没有现成的 jar。
你的 TVBox 工程（zhangqun66/tvbox）里有没有打 jar 的办法？
有的话告诉 Muse，没有的话下一期先帮你加一个打 jar 的 Gradle 任务。
