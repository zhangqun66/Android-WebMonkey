# APPLY_PHASE12_FIX43.md — AI 写源结合进浏览器（fix43）

把 Aizy 写源 AI 从 TVBox 源改写成 WebMonkey 浏览器的内置功能：不再是源，
而是浏览器菜单里的“AI 写源”。用户在浏览器里逛视频站，底部浮出写源面板，
按四步提取 DOM 特征，点“生成”后 AI 聊天对话框写出 Python 爬虫，自动存到
py 源目录，**保存后点“立即测试”直接打开这个源，不用重启 App**。

## 文件清单（5 个文件，解到仓库根目录）

| 文件 | 位置 | 改动 |
|---|---|---|
| `AiSourceWriter.java`（新，1245 行） | `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/aiwrite/` | 写源主逻辑：底部面板、四步提取、组装提示词、AI 聊天对话框、监听源码、自动保存、立即测试 |
| `AiWriteChain.java`（新） | 同上 `aiwrite/` | 链子状态：stepHome / categoryChainList / stepDetail / stepPlay / lastSniffedVideoUrl / lastSniffedReferer |
| `BrowserActivity_Base.java`（改） | `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/` | import + aiSourceWriter 字段 + 菜单分支 menu_ai_writer + toggleAiWriter()（以 fix42 版为底子，只加了 4 处，fix42 的内容一行没动） |
| `impl_menu.xml`（改） | `android-studio-project/WebMonkey/src/main/res/menu/` | 在 menu_open_in_browser 后面加 menu_ai_writer 一项（以 fix42 版为底子） |
| `strings.xml`（改） | `android-studio-project/WebMonkey/src/main/res/values/` | 加 `<string name="menu_ai_writer">AI 写源</string>`（以 fix42 版为底子） |

## 入口

浏览器右上角 ⋮ 菜单 → **AI 写源**。点一下，浏览器底部浮出写源面板
（深色，跟阅读页一个色系），再点一下菜单项或面板右上角 ✕ 收起。
面板不挡正常浏览：收起后继续逛站，链子还在。

## 操作流程（写出一个源）

1. 在浏览器里打开目标视频站首页，点面板 **[0]首页**：对当前页跑提取 JS，
   把首页 DOM 特征（分类链接、推荐列表结构）收进链子，状态行变“首页 ✓”。
2. 点进一个分类页，点 **[1]分类**：收分类页的列表结构；可以多点几次，
   每次追加一条（分类链是列表）。
3. 点进一部剧的详情页，点 **[2]详情**：收详情 + 选集结构。
4. 点进播放页，点 **[3]播放**：收播放凭据（播放器变量名、解密方式）。
   注意：主浏览器没有视频嗅探，播放页的直链地址一般为空，链子里只有
   DOM 特征；AI 会按“请求播放页、用正则提取播放器变量”写代码。
5. 点 **生成**：链子组装成全量工程提示词（Python 模式，含模板），
   弹出 AI 聊天对话框（DeepSeek / Qwen / Z.AI 三选一，干净 Chrome UA，
   无 `; wv`，反 webdriver 注入已加）。提示词自动填进输入框并提交。
6. 等 AI 回出源码：对话框监听到 ```python 代码块后自动保存到
   `/storage/emulated/0/lz/py/sy/AiSpider.py`，弹框提示保存成功。
7. **保存后点“立即测试”，不用重启 App**：程序直接按路径构造一个源
   （`new Site(绝对路径, "AiSpider", 3, "csp_" + 绝对路径)`，type 3），
   加进当前内存配置并记成上次选中，然后打开影视页，首页就是这个新源
   的分类。Chaquopy 运行时 App 启动时已在跑（SpiderPython.start），
   py 文件随时能按路径直接加载，不用等目录重扫。
   - 立即测试失败（文件不存在、Python 语法错、homeContent 返回空）时
     弹 Toast 报错，不打开影视页。
   - 退出重进 App 后，这个源也会出现在影视源列表里（目录扫描自动发现）。

模板：`/storage/emulated/0/lz/ai/` 下放 `*.py` 模板文件，生成时自动读
第一个当模板；没有模板就用内置默认模板。

## 立即测试的实现方式

- `SpiderSources.scanDirSources` 发现 py 源的做法就是
  `new Site(absPath, name, 3, "csp_" + absPath)`；fix43 照抄这个构造。
- `SpiderHelper.getApi(activity)` 拿共用 SiteApi →
  `api.getConfig().addSite(site)` 加进当前内存配置（去重追加）→
  `SpiderSources.saveLastSelected(ctx, TYPE_PY, absPath, "AiSpider")` →
  新开 `SpiderHomeActivity`，首次加载按上次选中定位到这个站，调
  `homeContent()` 显示分类。验证先调 `api.getSpider(site)` 拿
  `PyExternalSpider` 当场跑一次 `homeContent(true)`，空结果不打开。
- 注意：`SpiderLine.applyLine()` 有缓存（线路文件没变就直接返回，不重建
  配置），所以内存里加的站一般不会丢；若线路文件刚好变了导致重建，
  站就丢了，但下次重启 App 时目录扫描会把它找回来。

## 已知限制（v1）

- **无全自动 Agent 循环**：Aizy 的 agent:browser JSON 指令循环没搬，
  只做手动提取 + 生成。AI 回源码后自动保存，但 AI 不会自动再发指令
  让浏览器去导航/提取。
- **无 Java 模式**：只生成 Python（WebMonkey 的 py 源直接能跑）。
  Aizy 的 Java 分支提示词没搬。
- **无 AiProject（分析本地项目）**：Aizy 里引用的 AiProject 类文件里
  没有，v1 不做“分析本地项目”按钮。
- **无 MT 打开**：保存后不调 MT 打开文件，改成“立即测试”按钮。
- **无网络嗅探**：主浏览器里 [3]播放 阶段的 lastSniffedVideoUrl 一般
  为空（浏览器 WebView 不嗅探媒体地址），AI 靠 DOM 特征写播放解析。
- **AI 聊天页 DOM 监听依赖聊天站结构**：监听代码是 Aizy 的原样逻辑
  （找输入框、点发送、等回复、提 ```python 代码块），聊天站一改版
  可能失效；失效时日志看 `/storage/emulated/0/lz/aa.log`。
- **文件选择器保留**：AiFileChooserFragment（Aizy 文件内的嵌套类）
  原样搬过来了，AI 聊天页上传文件用。

## 校验

- aiwrite 两个新文件真 javac 0 错误（JDK 17 + Android API 35，
  sourcepath 含主源码 + catvod 源码；其余文件的 gson/okhttp 缺失是
  本机环境问题，跟本次改动无关）。
- BrowserActivity_Base.java：与 fix42 底子对比，只有新增行，无删除；
  除预先存在的 R 缺失外 0 错误（R 由构建时从菜单 XML 生成，
  menu_ai_writer 已加进 impl_menu.xml）。
- impl_menu.xml / strings.xml：XML 解析通过。
- 未在真机验证：面板浮出、提取、AI 聊天、保存、立即测试都需用户实测。
