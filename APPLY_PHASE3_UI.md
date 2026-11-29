# 第 3 期：Spider 界面（jar 优先，完整版）

浏览器菜单里多一个「影视」入口，点开是一个深色单页应用：站点切换、栏目、影片墙、详情、选集、播放、搜索，全走 jar 里的真 spider（SiteApi）。

## 包里有什么（8 个文件）

| 文件 | 内容 |
|---|---|
| `WebMonkey/src/main/java/.../spider/SiteApi.java` | 补齐 4 个接口：`categoryContent` / `detailContent` / `playerContent` / `searchContent`，和 homeContent 同一风格（失败返回 `{}`，原因记 lastError） |
| `WebMonkey/src/main/java/.../spider/SpiderBridge.java` | 新增：WebView 的 JS 接口（`window.SpiderBridge`），`getSites` / 5 个内容接口 / `openExternal` / `toast` |
| `WebMonkey/src/main/java/.../spider/SpiderActivity.java` | 新增：全屏 WebView 宿主，加载 `assets/spider-ui/index.html`，支持视频全屏，返回键先退全屏/历史再退出 |
| `WebMonkey/src/main/assets/spider-ui/index.html` | 新增：单文件 SPA（内联 CSS+JS，深色主题，无外部依赖，可离线）。首页（站点+栏目）、分类（海报墙+分页加载更多+筛选）、详情（海报/简介/选集）、播放（`<video>`+外部播放器按钮）、搜索 |
| `WebMonkey/src/main/AndroidManifest.xml` | 注册 `SpiderActivity`（不导出） |
| `WebMonkey/src/main/java/.../BrowserActivity_Base.java` | 菜单加分支：点「影视」打开 SpiderActivity（两个 flavor 共用这个基类，都生效） |
| `WebMonkey/src/main/res/menu/impl_menu.xml` | 菜单加一项 `menu_spider` |
| `WebMonkey/src/main/res/values/strings.xml` | 加 `menu_spider` = “影视” |

## 推上去

```bash
cd ~/webmonkey
unzip -o ~/storage/downloads/webmonkey-phase3-ui.zip
git add -A
git commit -m "phase3: spider UI (WebView SPA + SiteApi category/detail/player/search)"
git push
```

等 Actions 绿了再下载安装（覆盖安装就行，不用卸载）。

## 怎么打开、怎么验

1. 打开 WebMonkey，点右上角菜单（三个点）→ **影视**。
2. 首页应该出现「央视 · 栏目」，下面是 69 个栏目 chips，点开第一个栏目自动出海报墙（《今日说法》这些节目的封面+标题+时长）。
3. 点「加载更多」翻页；点一张海报进详情页，看简介、选集（源“央视频道”）。
4. 点一集进播放页：`<video>` 直接播 HLS（m3u8）。播不了就点「外部播放器打开」，用系统播放器播。
5. 顶部搜索框输关键词回车：央视这个站本身不支持搜索，会显示“没有找到相关内容”，这是 spider 返回空，不是界面坏了；以后换支持搜索的站就有结果。
6. 返回键：播放页 → 详情页 → 分类，逐级退。

## 已知限制（不是 bug）

- **`<video>` 不能带自定义请求头**：playerContent 返回的 header（User-Agent / Referer）用在 `<video>` 上带不出去。如果央视校验 Referer 导致内联播放失败，点「外部播放器打开」就行（外部播放器通常不校验这个）。
- **HLS（m3u8）在 WebView 里能不能播，看手机**：大部分安卓机原生支持；不支持的机型同样用外部播放器按钮兜底。
- **搜索**：CntvSpider 的 searchContent 直接返回空列表，这是 jar 里写死的（央视接口不支持搜索）。
- **分类没有页码信息**：CntvSpider 的 categoryContent 只返回 list，不带 pagecount；界面用“加载更多”逐页拉，拉到空列表就显示“没有更多了”。
- **筛选**：CntvSpider 的 homeContent 返回 filters 是空的，所以分类页现在没有筛选 chips；换带 filters 的站会自动出现。
- 没有 Android SDK，Java 只做了 javalang 语法检查，JS 做了 `node --check`，桥方法名逐个核对过；第一次云端编译才算数。
