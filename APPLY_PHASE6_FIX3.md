# 第 6 期 fix3：让“选线路”能用用户真实的线路配置文件

基线：phase6-fix2（仓库 commit dd9db54，run #27 已绿）。
根因全部来自用户 2026-11-29 21:33–21:45 贴的 `Download/spider-debug.txt`。

## 一、改了什么

### (A) 相对 jar 路径按配置文件所在目录解析（`SpiderConfig.java`）
- 日志铁证：aa.json 的 spider 是 `./yt.jar`，`SiteApi getSpider 测试: loading jar ./yt.jar` → `jar not found: ./yt.jar`。TVBox 里相对路径就是按配置文件所在目录解析的，配置文件在 `/storage/emulated/0/lz/aa.json`，正确路径是 `/storage/emulated/0/lz/yt.jar`。
- `loadFromFile(path)` 解析完之后调新增的 `resolveSpiderAgainst(dir)`：spider 非空、不是绝对路径（不以 `/` 开头）、不是 http(s) 链接时，按配置文件所在目录解析并写回 spider 字段；`./yt.jar` 和裸文件名 `yt.jar` 都处理（`getCanonicalPath()` 会把 `./` 消掉）。解析后记一行日志：
  `native line: spider resolved ./yt.jar -> /storage/emulated/0/lz/yt.jar`
- 解析后文件仍不存在时，JarLoader 的报错里出现的是解析后的绝对路径（JarLoader.load 本来就是 `throw new IllegalArgumentException("jar not found: " + jarPath)`，传进去什么就报什么，不用改 JarLoader）。
- `loadFromUrl` 的相对 spider 不动（见“已知限制”）。

### (B) ext 是对象也能读进来（`Site.java`）
- 日志铁证（出现 4 次）：`native line apply failed: file:/storage/emulated/0/lz/bb.json err=com.google.gson.JsonSyntaxException: Expected a string but was BEGIN_OBJECT at line 161 column 21 path $.sites[16].ext`——bb.json 第 16 个站的 ext 是 JSON 对象，`Site.ext` 是 String，Gson 整个配置解析失败，线路回落到内置。
- `ext` 字段类型从 `String` 改成 `com.google.gson.JsonElement`；`getExt()` 仍返回 String：没写或 null → `""`，字符串 → 原样，对象/数组/数字/布尔 → 紧凑 JSON 文本（正好是 jar 里 py/js 蜘蛛要的 ext 写法）。调用方只有 `SiteApi.getSpider` 一处（`site.getExt() == null ? "" : site.getExt()`），不用改，照样编译。
- Site 的其他字段、SiteApi 的数据方法签名都没动。

### (C) 切回内置线路真正生效（`SpiderLine.java`）
- 日志铁证：21:37:43 和 21:38:14 两次 `native line saved: builtin` 之后，首页仍是 aa.json 的 58 个站（`site popup show count=58`，还在跑测试/数据暴露/4KVM）。根因：`applyLine()` 里 `if (line.isBuiltin()) return true;`——切内置时什么都不做，沿用启动时建好的 SiteApi；一旦之前切过文件线路，共用 SiteApi 已经被换成文件线路那份了。
- 去掉内置早退：所有线路一律 loadConfig + `SpiderHelper.setApi(new SiteApi(ctx, config))`，并对所有线路都记 `native line applied: <pref> sites=N`（内置也记，方便下次看日志）。保留“配置里没写 spider 就沿用内置 jar 路径”的回落逻辑；加载失败仍返回 false、保留旧 api 不动。loadHome 每次都会调 applyLine，重建 SiteApi 的代价只是重新解析配置，spider 是懒加载的，没问题。

### (D) 演示源小修 + 错误原文进日志
- `spider-demo/demo.js`、`spider-demo/demo.py`：categoryContent 里 pg > 1 时返回 `{list: []}`——演示数据只有 1 页，首页无限滚动到头就停，不再重复加载同样的 3 条（日志里 js-demo 的 pg=2、3、4 都返回同样的 3 条，len=613）。
- `SiteApi.java` 的 homeContent 里加诊断：栏目为空、或含 type_id 为 `"error"` 的项时，记 `native homeContent error payload site=<key> raw=<原始结果前 300 字符>`，不记完整长串；不改 homeContent 的正常返回值和解析逻辑。这次 PY 演示源返回了 error 栏目（`homeContent py-demo ok len=117`，class=1，随后 `loadCategory tid=error list=0`），而 demo.py 本身应返回 5 个栏目——最可能的原因是 demo.py 没拷到 `/lz/py/demo.py`（js 的拷了所以 js 全通）；加了这行日志，下次不用猜，直接看原文就知道 spider 回了什么错。
- **注意：demo.py / demo.js 改了，手机上旧的也要重拷**（见下面安装步骤）。

### 本轮没做的事
- aa.json 里 type=4 的站（数据暴露、4KVM）仍不支持——日志里 `phase 1 only supports type 3 (jar spider), site 数据暴露 type=4`，这是 Phase 1 只支持 type 3 的老限制。要支持 type=4 得先拿到一条 type=4 的站的完整 JSON 样本，本地没有，不猜、不做。

## 二、安装（Termux 里）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix3.zip
git add -A
git commit -m "phase6 fix3: relative jar path + object ext + builtin line switch"
git push
```

然后去 GitHub Actions 看新跑出来的 run（绿了再装）。装 APK 时**直接覆盖安装，不要先卸载**（卸载会把“所有文件访问”权限清掉）。

演示源文件改了，手机上旧的要重拷（装之前做）：

```bash
mkdir -p /storage/emulated/0/lz/py /storage/emulated/0/lz/js
cp spider-demo/demo.py /storage/emulated/0/lz/py/demo.py
cp spider-demo/demo.js /storage/emulated/0/lz/js/demo.js
```

（`spider-demo/` 在 zip 解压出来的根目录；如果在 Termux 里解压到了 `~/webmonkey`，路径就是 `~/webmonkey/spider-demo/`。）

## 三、验收步骤

1. 点菜单「影视」→ 选线路窗口里选 **aa.json**：首页进 58 个站，不再报 `jar not found: ./yt.jar`；日志里应有 `native line: spider resolved ./yt.jar -> /storage/emulated/0/lz/yt.jar`（如果 aa.json 里还有别的相对路径，照样解析）。**注意：** aa.json 里站点的 jar 是 `./yt.jar`，手机上 `/lz/` 里要有 `yt.jar` 这个文件才行，没有的话会报 `jar not found: /storage/emulated/0/lz/yt.jar`——那就是文件确实不在，路径本身已经解析对了。
2. 选线路窗口里选 **bb.json**：不再报 `JsonSyntaxException ... $.sites[16].ext`，能进它的站、正常显示栏目和节目。如果还报解析错，把新报错行贴回来——Gson 报错会指名下一个有问题的字段路径（bb.json 里可能还有别的字段也是对象），按同一个办法再修。
3. 再选回**内置线路**：首页回到 3 个站（央视、PY演示、JS演示），站点下拉 `site popup show count=3`；日志里应有 `native line applied: builtin sites=3`。
4. 演示源滚动：进 JS演示或 PY演示，滑到底部只加载一次第 1 页的 3 条，pg=2 起不再重复出同样的 3 条。
5. PY演示源：如果之前没拷 demo.py，这次拷了之后应正常显示 5 个栏目（不再出现 tid=error 的栏目）；如果还出 error 栏目，日志里会有 `native homeContent error payload site=py-demo raw=...`，把那行贴回来。

## 四、已知限制

- **URL 线路的相对 spider 不支持**：从 http(s) 链接下载的配置里如果 spider 写相对路径，不解析——相对 URL 的 jar 没法直接当本地文件加载，超出本轮范围。URL 线路的 spider 请写绝对路径或完整链接。
- **type=4 的站不支持**（见上面“本轮没做的事”）：aa.json 里的“数据暴露”“4KVM”这类 type=4 的站，点进去仍会报 `phase 1 only supports type 3`。要支持得先拿到一条 type=4 的站的完整 JSON 样本。
- 本轮没动 SiteApi 的数据方法签名、SpiderRuntime 启动验证、SpiderLog、SpiderBridge、Gradle 文件和 WebView 版界面；没加新依赖。
