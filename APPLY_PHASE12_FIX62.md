# fix62：远程 spider jar 载入（TVBox 式下载 + MD5 校验 + 私有目录缓存）

## 根因（用户 2026-12-03 20:35 实测日志，已确认，不用再猜）

线路本身载入成功了：`native config decode format=plain len=33087`，
`native line applied: url:https://9280.kstore.vip/aiwex.json sites=295`——
fix61 的解码没问题，295 个源都读进来了。

报错在打开源的时候：

```
SiteApi getSpider AiNewGuanYing: loading jar http://oss4liview.moji.com/thd_file/2026/12/03/223fc0ebcc6b8cd467e07d69b35aaf6c.jpg;md5;e6f918b56ed581000d9c5e2c12fc4771
SiteApi homeContent AiNewGuanYing fail: java.lang.IllegalArgumentException: jar not found: http://oss4liview.moji.com/...
```

MyPan、AiQwMkv 两个源也是同一个错。另外启动时还有一行
`verify jar not found: /storage/emulated/0/lz/sojar.jar`——手机本地
也没有 sojar.jar。

根因：远程配置（aiwex.json）里的 `spider` 字段不是本地 jar 路径，而是一个
**远程 jar 地址，伪装成 .jpg 图片链接，后面跟 `;md5;` + MD5 校验值**
（TVBox 常见写法：`url;md5;hash`）。WebMonkey 原来的
`JarLoader.load()`（catvod 库里的类）只认本地文件，拿到远程地址就报
`jar not found`。TVBox 的做法是把远程 jar 下载到本地缓存、校验 MD5、
再用 DexClassLoader 加载。

## TVBox 的远程 jar 做法（已查开源核对）

来源：TVBoxOS `app/src/main/java/com/github/catvod/crawler/JarLoader.java`
（`loadLiveJar` / `loadJarInternal` / `getSpider` 三段）：

1. 按 `;md5;` 拆成下载地址 + 期望 MD5（没有就是空）：
   `String[] urls = jarUrl.split(";md5;")`，`jarKey = MD5.string2MD5(jarUrl)`，
   `jarMd5 = urls.length > 1 ? urls[1].trim() : ""`。
2. 缓存文件 = 私有目录 `getFilesDir()/csp/<jarKey>.jar`（jarKey 是地址的 MD5）。
3. 有 MD5 且缓存文件 MD5 对得上就直接加载；没 MD5 时缓存一周内有效
   （`FileUtils.isWeekAgo`），过期重下；否则 OkGo 下载到缓存文件再加载。
4. `getSpider` 里 jar 为空时用 key `"main"`（主 jar），否则走上面这套。

## 改了什么

**新 `spider/SpiderJarCache.java`（223 行）——远程 jar 缓存，纯 Java：**

- `resolve(filesDir, spiderField)`：唯一入口。
  - 先按 `;md5;` 拆地址 + 期望 MD5；不是 http(s) 就原样返回（本地路径不动）。
  - 远程地址：缓存文件 = `getFilesDir()/spider-jars/<MD5(地址 + ";" + 期望MD5)>.jar`。
    - **目录是私有目录**（getFilesDir() 下的 spider-jars/，和 TVBox 的
      files/csp/ 一个意思——jar 要持久保存、供 DexClassLoader 加载，
      不能放进随时可能被系统清掉的 getCacheDir()）。
    - **文件名不用原文件名**（原文件名是 .jpg，存成 .jar 会乱）；MD5 变了
      就换个文件重下，旧文件自然失效。
  - 缓存命中：有 MD5 就验文件 MD5（对得上直接用）；没 MD5 就看 7 天内
    有没有下过（TVBox 的 isWeekAgo 规矩）。
  - 没命中就下载：HttpURLConnection GET（连接 15 秒、读取 60 秒、
    UA `Mozilla/5.0`），流式写临时文件，不进内存；单个 jar 上限 32MB。
  - MD5 对不上就删了重下一次，再对不上抛错；下载本身失败（网络/HTTP/
    超限）不重试，直接抛错。
  - 失败抛 `IllegalArgumentException("jar not found: <原字段>")`——和原来
    `JarLoader.load()` 报的错一个格式，调用方本来就会把它记成
    homeContent 失败，不闪退、不吞成空源。
  - 伪装地址不按后缀或 Content-Type 判断是不是 jar——只管把字节下下来，
    MD5 校验 + DexClassLoader 加载结果说了算（.jpg 照下）。
  - 并发：整个“查缓存→下载→校验→落盘”包在 `synchronized` 里，两个
    SiteApi 同时解同一个 jar 也只会下一个。
  - 日志只记类型和长度（key 前 8 位、字节数），不记完整 URL 和内容：
    `native jar cache hit key=...` / `native jar download ok key=... len=...` /
    `native jar download fail key=... err=...`。

**`spider/SiteApi.java`（只改 getSpider 里 2 行）：**

- `jarLoader.load(config.getSpiderJar())` 之前先
  `SpiderJarCache.resolve(appContext.getFilesDir(), config.getSpiderJar())`，
  拿本地路径再交给 `jarLoader.load()`。本地路径原样返回，这条线
  的行为和原来一模一样。`SpiderRuntime.verify`（启动时只检查内置配置的
  本地 jar）和 `SpiderLine.applyLine`（无 spider 时沿用内置）都没动。

## lines.json 定义

不用改。`url` 条目怎么写和 fix61 一样，只是一个 url 字符串——远程 jar
地址写在**线路配置**（aiwex.json）的 `spider` 字段里，不是 lines.json
里；lines.json 的 `url` 字段还是只写配置地址。

## 怎么验证（日志）

切到王二小线路，点一个源，看 `Download/spider-debug.txt`：

- `native jar download ok key=... len=...`——远程 jar 下好了（len 是字节数）。
- `native jar cache hit key=... md5 ok len=...`——第二次打开同一个源，
  直接用缓存，不再下载。
- `native jar download fail key=... err=...`——下载或 MD5 出问题，
  后面跟的 homeContent 失败就是原来的 `jar not found` 报错。

试法：切到王二小线路点 AiNewGuanYing——原来报 `jar not found`，
现在应该能打开、分类出来；再点一次应该走缓存（日志里是 cache hit，
不再 download）；手机开飞行模式再点一个没下过的源，应该报
`jar not found`、不闪退（下过的源还能打开）。

## 验证（已做）

- **真 javac 对照**：基线（原版 `SiteApi.java`）vs fix62 版
  （`SiteApi.java` + 新 `SpiderJarCache.java`），同一命令编（JDK 17、
  `--release 8`、API 35 android.jar + 9 个依赖 jar + stubs）。
  两边都是 29 个错误（27 个 cannot find symbol + 2 个
  `package com.github.catvod.crawler does not exist`，全是缺 catvod
  依赖的旧错），归一化后错误集合**完全相同**，**0 个新错误**；
  没有任何一条报错提到 `SpiderJarCache` / `resolveLocked` /
  `fileMd5` / `md5Hex` 这些新标识符。
  新文件 `SpiderJarCache.java` 单独编 **EXIT=0，0 个错误**。
- **JVM 实测 19/19**（真的 `SpiderJarCache.resolve()`，本地 HTTP
  服务器，远程 jar 用一个真 jar 文件的字节冒充，Content-Type 故意写
  `image/jpeg`、URL 以 `.jpg` 结尾）：
  - 远程地址 + 正确 MD5 → 下载 → 校验过 → 返回 `spider-jars/` 下的缓存路径，
    字节和源文件完全一致，只请求 1 次；
  - 再解一次 → 缓存命中，0 次新请求，路径相同；
  - MD5 写错 → 抛 `jar not found`、不崩，重下一次（共 2 次请求），
    错 MD5 的缓存文件没留下；
  - 本地路径 → 原样返回，0 次请求；
  - 同一地址换 MD5 → 换个文件重下，新内容对得上，旧缓存还在；
  - 没给 MD5 → 下载一次，第二次 7 天内缓存命中；
  - 404 → 抛 `jar not found`，不重试（只 1 次请求），不崩；
  - 空字段 → 原样返回。
  （测试环境问题：VM 出口代理拦 127.0.0.1，加
  `-Dhttp.nonProxyHosts=127.0.0.1` 后全过；真机上没有这个代理。）

## 已知限制

- 旧版本 jar 的缓存文件（MD5 换了之后的老文件）会留在
  `getFilesDir()/spider-jars/` 里，不自动删——一个 jar 几 MB，
  换线路才攒一个；想清掉就删整个 spider-jars 目录，下次打开重下。
- 没 MD5 的远程 jar 只认 7 天缓存；7 天后重下（TVBox 同款规矩）。
- 响应体上限 32MB；超过就报错不加载（spider jar 正常只有几 MB）。
- 远程 jar 第一次下载要在后台线程做——`SiteApi.getSpider` 本来就只在
  后台调；如果哪天有调用方在主线程调 getSpider，下载会抛
  NetworkOnMainThreadException（和原来调 homeContent 一个规矩）。
- 未在真机验证：第一次切王二小线路、点 AiNewGuanYing 那一下要看日志里
  `native jar download ok` 那一行。

## 安装（Termux，一次性）

```sh
cd ~/webmonkey
unzip -o ~/Download/reading-fix62.zip
grep -c "SpiderJarCache" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SiteApi.java
grep -c "CACHE_DIR_NAME" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderJarCache.java
grep -c "fileMd5" android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderJarCache.java
git add -A
git commit -m "phase12 fix62: remote spider jar download, md5 verify, private cache"
git push
```

grep 应该输出 1、2、3。

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60 → fix61 → **fix62**。
fix62 不依赖 fix60/fix61 的文件（改的是 `SiteApi` + 新 `SpiderJarCache`），
fix60/fix61 还没装也可以单独装 fix62；但如果都要装，按上面的顺序来。
