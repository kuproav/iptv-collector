package com.iptvcollector.httpserver;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LocalHttpServerTest {

    private File dir;
    private File playlist;
    private File epg;
    private LocalHttpServer server;
    private int port;

    @Before
    public void setUp() throws Exception {
        dir = File.createTempFile("iptv-http", "");
        assertTrue(dir.delete());
        assertTrue(dir.mkdirs());
        playlist = new File(dir, "playlist.m3u");
        epg = new File(dir, "epg.xml");
        write(playlist, "#EXTM3U\n#EXTINF:-1,A\nhttp://h/1\n");
        write(epg, "<?xml version=\"1.0\"?><tv></tv>");
        port = freePort();
        server = new LocalHttpServer(port, new LocalHttpServer.Resources() {
            @Override
            public File playlistFile() {
                return playlist;
            }

            @Override
            public File epgFile() {
                return epg;
            }

            @Override
            public File logoFile(String key, String name) {
                if ("czero".equals(key) || key == null || !key.startsWith("c")) {
                    return null;
                }
                File f = new File(dir, key + ".png");
                return f.exists() ? f : null;
            }

            @Override
            public String statusJson() {
                return "{\"ok\":true}";
            }
        });
        server.start();
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
        delete(playlist);
        delete(epg);
        delete(new File(dir, "missing.m3u"));
        delete(dir);
    }

    @Test
    public void servesPlaylistWithM3uContentType() throws Exception {
        Response r = request("GET /playlist.m3u HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
        assertEquals(200, r.status);
        assertEquals("audio/x-mpegurl; charset=utf-8", r.header("Content-Type"));
        assertEquals(read(playlist), new String(r.body, "UTF-8"));
        assertEquals(String.valueOf(r.body.length), r.header("Content-Length"));
        assertEquals("bytes", r.header("Accept-Ranges"));
    }

    @Test
    public void supportsHeadWithoutBody() throws Exception {
        Response r = request("HEAD /playlist.m3u HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
        assertEquals(200, r.status);
        assertEquals(0, r.body.length);
        assertEquals(String.valueOf(playlist.length()), r.header("Content-Length"));
    }

    @Test
    public void servesByteRanges() throws Exception {
        Response r = request("GET /playlist.m3u HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "Range: bytes=0-4\r\n\r\n");
        assertEquals(206, r.status);
        assertEquals(5, r.body.length);
        assertEquals("#EXTM", new String(r.body, "UTF-8"));
        assertEquals("bytes 0-4/" + playlist.length(), r.header("Content-Range"));
    }

    @Test
    public void rejectsUnsatisfiableRange() throws Exception {
        Response r = request("GET /playlist.m3u HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "Range: bytes=99999-\r\n\r\n");
        assertEquals(416, r.status);
        assertEquals(0, r.body.length);
        assertEquals("bytes */" + playlist.length(), r.header("Content-Range"));
    }

    @Test
    public void servesEpgAndStatus() throws Exception {
        Response e = request("GET /epg.xml HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
        assertEquals(200, e.status);
        assertTrue(e.header("Content-Type").startsWith("application/xml"));

        Response s = request("GET /status HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
        assertEquals(200, s.status);
        assertEquals("{\"ok\":true}", new String(s.body, "UTF-8"));
    }

    @Test
    public void servesEmptyPlaylistBeforeTheFirstImport() throws Exception {
        // A cold boot opens DRM Play before the collector has written the file.
        // 503 made the player report a missing playlist; an empty M3U is valid.
        LocalHttpServer other = new LocalHttpServer(freePort(), new LocalHttpServer.Resources() {
            @Override
            public File playlistFile() {
                return new File(dir, "missing.m3u");
            }

            @Override
            public File epgFile() {
                return new File(dir, "missing.xml");
            }

            @Override
            public File logoFile(String key, String name) {
                return null;
            }

            @Override
            public String statusJson() {
                return "{}";
            }
        });
        other.start();
        try {
            Response r = request(other.getPort(), "GET /playlist.m3u HTTP/1.1\r\n\r\n");
            assertEquals(200, r.status);
            assertEquals("#EXTM3U\n", new String(r.body, "UTF-8"));
            Response e = request(other.getPort(), "GET /epg.xml HTTP/1.1\r\n\r\n");
            assertEquals(200, e.status);
            assertTrue(new String(e.body, "UTF-8").contains("<tv"));
        } finally {
            other.stop();
        }
    }

    @Test
    public void rejectsUnknownPathsAndMethods() throws Exception {
        assertEquals(404, request("GET /nope HTTP/1.1\r\n\r\n").status);
        assertEquals(405, request("POST /playlist.m3u HTTP/1.1\r\n\r\n").status);
        Response options = request("OPTIONS /playlist.m3u HTTP/1.1\r\n\r\n");
        assertEquals(204, options.status);
        assertNull(options.header("Content-Range"));
    }

    @Test
    public void servesLocalLogoWithImageContentType() throws Exception {
        File logo = new File(dir, "c1f.png");
        write(logo, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 1});
        try {
            Response r = request("GET /logo/c1f HTTP/1.1\r\n\r\n");
            assertEquals(200, r.status);
            assertEquals("image/png", r.header("Content-Type"));
            assertEquals(8, r.body.length);
        } finally {
            delete(logo);
        }
    }

    @Test
    public void logoRouteRejectsTraversalAndUnknownKeys() throws Exception {
        assertEquals(404, request("GET /logo/../secret HTTP/1.1\r\n\r\n").status);
        assertEquals(404, request("GET /logo/nosuchkey HTTP/1.1\r\n\r\n").status);
    }

    @Test
    public void handlesConcurrentRequests() throws Exception {
        final int clients = 6;
        final CountDownLatch ready = new CountDownLatch(clients);
        final AtomicInteger ok = new AtomicInteger();
        Thread[] threads = new Thread[clients];
        for (int i = 0; i < clients; i++) {
            threads[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    ready.countDown();
                    try {
                        Response r = request("GET /playlist.m3u HTTP/1.1\r\n\r\n");
                        if (r.status == 200 && r.body.length == playlist.length()) {
                            ok.incrementAndGet();
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
            threads[i].start();
        }
        ready.await();
        for (Thread t : threads) {
            t.join(10000);
        }
        assertEquals(clients, ok.get());
    }

    // ------------------------------------------------------------- helpers

    private static final class Response {
        int status;
        final Map<String, String> headers = new LinkedHashMap<String, String>();
        byte[] body = new byte[0];

        String header(String name) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) {
                    return e.getValue();
                }
            }
            return null;
        }
    }

    private Response request(String raw) throws IOException {
        return request(port, raw);
    }

    private Response request(int targetPort, String raw) throws IOException {
        Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), targetPort);
        socket.setSoTimeout(10000);
        try {
            OutputStream out = socket.getOutputStream();
            out.write(raw.getBytes("UTF-8"));
            out.flush();
            InputStream in = new BufferedInputStream(socket.getInputStream());
            Response r = new Response();
            String statusLine = line(in);
            r.status = Integer.parseInt(statusLine.split(" ")[1]);
            String header;
            while ((header = line(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon > 0) {
                    r.headers.put(header.substring(0, colon).trim(), header.substring(colon + 1).trim());
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            r.body = bos.toByteArray();
            return r;
        } finally {
            socket.close();
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') {
                return sb.toString();
            }
            if (b != '\r') {
                sb.append((char) b);
            }
        }
        return sb.toString();
    }

    private static int freePort() throws IOException {
        ServerSocket ss = new ServerSocket(0);
        try {
            return ss.getLocalPort();
        } finally {
            ss.close();
        }
    }

    private static void write(File f, String text) throws IOException {
        write(f, text.getBytes("UTF-8"));
    }

    private static void write(File f, byte[] data) throws IOException {
        java.io.FileOutputStream out = new java.io.FileOutputStream(f);
        try {
            out.write(data);
        } finally {
            out.close();
        }
    }

    private static String read(File f) throws IOException {
        byte[] data = new byte[(int) f.length()];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
        } finally {
            in.close();
        }
        return new String(data, "UTF-8");
    }

    private static void delete(File f) {
        if (f != null) {
            f.delete();
        }
    }
}
