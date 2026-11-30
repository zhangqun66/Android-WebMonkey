# Phase 11 fix1：补 HorizontalScrollView 的 import

## 原因

Actions run #49 编译失败（commit 3fd9b82，1 分 13 秒）：

```
error: cannot find symbol
  symbol: class HorizontalScrollView
  location: class SpiderSheet
  SpiderSheet.java:459 / SpiderSheet.java:563（各报两次，共 4 个错误）
```

根因：SpiderSheet.java 里用了两次 `new HorizontalScrollView(activity)`（分类条横向滚动、源选择弹窗 tab 栏），但 import 列表里漏了这一行。javalang 只验语法不验符号，所以打包时没发现；以 Actions 编译为准。

## 改了什么

只改 1 个文件，1 行：

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderSheet.java`：在 `import android.widget.EditText;` 后面加一行
  `import android.widget.HorizontalScrollView;`

其余 16 个文件与 phase11 包完全一致，不用重解压。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix1.zip; git add -A; git commit -m "phase11 fix1: missing HorizontalScrollView import"; git push
```

## 验收

- Actions 变绿，产物 apk 出现（1 个）。
- 装机验收同 phase11：默认纯白界面、5 种排版切换、源弹窗里 py 现扫、详情播放照旧。

## 已知限制

- 本地只验了 javalang 语法 + import 齐全（全 spider 目录扫过，没有别的类用 HorizontalScrollView 却缺 import）；真正编译以 Actions 为准。
