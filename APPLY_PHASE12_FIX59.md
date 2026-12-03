# fix59：去掉“testspider class 5”启动提示 + 线路只读专用 lines.json + 线路一键切换

## 问题一：影视里总闪一下“testspider class 5”

### 根因（已确认，不是源列表里的条目）

这是一条**启动时弹一下就消失的 Toast**，不是常驻的源：

- `spider/SpiderRuntime.java`（App 启动时 `App.onCreate → SpiderRuntime.init`，后台线程）
  跑一个“验证”：读内置 `spider-config.json`、建共用 `SiteApi`、调 jar 里真
  `CntvSpider` 的 `homeContent("cntv")`。jar 不在 / 没权限 / 加载失败时，
  就走内置 **`TestSpider`** 兜底（`spider/TestSpider.java`，一个假站，
  `homeContent` 返回照抄 CntvSpider 前 5 个栏目：今日说法、新闻联播、
  百家讲坛、焦点访谈、开讲啦），然后弹 Toast：

  ```
  [spider-verify] builtin:TestSpider class=5
  ```

  Toast 是 `LENGTH_LONG`，显示几秒就没了——和用户说的“显示一下，然后没有了”
  完全对上。sojar 源码里没有这样的提示（它的 Toast 全是报错），WebMonkey
  里也没有别的地方会把“源名 + 分类数”打出来。
- 所以“载入模拟的 jar 源”就是这个第 1 期留下的验证提示：jar 不在时用一个
  模拟站顶一下，并把结果弹出来。现在 jar 和源都正常了，这条提示和兜底
  都没必要。

### 改了什么

- `spider/SpiderRuntime.java`（248 行 → 138 行）：
  - 删了 `showToast()`（弹 `[spider-verify] … class=5` 的 Toast）和
    `writeResultFile()`（写 `Download/spider-verify.txt`）；
  - 删了 `tryBuiltin()`（TestSpider 兜底）和 `lastVerify*` 四个字段 +
    `getLastVerify*` 四个 getter（全项目只有本文件自己用）；
  - `verify()` 现在只做：读配置、建共用 `SiteApi`（**这一步必须留**，
    `SpiderBridge` / `SpiderHelper` 优先用它，等不上才自己建）、
    静默检查 jar 的 `CntvSpider`（`tryJar`，只记日志，不弹窗、不兜底）。
  - 验证结果的去处只剩两个：logcat 的 `[spider-verify]` 行和
    `Download/spider-debug.txt`（`SpiderLog.log`）。
- `spider/TestSpider.java`：**删除**（只有 `SpiderRuntime.tryBuiltin()` 用它）。
  解压包里没有这个删除动作，Termux 命令里有 `rm`，见“安装”。
- `assets/spider-config.json` 里的 `PY演示` / `JS演示` 两个演示站**没动**：
  它们是源列表里常驻的条目，不是闪一下的提示，不在本次用户说的范围内；
  需要去掉时另外再说。

### 验证

- 删完后启动 App 不再弹这条 Toast；jar 有问题时各源头自己报错。
- 查日志：`logcat -d | grep "spider-verify"`（只有日志行，没有 Toast）；
  `Download/spider-debug.txt` 里有 `verify jar done class=N` 或
  `verify jar not found: …`。

## 问题二：线路只读专用 lines.json，点一次就切换

### 现状

- `spider/SpiderLine.java` 的 `scanLocalLines()` 扫 `/storage/emulated/0/lz/`
  和 `/storage/emulated/0/Download/` 里**全部 `*.json`**（只排除 `cj.json`），
  书源、采集源、别的数据 JSON 全混进线路列表，点错就误触。
- 源弹窗（`spider/SpiderSheet.java` 的 `showSourcePicker`）的 [线路] tab
  是**两级**：一级列线路文件，点一个文件 → 二级列该线路的源，点源才切换。
  点一次“线路”只进到二级，还要再点一次源——两步才换一条。
- 注意：播放器里的“线路” chips 和 ⚙ 清晰度弹窗是另一套概念（单源的
  播放线路 + fix53 的音质线路），**本次没动**，fix53 的合并逻辑原样保留。

### 改了什么

- `spider/SpiderLine.java`（237 行 → 306 行）：
  - `scanLocalLines()` 改成只读专用文件
    **`/storage/emulated/0/lz/lines.json`**，不再扫目录。
  - 新增 `LINES_FILE` / `LINES_DIR` 常量和 `parseLinesFile()`。
  - 解析规则：`name` 必填；`file` / `url` / `builtin` 三选一；
    `enabled` 默认 true，false 就隐藏；`file` 相对路径按
    `/storage/emulated/0/lz/` 解析，绝对路径直接用；不存在的 file、
    没写 file/url/builtin 的条目、没写 name 的条目、`cj.json` 都跳过并记日志。
  - 文件没有 / 读不出 / 解析失败 / 一条有效线路都没有时返回空列表，
    调用方只剩内置线路，App 照常用（不会闪退）。
  - `Line` 类、`toPref()` / `fromPref()`、`loadConfig()`、`applyLine()`、
    `getSavedLine()` / `saveLine()`、进程内一次缓存都没变。
- `spider/SpiderSheet.java`（1284 行 → 1290 行）：
  - [线路] tab 改成**单层列表**：点一条线路 = 立即切换（存线路 →
    后台读新线路配置 → 取它的第一个源，**优先和当前同 key 的站** →
    关弹窗、调 `listener.onSourcePicked` 进首页）。只点一下。
  - 删了 `lineLevel` / `lineHosts` / `pickedLine` 和“‹ 返回线路”回退行；
    线路 tab 的“已选/全部”子 tab 整栏藏起来（线路没有排除概念）。
  - `buildLineSources()`：内置线路永远第一行；lines.json 里写了内置
    就用它的名字，不会出两条内置；`cj.json` 照样跳过（兜底）。
  - `showLineSheet`（进影视先选线路的弹窗，本来就是一键）：列表来源
    改成 lines.json；lines.json 里写了内置也不再重复加；没找到文件时
    的提示改成指 lines.json 的路径。
  - Py / Js / 采集源三个 tab、搜索、排除开关、源弹窗的其余行为都没变。
  - 失败时（线路没源 / 读配置失败）弹提示并**回到线路列表**（原来失败后
    会停在“正在读取线路…”不动）。

### 线路 JSON 文件：路径 + 格式

- **路径（固定）**：`/storage/emulated/0/lz/lines.json`
  （选手机路径不用 assets：用户自己的线路配置要能随手改，不用重新打包；
  和 `aa.json`、py/js 源在同一个目录，习惯一致。）
- **格式**：一个对象，`lines` 是数组；每条线路至少要：
  - `name`（字符串，必填）：列表里显示的名字；
  - `file` / `url` / `builtin`（三选一，必填其一）：配置来源——
    `file` 是配置 JSON 文件（相对路径按 `/storage/emulated/0/lz/` 解析，
    如 `"aa.json"`；绝对路径也行）；`url` 是远程配置链接；
    `builtin` 写 `true` 就是内置线路（assets 的 spider-config.json）；
  - `enabled`（布尔，可选，默认 true）：`false` 就隐藏这条线路。
- **完整示例**（按自己实际的文件名改 `name` / `file`）：

  ```json
  {
    "lines": [
      { "name": "主线路", "file": "aa.json", "enabled": true },
      { "name": "备用线路", "file": "bb.json" },
      { "name": "远程线路", "url": "https://example.com/config.json" },
      { "name": "内置线路", "builtin": true }
    ]
  }
  ```

  只写一条也行（比如只有 `{ "name": "主线路", "file": "aa.json" }`）。
  不想用哪条就把它的 `enabled` 改 `false`，或整条删掉——不用再怕别的
  JSON 文件混进来。

### 怎么验证

1. 先在手机上建 `/storage/emulated/0/lz/lines.json`（照上面的示例，
   `file` 写自己真实有的配置文件，比如 `aa.json`）。
2. 进影视 → 点菜单「影视」或源弹窗的 [线路] tab：列表里只有
   lines.json 里的线路 + 内置线路，别的 JSON 不再出现。
3. 点一条线路：弹窗直接关掉，首页切到该线路的第一个源（如果当前站
   在新线路里也有，就留在当前站）。全程只点一下。
4. 删掉 / 改坏 lines.json 再进影视：只剩内置线路，不闪退；
   日志（`Download/spider-debug.txt`）里有 `native line file not found`
   或 `native line parse fail`。

## 安装（Termux，一次性）

```sh
cd ~/webmonkey
unzip -o ~/Download/reading-fix59.zip
rm -f android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/TestSpider.java
git add -A
git status --short
git commit -m "phase12 fix59: drop testspider verify toast, lines.json only, one-tap line switch"
git push
```

**删 TestSpider.java 那行 `rm` 不要漏**——zip 里装不下“删除”，不删的话
旧文件还在，编译会多一个没人用的假站（不弹 Toast，但留着没意义）。

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → **fix59**。
fix59 不依赖 fix58 的文件（改的是 `SpiderRuntime` / `SpiderLine` /
`SpiderSheet`，fix58 改的是预取和播放器），fix58 还没装也可以单独
装 fix59；但如果两个都要装，按上面的顺序来。

## 已知限制

- 线路切换后进的是新线路的第一个源（或和当前同 key 的站），不是上次
  在这条线路里看的站；要恢复“每条线路记住上次的站”得另做。
- lines.json 里 `file` 指向的文件不存在时整条跳过（记日志），不会弹
  提示说哪个文件丢了；查 `Download/spider-debug.txt` 里的
  `native line skip missing file`。
- 进影视先选线路的弹窗（`showLineSheet`）本来就是一键，本次只改了
  它的列表来源；源弹窗 [线路] tab 的一键切换是本次新改的。
- 播放器里的“线路” chips 和 ⚙ 清晰度弹窗（fix53 的音质线路 + 源线路）
  不在这次改动里，行为不变。
- 未在真机验证。
