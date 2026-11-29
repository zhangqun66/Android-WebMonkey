# 可选补丁：sojar.jar 里 PyExternalSpider.ensureRuntime 的 Chaquopy 兼容写法

## 状态：可选，不用它 fix4 也能跑

**这份文件只是个补丁说明，不用放进 WebMonkey 工程，也不用打包进 APK。**

fix4 的做法（App 启动时先把 Python 预启动）已经让现有的 sojar.jar 不用改就能跑 PY 源：
jar 的 `ensureRuntime` 开头就是 `Python.isStarted()` 检查，Python 已启动就直接跳过
下面那段坏掉的反射，根本走不到 `Class.forName("com.chaquo.python.PythonPlatform")`。

只有一种情况才需要这个补丁：**你以后重新编译 sojar.jar**，想让 jar 本身在新老 Chaquopy
版本上都启动得了 Python，不再依赖宿主预启动。那时再把它贴进 TVBox 工程里的
`com.github.catvod.spider.PyExternalSpider`。

## 根因（2026-11-29 21:54 日志铁证）

PY 演示源返回的 error 栏目原文：

```
PY加载失败: 初始化失败: ClassNotFoundException: com.chaquo.python.PythonPlatform
```

jar 里 `ensureRuntime` 的启动分支写死了旧 Chaquopy 的类名，而 Chaquopy 17.2.0
（WebMonkey 第 2 期用的版本，和 FongMi/TV 用的版本一致）里这个类已经不存在了，
改成了嵌套类 `com.chaquo.python.Python$Platform`，`Python.start(Platform)` 要的就是它，
`AndroidPlatform` 继承的也是 `Python.Platform`。

## 改哪里

文件：TVBox 工程里的 `com.github.catvod.spider.PyExternalSpider.java`，
方法 `ensureRuntime(Context)` 里面 `if (!started) { ... }` 这一段。
只换最后两行，别的都不动，不用加 import（`java.lang.reflect.Method` 本来就引了）。

### 改前（旧写法，只认老 Chaquopy）

```java
Class<?> pythonClass = Class.forName("com.chaquo.python.Python");
Method isStarted = pythonClass.getMethod("isStarted");
boolean started = (Boolean) isStarted.invoke(null);
if (!started) {
    if (context == null) throw new IllegalStateException("Python 未启动且 context 为空");
    Class<?> platformClass = Class.forName("com.chaquo.python.android.AndroidPlatform");
    Constructor<?> constructor = platformClass.getConstructor(Context.class);
    Object platform = constructor.newInstance(context);
    Class<?> pythonPlatformClass = Class.forName("com.chaquo.python.PythonPlatform");
    pythonClass.getMethod("start", pythonPlatformClass).invoke(null, platform);
}
```

### 改后（新老 Chaquopy 都通：不按类名找，按名字+参数个数找 start）

```java
Class<?> pythonClass = Class.forName("com.chaquo.python.Python");
Method isStarted = pythonClass.getMethod("isStarted");
boolean started = (Boolean) isStarted.invoke(null);
if (!started) {
    if (context == null) throw new IllegalStateException("Python 未启动且 context 为空");
    Class<?> platformClass = Class.forName("com.chaquo.python.android.AndroidPlatform");
    Constructor<?> constructor = platformClass.getConstructor(Context.class);
    Object platform = constructor.newInstance(context);
    // 新老 Chaquopy 都通：不按类名找 PythonPlatform（17.x 已删），
    // 直接在 Python 类上找那个单参数的 start 方法。
    // 老版 start(PythonPlatform)、新版 start(Python.Platform) 都是
    // 唯一一个叫 start 且恰好 1 个参数的 public 方法。
    Method startMethod = null;
    for (Method m : pythonClass.getMethods()) {
        if ("start".equals(m.getName()) && m.getParameterTypes().length == 1) {
            startMethod = m;
            break;
        }
    }
    if (startMethod == null) throw new IllegalStateException("Python.start 方法未找到");
    startMethod.invoke(null, platform);
}
```

## 改完怎么验

重新编译 sojar.jar、放回 `/storage/emulated/0/lz/sojar.jar` 后，进 PY演示：
首页应显示 5 个栏目，不再出现 `tid=error` 的栏目；日志里不应再有
`ClassNotFoundException: com.chaquo.python.PythonPlatform`。
（即使不打这个补丁，fix4 的预启动也能让同样的 PY演示跑起来，两条路验证的现象一样。）
