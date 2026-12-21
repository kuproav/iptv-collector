package com.iptvcollector.httpserver;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Minimal HTTP/1.1 server bound to 127.0.0.1 only.
 * Serves the generated playlist and EPG to the local player (DRM Play).
 */
public final class LocalHttpServer {

    public interface Resources {
        File playlistFile();

        File epgFile();

        /**
         * Local logo for a channel key ("c" + base-36 id). {@code name} is
         * the URL-decoded channel name from the query string, used to draw a
         * placeholder tile the first time the logo is asked for; null when
         * absent. Returns null when the key is malformed or nothing can be
         * produced.
         */
        File logoFile(String key, String name);

        String statusJson();
    }

    public interface Logger {
        void log(String message);
    }

    /**
     * How often and when the player last asked for the playlist and the
     * guide, since the process started. In memory only. It answers a question
     * the logs cannot: does the player read /epg.xml at all? The guide is the
     * most expensive thing the collector builds.
     */
    public static final class Hits {
        public static final long SINCE = System.currentTimeMillis();
        private static final java.util.concurrent.atomic.AtomicLong PLAYLIST =
                new java.util.concurrent.atomic.AtomicLong();
        private static final java.util.concurrent.atomic.AtomicLong EPG =
                new java.util.concurrent.atomic.AtomicLong();
        private static volatile long playlistLast;
        private static volatile long epgLast;

        private Hits() {
        }

        public static long playlist() {
            return PLAYLIST.get();
        }

        public static long epg() {
            return EPG.get();
        }

        public static long playlistLast() {
            return playlistLast;
        }

        public static long epgLast() {
            return epgLast;
        }
    }

    private static final int MAX_HEADER_BYTES = 8192;
    private static final int SOCKET_TIMEOUT_MS = 10000;

    private final int port;
    private final Resources resources;
    private final Logger logger;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ThreadPoolExecutor workers;
    private volatile boolean running;
    private final Object lock = new Object();

    public LocalHttpServer(int port, Resources resources) {
        this(port, resources, null);
    }

    public LocalHttpServer(int port, Resources resources, Logger logger) {
        this.port = port;
        this.resources = resources;
        this.logger = logger;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        // Loopback only: never expose the collector to the LAN or internet.
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 16);
        serverSocket = ss;
        running = true;
        workers = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(16), new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "http-client");
                t.setDaemon(true);
                return t;
            }
        }, new RejectedExecutionHandler() {
            @Override
            public void rejectedExecution(Runnable r, ThreadPoolExecutor executor) {
                // drop the connection rather than queueing without bound
            }
        });
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        synchronized (lock) {
            try {
                if (serverSocket != null) {
                    serverSocket.close();
                }
            } catch (Exception ignored) {
            }
            serverSocket = null;
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        acceptThread = null;
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    private void acceptLoop() {
        while (running) {
            try {
                ServerSocket ss;
                synchronized (lock) {
                    ss = serverSocket;
                }
                if (ss == null) {
                    break;
                }
                final Socket socket = ss.accept();
                try {
                    workers.execute(new Runnable() {
                        @Override
                        public void run() {
                            handle(socket);
                        }
                    });
                } catch (Exception rejected) {
                    closeQuietly(socket);
                }
            } catch (IOException e) {
                if (running) {
                    log("accept: " + e.getMessage());
                    sleepQuietly(200);
                }
            } catch (Throwable t) {
                log("accept-fatal: " + t.getClass().getSimpleName());
                sleepQuietly(500);
            }
        }
    }

    private void handle(Socket socket) {
        InputStream in = null;
        OutputStream out = null;
        try {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
            in = new BufferedInputStream(socket.getInputStream(), 2048);
            out = new BufferedOutputStream(socket.getOutputStream(), 8192);

            String requestLine = readLine(in, MAX_HEADER_BYTES);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeSimple(out, 400, "text/plain; charset=utf-8", "Bad request", false);
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            int headerBytes = requestLine.length() + 2;
            String rangeHeader = null;
            String line;
            while ((line = readLine(in, MAX_HEADER_BYTES)) != null && !line.isEmpty()) {
                headerBytes += line.length() + 2;
                if (headerBytes > MAX_HEADER_BYTES) {
                    writeSimple(out, 431, "text/plain; charset=utf-8", "Headers too large", false);
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim();
                    String value = line.substring(colon + 1).trim();
                    if (name.equalsIgnoreCase("Range")) {
                        rangeHeader = value;
                    }
                }
            }
            if (!"GET".equals(method) && !"HEAD".equals(method) && !"OPTIONS".equals(method)) {
                writeSimple(out, 405, "text/plain; charset=utf-8", "Method not allowed", false);
                return;
            }
            if ("OPTIONS".equals(method)) {
                writeHeaders(out, 204, "text/plain", 0, null, false);
                return;
            }
            boolean head = "HEAD".equals(method);
            String path = target;
            int q = path.indexOf('?');
            if (q >= 0) {
                path = path.substring(0, q);
            }
            if (path.isEmpty()) {
                path = "/";
            }
            route(path, target, rangeHeader, head, out);
        } catch (Exception e) {
            log("request: " + e.getClass().getSimpleName());
            try {
                if (out != null) {
                    writeSimple(out, 500, "text/plain; charset=utf-8", "Internal error", false);
                }
            } catch (Exception ignored) {
            }
        } finally {
            closeQuietly(out);
            closeQuietly(in);
            closeQuietly(socket);
        }
    }

    private void route(String path, String target, String rangeHeader, boolean head,
                       OutputStream out)
            throws IOException {
        if ("/".equals(path) || "/index.html".equals(path)) {
            String body = "IPTV Collector\n\n"
                    + "Плейлист: " + baseUrl() + "/playlist.m3u\n"
                    + "Телепрограмма: " + baseUrl() + "/epg.xml\n"
                    + "Состояние: " + baseUrl() + "/status\n";
            writeSimple(out, 200, "text/plain; charset=utf-8", body, head);
            return;
        }
        if ("/playlist.m3u".equals(path) || "/playlist.m3u8".equals(path)) {
            Hits.PLAYLIST.incrementAndGet();
            Hits.playlistLast = System.currentTimeMillis();
            File file = resources.playlistFile();
            if (file == null || !file.exists() || file.length() <= 0) {
                // DRM Play opens at cold boot before the first import finishes.
                // A 503 makes the player report "no playlist" and it may keep
                // that state until the user re-imports; an empty M3U is valid,
                // so the player simply shows nothing and refreshes later.
                writeSimple(out, 200, "audio/x-mpegurl; charset=utf-8",
                        "#EXTM3U\n", head);
                return;
            }
            serveFile(file, "audio/x-mpegurl; charset=utf-8",
                    rangeHeader, head, out);
            return;
        }
        if ("/epg.xml".equals(path) || "/guide.xml".equals(path)) {
            Hits.EPG.incrementAndGet();
            Hits.epgLast = System.currentTimeMillis();
            File file = resources.epgFile();
            if (file == null || !file.exists() || file.length() <= 0) {
                writeSimple(out, 200, "application/xml; charset=utf-8",
                        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                                + "<tv generator-info-name=\"IPTV Collector\"></tv>\n", head);
                return;
            }
            serveFile(file, "application/xml; charset=utf-8",
                    rangeHeader, head, out);
            return;
        }
        if ("/status".equals(path)) {
            String json = resources.statusJson();
            if (json == null) {
                json = "{}";
            }
            writeSimple(out, 200, "application/json; charset=utf-8", json, head);
            return;
        }
        if (path.startsWith("/logo/")) {
            serveLogo(path.substring(6), target, head, out);
            return;
        }
        if ("/favicon.ico".equals(path)) {
            writeSimple(out, 204, "text/plain", "", head);
            return;
        }
        writeSimple(out, 404, "text/plain; charset=utf-8", "Not found", head);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    /** Serves a cached logo, drawing a placeholder tile on first request. */
    private void serveLogo(String keyPart, String target, boolean head, OutputStream out)
            throws IOException {
        String name = null;
        int q = target.indexOf('?');
        if (q >= 0) {
            String query = target.substring(q + 1);
            int eq = query.indexOf("n=");
            if (eq >= 0) {
                String raw = query.substring(eq + 2);
                int amp = raw.indexOf('&');
                if (amp >= 0) {
                    raw = raw.substring(0, amp);
                }
                name = urlDecode(raw);
            }
        }
        File file = resources.logoFile(keyPart, name);
        if (file == null || !file.exists() || file.length() <= 0) {
            writeSimple(out, 404, "text/plain; charset=utf-8", "Not found", head);
            return;
        }
        writeHeaders(out, 200, imageContentType(file), file.length(), null, head);
        if (head) {
            return;
        }
        InputStream fin = null;
        try {
            fin = new BufferedInputStream(new FileInputStream(file), 8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fin.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            closeQuietly(fin);
        }
    }

    /** Content type by magic bytes; logos are only ever stored as raster. */
    private static String imageContentType(File file) throws IOException {
        InputStream in = null;
        try {
            in = new BufferedInputStream(new FileInputStream(file), 8);
            byte[] magic = new byte[8];
            int len = 0;
            int b;
            while (len < 8 && (b = in.read()) >= 0) {
                magic[len++] = (byte) b;
            }
            if (len >= 8 && magic[0] == (byte) 0x89 && magic[1] == 'P') {
                return "image/png";
            }
            if (len >= 3 && magic[0] == (byte) 0xFF && magic[1] == (byte) 0xD8) {
                return "image/jpeg";
            }
            if (len >= 4 && magic[0] == 'R' && magic[1] == 'I' && magic[2] == 'F'
                    && magic[3] == 'F') {
                return "image/webp";
            }
            if (len >= 3 && magic[0] == 'G' && magic[1] == 'I') {
                return "image/gif";
            }
            return "application/octet-stream";
        } finally {
            closeQuietly(in);
        }
    }

    /** Minimal percent-decoding for the logo name parameter. */
    private static String urlDecode(String s) {
        if (s == null || s.indexOf('%') < 0 && s.indexOf('+') < 0) {
            return s;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '+') {
                bos.write(' ');
                continue;
            }
            if (c == '%' && i + 2 < s.length()) {
                try {
                    bos.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException ignored) {
                }
            }
            bos.write(c & 0xFF);
        }
        try {
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void serveFile(File file, String contentType, String rangeHeader, boolean head,
                           OutputStream out) throws IOException {
        if (file == null || !file.exists() || file.length() <= 0) {
            writeSimple(out, 503, "text/plain; charset=utf-8",
                    "Файл ещё не создан. Подождите немного.", head);
            return;
        }
        long length = file.length();
        long start = 0;
        long end = length - 1;
        boolean partial = false;
        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
            String spec = rangeHeader.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma > 0) {
                spec = spec.substring(0, comma);
            }
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String a = spec.substring(0, dash).trim();
                    String b = spec.substring(dash + 1).trim();
                    if (!a.isEmpty()) {
                        start = Long.parseLong(a);
                    }
                    if (!b.isEmpty()) {
                        end = Long.parseLong(b);
                    }
                    if (start < 0) {
                        start = 0;
                    }
                    if (end >= length) {
                        end = length - 1;
                    }
                    if (start > end || start >= length) {
                        writeHeaders(out, 416, "text/plain", 0,
                                "Content-Range: bytes */" + length, head);
                        return;
                    }
                    partial = true;
                } catch (Exception e) {
                    start = 0;
                    end = length - 1;
                    partial = false;
                }
            }
        }
        long contentLength = end - start + 1;
        String extra = partial
                ? "Content-Range: bytes " + start + "-" + end + "/" + length
                : null;
        writeHeaders(out, partial ? 206 : 200, contentType, contentLength, extra, head);
        if (head) {
            return;
        }
        InputStream fin = null;
        try {
            fin = new FileInputStream(file);
            long skipped = 0;
            while (skipped < start) {
                long s = fin.skip(start - skipped);
                if (s <= 0) {
                    break;
                }
                skipped += s;
            }
            byte[] buf = new byte[8192];
            long remaining = contentLength;
            while (remaining > 0) {
                int want = (int) Math.min(buf.length, remaining);
                int n = fin.read(buf, 0, want);
                if (n < 0) {
                    break;
                }
                out.write(buf, 0, n);
                remaining -= n;
            }
            out.flush();
        } finally {
            closeQuietly(fin);
        }
    }

    private void writeSimple(OutputStream out, int code, String contentType, String body,
                             boolean head) throws IOException {
        byte[] bytes = body == null ? new byte[0] : body.getBytes("UTF-8");
        writeHeaders(out, code, contentType, bytes.length, null, head);
        if (!head) {
            out.write(bytes);
            out.flush();
        }
    }

    private void writeHeaders(OutputStream out, int code, String contentType, long length,
                              String extra, boolean head) throws IOException {
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        sb.append("Content-Type: ").append(contentType == null ? "text/plain" : contentType)
                .append("\r\n");
        sb.append("Content-Length: ").append(length).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Cache-Control: no-cache, must-revalidate\r\n");
        sb.append("Connection: close\r\n");
        sb.append("Server: IPTVCollector/1.0\r\n");
        if (extra != null) {
            sb.append(extra).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 204:
                return "No Content";
            case 206:
                return "Partial Content";
            case 400:
                return "Bad Request";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 416:
                return "Range Not Satisfiable";
            case 431:
                return "Request Header Fields Too Large";
            case 500:
                return "Internal Server Error";
            case 503:
                return "Service Unavailable";
            default:
                return "Status";
        }
    }

    /** Reads one CRLF/LF line with a hard length cap. Returns null at EOF. */
    private static String readLine(InputStream in, int max) throws IOException {
        StringBuilder sb = new StringBuilder(128);
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') {
                return sb.toString().trim();
            }
            if (b == '\r') {
                continue;
            }
            if (sb.length() < max) {
                sb.append((char) b);
            } else {
                throw new IOException("header line too long");
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void log(String message) {
        if (logger != null) {
            logger.log(message);
        }
    }
}
