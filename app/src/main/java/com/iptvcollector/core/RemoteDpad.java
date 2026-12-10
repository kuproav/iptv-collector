package com.iptvcollector.core;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;

/**
 * Keeps the remote-dpad helper alive and up to date.
 *
 * <p>The "mouse" button of the TX5 remote never reaches Android: it switches
 * the remote itself into an air-mouse mode where the crosshair sends relative
 * motion and Android draws a pointer instead of moving the focus. The helper
 * grabs that input node and turns the motion back into ordinary D-pad steps,
 * so the button becomes harmless.
 *
 * <p>The helper needs root (input node access and /dev/uinput), so it is
 * installed to /data/local/tmp and started through su. The installed copy is
 * compared with the asset by content hash: after an app update the old daemon
 * is stopped and replaced instead of being kept forever just because a file
 * of that name already existed.
 */
public final class RemoteDpad {

    private static final String TAG = "remote-dpad";
    private static final String ASSET = "remote-dpad";
    private static final String TARGET = "/data/local/tmp/remote-dpad";
    private static final String SU = "/system/bin/su";
    private static final long RETRY_MS = 5 * 60_000L;

    private static volatile long lastCheck;
    private static volatile String lastHash;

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
            byte[] data = readAsset(ctx);
            if (data == null) {
                Logx.w(TAG, "помощник не найден в assets");
                return;
            }
            String hash = md5(data);
            boolean current = hash.equals(installedHash());
            if (current && isRunning()) {
                return;                       // already in place
            }
            File local = writeLocal(ctx, data, hash);
            if (local == null) {
                Logx.w(TAG, "не удалось распаковать помощника");
                return;
            }
            if (!current) {
                // A running binary cannot be overwritten: stop the old daemon.
                exec(SU, "0", "pkill", "-x", "remote-dpad");
                sleep(500);
                int copied = exec(SU, "0", "cp", local.getAbsolutePath(), TARGET);
                if (copied != 0) {
                    Logx.w(TAG, "не удалось установить " + TARGET + " (код " + copied + ")");
                    return;
                }
                exec(SU, "0", "chmod", "755", TARGET);
                Logx.i(TAG, "помощник обновлён");
            } else if (exec(SU, "0", "test", "-x", TARGET) != 0) {
                int copied = exec(SU, "0", "cp", local.getAbsolutePath(), TARGET);
                if (copied != 0) {
                    Logx.w(TAG, "не удалось установить " + TARGET + " (код " + copied + ")");
                    return;
                }
                exec(SU, "0", "chmod", "755", TARGET);
            }
            if (isRunning()) {
                return;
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

    /** MD5 of the installed helper, or "" when it is missing or unreadable. */
    private static String installedHash() {
        String out = output(SU, "0", "md5sum", TARGET);
        if (out == null) {
            return "";
        }
        String line = out.trim();
        int space = line.indexOf(' ');
        if (space <= 0) {
            return "";
        }
        return line.substring(0, space).toLowerCase(java.util.Locale.ROOT);
    }

    private static byte[] readAsset(Context ctx) {
        InputStream in = null;
        try {
            in = ctx.getAssets().open(ASSET);
            ByteArrayOutputStream buf = new ByteArrayOutputStream(16384);
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return buf.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            close(in);
        }
    }

    /** Writes the asset into the app's private directory once per process. */
    private static File writeLocal(Context ctx, byte[] data, String hash) {
        try {
            File file = new File(ctx.getFilesDir(), ASSET);
            if (hash.equals(lastHash) && file.length() == data.length) {
                return file;
            }
            OutputStream out = new FileOutputStream(file);
            try {
                out.write(data);
            } finally {
                close(out);
            }
            file.setExecutable(true, false);
            lastHash = hash;
            return file;
        } catch (Exception e) {
            return null;
        }
    }

    private static String md5(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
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
