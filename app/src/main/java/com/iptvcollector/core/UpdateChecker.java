package com.iptvcollector.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import com.iptvcollector.BuildConfig;
import com.iptvcollector.R;
import com.iptvcollector.net.Net;
import com.iptvcollector.receiver.InstallResultReceiver;
import com.iptvcollector.ui.MainActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * Self-update from GitHub Releases.
 *
 * <p>The repository is compiled into the APK as {@link BuildConfig#UPDATE_REPO}
 * ("owner/repo"). CI passes it as {@code -PupdateRepo=owner/repo}, so a build
 * made on GitHub always looks at the repository it was built from, and a local
 * build simply has updates disabled.
 *
 * <p>Only an APK signed with the same certificate as the running app is
 * installed: a replaced asset on the release page cannot hijack the box.
 *
 * <p>On a rooted box the update is installed silently through {@code su pm
 * install}; elsewhere the system installer is opened and the user confirms once.
 */
public final class UpdateChecker {

    private static final String TAG = "update";
    private static final String PREFS = "iptv_update";
    private static final String KEY_LAST_CHECK = "last_check";
    private static final String KEY_NOTIFIED = "notified_version";
    private static final String KEY_SKIPPED = "skipped_version";

    private static final String API = "https://api.github.com/repos/";
    private static final long CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L;
    private static final long MAX_APK_BYTES = 40L * 1024 * 1024;
    private static final String CHANNEL_ID = "updates";
    private static final int NOTIFICATION_ID = 200;
    private static final String ACTION_INSTALL_RESULT = "com.iptvcollector.action.INSTALL_RESULT";

    private static volatile Boolean rootCache;

    private UpdateChecker() {
    }

    /** What the latest release page says. */
    public static final class Release {
        public String version = "";
        public String apkUrl = "";
        public long apkSize;
        public String notes = "";
        public String error = "";

        public boolean ok() {
            return error.isEmpty() && !version.isEmpty() && !apkUrl.isEmpty();
        }
    }

    // --------------------------------------------------------------- public

    /**
     * Background check used by the service: at most every 12 hours. Installs
     * silently on a rooted box and posts a notification elsewhere.
     */
    public static void ensure(Context context) {
        final Context app = context.getApplicationContext();
        if (!configured()) {
            return;
        }
        if (System.currentTimeMillis() - prefs(app).getLong(KEY_LAST_CHECK, 0)
                < CHECK_INTERVAL_MS) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    runAutomatic(app);
                } catch (Throwable e) {
                    Logx.w(TAG, "автопроверка не удалась: " + e.getClass().getSimpleName());
                }
            }
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    /** Blocking network check, used by the UI. */
    public static Release check(Context context) {
        Release r = new Release();
        if (!configured()) {
            r.error = "не настроен адрес репозитория";
            return r;
        }
        try {
            String url = API + BuildConfig.UPDATE_REPO + "/releases/latest";
            String body = Net.getTextBlocking(url, 512 * 1024, 8000, 8000);
            if (body.isEmpty()) {
                r.error = "нет ответа от GitHub";
                return r;
            }
            JSONObject o = new JSONObject(body);
            r.version = cleanVersion(o.optString("tag_name", ""));
            r.notes = o.optString("body", "");
            if (r.version.isEmpty()) {
                r.version = cleanVersion(o.optString("name", ""));
            }
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) {
                        continue;
                    }
                    String name = a.optString("name", "");
                    if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        r.apkUrl = a.optString("browser_download_url", "");
                        r.apkSize = a.optLong("size", 0);
                        break;
                    }
                }
            }
            if (r.version.isEmpty()) {
                r.error = "в последнем релизе нет версии";
            } else if (r.apkUrl.isEmpty()) {
                r.error = "в последнем релизе нет APK";
            }
        } catch (Throwable e) {
            r.error = "ошибка сети: " + e.getClass().getSimpleName();
        }
        return r;
    }

    /** True when {@code release} is newer than the running build. */
    public static boolean isNewer(String releaseVersion) {
        int[] remote = parse(releaseVersion);
        int[] local = parse(BuildConfig.VERSION_NAME);
        for (int i = 0; i < Math.max(remote.length, local.length); i++) {
            int a = i < remote.length ? remote[i] : 0;
            int b = i < local.length ? local[i] : 0;
            if (a != b) {
                return a > b;
            }
        }
        return false;
    }

    /** Downloads the APK next to the app data and verifies its signature. */
    public static File download(Context context, Release release) {
        if (release == null || !release.ok()) {
            return null;
        }
        Context app = context.getApplicationContext();
        File target = new File(app.getFilesDir(), "update-" + release.version + ".apk");
        if (target.isFile() && target.length() > 0
                && (release.apkSize <= 0 || target.length() == release.apkSize)
                && signatureMatches(app, target.getAbsolutePath())) {
            return target;                      // already downloaded
        }
        File part = new File(target.getAbsolutePath() + ".part");
        final OutputStream out;
        try {
            out = new FileOutputStream(part);
        } catch (Throwable e) {
            return null;
        }
        try {
            Net.Response response = Net.fetch(release.apkUrl,
                    Net.headers("Accept", "application/octet-stream"),
                    10000, 20000, MAX_APK_BYTES, new Net.BodySink() {
                        @Override
                        public void read(InputStream in, Net.Response meta) {
                            try {
                                byte[] buf = new byte[16384];
                                int n;
                                while ((n = in.read(buf)) > 0) {
                                    out.write(buf, 0, n);
                                }
                            } catch (Throwable e) {
                                throw new RuntimeException(e);
                            }
                        }
                    });
            if (!response.ok()) {
                part.delete();
                return null;
            }
        } catch (Throwable e) {
            part.delete();
            return null;
        } finally {
            Net.closeQuietly(out);
        }
        if (release.apkSize > 0 && part.length() != release.apkSize) {
            part.delete();
            return null;
        }
        if (!signatureMatches(app, part.getAbsolutePath())) {
            part.delete();
            Logx.w(TAG, "скачанный APK подписан другим ключом — отклонён");
            return null;
        }
        if (target.exists() && !target.delete()) {
            part.delete();
            return null;
        }
        if (!part.renameTo(target)) {
            part.delete();
            return null;
        }
        return target;
    }

    /**
     * Installs the downloaded APK. Returns true when a silent root install was
     * started; false means the system installer was opened instead.
     */
    public static boolean install(Context context, File apk) {
        if (apk == null || !apk.isFile()) {
            return false;
        }
        if (isRooted()) {
            return installAsRoot(context, apk);
        }
        return installWithSession(context, apk);
    }

    /** Called from the notification tap. */
    public static void installLatestDownloaded(Context context) {
        File[] files = context.getFilesDir().listFiles();
        File best = null;
        if (files != null) {
            for (File f : files) {
                if (f.getName().startsWith("update-") && f.getName().endsWith(".apk")
                        && (best == null || f.lastModified() > best.lastModified())) {
                    best = f;
                }
            }
        }
        if (best != null) {
            install(context, best);
        }
    }

    public static boolean isRooted() {
        Boolean cached = rootCache;
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean root = execQuietly("su", "0", "id").contains("uid=0");
        rootCache = Boolean.valueOf(root);
        return root;
    }

    // -------------------------------------------------------------- internal

    private static boolean configured() {
        String repo = BuildConfig.UPDATE_REPO;
        return repo != null && repo.indexOf('/') > 0 && !repo.startsWith("OWNER/");
    }

    private static void runAutomatic(Context app) {
        Release release = check(app);
        prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
        if (!release.ok() || !isNewer(release.version)) {
            return;
        }
        if (release.version.equals(prefs(app).getString(KEY_NOTIFIED, ""))) {
            return;                            // already told the user
        }
        Logx.i(TAG, "доступна версия " + release.version);
        File apk = download(app, release);
        if (apk == null) {
            Logx.w(TAG, "не удалось скачать обновление");
            return;
        }
        if (isRooted()) {
            Logx.i(TAG, "тихая установка " + release.version);
            installAsRoot(app, apk);
        } else {
            prefs(app).edit().putString(KEY_NOTIFIED, release.version).apply();
            notifyReady(app, release.version);
        }
    }

    private static boolean installAsRoot(Context context, File apk) {
        try {
            String tmp = "/data/local/tmp/iptv-update.apk";
            String copy = "cp '" + apk.getAbsolutePath() + "' " + tmp
                    + " && chmod 644 " + tmp + " && echo OK";
            if (!execQuietly("su", "0", "sh", "-c", copy).contains("OK")) {
                return false;
            }
            // Detach the install: the package manager kills this process when the
            // update lands, and a child shell would die with it.
            String cmd = "(sleep 2; pm install -r " + tmp
                    + "; echo $? > /data/local/tmp/iptv-update.rc) >/dev/null 2>&1 &";
            execQuietly("su", "0", "sh", "-c", cmd);
            Logx.i(TAG, "установка запущена через su");
            return true;
        } catch (Throwable e) {
            Logx.w(TAG, "su install: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean installWithSession(Context context, File apk) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInstaller installer = pm.getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(
                            PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int id = installer.createSession(params);
            PackageInstaller.Session session = installer.openSession(id);
            try {
                InputStream in = new FileInputStream(apk);
                try {
                    OutputStream out = session.openWrite("base.apk", 0, apk.length());
                    try {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                        session.fsync(out);
                    } finally {
                        Net.closeQuietly(out);
                    }
                } finally {
                    Net.closeQuietly(in);
                }
                Intent result = new Intent(context, InstallResultReceiver.class)
                        .setAction(ACTION_INSTALL_RESULT);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent pending = PendingIntent.getBroadcast(context, id, result, flags);
                session.commit(pending.getIntentSender());
            } finally {
                session.close();
            }
            return false;
        } catch (Throwable e) {
            Logx.w(TAG, "session install: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static void notifyReady(Context context, String version) {
        try {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                        "Обновления", NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(context, MainActivity.class)
                    .putExtra(MainActivity.EXTRA_INSTALL_UPDATE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pending = PendingIntent.getActivity(context, 0, open, flags);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("IPTV Collector " + version)
                    .setContentText("Обновление скачано — нажмите, чтобы установить")
                    .setContentIntent(pending)
                    .setAutoCancel(true);
            nm.notify(NOTIFICATION_ID, builder.build());
        } catch (Throwable e) {
            Logx.w(TAG, "notification: " + e.getClass().getSimpleName());
        }
    }

    private static boolean signatureMatches(Context context, String path) {
        try {
            PackageManager pm = context.getPackageManager();
            // Ask for both APIs: on Android 9 getPackageArchiveInfo() leaves
            // signingInfo empty for an APK that is not installed yet, while
            // the legacy signatures field is filled. Newer releases fill both.
            int flags = PackageManager.GET_SIGNATURES;
            if (Build.VERSION.SDK_INT >= 28) {
                flags |= PackageManager.GET_SIGNING_CERTIFICATES;
            }
            PackageInfo candidate = pm.getPackageArchiveInfo(path, flags);
            if (candidate == null && Build.VERSION.SDK_INT >= 28) {
                candidate = pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES);
            }
            PackageInfo self = pm.getPackageInfo(context.getPackageName(), flags);
            if (candidate == null || self == null) {
                return false;
            }
            Signature[] a = signatures(candidate);
            Signature[] b = signatures(self);
            if (a.length == 0 || b.length == 0) {
                Logx.w(TAG, "подпись не прочитана: скачанный " + a.length
                        + ", установленный " + b.length);
                return false;
            }
            for (Signature x : a) {
                for (Signature y : b) {
                    if (x.equals(y)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable e) {
            Logx.w(TAG, "проверка подписи: " + e.getClass().getSimpleName());
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signatures(PackageInfo info) {
        java.util.List<Signature> out = new java.util.ArrayList<Signature>();
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            Signature[] s = info.signingInfo.getApkContentsSigners();
            if (s != null) {
                for (Signature one : s) {
                    if (!out.contains(one)) {
                        out.add(one);
                    }
                }
            }
        }
        if (info.signatures != null) {
            for (Signature one : info.signatures) {
                if (!out.contains(one)) {
                    out.add(one);
                }
            }
        }
        return out.toArray(new Signature[0]);
    }

    private static String execQuietly(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, "UTF-8"));
            }
            p.waitFor();
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private static String cleanVersion(String raw) {
        String v = raw == null ? "" : raw.trim();
        while (!v.isEmpty() && !Character.isDigit(v.charAt(0))) {
            v = v.substring(1);
        }
        int end = 0;
        while (end < v.length()
                && (Character.isDigit(v.charAt(end)) || v.charAt(end) == '.')) {
            end++;
        }
        return v.substring(0, end);
    }

    private static int[] parse(String version) {
        String v = cleanVersion(version);
        if (v.isEmpty()) {
            return new int[0];
        }
        String[] parts = v.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (Throwable e) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Visible for tests. */
    static boolean sameVersion(String a, String b) {
        return Arrays.equals(parse(a), parse(b));
    }

    /**
     * Compares two versions numerically: positive when {@code a} is newer than
     * {@code b}, negative when older, zero when equal. Visible for tests, so a
     * version bump does not need the test file to be edited.
     */
    static int compare(String a, String b) {
        int[] x = parse(a);
        int[] y = parse(b);
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int m = i < x.length ? x[i] : 0;
            int n = i < y.length ? y[i] : 0;
            if (m != n) {
                return m > n ? 1 : -1;
            }
        }
        return 0;
    }
}
