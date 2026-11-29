# Phase 5 fix1：补 R 的 import（只改 3 个文件的第一行）

## 编译为什么红了

第 23 次运行在 `compileEnglishNoAdBlockDebugJavaWithJavac` 失败，58 个错误全是
`package R does not exist`：新加的三个原生页面（SpiderHomeActivity /
SpiderDetailActivity / SpiderPlayerActivity）用了 `R.layout...`、`R.id...`、
`R.drawable...`，但它们在 `com.github.warren_bank.webmonkey.spider` 这个子包里，
R 在父包 `com.github.warren_bank.webmonkey`，不写 import 编译器找不到。
以前的代码没这个问题，是因为它们要么不用 R（SpiderActivity 是代码写界面），
要么就在 app 包本身（BrowserActivity_Base）。

## 这一版改了什么

只给三个文件各加了一行：

```java
import com.github.warren_bank.webmonkey.R;
```

其他 17 个文件原封不动。本地 javalang 语法通过；仍需 GitHub Actions 编译确认。

## 安装步骤（Termux）

```bash
cd ~/webmonkey
unzip -o ~/webmonkey-phase5-fix1.zip
git add -A
git commit -m "phase5 fix1: import app R class in spider activities"
git push
```

等 Actions 绿了，下载 APK 覆盖安装（不要先卸载），打开「影视」——这次进的就是原生界面。
