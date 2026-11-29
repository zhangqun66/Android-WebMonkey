# Phase 3 fix4：首页跑两次互相打架，数据到了也画不出来（只改 index.html）

## 你发的日志说明了什么

数据其实已经到了：`categoryContent ok len=11857`，11.8KB 的视频列表拿到了，
但页面上还是转圈。原因是首页跑了**两次**：

1. `loadSites` 直接调 `route()` 跑了一次首页；
2. 设 `location.hash` 又触发一次滞后的 `hashchange`，20 多秒后又跑了一次首页。

两拨流程互相覆盖页面：第二拨重画了页面，把第一拨的列表容器换掉了；
第一拨有数据的结果画到了一个已经不在页面上的旧容器里，屏幕上永远是转圈。
而且两拨的分类请求会同时走网络，互相堵着页面线程。

## 这一版改了什么（只改 index.html 一个文件）

1. **防重入**：首页和分类各只允许一个在途加载，重复的直接跳过；
   过期的结果（比如切了站点之后才回来的旧数据）直接丢掉，不碰页面。
2. **画到活的容器里**：列表每次都重新找容器，不用那个可能已被重画换掉的旧节点。
3. **不再等定时器**：`callAsync` 之前先等 `setTimeout(30)` 再调桥，
   这只定时器在这台手机上两次都被饿死 20 多秒才触发，数据根本到不了页面。
   现在直接同步调桥，数据一定到；代价只是转圈可能画不出来
   （数据一般 1 秒内就到，先卡一下旧画面，再直接出数据）。

## 本地已验证

- index.html 的 `<script>` 抽出来 `node --check` 通过。没条件全编译，仍需 GitHub Actions 编译。

## 安装步骤（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase3-fix4.zip
git add -A
git commit -m "phase3 fix4: guard duplicate home/category loads, sync bridge call, render into live container"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载），打开「影视」。

## 验收

1. 打开「影视」，69 个栏目和第一个分类（今日说法）的海报应该在 1-3 秒内出来，不用再等 20 多秒。
2. 点别的栏目、点「加载更多」，都应该正常出数据。
3. 如果还转圈：把 Download/spider-debug.txt 的最后 10 行发我。
