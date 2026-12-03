# fix56：纯音频时强制开视频窗口，让歌词字幕画出来

## 根因（用户真机日志已证实）

装了 fix55 后播汽水音乐，`Download/spider-debug.txt` 显示整条链都通了：

- `native playinfo url from array lines=4`（fix53 多线路正常）
- `native mpvplayer lrc srt file len=1691`（fix55 的 LRC→SRT 转出来了）
- mpvlog：`Opening .../cache/lyrics_1888883086.srt`、`Detected file format: srt`、`Using subtitle decoder srt`、libass 初始化完成
- `Track added: ● Audio --aid=1 ... ● Subs --sid=1 'lyrics_1888883086.srt' (subrip ...) [external]`——字幕轨已加载且已选中（● 就是选中态）
- 但画面上就是没词。关键行：`native mpvplayer video no video track w=?`，以及 `playback restart complete @ -0.000000, audio=playing, video=eof`。

字幕轨已加载已选中，缺的是**视频输出**：这首歌是纯音频、没有视频轨，MPV 没有开 VO。MPV 的字幕是画在视频帧上的（libass → VO），没有视频输出，字幕解出来也无处显示。TVBox 用 ExoPlayer，字幕是独立的文字覆盖层（SubtitleView），不依赖视频轨，所以 TVBox 有词。fix55 只保证了“字幕轨加进去了”，没解决“没视频可画”。

## 改了什么（只改 1 个文件，基于 fix55 版）

`spider/SpiderMpvPlayerActivity.java`（+39/-7）：

1. **initMpv() 里加 `force-window` = `yes`**（`mpv.setOptionString("force-window", "yes")`，放在 `keepaspect` 后面、`mpv.init()` 之前，照着已有的选项写法）。作用：即使文件没有视频轨，也打开视频输出，画黑帧（或封面）+ 字幕。只影响纯音频文件——有视频轨的文件本来就会开窗口。`setOptionString` 必须在 `init()` 前才生效，initMpv 正好是 create → 设 option → init 的顺序。
2. **纯音频且有歌词时不显示封面图**：`ivCover` 是 MATCH_PARENT 的 ImageView，盖在 surface 上面；FILE_LOADED 原来是“无视频轨就 showCover()”，方形专辑封面正好盖住字幕常画的底部中央。改成：无视频轨且有歌词（内联 lrc 转的 SRT 或外挂 subs）时 `hideCover()`，让黑底+歌词露出来；无视频轨且没歌词时照旧显示封面。新帮手 `hasLyrics()`（`currentLrcSrtPath` 或 `currentSubsUrl` 非空）。
3. **日志**：纯音频且有歌词时记 `native mpvplayer force window for audio lyrics`（只一行）。同时有歌词时不再弹“MPV 已开播但没有视频画面（可能是视频格式问题）”的 Toast——那是音乐，不是视频格式问题；没歌词的纯音频照旧弹。
4. **没动**：fix53 多线路、fix55 的 lrcToSrt / sub-add 逻辑、原生播放器。`set sub-visibility yes` 已在 fix55，不重复。surface 本身没有“无视频轨时藏起来”的逻辑（`layoutSurfaceToVideoAspect()` 在 videoW/H 为 0 时保持铺满），不用动。

## 解压顺序

**fix51 → fix52 → fix53 → fix55 → fix56**。fix56 的 1 个文件会盖掉 fix55 的同名文件，不要反过来解。fix51/52/53/55 已经装了的，只解这一个。

## 检查（解压后）

```bash
cd ~/webmonkey
unzip -o ~/Download/reading-fix56.zip
grep -c "force-window" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
grep -c "hasLyrics" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderMpvPlayerActivity.java
git add -A && git commit -m "phase12 fix56: force window for audio lyrics" && git push
```

两个 grep 应该依次输出 **4、3**（`force-window` = 1 处设置 + 3 处注释；`hasLyrics` = 1 处定义 + 2 处调用）。

## 怎么试

装上后播一首汽水音乐的歌，看画面有没有黑底+歌词字幕（封面图这回不会再盖住了）。再看日志 `Download/spider-debug.txt`：

- 有 `native mpvplayer force window for audio lyrics` + `native mpvplayer lrc srt file len=...` = 走对了这条路；
- 还是没词的话，把 mpv.log 里 `[vo` 开头的行贴回来（看 VO 到底开没开）。

## 验证

- 真 javac 对照：fix55 原版 3 文件 vs fix56 改版 3 文件（JDK 17、`--release 8`、API 35 android.jar + 9 个依赖 jar + stubs），两边错误都是 **360 行**，归一化（去路径/行号）后错误集合**完全相同**（160 条去重后一致，全是原来就有的缺依赖：MPVLib/Gson/catvod/R 类等）；**0 个与本次改动有关的新错误**（没有一条报错提到 `force-window` / `hasLyrics`）。
- grep：`force-window` = 4（1 设置 + 3 注释），`hasLyrics` = 3（1 定义 + 2 调用），`force window for audio lyrics` = 1。

## 未验证

- 没在真机验证过：`force-window` 在这台手机的 MPV/libmpv 上能不能真的把 VO 打开、黑底+歌词是否真的画出来，需用户装上确认。
- 已知限制：只有 MPV 播放器显示歌词，原生播放器只记日志；显示的是按行同步的字幕歌词，`lrcx` 逐字版不渲染。
