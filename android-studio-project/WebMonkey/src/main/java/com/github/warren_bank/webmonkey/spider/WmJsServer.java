package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;

/**
 * fix63（2026-12-03）：WmJsServer（Init$JsServer 固化，8083）。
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
 */
public class WmJsServer {
    // fix63：JsServer 不再是 jar 里 Init 的内部类，Init.context() 不可用。
    // start(Context) 时把 Application 存下来，getOrCreateSpider 用它调 spider.init。
    private static volatile android.app.Application sApp;

    public static android.app.Application app() { return sApp; }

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

    // 轮询等端口释放（旧进程收到 shutdown 后未必立刻释放），最多等 timeoutMs。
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
    // FIX 2026-11-29：和 PyServer 同样的单飞标志。原来 isRunning 只在后台线程绑定
    // 成功后才置 true，Init.init 和 ServerManager.init 先后调 start() 时，
    // 第二次调用看不到第一次正在启动，会再起一个线程抢 8083。
    private static volatile boolean starting = false;
    private static volatile Thread bootThread = null;
    private static volatile boolean shutdownRequested = false;
    private static volatile ServerSocket sServerSocket = null;
    public static volatile int PORT = 8083;

    public static boolean isRunning() { return isRunning; }
    public static boolean isStarting() { return starting; }

    private static final String SCRIPT_DIR = "/storage/emulated/0/lz/js/";
    private static SharedPreferences sp;

    private static final int MAX_CACHE = 3;
    private static final Map<String, WmJsSpider> SPIDER_CACHE =
            new LinkedHashMap<String, WmJsSpider>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, WmJsSpider> eldest) {
                    if (size() > MAX_CACHE) {
                        try { eldest.getValue().destroy(); } catch (Throwable ignored) {}
                        return true;
                    }
                    return false;
                }
            };

    private static WmJsSpider getOrCreateSpider(String fullPath) {
        WmJsSpider cached;
        synchronized (SPIDER_CACHE) {
            cached = SPIDER_CACHE.get(fullPath);
        }
        if (cached != null) return cached;

        synchronized (SPIDER_CACHE) {
            cached = SPIDER_CACHE.get(fullPath);
            if (cached != null) return cached;

            WmJsSpider s = new WmJsSpider();
            try {
                s.init(WmJsServer.app(), fullPath);
            } catch (Throwable t) {
                Log.e("JAR_SERVER", "init 抛异常，不缓存: " + fullPath, t);
                try { s.destroy(); } catch (Throwable ignored) {}
                return null;
            }

            String probe = null;
            try {
                probe = s.homeContent(false);
            } catch (Throwable t) {
                Log.e("JAR_SERVER", "init 后探测 home 抛异常: " + fullPath, t);
            }
            if (probe == null || probe.isEmpty() || probe.contains("JS加载失败") || probe.startsWith("__JAVAERR__") || probe.startsWith("__ERR__")) {
                Log.e("JAR_SERVER", "init 失败，不缓存: " + fullPath + " probe=" + probe);
                try { s.destroy(); } catch (Throwable ignored) {}
                return null;
            }

            SPIDER_CACHE.put(fullPath, s);
            return s;
        }
    }

    private static final Map<String, ExecutorService> spiderExecutors = new HashMap<>();
    private static synchronized ExecutorService getExecutor(String path) {
        ExecutorService exec = spiderExecutors.get(path);
        if (exec == null) {
            exec = Executors.newSingleThreadExecutor();
            spiderExecutors.put(path, exec);
        }
        return exec;
    }

    private static final OkHttpClient client;
    static {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .hostnameVerifier((hostname, session) -> true);
        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            X509TrustManager trustAll = new X509TrustManager() {
                @Override public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
                @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[]{}; }
            };
            sc.init(null, new TrustManager[]{trustAll}, new java.security.SecureRandom());
            builder.sslSocketFactory(sc.getSocketFactory(), trustAll);
        } catch (Exception ignored) {}
        client = builder.build();
    }

    public static void shutdown() {
        shutdownRequested = true;
        synchronized (WmJsServer.class) {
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

        synchronized (SPIDER_CACHE) {
            for (WmJsSpider s : SPIDER_CACHE.values()) {
                try { s.destroy(); } catch (Throwable ignored) {}
            }
            SPIDER_CACHE.clear();
        }

        synchronized (WmJsServer.class) {
            for (ExecutorService e : spiderExecutors.values()) {
                try { e.shutdownNow(); } catch (Throwable ignored) {}
            }
            spiderExecutors.clear();
        }

        Log.d("JAR_SERVER", "JsServer 已关闭，端口 " + PORT + " 释放");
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
        // FIX 2026-11-29：和 PyServer 一样，轮询等端口真正释放，最多 5 秒，不再盲等 800ms。
        if (!waitForPortFree(PORT, 5000)) {
            Log.w("JAR_SERVER", "旧进程 5 秒内未释放端口 " + PORT + "，仍将尝试绑定（失败会进入重试）");
        }
    }

    public static void start(Context context) {
        if (context != null) sApp = (android.app.Application) context.getApplicationContext();
        synchronized (WmJsServer.class) {
            if (isRunning || starting) return;
            shutdownRequested = false;
            starting = true;
            if (sp == null && context != null) sp = context.getSharedPreferences("js_spider_cache", Context.MODE_PRIVATE);
        }

        tryKillOldOccupant();

        Thread boot = new Thread(() -> {
                int retry = 0;
                final int MAX_RETRY = 30;
                while (retry < MAX_RETRY && !shutdownRequested) {
                    ServerSocket serverSocket = null;
                    try {
                        serverSocket = new ServerSocket();
                        serverSocket.setReuseAddress(true);
                        serverSocket.bind(new java.net.InetSocketAddress(PORT));
                        sServerSocket = serverSocket;
                        synchronized (WmJsServer.class) {
                            isRunning = true;
                            starting = false;
                        }

                        try {
                            java.io.FileWriter fw = new java.io.FileWriter("/storage/emulated/0/lz/js_port.txt", false);
                            fw.write(String.valueOf(PORT));
                            fw.close();
                        } catch (Throwable ignored) {}

                        Log.d("JAR_SERVER", "JsServer 绑定端口: " + PORT);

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
                        if (retry >= MAX_RETRY || shutdownRequested) {
                            synchronized (WmJsServer.class) {
                                isRunning = false;
                                starting = false;
                            }
                            Log.e("JAR_SERVER", "JsServer 启动失败，已重试 " + retry + " 次", e);
                        } else {
                            Log.w("JAR_SERVER", "JsServer 绑定端口 " + PORT + " 失败，第 " + retry + " 次重试，原因: " + e);
                            try {
                                Thread.sleep(2000);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                }
                synchronized (WmJsServer.class) { starting = false; }
        }, "WmJsServer-boot");
        boot.setDaemon(true);
        synchronized (WmJsServer.class) { bootThread = boot; }
        boot.start();
    }

    private static void handleRequest(Socket socket) {
        OutputStream out = null;
        try {
            InputStream in = socket.getInputStream();
            out = socket.getOutputStream();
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
                Log.d("JAR_SERVER", "收到 shutdown 请求，准备关闭");
                shutdown();
                return;
            }

            // ★ 支持 /proxy 路径和 ?do=proxy 两种
            boolean isProxyRequest = rawPath.startsWith("/proxy") || rawPath.contains("/proxy?") || rawPath.contains("/proxy/");
            if (isProxyRequest || (params.containsKey("do") && "proxy".equals(params.get("do")))) {
                WmProxy.handle(params, out, PORT);
                return;
            }

            params.put("_req_time", String.valueOf(System.currentTimeMillis()));

            String spName = params.get("sp");
            if (spName == null || spName.isEmpty()) {
                sendJson(out, "{\"code\":500,\"msg\":\"Missing sp\"}");
                return;
            }
            if (!spName.endsWith(".js")) spName += ".js";
            String fullPath = spName.startsWith("/") ? spName : SCRIPT_DIR + spName;

            ExecutorService exec = getExecutor(fullPath);
            Future<String> future = exec.submit(() -> processLogic(params, fullPath));
            String responseBody = future.get(60, TimeUnit.SECONDS);

            sendJson(out, responseBody);
        } catch (Exception e) {
            try {
                if (out != null) {
                    sendJson(out, "{\"code\":500,\"msg\":\"Internal error: " + e.getMessage() + "\"}");
                }
            } catch (Exception ignored) {}
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private static String processLogic(Map<String, String> params, String fullPath) {
        WmJsSpider spider = null;
        try {
            long reqTime = Long.parseLong(params.getOrDefault("_req_time", "0"));
            if (reqTime > 0 && System.currentTimeMillis() - reqTime > 30000) {
                return "{\"code\":500,\"msg\":\"Queue timeout\"}";
            }

            File jsFile = new File(fullPath);
            if (!jsFile.exists()) {
                return createErrorJson("Script not found: " + fullPath);
            }

            spider = getOrCreateSpider(fullPath);
            if (spider == null) {
                return createErrorJson("JS 初始化失败: " + fullPath);
            }

            if (params.containsKey("ids")) {
                String idsStr = params.get("ids");
                List<String> idsList = new ArrayList<>();
                String[] parts = idsStr.split(",");
                for (String p : parts) {
                    if (!p.trim().isEmpty()) idsList.add(p.trim());
                }
                return spider.detailContent(idsList);
            }

            if (params.containsKey("play")) {
                String flag = params.get("flag") == null ? "" : params.get("flag");
                String id = params.get("play");
                List<String> vipList = new ArrayList<>();
                if (params.containsKey("vip")) {
                    String vipStr = params.get("vip");
                    try {
                        JSONArray vipArr = new JSONArray(vipStr);
                        for (int i = 0; i < vipArr.length(); i++) {
                            vipList.add(vipArr.optString(i));
                        }
                    } catch (Exception e) {
                        String[] vipParts = vipStr.split(",");
                        for (String p : vipParts) {
                            if (!p.trim().isEmpty()) vipList.add(p.trim());
                        }
                    }
                }
                return spider.playerContent(flag, id, vipList);
            }

            if (params.containsKey("wd")) {
                return spider.searchContent(params.get("wd"), false);
            }

            if (params.containsKey("t")) {
                HashMap<String, String> ext = new HashMap<>();
                if (params.containsKey("ext")) {
                    try {
                        String e = params.get("ext");
                        if (e.startsWith("{")) {
                            JSONObject j = new JSONObject(e);
                            Iterator<String> k = j.keys();
                            while(k.hasNext()){ String key=k.next(); ext.put(key, j.optString(key)); }
                        } else {
                            ext.put("key", e);
                        }
                    } catch(Exception ignored){}
                }
                return spider.categoryContent(params.get("t"), params.containsKey("pg") ? params.get("pg") : "1", true, ext);
            }

            String h = spider.homeContent(true);
            if (h != null && h.length() > 2) return h;
            String v = spider.homeVideoContent();
            return (v != null && v.length() > 2) ? v : createErrorJson("home and homeVod both empty");
        } catch (Throwable e) {
            return createErrorJson("processLogic error: " + e.getMessage());
        }
    }

    private static String createErrorJson(String msg) {
        try {
            JSONObject result = new JSONObject();
            JSONArray classes = new JSONArray();
            JSONObject errClass = new JSONObject();
            errClass.put("type_id", "error");
            errClass.put("type_name", msg);
            classes.put(errClass);
            result.put("class", classes);
            return result.toString();
        } catch (Exception e) { return ""; }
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
