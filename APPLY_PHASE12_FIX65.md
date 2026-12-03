# APPLY_PHASE12_FIX65.md — fix65：线路 tab 显示配置名（王二小线路），不是链接

## 问题（2026-12-03 21:42 截图）

数据源选择弹窗的线路 tab 显示：

```
https://9280.kstore.vip/aiwex.json (296)
```

用户要求：线路应该显示**王二小**（lines.json 里的 name），不是后面的链接。

## 根因

prefs 里只存 `kind:value`（`url:https://9280.kstore.vip/aiwex.json`），
显示名没存。恢复已选线路时 `Line.fromPref()`（SpiderLine.java）拿
value 当 name：

```java
if (pref.startsWith(KIND_URL + ":")) {
    String url = pref.substring((KIND_URL + ":").length());
    return new Line(KIND_URL, url, url);   // name = url 本身
}
```

file 线路同理：`new Line(KIND_FILE, f.getName(), path)`，name 是文件名
（bb.json），不是“主线路”。

`SpiderSheet` 的线路 tab 标题取的就是 `currentLine.name`
（SpiderSheet.java 约 660 行），所以 tab 上显示一长串链接。
lines.json 本身解析得没错（`parseLinesFile` 建的是
`Line(KIND_URL, name, url)`），只是每次从 prefs 恢复时名字丢了。

## 本轮改动（只改 1 个文件）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderLine.java`
（以 fix60 版为底）：

`getSavedLine()` 恢复后多一步 `withDisplayName()`——
按 kind+value 去 `scanLocalLines()`（lines.json，带缓存）里找回配置名，
找到了就返回 lines.json 里的那条 Line（带“王二小线路”这个名字），
找不到（lines.json 改了/删了这条，或抽屉里远程输入的链接）才回退
到 fromPref 的名字。内置线路不用找。

`fromPref()` 本身不动（它也被别处直接调，改签名风险大）；
`toPref()` / `saveLine()` 也不动（存的还是 kind:value，名字每次
从 lines.json 现找，改了 lines.json 里的 name 下次打开就生效）。

## 验证

- 真 javac：fix65 与 fix60 基线同命令编译，错误行数都是 56 行，
  路径+行号归一化后逐行 diff 完全一致，**0 个新错误**
  （56 行全是单机缺依赖的既有报错）。

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60
→ fix61 → fix62 → fix63 → fix64 → **fix65**（fix65 最后解，只覆盖 SpiderLine.java 一个文件）

## 真机验收

进影视 → 打开数据源选择，线路 tab 应显示 **王二小线路 (296)**
（不是 https://9280.kstore.vip/aiwex.json (296)）。
切到主线路应显示 **主线路 (40)**，内置线路显示 **内置线路**。
