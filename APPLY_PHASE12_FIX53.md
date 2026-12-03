# fix53：汽水音乐多音质线路——url 数组当线路切，不只取第一条

## 先说结论

用户 12:57 真机上报：汽水音乐 py 源点歌，影视没播成功，也没有歌词。日志里 MPV 在打开
`/["无损音质","http://127.0.0.1:39897/audio/xxx","全景声","http://127.0.0.1:39897/audio/yyy",...`
当文件路径，`Cannot open file`，随后 `retry sniff` 拿同一串也失败。`playerContent` 本身是
成功的（len=4288），问题只在解析。

根因：汽水音乐 `playerContent` 返回的 `url` 不是字符串，而是一个 JSON 数组，label 和 URL
交替：`["无损音质","http://...","全景声","http://...","录音室音质","http://..."]`。
`SpiderHelper.parsePlay` 原来是 `obj.optString("url", "")`，`optString` 遇到 JSONArray 会
返回整个数组的 JSON 文本，`info.url` 就变成整串，播放器原样交给 MPV 当路径，自然失败。

fix53 不只取第一条：把这个数组当成**多线路（音质线路）**处理，每一对（label, url）都是一条
可切换的线路，接进播放器现有的“清晰度”切换入口。

## 改了什么（3 个文件）

| 文件 | 改动 |
|---|---|
| `spider/SpiderHelper.java`（+72/-1） | `PlayInfo` 加 `lines`（`ArrayList<PlayLine>`），`PlayLine` 是 label + url 的小静态类。`parsePlay` 碰到 `url` 是数组时，把交替的 label/url 对全解析进 `lines`（对象形 `{"label":...,"url":...}` 也认；裸 URL 没 label 也收一条；label 后面不是 URL 就跳过），`info.url` 仍默认取第一条（“无损音质”）；一条可用 URL 都没有就留空，走原有“没有拿到播放地址”失败分支，记 `native playinfo url array no usable url len=...`；取到记 `native playinfo url from array lines=N`。`url` 是字符串时 `lines` 为空，行为和以前一样。fix52 的 `subsUrl`/`lrc` 解析不动；源既没给 `subs` 也没给 `lrc` 时记 `native playinfo no lyrics fields`（一眼看出这个源给没给歌词字段）。 |
| `spider/SpiderMpvPlayerActivity.java`（+74/-9） | 新字段 `qualityLines` + `qualityIdx`；`notePlayLines(info)` 在解析成功和预取命中两处都记（切集/切源后重新记，旧列表作废；`switchLine` 里也先清掉）。新 `switchQualityLine(idx)`：直接换这条的 URL 走 `playCandidateUrl(url, 0)` 播，**不重新调 `playerContent`**（地址已经全在手里），记 `native mpvplayer switch quality line=<label>`（只记 label），弹 Toast“音质：xxx”。`showQualityDialog()`（⚙ 设置 → 清晰度）改成合并列表：本集的音质线路放前面（“无损音质 / 全景声 / 录音室音质”），源线路（from）放后面；只有一个源、但有多条音质线路时，弹窗也能打开（以前是“只有一个清晰度”）；两维同时存在时打勾只标音质线路那一维。设置弹窗里的“清晰度：xxx”改成优先显示当前音质线路的 label。 |
| `spider/SpiderPlayerActivity.java`（+17/-0） | 原生 MediaPlayer 没有换线路 UI：只把 `lines` 记到 `qualityLines` 字段 + 记日志 `native player quality lines=N [无损音质/全景声/录音室音质]`（只记 label），切线路 UI 以后再接；MPV 那边已完整。 |

## 音质线路怎么切

播放时点 ⚙ 设置 → **清晰度**（或点“清晰度：无损音质”那一行）→ 弹窗里前面就是音质线路：
`无损音质 / 全景声 / 录音室音质`，当前那条打勾；点一条直接换地址播，不用等重新解析。
默认播第一条（无损音质）。切到别的集，音质线路按新那集的解析结果重新记，回到第一条。

源线路（下面详情区的“线路”行、弹窗后半段）还是老样子：切源会换源重解析同一集。

## 歌词和切线路的关系

切音质线路是 `loadfile` 换地址，MPV 的 `MPV_EVENT_FILE_LOADED` 会再次触发，`currentSubsUrl`
还在，**外挂字幕会自动重新 `sub-add`，不用单独处理**。也就是说切完音质，歌词字幕跟着新地址
重新加上，日志里会再出现一次 `native mpvplayer subs url len=...`。

如果日志里有 `native playinfo no lyrics fields`，说明汽水音乐这个源没给 `subs`/`lrc` 字段，
那歌词就不是播放器的问题，是源没给——先看这行再说。

## 怎么试

装上后，影视里点同一首汽水音乐的歌：

1. 能不能播起来（以前是 `Cannot open file` 直接失败）。
2. 点 ⚙ 设置 → 清晰度，看有没有“无损音质 / 全景声 / 录音室音质”三条，点“全景声”切过去能不能接着播。
3. 看日志 `Download/spider-debug.txt`：
   - `native playinfo url from array lines=3`（确认数组解析成 3 条线）
   - `native mpvplayer switch quality line=全景声`（确认切线走了新路）
   - `native mpvplayer subs url len=...` 有没有（有 = 源给了字幕，MPV 加上了）
   - `native playinfo no lyrics fields` 有没有（有 = 源没给歌词字段，歌词出不来是源的问题）

## 解压

跟 fix52 的 3 个文件是同一批（fix53 是在 fix52 版上改的），解压顺序：**fix51 → fix52 → fix53**
（fix52 里那 3 个文件会被 fix53 的新版盖掉，这是对的；不要反过来解）。

```bash
cd ~/webmonkey
unzip -o ~/Download/reading-fix53.zip
git diff --stat
```

`git diff --stat` 应该只看到 3 个文件：

```
 .../webmonkey/spider/SpiderHelper.java            | +72 -1
 .../webmonkey/spider/SpiderMpvPlayerActivity.java | +74 -9
 .../webmonkey/spider/SpiderPlayerActivity.java    | +17 -0
```

确认没问题再往下走：

```bash
grep -c "url from array" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHelper.java
grep -c "switchQualityLine" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
git add -A && git commit -m "phase12 fix53: multi quality lines from url array" && git push
```

两个 `grep -c` 应该依次输出 **1、2**。

## 校验（本次做包时已跑过）

- 真 javac 对照：fix52 原版 3 个文件 vs fix53 改版 3 个文件，同一命令编，错误都是 **97 行**，
  消息集合完全相同（全是原来就有的缺依赖：MPVLib/Gson/catvod/R 这些 Gradle 依赖单机编没有）；
  **0 个与本次改动有关的新错误**。对照时还抓到一个真 bug：第一版编辑误删了 `PlayInfo` 的
  `subsUrl`/`lrc` 字段声明，已补回，补回后错误数回到 97 行一致。
- 单元验证（纯 org.json，不用 Android 环境，21 项全过）：汽水音乐式 JSON → `lines` 3 条，
  label/URL 一一对应（无损音质/全景声/录音室音质），`info.url` 是第一条，
  `subsUrl`/`lrc` 仍能读到；字符串 url 的 JSON → `lines` 为空、行为不变；空数组 / 全是 label
  无 URL / url 缺失 → 返回空 url 不崩；对象形数组元素也认。
- **没在真机验证过**：切音质、字幕重加、设置里当前值显示，都要你装上确认。
