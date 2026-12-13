package com.iptvcollector.test;

import android.app.Instrumentation;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.util.Log;

import com.iptvcollector.core.StatusJson;
import com.iptvcollector.db.Channel;
import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.SourceCleanup;
import com.iptvcollector.db.StreamDao;
import com.iptvcollector.httpserver.LocalHttpServer;
import com.iptvcollector.m3u.M3uEntry;
import com.iptvcollector.m3u.M3uParser;
import com.iptvcollector.net.Net;
import com.iptvcollector.util.AtomicFiles;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.List;

/**
 * Dependency-free on-device test suite. Runs on the real Android runtime
 * (API 23 / ARMv7 box) and reports plain text through the instrumentation
 * result bundle and logcat tag IPTVTest.
 */
public class CollectorInstrumentation extends Instrumentation {

    private static final String TAG = "IPTVTest";
    private final StringBuilder report = new StringBuilder();
    private int passed;
    private int failed;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        try {
            parserTest();
            databaseTest();
            freshDatabaseTest();
            sourceCleanupTest();
            httpServerTest();
            atomicFilesTest();
            netTest();
            statusJsonTest();
        } catch (Throwable t) {
            record("harness", false, t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        String summary = "PASSED=" + passed + " FAILED=" + failed + "\n" + report;
        Log.i(TAG, summary);
        Bundle results = new Bundle();
        results.putString(REPORT_KEY_STREAMRESULT, summary);
        finish(0, results);
    }

    // ------------------------------------------------------------- test cases

    private void parserTest() {
        check("parser: BOM + CRLF + UTF-8", new Body() {
            @Override
            public void run() throws Exception {
                byte[] body = ("\uFEFF#EXTM3U\r\n#EXTINF:-1 tvg-id=\"a.ru\",Первый канал\r\n"
                        + "http://h/1.m3u8\r\n").getBytes("UTF-8");
                final int[] count = {0};
                final String[] name = {""};
                M3uParser.ParseResult r = new M3uParser().parse(new ByteArrayInputStream(body),
                        new M3uParser.Listener() {
                            @Override
                            public void onEntry(M3uEntry entry) {
                                count[0]++;
                                name[0] = entry.name;
                            }
                        });
                require(r.entries == 1, "entries=" + r.entries);
                require("Первый канал".equals(name[0]), "name=" + name[0]);
                require("UTF-8".equals(r.charset), "charset=" + r.charset);
            }
        });
    }

    private void databaseTest() {
        check("db: upsert, dedup, playlist query", new Body() {
            @Override
            public void run() throws Exception {
                Context ctx = getTargetContext();
                SQLiteDatabase db = Db.get(ctx).getWritableDatabase();
                long now = System.currentTimeMillis();
                String tvg = "test.iptvcollector." + now;
                String title = "Тестовый канал " + now;
                String urlA = "http://example.com/test-" + now + "-a.m3u8";
                String urlB = "http://example.com/test-" + now + "-b.m3u8";
                ChannelDao.Session session = new ChannelDao.Session(db);
                M3uEntry entryA = new M3uEntry(title, tvg, "Тест", urlA);
                M3uEntry entryB = new M3uEntry(title, tvg, "Тест", urlB);
                db.beginTransaction();
                try {
                    require(session.upsert(entryA, 0, "test", now), "first upsert rejected");
                    require(session.upsert(entryB, 0, "test", now), "second upsert rejected");
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                int created = session.created;
                int streams = session.streamsAdded;
                session.close();
                require(created == 1, "created=" + created);
                require(streams == 2, "streams=" + streams);

                long channelId = 0;
                long preferred = 0;
                Cursor c = db.rawQuery("SELECT id,preferred_stream_id FROM channels"
                        + " WHERE dedup_key=?", new String[]{ChannelDao.dedupKey(entryA)});
                try {
                    require(c.moveToFirst(), "channel row missing");
                    channelId = c.getLong(0);
                    preferred = c.getLong(1);
                } finally {
                    c.close();
                }
                require(preferred > 0, "preferred stream not set");

                StreamDao.recordOk(db, preferred, 120, "application/vnd.apple.mpegurl", true, 1080,
                        now);
                ChannelDao.afterCheck(db, channelId, now, true, preferred, 0,
                        ChannelDao.STATUS_OK);
                List<Channel> rows = ChannelDao.playlistRows(db, 5000, false);
                boolean found = false;
                for (Channel ch : rows) {
                    if (ch.id == channelId) {
                        found = true;
                        break;
                    }
                }
                require(found, "channel missing from playlist rows");

                try {
                    db.execSQL("DELETE FROM streams WHERE channel_id=?",
                            new Object[]{Long.valueOf(channelId)});
                    db.execSQL("DELETE FROM channels WHERE id=?",
                            new Object[]{Long.valueOf(channelId)});
                } catch (Exception ignored) {
                }
            }
        });
    }

    /**
     * The 0.8.0 release shipped an onCreate() that created the channels table
     * without the "curated" column; every catalogue query then failed with
     * "no such column" and a clean install produced an empty playlist. This
     * test builds a database from scratch and runs the exact statement that
     * used to throw.
     */
    private void freshDatabaseTest() {
        check("db: clean install has the curated column", new Body() {
            @Override
            public void run() throws Exception {
                Context ctx = getTargetContext();
                String name = "fresh-test.db";
                File file = ctx.getDatabasePath(name);
                deleteDatabaseFiles(file);
                Db fresh = Db.open(ctx, name);
                try {
                    SQLiteDatabase db = fresh.getWritableDatabase();
                    require(db.getVersion() == Db.VERSION, "version=" + db.getVersion());
                    java.util.Set<String> columns = new java.util.HashSet<String>();
                    Cursor c = db.rawQuery("PRAGMA table_info(channels)", null);
                    try {
                        while (c.moveToNext()) {
                            columns.add(c.getString(1));
                        }
                    } finally {
                        c.close();
                    }
                    for (String col : new String[]{"curated", "slot", "is_foreign",
                            "tvg_id_base", "tvg_name", "pinned"}) {
                        require(columns.contains(col), "missing column " + col);
                    }
                    Cursor q = db.rawQuery("SELECT id,name,is_foreign,curated,"
                            + "ifnull(category,''),ifnull(tvg_id_base,'') FROM channels", null);
                    q.close();
                } finally {
                    fresh.close();
                }
                deleteDatabaseFiles(file);
            }
        });
    }

    /**
     * Turning a source off used to leave its channels and streams in the
     * database: 10 000 rows of the world index kept slowing every check.
     * Curated channels are never removed, even when their only stream comes
     * from the source that was switched off.
     */
    private void sourceCleanupTest() {
        check("db: disabled-source cleanup keeps the catalogue", new Body() {
            @Override
            public void run() throws Exception {
                Context ctx = getTargetContext();
                String name = "cleanup-test.db";
                File file = ctx.getDatabasePath(name);
                deleteDatabaseFiles(file);
                Db fresh = Db.open(ctx, name);
                try {
                    SQLiteDatabase db = fresh.getWritableDatabase();
                    long now = System.currentTimeMillis();
                    db.execSQL("INSERT INTO sources(url,kind,name,enabled) VALUES(?,?,?,0)",
                            new Object[]{"test://off-" + now, "m3u", "off"});
                    long sourceId = lastId(db, "SELECT id FROM sources ORDER BY id DESC LIMIT 1");
                    require(sourceId > 0, "source id");
                    long junk = insertChannel(db, "junk-" + now, "Тестовый мусор", 0);
                    insertStream(db, junk, sourceId, "http://junk.example/1.m3u8");
                    long kept = insertChannel(db, "keep-" + now, "Тестовый каталог", 1);
                    insertStream(db, kept, sourceId, "http://keep.example/1.m3u8");
                    long live = insertChannel(db, "live-" + now, "Живой канал", 0);
                    insertStream(db, live, 0, "http://live.example/1.m3u8");

                    int removed = SourceCleanup.purgeDisabled(db);
                    require(removed >= 1, "removed=" + removed);
                    require(!exists(db, "channels", junk), "junk channel kept");
                    require(exists(db, "channels", kept), "curated channel removed");
                    require(countStreams(db, kept) == 1, "curated stream removed");
                    require(exists(db, "channels", live), "source-less channel removed");
                } finally {
                    fresh.close();
                }
                deleteDatabaseFiles(file);
            }
        });
    }

    private static long insertChannel(SQLiteDatabase db, String key, String title, int curated) {
        db.execSQL("INSERT INTO channels(dedup_key,name,category,status,curated,created,updated)"
                + " VALUES(?,?,'other',0,?,?,?)",
                new Object[]{key, title, Integer.valueOf(curated), Long.valueOf(0),
                        Long.valueOf(0)});
        return lastId(db, "SELECT id FROM channels ORDER BY id DESC LIMIT 1");
    }

    private static void insertStream(SQLiteDatabase db, long channelId, long sourceId,
                                     String url) {
        db.execSQL("INSERT INTO streams(channel_id,source_id,url,url_key)"
                + " VALUES(?,?,?,?)",
                new Object[]{Long.valueOf(channelId), Long.valueOf(sourceId), url,
                        url + "#" + channelId});
    }

    private static long lastId(SQLiteDatabase db, String sql) {
        Cursor c = db.rawQuery(sql, null);
        try {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } finally {
            c.close();
        }
    }

    private static boolean exists(SQLiteDatabase db, String table, long id) {
        Cursor c = db.rawQuery("SELECT 1 FROM " + table + " WHERE id=?",
                new String[]{String.valueOf(id)});
        try {
            return c.moveToFirst();
        } finally {
            c.close();
        }
    }

    private static int countStreams(SQLiteDatabase db, long channelId) {
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM streams WHERE channel_id=?",
                new String[]{String.valueOf(channelId)});
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    private static void deleteDatabaseFiles(File dbFile) {
        if (dbFile == null) {
            return;
        }
        dbFile.delete();
        new File(dbFile.getPath() + "-journal").delete();
        new File(dbFile.getPath() + "-wal").delete();
        new File(dbFile.getPath() + "-shm").delete();
    }

    private void httpServerTest() {        check("http: GET/HEAD/Range/404 on device", new Body() {
            @Override
            public void run() throws Exception {
                Context ctx = getTargetContext();
                File dir = new File(ctx.getCacheDir(), "http-test");
                require(dir.exists() || dir.mkdirs(), "cannot create test dir");
                final File playlist = new File(dir, "playlist.m3u");
                final String text = "#EXTM3U\n#EXTINF:-1,Тест\nhttp://h/1.m3u8\n";
                require(AtomicFiles.writeText(playlist, text, null), "write failed");
                final File epg = new File(dir, "epg.xml");
                require(AtomicFiles.writeText(epg, "<tv></tv>", null), "epg write failed");
                int port = freePort();
                LocalHttpServer server = new LocalHttpServer(port,
                        new LocalHttpServer.Resources() {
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
                                return null;
                            }

                            @Override
                            public String statusJson() {
                                return "{\"ok\":true}";
                            }
                        });
                server.start();
                try {
                    HttpURLConnection conn = open(port, "/playlist.m3u");
                    conn.setRequestProperty("Range", "bytes=0-6");
                    require(conn.getResponseCode() == 206, "range code=" + conn.getResponseCode());
                    require("#EXTM3U".equals(readFully(conn)), "range body");

                    HttpURLConnection head = open(port, "/playlist.m3u");
                    head.setRequestMethod("HEAD");
                    require(head.getResponseCode() == 200, "head code=" + head.getResponseCode());
                    require(head.getContentLength() == text.getBytes("UTF-8").length,
                            "head length=" + head.getContentLength());

                    HttpURLConnection missing = open(port, "/nope");
                    require(missing.getResponseCode() == 404, "404 code="
                            + missing.getResponseCode());
                } finally {
                    server.stop();
                    playlist.delete();
                    epg.delete();
                    dir.delete();
                }
            }
        });
    }

    private void atomicFilesTest() {
        check("files: atomic replace keeps backup", new Body() {
            @Override
            public void run() throws Exception {
                File dir = new File(getTargetContext().getCacheDir(), "atomic-test");
                require(dir.exists() || dir.mkdirs(), "cannot create test dir");
                File target = new File(dir, "playlist.m3u");
                File backup = new File(dir, "playlist.backup.m3u");
                require(AtomicFiles.writeText(target, "one", backup), "write one");
                require(AtomicFiles.writeText(target, "two", backup), "write two");
                require("two".equals(AtomicFiles.readUtf8(target, 100)), "target content");
                require("one".equals(AtomicFiles.readUtf8(backup, 100)), "backup content");
                require(!new File(target.getPath() + ".tmp").exists(), "tmp left");
                target.delete();
                backup.delete();
                dir.delete();
            }
        });
    }

    private void netTest() {
        check("net: redirects, size cap, range", new Body() {
            @Override
            public void run() throws Exception {
                MockServer server = new MockServer();
                try {
                    String base = "http://127.0.0.1:" + server.port();
                    final StringBuilder body = new StringBuilder();
                    Net.Response r = Net.fetch(base + "/start", null, 5000, 5000, 100000,
                            new Net.BodySink() {
                                @Override
                                public void read(InputStream in, Net.Response meta)
                                        throws IOException {
                                    body.append(Net.readText(in, 100000));
                                }
                            });
                    require(r.ok(), "redirect fetch: " + r.describe());
                    require(r.redirects == 1, "redirects=" + r.redirects);
                    require(r.finalUrl.endsWith("/final"), "finalUrl=" + r.finalUrl);
                    require("0123456789".equals(body.toString()), "body=" + body);

                    Net.Response capped = Net.fetch(base + "/big", null, 5000, 5000, 1000,
                            new Net.BodySink() {
                                @Override
                                public void read(InputStream in, Net.Response meta)
                                        throws IOException {
                                    Net.readFully(in, 1000000);
                                }
                            });
                    require(capped.ok(), "cap fetch: " + capped.describe());
                    require(capped.bytesRead == 1000, "bytesRead=" + capped.bytesRead);
                    require(capped.truncated, "not truncated");
                } finally {
                    server.close();
                }
            }
        });
    }

    private void statusJsonTest() {
        check("status: JSON document is complete", new Body() {
            @Override
            public void run() throws Exception {
                String json = StatusJson.build(getTargetContext());
                require(json.startsWith("{") && json.endsWith("}"), "not JSON");
                require(json.contains("\"total\":"), "no total");
                require(json.contains("\"playlist_url\":\"http://127.0.0.1:"), "no url");
            }
        });
    }

    // --------------------------------------------------------------- helpers

    private interface Body {
        void run() throws Exception;
    }

    private void check(String name, Body body) {
        long started = System.currentTimeMillis();
        try {
            body.run();
            record(name, true, (System.currentTimeMillis() - started) + "ms");
        } catch (Throwable t) {
            record(name, false, t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private void record(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
        } else {
            failed++;
        }
        String line = (ok ? "PASS " : "FAIL ") + name + " — " + detail;
        report.append(line).append('\n');
        Log.i(TAG, line);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static int freePort() throws IOException {
        ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        try {
            return ss.getLocalPort();
        } finally {
            ss.close();
        }
    }

    private static HttpURLConnection open(int port, String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path)
                .openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setUseCaches(false);
        return c;
    }

    private static String readFully(HttpURLConnection c) throws IOException {
        InputStream in = c.getInputStream();
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    /** Tiny HTTP server for redirect and byte-cap tests (loopback only). */
    private static final class MockServer implements Closeable {
        private final ServerSocket socket;
        private final Thread thread;
        private volatile boolean running = true;

        MockServer() throws IOException {
            socket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "mock-http");
            thread.setDaemon(true);
            thread.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        private void loop() {
            while (running) {
                Socket client = null;
                try {
                    client = socket.accept();
                    handle(client);
                } catch (IOException ignored) {
                } finally {
                    closeQuietly(client);
                }
            }
        }

        private void handle(Socket client) throws IOException {
            client.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), "ISO-8859-1"));
            String requestLine = in.readLine();
            if (requestLine == null) {
                return;
            }
            String header;
            while ((header = in.readLine()) != null && !header.isEmpty()) {
                // drain request headers
            }
            String path = "/";
            String[] parts = requestLine.split(" ");
            if (parts.length >= 2) {
                path = parts[1];
            }
            String extra = "";
            int status = 200;
            byte[] body;
            if ("/start".equals(path)) {
                status = 302;
                body = new byte[0];
                extra = "Location: /final\r\n";
            } else if ("/final".equals(path)) {
                body = "0123456789".getBytes("UTF-8");
            } else if ("/big".equals(path)) {
                body = new byte[200000];
                for (int i = 0; i < body.length; i++) {
                    body[i] = (byte) (i & 0xFF);
                }
            } else {
                status = 404;
                body = "not found".getBytes("UTF-8");
            }
            OutputStream out = client.getOutputStream();
            String head = "HTTP/1.1 " + status + " X\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + extra
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes("ISO-8859-1"));
            out.write(body);
            out.flush();
        }

        @Override
        public void close() {
            running = false;
            closeQuietly(socket);
            thread.interrupt();
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }
}
