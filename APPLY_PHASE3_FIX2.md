# Phase 3 fix2：执行过程写文件 + 状态栏修复 + 桥不再重复加载 jar

这一包一次解决三件事（不要一个一个改）：

## 1. 执行过程写进 Download/spider-debug.txt（你要的诊断文件）

新增 `SpiderLog`：App 启动验证、桥方法调用、页面 JS 的每一步都会往里记一行（带时间），
进程重启也不断档（旧记录会读回来接着写）。以后页面再转圈，直接打开这个文件发我，
最后一行就是卡住的地方。

记的点：
- `verify start / config loaded / verify jar done class=69` —— 启动验证
- `bridge homeContent cntv start / done len=... err=...` —— 桥的每次调用
- `SiteApi homeContent/categoryContent/... start / ok / fail` —— Java 侧每一步
- `[js] showHome start / homeContent done class=69 / loadCategory done list=...` —— 页面 JS 每一步
- JS 出错（window.onerror / unhandledrejection）也会记进去

## 2. 状态栏修复

SpiderActivity 之前继承了浏览器全屏主题，内容顶到系统状态栏下面去了。
现在清掉了全屏/透过状态栏的旗子，内容从状态栏下面开始排；页面顶栏也加了安全区内边距。

## 3. 桥不再自己另建 SiteApi（转圈的头号嫌疑）

之前：如果用户启动后立刻点开「影视」，启动验证还没建好 SiteApi，桥会自己再建一份，
两份同时拷 jar、同时 dexopt，互相抢锁，页面就一直转圈。
现在：桥先等启动验证建好的那份（最多等 5 秒），实在等不到才自己建。

## 本地已验证

- 5 个 Java 文件 javalang 语法通过；index.html 的 `<script>` 抽出来 `node --check` 通过。
- 没条件全编译（本机没有 Android SDK），仍需 GitHub Actions 编译。

## 安装步骤（Termux，和以前一样）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase3-fix2.zip
git add -A
git commit -m "phase3 fix2: spider-debug log file, status bar fix, bridge waits for shared SiteApi"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载），打开「影视」。

## 验收

1. 顶栏不再压在系统状态栏下面。
2. 打开 Download/spider-debug.txt，应该能看到一串带时间的记录，最后一行大概是
   `[js] loadCategory done ... list=...`，页面里出现 69 个栏目和第一栏的海报。
3. 如果还转圈：把 spider-debug.txt 的**最后 10 行**发我，不用发整个文件。
