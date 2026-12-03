# fix51：py 服务的歌词搬进咱们项目（MusicUiManager + 8084 桥）

## 先说结论

你问的“py 服务能出歌词，咱们项目 py 不行”，根因在 01:08 那次已经对过了：
歌词不是视频 `playerContent` 的功能，是音乐那条专线——`MusicApiSpider`
取歌词 + `MusicUiManager` 用 WebView 渲染——才有的。咱们项目里既没有
`MusicUiManager`，也没有接 py 服务的那座桥。

fix51 就是把这条专线搬过来，只搬“py 服务 → 歌词播放器”这一段：

- 新 `spider/MusicUiManager.java`（原 `spider_0_4atf.zip` 里的，1209 行，
  只改包名 + `Init.getActivity()` 那一行）
- 新 `spider/MusicBridgeServer.java`（原 zip 里的，118 行，改包名 + 改分发）
- 改 `spider/SpiderDialogBridge.java`：加一个取前台 Activity 的公开方法
- 改 `App.java`：`onCreate` 里拉起这座桥（127.0.0.1:8084）

搬完之后，你那个 py 服务不用改：它照常往 127.0.0.1:8084 发
`{"action":"openMusicPlayer","params":"{...}"}`，咱们 App 就弹出带歌词
的音乐播放器（歌词由 py 服务在 params 里带 `lrcContent` / `lrc` / `lyric`）。

## 移植时发现的一个坑（已绕过，没照抄）

zip 里那份 `MusicBridgeServer` 原样是调
`GoBridgeHelper.executeFromGo(action, params)` 的，但 zip 里那份
`GoBridgeHelper` 的 switch 只有 `evalWebViewJs` / `evalDetailWebViewJs` /
`sniffVideo` / `openVodUi` 四个 case，**没有 `openMusicPlayer`**。
照抄的话桥会回 `{"ok":false,"error":"未知指令 openMusicPlayer"}`，
播放器永远打不开。所以 fix51 的桥改成直接分发：
`openMusicPlayer` → 静态持有的 `MusicUiManager.openMusicPlayer(params)`，
未知 action 仍回 error。协议（每行一条 JSON，`\n` 结尾）没变。

另外两个核对过的点：

- `MusicUiManager` 全文件只有一个外部依赖：`open()` 里的
  `Init.getActivity()`（jar 的静态 Activity 持有类，宿主没有）。
  改成 `SpiderDialogBridge.getForegroundActivity()`，就是 fix18 整合
  `NovelUiManager` 时的同款改法；`SpiderDialogBridge.install` 本来就
  在 `App.onCreate` 里跑，前台 Activity 跟踪现成的，不用新起。
- 端口不冲突：JsServer 占 8083，代理占 9978–9998，8084 没人用。
  歌词 HTML 是 inline 的（`loadDataWithBaseURL`，不拉 CDN），
  播放器本身不依赖 `MusicApiSpider`。

## 没做的事（有意的）

- **`MusicApiSpider` 没搬**。那是 App 内置的音乐聚合源（自己调歌词接口
  取歌词），继承 jar 的 `Spider` 基类，要进 jar 才能当源用；你问的是
  py 服务那条路，不需要它。以后想在 App 里直接搜歌、不用外部 py 服务，
  再单独做。
- **视频 py 源还是没有歌词**。`playerContent` 那条路没动，视频播放器
  本来就不认歌词字段。歌词只走音乐播放器。
- `MediaProvider` / `127.0.0.1:1988` / 网易 API 那条兜底链路原样保留，
  只有播放列表里某首歌只有 id、没有直链时才走得到；桥接路径
  （params 里带 `realUrl`）不需要它。

## 解压（跟 fix48/49/50 没有重叠文件，顺序随便；只跟 App.java 有关）

```
cd ~/webmonkey
unzip -o ~/Download/music-fix51.zip
git diff --stat
```

`git diff --stat` 应该只看到 4 个文件：

```
 .../webmonkey/App.java                          | +8 行左右
 .../webmonkey/spider/MusicBridgeServer.java     | 新文件
 .../webmonkey/spider/MusicUiManager.java        | 新文件
 .../webmonkey/spider/SpiderDialogBridge.java    | +8 行左右
```

注意：**App.java 如果出现大段删除/改动，先别提交**——包里的 App.java
是从本地工作区拷的（最后一次改动是 fix25），fix26–fix50 都没动过它，
正常应该只有上面那几行新增。确认没问题再往下走：

```
grep -c "getForegroundActivity" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderDialogBridge.java
grep -c "dispatch" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/MusicBridgeServer.java
grep -c "openMusicPlayer" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/MusicUiManager.java
git add -A && git commit -m "fix51: music lyrics bridge (MusicUiManager + 8084)" && git push
```

三个 `grep -c` 应该依次输出 **1、3、2**。

## 怎么试

先确认桥起来了（不用 py 服务也能测；把 `https://example.com/test.mp3`
换成任意一个能直接播的 mp3 直链）：

```
python3 -c "import socket,json; p=json.dumps({'title':'测试','realUrl':'https://example.com/test.mp3','lrcContent':'[00:00.00]第一行\n[00:05.00]第二行','playlist':'[]'}); s=socket.create_connection(('127.0.0.1',8084),timeout=5); s.sendall((json.dumps({'action':'openMusicPlayer','params':p})+'\n').encode()); print(s.recv(4096).decode()); s.close()"
```

应该回 `{"ok": true, "result": "success"}`，同时 App 里弹出音乐播放器，
歌词显示“第一行 / 第二行”。如果回 `{"ok": false, ...}`，把 error 贴我。

再测真的：py 服务照常跑，点一首歌——应该直接弹出同一个播放器、
歌词跟着音频滚动。返回键关播放器，菜单键（MENU）是最小化成悬浮窗。

如果点歌没反应：先看是不是 sojar/TVBox 那个 App 也在后台跑着——
8084 一个端口只能一个人占，先占的赢，后起的桥起不来（只记一行日志，
不报错）。只留咱们 App 在前台再试一次。

## 校验（本次做包时已跑过）

- 真 javac 0 错误（JDK 17 + Android API 35 的 android.jar）：
  `MusicUiManager.java` + `MusicBridgeServer.java` +
  `SpiderDialogBridge.java` + `App.java` 四个文件一起编过
  （App.java 另三个依赖用桩顶着：`Runtime` / `TLSSocketFactory` /
  `CrashHandler` / `SpiderPython` / `SpiderRuntime` /
  `CacheFileHelper`；桩只在本地校验用，不在包里）。
  只有一行 deprecation 提示（WebView/Dialog 老 API），不是错误。
- `Init.` / `GoBridgeHelper` 在代码里已清零（只剩注释里说明改动的文字）。
- **没在真机验证过**：桥能不能绑上 8084、播放器弹不弹、歌词滚不滚，
  都要你装上按上面两步试。

## 备注：编号

之前准备过一个“阅读器内侧边栏目录也改流式”的后续，本来想叫 fix51，
还没做、也没跟你提过这个号。音乐这包先占了 fix51，那个后续顺延成
fix52，等你确认 fix50 在详情页好用了再做。
