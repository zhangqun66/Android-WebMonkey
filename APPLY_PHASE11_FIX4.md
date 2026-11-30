# Phase 11 fix4：采集源（cj/CMS）播放逻辑按原版一模一样搬过来

## 原因

用户 2026-11-30 15:33 原话：“采集源的播放，你要一模一样用里面的逻辑，
因为里面有排除标志，等等”。“里面”= ExperimentUiSpider（sojar 源码）
里的内部类 CmsExternalSpider。

Phase 11 我方自己写的 SpiderCms 是最小版 CMS：没有 paichu 排除、没有
无图补图、详情不走 ac=detail、详情不滤非 m3u8 线路、分类的 extend 拼法
不对（拼成 &f=<json>）、playerContent 手写 JSON。这一轮全部按原版重写。

## 改了什么

只改 2 个文件：

- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderCms.java`（181 → 387 行，全文重写）
- `android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SiteApi.java`（361 → 364 行，只改 CMS 分支 1 行 + 3 行注释）

SpiderSources.java 不用改：scanCjSources 从 fix1 起就已经把 paichu
原样写进 Site 的 ext JSON（{"detail","bz","paichu"}），这次只是
SpiderCms 终于开始读它了。

## 和原版逐项对照表

原版唯一依据：`~/workspace/user/files/ExperimentUiSpider_0_yea1.java`
（CmsExternalSpider 3604-3760 行；httpGet 1520 行；DEFAULT_UA 131 行；
loadCjSites 约 3560-3600 行；getOrCreateCjSpider 2187-2216 行）。

| # | 逻辑 | 原版 | 本轮 | 是否一致 |
|---|---|---|---|---|
| 1 | initConfig | 从站点对象读 api / paichu / ext（trim） | 构造里拼出同样的站点对象再调 initConfig | ✅ 一样 |
| 2 | homeContent | 直接 GET mApiUrl；paichu 按逗号切、trim 建集合，class 里 type_id 在集合里的整项去掉，list 里 type_id 在集合里的也去掉（type_id 为空的保留）；list 过 populatePicsByIds；失败返回 {"class":[],"list":[]} | 逐行一样 | ✅ 一样 |
| 3 | populatePicsByIds | list 里只要有一项没 vod_pic，就调一次 ac=detail&ids=&lt;全部 id 逗号拼&gt;，拿回来的 detail 对象按 vod_id 替换原项（有图的也被替换）；失败原样返回 | 逐行一样 | ✅ 一样 |
| 4 | categoryContent | ac=videolist&t=&lt;URLEncoder 编码 tid&gt;&pg=&lt;pg&gt;，extend 逐项 &key=value（key 和 value 都 URLEncoder 编码，空跳过）；list 过 populatePicsByIds；失败返回 {"page":1,"pagecount":1,"limit":20,"total":0,"list":[]} | 逐行一样（旧版拼 &f=&lt;json&gt; 是错的，已改掉） | ✅ 一样 |
| 5 | searchContent | ac=videolist&wd=&lt;URLEncoder 编码 key&gt;；list 过 populatePicsByIds；失败返回 {"list":[]} | 逐行一样 | ✅ 一样 |
| 6 | detailContent | ac=detail&ids=&lt;第一个 id&gt;（id 不编码，原样拼），结果过 filterNonM3u8Lines；ids 为空返回 ""；失败返回 "" | 逐行一样（旧版走 ac=videolist&ids= 且走 detailUrl，是错的，已改掉） | ✅ 一样 |
| 7 | filterNonM3u8Lines | 每条播放线路（from/url 按 $$$ 切），只要有一条的 from 或 url 含 m3u8（忽略大小写），就只留含 m3u8 的线路，其余全删；一条都没有原样不动 | 逐行一样 | ✅ 一样 |
| 8 | playerContent | Result.get().url(id).string()，地址原样直出；失败返回 "{}" | 同一个类、同一个调用：移植模块里的 com.github.catvod.bean.Result（Phase 0b 就移植了），出来是 {"url":id,"parse":0,"jx":0} | ✅ 一样 |
| 9 | makeUrl | params 为空返回原 api；api 已有 ? 就 & 拼，没有就 ? 拼；api 为空抛 IllegalStateException("采集源未配置 api: " + key) | 逐行一样；key 由 SiteApi 新传（见下） | ✅ 一样 |
| 10 | paichu 流向 | loadCjSites 把 cj.json 的 name/api/detail/bz/paichu 原样带进站点对象；getOrCreateCjSpider 找到站点对象后调 initConfig | scanCjSources 早已把 paichu 写进 Site ext JSON；SpiderCms 构造里拼站点对象调 initConfig；SiteApi CMS 分支改成 new SpiderCms(site.getKey(), site.getApi(), site.getExt()) | ✅ 一样 |
| 11 | httpGet | 超时 8000/10000；UA 是 Chrome 128（DEFAULT_UA）；Accept: application/json, text/javascript, */*; q=0.01；Accept-Encoding: identity；Connection: close；成功码段 200-399；body 上限 32MB；去 BOM；失败抛 HTTP code 异常 | 超时/UA/请求头/码段/上限/去 BOM/抛异常全部一样；唯一不同：原版走 MihomoProxyManager.getJavaProxy 拿代理，WebMonkey 里没有 Mihomo，这里直连 | ⚠️ 除代理外一样 |
| — | detail/bz 字段 | initConfig 不读，loadCjSites 只原样带过 | 同样不读（ext 里有也不用） | ✅ 一样 |
| — | mExt 字段 | initConfig 里读进 mExt，但全类没有任何地方再用它 | 同样只存不用 | ✅ 一样 |
| — | searchContent 3 参数版 | 原版没覆写（基类返回 ""） | 我方 SiteApi 调的就是 3 参数版，所以按 2 参数版逻辑补上，pg 非空时多拼 &pg=&lt;pg&gt;；失败同样返回 {"list":[]} | ⚠️ 原版没有，我方必须有，否则搜索走不通 |

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase11-fix4.zip; git add -A; git commit -m "phase11 fix4: cj playback same as original"; git push
```

## 验收

- Actions 变绿，产物 apk 出现。
- cj 源首页：拿一个带 paichu 的 cj.json 验——paichu 里写的分类（type_id）
  在首页分类条和推荐列表里都不出现；不带 paichu 的源照旧。
- 无图海报：分类/搜索里没 vod_pic 的项，自动多调一次 ac=detail&ids
  把图补上（日志里有 native cms 字样，没有报错就行）。
- 详情：有 m3u8 线路时，非 m3u8 线路被滤掉，只剩 m3u8 线路；全是非
  m3u8 线路时原样不动。
- 播放：点 cj 源的剧集，playerContent 直出地址（parse=0），不解析、
  不嗅探，和原版一样进 MPV。
- 其余照旧：host/py/js 源、线路两级、选源不闪退、详情页、MPV、小窗、后台。

## 已知限制

- 本地只验了 javalang 语法（SpiderCms.java、SiteApi.java 都通过）+
  禁用项（0 androidx、0 lambda、0 宿主 `package com.github.catvod.spider`，
  唯一一个 `->` 命中是 SiteApi 原有的日志字符串里的箭头）；真正编译以
  Actions 为准。
- Result 类在移植模块里（Phase 0b 就移植了，和 Spider 基类同一个模块），
  编译没问题；如果 Actions 报找不到 Result，说明用户仓库里缺这个文件，
  再补。
- httpGet 不走 Mihomo 代理（WebMonkey 里没有 Mihomo 代理管理器）。如果
  某个 cj 站必须走代理才能通，那是另外一件事，不在本轮。
