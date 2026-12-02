# APPLY_PHASE12_FIX47 — 修阅读引擎不支持 Legado `<A,B>` 分页语法（发现分类点进去 404）

## 问题

手机看书、精品小说这两个源的发现分类（exploreUrl）里用了 Legado 的 `<A,B>` 分页写法：

- 手机看书“最新”：`/latest/<,index_{{page}}.html>`
- 精品小说“精品小说”：`/book/<,index_{{page}}.html>`

Legado 的 `<A,B>` 意思是：第 1 页用逗号前面的部分（这里是空串），第 2 页起用逗号后面的部分（`index_{{page}}.html`，`{{page}}` 换成页码）。
所以第 1 页的正确地址是 `/latest/` 和 `/book/`，第 2 页是 `/latest/index_2.html` 和 `/book/index_2.html`。

咱们引擎（`ReadEngine.replaceUrlPlaceholders`）只会把 `{{page}}` 换成 `1`，**完全不处理 `<...>`**，
结果第 1 页发出去的地址是 `/latest/<,index_1.html>` 和 `/book/<,index_1.html>`（字面带尖括号），站方回 404。
已用 curl 验证：带尖括号的地址 404，去掉尖括号的正确地址 200。

## 改了什么（只改 1 个文件，fix45 版为底子）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java`
（1007 行 → 1043 行，+36 行，0 删除；fix45 的 POST 修复原样保留）：

1. **新方法 `applyPageBranch(url, page)`**（在 `replaceUrlPlaceholders` 前面）：
   找到 `<` 和对应的 `>`，里面按第一个逗号切成 A 和 B；`page <= 1` 时用 A，`page > 1` 时用 B。
   没逗号或没闭合的 `<...>` 不是这写法，保留原样（连尖括号一起），不炸。
   多个 `<...>` 一串里有多个也都处理。
2. **`replaceUrlPlaceholders` 里先选分支再替换占位**：`out = applyPageBranch(out, page);`
   放在 `{{page}}` 替换之前，这样 B 里的 `{{page}}` 才能换成页码。
   搜索和发现都走 `replaceUrlPlaceholders`，所以两边都生效（searchUrl 里也可能有 `<...>` 写法）。

例子：`/latest/<,index_{{page}}.html>`，第 1 页 → `/latest/`；第 2 页 → `/latest/index_2.html`。

## 没动的

规则解析（ReadRule）、fix45 的 POST 修复（Content-Type 推断 / body 按 charset 编码 / GET 关键词按 charset 编码）、
响应解码、登录、目录、内容、其他文件。

## 实测结果（用修好的引擎实测）

| 源 / 分类 | 第 1 页 | 第 2 页 |
|---|---|---|
| 手机看书 / 最新（`/latest/<,index_{{page}}.html>`） | **20 条** | **20 条** |
| 精品小说 / 精品小说（`/book/<,index_{{page}}.html>`） | **20 条** | **20 条** |
| PO18 / 最近更新（`/top_lastupdate/{{page}}.html`，没有 `<...>`） | **30 条** | **30 条** |

搜索回归（“大明”，fix45 没被改坏）：手机看书 20 条、PO18 20 条、精品小说 20 条。

PO18 的发现本来就没问题（没有 `<...>` 写法，第 1 页地址 `/top_lastupdate/1.html` 是对的），修完确认它能出书。

## 已知限制

1. **手机看书 / 精品小说的发现书名显示乱码**：这两个站是 gb2312 的站，但发现页的响应头是 `Content-Type: text/html`，
   没声明 charset，引擎按默认 UTF-8 解 gb2312 字节就乱码了。条数和结构是对的（各 20 条，名字/作者/链接都解析出来了），
   只是名字显示乱码。搜索没这个问题（搜索响应头里声明了 gb2312）。这是响应解码的 charset 回退问题，
   不属于本次 `<A,B>` 分页的范围，没在这轮改——下轮可以修：响应没声明 charset 时，按源声明的 charset（searchUrl 选项里的）
   解码。
2. 只测了搜索和发现，没测详情/目录/正文。
3. `<A,B>` 里如果 A 或 B 本身还含逗号，按第一个逗号切（A 是第一个逗号前，B 是第一个逗号后），和 Legado 的规矩一致。

## 解压

fix47 的 ReadEngine.java 以 fix45 版为底子（包含 fix45 的 POST 修复），按号从小到大解即可；
只解 fix47 的话，fix45 的修复也会一起进来（因为文件里已经包含了），但建议还是按顺序解 fix45 再解 fix47。

```
cd ~/webmonkey
unzip -o ~/Download/reading-fix47.zip
grep -c "applyPageBranch" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java
git add -A && git commit -m "phase12 fix47: 支持 Legado <A,B> 分页语法" && git push
```

校验：`grep -c` 应该输出 **2**。
