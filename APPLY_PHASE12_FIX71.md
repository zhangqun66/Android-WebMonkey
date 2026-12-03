# fix71：MPV 播放器里加“进入音乐播放器”按钮

## 做了什么

MPV 播放器（SpiderMpvPlayerActivity）的 ⚙ 菜单里加一个按钮“进入音乐播放器”。
只在当前是音乐/纯音频时出现；点一下把当前这首歌切到 MusicUiManager 对话框里播，
MPV 停掉，不双声。视频播放时 ⚙ 里没有这个按钮。

用户已选“播放器里加个按钮：随时进音乐播放器”（不要全局开关）。

## 改动的文件（2 个）

| 文件 | 改动 |
|---|---|
| `SpiderMpvPlayerActivity.java`（基底 fix58 版，3399 行 → 3490 行，+91 行） | ⚙ 菜单动态加项、isAudioOnly()、enterMusicPlayer()、stripLrcTags()、currentLrc 字段 |
| `MusicBridgeServer.java`（基底 fix51 版，152 行 → 157 行，+5 行） | 加静态 getter `getMusicUiManager()` |

没动 MusicUiManager 本身、没动 8084 桥、没动 py 服务、没动正常 MPV 播、歌词、
清晰度对话框、fix58 预取、播放器其它按钮。

## 关键实现

- **按钮位置**：⚙ 菜单（`showSettingsDialog()`）里，原来 7 项固定数组改成 ArrayList
  动态拼；纯音频时末尾加“进入音乐播放器”，前面 7 项下标不动（0 清晰度、1 声道、
  2 倍速、3 下一集、4 查看信息、5 换播放器、6 后台播放、7 进入音乐播放器）。
- **只在纯音频时出现**：`isAudioOnly()` = `fileLoaded && videoW <= 0 && videoH <= 0`
  （videoW/videoH 是 FILE_LOADED 时读的 video-params/w、h，音频文件读不到就是 0）。
- **取当前歌的信息**：歌名 = epName（集名/歌名）非空就用它，否则用 title；封面 =
  posterUrl；地址 = currentPlayUrl → currentLoadUrl（fix58 中继地址）→ playUrl
  依次回退，三个都空就 Toast“没有可播的地址”；歌词 = 新加的 `currentLrc` 字段，
  在 `notePlayLyrics()` 里跟着解析结果一起记，换集/换源时一起清（`notePlayLyrics`
  只记 SRT 路径和 subsUrl，不存 lrc 原文，所以必须另存）。
- **直接调对话框，不走 8084 桥**：`MusicUiManager.open(歌名, 封面, 直链, lrc, 歌单, 0)`。
  起始曲由初始 params 的 startIndex=0 定，**不调 Java 的 playIndex(int)**（页面没
  加载完会静默丢调用）。
- **复用同一个 MusicUiManager 实例**：`MusicBridgeServer.getMusicUiManager()`（新加的
  静态 getter）取 App.onCreate 已建好的那个静态实例。**绝不另 `new MusicUiManager`**
  （否则叠两层对话框）。桥实例为 null 时记日志 + Toast“音乐播放器未初始化”，
  不打开、不停 MPV。**不调 setMediaProvider**。
- **前台 Activity 判空**：`open()` 在前台 Activity 为 null 时静默 return、无提示，
  所以点按钮前先查 `SpiderDialogBridge.getForegroundActivity()`；为 null 时记日志 +
  Toast“音乐播放器打不开：前台 Activity 为空”，不开、不停 MPV。
- **先停 MPV 再开对话框**：顺序是 判空 → 取实例 → 停 MPV → open()。对话框自己会播
  这首歌，双声不行。open() 抛错时把 MPV 恢复（只恢复本次停掉的；本来就已暂停的不动），
  别留静默。
- **对话框关后 MPV 不自动续播**：paused 保持 true；onResume 只在 pausedByLifecycle
  时恢复，手动 pause 不会被恢复。用户已经在音乐播放器里了，想回 MPV 再手动点播放。
- **lrc 去尖括号标签**：传给对话框前 `stripLrcTags()` 去掉 `<...>` 逐字标签
  （汽水/落雪的 lrc 带 `<ms,dur>`，对话框会原样显示尖括号）。只去尖括号标签，
  不动时间戳和歌词文本；`[kuwo:13]` 这类方括号头不动。
- **播放列表只传当前这一首**：`JSONArray` 里一个 `JSONObject`（title/cover/url/lrc）
  + startIndex=0。其它集没有直链，对话框切歌时又不认 playlist 项自带的直链
  （走 requireMedia 解析，宿主里基本失败），传完整歌单也没用。

## 已知限制（P0-1 另做）

- 对话框里点“上一首/下一首”或当前这首播完自动切歌时，会走 requireMedia 解析，
  宿主里基本失败（对话框忽略 playlist 项自带的直链）。fix71 只保证当前这首能播，
  切歌失败是已知限制，P0-1 另做。歌单只传当前一首，失败时影响面最小。
- 歌词只在调用方有 lrc 时才带过去；没有 lrc 的源，对话框里没有歌词（MPV 那边
  也一样没有）。
- 对话框关掉后 MPV 不自动续播（见上），是故意的，不是 bug。

## 验证

### 真 javac（JDK 17 + Android API 35 android.jar + tools/libs 9 个依赖 + stubs）

基线（fix58 的播放器 + fix51 的 MusicUiManager/MusicBridgeServer + fix58 的
两个预取文件 + SpiderDialogBridge）与 fix71 版同命令编译：

- 基线 299 行错误，fix71 版 299 行错误，**行数相同**。
- 把行号去掉再排序逐行 diff：**完全一致，0 个新错误**。
- 错误种类两边相同：package 不存在 39、cannot find symbol 32、
  method does not override 9——全是缺 MPVLib（dev.jdtech.mpv）/ catvod / R，
  本来就编不过，与 fix71 无关。
- 没有任何一条报错提到 enterMusicPlayer / isAudioOnly / currentLrc /
  getMusicUiManager / stripLrcTags / pausedHere / getForegroundActivity
  （SpiderDialogBridge.java 自身的 6 条旧错两边都有，与本次改动无关）。

### JVM 实测（桌面 JDK，真 org.json，复刻 enterMusicPlayer 的真实表达式）

30/30 通过，覆盖：

- stripLrcTags：去 `<...>` 标签（多标签、行首标签、带空格标签）、null/空串、
  无标签原文不动、`[kuwo:13]` 头不动（8 项）。
- URL 回退链：currentPlayUrl → currentLoadUrl → playUrl，全空为空（5 项）。
- isAudioOnly：已加载无视频轨 true、有视频轨/未加载/只有宽或只有高 false（5 项）。
- 正常路径：先停 MPV 再 open，单首歌单（playlistLen=1），歌名/直链/已去标签的
  lrc 齐全，startIndex=0，成功后 MPV 保持暂停不恢复（3 项）。
- 守卫：前台 Activity 为空 / 桥实例为空 → 不 open、不停 MPV（3 项）。
- open 抛错 → 恢复 MPV；本来就已暂停 → 不恢复（2 项）。
- 歌名回退：epName 为空/null 时用 title（2 项）。
- notePlayLyrics 存 lrc、换源清 lrc（2 项）。

### 未真机验证

对话框弹不弹、歌词显不显示、切歌失败的具体表现，都要真机验收（见下）。

## 解压顺序

fix71 最后解。前面按已有链来（…→ fix64 → fix65 → fix67 → fix68 → fix69 → fix70
→ **fix71**；fix66 跳过，已回退；fix54 没发，别解）。

## 真机验收（请按顺序试）

1. 放一首歌（落雪/汽水音乐源），点 ⚙：菜单最后多一项“进入音乐播放器”。
2. 点它：MPV 停（不再出声）、音乐播放器对话框弹出来、播**同一首歌**、歌词在、
   歌词里没有 `<...>` 尖括号。
3. 关掉对话框：MPV **不自动续播**（是故意的）；回 MPV 手动点播放能继续。
4. 放一段视频，点 ⚙：菜单里**没有**“进入音乐播放器”这一项（还是原来 7 项）。
5. 正常 MPV 播、歌词、清晰度对话框、下一集照旧。
6. 已知限制确认：对话框里点“下一首”/等当前这首播完，可能会报播放失败
   （切歌走 requireMedia，宿主里基本失败，P0-1 另做）；只确认当前这首能播就行。

出问题时发 `Download/spider-debug.txt`，看 `native mpvplayer enter music player`
开头的那几行日志（成功是 `title=…`，失败是 `fail: …` 或 `fail enter music player …`）。

## 安装后 grep 检查（Termux 里，解压后跑，数字要对上）

```bash
cd ~/webmonkey/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider
grep -c "进入音乐播放器" SpiderMpvPlayerActivity.java        # 期望 3
grep -c "enterMusicPlayer" SpiderMpvPlayerActivity.java       # 期望 2
grep -c "isAudioOnly" SpiderMpvPlayerActivity.java             # 期望 2
grep -c "stripLrcTags" SpiderMpvPlayerActivity.java            # 期望 2
grep -c "getForegroundActivity" SpiderMpvPlayerActivity.java  # 期望 1
grep -c "pausedHere" SpiderMpvPlayerActivity.java              # 期望 3
grep -cw "currentLrc" SpiderMpvPlayerActivity.java             # 期望 4
grep -c "getMusicUiManager" SpiderMpvPlayerActivity.java       # 期望 1
grep -c "getMusicUiManager" MusicBridgeServer.java             # 期望 1
grep -c "new MusicUiManager" SpiderMpvPlayerActivity.java      # 期望 0（绝不另建）
grep -c "setMediaProvider" SpiderMpvPlayerActivity.java        # 期望 0（不调）
grep -c "playIndex" SpiderMpvPlayerActivity.java               # 期望 0（不调）
```
