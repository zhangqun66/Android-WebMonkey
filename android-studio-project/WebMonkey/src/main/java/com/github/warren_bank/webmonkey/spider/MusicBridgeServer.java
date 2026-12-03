package com.github.warren_bank.webmonkey.spider;

/*
 * fix51：从用户发的 spider_0_4atf.zip 移植（原 com.github.catvod.spider.MusicBridgeServer，
 * 118 行），改动：
 *   (1) 包名改成宿主 spider 包；
 *   (2) 原版调 GoBridgeHelper.executeFromGo(action, params)，但 zip 里那份
 *       GoBridgeHelper 的 switch 只有 evalWebViewJs / evalDetailWebViewJs /
 *       sniffVideo / openVodUi 四个 case，没有 openMusicPlayer——照抄会回
 *       "error: 未知指令 openMusicPlayer"，桥等于没通。所以这里改成直接分发：
 *       openMusicPlayer -> 静态持有的 MusicUiManager.openMusicPlayer(params)，
 *       未知 action 仍回 error。App.onCreate 里调 init() 登记实例再调 start()。
 * 协议不变（一行一条 JSON，UTF-8，\n 结尾）：
 *   请求: {"action":"openMusicPlayer","params":"{...}"}
 *   响应: {"ok":true,"result":"success"} 或 {"ok":false,"error":"..."}
 * 监听 127.0.0.1:8084（宿主其它服务：JsServer 8083，代理 9978-9998，不冲突）。
 */

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 常驻 TCP 服务，运行在 TVBox 进程内。
 * 独立 T4 二进制通过 127.0.0.1:8084 发 JSON 请求过来，
 * 本类直接分发给静态持有的 MusicUiManager（见 dispatch，fix51 改动；原版走
 * GoBridgeHelper.executeFromGo，但 zip 里那份 GoBridgeHelper 没有 openMusicPlayer
 * 这个 case，照抄会回 unknown action）。
 *
 * 协议（一行一条 JSON，UTF-8，\n 结尾）：
 *   请求: {"action":"openMusicPlayer","params":"{...}"}
 *   响应: {"ok":true,"result":"success"} 或 {"ok":false,"error":"..."}
 */
public class MusicBridgeServer {

    private static final String TAG = "MusicBridgeServer";
    private static final int PORT = 8084;
    private static final String HOST = "127.0.0.1";

    private static volatile boolean started = false;
    private static ServerSocket serverSocket = null;
    private static volatile MusicUiManager sMusicUiManager = null;

    /** App.onCreate 里登记一次（MusicUiManager 构造只存 Context，不弹框）。 */
    public static void init(MusicUiManager manager) {
        sMusicUiManager = manager;
    }

    /** fix71：播放器里“进入音乐播放器”按钮复用同一个实例（不要另建，避免两个对话框叠加）。 */
    public static MusicUiManager getMusicUiManager() {
        return sMusicUiManager;
    }

    /** 只支持 openMusicPlayer；未知 action 返回错误（调用方原样收到）。 */
    private static String dispatch(String action, String params) throws Exception {
        if ("openMusicPlayer".equals(action)) {
            if (sMusicUiManager == null) throw new IllegalStateException("MusicUiManager 未初始化");
            sMusicUiManager.openMusicPlayer(params);
            return "success";
        }
        throw new IllegalArgumentException("未知指令 " + action);
    }

    public static synchronized void start() {
        if (started) return;
        started = true;

        Thread t = new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT, 50, InetAddress.getByName(HOST));
                Log.i(TAG, "✅ MusicBridgeServer 监听 " + HOST + ":" + PORT);

                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        final Socket client = serverSocket.accept();
                        new Thread(() -> handleClient(client), "MusicBridge-Client").start();
                    } catch (Exception e) {
                        if (started) Log.e(TAG, "accept 异常", e);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "❌ 启动失败", e);
                started = false;
            }
        }, "MusicBridge-Server");
        t.setDaemon(true);
        t.start();
    }

    public static synchronized void stop() {
        started = false;
        try { if (serverSocket != null) { serverSocket.close(); serverSocket = null; } } catch (Exception ignored) {}
    }

    private static void handleClient(Socket client) {
        try {
            client.setSoTimeout(15000);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));

            String line = in.readLine();
            if (line == null || line.isEmpty()) { writeResp(out, false, null, "empty"); return; }

            JSONObject req;
            try { req = new JSONObject(line); }
            catch (Exception e) { writeResp(out, false, null, "bad json"); return; }

            final String action = req.optString("action", "");
            final String params = req.optString("params", "{}");
            if (action.isEmpty()) { writeResp(out, false, null, "no action"); return; }

            Log.d(TAG, "📩 收到请求: action=" + action);

            final String[] result = new String[1];
            final Exception[] err = new Exception[1];
            final Object lock = new Object();

            new Handler(Looper.getMainLooper()).post(() -> {
                try { result[0] = dispatch(action, params); }
                catch (Exception e) { err[0] = e; }
                finally { synchronized (lock) { lock.notifyAll(); } }
            });

            synchronized (lock) { try { lock.wait(15000); } catch (InterruptedException ignored) {} }

            if (err[0] != null) { writeResp(out, false, null, err[0].getMessage()); Log.e(TAG, "执行异常", err[0]); }
            else                { writeResp(out, true, result[0], null); Log.d(TAG, "📤 result=" + result[0]); }

        } catch (Exception e) {
            Log.e(TAG, "handleClient 异常", e);
        } finally {
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private static void writeResp(BufferedWriter out, boolean ok, String result, String error) {
        try {
            JSONObject resp = new JSONObject();
            resp.put("ok", ok);
            if (ok) resp.put("result", result == null ? "" : result);
            else    resp.put("error", error == null ? "" : error);
            out.write(resp.toString());
            out.write("\n");
            out.flush();
        } catch (Exception ignored) {}
    }
}