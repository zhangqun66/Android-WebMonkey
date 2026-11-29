# 第 2 期（打包版）：JS + Python + jar 一次性接进来

这一包把之前一个一个缺的东西一次性补齐，不用再一轮一轮修了。
JS（QuickJS）和 Python（Chaquopy）都是按 FongMi/TV 的做法抄的坐标，
但都按 sojar.jar 的实际需要做了取舍，细节见下面。

## 包里有什么（3 个文件）

| 文件 | 改了什么 |
|---|---|
| `android-studio-project/build.gradle`（根） | buildscript 加 `mavenCentral()`；加 Chaquopy 插件 `com.chaquo.python:gradle:17.2.0` |
| `android-studio-project/constants.gradle` | **minSdk 11 → 24**（见下面的注意） |
| `android-studio-project/WebMonkey/build.gradle` | 加 Chaquopy 插件 + `abiFilters` + `multiDexEnabled` + `chaquopy { version "3.10" }`；加 QuickJS 依赖 `wang.harlon.quickjs:wrapper-android:3.2.3` |

**没有新 module，所以 `settings.gradle` 不用动**，也不在包里。

## 两个运行时的来源（都实测验证过，不是猜的）

### JS：`wang.harlon.quickjs:wrapper-android:3.2.3`（Maven Central）

- jar 里的 `JsExternalSpider` import 的是 `com.whl.quickjs.wrapper.*`，
  之前就是缺 `com/whl/quickjs/wrapper/MapCreator` 报错。
- 这个 AAR 里 jni 有 arm64-v8a / armeabi-v7a / x86 / x86_64 四种
  `libquickjs-android-wrapper.so`；它依赖的 `wrapper-java-3.2.3.jar` 里有
  `MapCreator`、`QuickJSContext`、`JSObject`、`JSArray`、`JSFunction`、
  `JSCallFunction`；`.so` 里的 JNI 符号是 `Java_com_whl_quickjs_wrapper_*`，
  和 Java 包名一致；`QuickJSLoader` 有静态 `init()` 方法
  （jar 的加载逻辑就是先调 `com.whl.quickjs.android.QuickJSLoader.init()`）。
- **不要用 FongMi/TV 的 `quickjs/libs/wrapper-java.jar`**：那是 FongMi 的 fork，
  包名改成了 `com.fongmi.quickjs`，`.so` 的 JNI 符号也是 `com_fongmi_*`，
  jar 认不出来。**也不要用 0.21.1**（bizhangjie 那个年代的版本）：
  它的 wrapper-java 里没有 `MapCreator`，而 jar 是按 2025 年后的新版编的
  （`MapCreator` 是 2025-01-21 才加入 HarlonWang 仓库的）。
- 另外 FongMi 的 `quickjs/src/main/java`（RuntimeEntry、QuickJSLoader 那些）
  和 `assets/js` 不用抄：那是 FongMi 自己的 JS 宿主，依赖 FongMi 那套
  catvod（RuntimeModule/Js/Local），第 0 期就否决过的东西。jar 自己的
  `JsExternalSpider` 会加载 `.js`，宿主这边只要提供 wrapper 就够了。

### Python：Chaquopy 17.2.0，Python 3.10，不装 pip 包

- 坐标和 FongMi/TV 的 `gradle/libs.versions.toml` 一致：
  插件 `com.chaquo.python` 17.2.0，运行时 `com.chaquo.python.runtime:chaquopy_java:17.2.0`
  （插件会自动带上，不用单独声明）。
- Chaquopy 官方文档（https://chaquo.com/chaquopy/doc/current/android.html）：
  17.2 支持 AGP 7.3–9.5（本项目 8.7.2 在范围内）、Python 3.10–3.15、
  **minSdk 至少 24**。插件只能用在一个 module 里，这里放在 WebMonkey 这个 app module。
- **不装 pip 包**：jar 里的 Python spider（`PyExternalSpider`、`PY.java`）
  只用 Python 标准库（builtins、json、types）+ jar 自己内嵌的 helper 代码，
  不需要 FongMi 的 `requirements.txt`（lxml、requests、numpy……那是 FongMi
  自己的 spider 用的）。FongMi 的 `chaquo/src/main/python/`（app.py、base/spider.py、
  runtime/*）和 `chaquo/runtime/`（那个要 patchelf 的自定义 Python 打包工程）
  都不用抄，那是 FongMi 自己的 Python 宿主。
  以后某个 `.py` 站点确实需要 requests 之类的包时，在 `chaquopy` 块里加
  `pip { install "requests" }`，但那时编译机上必须装好同版本的 Python 3.10
  （buildPython），GitHub Actions 默认镜像里不一定有，到时再处理。

## 注意（推之前先看）

1. **minSdk 11 → 24**：Chaquopy 17.2 强制要求。代价是放弃 Android 7.0 以下的设备。
   旧版 Chaquopy 也救不了：15.0 要求 minSdk 21 但只支持 AGP 到 8.5（本项目 8.7.2
   不匹配），12.0 要求 minSdk 16 但只支持 Python 3.8 和 AGP 到 7.2。所以 24 是唯一可行的选择。
   你的手机肯定在 24 以上，不影响你自己用。
2. **APK 会变大很多**：Python 解释器 + 标准库要打进去，3.25 MB 的包估计会涨到
   30 MB 左右（两个 ABI）。这是正常的。
3. **jar 不在包里**：sojar.jar 你已经放在 `/sdcard/lz/sojar.jar` 了，包里不重复放。
4. **这次编译时间会比以前长**：Chaquopy 第一次编译要下载 Python 运行时，
   估计多花 1–3 分钟，耐心等它跑完。

## 推上去（Termux 里跑）

```bash
cd ~/webmonkey
unzip -o ~/storage/downloads/webmonkey-phase2-all.zip
git add -A
git status --short
git commit -m "phase2: bundle QuickJS 3.2.3 + Chaquopy 17.2.0 (minSdk 24)"
git push
```

`git status --short` 应该只显示 3 个改动的文件：

```
 M android-studio-project/WebMonkey/build.gradle
 M android-studio-project/build.gradle
 M android-studio-project/constants.gradle
```

如果多出别的文件，先停下来看看，别一起提交。

## 装好之后怎么验

1. 打开 App，等几秒，看 Download 里的 `spider-verify.txt`：
   应该还是 `jar:CntvSpider`，class 50 个——说明 jar 路径没被这次改动搞坏。
2. JS 和 Python 的验证要加站点才行：`spider-config.json` 里现在只有一个
   Java 站点（cntv）。下一步是加一个 `.js` 站点（drpy）和一个 `.py` 站点
   到配置里，再看它们能不能跑起来。到时把配置和结果发回来。

## 还没法验证的东西（老实说）

- 这台机器没有 Android SDK，没法真编译。Gradle 文件是按 FongMi/TV 和
  Chaquopy 官方文档对着写的，但第一次云端编译才算数。
- `wrapper-java 3.2.3` 的 `QuickJSContext` 等类的**方法签名**没法逐个核对
  （没有 javap）：类都在，但如果 jar 调的某个方法在 3.x 里改了签名，
  运行时会报 `NoSuchMethodError`，到时看 `spider-verify.txt` 的 note 行
  或者 `crash.txt` 再定版本。
- Chaquopy 的 Java API 和 Java 1.8 的兼容性没法直接验证（官方文档没写，
  只是 Android library 通常都是 Java 8 字节码）。编译过了就是过了。
- APK 变大之后，4 个 flavor 的 debug 包是不是都正常，只看默认那个就行，
  工作流本来也只编 debug。
