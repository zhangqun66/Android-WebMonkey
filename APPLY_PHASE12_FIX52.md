# fix52（MPV 歌词）：py 音乐源的歌词在影视 MPV 播放器里显示

## 先说结论

py 音乐源（落雪音乐）的 `playerContent` 返回的 JSON 里本来就有歌词：

- `lrc`：标准滚动歌词文本；
- `lrcx`：逐字版歌词；
- `subs`：外挂字幕数组，`[{"name":"歌词","url":"http://127.0.0.1:随机端口/s/xxx.srt","lang":"zh"}]`，SRT 文件由 py 自己起的本地小服务提供。

以前咱们项目里 `parsePlay` 只读 `url` / `parse` / `jx` / `header`，这三个歌词字段直接丢了，播放器自然没词。fix52 就是把歌词接进来：**MPV 播放器起播后用 `sub-add` 把 SRT 外挂字幕加上，歌词以字幕形式显示在画面上。**

## 改了什么（3 个文件，都是新增，0 删除）

| 文件 | 改动 |
|---|---|
| `spider/SpiderHelper.java` | `PlayInfo` 加两个字段：`subsUrl`（外挂字幕地址）、`lrc`（内联歌词文本）。`parsePlay` 里读：`subs` 数组取第一个元素的 `url`，`lrc` 直接读。原有 `url`/`parse`/`jx`/`header` 逻辑不动。 |
| `spider/SpiderMpvPlayerActivity.java` | 解析成功后记下本集的 `subsUrl`（`notePlayLyrics`，解析成功和预取命中两处都记）；文件加载完（`MPV_EVENT_FILE_LOADED`，起播后）调 `mpv.command(new String[]{"sub-add", subsUrl})` 加外挂字幕，加失败只记日志不崩；记一条 `native mpvplayer subs url len=...`（只记长度不记完整 URL）。没有外挂字幕、只有内联 `lrc` 时记一条 `native mpvplayer lrc present len=...`。 |
| `spider/SpiderPlayerActivity.java` | 原生 MediaPlayer 播放器只记日志：`native player subs url len=...` / `native player lrc present len=...`，不做 UI 改动。 |

## 歌词怎么显示的

点一首 py 音乐源的歌 → 解析拿到 `subs[0].url`（比如 `http://127.0.0.1:45678/s/abc123.srt`）→ MPV 起播后 `sub-add` 把这个 SRT 加进来 → 歌词像字幕一样跟着音频显示。SRT 内容是 py 那边把 `lrc` 转出来的，歌词文本本身不用咱们再取。

## 限制（先说清楚）

- **只有 MPV 播放器显示歌词。** 原生 MediaPlayer 播放器外挂字幕不好接，只记日志；想在原生播放器也看词，得另做。
- **内联 `lrc` 暂不渲染。** 只有 `subs`（外挂字幕）会显示；`lrc`/`lrcx` 现在只解析 + 记日志长度，不画滚动歌词 UI。后续要做滚动歌词再单独一轮。
- 没装 py 音乐源、或者源没给 `subs`，行为和以前完全一样（`subsUrl` 为空就不加字幕）。
- **没在真机验证过**：`sub-add` 能不能吃 `127.0.0.1` 的 SRT 地址、字幕显不显示，要你装上点一首歌试。

## 怎么试

装上后，影视里点一首落雪音乐源的歌，看画面下方有没有歌词字幕。再看日志 `Download/spider-debug.txt`：

- 有外挂字幕：`native mpvplayer subs url len=...`
- 只有内联歌词：`native mpvplayer lrc present len=...`
- `sub-add` 加失败：`native mpvplayer sub-add fail: ...`（把这行贴我）

如果有 `subs url len` 但画面没词，可能是字幕轨道默认没选中或样式问题，把 `mpv.log`（应用私有目录）最后一段贴我。

## 解压

跟 fix48/49/50 没有重叠文件；跟音乐桥那份 fix52（`music-fix52.zip`）改的文件也不重叠，可以都装。

```bash
cd ~/webmonkey
unzip -o ~/Download/reading-fix52.zip
git diff --stat
```

`git diff --stat` 应该只看到 3 个文件（都是 `+` 新增）：

```
 .../webmonkey/spider/SpiderHelper.java            | +14
 .../webmonkey/spider/SpiderMpvPlayerActivity.java | +26
 .../webmonkey/spider/SpiderPlayerActivity.java    | +7
```

确认没问题再往下走：

```bash
grep -c "subsUrl" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHelper.java
grep -c "sub-add" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
git add -A && git commit -m "phase12 fix52: mpv lyrics subs" && git push
```

两个 `grep -c` 应该依次输出 **2、4**。

## 校验（本次做包时已跑过）

- 真 javac 对照：原版 3 个文件 vs 改版 3 个文件，同一命令编，错误集合完全相同（100 行，都是原来就有的缺依赖错误：`R` 类、catvod/Gson/MPVLib 这些 Gradle 依赖单机编没有）；**0 个与本次改动有关的新错误**（没有一条报错提到 `subsUrl` / `notePlayLyrics` / `sub-add` / `currentSubsUrl`）。
- `SiteApi.playerContent` 没动（本来就是透传），`SpiderPython` 没动。
- **没在真机验证过**：上面“怎么试”那一段要你装上确认。
