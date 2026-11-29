# Phase 7 fix2：删掉 jcenter()，适配 Gradle 9

## 背景

Run #36（commit 8c1a94a，fix1）只跑了 19 秒就失败了，报错：

```
Build file '.../android-studio-project/build.gradle' line: 5
A problem occurred evaluating root project 'android-studio-project'
Could not find method jcenter() for arguments [] on repository container
of type org.gradle.api.internal.artifacts.dsl.DefaultRepositoryHandler
BUILD FAILED in 7s
```

根因：Gradle 9 彻底删掉了 `jcenter()` 这个方法。Gradle 8.9 里它还能用，所以之前几年一直没事；fix1 把 Gradle 从 8.9 升到 9.3.1（为了 libmpv 要求的 compileSdk 37），一升就炸了。

jcenter 仓库本身 2021 年起就只读、2022 年后基本已死，项目里所有依赖（AGP、Chaquopy、QuickJS、libmpv、okhttp、gson……）实际都从 `google()` 和 `mavenCentral()` 解析，删掉 `jcenter()` 没有影响。

## 改了什么（只 1 个文件）

`android-studio-project/build.gradle`（根构建文件）：删掉两处 `jcenter()` 仓库声明行，只留 `google()` 和 `mavenCentral()`，并各加一句注释说明原因：

- `buildscript { repositories { ... } }` 里的一处（原来第 5 行，就是报错指的那行）
- `allprojects { repositories { ... } }` 里的一处（原来第 27 行）

其它文件一律不动：AGP 9.1.1、Gradle 9.3.1、compileSdk 37、libmpv 1.4.0、MPV 播放页、workflow 的单 APK 逻辑都不动。

## 亲自验证结果

- 全仓库 grep：`jcenter()` 调用 0 处残留（"jcenter" 这个词只出现在新加的解释注释里）。
- diff vs fix1 暂存：只有根 build.gradle 一个文件变了，改动正好是两处删行 + 注释。
- 零 Java 改动，所以没有 javalang 需要跑的文件；0 处 androidx 新增、0 处 lambda 新增。
- zip 已用 `unzip -t` 验过，完整无错误。

## Push 命令（Termux 里跑）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix2.zip; git add -A; git commit -m "phase7 fix2: drop jcenter for Gradle 9"; git push
```

## 验收清单

1. 构建变绿（run #37）；APK 约 95–110 MB，且产物只有一个 APK（withAllLanguageTranslationsWithAdBlock，带广告拦截）
2. 油管推流 1080P 点「MPV 播放」能播起来；日志有 `native mpvplayer open url=...` 和 `native mpvplayer started`
3. 再试一个以前播不了的（FLV 直播或 DASH 源，有哪个试哪个）
4. 点画面暂停/继续；返回键关闭不闪退
5. 其它源的内置播放和网页播放不受影响；MPV 打开失败有 Toast，不闪退

## 已知限制

- 最小验证版 MPV 播放页：只有播放/暂停，没有倍速/选集/后台播放。
- minSdk 26，Android 7.x 的机子装不了；APK 胖 25–40 MB。
- 许可证：libmpv 实质 GPL-3.0，WebMonkey 是 GPL-2.0，自己装着用没事，公开发布有冲突。
- libc++_shared.so 的 pickFirst 是预防性的。
- MPV 播需要 header 的源（央视 HLS），header 怎么传这一轮不做，先验证无 header 的链接。
- 删 jcenter 理论上零影响（它已死多年，依赖都在 Maven Central），但如果某个冷门依赖只在 jcenter 上有，构建会在依赖解析阶段报找不到——以构建日志为准，那时再单独处理那个依赖。
- runner 上 android-37 平台 / build-tools 37.0.0 是否预装仍未验证，若构建报 `platform android-37 not found`，下一轮在 workflow 里加 sdkmanager 安装步骤。
