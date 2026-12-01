# Phase 11 fix21：py base 加 post/get + parsePlay 认字符串 header、保留 jx
## （合包：自带 fix20 自动下一集 + fix19 小窗 vo 切换，推这一个包就行）

## 改了什么（相对 fix20，只改 2 个文件）

1. `WebMonkey/src/main/python/base/spider.py`（+14 行）
   - 给 `Spider` 类加了 requests 版 `get(url, **kwargs)` / `post(url, **kwargs)`，
     直接返回 requests 的 Response（有 `.status_code/.text/.content/.json()/.headers`）。
   - 原因（已核对过代码，不是猜的）：UVod 这类 py 蜘蛛全部走 `self.post(...)` 取数，
     没有它 `_post_api` 每次抛 AttributeError 被吞掉，分类永远空列表，homeContent
     却还返回 7 个写死分类——正是“分类能看见、列表是空的”。我们自带的 base 和原版
     FongMi 当前的 base diff 过一模一样，两个都没有 post/get；jar 加载器也只注入
     getProxyUrl/proxyUrl，从不注入 post/get。requests 本来就在 pip 列表里，不用加包。
   - 其余方法一个字没动。

2. `WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderHelper.java`
   （+24 行，parsePlay + PlayInfo）
   - header 可以是对象也可以是字符串：字符串时先当 JSON 解析，解析失败就忽略、不崩。
     之前 `optJSONObject` 直接返回 null，UA/Referer 被悄悄丢掉，播的时候 CDN 会 403。
     （jar 自己的 Youtube.java 就是把 `headerJson.toString()` 字符串放进结果。）
   - `jx` 字段现在读出来保存在 `PlayInfo.jx` 里，有值时打日志 `native playinfo jx=...`，
     不再悄悄丢掉。parse=1 的嗅探路径没动，也没新建 jx 解析服务。

3. 没动的东西：fix20 的 EOF 自动下一集、fix19 的 vo 切换、扫描一次、比例按钮、
   stripHtml、tls-verify=no、onDestroy 日志——全部原样。9978 代理服务、PY 聚合器、
   ext 透传、homeVideoContent 回退都不在这次包里，是另外的工作。

## 应用方法

```
cd Android-WebMonkey
unzip -o webmonkey-phase11-fix21.zip
git add -A
git commit -m "phase11 fix21: py base post/get + parsePlay string header/jx (includes fix20 auto-next + fix19 vo switch)"
git push
```

覆盖安装，不要卸载重装（会丢全部文件访问权限）。

## 验收清单

1. UVod：打开 UVod 源 → 7 个分类出现；点一个分类 → 出视频列表（不再是 len=0）；
   点一个视频 → 详情和播放都正常。
2. 字符串 header 的播放源：播的时候看日志，headers 不再是空（之前是 `[]`），UA/Referer
   在；带 jx 的源会打一行 `native playinfo jx=...`。
3. 自动下一集还在：播完一集自动进下一集；最后一集提示“已经是最后一集”就停。
4. 小窗 vo 切换还在：进小窗视频铺满（黑 1-3 秒正常、音频不停）。
5. 全屏 / 手动切集 / 比例按钮 / 换源 / 后台播放都不受影响。

## 验证（已做）

- javalang 解析 SpiderHelper.java：0 failures。
- python3 -m py_compile base/spider.py：通过。
- 全仓 0 androidx import、0 lambda（SpiderSniffer.java 里的 androidx 只是注释
  “无 androidx”四个字；两处 `->` 是日志字符串里的箭头，不是 lambda），
  0 宿主 `package com.github.catvod.spider`。
- attach/detach 调用数 fix20/fix21 都是 8 处，无新增。
- diff vs fix20：只有上面 2 个文件不同。
