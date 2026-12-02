# APPLY_PHASE12_FIX44 — AI 写源面板改成浮窗 + 按钮加大

## 一、改了什么

只改了一个文件：

| 文件 | 改动 |
|---|---|
| `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/aiwrite/AiSourceWriter.java`（1245 行 → 1340 行） | 面板改成可拖动浮窗；按钮全部加大；两排布局。其余逻辑原样不动 |

**不要动别的**：`BrowserActivity_Base.java`、`impl_menu.xml`、`strings.xml`、`AiWriteChain.java` 都不用改（fix43 已经加好了）。

## 二、浮窗（原来是底部固定条）

- 不再贴底。改成 `addContentView` 加到 Activity 内容区上的浮窗，**不用申请 SYSTEM_ALERT_WINDOW 之类的新权限**（只在 App 自己的 Activity 里浮）。
- 尺寸：宽 = 屏幕宽的 90%，高 = 内容自适应；默认出现在屏幕中下部（横向居中，纵向约 55% 处），不挡地址栏。
- 外观：深色不变（卡片底 #141416），加了 12dp 圆角 + 细边框，和页面内容区分开。
- **拖动**：按住顶部标题栏（状态文字那一行空白处）拖到屏幕任意位置，松手停在那。下次从菜单再打开时，回到上次停的位置。
  - 只有标题栏能拖；标题栏里的“收起”/“✕ 关闭”按钮照常点按，不会和拖动冲突（点按钮时事件被按钮自己消费，不会进拖动）。
  - 拖动时不会点到下面的浏览器页面（浮窗自己吃掉了触摸事件）。
  - 拖动有 8dp 阈值：手指没动够 8dp 不算拖动，轻点标题栏不会让浮窗抖一下。
  - 拖出屏幕会被夹回屏内（按内容区的实际尺寸算，收起状态按收起后的高度算）。
  - 换了屏幕方向后，旧位置若越界，打开时自动夹回屏内。
- **收起**：点“收起”只剩标题栏一行，照样能拖；再点“展开”恢复。
- **关闭**：点“✕ 关闭”浮窗消失，链子（已收集的四步特征）还在，下次从菜单“AI 写源”再打开时恢复。

## 三、按钮加大（原来高 34dp、字 12sp，点不到）

| 按钮 | 原来 | 现在 |
|---|---|---|
| 提取按钮（[0]首页 [1]分类 [2]详情 [3]播放、🚀 生成、🧹 清空） | 高 34dp，字 12sp，横排 6 个要滑 | **高 48dp，字 15sp**，左右 padding 16dp |
| 6 个按钮的排布 | 一个横向滚动条里横排 | **两排，每排 3 个，各占 1/3 宽**，一屏全看得见，不用滑 |
| 头部“收起”/“✕ 关闭” | 高 30dp | **高 44dp**，字 15sp |
| AI 聊天对话框里的引擎按钮（DeepSeek/通义千问/Z.AI）和“📥 保存代码”/“✕ 关闭” | 高 34dp，字 12sp | **高 48dp，字 15sp** |

48dp 是 Android 建议的最小触摸目标；字 15sp、加粗不变。

## 四、没动的东西

提取逻辑、四步链子、组装提示词、AI 聊天、监听源码、自动保存到 `/storage/emulated/0/lz/py/sy/AiSpider.py`、立即测试，全部原样保留。

## 五、操作流程

1. 浏览器右上角 ⋮ 菜单 → **AI 写源**，浮窗出现（默认在屏幕中下部）。
2. 浮窗挡住了想看的位置？按住标题栏把它拖开。
3. 在浏览器里逛目标视频站：首页点 **[0]首页**，分类页点 **[1]分类**，详情页点 **[2]详情**，播放页点 **[3]播放**。
4. 点 **🚀 生成**，AI 聊天框自动填好提示词并提交。
5. AI 写出源码后自动存到 `/storage/emulated/0/lz/py/sy/AiSpider.py`，点 **立即测试** 直接打开这个新源，不用重启 App。
6. 不想用了点标题栏的 **✕ 关闭**；想临时收起来点 **收起**。

## 六、解压顺序

fix44 只含改动的 `AiSourceWriter.java` 一个文件，必须在 fix43 的基础上解：

```
cd ~/webmonkey
unzip -o ~/Download/reading-fix42.zip   # 没解过 fix42 的话先解它
unzip -o ~/Download/reading-fix43.zip   # 没解过 fix43 的话再解它
unzip -o ~/Download/reading-fix44.zip   # 最后解 fix44
grep -c "pillButtonWide" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/aiwrite/AiSourceWriter.java
git add -A && git commit -m "phase12 fix44: AI 写源面板改浮窗 + 按钮加大" && git push
```

校验：`grep -c "pillButtonWide"` 应该输出 **7**（方法定义 1 行 + 6 个按钮调用行）。

## 七、校验

- 真 javac（JDK 17 + Android API 35，sourcepath 含主源码 + catvod 源码 + fix43 的 AiWriteChain.java）：**AiSourceWriter.java / AiWriteChain.java 0 错误**。其余 100 个报错全在既存文件里（缺 gson / okhttp3 / R / universalchardet，本机环境缺失，fix43 校验时同样情况，与本次改动无关）。
- 与 fix43 版 diff：157 行，只落在 import、注释、showPanel、buildPanel（浮窗+拖动+两排按钮）、AI 对话框按钮、pillButton/pillButtonWide，没动提取/提示词/AI 聊天/保存/立即测试逻辑。
- `dp(34)` / `dp(30)` 残留 0 个；面板里 `HorizontalScrollView` 已去掉（只剩 AI 对话框头部那一个）。

## 八、已知限制（未在真机验证）

- 浮窗拖动、按钮大小、收起/展开、关闭后重开的位置恢复，都需用户实测。
- 浮窗是 `addContentView` 挂在当前 Activity 内容区上：切到别的 Activity（比如进了影视页）浮窗就没了，回到浏览器要从菜单再打开（链子还在）。
- [3]播放阶段一般拿不到嗅探到的视频地址（主浏览器不嗅探），AI 靠 DOM 特征写播放解析——fix43 就这样，fix44 没动。
