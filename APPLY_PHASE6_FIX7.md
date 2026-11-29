# Phase 6 fix7：文件夹导航 + JsServer 改 jar 加载后起 + sys.path 修好 + 分类去重

## 这包修了什么

1. **文件夹导航（A，用户报的 bug）**：TVBox 里分类列表中 `vod_tag="folder"` 的条目是文件夹，点它不是进详情页，而是拿它的 `vod_id` 再调一次 `categoryContent`。之前我们是所有条目都进详情页，所以点 PY聚合里的“听友合体”“界影视”调 `detailContent` 只拿到空结果（日志：`openDetail id=2@@听友合体 → detailContent ok len=0`、`id=1@@界影视 → JSONException`）。现在：`SpiderHelper.Vod` 多了 `vod_tag` 字段并解析；首页点到 folder 条目时把当前分类压栈，用 `vod_id` 重新加载分类列表（`native home folder open tid=...`）；按返回键弹栈回到上一级（`native home folder back tid=...`），嵌套文件夹任意层都行；搜索结果里点文件夹也走同一条路（先退出搜索模式，再进文件夹）。从顶栏分类、抽屉分类、换站点、重新加载首页时文件夹栈清掉。
2. **JsServer 改 jar 加载后起（B）**：fix6 在 `App.onCreate` 里用 `Class.forName` 起 JsServer，两行都失败（`ClassNotFoundException: com.github.catvod.spider.Init` / `Init$JsServer`）——那时 jar 还没加载，而且宿主的 `Class.forName` 永远看不到 `DexClassLoader` 里的 jar 类。现在 `JarLoader` 多了 `loadJarClass(name)`（走 jar 自己的 `DexClassLoader`），`SpiderJsServer` 改成用它加载 `Init` 和 `Init$JsServer`，并在 `SiteApi.getSpider` 里 `jarLoader.load()` 成功之后立刻起（每个进程只起一次）；`App.onCreate` 里的调用删掉了。启动日志还是那两行（`native jsserver started` / `native jsserver jar Init.app set`）。
3. **sys.path 修好（C）**：fix6 的 `builtins.callAttr("exec", code)` 只给了一个参数，`exec` 没显式 globals 就用当前 Python 帧，而从 Java 调过来根本没有帧，直接报 `SystemError: frame does not exist`。现在照 jar 里 `PyExternalSpider.loadModule` 的原样：先 `builtins.callAttr("dict")` 建 globals 字典，再 `exec(code, globals)`。
4. **分类去重（D）**：日志里 06:40:57–06:41:12 之间 14 次完全相同的 `loadCategory(tid=AVYYguoji5, pg=1, reset=false)`，每条都新开线程在 py 实例的单把锁上排队，后面发的 `detailContent` 等满 90 秒锁超时才返回空。现在相同的 `(tid, pg, extendJson, reset)` 请求还在跑时直接跳过（日志 `native home loadCategory dup skip tid=... pg=...`），不同 tid 照旧走 seq 顶替；请求跑完（包括被顶替掉的那条）就清在途键，不会把后面的请求一直挡住。

## 安装（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix7.zip
git add -A
git commit -m "phase6 fix7: folder navigation + jsserver after jar load + sys.path fix + loadCategory guard"
git push
```

等 Actions 变绿后下载 APK（运行页底部 Artifacts → apk），解压出 APK **直接覆盖安装，别先卸载**（卸载会把“所有文件访问”权限清掉）。

## 验收

1. **文件夹**：切到 bb.json 的 PY聚合，点“听友合体”或“界影视”——应该进它的分类列表（2 条 / 4 条），不再是空白详情页；按返回键回到 PY聚合的 77 个分类列表。嵌套文件夹（文件夹里再点文件夹）也一样。
2. **JsServer**：启动日志里应该有 `native jsserver started`（不再是 `ClassNotFoundException`），JS聚合点分类应该出数据，不再是 `JSONException: End of input`。
3. **sys.path**：启动日志里应该有 `native python sys.path added /lz/py /lz/py/sy`，不再是 `frame does not exist`。
4. **去重**：快速连续点同一个分类/筛选，不再出现十几条一模一样的 `loadCategory`；详情页不再等 90 秒才返回空。

## 已知限制（这轮不修）

- **UVod 还是空的**：PY聚合里 `0@@UVod` 每次 `categoryContent` 都返回 `len=0`，它的 .py 文件是另一个原因失败的（不是 base 缺失那批），下一轮单独查。
- **ok.json 的 WexlaobaitingshuGuard**：sojar.jar 里没有这个类（`ClassNotFoundException: Didn't find class "com.github.catvod.spider.WexlaobaitingshuGuard"`），是配置和 jar 对不上，代码修不了，换 jar 或改配置。
- **JsServer 换 jar 不跟着换**：服务每个进程只起一次，服务的是 `/lz/js`，如果中途换了别的 jar，服务里缓存的还是第一个 jar 的 `JsExternalSpider`；要换就重启 App。
- **2160P / Go 服务播放**：还是老样子——内置播放器看 1080P/720P，2160P 用外部播放器；这次只加了 30 秒超时提示（fix6），没动播放器本身。
- **type=4 的站**（爱瓜、数据暴露、独播库py-t4）还是不支持，需要一个站的完整配置样本才能做。
