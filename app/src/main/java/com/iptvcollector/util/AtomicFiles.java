package com.iptvcollector.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Atomic file replacement. On Android/Linux {@code File.renameTo} maps to
 * rename(2), so readers either see the complete old file or the complete new
 * one - never a partially written playlist.
 */
public final class AtomicFiles {

    private AtomicFiles() {
    }

    public static boolean writeText(File target, String text, File backup) {
        return write(target, text == null ? new byte[0] : utf8(text), backup);
    }

    public static boolean writeBytes(File target, byte[] data, File backup) {
        return write(target, data, backup);
    }

    private static boolean write(File target, byte[] data, File backup) {
        if (target == null || data == null) {
            return false;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return false;
        }
        File tmp = new File(target.getPath() + ".tmp");
        OutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(data);
            out.flush();
            if (out instanceof FileOutputStream) {
                ((FileOutputStream) out).getFD().sync();
            }
        } catch (Exception e) {
            closeQuietly(out);
            tmp.delete();
            return false;
        } finally {
            closeQuietly(out);
        }
        if (tmp.length() != data.length) {
            tmp.delete();
            return false;
        }
        if (backup != null && target.exists() && target.length() > 0) {
            File backupTmp = new File(backup.getPath() + ".tmp");
            try {
                copy(target, backupTmp);
                replace(backupTmp, backup);
            } catch (Exception e) {
                backupTmp.delete();
                // backup failure must not block a valid new playlist
            }
        }
        return replace(tmp, target);
    }

    private static boolean replace(File from, File to) {
        if (from.renameTo(to)) {
            return true;
        }
        // Windows/JVM: rename does not replace an existing file.
        if (to.exists() && !to.delete()) {
            return false;
        }
        return from.renameTo(to);
    }

    /**
     * Publishes an already-written temporary file, keeping the previous version
     * as a backup. Used for the (possibly large) EPG guide.
     */
    public static boolean publish(File tmp, File target, File backup) {
        if (tmp == null || !tmp.exists() || tmp.length() == 0) {
            return false;
        }
        if (backup != null && target.exists() && target.length() > 0) {
            File backupTmp = new File(backup.getPath() + ".tmp");
            try {
                copy(target, backupTmp);
                replace(backupTmp, backup);
            } catch (Exception e) {
                backupTmp.delete();
            }
        }
        return replace(tmp, target);
    }

    public static void copy(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(from);
            out = new FileOutputStream(to);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            if (out instanceof FileOutputStream) {
                ((FileOutputStream) out).getFD().sync();
            }
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    public static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            return s.getBytes();
        }
    }

    public static String readUtf8(File f, int maxBytes) {
        if (f == null || !f.exists() || f.length() == 0) {
            return "";
        }
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bos.size() < maxBytes) {
                bos.write(buf, 0, Math.min(n, maxBytes - bos.size()));
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            closeQuietly(in);
        }
    }
}
