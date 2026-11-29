package com.github.catvod.crawler;

import android.content.Context;
import android.util.Log;

import java.io.File;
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

    public JarLoader(Context context) {
        this.appContext = context.getApplicationContext();
        this.dexOptDir = appContext.getDir("dex", Context.MODE_PRIVATE);
    }

    public synchronized void load(String jarPath) throws Exception {
        if (jarPath == null) throw new IllegalArgumentException("jarPath is null");
        if (jarPath.equals(loadedJar) && loader != null) return;
        File jar = new File(jarPath);
        if (!jar.isFile()) throw new IllegalArgumentException("jar not found: " + jarPath);
        loader = new DexClassLoader(jar.getAbsolutePath(), dexOptDir.getAbsolutePath(), null, getClass().getClassLoader());
        loadedJar = jarPath;
        Log.i(TAG, "loaded jar: " + jarPath);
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
