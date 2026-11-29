# Phase 6 fix5：pip requests + 播放页选集 + 抽屉分类定位 + kinds 映射

## 这包修了什么

1. **py 脚本缺 requests（A）**：线路里的 .py 脚本 `import requests`，之前 Chaquopy 一个 pip 包都没装，init 直接报 `ModuleNotFoundError: No module named 'requests'`，PY聚合/JS聚合的分类也跟着返回空。现在 WebMonkey/build.gradle 的 chaquopy 块里加了 `pip { install "requests" }`（依赖 certifi、urllib3 等由 pip 自动装），CI（.github/workflows/build.yml）里加了 `actions/setup-python@v5`（Python 3.10）这一步——装了 pip 包后编译机上必须有同版本 Python 3.10，不然编译会报错。
2. **播放页选集（B）**：控制条上“下一集”旁边多了个 **“选集”** 按钮，点开底抽屉列出全部剧集，当前那集高亮、打开时自动滚到当前集，点哪集就跳哪集（走的还是原来下一集那条路：停后台 → 换集 → 重新取播放地址 → 播）。点正在播的那集不会重播。下一集按钮照旧。
3. **抽屉分类定位（C）**：从“全部分类”抽屉里点了一个分类后，顶上的分类横滑条会跟着滚过去，让选中的分类露出来（尽量居中），高亮本来就有。
4. **kinds 映射（D）**：TgNews / TgMusic / TgAudioBook 这类站的 homeContent 不返回标准 `class`，而是 `{"code":200,"data":{"kinds":[{"kind":"novel","label":"小说"},...]}}`，之前首页显示 class=0、一个栏目都没有。现在没有 class 但有 data.kinds 时，自动把 kinds 映射成栏目（小说/听书/音乐/新闻），日志里会记一行 `native homeContent kinds mapped site=<站名> count=4`。点分类后调 categoryContent(tid=kind)，spider 认不认这个 tid 由它自己决定，日志会如实记下结果。

## 安装（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase6-fix5.zip
git add -A
git commit -m "phase6 fix5: pip requests + player episode jump + drawer scroll"
git push
```

等 Actions 变绿后下载 APK（运行页底部 Artifacts → apk），解压出 APK **直接覆盖安装，别先卸载**（卸载会把“所有文件访问”权限清掉）。

## 验收

1. **PY演示**：切到 PY演示，首页应该出 5 个栏目（和以前一样，不再报那个错）。
2. **油管3601 / PY聚合 / JS聚合**：分类应该出数据了，不再报 `ModuleNotFoundError: No module named 'requests'`。如果日志里出现**下一个** `ModuleNotFoundError: No module named 'xxx'`，把那行贴回来——说明那个脚本还要别的包，下一轮再加。
3. **播放页选集**：播一个多集的（比如头条精选那种 200 集的），点“选集”，抽屉应该直接停在正在播的那集上，点第 10 集就跳到第 10 集。
4. **抽屉分类定位**：点 ☰ 全部分类，选一个靠后的分类（比如第 40 个），抽屉关掉后顶上的分类条应该滚到那个分类，高亮在它身上。
5. **TgNews / TgMusic / TgAudioBook**：首页应该出 4 个栏目（小说/听书/音乐/新闻），日志里有 `native homeContent kinds mapped` 那行。点进一个栏目看有没有列表——有就全通了，没有的话把日志贴回来。

## 已知限制（这轮不修）

- **油管推流（YtApi）播不了**：它的播放地址是 `http://127.0.0.1:8765/api/youtube/play?...`，要手机上跑着 Go 服务（8765 端口）才行，现在没跑，prepareAsync 一直等不到结果。数据（分类/详情）是通的。这是下一轮的事（把 Go 服务接进来），不是 bug。
- **FLV 直播播不了**：比如虎牙的 `.flv` 地址，系统自带播放器不支持 FLV（`what=1 extra=-2147483648`），点“外部播放器打开”用别的播放器播。
- **type=4 的站**（爱瓜、数据暴露、独播库py-t4）还是不支持，需要一个站的完整配置样本才能做。
- **Youtube1**：yt.jar 里没有这个类，配置和 jar 对不上，代码修不了，换 jar 或改配置。
- 首次启动装了 requests 后，Python 启动时解压的资源会多一点，第一次打开影视页可能比以前慢几秒，之后就正常了。
