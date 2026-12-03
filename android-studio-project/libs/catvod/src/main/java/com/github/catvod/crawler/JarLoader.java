package com.github.catvod.crawler;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.Map;

import dalvik.system.DexClassLoader;

/**
 * 最小版 JarLoader：给 WebMonkey 新写的，不抄 FongMi 的那份
 * （那份依赖 App / RuntimeModule / JsHost / Net / Local 等整套 FongMi 运行时）。
 *
 * 只做三件事：
 * 1. {@link #load(String)}：DexClassLoader 加载 jar，父加载器是宿主的
 *    classloader，所以 jar 里的 spider 能看到宿主提供的
 *    {@code com.github.catvod.crawler.Spider} / bean / net.OkHttp。
 * 2. {@link #getSpider(String, String, String, String)}：按配置的 api
 *   （{@code csp_Xxx} 或类名）实例化 spider 并调 {@code init(context, ext)}。
 * 3. {@link #proxy(Map)}：反射调 jar 里 {@code com.github.catvod.spider.Proxy}
 *    的 {@code proxy(Map)}，供本地代理用。
 *
 * 注意：load() 本身不调 jar 的 {@code Init.init(Context)}，初始化由
 * {@link #initJar()} 在 load() 之后做一次。sojar 的 Init.init 会拉起它
 * 自带的 8082/8083/18080/18088 服务，和宿主固化的 Wm* 服务抢端口，所以
 * sojar 式 jar（带 Init$JsServer / Init$PyServer）跳过不调；远程精简
 * jar（Guard / aowu 等）没有这两个内部类，Init.init 只做 context /
 * loader 的装配，必须调，否则 spider 初始化时 context 是 null、native
 * 层拿不到 loader。如需调试 jar 自带服务，显式调 {@link #initJarServers()}。
 */
public class JarLoader {

    private static final String TAG = JarLoader.class.getSimpleName();

    private final Context appContext;
    private final File dexOptDir;
    private DexClassLoader loader;
    private String loadedJar;
    private long loadedJarModified;
    private long loadedJarLength;

    // fix63/fix69：jar 的 Init.init 做过没有、针对哪个 jar。fix63 只对
    // 含 DexNative 的 Guard jar 调；fix69 通用化：只要 jar 里有
    // Init.init(Context) 就调一次（sojar 式 jar 除外，见 initJar）。
    private String jarInitFor = null;
    private boolean jarInitDone = false;

    public JarLoader(Context context) {
        this.appContext = context.getApplicationContext();
        this.dexOptDir = appContext.getDir("dex", Context.MODE_PRIVATE);
    }

    /**
     * fix67：返回是否真的重建了 DexClassLoader（true = 新加载，false = 同
     * 路径同 mtime/大小、直接复用）。以前返回 void，SiteApi 只能在调之前
     * 无条件打 "loading jar"，复用时也在打，误导人以为每次点源都重载了 jar。
     * 现在调用方按返回值说实话。early-return 逻辑本身一字不动；忽略返回
     * 值的调用方照旧能编过（本项目唯一真实调用方是 SiteApi.getSpider，
     * JarLoader 内部 getSpider 里的那次也照旧忽略）。
     */
    public synchronized boolean load(String jarPath) throws Exception {
        if (jarPath == null) throw new IllegalArgumentException("jarPath is null");
        File jar = new File(jarPath);
        if (!jar.isFile()) throw new IllegalArgumentException("jar not found: " + jarPath);
        // 同一个源文件没变过就不重建加载器；变了（mtime/大小）才重拷、重建。
        if (jarPath.equals(loadedJar) && loader != null
                && jar.lastModified() == loadedJarModified && jar.length() == loadedJarLength) return false;
        // Android 8+ 拒绝从可写位置加载 dex（"Writable dex file ... is not allowed"）：
        // /sdcard 上的 jar 可写，必须先拷一份到 App 私有目录再加载。
        File privateJar = copyToPrivate(jar);
        loader = new DexClassLoader(privateJar.getAbsolutePath(), dexOptDir.getAbsolutePath(), null, getClass().getClassLoader());
        loadedJar = jarPath;
        loadedJarModified = jar.lastModified();
        loadedJarLength = jar.length();
        jarInitFor = null; // fix63/fix69：换了 jar，Init.init 要重做
        jarInitDone = false;
        Log.i(TAG, "loaded jar: " + jarPath + " (private copy: " + privateJar.getAbsolutePath() + ")");
        return true;
    }

    /**
     * 把 jar 拷到 App 私有目录（getDir("spiders")），源文件没变就直接复用已拷好的那份。
     * 两点原因，缺一不可：
     * 1. /sdcard 上的 jar 人人可写，DexClassLoader 拒绝从可写位置加载
     *    （"Writable dex file ... is not allowed"），所以要拷到只有本 App 能进的私有目录；
     * 2. 拷出来的文件本身也必须是只读的（哪怕在私有目录，可写的文件一样会被拒），
     *    所以拷完要调 setReadOnly()；下次重拷之前先恢复可写，否则写不进去。
     */
    private File copyToPrivate(File src) throws Exception {
        File dir = appContext.getDir("spiders", Context.MODE_PRIVATE);
        File dst = new File(dir, src.getName());
        if (dst.isFile() && dst.lastModified() == src.lastModified() && dst.length() == src.length()) return dst;
        if (dst.isFile()) dst.setWritable(true);
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
        dst.setLastModified(src.lastModified());
        dst.setReadOnly();
        Log.i(TAG, "copied jar to private storage (read-only): " + dst.getAbsolutePath());
        return dst;
    }

    public synchronized Spider getSpider(String key, String api, String ext, String jar) throws Exception {
        load(jar);
        String cls = api.startsWith("csp_") ? api.substring(4) : api;
        Class<?> clz = loader.loadClass("com.github.catvod.spider." + cls);
        Spider spider = (Spider) clz.getDeclaredConstructor().newInstance();
        spider.init(appContext, ext == null ? "" : ext);
        return spider;
    }

    public Spider getSpider(String key, String api, String ext) throws Exception {
        if (loader == null) throw new IllegalStateException("jar not loaded, call load() first");
        return getSpider(key, api, ext, loadedJar);
    }

    /**
     * 第 6 期 fix7：通过 jar 自己的 DexClassLoader 加载类。
     * 宿主的 Class.forName 只能看到宿主 classloader 的类，永远看不到
     * DexClassLoader 里的 jar 类——fix6 的 JsServer 就是这么失败的
     * （App.onCreate 时 jar 还没加载，就算加载了也看不到）。
     * 必须先调过 load()，否则抛 IllegalStateException。
     */
    public synchronized Class<?> loadJarClass(String name) throws Exception {
        if (loader == null) throw new IllegalStateException("jar not loaded, call load() first");
        return loader.loadClass(name);
    }

    /**
     * 调试用：显式拉起 jar 自带的 Init.init（会启动它自己的本地服务）。
     * 默认不要调，见类注释。
     */
    public synchronized void initJarServers() throws Exception {
        if (loader == null) throw new IllegalStateException("jar not loaded");
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            clz.getMethod("init", Context.class).invoke(null, appContext);
        } catch (ClassNotFoundException e) {
            Log.w(TAG, "jar has no Init, skip");
        }
    }

    /**
     * fix63/fix69：jar 初始化通用化。加载 jar 后调一次它的
     * {@code Init.init(Context)}（每个已加载的 jar 只调一次）。
     *
     * 背景（fix63，2026-12-03 20:47 日志）：远程 jar（aiwex.json 的
     * spider）是 wexguard 构建——真正的 spider 实现在加密体里，由 native
     * 解密加载。BaseSpiderGuard 的字段初始化调 Init.getSpider(name) →
     * DexNative.getSpider(loader(), name)，loader() 是 Init 里的
     * DexClassLoader 字段，只在 Init.init(Context) 里才会被设上。WebMonkey
     * 以前从不调 jar 的 Init.init，所以 loader() 一直是 null，native 层拿
     * 到 null loader 就崩进程（Java 侧 catch 不到）。
     *
     * 背景（fix69，2026-12-04 03:14 日志）：嗷呜线路（aowu.json）的 jar
     * 没有 DexNative，fix63 的 DexNative 门控把它整个跳过了；它的
     * NativeAmns 静态初始化第一步就用 Init.context()，context 是 null
     * （没人调过 Init.init）→ 空指针 → ExceptionInInitializerError，之后
     * 每次 NoClassDefFoundError，全线 85 个 *Amns 源全死。
     *
     * 三类 jar 的兼顾：
     * 1. sojar / bb.jar（用户自己的）：Init.init 会拉起它自带的
     *    8082/8083/18080/18088/8084 服务、注册 Activity 回调、写文件——
     *    这些服务已由 fix63 固化成 Wm* 类在 App 里起了，再调会抢端口、
     *    重复注册。所以这类 jar 跳过不调。识别信号：jar 里有
     *    {@code Init$JsServer} 或 {@code Init$PyServer} 内部类（sojar 的
     *    Init.java 里就有这两个静态内部类；远程精简 jar 没有）。
     * 2. wexguard jar（有 DexNative）：Init.init 只设 Application + loader，
     *    不启动服务——调。
     * 3. aowu 等远程 jar（有 Init.init、无 DexNative）：Init.init 做
     *    context / loader 装配——调。
     *
     * 返回 true：sojar 式 jar（跳过）、没有 Init / 没有 init(Context)
     * （不用调）、或 Init.init 成功。
     * 返回 false：Init.init 失败——调用方（SiteApi.getSpider）必须直接抛
     * 错，让 homeContent 记 fail、返回 {}，不要走到后面的 native 调用去
     * 崩进程，也不要留一个半初始化状态让后面报看不懂的错。
     */
    public synchronized boolean initJar() {
        if (loader == null) throw new IllegalStateException("jar not loaded");
        if (loadedJar != null && loadedJar.equals(jarInitFor)) return jarInitDone;
        jarInitFor = loadedJar;
        jarInitDone = false;
        // sojar 式 jar：自带 JsServer/PyServer，服务已固化在 App 里，跳过。
        if (hasJarClass("com.github.catvod.spider.Init$JsServer")
                || hasJarClass("com.github.catvod.spider.Init$PyServer")) {
            Log.i(TAG, "native jar init skipped: sojar-style jar (has Init$JsServer/Init$PyServer), servers already builtin: " + loadedJar);
            jarInitDone = true;
            return true;
        }
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            clz.getMethod("init", Context.class).invoke(null, appContext);
            Log.i(TAG, "native jar init called: " + loadedJar);
            jarInitDone = true;
            return true;
        } catch (ClassNotFoundException e) {
            Log.i(TAG, "native jar init skipped: no Init: " + loadedJar);
            jarInitDone = true;
            return true;
        } catch (NoSuchMethodException e) {
            Log.i(TAG, "native jar init skipped: Init has no init(Context): " + loadedJar);
            jarInitDone = true;
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "jar Init.init failed: " + e);
            jarInitDone = false;
            return false;
        }
    }

    /**
     * fix69：jar 里有没有这个类。loadClass 只加载不初始化（不跑静态块），
     * 所以检测本身是安全的。ClassNotFoundException = 没有；其它任何结果
     * （加载成功，或加载时抛了别的错）都说明类存在。
     */
    private boolean hasJarClass(String name) {
        try {
            loader.loadClass(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        } catch (Throwable e) {
            Log.w(TAG, "jar class check failed for " + name + ": " + e);
            return true;
        }
    }

    public Object[] proxy(Map<String, String> params) {
        if (loader == null) return null;
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Proxy");
            Method method = clz.getMethod("proxy", Map.class);
            return (Object[]) method.invoke(null, params);
        } catch (Exception e) {
            Log.w(TAG, "proxy failed: " + e.getMessage());
            return null;
        }
    }
}
