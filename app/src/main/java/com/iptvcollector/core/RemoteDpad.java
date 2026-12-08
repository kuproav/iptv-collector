package com.iptvcollector.core;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Keeps the remote-dpad helper alive.
 *
 * <p>The "mouse" button of the TX5 remote never reaches Android: it switches
 * the remote itself into an air-mouse mode where the crosshair sends relative
 * motion and Android draws a pointer instead of moving the focus. The helper
 * grabs that input node and turns the motion back into ordinary D-pad steps,
 * so the button becomes harmless.
 *
 * <p>The helper needs root (input node access and /dev/uinput), so it is
 * installed to /data/local/tmp and started through su. If it is already
 * running nothing happens; if the asset changed it is replaced on the next
 * service start.
 */
public final class RemoteDpad {

    private static final String TAG = "remote-dpad";
    private static final String ASSET = "remote-dpad";
    private static final String TARGET = "/data/local/tmp/remote-dpad";
    private static final String SU = "/system/bin/su";
    private static final long RETRY_MS = 5 * 60_000L;

    private static volatile long lastCheck;

    private RemoteDpad() {
    }

    /** Starts the helper if it is not running. Safe to call often. */
    public static void ensure(Context context) {
        long now = System.currentTimeMillis();
        if (lastCheck != 0 && now - lastCheck < RETRY_MS) {
            return;
        }
        lastCheck = now;
        if (!rootPresent()) {
            return;                           // not a rooted box: nothing to do
        }
        try {
            Context ctx = context.getApplicationContext();
            if (isRunning()) {
                return;                       // already in place
            }
            File local = extract(ctx);
            if (local == null) {
                Logx.w(TAG, "помощник не найден в assets");
                return;
            }
            if (exec(SU, "0", "test", "-x", TARGET) != 0) {
                int copied = exec(SU, "0", "cp", local.getAbsolutePath(), TARGET);
                if (copied != 0) {
                    Logx.w(TAG, "не удалось установить " + TARGET + " (код " + copied + ")");
                    return;
                }
                exec(SU, "0", "chmod", "755", TARGET);
            }
            int code = exec(SU, "0", TARGET, "--daemon");
            if (code == 0) {
                Logx.i(TAG, "помощник запущен");
            } else {
                Logx.w(TAG, "su вернул код " + code);
            }
        } catch (Exception e) {
            Logx.w(TAG, "ошибка запуска: " + e);
        }
    }

    /** The helper is only meaningful on a rooted box; skip the noise elsewhere. */
    private static boolean rootPresent() {
        String[] candidates = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su"};
        for (String path : candidates) {
            if (new File(path).exists()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRunning() {
        String out = output(SU, "0", "ps", "-A");
        return out != null && out.contains("remote-dpad");
    }

    /** Copies the helper from assets next to the app when it differs. */
    private static File extract(Context ctx) {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = ctx.getAssets().open(ASSET);
            ByteArrayOutputStream buf = new ByteArrayOutputStream(16384);
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            byte[] data = buf.toByteArray();
            File file = new File(ctx.getFilesDir(), ASSET);
            if (file.length() == data.length) {
                return file;
            }
            out = new FileOutputStream(file);
            out.write(data);
            out.close();
            out = null;
            file.setExecutable(true, false);
            return file;
        } catch (Exception e) {
            return null;
        } finally {
            close(in);
            close(out);
        }
    }

    private static void close(Object closeable) {
        try {
            if (closeable instanceof InputStream) {
                ((InputStream) closeable).close();
            } else if (closeable instanceof OutputStream) {
                ((OutputStream) closeable).close();
            }
        } catch (Exception ignored) {
        }
    }

    /** Runs a command and returns its exit code, or -1 when it cannot run. */
    private static int exec(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            drain(p.getInputStream());
            return p.waitFor();
        } catch (Exception e) {
            return -1;
        }
    }

    /** Runs a command and returns its output, or null. */
    private static String output(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            String text = drain(p.getInputStream());
            p.waitFor();
            return text;
        } catch (Exception e) {
            return null;
        }
    }

    private static String drain(InputStream in) {
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(4096);
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            in.close();
            return buf.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
