# Phase 7 fix5：补回丢失的 SpiderWebPlayerActivity.java

## 这次失败了什么

Run #39（commit 26e869c）失败，唯一失败步骤 Build debug APK：

```
Task :app:compileDebugJavaWithJavac FAILED
SpiderPlayerActivity.java:846: error: cannot find symbol
  symbol:   class SpiderWebPlayerActivity
  location: class SpiderPlayerActivity
```

## 丢文件的前因后果

这不是代码写错了，是**文件没进仓库**：

1. **fix10（2026-11-30 08:06）** 新建了 `SpiderWebPlayerActivity.java`（播放器里的「网页播放」退路，全屏 WebView 播同一个 playUrl），zip 里有这个文件，manifest 注册、布局里的 `btn_web` 按钮、SpiderPlayerActivity 里的引用也都配齐了。
2. 但用户推 fix10（commit c915118）时，这个新文件**没进仓库**。那版的 SpiderPlayerActivity.java 里也没有网页播放的引用，所以 run #34 照样绿了，没人发现。
3. 后来 Phase 7 的 zip 是按 fix10 暂存做的差量包：里面带了改过的 SpiderPlayerActivity.java（第 846 行带了网页播放引用），但没带这个没变过的新文件——于是**引用进了仓库，文件本身一直没进去**。
4. run #35–#38 都在 javac 之前就失败了（libmpv 的 compileSdk、jcenter、archivesBaseName、proguard 四个问题），盖住了这个缺失；直到 run #39 前面四关都过了，编译器才第一次走到 javac，报错暴露出来。

Muse 用 GitHub 公开 API 核对过：仓库 HEAD 的 spider 目录里确实没有这个文件，该文件 0 次提交记录；fix10 提交 c915118 时的 SpiderPlayerActivity.java 里 0 处提到它。

## 本轮改了什么（只这一件）

把本地暂存里已有的 `SpiderWebPlayerActivity.java`（153 行，fix10 原版）原样补进 zip，路径是仓库根相对路径：

```
android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderWebPlayerActivity.java
```

**一行业代码都没改。**其它文件一律不动（AGP 9.1.1、Gradle 9.3.1、compileSdk 37、libmpv 1.4.0、MPV 播放页、workflow 的单 APK 逻辑都不动；没碰 media3/ExoPlayer）。

仓库里其余配套的东西都已经在位，不用再补：manifest 第 98 行已注册 `.spider.SpiderWebPlayerActivity`，布局 `activity_spider_player.xml` 里已有 `btn_web` 按钮，SpiderPlayerActivity.java 第 846 行的引用就是 run #39 报错的那行。

## 解压后先确认文件真的在

解压完、commit 之前，先在 Termux 里跑这一行，看到文件路径就说明进来了：

```bash
ls android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/spider/SpiderWebPlayerActivity.java
```

再跑一次确认仓库里确实缺过它（可选）：`git ls-files | grep SpiderWebPlayerActivity`——推 fix5 之前应该什么都没有，推完应该有一行。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix5.zip; git add -A; git commit -m "phase7 fix5: restore missing SpiderWebPlayerActivity"; git push
```

## 验收清单

- [ ] Actions 构建变绿（run #40）
- [ ] APK 约 95–110 MB，Artifacts 里只有一个 APK
- [ ] 覆盖安装（不要先卸载，会丢全部文件访问权限）
- [ ] 油管推流 1080P 用「MPV 播放」能播起来
- [ ] 再试一个 FLV 源、一个 DASH 源
- [ ] 点画面暂停/继续正常，返回键关闭不闪退
- [ ] 顺便点一次播放器里的「网页播放」按钮，确认 WebView 退路能接着播推流

## 如果这次还失败

这次推完如果构建还报找不到别的类，第一时间把报错原文发来，不要自己猜——很可能还有别的差量文件也漏了，Muse 按报错逐个核对仓库。

## 已知风险

- 补文件本身零风险：它是 fix10 验过的版本，Muse 已核过与 fix10 原版逐字节一致，javalang 解析通过，0 androidx、0 lambda。
- runner 上 android-37 平台 / build-tools 37.0.0 是否预装仍未验证，若报 `platform android-37 not found`，下一轮在 workflow 里加 sdkmanager 安装步骤。
