package com.github.warren_bank.webmonkey.spider;

/**
 * fix63（2026-12-03）：ServerManager 固化（18080 JarApiServer + 18088 SjblApiServer）。
 *
 * 来源：用户提供的 sojar 源码 ServerManager.java（2913 行），只搬这一条线及其
 * 直接依赖（HttpGateway + 媒体代理 + 沙盒注册表 + 网关日志），其余一律没搬。
 * 改动：包名改成 WebMonkey 的；外层类改名 WmServerManager，不再 extends Spider
 *（固化进 App 后由 App.onCreate 直接起，不再当成 Spider 加载）；Init.context()
 * 改成启动时存下的 Application；Init.post 改成主线程 Handler.post。
 *
 * 没搬的（有意）：
 * - TvSpiderInvoker：TVBox 宿主专用（往 ApiConfig / Site 反射），WebMonkey 不是 TVBox 宿主；
 * - NonTvSpiderInvoker：往 com.fongmi.android.tv.bean.Site 注册表/数据库里反射，
 *   WebMonkey 没有 fongmi 的 Site 类，那两条路在这里永远走不通（sites 恒回 500）；
 *   由新写的 WmSpiderInvoker 代替：直接读 WebMonkey 自己的共用 SiteApi（当前线路）；
 * - ObfuscationRegistry：TVBox 宿主类探测器，WebMonkey 没有可探的类，不用搬；
 *   SjblHostAppReflector 因此改成桩（全部返回 null，调用方都会因 null 跳过）；
 * - triggerUIRefreshByFeature：往 TVBox 的 HomeActivity/EventBus 里反射刷新，
 *   WebMonkey 没有，删掉。
 *
 * 18080 的 API（JarApiServer，绑 0.0.0.0:18080，见 route）：
 *   ?ping / ?log[&lines=N] / ?clear_log / ?verbose=0|1 —— 网关自检
 *   ?sites —— 当前线路的源列表（WebMonkey 的 SiteApi 配置）
 *   ?site=KEY —— 调一个源（再加 wd=搜 / ids=详情 / play=播放&flag= / t=分类&pg=）
 *   ?sy&load_sandbox=配置 / ?sy&sites / ?sy&site=KEY —— 私有沙盒（内存，不写盘）
 *   ?inject= / ?overwrite= —— 不支持（WebMonkey 的源定义在 lines.json 里，见返回的 msg）
 *   ?set_home=KEY —— 不支持（WebMonkey 的首页源在影视界面选）
 *   ?probe —— 探针（引擎 + 源数 + 源列表）
 *   ?export_jar —— 把应用私有目录下的 .jar/.dex/.apk 拷到 /lz/jars/
 *   ?push_config=地址 —— 把地址追加进 lines.json 当一条新线路（不自动切换）
 *   /proxy?url=... —— 万能媒体流防盗链代理（m3u8 改写、Range、Referer）
 * 18088 的 API（SjblApiServer）：沙盒专用，?load_config=配置 / ?sites /
 *   ?set_home=KEY / ?site=KEY（调沙盒自己的 jar 里的源）。
 *
 * 启动：App.onCreate 里后台线程调 WmServerManager.start(app)，只起一次
 *（SERVICE_BOOTED 守卫）。起 JarApiServer + SjblApiServer + WmJsServer（8083）
 * + WmPyServer（8082，fix72 起）。App 的 py 源本身仍走 Chaquopy
 *（PyExternalSpider 进程内跑）；8082 是给外部/API 调用方用的（jar 的 Ui、
 * csp_PY 的 py 模式），和进程内跑源不冲突。
 * 注意：网关绑 0.0.0.0（原版就是如此），局域网内别的设备也能调 18080/18088，
 * 不要在不可信的网络下长期开着；要只绑本机把 HttpGateway.LOOPBACK_ONLY 改 true。
 */

import android.text.TextUtils;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.net.wifi.WifiManager;
import android.preference.PreferenceManager;
import android.widget.Toast;

import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.lang.reflect.*;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import dalvik.system.DexClassLoader;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class WmServerManager {

    // FIX 2026-11-29：原来是 volatile boolean 先判后置，两个线程同时调 init() 会都通过
    // 检查、都去拿锁、都启动服务。改成 AtomicBoolean.compareAndSet，原子地抢到唯一一次启动权。
    private static final AtomicBoolean SERVICE_BOOTED = new AtomicBoolean(false);
    public static volatile SpiderInvokerBase spiderInvoker;

    private static PowerManager.WakeLock wakeLock = null;
    private static WifiManager.WifiLock wifiLock = null;

    private static void acquireSystemLocks(Context context) {
        if (context == null) return;
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ServerManager:ApiCpuLock");
                    wakeLock.setReferenceCounted(false);
                    wakeLock.acquire();
                }
            }
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ServerManager:ApiWifiLock");
                    wifiLock.setReferenceCounted(false);
                    wifiLock.acquire();
                }
            }
        } catch (Exception ignored) {}
    }

    // fix63：固化版启动入口。原版 ServerManager.init() 是被当成 Spider 加载时
    // 调的（jar 里的 Init.init 或 TVBox 加载 ServerManager 这个 Spider 类）；
    // 固化进 App 之后由 App.onCreate 在后台线程调一次（SERVICE_BOOTED 守卫，
    // 重复调是 no-op）。启动 JarApiServer（18080）+ SjblApiServer（18088）+
    // WmJsServer（8083）+ WmPyServer（8082，fix72 起；App 的 py 源仍走 Chaquopy
    // 进程内跑，8082 只给外部/API 调用方用）。
    // 不再调 ObfuscationRegistry（TVBox 宿主探测，WebMonkey 没有 TVBox 宿主类），
    // 不再按 extend 载沙盒配置（App 启动时没有 extend；沙盒走 18088 的 ?load_config）。
    private static volatile android.app.Application sApp;

    public static android.app.Application app() { return sApp; }

    public static void postOnMain(Runnable r) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
        } catch (Throwable ignored) {}
    }

    public static void start(Context context) {
        if (context != null) sApp = (android.app.Application) context.getApplicationContext();
        if (!SERVICE_BOOTED.compareAndSet(false, true)) return;
        acquireSystemLocks(context);
        spiderInvoker = new WmSpiderInvoker();
        safeStart("JarApiServer", JarApiServer::start);
        safeStart("SjblApiServer", () -> SjblApiServer.start(context));
        safeStart("JsServer", () -> WmJsServer.start(context));
        // fix72：PyServer（8082）也在这里起，和 JsServer 并排。
        // WmPyServer.start 自带 isRunning/starting 单飞标志、异步起线程，
        // 重复调是 no-op；它用反射复用 SpiderPython 已预启动的 Chaquopy，
        // 不另起 Python 运行时，和进程内跑 py 源（WmPySpider）不冲突。
        safeStart("PyServer", () -> WmPyServer.start(context));
        GatewayLog.log("[boot] 启动结果: Jar=" + JarApiServer.isStarted()
                + " Sjbl=" + SjblApiServer.isStarted()
                + " Js=" + WmJsServer.isRunning()
                + " Py=" + (WmPyServer.isRunning() || WmPyServer.isStarting()));
    }

    private static boolean safeStart(String name, Runnable starter) {
        try {
            starter.run();
            return true;
        } catch (Throwable t) {
            GatewayLog.log("[boot] " + name + " 启动失败: " + rootCause(t));
            return false;
        }
    }

    // ==================== 通用参数解析 ====================
    private static Map<String, String> parseQueryParams(String fullPath) {
        Map<String, String> params = new HashMap<>();
        if (fullPath == null || !fullPath.contains("?")) return params;
        String[] urlParts = fullPath.split("\\?", 2);
        if (urlParts.length < 2) return params;
        for (String param : urlParts[1].split("&")) {
            if (param.isEmpty()) continue;
            String[] pair = param.split("=", 2);
            if (pair.length == 2) {
                try {
                    params.put(pair[0], URLDecoder.decode(pair[1], "UTF-8"));
                } catch (Throwable ignored) {
                    params.put(pair[0], pair[1]);
                }
            } else {
                params.put(pair[0], "");
            }
        }
        return params;
    }

    // ==================== UI 刷新辅助方法 ====================


    // ==================== 网关日志（内存环形缓冲，便于排查） ====================
    public static class GatewayLog {
        private static final int CAPACITY = 300;
        private static final ArrayDeque<String> BUFFER = new ArrayDeque<>();
        private static volatile boolean verbose = false;
        private static final long START_AT = System.currentTimeMillis();

        public static long uptimeMs() { return System.currentTimeMillis() - START_AT; }

        public static boolean isVerbose() { return verbose; }

        public static void setVerbose(boolean v) { verbose = v; }

        private static String stamp() {
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
            return fmt.format(new Date());
        }

        public static synchronized void log(String msg) {
            if (msg == null) return;
            if (BUFFER.size() >= CAPACITY) BUFFER.removeFirst();
            String line = stamp() + "  " + msg;
            BUFFER.addLast(line);
            try { android.util.Log.i("ServerManager", msg); } catch (Throwable ignored) {}
        }

        public static void v(String msg) { if (verbose) log(msg); }

        public static synchronized String dump(int lines) {
            if (lines <= 0) lines = 50;
            if (lines > CAPACITY) lines = CAPACITY;
            JSONArray arr = new JSONArray();
            int skip = Math.max(0, BUFFER.size() - lines);
            int i = 0;
            for (String s : BUFFER) {
                if (i++ < skip) continue;
                arr.put(s);
            }
            return arr.toString();
        }

        public static synchronized void clear() { BUFFER.clear(); }
    }

    // ==================== 网关公共底座（18080 / 18088 共用） ====================
    public abstract static class HttpGateway {
        protected final int port;
        protected final String name;

        private static final boolean LOOPBACK_ONLY = false;

        private static final int SOCKET_TIMEOUT_MS = 25000;
        private static final int MAX_BODY_BYTES = 1024 * 1024;
        private static final int MAX_HEADERS = 80;
        private static final int MAX_LINE_BYTES = 8192;
        private static final long SLOW_REQUEST_MS = 3000;
        private static final Charset UTF8 = StandardCharsets.UTF_8;

        private volatile boolean running = false;
        private ServerSocket serverSocket;
        private ThreadPoolExecutor workers;
        private Thread acceptThread;

        protected HttpGateway(int port, String name) {
            this.port = port;
            this.name = name;
        }

        protected abstract String route(GwRequest req) throws Exception;

        public boolean isRunning() { return running; }

        // FIX 2026-11-29：原来 boot() 是 void，绑定失败只打一条日志就静默返回，
        // 调用方（safeStart）根本不知道服务没起来。现在返回 boolean，并加重试：
        // 最多 5 次、每次间隔 1 秒。正常情况第一次就成功，不增加启动耗时；
        // 只有端口被旧进程占着时才会多等几秒。重试全程持有 this 锁，防止两个
        // 线程同时进重试流程；shutdown() 同样要拿这把锁，最多等一轮重试结束。
        public boolean boot() {
            synchronized (this) {
                if (running) return true;
                ServerSocket ss = null;
                int retry = 0;
                final int maxRetry = 5;
                while (retry < maxRetry) {
                    try {
                        ss = new ServerSocket();
                        ss.setReuseAddress(true);
                        if (LOOPBACK_ONLY) {
                            ss.bind(new InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), port), 64);
                        } else {
                            ss.bind(new InetSocketAddress(port), 64);
                        }
                        break;
                    } catch (Throwable t) {
                        retry++;
                        if (ss != null) {
                            try { ss.close(); } catch (Throwable ignored) {}
                        }
                        ss = null;
                        GatewayLog.log("[" + name + "] 端口 " + port + " 绑定失败（第 " + retry + "/" + maxRetry + " 次）: " + t);
                        if (retry >= maxRetry) return false;
                        try {
                            Thread.sleep(1000);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                }
                if (ss == null) return false;
                serverSocket = ss;
                running = true;

                int cores = Runtime.getRuntime().availableProcessors();
                int core = Math.max(2, Math.min(4, cores));
                workers = new ThreadPoolExecutor(
                        core, 32, 60L, TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(256),
                        new ThreadFactory() {
                            private int seq = 0;
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t = new Thread(r, name + "-worker-" + (++seq));
                                t.setDaemon(true);
                                return t;
                            }
                        });

                acceptThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        while (running) {
                            Socket socket = null;
                            try {
                                socket = serverSocket.accept();
                                ConnTask task = new ConnTask(socket);
                                try {
                                    workers.execute(task);
                                } catch (RejectedExecutionException ree) {
                                    task.reject();
                                }
                            } catch (Throwable t) {
                                if (socket != null) { try { socket.close(); } catch (Throwable ignored) {} }
                                if (!running) break;
                                GatewayLog.log("[" + name + "] accept 异常: " + t);
                                try { Thread.sleep(50); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                            }
                        }
                    }
                }, name + "-accept");
                acceptThread.setDaemon(true);
                acceptThread.start();
                GatewayLog.log("[" + name + "] 已监听 " + (LOOPBACK_ONLY ? "127.0.0.1" : "0.0.0.0") + ":" + port);
                return true;
            }
        }

        public void shutdown() {
            synchronized (this) {
                running = false;
                try { if (serverSocket != null) serverSocket.close(); } catch (Throwable ignored) {}
                serverSocket = null;
                if (acceptThread != null) acceptThread.interrupt();
                if (workers != null) workers.shutdownNow();
                workers = null;
                GatewayLog.log("[" + name + "] 已停止");
            }
        }

        private final class ConnTask implements Runnable {
            private final Socket socket;

            ConnTask(Socket socket) { this.socket = socket; }

            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                try {
                    socket.setSoTimeout(SOCKET_TIMEOUT_MS);
                    socket.setTcpNoDelay(true);
                    InputStream in = socket.getInputStream();
                    OutputStream out = socket.getOutputStream();

                    GwRequest req = readRequest(in);
                    if (req == null) return;

                    if (req.options) {
                        respond(out, 204, true, "text/plain; charset=utf-8", new byte[0]);
                        return;
                    }

                    // ★★★ 核心新增：万能媒体流防盗链代理转发，突破 CORS 与 Referer 封锁 ★★★
                    if ("/proxy".equals(req.rawPath) || req.has("proxy")) {
                        handleMediaProxy(req, out);
                        return;
                    }

                    String json;
                    try {
                        json = route(req);
                    } catch (Throwable t) {
                        json = errorJson(500, "网关内部异常", t);
                    }
                    if (json == null) json = "{\"code\":500,\"msg\":\"空响应\"}";

                    long cost = System.currentTimeMillis() - t0;
                    if (cost >= SLOW_REQUEST_MS) {
                        GatewayLog.log("[" + name + "] 慢请求 " + cost + "ms  " + req.method + " " + req.logPath());
                    } else {
                        GatewayLog.v("[" + name + "] " + req.method + " " + req.logPath() + "  " + cost + "ms");
                    }

                    respond(out, 200, req.head, "application/json; charset=utf-8", json.getBytes(UTF8));
                } catch (PayloadTooLargeException tooLarge) {
                    try {
                        respond(socket.getOutputStream(), 200, false, "application/json; charset=utf-8",
                                errorJson(413, "请求体超过 1MB", tooLarge).getBytes(UTF8));
                    } catch (Throwable ignored) {}
                } catch (IOException io) {
                    try {
                        respond(socket.getOutputStream(), 200, false, "application/json; charset=utf-8",
                                errorJson(400, "请求格式不合法", io).getBytes(UTF8));
                    } catch (Throwable ignored) {}
                } catch (Throwable t) {
                    // fix63: 原版这里静默吞异常、连接直接断开（客户端只看到空回复），
                    // 改成记一条日志再断开，方便定位。
                    try {
                        java.io.StringWriter sw = new java.io.StringWriter();
                        t.printStackTrace(new java.io.PrintWriter(sw));
                        GatewayLog.log("[" + name + "] ConnTask 异常: " + sw.toString());
                        respond(socket.getOutputStream(), 200, false, "application/json; charset=utf-8",
                                errorJson(500, "网关内部异常", t).getBytes(UTF8));
                    } catch (Throwable ignored) {}
                } finally {
                    try { socket.close(); } catch (Throwable ignored) {}
                }
            }

            void reject() {
                try {
                    OutputStream out = socket.getOutputStream();
                    respond(out, 503, false, "application/json; charset=utf-8",
                            errorJson(503, "网关繁忙，请稍后重试", null).getBytes(UTF8));
                } catch (Throwable ignored) {
                } finally {
                    try { socket.close(); } catch (Throwable ignored) {}
                }
            }
        }
// =========================================================================
        // ★★★ 终极武装版媒体跨域与防盗链代理引擎（全量完整实现） ★★★
        // =========================================================================

        private static volatile okhttp3.OkHttpClient proxyHttpClient = null;

        /**
         * 获取全局单例的高性能代理 OkHttp 客户端：
         * 1. 彻底跳过所有 SSL 证书校验（解决任何自签、过期、野鸡域名 SSLHandshakeException）
         * 2. 自动跟随所有 302/301 跨协议/跨域重定向
         */
        private static okhttp3.OkHttpClient getProxyHttpClient() {
            if (proxyHttpClient != null) return proxyHttpClient;
            synchronized (HttpGateway.class) {
                if (proxyHttpClient != null) return proxyHttpClient;
                try {
                    final javax.net.ssl.TrustManager[] trustAllCerts = new javax.net.ssl.TrustManager[]{
                        new javax.net.ssl.X509TrustManager() {
                            @Override public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
                            @Override public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
                            @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[]{}; }
                        }
                    };

                    final javax.net.ssl.SSLContext sslContext = javax.net.ssl.SSLContext.getInstance("SSL");
                    sslContext.init(null, trustAllCerts, new java.security.SecureRandom());

                    proxyHttpClient = new okhttp3.OkHttpClient.Builder()
                            .sslSocketFactory(sslContext.getSocketFactory(), (javax.net.ssl.X509TrustManager) trustAllCerts[0])
                            .hostnameVerifier((hostname, session) -> true)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                            .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                            .build();
                } catch (Throwable e) {
                    proxyHttpClient = new okhttp3.OkHttpClient.Builder()
                            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                            .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                            .build();
                }
                return proxyHttpClient;
            }
        }

private void handleMediaProxy(GwRequest req, OutputStream clientOut) throws IOException {
            String targetUrl = req.p("url");
            if (targetUrl == null || targetUrl.trim().isEmpty()) {
                targetUrl = req.p("proxy");
            }
            if (targetUrl == null || targetUrl.trim().isEmpty()) {
                respond(clientOut, 400, false, "text/plain", "Missing target url".getBytes(UTF8));
                return;
            }

            targetUrl = targetUrl.trim();

            // 1. 构建全局跳过 SSL 校验的 OkHttpClient
            okhttp3.OkHttpClient.Builder clientBuilder = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(25, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true);
            try {
                javax.net.ssl.TrustManager[] trustAll = new javax.net.ssl.TrustManager[]{
                    new javax.net.ssl.X509TrustManager() {
                        public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}
                        public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
                    }
                };
                javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("SSL");
                sc.init(null, trustAll, new java.security.SecureRandom());
                clientBuilder.sslSocketFactory(sc.getSocketFactory(), (javax.net.ssl.X509TrustManager) trustAll[0]);
                clientBuilder.hostnameVerifier((h, s) -> true);
            } catch (Throwable ignored) {}
            okhttp3.OkHttpClient client = clientBuilder.build();

            // 2. 解析前端传来的 Header 字典
            String headerJson = req.p("header");
            if (headerJson == null || headerJson.isEmpty()) headerJson = req.p("headers");
            Map<String, String> customHeaders = new LinkedHashMap<>();
            if (headerJson != null && !headerJson.trim().isEmpty()) {
                try {
                    org.json.JSONObject headersObj = new org.json.JSONObject(headerJson);
                    Iterator<String> keys = headersObj.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        String v = headersObj.optString(k, "");
                        if (!v.isEmpty()) customHeaders.put(k, v);
                    }
                } catch (Throwable ignored) {}
            }

            // ★★★ 3. 三级变色龙智能自愈引擎：遇到 403 自动换头脱敏重试！★★★
            okhttp3.Response upstreamResp = null;
            String workingHeaderJson = headerJson;

            for (int mode = 0; mode < 3; mode++) {
                okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(targetUrl);
                builder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
                builder.header("Accept", "*/*");
                builder.header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");

                if (req.headers.containsKey("range")) {
                    builder.header("Range", req.headers.get("range"));
                }

                if (mode == 0) {
                    // [模式 0]: 原样使用爬虫指定的请求头
                    for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                        builder.header(entry.getKey(), entry.getValue());
                    }
                } else if (mode == 1) {
                    // [模式 1]: 破除 403！拔掉有毒的第三方 Origin，将 Referer 伪装为 CDN 自身域名（同源伪装）
                    try {
                        java.net.URL u = new java.net.URL(targetUrl);
                        String selfDomainRef = u.getProtocol() + "://" + u.getHost() + "/";
                        builder.header("Referer", selfDomainRef);
                        // 保留其他非 Referer/Origin 的必要头
                        for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                            String k = entry.getKey();
                            if (!k.equalsIgnoreCase("Referer") && !k.equalsIgnoreCase("Origin")) {
                                builder.header(k, entry.getValue());
                            }
                        }
                        // 切片后续继承该模式
                        org.json.JSONObject newH = new org.json.JSONObject();
                        newH.put("Referer", selfDomainRef);
                        workingHeaderJson = newH.toString();
                    } catch (Throwable ignored) {}
                } else if (mode == 2) {
                    // [模式 2]: 纯净直连模式，彻底移除所有 Referer 与 Origin
                    for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                        String k = entry.getKey();
                        if (!k.equalsIgnoreCase("Referer") && !k.equalsIgnoreCase("Origin")) {
                            builder.header(k, entry.getValue());
                        }
                    }
                    workingHeaderJson = "";
                }

                try {
                    if (upstreamResp != null) upstreamResp.close();
                    upstreamResp = client.newCall(builder.build()).execute();
                    
                    // 只要状态码不是 403/401 权限拒绝，说明突破成功，跳出重试！
                    if (upstreamResp.code() != 403 && upstreamResp.code() != 401) {
                        break;
                    }
                    GatewayLog.log("[proxy 403] 模式 " + mode + " 被拒绝，自动升级为模式 " + (mode + 1) + " | " + targetUrl);
                } catch (Throwable e) {
                    if (mode == 2) {
                        GatewayLog.log("[proxy upstream error] " + e.getMessage() + " | url=" + targetUrl);
                        respond(clientOut, 502, false, "text/plain", ("Upstream Error: " + e.getMessage()).getBytes(UTF8));
                        return;
                    }
                }
            }

            int code = upstreamResp.code();
            okhttp3.ResponseBody body = upstreamResp.body();
            if (body == null) {
                respond(clientOut, code, false, "text/plain", new byte[0]);
                upstreamResp.close();
                return;
            }

            String contentType = upstreamResp.header("Content-Type", "application/octet-stream");
            String contentRange = upstreamResp.header("Content-Range", "");

            // 4. 下发无跨域限制的响应头给浏览器
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 ").append(code).append(" ").append(statusText(code)).append("\r\n");
            sb.append("Access-Control-Allow-Origin: *\r\n");
            sb.append("Access-Control-Allow-Methods: GET,POST,OPTIONS,HEAD\r\n");
            sb.append("Access-Control-Allow-Headers: *\r\n");
            sb.append("Content-Type: ").append(contentType).append("\r\n");
            if (contentRange != null && !contentRange.isEmpty()) {
                sb.append("Content-Range: ").append(contentRange).append("\r\n");
            }
            sb.append("Accept-Ranges: bytes\r\n");
            sb.append("Connection: close\r\n\r\n");
            clientOut.write(sb.toString().getBytes(UTF8));

            String myHost = req.headers.get("host");
            if (myHost == null || myHost.trim().isEmpty()) myHost = "127.0.0.1:" + port;
            String proxyPrefix = "http://" + myHost + "/proxy?url=";

            // 5. 分流重写 m3u8（切片与 Key 全程沿用已自愈突破的 workingHeaderJson）
            boolean isM3u8 = contentType.toLowerCase().contains("mpegurl") 
                          || contentType.toLowerCase().contains("x-mpegurl") 
                          || targetUrl.toLowerCase().contains(".m3u8");

            if (isM3u8) {
                try {
                    java.net.URL finalUrl = upstreamResp.request().url().url();
                    BufferedReader reader = new BufferedReader(new InputStreamReader(body.byteStream(), UTF8));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String trimmed = line.trim();
                        if (trimmed.isEmpty()) {
                            clientOut.write("\n".getBytes(UTF8));
                            continue;
                        }

                        // 重写加密 Key 走代理
                        if (trimmed.startsWith("#EXT-X-KEY") && trimmed.contains("URI=\"")) {
                            int uStart = trimmed.indexOf("URI=\"") + 5;
                            int uEnd = trimmed.indexOf("\"", uStart);
                            if (uEnd > uStart) {
                                String rawKeyUrl = trimmed.substring(uStart, uEnd);
                                String fullKeyUrl = new java.net.URL(finalUrl, rawKeyUrl).toString();
                                String proxiedKeyUrl = proxyPrefix + URLEncoder.encode(fullKeyUrl, "UTF-8");
                                if (workingHeaderJson != null && !workingHeaderJson.isEmpty()) {
                                    proxiedKeyUrl += "&header=" + URLEncoder.encode(workingHeaderJson, "UTF-8");
                                }
                                clientOut.write((trimmed.substring(0, uStart) + proxiedKeyUrl + trimmed.substring(uEnd) + "\n").getBytes(UTF8));
                                continue;
                            }
                        }

                        if (trimmed.startsWith("#")) {
                            clientOut.write((line + "\n").getBytes(UTF8));
                            continue;
                        }

                        // 重写切片 .ts 走绝对代理路径
                        try {
                            String fullTsUrl = new java.net.URL(finalUrl, trimmed).toString();
                            String proxiedTsUrl = proxyPrefix + URLEncoder.encode(fullTsUrl, "UTF-8");
                            if (workingHeaderJson != null && !workingHeaderJson.isEmpty()) {
                                proxiedTsUrl += "&header=" + URLEncoder.encode(workingHeaderJson, "UTF-8");
                            }
                            clientOut.write((proxiedTsUrl + "\n").getBytes(UTF8));
                        } catch (Throwable t) {
                            clientOut.write((line + "\n").getBytes(UTF8));
                        }
                    }
                    clientOut.flush();
                } catch (Throwable ignored) {}
            } else {
                // 普通 TS 切片流式传输
                try (InputStream is = body.byteStream()) {
                    byte[] buf = new byte[32768];
                    int len;
                    while ((len = is.read(buf)) != -1) {
                        clientOut.write(buf, 0, len);
                    }
                    clientOut.flush();
                } catch (Throwable ignored) {}
            }

            upstreamResp.close();
        }
        static final class PayloadTooLargeException extends IOException {
            PayloadTooLargeException(long size) { super("请求体过大: " + size + " 字节"); }
        }

        private GwRequest readRequest(InputStream in) throws IOException {
            String line = readLine(in, MAX_LINE_BYTES);
            if (line == null || line.isEmpty()) return null;

            GwRequest req = new GwRequest();
            String[] parts = line.split(" ");
            req.method = parts.length > 0 ? parts[0].trim().toUpperCase(Locale.US) : "GET";
            req.head = "HEAD".equals(req.method);
            req.options = "OPTIONS".equals(req.method);

            String target = parts.length > 1 ? parts[1].trim() : "/";
            if (target.startsWith("http://") || target.startsWith("https://")) {
                int schemeEnd = target.indexOf("://") + 3;
                int pathStart = target.indexOf('/', schemeEnd);
                target = pathStart >= 0 ? target.substring(pathStart) : "/";
            }
            int q = target.indexOf('?');
            String rawPath = q >= 0 ? target.substring(0, q) : target;
            try {
                rawPath = URLDecoder.decode(rawPath, "UTF-8");
            } catch (Throwable ignored) {}
            req.rawPath = rawPath.isEmpty() ? "/" : rawPath;
            req.query = q >= 0 ? target.substring(q + 1) : "";
            if (!req.query.isEmpty()) req.params.putAll(parseQueryParams("?" + req.query));

            long contentLength = 0;
            int headerCount = 0;
            String contentType = "";
            while (true) {
                String header = readLine(in, MAX_LINE_BYTES);
                if (header == null || header.isEmpty()) break;
                if (++headerCount > MAX_HEADERS) throw new IOException("请求头过多");
                int idx = header.indexOf(':');
                if (idx <= 0) continue;
                String key = header.substring(0, idx).trim().toLowerCase(Locale.US);
                String value = header.substring(idx + 1).trim();
                req.headers.put(key, value); // ★ 保存客户端 Header

                if ("content-length".equals(key)) {
                    try { contentLength = Long.parseLong(value); } catch (Throwable ignored) {}
                } else if ("content-type".equals(key)) {
                    contentType = value.toLowerCase(Locale.US);
                }
            }

            if (contentLength > MAX_BODY_BYTES) throw new PayloadTooLargeException(contentLength);

            if (contentLength > 0) {
                byte[] buf = new byte[(int) contentLength];
                int off = 0;
                while (off < buf.length) {
                    int read = in.read(buf, off, buf.length - off);
                    if (read < 0) break;
                    off += read;
                }
                req.body = new String(buf, 0, off, UTF8);
            }

            if (!req.body.isEmpty()) {
                String trimmed = req.body.trim();
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    req.bodyIsJson = true;
                } else if (contentType.contains("application/x-www-form-urlencoded")) {
                    req.params.putAll(parseQueryParams("?" + req.body));
                    req.bodyIsJson = false;
                }
            }
            return req;
        }

        private static String readLine(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(96);
            int c;
            boolean any = false;
            while ((c = in.read()) != -1) {
                any = true;
                if (c == '\n') break;
                if (c == '\r') continue;
                if (bos.size() >= maxBytes) throw new IOException("请求行过长");
                bos.write(c);
            }
            if (!any && bos.size() == 0) return null;
            return new String(bos.toByteArray(), UTF8);
        }

        private static void respond(OutputStream out, int status, boolean headOnly, String contentType, byte[] body) throws IOException {
            StringBuilder sb = new StringBuilder(192);
            sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n");
            sb.append("Access-Control-Allow-Origin: *\r\n");
            sb.append("Access-Control-Allow-Methods: GET,POST,OPTIONS,HEAD\r\n");
            sb.append("Access-Control-Allow-Headers: *\r\n");
            sb.append("Access-Control-Max-Age: 86400\r\n");
            if (status != 204) {
                sb.append("Content-Type: ").append(contentType).append("\r\n");
                sb.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
            }
            sb.append("Cache-Control: no-store\r\n");
            sb.append("Connection: close\r\n\r\n");
            out.write(sb.toString().getBytes(UTF8));
            if (!headOnly && status != 204 && body != null && body.length > 0) out.write(body);
            out.flush();
        }

        private static String statusText(int status) {
            switch (status) {
                case 200: return "OK";
                case 204: return "No Content";
                case 400: return "Bad Request";
                case 404: return "Not Found";
                case 503: return "Service Unavailable";
                default: return "OK";
            }
        }

        protected String sharedRoutes(GwRequest req) {
            if (req.has("ping")) {
                JSONObject o = new JSONObject();
                try {
                    o.put("code", 200);
                    o.put("msg", "pong");
                    o.put("engine", name);
                    o.put("port", port);
                    o.put("uptime_ms", GatewayLog.uptimeMs());
                    o.put("verbose", GatewayLog.isVerbose());
                } catch (Throwable ignored) {}
                return o.toString();
            }
            if (req.has("clear_log")) {
                GatewayLog.clear();
                return "{\"code\":200,\"msg\":\"日志已清空\"}";
            }
            if (req.has("log")) {
                int lines = 60;
                try { lines = Integer.parseInt(req.p("log")); } catch (Throwable ignored) {}
                if (req.has("lines")) {
                    try { lines = Integer.parseInt(req.p("lines")); } catch (Throwable ignored) {}
                }
                JSONObject o = new JSONObject();
                try {
                    o.put("code", 200);
                    o.put("engine", name);
                    o.put("uptime_ms", GatewayLog.uptimeMs());
                    o.put("logs", new JSONArray(GatewayLog.dump(lines)));
                } catch (Throwable ignored) {}
                return o.toString();
            }
            if (req.has("verbose")) {
                String v = req.p("verbose");
                GatewayLog.setVerbose(!("0".equals(v) || "false".equalsIgnoreCase(v)));
                return "{\"code\":200,\"msg\":\"verbose=" + GatewayLog.isVerbose() + "\"}";
            }
            return null;
        }

        protected static String payloadOf(GwRequest req, String paramName) {
            String v = req.p(paramName);
            if (v != null && !v.trim().isEmpty()) return v;
            if (req.body != null && !req.body.trim().isEmpty()) return req.body;
            return v;
        }

        protected static HashMap<String, String> filterExtras(Map<String, String> params) {
            HashMap<String, String> ex = new HashMap<>();
            if (params == null) return ex;
            for (Map.Entry<String, String> e : params.entrySet()) {
                String k = e.getKey();
                if (isReservedParam(k)) continue;
                ex.put(k, e.getValue());
            }
            return ex;
        }

        protected static boolean isReservedParam(String k) {
            if (k == null) return true;
            return "site".equals(k) || "t".equals(k) || "pg".equals(k) || "wd".equals(k)
                    || "ids".equals(k) || "play".equals(k) || "flag".equals(k)
                    || "log".equals(k) || "lines".equals(k) || "clear_log".equals(k)
                    || "verbose".equals(k) || "ping".equals(k) || "extend".equals(k)
                    || "config".equals(k) || "body".equals(k) || "__body__".equals(k)
                    || "proxy".equals(k) || "url".equals(k) || "header".equals(k) || "headers".equals(k);
        }

        protected static String safeJson(String s) {
            if (s == null || s.trim().isEmpty()) {
                GatewayLog.log("[gateway] 源返回空内容，按 {} 处理");
                return "{}";
            }
            return s;
        }
    }

    public static class GwRequest {
        public String method = "GET";
        public String rawPath = "/";
        public String query = "";
        public String body = "";
        public boolean bodyIsJson = false;
        public boolean head = false;
        public boolean options = false;
        public final Map<String, String> params = new HashMap<>();
        public final Map<String, String> headers = new HashMap<>();

        public boolean has(String key) { return params.containsKey(key); }

        public String p(String key) { return params.get(key); }

        public String logPath() {
            StringBuilder sb = new StringBuilder(rawPath);
            if (!params.isEmpty()) {
                sb.append("?");
                boolean first = true;
                for (String k : params.keySet()) {
                    if (!first) sb.append("&");
                    sb.append(k);
                    first = false;
                }
            }
            return sb.toString();
        }
    }

    public static String errorJson(int code, String prefix, Throwable t) {
        JSONObject o = new JSONObject();
        try {
            String detail = "";
            if (t != null) {
                Throwable root = rootCause(t);
                detail = root.getMessage();
                if (detail == null || detail.trim().isEmpty()) detail = root.getClass().getSimpleName();
            }
            String msg = prefix == null ? "" : prefix;
            if (detail != null && !detail.isEmpty()) msg = msg.isEmpty() ? detail : msg + ": " + detail;
            o.put("code", code);
            o.put("msg", msg);
        } catch (Throwable ignored) {}
        return o.toString();
    }

    public static Throwable rootCause(Throwable t) {
        Throwable cur = t;
        int guard = 0;
        while (cur instanceof InvocationTargetException && ((InvocationTargetException) cur).getTargetException() != null && guard++ < 8) {
            cur = ((InvocationTargetException) cur).getTargetException();
        }
        while (cur != null && cur.getCause() != null && cur.getCause() != cur && guard++ < 16) {
            cur = cur.getCause();
        }
        return cur == null ? t : cur;
    }

    // ==================== API Gateway 网关服务器 (18080) ====================
    public static class JarApiServer extends HttpGateway {
        private static volatile JarApiServer instance;

        public JarApiServer() { super(18080, "JarApiServer"); }

        public static void start() {
            JarApiServer cur = instance;
            if (cur != null && cur.isRunning()) return;
            if (instance == null) {
                synchronized (JarApiServer.class) {
                    if (instance == null) instance = new JarApiServer();
                }
            }
            // FIX 2026-11-29：boot() 现在返回 boolean，绑定 5 次都失败要明确记下来，
            // 不能再像原来那样静默返回、让调用方以为服务起来了。
            if (!instance.boot()) {
                GatewayLog.log("[boot] JarApiServer 启动失败：端口 18080 绑定 5 次均失败，服务未监听（其余服务不受影响）");
            }
        }

        // 注意：不能叫 isRunning()，父类 HttpGateway 已有同名实例方法，static 同名会编译报错
        public static boolean isStarted() {
            JarApiServer cur = instance;
            return cur != null && cur.isRunning();
        }

        public static void stop() {
            JarApiServer cur = instance;
            if (cur != null) cur.shutdown();
        }

        @Override
        protected String route(GwRequest req) throws Exception {
            String shared = sharedRoutes(req);
            if (shared != null) return shared;

            Map<String, String> params = req.params;

            if (req.rawPath.equals("/sy") || req.rawPath.startsWith("/sy/")) {
                return routeSandbox(req, params);
            }

            if (spiderInvoker == null) return errorJson(500, "服务未初始化", null);

            if (params.containsKey("sites")) {
                try { return spiderInvoker.getSiteListJson(); } catch (Exception e) { return errorJson(500, "获取源列表异常", e); }
            }
            if (params.containsKey("inject")) {
                String payload = payloadOf(req, "inject");
                if (payload == null || payload.trim().isEmpty()) return errorJson(400, "缺失 inject 参数", null);
                try { return spiderInvoker.injectSite(payload); } catch (Exception e) { return errorJson(500, "注入失败", e); }
            }
            if (params.containsKey("overwrite")) {
                String payload = payloadOf(req, "overwrite");
                if (payload == null || payload.trim().isEmpty()) return errorJson(400, "缺失 overwrite 参数", null);
                try { return spiderInvoker.overwriteSites(payload); } catch (Exception e) { return errorJson(500, "全量覆盖失败", e); }
            }
            if (params.containsKey("set_home")) {
                try { return spiderInvoker.setHomeSite(params.get("set_home")); } catch (Exception e) { return errorJson(500, "切换首页源失败", e); }
            }
            if (params.containsKey("probe")) {
                try { return spiderInvoker.runProbe(); } catch (Exception e) { return errorJson(500, "探针执行异常", e); }
            }
            if (params.containsKey("export_jar")) {
                try { return exportJars(); } catch (Exception e) { return errorJson(500, "提取失败", e); }
            }
            if (params.containsKey("push_config")) {
                String payload = payloadOf(req, "push_config");
                if (payload == null || payload.trim().isEmpty()) return errorJson(400, "缺失 push_config 参数", null);
                try { return pushConfig(payload.trim()); } catch (Exception e) { return errorJson(500, "下发失败", e); }
            }

            String siteKey = params.get("site");
            if (siteKey == null || siteKey.trim().isEmpty()) return errorJson(400, "缺失 site 参数", null);
            return routeHostSite(req, siteKey);
        }

        private String routeSandbox(GwRequest req, Map<String, String> params) throws Exception {
            if (spiderInvoker == null) return errorJson(500, "服务未初始化", null);

            if (params.containsKey("load_sandbox")) {
                String payload = payloadOf(req, "load_sandbox");
                if (payload == null || payload.trim().isEmpty()) return errorJson(400, "缺失 load_sandbox 参数", null);
                try { return spiderInvoker.loadIsolatedConfig(payload); } catch (Exception e) { return errorJson(500, "沙盒加载失败", e); }
            }
            if (params.containsKey("sites")) {
                return spiderInvoker.getSandboxListJson();
            }
            if (params.containsKey("site")) {
                final String siteKey = params.get("site");
                if (siteKey == null || siteKey.trim().isEmpty()) return errorJson(400, "缺失 site 参数", null);
                if (!spiderInvoker.isolatedSandboxMap.containsKey(siteKey)) {
                    return errorJson(404, "私有沙盒中不存在该源: " + siteKey, null);
                }
                JSONObject raw = spiderInvoker.sandboxRawJsonMap.get(siteKey);
                if (raw == null) return errorJson(500, "该源缺少原始配置: " + siteKey, null);

                final int type = raw.optInt("type", 0);
                final String api = raw.optString("api", "");
                final String ext = raw.optString("ext", "");

                try {
                    return spiderInvoker.serialized(siteKey, 60000, new SpiderInvokerBase.Task() {
                        @Override
                        public String call() throws Exception {
                            if (type == 3) {
                                Object targetSpider = spiderInvoker.getSpiderByReflection(siteKey, true);
                                if (targetSpider == null) return errorJson(500, "源加载失败: " + siteKey, null);
                                return dispatchSpider(req, targetSpider);
                            }
                            if (api.isEmpty()) return errorJson(500, "该源的 api 地址为空，无法进行代理转发", null);
                            return spiderInvoker.proxyRemoteRequest(api, ext, req.params);
                        }
                    });
                } catch (Exception e) {
                    String msg = String.valueOf(e.getMessage());
                    if (msg.contains("正忙") || msg.contains("等待超时")) return errorJson(408, "该源请求排队超时", e);
                    return errorJson(500, "私有路由异常", e);
                }
            }
            return errorJson(400, "未定义的私有 API", null);
        }

        private String routeHostSite(GwRequest req, final String siteKey) throws Exception {
            Object siteInstance = spiderInvoker.getSiteObject(siteKey);
            if (siteInstance == null) return errorJson(404, "未找到源: " + siteKey, null);

            Object typeObj = invokeSiteGetter(siteInstance, "getType", Integer.valueOf(0));
            final int type = typeObj instanceof Number ? ((Number) typeObj).intValue() : 0;
            Object apiObj = invokeSiteGetter(siteInstance, "getApi", "");
            Object extObj = invokeSiteGetter(siteInstance, "getExt", "");
            final String api = apiObj == null ? "" : String.valueOf(apiObj);
            final String ext = extObj == null ? "" : String.valueOf(extObj);

            try {
                return spiderInvoker.serialized(siteKey, 60000, new SpiderInvokerBase.Task() {
                    @Override
                    public String call() throws Exception {
                        if (type == 3) {
                            Object targetSpider = spiderInvoker.getSpiderByReflection(siteKey, false);
                            if (targetSpider == null) return errorJson(500, "源加载失败: " + siteKey, null);
                            return dispatchSpider(req, targetSpider);
                        }
                        if (api.isEmpty()) return errorJson(500, "该源的 api 地址为空，无法进行代理转发", null);
                        return spiderInvoker.proxyRemoteRequest(api, ext, req.params);
                    }
                });
            } catch (Exception e) {
                String msg = String.valueOf(e.getMessage());
                if (msg.contains("正忙") || msg.contains("等待超时")) return errorJson(408, "该源请求排队超时", e);
                return errorJson(500, "数据路由异常", e);
            }
        }

        private String dispatchSpider(GwRequest req, Object targetSpider) throws Exception {
            Map<String, String> p = req.params;
            if (p.containsKey("wd")) return safeJson(spiderInvoker.invokeSearch(targetSpider, p.get("wd")));
            if (p.containsKey("ids")) return safeJson(spiderInvoker.invokeDetail(targetSpider, p.get("ids")));
            if (p.containsKey("play")) return safeJson(spiderInvoker.invokePlayer(targetSpider, p.getOrDefault("flag", ""), p.get("play")));
            if (p.containsKey("t")) return safeJson(spiderInvoker.invokeCategory(targetSpider, p.get("t"), p.getOrDefault("pg", "1"), filterExtras(p)));
            return safeJson(spiderInvoker.invokeHome(targetSpider));
        }

        private static Object invokeSiteGetter(Object site, String methodName, Object fallback) {
            try {
                Method m = null;
                for (Class<?> c = site.getClass(); c != null && c != Object.class && m == null; c = c.getSuperclass()) {
                    try { m = c.getDeclaredMethod(methodName); } catch (NoSuchMethodException ignored) {}
                }
                if (m == null) return fallback;
                m.setAccessible(true);
                Object v = m.invoke(site);
                return v == null ? fallback : v;
            } catch (Throwable t) {
                GatewayLog.log("[" + methodName + "] 反射失败: " + rootCause(t));
                return fallback;
            }
        }

        private String exportJars() throws Exception {
            Context ctx = WmServerManager.app();
            File appDir = ctx.getFilesDir().getParentFile();
            File outDir = new File("/storage/emulated/0/lz/jars/");
            if (!outDir.exists() && !outDir.mkdirs()) throw new Exception("无法创建输出目录: " + outDir);

            JSONArray copiedFiles = new JSONArray();
            copyExecutables(appDir, outDir, copiedFiles);

            JSONObject res = new JSONObject();
            res.put("code", 200);
            res.put("msg", "沙盒可执行文件提取完毕！请前往 /lz/jars/ 目录查看");
            res.put("total", copiedFiles.length());
            res.put("extracted_files", copiedFiles);
            return res.toString();
        }

        private void copyExecutables(File dir, File outDir, JSONArray copiedFiles) {
            if (dir == null || !dir.exists() || !dir.canRead()) return;
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f.isDirectory()) {
                    copyExecutables(f, outDir, copiedFiles);
                    continue;
                }
                String name = f.getName().toLowerCase(Locale.US);
                if (!name.endsWith(".jar") && !name.endsWith(".dex") && !name.endsWith(".apk")) continue;
                FileInputStream fis = null;
                FileOutputStream fos = null;
                try {
                    File parent = f.getParentFile();
                    String newName = (parent == null ? "" : parent.getName() + "_") + f.getName();
                    File dest = new File(outDir, newName);
                    fis = new FileInputStream(f);
                    fos = new FileOutputStream(dest);
                    byte[] buf = new byte[16384];
                    int len;
                    while ((len = fis.read(buf)) > 0) fos.write(buf, 0, len);
                    fos.flush();
                    copiedFiles.put(f.getAbsolutePath() + "  =>  " + newName);
                } catch (Exception e) {
                    GatewayLog.log("[export_jar] 复制失败 " + f.getName() + ": " + e);
                } finally {
                    try { if (fis != null) fis.close(); } catch (Throwable ignored) {}
                    try { if (fos != null) fos.close(); } catch (Throwable ignored) {}
                }
            }
        }

        // fix63：原版 push_config 是往 TVBox 宿主写配置地址（SharedPreferences
        // "url" + 反射调 ApiConfig + 触发 TVBox 界面刷新），WebMonkey 没有 TVBox
        // 宿主，那套反射在这里全是空操作。WebMonkey 的等价物是 lines.json：
        // 把推送来的配置地址追加成一条线路（去重），用户再到浏览器 ⋮ 菜单 →
        // 「选择线路」里选它（打开选线路抽屉时会调 refreshLocalLines 清缓存，
        // fix60）。只追加、不自动切换（切线路会重建 SiteApi、影响正在看的源，
        // 交给用户决定）。
        private String pushConfig(String payload) throws Exception {
            String raw = payload == null ? "" : payload.trim();
            if (raw.isEmpty()) return errorJson(400, "缺失 push_config 参数", null);
            String lower = raw.toLowerCase(Locale.US);
            String kind;
            String name;
            String value;
            if (lower.startsWith("http") || lower.startsWith("clan")) {
                kind = "url";
                value = raw;
                name = "推送线路";
            } else {
                String path = raw;
                if (!path.startsWith("/")) {
                    if (!path.endsWith(".json") && !path.endsWith(".txt")) path += ".json";
                    path = "/storage/emulated/0/lz/" + path;
                }
                kind = "file";
                value = path;
                name = new File(path).getName();
                if (name.isEmpty()) name = "推送线路";
            }
            appendLineToLinesJson(kind, name, value);
            GatewayLog.log("[push_config] 配置地址已追加到 lines.json: " + value);
            JSONObject o = new JSONObject();
            try { o.put("code", 200); o.put("msg", "配置已追加到 lines.json，请到浏览器菜单 → 选择线路里选用"); } catch (Exception ignored) {}
            return o.toString();
        }

        // 把一条线路追加进 /storage/emulated/0/lz/lines.json（fix59 的格式）：
        // {"lines": [{"name","file"|"url"|"builtin","enabled"}]}。
        // 已有相同 kind+value 的条目时不重复加。先写临时文件再改名，避免写一半断电损坏。
        private static void appendLineToLinesJson(String kind, String name, String value) throws Exception {
            File linesFile = new File("/storage/emulated/0/lz/lines.json");
            JSONObject root;
            JSONArray lines;
            if (linesFile.exists()) {
                String content = new String(java.nio.file.Files.readAllBytes(linesFile.toPath()), StandardCharsets.UTF_8);
                root = new JSONObject(content);
                lines = root.optJSONArray("lines");
                if (lines == null) { lines = new JSONArray(); root.put("lines", lines); }
            } else {
                root = new JSONObject();
                lines = new JSONArray();
                root.put("lines", lines);
            }
            for (int i = 0; i < lines.length(); i++) {
                JSONObject e = lines.optJSONObject(i);
                if (e != null && value.equals(e.optString(kind, ""))) return; // 同 kind 同值，已有
            }
            JSONObject entry = new JSONObject();
            entry.put("name", name);
            entry.put(kind, value);
            entry.put("enabled", true);
            lines.put(entry);
            File tmp = new File(linesFile.getAbsolutePath() + ".tmp");
            java.nio.file.Files.write(tmp.toPath(), root.toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(linesFile)) {
                java.nio.file.Files.write(linesFile.toPath(), root.toString().getBytes(StandardCharsets.UTF_8));
                tmp.delete();
            }
        }
    }

    // ==================== API Gateway 网关服务器 (18088) ====================
    public static class SjblApiServer extends HttpGateway {
        private static volatile SjblApiServer instance;

        public SjblApiServer() { super(18088, "SjblApiServer"); }

        public static void start(Context context) {
            SjblApiServer cur = instance;
            if (cur != null && cur.isRunning()) return;
            if (instance == null) {
                synchronized (SjblApiServer.class) {
                    if (instance == null) instance = new SjblApiServer();
                }
            }
            if (!instance.boot()) {
                GatewayLog.log("[boot] SjblApiServer 启动失败：端口 18088 绑定 5 次均失败，服务未监听（其余服务不受影响）");
            }
        }

        // 注意：不能叫 isRunning()，父类 HttpGateway 已有同名实例方法，static 同名会编译报错
        public static boolean isStarted() {
            SjblApiServer cur = instance;
            return cur != null && cur.isRunning();
        }

        public static void stop() {
            SjblApiServer cur = instance;
            if (cur != null) cur.shutdown();
        }

        @Override
        protected String route(GwRequest req) throws Exception {
            String shared = sharedRoutes(req);
            if (shared != null) return shared;

            final Map<String, String> params = req.params;

            if (params.containsKey("load_config") || params.containsKey("load_sandbox")) {
                String key = params.containsKey("load_config") ? "load_config" : "load_sandbox";
                String configUrl = payloadOf(req, key);
                if (configUrl == null || configUrl.trim().isEmpty()) return errorJson(400, "缺失配置地址或配置内容", null);
                try {
                    MemorySandboxRegistry.loadConfig(WmServerManager.app(), configUrl);
                    JSONObject o = new JSONObject();
                    o.put("code", 200);
                    o.put("msg", "配置载入成功");
                    o.put("total", MemorySandboxRegistry.getSitesCount());
                    o.put("spider_jar", MemorySandboxRegistry.hasSpiderJar() ? "已加载" : "无");
                    return o.toString();
                } catch (Throwable t) {
                    return errorJson(500, "配置载入失败", t);
                }
            }

            if (params.containsKey("sites")) {
                return MemorySandboxRegistry.getSitesJsonString();
            }

            if (params.containsKey("set_home")) {
                String siteKey = params.get("set_home");
                if (siteKey == null || siteKey.trim().isEmpty()) return errorJson(400, "缺失 set_home 参数", null);
                Context ctx = WmServerManager.app();
                SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(ctx);
                sp.edit().putString("home", siteKey).apply();
                GatewayLog.log("[SjblApiServer] 首页指针切换为 " + siteKey);
                return "{\"code\":200,\"msg\":\"首页指针更新成功\"}";
            }

            if (params.containsKey("site")) {
                final String siteKey = params.get("site");
                if (siteKey == null || siteKey.trim().isEmpty()) return errorJson(400, "缺失 site 参数", null);

                final MemorySandboxRegistry.SandboxSite site = MemorySandboxRegistry.getSite(siteKey);
                if (site == null) return errorJson(404, "沙盒内未找到该源: " + siteKey, null);

                try {
                    return MemorySandboxRegistry.serialized(siteKey, 60000, new MemorySandboxRegistry.Task() {
                        @Override
                        public String call() throws Exception {
                            if (site.type == 3) {
                                Spider spider = MemorySandboxRegistry.getOrCreateSpider(WmServerManager.app(), site);
                                if (spider == null) return errorJson(500, "无法实例化爬虫类", null);
                                if (params.containsKey("wd")) return safeJson(spider.searchContent(params.get("wd"), false));
                                if (params.containsKey("ids")) {
                                    String ids = params.get("ids");
                                    if (ids == null || ids.trim().isEmpty()) return errorJson(400, "缺失 ids 参数", null);
                                    return safeJson(spider.detailContent(Arrays.asList(ids.split(","))));
                                }
                                if (params.containsKey("play")) return safeJson(spider.playerContent(params.getOrDefault("flag", ""), params.get("play"), new ArrayList<String>()));
                                if (params.containsKey("t")) return safeJson(spider.categoryContent(params.get("t"), params.getOrDefault("pg", "1"), false, filterExtras(params)));
                                return safeJson(spider.homeContent(true));
                            }
                            if (site.api == null || site.api.trim().isEmpty()) return errorJson(500, "该源的 api 地址为空，无法进行代理转发", null);
                            return MemorySandboxRegistry.proxyRemoteRequest(site.api, site.ext, params);
                        }
                    });
                } catch (Exception e) {
                    String msg = String.valueOf(e.getMessage());
                    if (msg.contains("正忙") || msg.contains("等待超时")) return errorJson(408, "该源请求排队超时", e);
                    return errorJson(500, "沙盒路由异常", e);
                }
            }

            return errorJson(400, "未定义指令", null);
        }
    }
// ==================== 抽象基类：API 穿透执行引擎 ====================
    public abstract static class SpiderInvokerBase {
        public volatile Object cachedApiConfig;

        public final Map<String, Object> isolatedSandboxMap = new ConcurrentHashMap<>();
        public final Map<String, JSONObject> sandboxRawJsonMap = new ConcurrentHashMap<>();
        public final Map<String, Object> sandboxSpiderMap = new ConcurrentHashMap<>();

        /**
         * 统一给 spider 注入 ext：从 siteInstance 读 getExt()，再调用 spider.init(context, ext)。
         */
        protected void initSpiderWithExt(Object siteInstance, Object spiderInstance) {
            if (spiderInstance == null) return;
            String extStr = "";
            if (siteInstance != null) {
                try {
                    Method getExtMethod = siteInstance.getClass().getDeclaredMethod("getExt");
                    getExtMethod.setAccessible(true);
                    Object v = getExtMethod.invoke(siteInstance);
                    if (v != null) extStr = v.toString();
                } catch (Throwable ignored) {}
            }
            Context ctx = null;
            try { ctx = WmServerManager.app(); } catch (Throwable ignored) {}
            if (ctx == null) return;

            try {
                for (Method m : spiderInstance.getClass().getMethods()) {
                    if (m.getName().equals("init") && m.getParameterTypes().length == 2) {
                        m.setAccessible(true);
                        m.invoke(spiderInstance, ctx, extStr);
                        break;
                    }
                }
            } catch (Throwable ignored) {}
        }

        protected String formatLocalUrlToFile(String path) {
            if (path == null) return "";
            String p = path;
            p = p.replaceFirst("file:///?", "");
            if (p.startsWith("storage/emulated/0/")) p = p.replaceFirst("storage/emulated/0/", "");
            if (p.startsWith("/")) p = p.substring(1);
            if (!p.startsWith("lz/")) p = "lz/" + p;

            if (!p.endsWith(".json") && !p.endsWith(".txt") && !p.endsWith(".py") && !p.endsWith(".js") && !p.contains(".")) {
                p += ".json";
            }
            return "file:///storage/emulated/0/" + p;
        }

        protected String getBaseUrlFromPayload(String payload) {
            String str = payload.trim();
            if (str.startsWith("{") || str.startsWith("[")) {
                return "file:///storage/emulated/0/lz/";
            }
            if (str.startsWith("http://") || str.startsWith("https://")) {
                return str;
            }
            return formatLocalUrlToFile(str);
        }

        protected String resolveAbsoluteUrl(String baseUrl, String target) {
            if (baseUrl == null || baseUrl.isEmpty()) return target;
            try {
                java.net.URL base = new java.net.URL(baseUrl);
                String result = new java.net.URL(base, target).toString();

                if (result.startsWith("file:")) {
                    return URLDecoder.decode(result, "UTF-8");
                }
                else if (result.startsWith("http:") || result.startsWith("https:")) {
                    java.net.URL u = new java.net.URL(result);
                    return new java.net.URI(u.getProtocol(), u.getUserInfo(), u.getHost(), u.getPort(), u.getPath(), u.getQuery(), u.getRef()).toASCIIString();
                }
                return result;
            } catch (Exception e) {
                return target;
            }
        }

        protected void fixRelativePaths(JSONObject siteObj, String baseUrl) {
            try {
                String api = siteObj.optString("api", "");
                if (!api.isEmpty() && !api.startsWith("csp_")) {
                    if (api.startsWith("file://") || api.startsWith("/")) {
                        siteObj.put("api", URLDecoder.decode(formatLocalUrlToFile(api), "UTF-8"));
                    } else {
                        siteObj.put("api", resolveAbsoluteUrl(baseUrl, api));
                    }
                }

                String ext = siteObj.optString("ext", "");
                if (!ext.isEmpty() && !ext.startsWith("{") && !ext.startsWith("[")) {
                    boolean isRelativeUrl = ext.startsWith("./") || ext.startsWith("../") || ext.endsWith(".json") || ext.endsWith(".txt") || ext.endsWith(".py") || ext.endsWith(".js");

                    if (ext.startsWith("file://") || ext.startsWith("/")) {
                        siteObj.put("ext", URLDecoder.decode(formatLocalUrlToFile(ext), "UTF-8"));
                    } else if (isRelativeUrl && !ext.startsWith("csp_")) {
                        siteObj.put("ext", resolveAbsoluteUrl(baseUrl, ext));
                    }
                }
            } catch (Exception ignored) {}
        }

        public String resolvePayload(String payload) throws Exception {
            String str = payload.trim();
            if (str.startsWith("{") || str.startsWith("[")) return str;

            if (str.startsWith("http://") || str.startsWith("https://")) {
                OkHttpClient client = new OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build();
                Request request = new Request.Builder().url(str).build();
                try (Response response = client.newCall(request).execute()) {
                    if (!response.isSuccessful()) throw new Exception("网络请求失败: HTTP " + response.code());
                    ResponseBody body = response.body();
                    if (body == null) throw new Exception("网络请求返回空内容");
                    return body.string();
                }
            }

            String fileUri = formatLocalUrlToFile(str);
            String path = URLDecoder.decode(fileUri.replaceFirst("file:///?", "/"), "UTF-8");
            File file = new File(path);

            if (!file.exists()) throw new Exception("物理文件不存在: " + file.getAbsolutePath());
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        }

        public abstract String loadIsolatedConfig(String payload) throws Exception;

        public String getSandboxListJson() {
            JSONArray arr = new JSONArray();
            for (JSONObject obj : sandboxRawJsonMap.values()) arr.put(obj);
            JSONObject res = new JSONObject();
            try { res.put("code", 200); res.put("msg", "沙盒独立源获取成功"); res.put("total", sandboxRawJsonMap.size()); res.put("sites", arr); } catch(Exception ignored){}
            return res.toString();
        }

        protected JSONObject buildOriginalProbeData(Object apiConfig) {
            JSONObject configInfo = new JSONObject(); if (apiConfig == null) return configInfo;
            try {
                Class<?> apiClass = apiConfig.getClass(); configInfo.put("class", apiClass.getName());
                JSONArray methodsArray = new JSONArray();
                for (Method m : apiClass.getDeclaredMethods()) {
                    JSONObject methodObj = new JSONObject(); methodObj.put("name", m.getName()); methodObj.put("returnType", m.getReturnType().getName());
                    JSONArray paramTypes = new JSONArray(); for (Class<?> pt : m.getParameterTypes()) paramTypes.put(pt.getName());
                    methodObj.put("parameterTypes", paramTypes); methodObj.put("modifiers", Modifier.toString(m.getModifiers())); methodsArray.put(methodObj);
                }
                configInfo.put("methods", methodsArray);
                JSONArray fieldsArray = new JSONArray();
                for (Field f : apiClass.getDeclaredFields()) { f.setAccessible(true); try { Object val = f.get(apiConfig); fieldsArray.put(f.getType().getName() + " " + f.getName() + " = " + (val == null ? "null" : val.toString())); } catch (Exception e) { fieldsArray.put(f.getType().getName() + " " + f.getName() + " = [error]"); } }
                configInfo.put("fields", fieldsArray);
            } catch (Exception ignored) {}
            return configInfo;
        }

        protected JSONArray buildSitesJsonArray(List<?> targetSiteList) {
            JSONArray jsonArray = new JSONArray(); if (targetSiteList == null) return jsonArray;
            for (Object site : targetSiteList) {
                Class<?> siteClass = site.getClass(); JSONObject obj = new JSONObject();
                for (Field f : siteClass.getDeclaredFields()) { f.setAccessible(true); try { String fName = f.getName(); Object val = f.get(site); if (val != null) obj.put(fName, val.toString()); } catch (Throwable ignored) {} }
                String[] standardMethods = {"getKey", "getName", "getApi", "getExt", "getType", "getPlayUrl", "getSearchable", "getQuickSearch"};
                for (String mName : standardMethods) {
                    try {
                        Method m = siteClass.getDeclaredMethod(mName); m.setAccessible(true); Object val = m.invoke(site); String propName = mName.substring(3).toLowerCase();
                        if (val != null) {
                            if (propName.equals("type") || propName.equals("searchable") || propName.equals("quicksearch")) {
                                if (val instanceof Number) obj.put(propName, ((Number) val).intValue()); else if (val instanceof String) { try { obj.put(propName, Integer.parseInt((String) val)); } catch (Exception e) { obj.put(propName, val); } } else obj.put(propName, val);
                            } else obj.put(propName, val);
                        }
                    } catch (Throwable ignored) {}
                }
                jsonArray.put(obj);
            }
            return jsonArray;
        }

        private static volatile OkHttpClient sharedHttp;

        private static OkHttpClient httpClient() {
            OkHttpClient client = sharedHttp;
            if (client != null) return client;
            synchronized (SpiderInvokerBase.class) {
                if (sharedHttp == null) {
                    sharedHttp = new OkHttpClient.Builder()
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .readTimeout(20, TimeUnit.SECONDS)
                            .build();
                }
                return sharedHttp;
            }
        }

        public interface Task {
            String call() throws Exception;
        }

        private final Map<String, ReentrantLock> siteLocks = new ConcurrentHashMap<>();

        private ReentrantLock lockFor(String key) {
            ReentrantLock lock = siteLocks.get(key);
            if (lock != null) return lock;
            ReentrantLock created = new ReentrantLock();
            ReentrantLock prev = siteLocks.putIfAbsent(key, created);
            return prev != null ? prev : created;
        }

        /** 同一个源串行执行（search/detail/play 不会互相踩），不同源仍然并行。 */
        public String serialized(String siteKey, long timeoutMs, Task task) throws Exception {
            if (task == null) throw new Exception("任务为空");
            ReentrantLock lock = lockFor(siteKey == null ? "" : siteKey);
            boolean acquired;
            try {
                acquired = lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new Exception("请求被中断");
            }
            if (!acquired) throw new Exception("该源正忙（等待超过 " + (timeoutMs / 1000) + " 秒），请重试");
            try {
                return task.call();
            } finally {
                lock.unlock();
            }
        }

        public String proxyRemoteRequest(String apiUrl, String extUrl, Map<String, String> params) throws Exception {
            if (apiUrl == null || apiUrl.trim().isEmpty()) throw new Exception("该源的 api 地址为空");

            StringBuilder url = new StringBuilder(apiUrl.trim());
            List<String> pieces = new ArrayList<>();

            if (params != null) {
                if (params.containsKey("wd")) {
                    pieces.add("wd=" + encParam(params.get("wd")));
                } else if (params.containsKey("ids")) {
                    pieces.add("ids=" + encParam(params.get("ids")));
                } else if (params.containsKey("play")) {
                    pieces.add("play=" + encParam(params.get("play")));
                    if (params.containsKey("flag")) pieces.add("flag=" + encParam(params.get("flag")));
                } else if (params.containsKey("t")) {
                    pieces.add("t=" + encParam(params.get("t")));
                    String pg = params.get("pg");
                    pieces.add("pg=" + encParam(pg == null || pg.trim().isEmpty() ? "1" : pg));
                    for (Map.Entry<String, String> e : params.entrySet()) {
                        String k = e.getKey();
                        if (isLocalParam(k)) continue;
                        pieces.add(encParam(k) + "=" + encParam(e.getValue()));
                    }
                }
            }

            if (extUrl != null && !extUrl.trim().isEmpty() && !extUrl.startsWith("{")) {
                pieces.add("extend=" + encParam(extUrl));
            }

            if (!pieces.isEmpty()) {
                char last = url.charAt(url.length() - 1);
                if (last != '?' && last != '&') url.append(url.indexOf("?") >= 0 ? '&' : '?');
                for (int i = 0; i < pieces.size(); i++) {
                    if (i > 0) url.append('&');
                    url.append(pieces.get(i));
                }
            }

            Request request = new Request.Builder().url(url.toString()).build();
            try (Response response = httpClient().newCall(request).execute()) {
                if (!response.isSuccessful()) throw new Exception("远端服务 HTTP 异常: " + response.code());
                ResponseBody body = response.body();
                return body != null ? body.string() : "{\"code\":500,\"msg\":\"远端返回空内容\"}";
            }
        }

        private static boolean isLocalParam(String k) {
            return "site".equals(k) || "t".equals(k) || "pg".equals(k) || "wd".equals(k)
                    || "ids".equals(k) || "play".equals(k) || "flag".equals(k)
                    || "log".equals(k) || "lines".equals(k) || "clear_log".equals(k)
                    || "verbose".equals(k) || "ping".equals(k) || "extend".equals(k)
                    || "sites".equals(k) || "inject".equals(k) || "overwrite".equals(k)
                    || "probe".equals(k) || "export_jar".equals(k) || "set_home".equals(k)
                    || "push_config".equals(k) || "load_sandbox".equals(k) || "__body__".equals(k)
                    || "proxy".equals(k) || "url".equals(k) || "header".equals(k) || "headers".equals(k);
        }

        private static String encParam(String v) {
            try {
                return URLEncoder.encode(v == null ? "" : v, "UTF-8");
            } catch (Exception e) {
                return v == null ? "" : v;
            }
        }

        protected String invokeSpiderMethod(Object spiderInstance, String methodName, Class<?>[] paramTypes, Object[] args) throws Exception {
            if (spiderInstance == null) throw new Exception("爬虫实例为空: " + methodName);

            List<Method> sameName = new ArrayList<>();
            for (Method m : spiderInstance.getClass().getMethods()) {
                if (m.getName().equals(methodName) && m.getParameterTypes().length == paramTypes.length) sameName.add(m);
            }
            if (sameName.isEmpty()) {
                for (Class<?> iface : spiderInstance.getClass().getInterfaces()) {
                    for (Method m : iface.getMethods()) {
                        if (m.getName().equals(methodName) && m.getParameterTypes().length == paramTypes.length) sameName.add(m);
                    }
                }
            }
            if (sameName.isEmpty()) throw new Exception("未能找到爬虫方法: " + methodName);

            Method target = null;
            int bestScore = -1;
            for (Method m : sameName) {
                int score = matchScore(m.getParameterTypes(), paramTypes);
                if (score > bestScore) {
                    bestScore = score;
                    target = m;
                }
            }
            if (target == null || bestScore < 0) target = sameName.get(0);

            target.setAccessible(true);
            try {
                Object result = target.invoke(spiderInstance, args);
                return result == null ? null : String.valueOf(result);
            } catch (InvocationTargetException ite) {
                Throwable root = rootCause(ite);
                throw new Exception(methodName + " 执行失败: " + (root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage()), root);
            }
        }

        private static int matchScore(Class<?>[] actual, Class<?>[] expected) {
            if (actual.length != expected.length) return -1;
            int score = 0;
            for (int i = 0; i < actual.length; i++) {
                Class<?> a = wrap(actual[i]);
                Class<?> e = wrap(expected[i]);
                if (a == e) score += 3;
                else if (a.isAssignableFrom(e)) score += 2;
                else if (e.isAssignableFrom(a)) score += 1;
                else return -1;
            }
            return score;
        }

        public String invokeHome(Object spiderInstance) throws Exception {
            return invokeSpiderMethod(spiderInstance, "homeContent", new Class[]{boolean.class}, new Object[]{true});
        }

        public String invokeCategory(Object spiderInstance, String tid, String pg) throws Exception {
            return invokeCategory(spiderInstance, tid, pg, new HashMap<String, String>());
        }

        public String invokeCategory(Object spiderInstance, String tid, String pg, HashMap<String, String> extend) throws Exception {
            return invokeSpiderMethod(spiderInstance, "categoryContent",
                    new Class[]{String.class, String.class, boolean.class, HashMap.class},
                    new Object[]{tid, pg, false, extend == null ? new HashMap<String, String>() : extend});
        }

        public String invokeDetail(Object spiderInstance, String id) throws Exception {
            List<String> ids = (id == null || id.trim().isEmpty())
                    ? new ArrayList<String>()
                    : Arrays.asList(id.split(","));
            return invokeSpiderMethod(spiderInstance, "detailContent", new Class[]{List.class}, new Object[]{ids});
        }

        public String invokeSearch(Object spiderInstance, String keyword) throws Exception {
            return invokeSpiderMethod(spiderInstance, "searchContent", new Class[]{String.class, boolean.class}, new Object[]{keyword, false});
        }

        public String invokePlayer(Object spiderInstance, String flag, String id) throws Exception {
            return invokeSpiderMethod(spiderInstance, "playerContent", new Class[]{String.class, String.class, List.class}, new Object[]{flag, id, new ArrayList<String>()});
        }

        private static Class<?> wrap(Class<?> c) {
            if (c == null || !c.isPrimitive()) return c;
            if (c == boolean.class) return Boolean.class;
            if (c == int.class) return Integer.class;
            if (c == long.class) return Long.class;
            if (c == double.class) return Double.class;
            if (c == float.class) return Float.class;
            if (c == short.class) return Short.class;
            if (c == byte.class) return Byte.class;
            if (c == char.class) return Character.class;
            return c;
        }

        public abstract String getSiteListJson() throws Exception;
        public abstract String setHomeSite(String siteKey) throws Exception;
        public abstract Object getSiteObject(String siteKey) throws Exception;
        public abstract Object getSpiderByReflection(String siteKey, boolean isSandbox) throws Exception;
        public abstract String overwriteSites(String payload) throws Exception;
        public abstract String injectSite(String payload) throws Exception;
        public abstract String runProbe() throws Exception;
    }





    // ==================== WebMonkey 执行器 ====================
    // fix63：原版的 TvSpiderInvoker / NonTvSpiderInvoker 都是往 TVBox 宿主里
    // 反射（ApiConfig / com.fongmi.android.tv.bean.Site / Site 数据库），
    // WebMonkey 不是 TVBox 宿主，那两条路在这里永远走不通（getSiteListJson
    // 恒回 {"code":500,"msg":"列表为空"}）。所以不搬它们，改成这个直接读
    // WebMonkey 自己运行时（SpiderHelper.getApi() 的共用 SiteApi，换线路时
    // applyLine 会重建，读到的永远是当前线路）的执行器。
    public static class WmSpiderInvoker extends SpiderInvokerBase {
        private final Map<String, Object> hostSpiderMap = new ConcurrentHashMap<>();

        private SiteApi sharedApi() {
            try {
                Context ctx = WmServerManager.app();
                if (ctx == null) return null;
                return SpiderHelper.getApi(ctx);
            } catch (Throwable t) {
                GatewayLog.log("[WmSpiderInvoker] 取共用 SiteApi 失败: " + rootCause(t));
                return null;
            }
        }

        private List<Site> currentSites() {
            SiteApi api = sharedApi();
            if (api == null || api.getConfig() == null) return null;
            return api.getConfig().getSites();
        }

        private static String sitesJson(List<Site> sites) {
            JSONObject res = new JSONObject();
            try {
                JSONArray arr = new JSONArray();
                if (sites != null) {
                    for (Site s : sites) {
                        JSONObject o = new JSONObject();
                        o.put("key", s.getKey());
                        o.put("name", s.getName());
                        o.put("type", s.getType());
                        o.put("api", s.getApi());
                        o.put("ext", s.getExt());
                        o.put("searchable", s.getSearchable());
                        o.put("quickSearch", s.getQuickSearch());
                        o.put("filterable", s.getFilterable());
                        arr.put(o);
                    }
                }
                res.put("code", 200);
                res.put("msg", "数据获取成功！");
                res.put("total", arr.length());
                res.put("sites", arr);
            } catch (Exception ignored) {}
            return res.toString();
        }

        @Override
        public String getSiteListJson() throws Exception {
            List<Site> list = currentSites();
            if (list == null || list.isEmpty()) {
                JSONObject o = new JSONObject();
                try { o.put("code", 500); o.put("msg", "列表为空"); } catch (Exception ignored) {}
                return o.toString();
            }
            return sitesJson(list);
        }

        @Override
        public Object getSiteObject(String siteKey) throws Exception {
            SiteApi api = sharedApi();
            Site site = api == null || api.getConfig() == null ? null : api.getConfig().getSite(siteKey);
            if (site == null) throw new Exception("未找到源: " + siteKey);
            return site;
        }

        @Override
        public Object getSpiderByReflection(String siteKey, boolean isSandbox) throws Exception {
            if (!isSandbox && hostSpiderMap.containsKey(siteKey)) {
                return hostSpiderMap.get(siteKey);
            }
            Object siteInstance = isSandbox ? isolatedSandboxMap.get(siteKey) : getSiteObject(siteKey);
            if (siteInstance == null) throw new Exception("未找到源: " + siteKey);
            Site site = (Site) siteInstance;
            // 沙盒源优先走沙盒自己的 jar（MemorySandboxRegistry，18088 的 ?load_config
            // 载进来的）；沙盒里没有才走当前线路的共用 SiteApi（jar/py/js 都由它管，
            // 含 fix62 的远程 jar 下载和 fix63 的 Guard 初始化）。
            Object spider = null;
            if (isSandbox) {
                try {
                    MemorySandboxRegistry.SandboxSite sb = MemorySandboxRegistry.getSite(siteKey);
                    if (sb != null) spider = MemorySandboxRegistry.getOrCreateSpider(WmServerManager.app(), sb);
                } catch (Throwable t) {
                    GatewayLog.log("[WmSpiderInvoker] 沙盒实例化失败 " + siteKey + ": " + rootCause(t));
                }
            }
            if (spider == null) {
                SiteApi api = sharedApi();
                if (api == null) throw new Exception("共用 SiteApi 未就绪");
                spider = api.getSpider(site);
            }
            if (spider == null) throw new Exception("提取失败");
            initSpiderWithExt(siteInstance, spider);
            if (isSandbox) sandboxSpiderMap.put(siteKey, spider);
            else hostSpiderMap.put(siteKey, spider);
            return spider;
        }

        @Override
        public String setHomeSite(String siteKey) throws Exception {
            JSONObject o = new JSONObject();
            try { o.put("code", 200); o.put("msg", "WebMonkey 不支持通过 API 切换首页源（请在影视界面选源）"); } catch (Exception ignored) {}
            return o.toString();
        }

        @Override
        public String overwriteSites(String payload) throws Exception {
            hostSpiderMap.clear();
            JSONObject o = new JSONObject();
            try { o.put("code", 500); o.put("msg", "WebMonkey 不支持通过 API 全量覆盖源（请改 lines.json 后在浏览器菜单里选线路）"); } catch (Exception ignored) {}
            return o.toString();
        }

        @Override
        public String injectSite(String payload) throws Exception {
            JSONObject o = new JSONObject();
            try { o.put("code", 500); o.put("msg", "WebMonkey 不支持通过 API 注入源（请改 lines.json 后在浏览器菜单里选线路）"); } catch (Exception ignored) {}
            return o.toString();
        }

        @Override
        public String runProbe() throws Exception {
            List<Site> list = currentSites();
            JSONObject result = new JSONObject();
            result.put("code", 200);
            result.put("msg", "WmSpiderInvoker 探针执行成功");
            result.put("engine", "WebMonkey");
            result.put("total", list == null ? 0 : list.size());
            JSONArray arr = new JSONArray();
            if (list != null) {
                for (Site s : list) {
                    JSONObject o = new JSONObject();
                    o.put("key", s.getKey());
                    o.put("name", s.getName());
                    arr.put(o);
                }
            }
            result.put("sites", arr);
            return result.toString();
        }

        // fix63：原版基类的 loadIsolatedConfig 是往 fongmi 的 Site 类里反射
        //（Class.forName("com.fongmi.android.tv.bean.Site") + Gson），WebMonkey
        // 没有 fongmi 的 Site 类，所以基类方法改成 abstract，这里用 WebMonkey
        // 自己的 Site 实现：解析出来的源只进内存沙盒（isolatedSandboxMap），
        // 不写盘、不改 lines.json；沙盒源调的时候走 getSpiderByReflection。
        @Override
        public String loadIsolatedConfig(String payload) throws Exception {
            String jsonContent = resolvePayload(payload);
            String baseUrl = getBaseUrlFromPayload(payload);
            JSONObject root = new JSONObject(jsonContent);
            JSONArray sitesArray = root.getJSONArray("sites");
            int count = 0;
            for (int i = 0; i < sitesArray.length(); i++) {
                try {
                    JSONObject siteObj = sitesArray.getJSONObject(i);
                    fixRelativePaths(siteObj, baseUrl);
                    String key = siteObj.optString("key", "");
                    if (key.isEmpty()) continue;
                    String ext = siteObj.optString("ext", "");
                    // Site(key,name,type,api,extJson) 里 ext 是走 Gson 解析的：
                    // 裸路径/裸 URL 不是合法 JSON，直接传会被吞掉（ext 变空），
                    // 所以非 JSON 的 ext 先包一层引号当 JSON 字符串传。
                    String extJson = ext;
                    if (!ext.isEmpty() && !ext.startsWith("{") && !ext.startsWith("[") && !ext.startsWith("\"")) {
                        extJson = "\"" + ext.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
                    }
                    Site site = new Site(key, siteObj.optString("name", key),
                            siteObj.optInt("type", 0), siteObj.optString("api", ""), extJson);
                    isolatedSandboxMap.put(key, site);
                    sandboxRawJsonMap.put(key, siteObj);
                    count++;
                } catch (Exception ignored) {}
            }
            JSONObject o = new JSONObject();
            try { o.put("code", 200); o.put("msg", "沙盒独立配置载入成功！无痕植入内存。"); o.put("isolated_count", count); } catch (Exception ignored) {}
            return o.toString();
        }
    }

    // ==================== 内存虚拟化沙盒配置中心 ====================
    public static class MemorySandboxRegistry {
        private static final Map<String, SandboxSite> sitesMap = new ConcurrentHashMap<>();
        private static final Map<String, Spider> spiderCache = new ConcurrentHashMap<>();
        private static final Map<String, ReentrantLock> SITE_LOCKS = new ConcurrentHashMap<>();
        private static final Object LOAD_LOCK = new Object();
        private static final Object LOAD_ACTION_LOCK = new Object();
        private static final long JAR_TTL_MS = 24L * 60 * 60 * 1000;

        private static volatile DexClassLoader sandboxClassLoader = null;
        private static volatile String lastError = "";
        private static volatile long lastLoadAt = 0;

        public interface Task {
            String call() throws Exception;
        }

        public static class SandboxSite {
            public String key;
            public String name;
            public int type;
            public String api;
            public String ext;
            public String playUrl;

            public SandboxSite(JSONObject obj) {
                this.key = obj.optString("key", "");
                this.name = obj.optString("name", "");
                this.type = obj.optInt("type", 0);
                this.api = obj.optString("api", "");
                this.ext = obj.optString("ext", "");
                this.playUrl = obj.optString("playUrl", "");
            }

            public JSONObject toJsonObject() {
                JSONObject obj = new JSONObject();
                try {
                    obj.put("key", key);
                    obj.put("name", name);
                    obj.put("type", type);
                    obj.put("api", api);
                    obj.put("ext", ext);
                    obj.put("playUrl", playUrl);
                } catch (Exception ignored) {}
                return obj;
            }
        }

        public static int getSitesCount() { return sitesMap.size(); }

        public static SandboxSite getSite(String key) { return key == null ? null : sitesMap.get(key); }

        public static String getLastError() { return lastError; }

        public static long getLastLoadAt() { return lastLoadAt; }

        public static boolean hasSpiderJar() { return sandboxClassLoader != null; }

        private static ReentrantLock lockFor(String key) {
            ReentrantLock lock = SITE_LOCKS.get(key);
            if (lock != null) return lock;
            ReentrantLock created = new ReentrantLock();
            ReentrantLock prev = SITE_LOCKS.putIfAbsent(key, created);
            return prev != null ? prev : created;
        }

        /** 同一个源串行执行；不同源互不影响。超时抛异常，由网关转成 408。 */
        public static String serialized(String siteKey, long timeoutMs, Task task) throws Exception {
            if (task == null) throw new Exception("任务为空");
            ReentrantLock lock = lockFor(siteKey == null ? "" : siteKey);
            boolean acquired = false;
            try {
                acquired = lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new Exception("请求被中断");
            }
            if (!acquired) throw new Exception("该源正忙（等待超过 " + (timeoutMs / 1000) + " 秒），请重试");
            try {
                return task.call();
            } finally {
                lock.unlock();
            }
        }

        public static void clearAll() {
            synchronized (LOAD_ACTION_LOCK) {
                clearAllLocked();
            }
        }

        private static void clearAllLocked() {
            synchronized (LOAD_LOCK) {
                for (Spider spider : spiderCache.values()) {
                    try { spider.destroy(); } catch (Throwable ignored) {}
                }
                spiderCache.clear();
                sitesMap.clear();
                sandboxClassLoader = null;
                lastError = "";
                lastLoadAt = 0;
            }
            clearDir(new File(safeFilesDir(), "sandbox_cache"));
            clearDir(safeDir("sandbox_dex"));
            resetHostSpiderPointer();
            GatewayLog.log("[sandbox] 已清空沙盒与 jar 缓存");
        }

        private static File safeFilesDir() {
            try {
                Context ctx = WmServerManager.app();
                return ctx == null ? new File("/data/local/tmp") : ctx.getFilesDir();
            } catch (Throwable t) {
                return new File("/data/local/tmp");
            }
        }

        private static File safeDir(String name) {
            try {
                Context ctx = WmServerManager.app();
                return ctx == null ? new File("/data/local/tmp/" + name) : ctx.getDir(name, Context.MODE_PRIVATE);
            } catch (Throwable t) {
                return new File("/data/local/tmp/" + name);
            }
        }

        private static void clearDir(File dir) {
            if (dir == null || !dir.exists() || !dir.isDirectory()) return;
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                try {
                    if (f.isDirectory()) clearDir(f);
                    else f.delete();
                } catch (Throwable ignored) {}
            }
        }

        private static void resetHostSpiderPointer() {
            try {
                Context ctx = WmServerManager.app();
                SjblHostAppReflector.ensureCached(ctx);
                Object apiConfig = SjblHostAppReflector.getApiConfig();
                if (apiConfig == null) return;
                for (Field f : apiConfig.getClass().getDeclaredFields()) {
                    f.setAccessible(true);
                    if (!f.getType().getName().endsWith(".Config")) continue;
                    Object cfg = f.get(apiConfig);
                    if (cfg == null) continue;
                    for (Field cf : cfg.getClass().getDeclaredFields()) {
                        cf.setAccessible(true);
                        if (!cf.getName().equalsIgnoreCase("spider")) continue;
                        Object v = null;
                        try { v = cf.get(cfg); } catch (Throwable ignored) {}
                        if (v != null && v.toString().contains("sandbox_cache")) {
                            try { cf.set(cfg, ""); } catch (Throwable ignored) {}
                        }
                    }
                }
            } catch (Throwable t) {
                GatewayLog.log("[sandbox] 清理宿主 spider 指针失败: " + rootCause(t));
            }
        }

        public static String getSitesJsonString() {
            JSONObject res = new JSONObject();
            try {
                res.put("code", 200);
                res.put("msg", "沙盒源列表");
                res.put("total", sitesMap.size());
                JSONArray arr = new JSONArray();
                for (SandboxSite s : sitesMap.values()) arr.put(s.toJsonObject());
                res.put("sites", arr);
                res.put("spider_jar", sandboxClassLoader != null ? "已加载" : "无");
                res.put("last_load_at", lastLoadAt);
            } catch (Exception ignored) {}
            return res.toString();
        }

        public static void loadConfig(Context context, String payload) throws Exception {
            try {
                synchronized (LOAD_ACTION_LOCK) {
                    doLoadConfig(context, payload);
                }
                lastError = "";
            } catch (Exception e) {
                lastError = String.valueOf(rootCause(e).getMessage());
                GatewayLog.log("[sandbox] 载入失败（保留原沙盒）: " + lastError);
                throw e;
            }
        }

        private static void doLoadConfig(Context context, String payload) throws Exception {
            if (payload == null || payload.trim().isEmpty()) throw new Exception("配置内容为空");

            String jsonContent = resolvePayload(context, payload);
            if (jsonContent == null || jsonContent.trim().isEmpty()) throw new Exception("配置内容为空: " + payload);

            JSONObject root = new JSONObject(jsonContent);
            JSONArray sitesArray = root.optJSONArray("sites");
            if (sitesArray == null) throw new Exception("非法配置：未包含 sites 数据节点");

            String baseUrl = getBaseUrlFromPayload(payload);
            Map<String, SandboxSite> staging = new LinkedHashMap<>();
            for (int i = 0; i < sitesArray.length(); i++) {
                try {
                    JSONObject siteObj = sitesArray.getJSONObject(i);
                    fixRelativePaths(siteObj, baseUrl);
                    SandboxSite site = new SandboxSite(siteObj);
                    if (!site.key.isEmpty()) staging.put(site.key, site);
                } catch (Exception e) {
                    GatewayLog.log("[sandbox] 跳过非法源 #" + i + ": " + e);
                }
            }
            if (staging.isEmpty()) throw new Exception("配置里没有可用源（sites 全部解析失败）");

            String spiderJarUrl = root.optString("spider", "").trim();
            DexClassLoader newLoader = null;
            if (!spiderJarUrl.isEmpty()) {
                if (spiderJarUrl.contains(";")) spiderJarUrl = spiderJarUrl.split(";")[0].trim();
                spiderJarUrl = resolveAbsoluteUrl(baseUrl, spiderJarUrl);
                File jarFile = downloadSpiderJar(context, spiderJarUrl);
                File optimizedDir = context.getDir("sandbox_dex", Context.MODE_PRIVATE);
                newLoader = new DexClassLoader(jarFile.getAbsolutePath(), optimizedDir.getAbsolutePath(), null, context.getClassLoader());
                bootSandboxInit(newLoader, context);
            }

            synchronized (LOAD_LOCK) {
                Map<String, Spider> oldSpiders = new LinkedHashMap<>(spiderCache);
                spiderCache.clear();
                for (Spider s : oldSpiders.values()) {
                    try { s.destroy(); } catch (Throwable ignored) {}
                }
                sitesMap.clear();
                sitesMap.putAll(staging);
                sandboxClassLoader = newLoader;
                lastError = "";
                lastLoadAt = System.currentTimeMillis();
            }

            GatewayLog.log("[sandbox] 载入完成: " + staging.size() + " 个源, spider jar=" + (spiderJarUrl.isEmpty() ? "无" : spiderJarUrl));
            syncSandboxConfigToHostQuietly(context, spiderJarUrl);
        }

        // fix63：原版这里直接调沙盒 jar 里的 Init.init(context)。那个 Init.init
        //（sojar 版）会把 PyServer/JsServer/JarApiServer/SjblApiServer 全拉起来，
        // 和固化进 App 的这几个服务抢端口（8082/8083/18080/18088），还会做一堆
        // 宿主初始化；所以非 Guard jar 不调它，只把 Application 字段设上
        //（jar 里的代码调 Init.context() 时能拿到）。
        // 只有 Guard jar（带 DexNative 的远程精简 jar，见 fix63 的 JarLoader.initGuardJar）
        // 才必须调它的 Init.init——它的 native loader（DexNative.getLoader）只有
        // Init.init 里才建，不调的话之后 new Guard spider 会空指针崩进程。
        // Guard jar 的 Init.init 只设两个字段、不拉服务（fix63 已验证），可以安全调。
        private static void bootSandboxInit(DexClassLoader loader, Context context) {
            try {
                Class<?> initClass = loader.loadClass("com.github.catvod.spider.Init");
                boolean isGuard = false;
                try {
                    loader.loadClass("com.github.catvod.spider.DexNative");
                    isGuard = true;
                } catch (Throwable ignored) {}
                if (isGuard) {
                    Method initMethod = null;
                    for (Method m : initClass.getDeclaredMethods()) {
                        if (m.getName().equals("init") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Context.class) {
                            initMethod = m;
                            break;
                        }
                    }
                    if (initMethod != null) {
                        initMethod.setAccessible(true);
                        initMethod.invoke(null, context);
                        GatewayLog.log("[sandbox] Guard jar Init.init 已调");
                        return;
                    }
                }
                for (Field f : initClass.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType() == android.app.Application.class) {
                        f.setAccessible(true);
                        f.set(null, context.getApplicationContext());
                        break;
                    }
                    if (f.getType() == Context.class) {
                        f.setAccessible(true);
                        f.set(null, context);
                        break;
                    }
                }
            } catch (Throwable t) {
                GatewayLog.log("[sandbox] jar 内 Init 初始化跳过: " + rootCause(t));
            }
        }

        private static final String SP_UI_PREF = "exp_ui_preferences";
        private static final String KEY_HOST_SPIDER_BACKUP = "host_spider_backup";

        private static void syncSandboxConfigToHostQuietly(final Context context, final String spiderJarUrl) {
            WmServerManager.postOnMain(() -> {
                try {
                    SjblHostAppReflector.ensureCached(context);
                    Object apiConfig = SjblHostAppReflector.getApiConfig();
                    if (apiConfig == null) return;

                    for (Field f : apiConfig.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        if (!f.getType().getName().endsWith(".Config")) continue;
                        Object configObj = null;
                        try { configObj = f.get(apiConfig); } catch (Throwable ignored) {}
                        if (configObj == null) continue;
                        for (Field cf : configObj.getClass().getDeclaredFields()) {
                            cf.setAccessible(true);
                            if (!cf.getName().equalsIgnoreCase("spider")) continue;
                            try {
                                Object currentVal = cf.get(configObj);
                                String currentStr = currentVal == null ? "" : currentVal.toString();
                                if (!currentStr.contains("sandbox_cache")) {
                                    SharedPreferences sp = context.getSharedPreferences(SP_UI_PREF, Context.MODE_PRIVATE);
                                    String existing = sp.getString(KEY_HOST_SPIDER_BACKUP, "");
                                    if (existing == null || existing.isEmpty()) {
                                        sp.edit().putString(KEY_HOST_SPIDER_BACKUP, currentStr).apply();
                                    }
                                }
                            } catch (Throwable ignored) {}
                            try { cf.set(configObj, spiderJarUrl); } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable t) {
                    GatewayLog.log("[sandbox] 同步宿主 spider 指针失败: " + rootCause(t));
                }
            });
        }

        public static Spider getOrCreateSpider(Context context, SandboxSite site) throws Exception {
            if (site == null) throw new Exception("源为空");
            Spider cached = spiderCache.get(site.key);
            if (cached != null) return cached;

            ReentrantLock lock = lockFor("create:" + site.key);
            boolean acquired = false;
            try {
                acquired = lock.tryLock(60, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new Exception("请求被中断");
            }
            if (!acquired) throw new Exception("该源正在初始化，等待超时: " + site.key);

            try {
                cached = spiderCache.get(site.key);
                if (cached != null) return cached;

                Spider spider = instantiate(context, site);
                if (spider == null) throw new Exception("无法实例化该类: " + site.api);
                spiderCache.put(site.key, spider);
                GatewayLog.log("[sandbox] 实例化源 " + site.key + " -> " + site.api);
                return spider;
            } finally {
                lock.unlock();
            }
        }

        private static Spider instantiate(Context context, SandboxSite site) {
            String className = site.api.startsWith("csp_") ? "com.github.catvod.spider." + site.api.substring(4) : site.api;

            if (sandboxClassLoader != null) {
                try {
                    Class<?> clazz = sandboxClassLoader.loadClass(className);
                    Spider spider = (Spider) clazz.newInstance();
                    spider.init(context, site.ext != null ? site.ext : "");
                    return spider;
                } catch (Throwable t) {
                    GatewayLog.log("[sandbox] jar 内实例化失败 " + className + ": " + rootCause(t));
                }
            }

            try {
                Class<?> clazz = context.getClassLoader().loadClass(className);
                Spider spider = (Spider) clazz.newInstance();
                spider.init(context, site.ext != null ? site.ext : "");
                return spider;
            } catch (Throwable t) {
                GatewayLog.log("[sandbox] 宿主内实例化失败 " + className + ": " + rootCause(t));
            }

            try {
                Object hostSpider = SjblHostAppReflector.getSpider(site.key);
                if (hostSpider instanceof Spider) {
                    Spider spider = (Spider) hostSpider;
                    try { spider.init(context, site.ext != null ? site.ext : ""); } catch (Throwable ignored) {}
                    return spider;
                }
            } catch (Throwable t) {
                GatewayLog.log("[sandbox] 宿主反射取爬虫失败 " + site.key + ": " + rootCause(t));
            }
            return null;
        }

        private static String resolvePayload(Context context, String payload) throws Exception {
            String str = payload.trim();
            if (str.startsWith("{") || str.startsWith("[")) return str;

            if (str.startsWith("http://") || str.startsWith("https://")) {
                return downloadUrlDirectly(str);
            }

            String fileUri = formatLocalUrlToFile(str);
            String path = URLDecoder.decode(fileUri.replaceFirst("file:///?", "/"), "UTF-8");
            File file = new File(path);
            if (!file.exists()) throw new Exception("文件路径不存在: " + file.getAbsolutePath());

            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            return sb.toString();
        }

        private static volatile OkHttpClient sharedClient;

        private static OkHttpClient httpClient() {
            OkHttpClient client = sharedClient;
            if (client != null) return client;
            synchronized (MemorySandboxRegistry.class) {
                if (sharedClient == null) {
                    sharedClient = new OkHttpClient.Builder()
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .readTimeout(20, TimeUnit.SECONDS)
                            .build();
                }
                return sharedClient;
            }
        }

        private static String downloadUrlDirectly(String url) throws Exception {
            Request request = new Request.Builder().url(url).build();
            try (Response response = httpClient().newCall(request).execute()) {
                if (!response.isSuccessful()) throw new Exception("配置下载失败: HTTP " + response.code());
                ResponseBody body = response.body();
                return body == null ? null : body.string();
            }
        }

        private static File downloadSpiderJar(Context context, String jarUrl) throws Exception {
            File outputDir = new File(context.getFilesDir(), "sandbox_cache");
            if (!outputDir.exists() && !outputDir.mkdirs()) throw new Exception("无法创建 jar 缓存目录");

            File cachedFile = new File(outputDir, "spider_" + Math.abs(jarUrl.hashCode()) + ".jar");
            long age = System.currentTimeMillis() - cachedFile.lastModified();
            if (cachedFile.exists() && cachedFile.length() > 0 && age >= 0 && age < JAR_TTL_MS) {
                return cachedFile;
            }

            File partFile = new File(outputDir, cachedFile.getName() + ".part");
            if (partFile.exists()) partFile.delete();

            Request request = new Request.Builder().url(jarUrl).build();
            long total = 0;
            try (Response response = httpClient().newCall(request).execute()) {
                if (!response.isSuccessful()) throw new Exception("下载 spider jar 失败: HTTP " + response.code());
                ResponseBody body = response.body();
                if (body == null) throw new Exception("下载 spider jar 内容为空");
                try (InputStream is = body.byteStream(); FileOutputStream fos = new FileOutputStream(partFile)) {
                    byte[] buf = new byte[16384];
                    int len;
                    while ((len = is.read(buf)) > 0) {
                        fos.write(buf, 0, len);
                        total += len;
                    }
                    fos.flush();
                }
            } catch (Exception e) {
                if (partFile.exists()) partFile.delete();
                throw e;
            }

            if (total <= 0) {
                partFile.delete();
                throw new Exception("下载 spider jar 为空文件");
            }
            if (cachedFile.exists()) cachedFile.delete();
            if (!partFile.renameTo(cachedFile)) {
                try (InputStream is = new FileInputStream(partFile); FileOutputStream fos = new FileOutputStream(cachedFile)) {
                    byte[] buf = new byte[16384];
                    int len;
                    while ((len = is.read(buf)) > 0) fos.write(buf, 0, len);
                } finally {
                    partFile.delete();
                }
            }
            GatewayLog.log("[sandbox] spider jar 已缓存 " + cachedFile.getName() + " (" + total + " 字节)");
            return cachedFile;
        }

        private static String formatLocalUrlToFile(String path) {
            if (path == null) return "";
            String p = path.replaceFirst("file:///?", "");
            if (p.startsWith("storage/emulated/0/")) p = p.replaceFirst("storage/emulated/0/", "");
            if (p.startsWith("/")) p = p.substring(1);
            if (!p.startsWith("lz/")) p = "lz/" + p;
            if (!p.endsWith(".json") && !p.endsWith(".txt") && !p.contains(".")) p += ".json";
            return "file:///storage/emulated/0/" + p;
        }

        private static String getBaseUrlFromPayload(String payload) {
            String str = payload.trim();
            if (str.startsWith("{") || str.startsWith("[")) return "file:///storage/emulated/0/lz/";
            if (str.startsWith("http://") || str.startsWith("https://")) return str;
            return formatLocalUrlToFile(str);
        }

        private static String resolveAbsoluteUrl(String baseUrl, String target) {
            if (baseUrl == null || baseUrl.isEmpty()) return target;
            try {
                java.net.URL base = new java.net.URL(baseUrl);
                String result = new java.net.URL(base, target).toString();
                if (result.startsWith("file:")) return URLDecoder.decode(result, "UTF-8");
                return result;
            } catch (Exception e) {
                return target;
            }
        }

        private static void fixRelativePaths(JSONObject siteObj, String baseUrl) {
            try {
                String api = siteObj.optString("api", "");
                if (!api.isEmpty() && !api.startsWith("csp_")) {
                    if (api.startsWith("file://") || api.startsWith("/")) {
                        siteObj.put("api", URLDecoder.decode(formatLocalUrlToFile(api), "UTF-8"));
                    } else {
                        siteObj.put("api", resolveAbsoluteUrl(baseUrl, api));
                    }
                }

                String ext = siteObj.optString("ext", "");
                if (!ext.isEmpty() && !ext.startsWith("{") && !ext.startsWith("[")) {
                    boolean isRelativeUrl = ext.startsWith("./") || ext.startsWith("../") || ext.endsWith(".json")
                            || ext.endsWith(".txt") || ext.endsWith(".py") || ext.endsWith(".js");
                    if (ext.startsWith("file://") || ext.startsWith("/")) {
                        siteObj.put("ext", URLDecoder.decode(formatLocalUrlToFile(ext), "UTF-8"));
                    } else if (isRelativeUrl && !ext.startsWith("csp_")) {
                        siteObj.put("ext", resolveAbsoluteUrl(baseUrl, ext));
                    }
                }
            } catch (Exception ignored) {}
        }

        public static String proxyRemoteRequest(String apiUrl, String extUrl, Map<?, ?> params) throws Exception {
            if (apiUrl == null || apiUrl.trim().isEmpty()) throw new Exception("该源的 api 地址为空");

            StringBuilder url = new StringBuilder(apiUrl.trim());
            List<String> pieces = new ArrayList<>();

            if (params != null) {
                if (params.containsKey("wd")) {
                    pieces.add("wd=" + enc(str(params.get("wd"))));
                } else if (params.containsKey("ids")) {
                    pieces.add("ids=" + enc(str(params.get("ids"))));
                } else if (params.containsKey("play")) {
                    pieces.add("play=" + enc(str(params.get("play"))));
                    if (params.containsKey("flag")) pieces.add("flag=" + enc(str(params.get("flag"))));
                } else if (params.containsKey("t")) {
                    pieces.add("t=" + enc(str(params.get("t"))));
                    String pg = str(params.get("pg"));
                    pieces.add("pg=" + enc(pg.isEmpty() ? "1" : pg));
                    for (Map.Entry<?, ?> e : params.entrySet()) {
                        String k = String.valueOf(e.getKey());
                        if (isLocalParam(k)) continue;
                        pieces.add(enc(k) + "=" + enc(str(e.getValue())));
                    }
                }
            }

            if (extUrl != null && !extUrl.trim().isEmpty() && !extUrl.startsWith("{")) {
                pieces.add("extend=" + enc(extUrl));
            }

            if (!pieces.isEmpty()) {
                char last = url.charAt(url.length() - 1);
                if (last != '?' && last != '&') url.append(url.indexOf("?") >= 0 ? '&' : '?');
                for (int i = 0; i < pieces.size(); i++) {
                    if (i > 0) url.append('&');
                    url.append(pieces.get(i));
                }
            }

            Request request = new Request.Builder().url(url.toString()).build();
            try (Response response = httpClient().newCall(request).execute()) {
                if (!response.isSuccessful()) throw new Exception("远端返回 HTTP " + response.code());
                ResponseBody body = response.body();
                return body == null ? "{\"code\":500}" : body.string();
            }
        }

        private static boolean isLocalParam(String k) {
            return "site".equals(k) || "t".equals(k) || "pg".equals(k) || "wd".equals(k)
                    || "ids".equals(k) || "play".equals(k) || "flag".equals(k)
                    || "log".equals(k) || "lines".equals(k) || "clear_log".equals(k)
                    || "verbose".equals(k) || "ping".equals(k) || "extend".equals(k)
                    || "load_config".equals(k) || "load_sandbox".equals(k)
                    || "set_home".equals(k) || "sites".equals(k) || "__body__".equals(k)
                    || "proxy".equals(k) || "url".equals(k) || "header".equals(k) || "headers".equals(k);
        }

        private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

        private static String enc(String v) {
            try { return URLEncoder.encode(v, "UTF-8"); } catch (Exception e) { return v; }
        }
    }

    // ==================== 反射辅助类（WebMonkey 桩） ====================
    // fix63：原版 SjblHostAppReflector 是往 TVBox 宿主反射 ApiConfig
    //（ObfuscationRegistry 探到的类），WebMonkey 不是 TVBox 宿主，没有
    // ApiConfig 可反射，所以这里是桩：全部返回 null，调用方（沙盒的
    // resetHostSpiderPointer / syncSandboxConfigToHostQuietly / instantiate
    // 的第三路）都会因 null 而跳过，不影响沙盒本身的 jar 加载和调用。
    // ObfuscationRegistry 因此不用搬。
    public static class SjblHostAppReflector {
        public static volatile Object cachedApiConfig;
        private static volatile String lastError = "WebMonkey 不是 TVBox 宿主，无 ApiConfig 可反射";

        public static void ensureCached(Context context) { }

        public static Object getApiConfig() { return null; }

        public static String getLastError() { return lastError; }

        public static void reset() {
            synchronized (SjblHostAppReflector.class) {
                cachedApiConfig = null;
                lastError = "WebMonkey 不是 TVBox 宿主，无 ApiConfig 可反射";
            }
        }

        public static Object getSiteObject(String siteKey) { return null; }

        public static Object getSpider(String siteKey) { return null; }

        @SuppressWarnings("unchecked")
        public static List<Object> getLiveSiteList() { return null; }
    }
}
