# APPLY_PHASE7_FIX1 — 升 compileSdk 到 37，修 run #35 构建失败

## 修的是什么

Run #35（commit 4395d5e）唯一失败步骤 Build debug APK，报错原文：

```
Execution failed for task ':WebMonkey:checkWithAllLanguageTranslationsWithAdBlockDebugAarMetadata'
Dependency 'io.github.midasvo:libmpv:1.4.0' requires libraries and applications
that depend on it to compile against version 37 or later of the Android APIs.
:WebMonkey is currently compiled against android-35. Also, the maximum
recommended compile SDK version for Android Gradle plugin 8.7.2 is 35.
```

libmpv 1.4.0 的 aar-metadata 要求 minCompileSdk=37，而项目是 compileSdk 35、AGP 8.7.2（最高也只支持 35）。
降版本这条路已死：midasvo 的 1.1.0 / 1.2.0 / 1.3.0 / 1.4.0 全部是 minCompileSdk=37，
上游 dev.jdtech.mpv 1.0.0 是 36、1.1.0 是 37——只能升 compileSdk。

## 改了什么（3 个文件）

| 文件 | 改动 |
|---|---|
| `android-studio-project/build.gradle`（根） | AGP `8.7.2` → `9.1.1` |
| `android-studio-project/gradle/wrapper/gradle-wrapper.properties` | Gradle `8.9` → `9.3.1`（保持 `-all` 包） |
| `android-studio-project/constants.gradle` | `compileSdkVersion 35` → `37`、`buildToolsVersion '35.0.0'` → `'37.0.0'` |

**没动的东西**：targetSdk 保持 35（只升编译版本，不改运行时行为），minSdk 保持 26，
libmpv 依赖保持 midasvo 1.4.0 不动；MPV 播放页、workflow 的单 APK 逻辑、其它文件一律不动。
Java 文件零改动。

## 为什么是 AGP 9.1.1（调研结论，有官方来源）

官方文档 developer.android.com 的 AGP 兼容表：

- API 37 最低要 AGP **9.1.1**（8.13 最高只到 36.1，9.0 最高只到 36.1）——9.1.1 是支持 37 的**最小**升级。
- AGP 9.1.1 发布说明：Gradle 最低/默认 **9.3.1**，JDK **17**，Build Tools 默认 36.0.0。
- 三件事都对上了：workflow 是 temurin 17（不用改）；Chaquopy 17.2 支持 AGP 7.3–9.5，9.1.1 在范围内；
  Gradle 9.3.1 是 9.1.1 的最低要求，所以 wrapper 升到 9.3.1。
- buildTools 写的是 37.0.0（与 compileSdk 37 对齐；AGP 9.1 自带默认是 36.0.0，这里按 37 显式指定）。

## Push 命令（Termux）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix1.zip; git add -A; git commit -m "phase7 fix1: raise compileSdk to 37 for libmpv"; git push
```

## 验收清单

1. 构建变绿（run #36）。
2. APK 约 95–110 MB（胖 25–40 MB 正常），下载产物里只有一个 APK（无广告那个变体）。
3. 油管推流 1080P 点「MPV 播放」能播起来；日志有 `native mpvplayer open` / `native mpvplayer started`。
4. 再试一个以前播不了的（FLV 直播或 DASH 源，有哪个试哪个）。
5. 其它源的内置播放和网页播放不受影响。

## 已知风险（构建日志为准）

- **ubuntu-latest runner 上 android-37 平台和 build-tools 37.0.0 是否预装，没经过验证。**
  如果构建报 `platform android-37 not found` 或找不到 build-tools 37.0.0，
  下一轮要在 workflow 里加 sdkmanager 安装步骤（`sdkmanager "platforms;android-37" "build-tools;37.0.0"`）。
- AGP 8.7.2 → 9.1.1 是大版本升级（9.0 起 Kotlin 内置、新 DSL），本项目没用 Kotlin 插件、
  构建脚本是标准 Groovy DSL，理论上不受影响，但仍有回归风险——以构建日志为准，
  如果报 AGP 9 的 DSL 兼容错误，再按日志修。
- Gradle 8.9 → 9.3.1 同样是大版本升级，个别已废弃的写法可能报错，同样以构建日志为准。
