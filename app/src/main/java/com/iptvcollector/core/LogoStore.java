package com.iptvcollector.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import com.iptvcollector.net.Net;
import com.iptvcollector.util.Logos;
import com.iptvcollector.util.Text;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Local logo cache served through /logo/ on the loopback server.
 *
 * <p>The playlist can reference a channel logo in two ways: a remote URL that
 * works (kept as is) or {@code /logo/<key>} — a file downloaded once by the
 * collector into {@code files/logos/<key>.png}, or a generated name tile when
 * nothing works (imgur answers 429 from this network). Real and placeholder
 * files live under different extensions, so a later successful download
 * always replaces the tile without the warmer thinking the logo is done.</p>
 */
public final class LogoStore {

    private static final int MAX_DOWNLOAD_BYTES = 512 * 1024;
    private static final int MAX_TILE_CHARS = 2;

    private LogoStore() {
    }

    public static File dir(Context c) {
        File dir = new File(c.getFilesDir(), "logos");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** The cached real logo for a key, or null. */
    public static File cached(Context c, String key) {
        File f = new File(dir(c), key + ".png");
        return f.length() > 0 ? f : null;
    }

    /** The generated placeholder tile for a key, or null. */
    public static File tile(Context c, String key) {
        File f = new File(dir(c), key + ".tile");
        return f.length() > 0 ? f : null;
    }

    /**
     * What the /logo/ route must serve: the real logo, then the tile.
     * When both are missing and a channel name is supplied, the tile is
     * drawn and cached so the next request answers from disk.
     */
    public static File resolve(Context c, String key, String name) {
        if (!validKey(key)) {
            return null;
        }
        File real = cached(c, key);
        if (real != null) {
            return real;
        }
        File t = tile(c, key);
        if (t != null) {
            return t;
        }
        if (Text.isBlank(name)) {
            return null;
        }
        return generateTile(c, key, name);
    }

    /** Only "c" + base-36 digits is accepted; anything else is a probe. */
    public static boolean validKey(String key) {
        return Logos.validKey(key);
    }

    /**
     * Downloads {@code jobs} — pairs of channelId → remote logo URL — into
     * the cache. Keys already cached are skipped by the caller.
     */
    public static int warm(Context c, java.util.LinkedHashMap<Long, String> jobs, int limit) {
        if (jobs == null || jobs.isEmpty() || limit <= 0) {
            return 0;
        }
        final File dir = dir(c);
        int taken = 0;
        List<Object[]> batch = new ArrayList<Object[]>();
        for (java.util.Map.Entry<Long, String> e : jobs.entrySet()) {
            String key = Logos.keyFor(e.getKey().longValue());
            if (cached(c, key) != null) {
                continue;
            }
            batch.add(new Object[]{key, e.getValue()});
            if (++taken >= limit) {
                break;
            }
        }
        if (batch.isEmpty()) {
            return 0;
        }
        final int saved;
        ExecutorService exec = Executors.newFixedThreadPool(2, new ThreadFactory0());
        try {
            List<Callable<Boolean>> tasks = new ArrayList<Callable<Boolean>>(batch.size());
            for (final Object[] job : batch) {
                tasks.add(new Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        return download((String) job[1], new File(dir, job[0] + ".png"));
                    }
                });
            }
            int done = 0;
            try {
                List<Future<Boolean>> fs = exec.invokeAll(tasks);
                for (Future<Boolean> f : fs) {
                    try {
                        if (f.get()) {
                            done++;
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            saved = done;
        } finally {
            exec.shutdownNow();
        }
        if (saved > 0) {
            Logx.i("logos", "Логотипы скачаны в кэш: " + saved + " из " + batch.size());
        }
        return saved;
    }

    private static boolean download(String url, File target) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(target);
            final FileOutputStream out = fos;
            Net.Response r = Net.fetch(url, Net.headers("Accept", "image/*,*/*;q=0.8"),
                    8000, 12000, MAX_DOWNLOAD_BYTES, new Net.BodySink() {
                        @Override
                        public void read(InputStream in, Net.Response meta) throws IOException {
                            // The first bytes decide: only real raster images
                            // are cached, everything else (SVG markup, an HTML
                            // error page) is dropped. No mark/reset — the
                            // limited stream does not support it; the first
                            // bytes are written and the rest follows.
                            byte[] magic = new byte[8];
                            int magicLen = 0;
                            int b;
                            while (magicLen < 8 && (b = in.read()) >= 0) {
                                magic[magicLen++] = (byte) b;
                            }
                            if (!isRaster(magic, magicLen)) {
                                throw new IOException("not-a-raster-image");
                            }
                            out.write(magic, 0, magicLen);
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                out.write(buf, 0, n);
                            }
                            out.flush();
                        }
                    });
            if (!r.ok() || target.length() < 100) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                return false;
            }
            return true;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return false;
        } finally {
            Net.closeQuietly(fos);
        }
    }

    static boolean isRaster(byte[] magic, int len) {
        if (len >= 8 && magic[0] == (byte) 0x89 && magic[1] == 'P'
                && magic[2] == 'N' && magic[3] == 'G') {
            return true;
        }
        if (len >= 3 && magic[0] == (byte) 0xFF && magic[1] == (byte) 0xD8
                && magic[2] == (byte) 0xFF) {
            return true;
        }
        if (len >= 4 && magic[0] == 'R' && magic[1] == 'I' && magic[2] == 'F'
                && magic[3] == 'F') {
            return true; // webp
        }
        return len >= 3 && magic[0] == 'G' && magic[1] == 'I' && magic[2] == 'F';
    }

    /**
     * Draws a dark tile with the channel initial(s) so a logo-less channel
     * never shows an empty broken-image box. Deterministic per key.
     */
    private static File generateTile(Context c, String key, String name) {
        try {
            String initials = Text.oneLine(Text.trim(name), 24);
            if (initials.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder(MAX_TILE_CHARS);
            sb.append(Character.toUpperCase(initials.charAt(0)));
            int space = initials.indexOf(' ');
            if (space > 0 && space + 1 < initials.length()) {
                sb.append(Character.toUpperCase(initials.charAt(space + 1)));
            }
            String label = sb.toString();

            int size = 256;
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            long hue = 0;
            for (int i = 0; i < key.length(); i++) {
                hue = hue * 31 + key.charAt(i);
            }
            canvas.drawColor(Color.HSVToColor(new float[]{(hue & 0xFFFF) % 360f, 0.45f, 0.28f}));
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.WHITE);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(size * 0.42f);
            paint.setFakeBoldText(true);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float baseline = size / 2f - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(label, size / 2f, baseline, paint);

            File target = new File(dir(c), key + ".tile");
            FileOutputStream out = null;
            try {
                out = new FileOutputStream(target);
                bmp.compress(Bitmap.CompressFormat.PNG, 90, out);
                out.flush();
            } finally {
                Net.closeQuietly(out);
                bmp.recycle();
            }
            return target.length() > 0 ? target : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class ThreadFactory0 implements java.util.concurrent.ThreadFactory {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "logo-warm");
            t.setDaemon(true);
            return t;
        }
    }
}
