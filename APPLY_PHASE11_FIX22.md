# Phase 11 fix22 — py base 补齐经典接口（fetch/缓存/工具）

## 改了什么

只改一个文件：`WebMonkey/src/main/python/base/spider.py`（+63 行 / −2 行）。

用户贴了经典 base（`spider_base_classic_0.py`）全文，核对后发现我们自带的
base 缺 13 个方法，这次全部补上（按经典文件原样）：

- `post()`：改成经典显式签名
  `post(url, params, data, json, cookies, headers, timeout=5, verify, stream, allow_redirects)`，
  并显式设 `rsp.encoding = 'utf-8'`。fix21 的 `**kwargs` 透传版没设 encoding，
  个别中文页会乱码。`json=None` 只遮住本方法内的 json 模块名，方法体没用到它，没影响。
- `fetch()`：经典显式签名，requests.get，同样设 utf-8 编码后返回 Response。
- `getProxyUrl(local=True)`：`str(Proxy.getUrl(local)) + "?do=py"`，用宿主真实的
  Proxy（不是经典文件里的 mock），结果是 `http://127.0.0.1:9978/proxy?do=py`，
  和 jar 的代理端点一致。
- `localProxy(param)`：返回 `{}`（桩，和经典文件一样）。
- `getCache(key)` / `setCache(key, value)` / `delCache(key)`：桩，
  分别返回 None / 'succeed' / 'succeed'（和经典文件一样）。
- `regStr` / `removeHtmlTags` / `cleanText`（emoji 区间正则按经典文件原样）/
  `html`（lxml etree）/ `str2json` / `json2str`。
- `getName()`：返回 `"Spider"`。

新增 import：`import re`、`from lxml import etree`（lxml 已在 build.gradle
pip 列表里，fix3 补漏时装的，不用加包）。

## 为什么改

和 UVod 缺 self.post 是同一个毛病：经典 base 的接口我们自带的 base 没给全。
py 蜘蛛调 `self.fetch` / `self.getCache` / `self.regStr` 等会直接抛
AttributeError，蜘蛛把异常吞掉后返回空数据——分类空、列表空，看着就像
“这个 py 在原版能播、在我们这里不能播”。

## 没动的东西

- 经典文件顶部的 mock Proxy / mock Python.Platform 没抄（我们用宿主真实的）。
- `loadSpider` / `loadModule` 保持 FongMi runtime 版不动。
- `get()` 保持 fix21 的 `**kwargs` 版不动；`proxyUrl` / `danmakuUrl` /
  `log` / `link` / `page` 及所有内容方法（init/homeContent/categoryContent/
  detailContent/searchContent/playerContent/liveContent/proxy/isVideoFormat/
  manualVideoCheck/action/danmaku/destroy/getActivity/getDependence）一字未动。
- 没有 Java 文件、没有 build.gradle 改动。
- fix21（base post/get + parsePlay 字符串 header/jx）、fix20（自动下一集）、
  fix19（小窗 vo 切换）全部在基底里，推这一个包就全有了。

## 怎么用

```
cd Android-WebMonkey
unzip -o webmonkey-phase11-fix22.zip
git add -A
git commit -m "phase11 fix22: py base classic helpers fetch/cache/utils (includes fix21 + fix20 + fix19)"
git push
```

## 验收

1. UVod 仍然正常：7 个分类 → 点分类出视频列表 → 点视频详情 + 播放。
2. 用 `self.fetch` 做 GET 的 py 蜘蛛不再失败，能正常出数据。
3. 用缓存桩（getCache/setCache/delCache）或小工具（regStr/removeHtmlTags/
   cleanText/html/str2json/json2str/getName）的 py 蜘蛛不再因缺方法而崩。
4. 自动下一集还在：播完自动进下一集；最后一集提示“已经是最后一集”就停。
5. 小窗 vo 切换还在：进小窗铺满（黑 1-3 秒正常、音频不停）。
6. 全屏 / 手动切集 / 比例按钮 / 换源 / 后台播放不受影响。

## 备注

9978 代理服务（宿主本地 HTTP 服务，大工程）和扫描 py 的 ext 透传
（需站点 JSON 取证）不在本次包里，另做。
