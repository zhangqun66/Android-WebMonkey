package com.github.warren_bank.webmonkey.spider;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * fix58：分集头部中继服务（极简本地 HTTP 服务，只在本机回环上跑）。
 *
 * 播放器不直接播源地址，而是播 http://127.0.0.1:端口/ep/&lt;key&gt;。
 * 本服务先吐本地已缓存的头部，再去源地址边下边吐，中间不断、不卡在
 * 头部末尾；头部没缓存好就不登记，播放器直接走源地址（退路）。
 *
 * 做法参考落雪.py 那个本地字幕小服务（ThreadingMixIn + HTTPServer，
 * 127.0.0.1 随机端口，只在本机回字幕），这里用纯 JDK 的 ServerSocket
 * 实现，不引新依赖，不碰 9978 代理服务（那是另一套，各用各的端口）。
 *
 * Range 支持（播放器 seek / mp4 找 moov 都靠它）：
 * - 没带 Range：从 0 开始，先吐头部、再吐源地址剩下部分，200。
 * - 带 Range: bytes=N-：从 N 开始吐到文件尾，206；N 在头部里就先吐头部
 *   [N, 头长)，再吐源地址 [头长, 末尾)；N 在头部之后就直接去源地址
 *   用 Range: bytes=N- 拿。源地址不支持 Range（回 200）时自己跳过
 *   前面那段字节再吐。
 * - 带 Range: bytes=N-M（闭区间）：只吐 [N, M]，不多吐；整个区间在头部里
 *   时不连源地址。超文件尾的止按 RFC 夹到文件尾，起超文件尾回 416。
 * - 整文件都在头部里（短音频/小文件）时不碰源地址，全从本地吐。
 * 总长度能从预取时的 meta 或源地址回的 Content-Range / Content-Length
 * 拿到就回 Content-Length / Content-Range；拿不到就用 chunked（没
 * 长度），播放器照样能播。
 *
 * 只记 key 前 8 位和状态，不记完整 URL 和内容。
 */
public class SpiderPrefetchServer {

    private static final int PORT_FROM = 17900;
    private static final int PORT_TO = 17920;
    private static final int COPY_BUFFER = 32 * 1024;
    private static final int CLIENT_SO_TIMEOUT_MS = 30000;
    private static final int SOURCE_CONNECT_TIMEOUT_MS = 8000;
    private static final int SOURCE_READ_TIMEOUT_MS = 20000;

    /** 一条中继登记：源地址 + 请求头 + 本地头部文件 + 整文件总长（不知道就 -1）。 */
    private static class RelayEntry {
        final String sourceUrl;
        final Map<String, String> headers;
        final File headFile;
        final long headLen;
        final long totalSize;

        RelayEntry(String sourceUrl, Map<String, String> headers,
                File headFile, long headLen, long totalSize) {
            this.sourceUrl = sourceUrl;
            this.headers = headers;
            this.headFile = headFile;
            this.headLen = headLen;
            this.totalSize = totalSize;
        }
    }

    private static final ConcurrentHashMap<String, RelayEntry> registry =
            new ConcurrentHashMap<String, RelayEntry>();

    private static volatile ServerSocket serverSocket;
    private static volatile int port = -1;
    private static volatile boolean running = false;

    private SpiderPrefetchServer() {
    }

    /** 登记一条中继，返回本地地址；服务起不来或头部文件没了返回 null（调用方直接走源地址）。 */
    public static synchronized String register(String key, String sourceUrl,
            Map<String, String> headers, File headFile, long totalSize) {
        if (key == null || key.length() == 0 || sourceUrl == null || sourceUrl.length() == 0
                || headFile == null || !headFile.exists() || headFile.length() <= 0) {
            return null;
        }
        if (!ensureStarted()) return null;
        registry.put(key, new RelayEntry(sourceUrl, headers, headFile, headFile.length(), totalSize));
        return "http://127.0.0.1:" + port + "/ep/" + key;
    }

    /** 清掉一条登记（切集/退出时调；不断开正在播的连接，只是不再接受新请求）。 */
    public static void unregister(String key) {
        if (key == null) return;
        registry.remove(key);
    }

    public static int getPort() {
        return port;
    }

    public static boolean isRunning() {
        return running;
    }

    /** 懒启动：第一次登记时起，起一次就一直跑（跟 9978 代理服务同一个道理；只绑回环，外面连不进来）。 */
    public static synchronized boolean ensureStarted() {
        if (running) return true;
        for (int p = PORT_FROM; p <= PORT_TO; p++) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress("127.0.0.1", p));
                serverSocket = ss;
                port = p;
                running = true;
                Thread acceptThread = new Thread(new AcceptLoop(), "ep-prefetch-accept");
                acceptThread.setDaemon(true);
                acceptThread.start();
                SpiderLog.log("native prefetch relay start port=" + p);
                return true;
            } catch (IOException ignored) {
            }
        }
        SpiderLog.log("native prefetch relay start fail");
        return false;
    }

    /** 停掉服务（一般不用调，进程退出就没了；留着给以后需要时用）。 */
    public static synchronized void stop() {
        running = false;
        registry.clear();
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        port = -1;
    }

    private static class AcceptLoop implements Runnable {
        @Override
        public void run() {
            while (running) {
                try {
                    Socket socket = serverSocket.accept();
                    Thread t = new Thread(new Connection(socket), "ep-prefetch-conn");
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

    private static class Connection implements Runnable {
        private final Socket socket;

        Connection(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            try {
                socket.setSoTimeout(CLIENT_SO_TIMEOUT_MS);
            } catch (Throwable ignored) {
            }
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
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, "ISO-8859-1"));
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.length() == 0) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || !"GET".equals(parts[0])) {
                writeError(out, 405);
                return;
            }
            String target = parts[1];
            int q = target.indexOf('?');
            if (q >= 0) target = target.substring(0, q);
            String rangeHeader = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() == 0) break;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                if ("range".equalsIgnoreCase(name)) rangeHeader = value;
            }
            if (!target.startsWith("/ep/")) {
                writeError(out, 404);
                return;
            }
            String key = target.substring(4);
            int slash = key.indexOf('/');
            if (slash >= 0) key = key.substring(0, slash);
            if (key.length() == 0) {
                writeError(out, 404);
                return;
            }
            RelayEntry entry = registry.get(key);
            if (entry == null) {
                writeError(out, 404);
                return;
            }
            long[] range = parseRange(rangeHeader);
            boolean ranged = rangeHeader != null && rangeHeader.trim().length() > 0;
            serve(entry, key, range[0], range[1], ranged, out);
        }

        /**
         * 解析 Range: bytes=N- / bytes=N-M，返回 [start, end]（end 含在内；
         * 没写止或认不出返回 -1，表示要到文件尾）。只认第一段（多段 Range 播放器
         * 几乎不用）。fix58 修：原来只取 start 不取 end，闭区间请求会多吐字节。
         */
        private long[] parseRange(String rangeHeader) {
            long start = 0;
            long end = -1;
            if (rangeHeader != null) {
                String r = rangeHeader.trim().toLowerCase();
                if (r.startsWith("bytes=")) {
                    String spec = r.substring(6).trim();
                    // 多段 "bytes=0-99,200-299" 只取第一段。
                    int comma = spec.indexOf(',');
                    if (comma >= 0) spec = spec.substring(0, comma);
                    int dash = spec.indexOf('-');
                    if (dash >= 0) {
                        String s0 = spec.substring(0, dash).trim();
                        String s1 = spec.substring(dash + 1).trim();
                        try {
                            if (s0.length() > 0) start = Long.parseLong(s0);
                        } catch (Throwable ignored) {
                        }
                        try {
                            if (s1.length() > 0) end = Long.parseLong(s1);
                        } catch (Throwable ignored) {
                        }
                        if (start < 0) start = 0;
                    }
                }
            }
            return new long[]{start, end};
        }

        private void serve(RelayEntry entry, String key, long start, long rangeEnd,
                boolean ranged, OutputStream out) throws IOException {
            long total = entry.totalSize;
            long headLen = entry.headLen;
            // 有效止（含在内）：客户端写了止就按它（超文件尾按 RFC 夹到文件尾），
            // 没写就到文件尾；总长未知时只认客户端写的止。
            long end = rangeEnd >= 0 ? rangeEnd : (total > 0 ? total - 1 : -1);
            if (total > 0 && end >= total) end = total - 1;
            if (total > 0 && start >= total) {
                String head = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                        + "Content-Range: bytes */" + total + "\r\n"
                        + "Accept-Ranges: bytes\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(head.getBytes("ISO-8859-1"));
                return;
            }
            if (end >= 0 && end < start) {
                String head = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                        + "Content-Range: bytes */" + (total > 0 ? total : "*") + "\r\n"
                        + "Accept-Ranges: bytes\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(head.getBytes("ISO-8859-1"));
                return;
            }
            // 整文件都在头部里：不碰源地址，全从本地吐（短音频/小文件常用）。
            if (total > 0 && headLen >= total) {
                writeHeadOnly(entry, start, end, ranged, total, out);
                return;
            }
            // 要吐源地址的部分：从 max(start, headLen) 开始拿；整个区间都在
            // 头部里（end < headLen）时不连源地址，直接从本地吐完。
            long sourceStart = Math.max(start, headLen);
            long sourceBytes = end >= 0 ? end - sourceStart + 1 : -1;
            if (sourceBytes <= 0) {
                // 只要头部这一段：Content-Length / Content-Range 按有效止算。
                StringBuilder head = new StringBuilder();
                if (ranged) {
                    head.append("HTTP/1.1 206 Partial Content\r\n");
                    if (total > 0) {
                        head.append("Content-Range: bytes ").append(start).append("-")
                                .append(end).append("/").append(total).append("\r\n");
                    } else {
                        head.append("Content-Range: bytes ").append(start).append("-")
                                .append(end).append("/*\r\n");
                    }
                } else {
                    head.append("HTTP/1.1 200 OK\r\n");
                }
                head.append("Content-Type: video/mp4\r\n");
                head.append("Accept-Ranges: bytes\r\n");
                head.append("Content-Length: ").append(end - start + 1).append("\r\n");
                head.append("Connection: close\r\n\r\n");
                out.write(head.toString().getBytes("ISO-8859-1"));
                BodyWriter w = new BodyWriter(out, false);
                copyHeadRange(entry.headFile, start, end + 1, w);
                w.finish();
                return;
            }
            HttpURLConnection conn = null;
            InputStream sourceIn = null;
            try {
                conn = (HttpURLConnection) new URL(entry.sourceUrl).openConnection();
                conn.setConnectTimeout(SOURCE_CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(SOURCE_READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(true);
                if (entry.headers != null) {
                    for (Map.Entry<String, String> e : entry.headers.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null) {
                            try {
                                conn.setRequestProperty(e.getKey(), e.getValue());
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                conn.setRequestProperty("Range", "bytes=" + sourceStart + "-");
                int code = conn.getResponseCode();
                if (code != 200 && code != 206) {
                    writeError(out, 502);
                    return;
                }
                String contentType = conn.getContentType();
                if (contentType == null || contentType.length() == 0) {
                    contentType = "application/octet-stream";
                }
                if (code == 206) {
                    long t = parseTotalFromContentRange(conn.getHeaderField("Content-Range"));
                    if (t > 0) total = t;
                } else {
                    // 源地址不支持 Range（回 200 全文）：总长用 Content-Length，后面自己跳过前 headLen 字节。
                    long cl = conn.getContentLengthLong();
                    if (cl > 0) total = cl;
                }
                boolean chunked = total <= 0 && end < 0;
                // 有效止可能被源地址回的 Content-Range 修正总长后才确定：重新算一次。
                if (rangeEnd >= 0) {
                    end = total > 0 ? Math.min(rangeEnd, total - 1) : rangeEnd;
                } else if (total > 0) {
                    end = total - 1;
                }
                long bodyLen = end >= 0 ? end - start + 1 : -1;
                // 回给播放器：带 Range 就 206，否则 200；总长知道就给 Content-Length，否则 chunked。
                StringBuilder head = new StringBuilder();
                if (ranged) {
                    head.append("HTTP/1.1 206 Partial Content\r\n");
                    if (total > 0 && end >= 0) {
                        head.append("Content-Range: bytes ").append(start).append("-")
                                .append(end).append("/").append(total).append("\r\n");
                    } else {
                        head.append("Content-Range: bytes ").append(start).append("-*/ *\r\n");
                    }
                } else {
                    head.append("HTTP/1.1 200 OK\r\n");
                }
                head.append("Content-Type: ").append(contentType).append("\r\n");
                head.append("Accept-Ranges: bytes\r\n");
                if (!chunked) {
                    head.append("Content-Length: ").append(bodyLen).append("\r\n");
                } else {
                    head.append("Transfer-Encoding: chunked\r\n");
                }
                head.append("Connection: close\r\n\r\n");
                out.write(head.toString().getBytes("ISO-8859-1"));
                BodyWriter w = new BodyWriter(out, chunked);
                // 先吐头部 [start, min(headLen, end+1))（start 在头部里才有这一段）。
                if (start < headLen) {
                    long headEnd = end >= 0 ? Math.min(headLen, end + 1) : headLen;
                    copyHeadRange(entry.headFile, start, headEnd, w);
                }
                sourceIn = conn.getInputStream();
                if (code == 200 && sourceStart > 0) {
                    // 源地址回了全文：跳过前面 sourceStart 字节，只吐后面的。
                    skipFully(sourceIn, sourceStart);
                }
                // 源地址那段只拷到有效止（end < 0 表示到流结束）。
                long tailBytes = end >= 0 ? end - sourceStart + 1 : -1;
                copyStream(sourceIn, w, tailBytes);
                w.finish();
            } finally {
                try {
                    if (sourceIn != null) sourceIn.close();
                } catch (Throwable ignored) {
                }
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        /** 整文件都在头部里：直接从本地文件吐 [start, end]，不用开源地址。 */
        private void writeHeadOnly(RelayEntry entry, long start, long end, boolean ranged,
                long total, OutputStream out) throws IOException {
            StringBuilder head = new StringBuilder();
            if (ranged) {
                head.append("HTTP/1.1 206 Partial Content\r\n");
                head.append("Content-Range: bytes ").append(start).append("-")
                        .append(end).append("/").append(total).append("\r\n");
            } else {
                head.append("HTTP/1.1 200 OK\r\n");
            }
            head.append("Content-Type: video/mp4\r\n");
            head.append("Accept-Ranges: bytes\r\n");
            head.append("Content-Length: ").append(end - start + 1).append("\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));
            BodyWriter w = new BodyWriter(out, false);
            copyHeadRange(entry.headFile, start, end + 1, w);
            w.finish();
        }

        /** 从头部文件里拷 [from, to) 这一段。 */
        private void copyHeadRange(File headFile, long from, long to, BodyWriter w) throws IOException {
            FileInputStream in = null;
            try {
                in = new FileInputStream(headFile);
                skipFully(in, from);
                long remaining = to - from;
                byte[] buf = new byte[COPY_BUFFER];
                while (remaining > 0) {
                    int want = (int) Math.min(buf.length, remaining);
                    int n = in.read(buf, 0, want);
                    if (n == -1) break;
                    w.write(buf, 0, n);
                    remaining -= n;
                }
            } finally {
                try {
                    if (in != null) in.close();
                } catch (Throwable ignored) {
                }
            }
        }

        /** 把流拷给播放器；maxBytes < 0 表示拷到流结束，0 表示一个字节也不拷。 */
        private void copyStream(InputStream in, BodyWriter w, long maxBytes) throws IOException {
            if (maxBytes == 0) return;
            byte[] buf = new byte[COPY_BUFFER];
            long remaining = maxBytes;
            int n;
            while ((n = in.read(buf, 0, remaining < 0 ? buf.length
                    : (int) Math.min(buf.length, remaining))) != -1) {
                if (n == 0) continue;
                w.write(buf, 0, n);
                if (remaining > 0) {
                    remaining -= n;
                    if (remaining <= 0) break;
                }
            }
        }

        /** 跳过流的前面 skip 个字节（读掉丢弃）。 */
        private void skipFully(InputStream in, long skip) throws IOException {
            long remaining = skip;
            byte[] buf = new byte[COPY_BUFFER];
            while (remaining > 0) {
                int want = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, want);
                if (n == -1) break;
                remaining -= n;
            }
        }

        /** 从 Content-Range: bytes a-b/total 里取 total，取不到返回 -1。 */
        private long parseTotalFromContentRange(String contentRange) {
            if (contentRange == null) return -1;
            int slash = contentRange.lastIndexOf('/');
            if (slash < 0) return -1;
            try {
                return Long.parseLong(contentRange.substring(slash + 1).trim());
            } catch (Throwable ignored) {
                return -1;
            }
        }

        private void writeError(OutputStream out, int status) throws IOException {
            String reason = status == 404 ? "Not Found"
                    : status == 405 ? "Method Not Allowed"
                    : status == 502 ? "Bad Gateway" : "Error";
            String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: 0\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes("ISO-8859-1"));
        }

        /** 写 body 的小帮手：知道总长就直写，不知道就按 chunked 一段一段发。 */
        private static class BodyWriter {
            private final OutputStream out;
            private final boolean chunked;

            BodyWriter(OutputStream out, boolean chunked) {
                this.out = out;
                this.chunked = chunked;
            }

            void write(byte[] buf, int off, int len) throws IOException {
                if (len <= 0) return;
                if (chunked) {
                    out.write(Integer.toHexString(len).getBytes("ISO-8859-1"));
                    out.write("\r\n".getBytes("ISO-8859-1"));
                    out.write(buf, off, len);
                    out.write("\r\n".getBytes("ISO-8859-1"));
                } else {
                    out.write(buf, off, len);
                }
            }

            void finish() throws IOException {
                if (chunked) {
                    out.write("0\r\n\r\n".getBytes("ISO-8859-1"));
                }
                out.flush();
            }
        }
    }
}
