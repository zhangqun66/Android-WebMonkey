# Phase 11 fix12：源扫描改成只进应用扫一次

## 用户原话

> “感觉切换源很慢，不要扫描了，只要进去时候扫一次就行了 其他不要扫。”

意思是：py/js/cj/xl 的磁盘扫描只在进应用时做一次，之后切源、打开源弹窗、
loadHome 等所有路径都不再扫磁盘，全用缓存。

## 查到的扫描点（改前）

| 触发点 | 扫什么 | 频率 |
|---|---|---|
| `SpiderHomeActivity.openSourcePicker()` → `SpiderSources.scanGroups()` | py 目录 + js 目录 + cj.json 全解析 + 线路文件 | 每次打开源弹窗 |
| `SpiderHomeActivity.openSourcePicker()` → `SpiderLine.scanLocalLines()` | /lz/ + /Download/ 的 *.json | 每次打开源弹窗 |
| `SpiderHomeActivity.loadHome()` → `SpiderSources.mergeDynamicSites()` | fix9 的 mtime 缓存：每次仍要 `listFiles` 数文件 + stat 目录/cj.json，算键 | 每次切源 |
| `SpiderLine.applyLine()` → `mergeDynamicSites()` | 同上（线路没变时 fix9 缓存会提前 return，调不到） | 每次 loadHome |
| `SpiderHelper.getApi()` 兜底建 SiteApi → `mergeDynamicSites()` | 同上 | 仅启动时共用 api 还没建好时 |
| `BrowserActivity_Base` 菜单「影视」→ `scanLocalLines()` | 线路文件 | 每次点菜单进影视 |

fix9 的 mtime 缓存只做到了“文件没变不重读内容”，每次切源仍要列目录、stat，
用户要的是彻底不扫。

## 改动（3 个文件）

### 1. `SpiderSources.java`

- 新增进程内一次性缓存：`dynamicScanned` + `cachedPy / cachedJs / cachedCj / cachedXl`。
- 新增 `ensureDynamicScanned()`（`synchronized`）：第一次调用时全量扫一遍
  （py 目录、js 目录、cj.json 全解析、线路文件转 xl）并缓存，打一行
  `native sources scan once done`；之后直接返回，**不读目录、不 stat、
  不重新解析 cj.json**。
- `scanGroups()`：host 组每次用传进来的站列表现拼（内存里已有，不读磁盘；
  换线路后宿主站会变，不能缓存）；py/js/cj/xl 四组直接取缓存的浅拷贝返回。
- `mergeDynamicSites()`：只用缓存拼 Site 列表并进 config；fix9 的 mtime
  缓存整套撤掉（`lastMergeKey / lastMergeSites / mergeKey() / countSuffixFiles()` 已删，
  全仓无残留引用）。
- 私有扫描函数（`scanDirSources / scanCjSources / scanXlSources`）现在只有
  `ensureDynamicScanned()` 一个调用点。

### 2. `SpiderLine.java`

- `scanLocalLines()` 改成 `synchronized` + 一次性缓存（`cachedLocalLines`）：
  第一次调用全量扫 /lz/ + /Download/ 的 *.json 并缓存，之后返回拷贝。
  调用方（源弹窗 [线路] tab、进影视菜单）都不用改，自动走缓存。

### 3. `SpiderHomeActivity.java`

- `openSourcePicker()`：删掉“正在扫描数据源…” toast（已经不扫描了，提示是假的）；
  工作线程保留（第一次填充万一还没扫过，磁盘 IO 仍在后台线程）。
- `loadHome()` 里第二次 `mergeDynamicSites()` 的注释更新：现在是内存合并，
  不再是“现场重扫”。

没有动：arm64、播放页、简介去标签、选集搜索、SiteApi 线路缓存（fix9）。

## 行为边界（验收前先知道）

- **运行中放进来的新 .py/.js、改过的 cj.json、新线路文件，重启应用才可见。**
  这是用户明确要的行为，不是 bug。
- **换线路仍生效**：host 组每次现拼，换线路文件后首页宿主站跟着变；fix9 的
  线路缓存（pref + 文件签名）没动。
- **首次扫描时目录不存在 / 没权限**：各扫描函数返回空列表，缓存空结果，不崩。
  注意：如果进应用时还没给“所有文件访问”权限，第一次扫到的是空的，授权后
  也要重启应用才看得到源（和上面同一条规则）。
- 唯一剩下的每次切源磁盘触碰：`SpiderLine.lineFileSig()` 对线路文件做 **1 次 stat**
  （fix9 线路缓存的键），不是扫描、不列目录、不读内容，耗时忽略不计，特意保留
  ——靠它发现线路文件被原地改过。
- 日志验证：`Download/spider-debug.txt` 里 `native sources py scan / js scan /
  cj scan / xl scan / scan once done` 在一次启动里**只出现一次**；之后切源、
  开源弹窗不再出现这些行，只有 `merge dynamic added=0`（内存合并）。

## 验证（已亲自验过）

- javalang：3 个改过的 .java 文件 **0 failures**。
- 禁用项：0 androidx、0 lambda（`->`）、0 宿主 `package com.github.catvod.spider`。
- diff vs fix11：正好 3 个文件（SpiderSources、SpiderLine、SpiderHomeActivity）
  + 本文档；`mergeKey / countSuffixFiles / lastMergeKey / lastMergeSites` 全仓无残留；
  私有扫描函数只有 `ensureDynamicScanned()` 一个调用点。

## push

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix12.zip; git add -A; git commit -m "phase11 fix12: scan once + pip reattach + aspect button"; git push
```

## 验收

- 进应用、切几个源、反复打开源弹窗：体感明显变快；看日志，`py scan / js scan /
  cj scan` 只在启动后出现一次。
- 源弹窗里 py/js/cj/xl 各组数量和原来一致；换个线路文件，首页宿主站跟着变。
- 运行中往 `/lz/py/sy/` 新放一个 .py：源弹窗里看不到（预期内）；重启应用后能看见。

---

# 追加（同包 fix12）：小窗只剩一半重查根 + 比例按钮

## （二）小窗依然只有一半——fix11 没修对，重查根

**用户确认**：2026-11-30 18:38，用 #58 包（fix11）测过，小窗还是只有下半个视频。

### fix11 为什么没修对（读代码证实，不是猜）

fix11 只改了 **View 的布局尺寸**（小窗里 surface 回 MATCH_PARENT），没动
**MPV 的 VO**。VO 拿着的还是进小窗前那个大 surface 的尺寸在画：View 变小了、
渲染窗口没变，帧只画在 surface 下半截（上半截黑、下半截有画面正对得上）。
只改 View 尺寸修不了 VO——这是 fix11 的路走不通的根本原因。

另外查出两个小窗保护漏洞（同文件，顺手补上）：

1. `applyFullscreenLayout()` 只看 `inPip` 标志位——进小窗时
   `onConfigurationChanged` 可能比 `onPictureInPictureModeChanged` 先到，
   那时标志位还是旧的 false，小窗里会把详情区/控制条恢复出来顶掉画面。
2. `showControls()` 没有小窗保护——FILE_LOADED 回调（开播瞬间）也调它，
   解析时进小窗、文件后加载会把顶栏/底栏顶回小窗画面上。

### 真修（只改 `SpiderMpvPlayerActivity.java`）

- 新增 `reattachSurfaceForPip()`：进小窗、窗口尺寸稳定后，把 surface 从 MPV
  上 detach 再 attach 一次，强迫 VO 按小窗尺寸重新协商。**只补 attach、
  不 loadfile**，播放不断、进度不丢（和 fix10 的 maybeStart 同一条规矩）；
  surface 不可用（还没建好/已销毁）就跳过，等下一次 surfaceChanged 再约。
- 触发点两处（防抖，只挂最后一次）：
  - `onPictureInPictureModeChanged` 里原有的 500ms 延迟点：先算 View 布局，
    再 `schedulePipReattach()`（300ms 防抖）；
  - `surfaceChanged` 里小窗时也约一次——窗口动画还没完、surface 还在变尺寸时，
    500ms 点可能跑在最终尺寸之前，没有这一道还是会漏。
- 新增 `isPipNow()`（标志位 + `isInPictureInPictureMode()` 系统实时状态一起看），
  `applyFullscreenLayout` / `applyVideoAspect` / `layoutSurfaceToVideoAspect`
  三处小窗判断全改走它；`showControls()` 开头加 `if (isPipNow()) return;`。
- `layoutSurfaceToVideoAspect()` 的小窗分支逻辑没变（仍是 MATCH_PARENT），
  删掉了原来那行只在布局参数变化时才打的 `pip surface match_parent` 日志
  （诊断价值低）；fix11 那段旧注释改成“已证伪”说明，免得后人再信。
- 新增诊断行 `logPipDiag(tag)`：进小窗时打 `enter`，重挂前打 `reattach`，
  一行里有窗口尺寸、videoBox 尺寸、surfaceView 尺寸、surface 实际帧尺寸
  （`holder.getSurfaceFrame()`）、inPip、视频尺寸、当前比例档位。
  **如果还是一半，让用户贴 `native mpvplayer pip diag reattach` 这一行**——
  三层尺寸一对就知道哪一层没跟上（比如 surfFrame 还是进小窗前的大尺寸，
  就是 VO 没协商成功；win/box/surfView 对不上，就是窗口还没稳定）。

## （三）播放界面加比例按钮

用户问“播放界面加一个比例可行？”——可行，直接做了。

- 按钮在 MPV 播放页底栏，和全屏/小窗按钮同排，显示当前档位，点一下循环切：
  **自动 → 4:3 → 16:9 → 全框 → 自动**，切换时 Toast 提示当前档位。
- 实现（用的都是现有 API，没自创）：
  - 自动 = `set video-aspect -1` + `keepaspect=yes`，surface 按视频原始比例；
  - 4:3 / 16:9 = `set video-aspect 4:3 / 16:9` + `keepaspect=yes`，surface 按
    强制比例在 videoBox 里算尺寸居中（运行中改用 `set` 命令，和换声道同一路）；
  - 全框 = `set keepaspect no`，surface 直接 MATCH_PARENT 铺满 videoBox，视频拉满窗口。
  - 建 MPV 时（`initMpv`）就用 `setOptionString` 按保存的档位设好，不用每次
    先播一会儿自动比例再纠过来。
- `layoutSurfaceToVideoAspect()` 按当前档位走：强制比例用强制比，全框不走
  比例计算直接铺满。进小窗仍以小窗逻辑优先（MATCH_PARENT），但 keepaspect
  按档位来——全框档位下小窗也是拉满。
- 档位记在 SharedPreferences `"spider_ui"` 的 `"mpv_aspect_mode"` 里
  （和主题/线路同一个 prefs），重进播放页、旋转、切集后保持，不回自动。

## 追加部分的验证（已亲自验过）

- javalang：`SpiderMpvPlayerActivity.java` **0 failures**。
- 禁用项：0 androidx、0 lambda（`->`）、0 宿主 `package com.github.catvod.spider`。
- diff vs fix11：正好 4 个文件（SpiderSources、SpiderLine、SpiderHomeActivity
  是扫一次的；SpiderMpvPlayerActivity 是小窗+比例按钮的）+ 本文档；
  `maybeStart` / `loadfile` / `enterPip` / 播放逻辑其他部分一个字没动。
- 新增方法各只有一个定义：`isPipNow` / `reattachSurfaceForPip` /
  `cycleAspectMode` / `applyAspectMode` / `applyAspectModeAtInit` /
  `logPipDiag` / `schedulePipReattach`；旧的 `pip surface match_parent`
  日志已清掉。

## 追加部分的验收

- 小窗：播一个视频进小窗，等 1 秒，看画面是不是完整居中、上下左右都不裁；
  再进出小窗两次、转一次屏，画面不丢、不重播。
- 比例：底栏点比例按钮，自动→4:3（画面左右留黑边变窄）→16:9→全框（拉满），
  每档 Toast 提示；退出重进播放页，档位保持上次选的；切一集，档位不回自动。
- 还是一半：贴 `Download/spider-debug.txt` 里 `native mpvplayer pip diag
  reattach` 那一行（和 `pip reattach done / fail` 一起贴）。
