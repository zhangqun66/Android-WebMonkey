# Phase 3 fix3：记日志不再卡页面（只改 SpiderLog 一个文件）

## 你发的日志说明了什么

```
11-29 19:03:37 [js] showHome start site=cntv
...（27 秒什么都没有）...
11-29 19:04:04 [js] route #/home
```

首页开始了，但 `bridge homeContent` 那一行始终没出现——页面卡在调 homeContent 之前。
最大的嫌疑是上一版的记日志方式：每记一行，都在调用线程上同步做一次
MediaStore 查询 + 全文件重写；而页面 JS 调 `B.log()` 是同步桥调用，会把页面的
JS 线程整个卡住。也就是说，**日志本身把页面卡住了**，homeContent 根本没机会跑。

另外日志里还看到验证跑了两次（19:03:08 那次到 "SiteApi created" 就断了，
19:03:26 才完整跑完 class=69），说明 App 启动后不久进程死过一次又重开了，
大概率还是之前那个浏览器自带脚本更新线程的 SQLite 老毛病，跟 spider 没关系。

## 这一版改了什么（只改 SpiderLog.java，其他文件不用动）

- `log()` 只把行追加到内存就返回，**再也不碰文件**，调用线程（尤其是页面 JS 线程）不会被卡。
- 专门一个后台写线程负责落盘，攒够了或每秒最多写一次。
- 写文件改成追加模式，不再每次重写全文；文件 Uri 只查一次就缓存起来。
- 你要的流程没变：选源（央视）→ 列出该源的 class 分类 → 自动打开第一个分类的列表。
  之前就是卡在第一步之后，这版是让路，不再挡着。

## 本地已验证

- SpiderLog.java javalang 语法通过。没条件全编译，仍需 GitHub Actions 编译。

## 安装步骤（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase3-fix3.zip
git add -A
git commit -m "phase3 fix3: async spider-debug logging, never blocks the page thread"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载），打开「影视」。

## 验收

1. 69 个栏目应该出来，第一个栏目（今日说法）的海报列表也应该出来。
2. 再看 Download/spider-debug.txt，应该能看到一整串：
   `[js] showHome homeContent done class=69` → `loadCategory done ... list=...`
3. 如果还转圈：把 spider-debug.txt 的最后 10 行发我——这版日志本身不会再卡页面，
   最后一行就是真正的卡点。
