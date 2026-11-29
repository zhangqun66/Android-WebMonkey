# Phase 7 fix4：proguard-android-optimize，适配 AGP 9

## 改了什么（只这一件）

`android-studio-project/WebMonkey/build.gradle` 第 82 行（release buildType 的 proguardFiles）：

```groovy
// 改前
getDefaultProguardFile('proguard-android.txt')
// 改后
getDefaultProguardFile('proguard-android-optimize.txt')
```

原位置留了注释说明原因。

## 为什么

run #38（commit e6909a2，fix3）失败，唯一失败步骤 Build debug APK，报错原文：

```
Build file '.../android-studio-project/WebMonkey/build.gradle' line: 82
A problem occurred evaluating project ':WebMonkey'.
`getDefaultProguardFile('proguard-android.txt')` is no longer supported since it includes
`-dontoptimize`, which prevents R8 from performing many optimizations. Instead use
`getDefaultProguardFile('proguard-android-optimize.txt)`, ...
```

根因：AGP 9 删掉了 `proguard-android.txt` 这个默认混淆文件（它内置 `-dontoptimize`，会阻止 R8 优化）。整份 build.gradle 在评估项目时就会炸，所以虽然这行写在 release 块里、我们只编 debug，也一样失败。按报错提示的字面要求改成 `-optimize` 版即可。

其它文件一律不动：AGP 9.1.1、Gradle 9.3.1、compileSdk 37、libmpv 1.4.0、MPV 播放页、workflow 的单 APK 逻辑都不动；没碰 media3/ExoPlayer。

## push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-fix4.zip; git add -A; git commit -m "phase7 fix4: proguard-android-optimize for AGP 9"; git push
```

## 验收清单

- [ ] 构建变绿（run #39）
- [ ] APK 约 95–110 MB，且 Artifacts 里只有一个 APK
- [ ] 推流 1080P 用 MPV 播起来
- [ ] 再试 FLV / DASH 源
- [ ] 点画面暂停/继续
- [ ] 返回键关闭不闪退
- [ ] 其它源的内置播放和网页播放不受影响

## 已知风险

- 我们只编 debug（minifyEnabled false），这行只在 release 块里，所以对本次 debug 构建零行为影响；只是让项目评估能通过。
- APK 文件名是默认名（不再带版本号后缀，fix3 已改），下载后认准 Artifacts 里唯一的那个 APK 即可。
- runner 上 android-37 平台 / build-tools 37.0.0 是否预装仍未验证，若报 `platform android-37 not found`，下一轮在 workflow 里加 sdkmanager 安装步骤。
