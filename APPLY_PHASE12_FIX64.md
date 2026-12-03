# APPLY_PHASE12_FIX64.md — fix64：把 fix62 的远程 jar 下载合回 fix63 的 SiteApi

## 问题（2026-12-03 21:34 真机日志）

用户 21:34 的日志：打开 AiQwMkv / MyPan / AiNewGuanYing 全部报

```
SiteApi homeContent AiQwMkv fail: java.lang.IllegalArgumentException: jar not found: http://oss4liview.moji.com/thd_file/2026/12/03/223fc0ebcc6b8cd467e07d69b35aaf6c.jpg;md5;e6f918b56ed581000d9c5e2c12fc4771
```

且日志里**完全没有** `native jar download` / `native jar cache hit` 行——
fix62 的下载代码根本没跑。这次 App 也没有反复重启（jar 没加载成功，
Guard 崩溃连发生的机会都没有），只是干净地报 jar not found、首页空。

## 根因（我的错）

fix63 的 `SiteApi.java` 是按**原版基线**（webmonkey-ri）改的，
只加了 `initGuardJar()`，**漏了 fix62 的 `SpiderJarCache.resolve()` 那行**：

- fix62 的版本（getSpider）：
  ```java
  String jarPath = SpiderJarCache.resolve(appContext.getFilesDir(), config.getSpiderJar());
  SpiderLog.log("SiteApi getSpider " + site.getKey() + ": loading jar " + jarPath);
  jarLoader.load(jarPath);
  ```
- fix63 的版本（getSpider）：
  ```java
  SpiderLog.log("SiteApi getSpider " + site.getKey() + ": loading jar " + config.getSpiderJar());
  jarLoader.load(config.getSpiderJar());   // 直接拿原始远程 URL 去 load，JarLoader 只认本地文件
  if (!jarLoader.initGuardJar()) { ... }
  ```

用户按顺序解压 fix62 → fix63 后，fix63 的 SiteApi.java
把 fix62 的整段下载逻辑盖掉了。这是 fix37/fix38 那次覆盖事故的重演：
**每个包里的共享文件都是完整版，用旧基线做的包会把新基线的改动抹掉。**

## 本轮改动（只改 1 个文件）

`android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SiteApi.java`
（以 fix63 版为底，把 fix62 的 resolve 合进来，顺序：先下载/解析本地路径 → load → initGuardJar）：

```java
String jarPath = SpiderJarCache.resolve(appContext.getFilesDir(), config.getSpiderJar());
SpiderLog.log("SiteApi getSpider " + site.getKey() + ": loading jar " + jarPath);
jarLoader.load(jarPath);
// fix63 的 initGuardJar() 不动，仍在 load() 之后
if (!jarLoader.initGuardJar()) {
    throw new IllegalStateException("guard jar init failed: " + config.getSpiderJar());
}
```

`SpiderJarCache.java`（fix62 的新文件）不在 fix63 包里，
解压 fix63 时它没被动过、还在原位，本轮不用再给。
fix63 的其余 8 个文件（Wm*.java、SpiderJsServer、JarLoader、App）不受影响。

## 验证

- 真 javac：fix64 与 fix63 基线同命令编译，错误行数都是 146 行，
  逐行 diff 只有文件路径和行号 +8 的偏移（本轮加了 8 行），
  错误种类完全一致，全是单机缺 catvod/gson/R 类的既有报错；
  没有任何关于 `SpiderJarCache` / `jarPath` 的新错误。**0 个新错误。**

## 解压顺序

fix51 → fix52 → fix53 → fix55 → fix56 → fix57 → fix58 → fix59 → fix60
→ fix61 → **fix62 → fix63 → fix64**（fix64 最后解，只覆盖 SiteApi.java 一个文件）

## 真机验收

切王二小线路，打开 AiQwMkv，应看到日志恢复 fix62 时的样子：

```
native jar download ok key=de85a4e7 ...   （首次）或 native jar cache hit key=de85a4e7 md5 ok ...
native home homeContent done ...          （不再是 jar not found）
```

随后才是 fix63 的验收：不再反复重启、homeContent 走完；
18080/18088、8083 的验收同 fix63。

## 教训（记下来）

以后每轮做包，凡是改到前面 fix 动过的共享文件，
必须以**最新一轮的包内版本**为底再改，不能拿原版基线重改一遍。
发包前 grep 一下前一轮的关键标记还在不在（本轮就是 `SpiderJarCache`）。
