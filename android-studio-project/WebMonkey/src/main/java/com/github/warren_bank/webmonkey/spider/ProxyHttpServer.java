package com.github.warren_bank.webmonkey.spider;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ProxyHttpServer：第 11 期 fix25-9978，纯 JDK 的最小 HTTP 服务器
 * （ServerSocket 实现，不引 NanoHTTPD、不加 Gradle 依赖）。
 *
 * 只做一件事：把本地代理请求（GET /proxy?...）交给一个 Dispatcher，
 * 再把 Dispatcher 返回的 [status, contentType, body, headers] 写回
 * HTTP 响应。body 是 InputStream 时用分块传输（chunked）边读边写，
 * 绝不整段读进内存；body 是 byte[] / String 时写 Content-Length。
 *
 * 协议细节照抄原版（FongMi/TV 的 Nano + Proxy 进程）：
 * - 路由：只认以 /proxy 开头的路径，其余 404。
 * - 参数合并顺序：query 参数 → HTTP 头 → POST 表单体，后者覆盖前者
 *   （原版 Proxy.doResponse：params = query；putAll(headers)；putAll(files)）。
 * - 来源的 Content-Length / Transfer-Encoding 不转送，由本服务器自己定。
 *
 * 线程模型：一个 accept 线程 + 每连接一个处理线程（daemon）。
 * 连接处理完就关（Connection: close），播放器下次请求会重连。
 */
public class ProxyHttpServer {

    /** Dispatcher：收到一组参数，返回 [status, contentType, body, headers]。 */
    public interface Dispatcher {
        /**
         * @param params query + headers + POST 表单合并后的参数（全是字符串）
         * @return Object[]：[0]=Integer 状态码，[1]=String MIME，
         *         [2]=body（InputStream / byte[] / String / null），
         *         [3]=可选 Map&lt;String,String&gt; 响应头；返回 null 表示没找到
         */
        Object[] dispatch(Map<String, String> params) throws Exception;
    }

    private static final int MAX_HEAD_BYTES = 64 * 1024;
    private static final int COPY_BUFFER = 8192;

    private final Dispatcher dispatcher;
    private volatile ServerSocket serverSocket;
    private volatile int port = -1;
    private volatile boolean running = false;

    public ProxyHttpServer(Dispatcher dispatcher) {
        if (dispatcher == null) throw new IllegalArgumentException("dispatcher is null");
        this.dispatcher = dispatcher;
    }

    public int getPort() {
        return port;
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * 从 fromPort 开始往上试，绑上第一个空闲端口（原版 Server.start
     * 就是 9978..9998 这样扫的）。返回实际绑上的端口，扫不到抛 IOException。
     */
    public synchronized int start(int fromPort, int toPort) throws IOException {
        if (running) return port;
        IOException last = null;
        for (int p = fromPort; p <= toPort; p++) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p));
                serverSocket = ss;
                port = p;
                running = true;
                Thread acceptThread = new Thread(new AcceptLoop(), "proxy-http-accept");
                acceptThread.setDaemon(true);
                acceptThread.start();
                return p;
            } catch (IOException e) {
                last = e;
            }
        }
        throw new IOException("no free port in " + fromPort + "-" + toPort, last);
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        port = -1;
    }

    private class AcceptLoop implements Runnable {
        public void run() {
            while (running) {
                try {
                    Socket socket = serverSocket.accept();
                    Thread t = new Thread(new Connection(socket), "proxy-http-conn");
                    t.setDaemon(true);
                    t.start();
                } catch (IOException e) {
                    if (running) {
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }
            }
        }
    }

    private class Connection implements Runnable {
        private final Socket socket;

        Connection(Socket socket) {
            this.socket = socket;
        }

        public void run() {
            InputStream in = null;
            OutputStream out = null;
            try {
                in = socket.getInputStream();
                out = socket.getOutputStream();
                handle(in, out);
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (out != null) out.flush();
                } catch (IOException ignored) {
                }
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }

        private void handle(InputStream in, OutputStream out) throws IOException {
            byte[] head = readHead(in);
            if (head == null || head.length == 0) return;
            String headText = new String(head, "ISO-8859-1");
            String[] lines = headText.split("\r\n");
            if (lines.length == 0) return;
            String[] requestLine = lines[0].split(" ");
            if (requestLine.length < 2) {
                writeError(out, 400, "bad request");
                return;
            }
            String method = requestLine[0];
            String target = requestLine[1];
            if (!"GET".equals(method) && !"POST".equals(method)) {
                writeError(out, 405, "method not allowed");
                return;
            }
            String path;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            } else {
                path = target;
            }
            // 去掉绝对 URI 形式里的 scheme://host（代理式请求可能带完整 URL）
            if (path.startsWith("http://") || path.startsWith("https://")) {
                int slash = path.indexOf('/', path.indexOf("://") + 3);
                path = slash >= 0 ? path.substring(slash) : "/";
            }
            Map<String, String> headers = new LinkedHashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.length() == 0) continue;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
            }
            if (!path.startsWith("/proxy")) {
                writeError(out, 404, "not found");
                return;
            }
            // 参数合并（原版顺序）：query → headers → POST 表单体。
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.putAll(parseQuery(query));
            params.putAll(headers);
            if ("POST".equals(method)) {
                String contentType = getHeaderIgnoreCase(headers, "content-type");
                String contentLength = getHeaderIgnoreCase(headers, "content-length");
                if (contentType != null && contentType.startsWith("application/x-www-form-urlencoded")
                        && contentLength != null) {
                    int length = 0;
                    try {
                        length = Integer.parseInt(contentLength.trim());
                    } catch (NumberFormatException ignored) {
                    }
                    if (length > 0 && length <= 1024 * 1024) {
                        byte[] body = readFully(in, length);
                        if (body != null) {
                            params.putAll(parseQuery(new String(body, "ISO-8859-1")));
                        }
                    }
                }
            }
            Object[] rs;
            try {
                rs = dispatcher.dispatch(params);
            } catch (Throwable e) {
                writeError(out, 500, "dispatch failed: " + String.valueOf(e.getMessage()));
                return;
            }
            if (rs == null || rs.length < 3) {
                writeError(out, 404, "no proxy result");
                return;
            }
            writeResult(out, rs);
        }

        /** 逐字节读到 \r\n\r\n 为止（头最大 64KB），保证不超读进 body。 */
        private byte[] readHead(InputStream in) throws IOException {
            byte[] buf = new byte[MAX_HEAD_BYTES];
            int len = 0;
            int b;
            int match = 0;
            byte[] tail = new byte[] {'\r', '\n', '\r', '\n'};
            while (len < MAX_HEAD_BYTES && (b = in.read()) != -1) {
                buf[len++] = (byte) b;
                if (b == tail[match]) {
                    match++;
                    if (match == 4) break;
                } else if (b == tail[0]) {
                    match = 1;
                } else {
                    match = 0;
                }
            }
            if (len == 0) return null;
            byte[] head = new byte[len];
            System.arraycopy(buf, 0, head, 0, len);
            return head;
        }

        private byte[] readFully(InputStream in, int length) throws IOException {
            byte[] buf = new byte[length];
            int off = 0;
            while (off < length) {
                int n = in.read(buf, off, length - off);
                if (n < 0) return null;
                off += n;
            }
            return buf;
        }

        private void writeError(OutputStream out, int status, String message) throws IOException {
            byte[] body = (message == null ? "" : message).getBytes("UTF-8");
            String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes("ISO-8859-1"));
            out.write(body);
        }

        private void writeResult(OutputStream out, Object[] rs) throws IOException {
            int status = 200;
            if (rs[0] instanceof Number) status = ((Number) rs[0]).intValue();
            String contentType = "application/octet-stream";
            if (rs[1] instanceof String && ((String) rs[1]).length() > 0) contentType = (String) rs[1];
            Object body = rs[2];
            Map<String, String> extra = null;
            if (rs.length > 3 && rs[3] instanceof Map) {
                extra = (Map<String, String>) rs[3];
            }
            // body 归一化：InputStream 直接流；byte[] / String 转字节；其余一律
            // 按字符串处理（防蜘蛛回了奇怪类型）。null 当空 body。
            InputStream stream = null;
            byte[] bytes = null;
            if (body instanceof InputStream) {
                stream = (InputStream) body;
            } else if (body instanceof byte[]) {
                bytes = (byte[]) body;
            } else if (body instanceof String) {
                bytes = ((String) body).getBytes("UTF-8");
            } else if (body == null) {
                bytes = new byte[0];
            } else {
                bytes = String.valueOf(body).getBytes("UTF-8");
            }
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
            head.append("Content-Type: ").append(contentType).append("\r\n");
            if (extra != null) {
                for (Map.Entry<String, String> e : extra.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    String name = e.getKey().trim();
                    if ("content-length".equalsIgnoreCase(name) || "transfer-encoding".equalsIgnoreCase(name)) {
                        continue;
                    }
                    head.append(name).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            if (stream != null) {
                head.append("Transfer-Encoding: chunked\r\n");
            } else {
                head.append("Content-Length: ").append(bytes.length).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));
            if (stream != null) {
                try {
                    byte[] buf = new byte[COPY_BUFFER];
                    int n;
                    while ((n = stream.read(buf)) != -1) {
                        if (n == 0) continue;
                        out.write(Integer.toHexString(n).getBytes("ISO-8859-1"));
                        out.write("\r\n".getBytes("ISO-8859-1"));
                        out.write(buf, 0, n);
                        out.write("\r\n".getBytes("ISO-8859-1"));
                    }
                    out.write("0\r\n\r\n".getBytes("ISO-8859-1"));
                } finally {
                    try {
                        stream.close();
                    } catch (IOException ignored) {
                    }
                }
            } else {
                out.write(bytes);
            }
        }
    }

    /** query 字符串解析（application/x-www-form-urlencoded 规则：+ 为空格）。 */
    public static Map<String, String> parseQuery(String query) {
        Map<String, String> params = new LinkedHashMap<String, String>();
        if (query == null || query.length() == 0) return params;
        String[] pairs = query.split("&");
        for (int i = 0; i < pairs.length; i++) {
            String pair = pairs[i];
            if (pair.length() == 0) continue;
            String key;
            String value = "";
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                key = pair.substring(0, eq);
                value = pair.substring(eq + 1);
            } else {
                key = pair;
            }
            try {
                key = URLDecoder.decode(key, "UTF-8");
                value = URLDecoder.decode(value, "UTF-8");
            } catch (Exception ignored) {
            }
            params.put(key, value);
        }
        return params;
    }

    private static String getHeaderIgnoreCase(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 304: return "Not Modified";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 500: return "Internal Server Error";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            default: return "";
        }
    }
}
