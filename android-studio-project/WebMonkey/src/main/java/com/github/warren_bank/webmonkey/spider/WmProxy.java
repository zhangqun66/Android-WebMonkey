package com.github.warren_bank.webmonkey.spider;

import android.util.Base64;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;

/**
 * fix63（2026-12-03）：WmProxy（Init$Proxy 固化）。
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
public class WmProxy {
    public static void init() {}
    private static final OkHttpClient client = new OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).retryOnConnectionFailure(true).build();

    public static void handle(Map<String, String> params, OutputStream out, int port) {
        String url = params.get("url");
        String headerStr = params.get("h");
        if (url == null || url.isEmpty()) { writeError(out, 400); return; }
        try {
            Request.Builder reqBuilder = new Request.Builder().url(url);
            boolean hasUA = false;
            if (headerStr != null && !headerStr.isEmpty()) {
                try {
                    String jsonStr = new String(Base64.decode(headerStr, Base64.DEFAULT));
                    JSONObject headers = new JSONObject(jsonStr);
                    Iterator<String> keys = headers.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        String value = headers.optString(key);
                        reqBuilder.header(key, value);
                        if ("User-Agent".equalsIgnoreCase(key)) hasUA = true;
                    }
                } catch (Exception e) { }
            }
            if (!hasUA) reqBuilder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/110.0.0.0 Safari/537.36");
            try (okhttp3.Response response = client.newCall(reqBuilder.build()).execute()) {
                if (!response.isSuccessful()) { writeError(out, response.code()); return; }
                String contentType = response.header("Content-Type", "application/octet-stream");
                ResponseBody body = response.body();
                if (body == null) { writeError(out, 500); return; }
                if (contentType.contains("mpegurl") || contentType.contains("hls") || url.contains(".m3u8")) {
                    String m3u8Content = body.string();
                    StringBuilder sb = new StringBuilder();
                    String[] lines = m3u8Content.split("\n");
                    String hParam = (headerStr != null) ? ("&h=" + URLEncoder.encode(headerStr, "UTF-8")) : "";
                    for (String l : lines) {
                        String trimL = l.trim();
                        if (trimL.isEmpty()) continue;
                        if (trimL.startsWith("#")) { sb.append(trimL).append("\n"); }
                        else {
                            String absoluteUrl = trimL;
                            if (!trimL.startsWith("http")) {
                                if (trimL.startsWith("/")) { URI uriObj = URI.create(url); absoluteUrl = uriObj.getScheme() + "://" + uriObj.getHost() + trimL; }
                                else { String baseUrl = url.substring(0, url.lastIndexOf("/") + 1); absoluteUrl = baseUrl + trimL; }
                            }
                            sb.append(String.format("http://127.0.0.1:%d/proxy?url=%s%s\n", port, URLEncoder.encode(absoluteUrl, "UTF-8"), hParam));
                        }
                    }
                    byte[] data = sb.toString().getBytes("UTF-8");
                    writeResponse(out, "application/vnd.apple.mpegurl", data);
                } else {
                    out.write("HTTP/1.1 200 OK\r\n".getBytes());
                    out.write("Access-Control-Allow-Origin: *\r\n".getBytes());
                    out.write(("Content-Type: " + contentType + "\r\n").getBytes());
                    out.write("Connection: close\r\n\r\n".getBytes());
                    InputStream bodyStream = body.byteStream();
                    byte[] buffer = new byte[8192];
                    int len;
                    while ((len = bodyStream.read(buffer)) != -1) out.write(buffer, 0, len);
                    out.flush();
                }
            }
        } catch (Exception e) { writeError(out, 502); }
    }
    private static void writeResponse(OutputStream out, String contentType, byte[] data) throws Exception {
        out.write("HTTP/1.1 200 OK\r\n".getBytes());
        out.write("Access-Control-Allow-Origin: *\r\n".getBytes());
        out.write(("Content-Type: " + contentType + "\r\n").getBytes());
        out.write(("Content-Length: " + data.length + "\r\n").getBytes());
        out.write("Connection: close\r\n\r\n".getBytes());
        out.write(data);
        out.flush();
    }
    private static void writeError(OutputStream out, int code) {
        try {
            out.write(("HTTP/1.1 " + code + " Error\r\n").getBytes());
            out.write(("Access-Control-Allow-Origin: *\r\n").getBytes());
            out.write("Connection: close\r\n\r\n".getBytes());
            out.flush();
        } catch (Exception e) {}
    }
    }
