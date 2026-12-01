# Phase 11 fix3：给 Chaquopy 装 beautifulsoup4（123TV.py 要 bs4）

## 原因

15:26 日志（fix2 已装机）：选 py 程序整条链都通了（pick tap → extend ok → saved last →
pill ok → loadHome seq=2 → target found → spider loaded），闪退已修好。但 123TV.py
的 homeContent 返回了错误分类：

```
PY加载失败: 初始化失败: PyException: ModuleNotFoundError: No module named 'bs4'
```

123TV.py `import bs4`（BeautifulSoup），Chaquopy 的 Python 里没装。和第 6 期 fix5
装 requests 是同一个毛病（那次是 youtube(3601).py 要 requests）。

## 改了什么

只改 1 个文件：

- `android-studio-project/WebMonkey/build.gradle`：chaquopy 的 pip 块里加一行
  `install "beautifulsoup4"`（纯 Python 包，pip 直接装；CI 上 Python 3.10 已有，
  workflow 里 actions/setup-python@v5 装 3.10，requests 就是这么装进来的）。

其余文件与 fix2 完全一致，不用重解压。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix3.zip; git add -A; git commit -m "phase11 fix3: chaquopy pip install beautifulsoup4"; git push
```

## 验收

- Actions 变绿，产物 apk 出现。
- 装机后点 123TV.py：首页正常出分类，不再报 `No module named 'bs4'`。
- 如果 123TV.py 接下来再报缺别的模块（比如 lxml），把模块名贴我，再加一行就行。

## 已知限制

- 本地没法跑 Gradle 编译（没 Android SDK），以 Actions 编译为准；pip 装包在编译时
  由 Actions 跑，APK 会大一点（beautifulsoup4 约几百 KB）。
