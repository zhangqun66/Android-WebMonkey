# Phase 7：mpv 最小播放页 + 构建只出无广告一个 APK

## 改了什么（7 个文件）

### A. mpv 播放页（最小验证版）
- `android-studio-project/WebMonkey/build.gradle`：加依赖
  `implementation 'io.github.midasvo:libmpv:1.4.0'`（Maven Central 预编译
  AAR，mpv 0.42.0 + FFmpeg 9.1，不用加仓库）；另加 `packaging { jniLibs {
  pickFirsts += ... } }`，对 arm64-v8a / armeabi-v7a 两档的
  `libc++_shared.so` 声明 pickFirst（libmpv 和 Chaquopy 运行时都带同名
  库，打包可能报重复文件，这是预防性处理，构建时若仍报错以 Actions
  日志为准）。
- `android-studio-project/constants.gradle`：minSdk 24 → 26（libmpv AAR
  要求；代价是 Android 7.x 的机子装不了）。
- 新建 `SpiderMpvPlayerActivity.java`（`com.github.warren_bank.webmonkey.spider`
  包）：全屏 SurfaceView，代码里建布局；URL 从 Intent extra `playUrl` 取。
  顺序是 MPVLib.create → setOptionString（vo=gpu、gpu-context=android、
  hwdec=mediacodec、ao=audiotrack）→ init → attachSurface（surface 就绪
  时）→ command("loadfile", url)。播起来打 `native mpvplayer started`；
  点画面切换播放/暂停；返回键销毁 MPV 实例、关闭本页；onPause 暂停、
  onResume 恢复；所有 MPV 调用都包 try/catch，失败打
  `native mpvplayer fail ...` 并 Toast“MPV 启动失败”，不闪退。
  Java 8，不用 lambda，不用 AndroidX。
- `SpiderPlayerActivity.java` + `res/layout/activity_spider_player.xml`：
  控制栏「网页播放」旁边加「MPV 播放」按钮（同款式、同主题着色），点它
  用当前 playUrl 开 MPV 页。
- `AndroidManifest.xml`：注册 `.spider.SpiderMpvPlayerActivity`
  （和 SpiderPlayerActivity 同样的 configChanges 写法，不带 PiP）。
- MediaPlayer、网页播放、JsServer、其它文件一律没动。

### B. 构建只出无广告一个 APK（用户要求：以后编译只要无广告那个）
- `.github/workflows/build.yml`（只改这一个文件）：构建命令从
  `./gradlew assembleDebug` 改成
  `./gradlew assembleWithAllLanguageTranslationsWithAdBlockDebug`；
  产物路径从 `apk/**/debug/*.apk` 改成
  `apk/withAllLanguageTranslationsWithAdBlock/debug/*.apk`。
  选 withAdBlock 是带广告拦截的那个（noAdBlock 是不带拦截、网页里有
  广告的那个，别弄反）；选全语言是因为用户用中文，english 变体会丢掉
  中文界面字符串。其它步骤（checkout、setup-java、setup-python 3.10、
  chmod）一律没动。以后下载产物里就只有一个 APK，不用挑了。

## 为什么
内置 MediaPlayer 播不了 DASH、FLV、VP9/AV1 2160P，Go 中继的慢速 MP4
也会卡住；media3/ExoPlayer 那条线不做。mpv（libmpv）全能播，预编译
AAR 现成，API 是 Kotlin `dev.jdtech.mpv.MPVLib`（@JvmStatic create，
Java 直调），不依赖 AndroidX，不用加 Kotlin 插件、不用改 workflow。

## Push 命令

```bash
cd ~/webmonkey; unzip -o ~/webmonkey-phase7-mpv.zip; git add -A; git commit -m "phase7 mpv: minimal libmpv player"; git push
```

## 验收清单
1. 构建变绿后 APK 大小（预期约 95–110 MB，原来 68.6 MB，胖了 25–40 MB
   是正常的）；下载产物里只有一个 APK（withAllLanguageTranslations-
   WithAdBlock，带广告拦截），不用挑。
2. 进油管推流 1080P，点「MPV 播放」，能播起来；启动日志有
   `native mpvplayer open url=...` 和 `native mpvplayer started`。
3. 再试一个以前播不了的：FLV 直播（比如 TxtLiveList 的虎牙 FLV）或
   DASH 源，有哪个试哪个，看 mpv 能不能播。
4. 点画面能暂停/继续；返回键关闭不闪退。
5. 其它源的内置播放和网页播放不受影响；点「MPV 播放」失败时有 Toast
   “MPV 启动失败”，不闪退。

## 已知限制
- 最小验证版：只有播放/暂停，没有倍速、选集、后台播放。
- minSdk 26，Android 7.x 装不了。
- APK 胖 25–40 MB。
- 许可证：libmpv 实质 GPL-3.0，WebMonkey 是 GPL-2.0，自己装着用没事，
  公开发布有冲突。
- libc++_shared.so 的 pickFirst 是预防性的。
- MPV 播需要 header 的源（央视 HLS）时 header 怎么传这一轮不做——先
  验证无 header 的链接。
- MPVLib 的方法签名是动手前从 midasvo/libmpv-android 的 MPVLib.kt
  原文件核对过的（create/setOptionString/init/attachSurface/command/
  destroy、EventObserver 接口）；AAR 里的类以 1.4.0 实际内容为准，
  如果构建报找不到类/方法，以 Actions 日志为准。
