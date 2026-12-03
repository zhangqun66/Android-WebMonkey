# fix55（MPV 内联歌词）：py 音乐源的 lrc 在影视 MPV 播放器里显示

## 先说结论

用户反复报的“我们影视没有歌词出现，TVBox 已经有了”，根因不在 fix51/52/53 没装——是播放器根本没有“内联 lrc → 显示”这条路：

- 汽水音乐.py 的 `playerContent` 只返回内联 `lrc` / `lrcx`，**没有 `subs` 字段**（grep 核实过，整个文件无 `subs`）。TVBox 的播放器直接渲染内联 `lrc`，所以 TVBox 有词。
- 咱们 MPV 播放器不渲染内联 `lrc`：fix52 只接了 `subs`（外挂字幕 URL）走 `sub-add`，内联 `lrc` 只记了一条日志长度（`native mpvplayer lrc present len=...`），不显示。所以凡是只给内联 `lrc` 的源（汽水音乐就是），咱们永远没词。
- 另外 fix52 的 `subs` 路也脆弱：`subs` 地址是 py 自己起的本地小服务（`http://127.0.0.1:随机端口/s/xxx.srt`），服务一停、MPV 拉不到，字幕就加不上，而且加了也不一定自动选中。

fix55 的做法：**App 自己把内联 lrc 转成 SRT 文件再 sub-add，不依赖 py 的本地服务。**

## 改了什么（3 个文件）

| 文件 | 改动 |
|---|---|
| `spider/SpiderHelper.java` | **+106**：新静态工具 `lrcToSrt(String lrc)`（+ 两个私有帮手 `parseLrcStamp` / `formatSrtTime`）。只认 `[mm:ss.xx]` / `[mm:ss.xxx]` 时间戳行；`[ti:]` / `[ar:]` 这类元数据行和空文本行跳过；一行多个时间戳拆成多条；按时间排；每条显示到下一条的时间戳，最后一条 +4 秒（和落雪.py 里 `lrc_to_srt` 的 tail=4.0 一致）。SRT 格式：序号、`HH:MM:SS,mmm --> HH:MM:SS,mmm`、文本、空行。输入为空或解析出 0 条返回 `""`，不崩。 |
| `spider/SpiderMpvPlayerActivity.java` | **+68/-10**：新字段 `currentLrcSrtPath`（临时 SRT 文件路径）+ `currentLrcSrtLen`（SRT 文本长度，只记日志用）。`notePlayLyrics` 改成：有内联 `lrc` 就调 `lrcToSrt`，结果写进 `getCacheDir()` 的临时文件（`lyrics_<URL hash>.srt`，写之前删掉上一集的旧文件），路径记在 `currentLrcSrtPath`；转出 0 条时只记 `lrc present len`（沿用 fix52 日志）；写失败记 `lrc srt fail`。起播后（`MPV_EVENT_FILE_LOADED`）改策略：**优先走内联 lrc 的本地 SRT 文件**（`sub-add <路径> select`），**只有 `lrc` 为空、但有 `subsUrl` 时才用 fix52 原来的 `sub-add <subsUrl>`**；加完把 `sub-visibility` 设成 `yes`，确保新加的字幕轨可见（`sub-add … select` 和 `set sub-visibility` 都是 mpv 标准命令，`set` 的用法和换声道/改比例那几处一样）。两种都为空时什么都不做。切音质线路后 `FILE_LOADED` 再触发，路径还在，自动重新加一次（和 fix52 的 `currentSubsUrl` 重加逻辑对称）。换源时旧一集的歌词（临时 SRT 路径 + `subsUrl`）一起清掉，避免新解析完成前把旧歌词重新加上。 |
| `spider/SpiderPlayerActivity.java` | **+4/-1**：原生 MediaPlayer 播放器只记日志：内联 `lrc` 时多记一条转出的 SRT 长度（`native player lrc present len=... srt len=...`，0 = 转不出东西），不做 UI 改动。 |

`SiteApi.playerContent`、`SpiderPython`、fix53 的多线路逻辑没动；`parsePlay` 里 `lrc` / `subsUrl` 的解析已在 fix52（确认还在，`subsUrl` 仍为 3 处）。

## 歌词怎么显示的

点一首汽水音乐的歌 → 解析拿到内联 `lrc` → App 转成 SRT 写进缓存目录 → MPV 起播后 `sub-add` 这个本地文件（显式选中 + 打开字幕可见性）→ 歌词像字幕一样跟着音频显示。整个过程不碰 py 的本地小服务。

## 限制（先说清楚）

- **只有 MPV 播放器显示歌词。** 原生 MediaPlayer 播放器只记日志。
- **显示的是按行同步的字幕歌词，不是逐字高亮。** `lrcx`（逐字版）不渲染；SRT 是行级时间戳，歌词按行出现。
- 临时 SRT 文件存在 `getCacheDir()`，写新文件时删旧文件；App 缓存被清时文件会丢，但下次解析成功会重新生成。
- **没在真机验证过**：`sub-add` 本地文件路径能不能吃、字幕显不显示、切音质后重加正不正常，要你装上点一首歌试。

## 怎么试

装上后，影视里点一首汽水音乐的歌，看画面下方有没有歌词字幕。再看日志 `Download/spider-debug.txt`：

- 有内联歌词并加上了：`native mpvplayer lrc srt file len=...`
- 源没给歌词字段：`native playinfo no lyrics fields`
- 只有 `subs`（落雪.py 那种）：`native mpvplayer subs url len=...`
- 加失败：`native mpvplayer sub-add fail: ...`（把这行贴我）
- 转 SRT 失败：`native mpvplayer lrc srt fail: ...`（把这行贴我）

如果有 `lrc srt file len` 但画面没词，可能是字幕轨道样式或 MPV 的字幕渲染问题，把 `mpv.log`（应用私有目录）最后一段贴我。

## 解压

解压顺序 **fix51 → fix52 → fix53 → fix55**（fix55 的 3 个文件会盖掉 fix52/fix53 的同名文件，这是对的，不要反过来解）。

```bash
cd ~/webmonkey
unzip -o ~/Download/reading-fix55.zip
git diff --stat
```

`git diff --stat` 应该只看到 3 个文件（都是 `+` 新增为主）：

```
 .../webmonkey/spider/SpiderHelper.java            | +106
 .../webmonkey/spider/SpiderMpvPlayerActivity.java | +68 -10
 .../webmonkey/spider/SpiderPlayerActivity.java    | +4 -1
```

确认没问题再往下走：

```bash
grep -c "lrcToSrt" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHelper.java
grep -c "lrcToSrt" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
grep -c "currentLrcSrtPath" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
git add -A && git commit -m "phase12 fix55: mpv inline lrc to srt" && git push
```

三个 `grep -c` 应该依次输出 **1、1、11**。

## 校验（本次做包时已跑过）

- 真 javac 对照：fix53 原版 3 个文件 vs fix55 改版 3 个文件，同一命令编，错误都是 **306 行**，错误消息集合完全相同（全是原来就有的缺依赖：MPVLib/Gson/catvod/R 等 Gradle 依赖单机编没有）；**0 个与本次改动有关的新错误**（没有一条报错提到 `lrcToSrt` / `currentLrcSrtPath` / `sub-visibility`）。
- 单元验证（纯 Java，调真实的 `SpiderHelper.lrcToSrt`，**12/12 通过**）：标准多行（每条显示到下一条、最后一条 +4 秒）、`[ti:]/[ar:]` 元数据跳过、一行多时间戳拆成多条、单行 +4 秒（`.34` = 340 毫秒）、空输入/null 返回 `""`、只有元数据返回 `""`、三位毫秒 + CRLF 行尾、空文本行跳过、乱序时间戳按时间排、`[by:]/[offset:]/[xx:yy]` 非法行跳过、无小数时间戳 `[1:02]` 也认。
- `SiteApi.playerContent` 没动，`SpiderPython` 没动，fix53 多线路逻辑没动。
- **没在真机验证过**：上面“怎么试”那一段要你装上确认。
