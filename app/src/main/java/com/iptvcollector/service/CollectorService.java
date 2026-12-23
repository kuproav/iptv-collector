package com.iptvcollector.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import com.iptvcollector.R;
import com.iptvcollector.core.CollectorEngine;
import com.iptvcollector.core.Config;
import com.iptvcollector.core.LogoStore;
import com.iptvcollector.core.Logx;
import com.iptvcollector.core.NetworkJob;
import com.iptvcollector.core.PlaylistFiles;
import com.iptvcollector.core.PlaylistGenerator;
import com.iptvcollector.core.RemoteDpad;
import com.iptvcollector.core.Scheduler;
import com.iptvcollector.core.ServiceControl;
import com.iptvcollector.core.ServiceState;
import com.iptvcollector.core.StatusJson;
import com.iptvcollector.core.UpdateChecker;
import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.httpserver.LocalHttpServer;
import com.iptvcollector.ui.MainActivity;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Foreground service that owns the collector thread and the local HTTP server.
 * START_STICKY + alarms + boot receiver keep it alive across restarts.
 */
public class CollectorService extends Service {

    public static final String ACTION_START = "com.iptvcollector.action.START";
    public static final String ACTION_STOP = "com.iptvcollector.action.STOP";
    public static final String ACTION_TICK = "com.iptvcollector.action.TICK";
    public static final String ACTION_UPDATE_NOW = "com.iptvcollector.action.UPDATE_NOW";
    public static final String ACTION_CHECK_CURATED = "com.iptvcollector.action.CHECK_CURATED";
    /** Writes the playlist again without checking anything. */
    public static final String ACTION_REBUILD = "com.iptvcollector.action.REBUILD";
    public static final String ACTION_RESTART_HTTP = "com.iptvcollector.action.RESTART_HTTP";

    private static final String CHANNEL_ID = "collector";
    private static final int NOTIFICATION_ID = 100;
    private static final String WAKE_TAG = "iptv:collector";

    private ExecutorService worker;
    private LocalHttpServer httpServer;
    private PowerManager.WakeLock wakeLock;
    private CollectorEngine engine;
    private volatile boolean foregroundStarted;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile long lastNetworkUp;

    @Override
    public void onCreate() {
        super.onCreate();
        Logx.init(this);
        ServiceState.setRunning(true);
        createChannel();
        startForegroundCompat(buildNotification("Запуск…"));
        worker = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "collector");
                t.setPriority(Thread.MIN_PRIORITY + 2);
                return t;
            }
        });
        engine = new CollectorEngine(this);
        // The HTTP server comes before any import: the player may already be
        // opening /playlist.m3u while the first source refresh is running.
        ensureHttpServer();
        NetworkJob.ensure(this);
        registerNetworkCallback();
        ensureRemoteDpad();
        UpdateChecker.ensure(this);
        Logx.i("service", "Служба запущена");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START
                : (intent.getAction() == null ? ACTION_START : intent.getAction());
        if (ACTION_STOP.equals(action)) {
            Config.setEnabled(this, false);
            Scheduler.cancel(this);
            Logx.i("service", "Служба остановлена пользователем");
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        Config.setEnabled(this, true);
        ensureForeground();
        if (ACTION_RESTART_HTTP.equals(action)) {
            restartHttpServer();
            Scheduler.scheduleNext(this);
            return START_STICKY;
        }
        ensureHttpServer();
        ensureRemoteDpad();
        if (ACTION_REBUILD.equals(action)) {
            // queued behind a running pass, so the last word is always ours
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    engine.generatePlaylist();
                    updateNotification(summaryText());
                }
            });
            Scheduler.scheduleNext(this);
            return START_STICKY;
        }
        final boolean manual = ACTION_UPDATE_NOW.equals(action);
        final boolean curated = ACTION_CHECK_CURATED.equals(action);
        if (engine != null && engine.isBusy()) {
            // A long task (usually a big XMLTV guide) is already running. Do not
            // queue another pass or keep short alarms firing: check again later.
            Logx.i("service", "Обновление уже идёт — следующая попытка позже");
            Scheduler.scheduleAt(this, System.currentTimeMillis() + 120_000L);
            return START_STICKY;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                doWork(manual, curated);
            }
        });
        Scheduler.scheduleNext(this);
        return START_STICKY;
    }

    private void doWork(boolean manual, boolean curated) {
        acquireWakeLock();
        try {
            ServiceState.setPhase(curated ? "curated" : (manual ? "manual" : "auto"));
            updateNotification(curated ? "Проверка каналов каталога…"
                    : (manual ? "Обновление по запросу…" : "Проверка каналов…"));
            if (curated) {
                engine.checkCuratedNow();
            } else {
                engine.runDueTasks(manual);
            }
        } catch (Throwable t) {
            Logx.e("service", "Сбой: " + t.getClass().getSimpleName());
        } finally {
            releaseWakeLock();
            ServiceState.setPhase("");
            updateNotification(summaryText());
        }
    }

    private String summaryText() {
        try {
            SQLiteDatabase db = Db.get(this).getReadableDatabase();
            int curatedOk = ChannelDao.countCuratedByStatus(db, ChannelDao.STATUS_OK);
            long last = com.iptvcollector.db.KvDao.getLong(db,
                    PlaylistGenerator.KV_LAST_TIME, 0);
            String when = last > 0
                    ? new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(last))
                    : "—";
            return "Каталог: " + curatedOk + " доступно • плейлист " + when;
        } catch (Throwable t) {
            return "Работает";
        }
    }

    // ---------------------------------------------------------------- network

    /**
     * The manifest receiver for {@code CONNECTIVITY_CHANGE} is never called on
     * API 26+: implicit broadcasts are not delivered to apps targeting 34. A
     * runtime callback replaces it, so a box that boots before Wi-Fi is up
     * still runs its first pass as soon as the network validates.
     */
    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(
                    Context.CONNECTIVITY_SERVICE);
            if (cm == null || networkCallback != null) {
                return;
            }
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    onNetworkUp();
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (caps != null
                            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        onNetworkUp();
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 24) {
                cm.registerDefaultNetworkCallback(networkCallback);
            } else {
                cm.registerNetworkCallback(new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(), networkCallback);
            }
            Logx.i("net", "Слежение за сетью включено");
        } catch (Throwable t) {
            networkCallback = null;
            Logx.w("net", "Слежение за сетью не включено: " + t.getClass().getSimpleName());
        }
    }

    private void unregisterNetworkCallback() {
        ConnectivityManager.NetworkCallback cb = networkCallback;
        networkCallback = null;
        if (cb == null) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(
                    Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.unregisterNetworkCallback(cb);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Network validated: catch up with the schedule, at most once a minute. */
    private void onNetworkUp() {
        long now = System.currentTimeMillis();
        if (now - lastNetworkUp < 60_000L) {
            return;
        }
        lastNetworkUp = now;
        Logx.i("net", "Сеть доступна — проверяю расписание");
        try {
            ServiceControl.tick(this);
        } catch (Throwable t) {
            Logx.w("net", "Проверка после появления сети не запущена: "
                    + t.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------------- server

    private synchronized void ensureHttpServer() {
        if (httpServer != null && httpServer.isRunning()) {
            return;
        }
        startHttpServer();
    }

    private synchronized void restartHttpServer() {
        if (httpServer != null) {
            httpServer.stop();
            httpServer = null;
        }
        startHttpServer();
    }

    private synchronized void startHttpServer() {
        int port = Config.port(this);
        LocalHttpServer server = new LocalHttpServer(port, new LocalHttpServer.Resources() {
            @Override
            public File playlistFile() {
                return PlaylistFiles.playlist(CollectorService.this);
            }

            @Override
            public File epgFile() {
                return PlaylistFiles.epg(CollectorService.this);
            }

            @Override
            public File logoFile(String key, String name) {
                try {
                    return LogoStore.resolve(CollectorService.this, key, name);
                } catch (Throwable t) {
                    return null;
                }
            }

            @Override
            public String statusJson() {
                return StatusJson.build(CollectorService.this);
            }
        }, new LocalHttpServer.Logger() {
            @Override
            public void log(String message) {
                Log.w("IPTVCollector", "http: " + message);
            }
        });
        try {
            server.start();
            httpServer = server;
            Logx.i("http", "Локальный сервер: http://127.0.0.1:" + port + "/playlist.m3u");
        } catch (Throwable t) {
            httpServer = null;
            Logx.e("http", "Не удалось открыть порт " + port + ": "
                    + t.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------- notification

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationManager nm =
                        (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                            getString(R.string.notif_channel_name),
                            NotificationManager.IMPORTANCE_LOW);
                    ch.setShowBadge(false);
                    ch.enableVibration(false);
                    ch.setSound(null, null);
                    nm.createNotificationChannel(ch);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, flags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_LOW);
        return b.build();
    }

    /**
     * Starts the remote-dpad helper in the background. It needs root and is
     * idempotent, so calling it on every service start is fine.
     */
    private void ensureRemoteDpad() {
        final Context ctx = getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                RemoteDpad.ensure(ctx);
            }
        }, "remote-dpad");
        t.setDaemon(true);
        t.start();
    }

    private void startForegroundCompat(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
            foregroundStarted = true;
        } catch (Throwable t) {
            Log.w("IPTVCollector", "startForeground: " + t);
        }
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {
        }
        foregroundStarted = false;
    }

    private void ensureForeground() {
        if (!foregroundStarted) {
            startForegroundCompat(buildNotification(summaryText()));
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(text));
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------- lifecycle

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG);
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null) {
                wakeLock.acquire(15 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        if (Config.enabled(this)) {
            Scheduler.scheduleRestart(this);
            Scheduler.scheduleNext(this);
            Logx.w("service", "Задача удалена — запланирован перезапуск");
        }
    }

    @Override
    public void onDestroy() {
        ServiceState.setRunning(false);
        ServiceState.setPhase("");
        releaseWakeLock();
        unregisterNetworkCallback();
        if (httpServer != null) {
            httpServer.stop();
            httpServer = null;
        }
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
        if (Config.enabled(this)) {
            // Android killed us or the user swiped the app away: come back.
            Scheduler.scheduleRestart(this);
            Scheduler.scheduleNext(this);
        }
        Logx.i("service", "Служба завершена");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
