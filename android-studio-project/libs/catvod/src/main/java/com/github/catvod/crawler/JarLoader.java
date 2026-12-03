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
 * 注意：load() 故意不调 jar 的 {@code Init.init(Context)}。它会拉起 jar
 * 自带的 8082/8083/18080/18088 服务；宿主走 SiteApi 直接调 Spider 接口，
 * 两套入口不能并行。如需调试 jar 自带服务，显式调 {@link #initJarServers()}。
 */
public class JarLoader {

    private static final String TAG = JarLoader.class.getSimpleName();

    private final Context appContext;
    private final File dexOptDir;
    private DexClassLoader loader;
    private String loadedJar;
    private long loadedJarModified;
    private long loadedJarLength;

    // fix63：Guard jar（wexguard）的 Init.init 做过没有、针对哪个 jar。
    private String guardJarInitFor = null;
    private boolean guardJarInitDone = false;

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
        guardJarInitFor = null; // fix63：换了 jar，Guard 初始化要重做
        guardJarInitDone = false;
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
     * fix63：Guard jar（wexguard）初始化。只对含 DexNative 的 Guard jar 调
     * jar 的 Init.init(Context)，普通 jar（sojar）直接返回 true、不调。
     *
     * 背景（2026-12-03 20:47 日志）：远程 jar（aiwex.json 的 spider）是
     * wexguard 构建——classes.dex 里只有 *Guard 桩类 + Init/DexNative/
     * NativeFile/Proxy，真正的 spider 实现在加密的 assets/wexshinidie.guard
     * 里，由 native 的 DexNative 解密加载。BaseSpiderGuard 的字段初始化调
     * Init.getSpider(name) → DexNative.getSpider(loader(), name)，loader()
     * 是 Init 里那个 DexClassLoader 字段，只在 Init.init(Context) 里才会被
     * 设上。WebMonkey 以前从不调 jar 的 Init.init（load() 注释：sojar 的
     * Init.init 会拉起它自带的 8082/8083/18080/18088 服务，不能和宿主并行），
     * 所以 loader() 一直是 null，native 层拿到 null loader 就崩进程——
     * Java 侧 catch 不到，日志里表现为 homeContent 既无 "loaded api=" 也无
     * "fail"，App 直接重启。远程 jar 的 Init.init 只设 Application + loader
     * 两字段、不启动任何服务，和 sojar 的 Init.init 不是一回事，所以只对
     * Guard jar 调它是安全的。
     *
     * 返回 true：不是 Guard jar（不用调），或 Guard jar 且 Init.init 成功。
     * 返回 false：Guard jar 但 Init.init 失败——调用方（SiteApi.getSpider）
     * 必须直接抛错，让 homeContent 记 fail、返回 {}，不要走到 native 的
     * getSpider 去崩进程。每个已加载的 jar 只调一次（成功或失败都记下来，
     * 不要反复调 native 初始化）。
     */
    public synchronized boolean initGuardJar() {
        if (loader == null) throw new IllegalStateException("jar not loaded");
        if (loadedJar != null && loadedJar.equals(guardJarInitFor)) return guardJarInitDone;
        guardJarInitFor = loadedJar;
        guardJarInitDone = false;
        try {
            loader.loadClass("com.github.catvod.spider.DexNative");
        } catch (ClassNotFoundException e) {
            guardJarInitDone = true; // 不是 Guard jar，不用调 Init.init
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "guard jar detect failed: " + e.getMessage());
            guardJarInitDone = true; // 检测本身出问题时也别挡路，按普通 jar 走
            return true;
        }
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            clz.getMethod("init", Context.class).invoke(null, appContext);
            Log.i(TAG, "guard jar Init.init called: " + loadedJar);
            guardJarInitDone = true;
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "guard jar Init.init failed: " + e);
            guardJarInitDone = false;
            return false;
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
