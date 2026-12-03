package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * fix63（2026-12-03）：WmPyServer（Init$PyServer 固化，8082）。
 *
 * 来源：用户提供的 sojar 源码（spider.zip 里的 Init.java / JsExternalSpider.java /
 * ServerManager.java），只搬 JsServer/PyServer/ServerManager 这一条线及其直接依赖，
 * 其余（Init.init、MusicUiManager、Ui、PY.java 等）一律没搬。
 * 改动：包名改成 WebMonkey 的；Init.context() 改成启动时存下的 Application；
 * Proxy.handle / JsExternalSpider 拆成独立的 WmProxy / WmJsSpider。
 * 编进 App 之后，8083（JsServer）、18080（JarApiServer）、18088（SjblApiServer）
 * 都是 App 自带的，不再依赖运行时加载的任何 jar（远程 jar、bb.jar、sojar.jar
 * 都不再是 JsServer 的来源）。PyServer 也搬进来了，但 App 的 py 源走 Chaquopy
 *（PyExternalSpider 进程内跑），不走 8082，所以 WmServerManager 启动时不拉 PyServer。
 * 注意：fix63 只搬进来、没起（App 的 py 源走 Chaquopy 进程内跑，见 SpiderPython）。
 * fix72 起：WmServerManager.start 里 safeStart("PyServer", () -> WmPyServer.start(ctx))，
 * 和 JsServer 并排，App 启动时 8082 就在听。8082 服务 jar 自己的 Ui（py_agg）和
 * csp_PY 的 py 模式、以及外部调 API 的调用方；App 自己的 py 源仍走 Chaquopy，不走 8082。
 */
public class WmPyServer {
    // fix63：从 Init.java 拷过来的常量（原 Init.BIND_RETRY_MAX / BIND_RETRY_DELAY_MS）。
    private static final int BIND_RETRY_MAX = 30;
    private static final long BIND_RETRY_DELAY_MS = 2000;

    private static boolean isPortFree(int port) {
    try {
        java.net.ServerSocket s = new java.net.ServerSocket();
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(port));
        s.close();
        return true;
    } catch (Throwable ignored) {
        return false;
    }
    }

    private static boolean waitForPortFree(int port, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
        if (isPortFree(port)) return true;
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
    return isPortFree(port);
    }


    private static volatile boolean isRunning = false;
    // FIX 2026-11-29：starting 单飞标志。原来 isRunning 只在后台线程绑定成功后才置 true，
    // 两次 start() 在初始化窗口期内进来会各起一个线程，同时 bind 8082，其中一个必失败。
    // 现在 start() 在同步块里先置 starting=true，任何重复调用（Init.init 和
    // ServerManager.init 各调一次）都会直接返回。
    private static volatile boolean starting = false;
    private static volatile Thread bootThread = null;
    private static volatile boolean shutdownRequested = false;
    private static volatile ServerSocket sServerSocket = null;
    public static volatile int PORT = 8082;

    public static boolean isRunning() { return isRunning; }
    public static boolean isStarting() { return starting; }

    private static final String SCRIPT_DIR = "/storage/emulated/0/lz/py/sy/";
    private static Object jsonModule = null;
    private static Object pythonInstance = null;
    private static Method getModuleMethod, callAttrMethod, toStringMethod;

    private static Object safeCallAttr(Object targetPyObj, String funcName, Object... args) throws Exception {
        if (targetPyObj == null) return null;
        Object[] finalArgs = (args == null) ? new Object[0] : args;
        return callAttrMethod.invoke(targetPyObj, funcName, finalArgs);
    }

    public static void shutdown() {
        shutdownRequested = true;
        synchronized (WmPyServer.class) {
            isRunning = false;
            starting = false;
        }
        Thread t = bootThread;
        bootThread = null;
        if (t != null) t.interrupt();
        try {
            if (sServerSocket != null) sServerSocket.close();
        } catch (Exception ignored) {}
        sServerSocket = null;
        Log.d("PY_SERVER", "PyServer 已关闭，端口 " + PORT + " 释放");
    }

    private static void tryKillOldOccupant() {
        boolean hadOccupant = false;
        try {
            Socket s = new Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", PORT), 500);
            hadOccupant = true;
            s.getOutputStream().write(("GET /?do=shutdown HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            s.getOutputStream().flush();
            s.close();
        } catch (Throwable ignored) {}
        if (!hadOccupant) return;
        // FIX 2026-11-29：原来发完 shutdown 就盲等 800ms，旧进程没退出就去 bind，
        // 必失败且 PyServer 没有重试。现在轮询等端口真正释放，最多 5 秒。
        if (!waitForPortFree(PORT, 5000)) {
            Log.w("PY_SERVER", "旧进程 5 秒内未释放端口 " + PORT + "，仍将尝试绑定（失败会进入重试）");
        }
    }

    public static void start(Context context) {
        synchronized (WmPyServer.class) {
            if (isRunning || starting) return;
            shutdownRequested = false;
            starting = true;
        }

        tryKillOldOccupant();

        Thread t = new Thread(() -> {
            try {
                // Python 环境只初始化一次：缺 Chaquopy / 缺 Python 时立刻失败返回，
                // 不进入绑定重试（重试 30 次也救不了一个缺依赖的配置错误）。
                initPythonEnv(context);
            } catch (Exception e) {
                synchronized (WmPyServer.class) { starting = false; }
                Log.e("PY_SERVER", "PyServer 启动失败：Python 环境初始化失败", e);
                return;
            }
            // FIX 2026-11-29：和 JsServer 对齐，绑定失败重试 30 次、每次 2 秒。
            // 原来 PyServer 是一次性绑定，失败就死，再也不会起来。
            int retry = 0;
            while (retry < BIND_RETRY_MAX && !shutdownRequested) {
                ServerSocket serverSocket = null;
                try {
                    serverSocket = new ServerSocket();
                    serverSocket.setReuseAddress(true);
                    serverSocket.bind(new java.net.InetSocketAddress(PORT));
                    sServerSocket = serverSocket;
                    synchronized (WmPyServer.class) {
                        isRunning = true;
                        starting = false;
                    }

                    try {
                        java.io.FileWriter fw = new java.io.FileWriter("/storage/emulated/0/lz/py_port.txt", false);
                        fw.write(String.valueOf(PORT));
                        fw.close();
                    } catch (Throwable ignored) {}

                    Log.d("PY_SERVER", "PyServer 绑定端口: " + PORT);

                    while (isRunning && !shutdownRequested) {
                        try {
                            Socket socket = serverSocket.accept();
                            new Thread(() -> handleRequest(socket)).start();
                        } catch (Exception e) {
                            if (shutdownRequested || !isRunning) break;
                        }
                    }
                    return;
                } catch (Exception e) {
                    retry++;
                    if (serverSocket != null) {
                        try { serverSocket.close(); } catch (Exception ignored) {}
                    }
                    if (retry >= BIND_RETRY_MAX || shutdownRequested) {
                        synchronized (WmPyServer.class) {
                            isRunning = false;
                            starting = false;
                        }
                        Log.e("PY_SERVER", "PyServer 启动失败，已重试 " + retry + " 次", e);
                    } else {
                        Log.w("PY_SERVER", "PyServer 绑定端口 " + PORT + " 失败，第 " + retry + " 次重试，原因: " + e);
                        try {
                            Thread.sleep(BIND_RETRY_DELAY_MS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
            synchronized (WmPyServer.class) { starting = false; }
        }, "WmPyServer-boot");
        t.setDaemon(true);
        synchronized (WmPyServer.class) { bootThread = t; }
        t.start();
    }

    private static void initPythonEnv(Context context) throws Exception {
        Class<?> pythonClazz = Class.forName("com.chaquo.python.Python");
        Method isStartedMethod = pythonClazz.getMethod("isStarted");
        boolean isStarted = (boolean) isStartedMethod.invoke(null);
        if (!isStarted) {
            Class<?> androidPlatformClazz = Class.forName("com.chaquo.python.android.AndroidPlatform");
            Constructor<?> platformConstructor = androidPlatformClazz.getConstructor(Context.class);
            Object platform = platformConstructor.newInstance(context);
            Method startMethod = pythonClazz.getMethod("start", Class.forName("com.chaquo.python.PythonPlatform"));
            startMethod.invoke(null, platform);
        }
        Method getInstanceMethod = pythonClazz.getMethod("getInstance");
        pythonInstance = getInstanceMethod.invoke(null);
        Class<?> pyObjectClazz = Class.forName("com.chaquo.python.PyObject");
        getModuleMethod = pythonClazz.getMethod("getModule", String.class);
        callAttrMethod = pyObjectClazz.getMethod("callAttr", String.class, Object[].class);
        toStringMethod = pyObjectClazz.getMethod("toString");
        jsonModule = getModuleMethod.invoke(pythonInstance, "json");
    }

    private static void handleRequest(Socket socket) {
        try (InputStream in = socket.getInputStream(); OutputStream out = socket.getOutputStream()) {
            BufferedReader reader = new BufferedReader(new InputStreamReader(in));
            String line = reader.readLine();
            if (line == null) return;

            String headerLine;
            while ((headerLine = reader.readLine()) != null && !headerLine.isEmpty()) {}

            if (line.startsWith("OPTIONS")) {
                sendCors(out);
                return;
            }
            String[] parts = line.split(" ");
            String rawPath = parts.length > 1 ? parts[1] : "";
            Map<String, String> params = new HashMap<>();
            if (rawPath.contains("?")) {
                String[] urlParts = rawPath.split("\\?", 2);
                for (String param : urlParts[1].split("&")) {
                    String[] pair = param.split("=", 2);
                    if (pair.length == 2) params.put(pair[0], URLDecoder.decode(pair[1], "UTF-8"));
                }
            }

            // shutdown
            if (params.containsKey("do") && "shutdown".equals(params.get("do"))) {
                try {
                    byte[] body = "OK".getBytes(StandardCharsets.UTF_8);
                    PrintWriter w = new PrintWriter(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), true);
                    w.print("HTTP/1.1 200 OK\r\n");
                    w.print("Content-Length: " + body.length + "\r\n");
                    w.print("Connection: close\r\n\r\n");
                    w.print("OK");
                    w.flush();
                } catch (Exception ignored) {}
                shutdown();
                return;
            }

            // ★ 支持 /proxy 路径和 ?do=proxy 两种
            boolean isProxyRequest = rawPath.startsWith("/proxy") || rawPath.contains("/proxy?") || rawPath.contains("/proxy/");
            if (isProxyRequest || (params.containsKey("do") && "proxy".equals(params.get("do")))) {
                WmProxy.handle(params, out, PORT);
                return;
            }

            String responseBody = processLogic(params);
            sendJson(out, responseBody);
        } catch (Exception e) {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private static String processLogic(Map<String, String> params) {
        try {
            String spName = params.get("sp");
            if (spName == null || spName.isEmpty()) return "{\"code\":500,\"msg\":\"Missing sp\"}";
            if (!spName.endsWith(".py")) spName += ".py";
            String fullPath = SCRIPT_DIR + spName;
            if (spName.startsWith("/")) fullPath = spName;
            Object module = loadModule(fullPath);
            if (module == null) return "{\"code\":404,\"msg\":\"Load failed\"}";
            try {
                callPy(module, "init", fullPath);
            } catch (Exception ignored) {}
            if (params.containsKey("wd")) return callPy(module, "searchContent", params.get("wd"), false);
if (params.containsKey("ids")) {
    String idVal = params.get("ids");
    Object pyIds;
    try {
    // 使用 json.loads 生成 Python 原生的 list，彻底杜绝 jarray 包装对象问题
    pyIds = safeCallAttr(jsonModule, "loads", "[\"" + idVal + "\"]");
    } catch (Exception e) {
    pyIds = new String[]{ idVal };
    }
    return callPy(module, "detailContent", pyIds);
}                if (params.containsKey("play")) return callPy(module, "playerContent", params.get("flag") == null ? "" : params.get("flag"), params.get("play"), new Object[]{});
            if (params.containsKey("t")) {
                Object ext = safeCallAttr(jsonModule, "loads", "{}");
                return callPy(module, "categoryContent", params.get("t"), params.containsKey("pg") ? params.get("pg") : "1", true, ext);
            }
            String home = callPy(module, "homeContent", true);
            String vod = callPy(module, "homeVideoContent");
            return (home != null && home.length() > 0) ? home : vod;
        } catch (Throwable e) {
            return "{\"code\":500,\"msg\":\"" + e.getMessage() + "\"}";
        }
    }

    private static Object loadModule(String filePath) {
        try {
            File file = new File(filePath);
            String dirPath = file.getParent();
            String moduleName = file.getName().replace(".py", "");
            Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
            safeCallAttr(builtins, "exec", "import sys\nif '" + dirPath + "' not in sys.path: sys.path.append('" + dirPath + "')", safeCallAttr(builtins, "dict"));
            Object importlib = safeCallAttr(builtins, "__import__", "importlib");
            Object rawModule = safeCallAttr(importlib, "import_module", moduleName);
            Object reloadedModule = safeCallAttr(importlib, "reload", rawModule);
            try {
                Object spiderClass = safeCallAttr(reloadedModule, "__getattribute__", "Spider");
                return spiderClass != null ? safeCallAttr(spiderClass, "__call__") : reloadedModule;
            } catch (Exception e) {
                return reloadedModule;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String callPy(Object mod, String func, Object... args) {
        try {
            Object resultObj = safeCallAttr(mod, func, args);
            if (resultObj == null) return "";
            if (jsonModule != null) {
                Object jsonStrObj = callAttrMethod.invoke(jsonModule, "dumps", new Object[]{resultObj});
                return (String) toStringMethod.invoke(jsonStrObj);
            }
            return (String) toStringMethod.invoke(resultObj);
        } catch (Exception e) {
            return "";
        }
    }

    private static void sendJson(OutputStream out, String json) {
        try {
            byte[] data = json.getBytes(StandardCharsets.UTF_8);
            PrintWriter writer = new PrintWriter(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), true);
            writer.print("HTTP/1.1 200 OK\r\n");
            writer.print("Access-Control-Allow-Origin: *\r\n");
            writer.print("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
            writer.print("Access-Control-Allow-Headers: Content-Type, User-Agent, Origin, Referer\r\n");
            writer.print("Content-Type: application/json; charset=utf-8\r\n");
            writer.print("Content-Length: " + data.length + "\r\n");
            writer.print("Connection: close\r\n\r\n");
            writer.flush();
            out.write(data);
            out.flush();
        } catch (Exception ignored) {}
    }

    private static void sendCors(OutputStream out) {
        try {
            out.write("HTTP/1.1 200 OK\r\n".getBytes(StandardCharsets.UTF_8));
            out.write("Access-Control-Allow-Origin: *\r\n".getBytes(StandardCharsets.UTF_8));
            out.write("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n".getBytes(StandardCharsets.UTF_8));
            out.write("Access-Control-Allow-Headers: Content-Type\r\n".getBytes(StandardCharsets.UTF_8));
            out.write("Connection: close\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception ignored) {}
    }
    }
