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

    public JarLoader(Context context) {
        this.appContext = context.getApplicationContext();
        this.dexOptDir = appContext.getDir("dex", Context.MODE_PRIVATE);
    }

    public synchronized void load(String jarPath) throws Exception {
        if (jarPath == null) throw new IllegalArgumentException("jarPath is null");
        File jar = new File(jarPath);
        if (!jar.isFile()) throw new IllegalArgumentException("jar not found: " + jarPath);
        // 同一个源文件没变过就不重建加载器；变了（mtime/大小）才重拷、重建。
        if (jarPath.equals(loadedJar) && loader != null
                && jar.lastModified() == loadedJarModified && jar.length() == loadedJarLength) return;
        // Android 8+ 拒绝从可写位置加载 dex（"Writable dex file ... is not allowed"）：
        // /sdcard 上的 jar 可写，必须先拷一份到 App 私有目录再加载。
        File privateJar = copyToPrivate(jar);
        loader = new DexClassLoader(privateJar.getAbsolutePath(), dexOptDir.getAbsolutePath(), null, getClass().getClassLoader());
        loadedJar = jarPath;
        loadedJarModified = jar.lastModified();
        loadedJarLength = jar.length();
        Log.i(TAG, "loaded jar: " + jarPath + " (private copy: " + privateJar.getAbsolutePath() + ")");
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
