# Phase 7 fix3：删掉 archivesBaseName，适配 AGP 9

## 改了什么

只改一个文件：`android-studio-project/WebMonkey/build.gradle`。

删掉 `defaultConfig` 里的这一行（原来第 27 行）：

```groovy
archivesBaseName += "-$versionName"
```

原位置留了一句注释说明原因。

## 为什么

Run #37（commit 9b07de7）失败，报错：

```
Build file '.../android-studio-project/WebMonkey/build.gradle' line: 27
A problem occurred evaluating project ':WebMonkey'.
Could not get unknown property 'archivesBaseName' for DefaultConfig$AgpDecorated_Decorated{...}
```

`archivesBaseName` 这个属性在 AGP 7.x 就已废弃，AGP 9.0 彻底删掉了。
fix1 把 AGP 升到 9.1.1（为了 libmpv 要求的 compileSdk 37），
评估项目时一碰到这行就直接报未知属性，构建在 46 秒就失败了。

它只是给输出的 APK 文件名加版本后缀（比如
`WebMonkey-004.13.02-11API-...apk`），删掉后 APK 用默认文件名
（模块名 + 变体名）。workflow 是用通配符
`android-studio-project/WebMonkey/build/outputs/apk/withAllLanguageTranslationsWithAdBlock/debug/*.apk`
收产物，不依赖文件名，所以对构建和下载没有任何影响。

## 其它不动

AGP 9.1.1、Gradle 9.3.1、compileSdk 37、libmpv 1.4.0、MPV 播放页、
workflow 的单 APK 逻辑、JsServer 等一律不动。

## 推送（Termux）

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix3.zip; git add -A; git commit -m "phase7 fix3: drop archivesBaseName for AGP 9"; git push
```

## 验收清单

1. 构建变绿。
2. APK 约 95–110 MB，下载产物里只有一个 APK（带广告拦截的那个）。
3. 油管推流 1080P 点「MPV 播放」能播起来。
4. 再试一个以前播不了的（FLV 直播或 DASH 源，有哪个试哪个）。
5. 点画面暂停 / 继续；返回键关闭不闪退。
6. 其它源的内置播放和网页播放不受影响。

## 已知风险

- APK 文件名会变回默认（不再带版本号后缀），下载后认准
  Artifacts 里唯一的那个 APK 即可。
- runner 上 android-37 平台 / build-tools 37.0.0 是否预装仍未验证，
  若报 `platform android-37 not found`，下一轮在 workflow 里加
  sdkmanager 安装步骤。
- AGP/Gradle 大版本升级有回归风险，以构建日志为准。
