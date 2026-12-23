package com.iptvcollector.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import com.iptvcollector.BuildConfig;
import com.iptvcollector.R;
import com.iptvcollector.core.Config;
import com.iptvcollector.core.PlaylistFiles;
import com.iptvcollector.core.ServiceControl;
import com.iptvcollector.core.ServiceState;
import com.iptvcollector.core.Stats;
import com.iptvcollector.core.UpdateChecker;

import java.io.File;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Minimal TV-friendly main screen. */
public class MainActivity extends Activity {

    /** Set by the update notification: install the APK that is already on disk. */
    public static final String EXTRA_INSTALL_UPDATE = "install_update";

    private TextView statusLabel;
    private TextView tvVersion;
    private TextView tvCuratedTotal;
    private TextView tvCuratedAvailable;
    private TextView tvPlaylist;
    private TextView tvLastSource;
    private TextView tvLastValidation;
    private TextView tvLastPlaylist;
    private TextView tvProgress;
    private TextView tvPlaylistUrl;
    private TextView tvEpgUrl;
    private TextView tvUpdate;
    private Button btnToggle;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private volatile boolean alive;
    private volatile boolean loading;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (!alive) {
                return;
            }
            if (!loading) {
                loading = true;
                background.execute(new Runnable() {
                    @Override
                    public void run() {
                        final Stats stats;
                        try {
                            stats = Stats.load(MainActivity.this);
                        } catch (Throwable t) {
                            loading = false;
                            return;
                        }
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                loading = false;
                                if (alive) {
                                    apply(stats);
                                }
                            }
                        });
                    }
                });
            }
            handler.postDelayed(this, 2500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        statusLabel = (TextView) findViewById(R.id.status_label);
        tvVersion = (TextView) findViewById(R.id.tv_version);
        if (tvVersion != null) {
            tvVersion.setText(getString(R.string.app_version,
                    BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        }
        tvCuratedTotal = (TextView) findViewById(R.id.tv_curated_total);
        tvCuratedAvailable = (TextView) findViewById(R.id.tv_curated_available);
        tvPlaylist = (TextView) findViewById(R.id.tv_playlist);
        tvLastSource = (TextView) findViewById(R.id.tv_last_source);
        tvLastValidation = (TextView) findViewById(R.id.tv_last_validation);
        tvLastPlaylist = (TextView) findViewById(R.id.tv_last_playlist);
        tvProgress = (TextView) findViewById(R.id.tv_progress);
        tvPlaylistUrl = (TextView) findViewById(R.id.tv_playlist_url);
        tvEpgUrl = (TextView) findViewById(R.id.tv_epg_url);
        tvUpdate = (TextView) findViewById(R.id.tv_update);
        btnToggle = (Button) findViewById(R.id.btn_toggle);

        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (ServiceState.isRunning() || Config.enabled(MainActivity.this)) {
                    ServiceControl.stop(MainActivity.this);
                    Ui.toast(MainActivity.this, getString(R.string.service_stopped));
                } else {
                    ServiceControl.start(MainActivity.this);
                    Ui.toast(MainActivity.this, getString(R.string.service_started));
                }
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refresh.run();
                    }
                }, 600);
            }
        });

        findViewById(R.id.btn_update).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ServiceControl.updateNow(MainActivity.this);
                Ui.toast(MainActivity.this, getString(R.string.update_started));
            }
        });
        findViewById(R.id.btn_check_curated).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ServiceControl.checkCurated(MainActivity.this);
                Ui.toast(MainActivity.this, getString(R.string.check_curated_started));
            }
        });
        findViewById(R.id.btn_channels).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ChannelsActivity.class));
            }
        });
        findViewById(R.id.btn_stats).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, StatsActivity.class));
            }
        });
        findViewById(R.id.btn_sources).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SourcesActivity.class));
            }
        });
        findViewById(R.id.btn_settings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        findViewById(R.id.btn_logs).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, LogActivity.class));
            }
        });
        findViewById(R.id.btn_check_update).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkForUpdates();
            }
        });

        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_INSTALL_UPDATE, false)) {
            installDownloaded();
        }

        // First launch: configure everything and start working immediately.
        if (!Config.initialized(this) && !Config.enabled(this)) {
            Config.setEnabled(this, true);
            ServiceControl.start(this);
            Ui.toast(this, "Первая настройка запущена. Это может занять несколько минут.");
        }
        // On a TV box there is no touch screen: put the remote's focus on the
        // main action so the first D-pad press works without hunting around.
        findViewById(R.id.btn_update).requestFocus();
        requestNotificationPermission();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 5);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void apply(Stats s) {
        boolean running = s.serviceRunning;
        statusLabel.setText(running ? R.string.status_running : R.string.status_stopped);
        statusLabel.setTextColor(running ? Color.parseColor("#66BB6A")
                : Color.parseColor("#EF5350"));
        btnToggle.setText(running ? R.string.btn_stop : R.string.btn_start);

        // The catalogue is what the household watches. The database-wide
        // numbers (thousands of junk rows) belong to the statistics screen.
        tvCuratedTotal.setText(String.valueOf(s.curatedTotal));
        tvCuratedAvailable.setText(String.valueOf(s.curatedAvailable));
        tvPlaylist.setText(String.valueOf(s.playlistCount));

        tvLastSource.setText(getString(R.string.last_source_update, Ui.time(s.lastSourceUpdate)));
        tvLastValidation.setText(getString(R.string.last_validation, Ui.time(s.lastValidation)));
        tvLastPlaylist.setText(getString(R.string.last_playlist,
                Ui.time(s.lastPlaylistTime), s.playlistCount));

        String progress = s.progress;
        if (progress != null && !progress.isEmpty()) {
            tvProgress.setVisibility(View.VISIBLE);
            tvProgress.setText(progress);
        } else {
            tvProgress.setVisibility(View.GONE);
        }

        String playlistUrl = "http://127.0.0.1:" + Config.port(this) + "/playlist.m3u";
        tvPlaylistUrl.setText(getString(R.string.playlist_url, playlistUrl));

        if (s.epgExists) {
            String epgUrl = "http://127.0.0.1:" + Config.port(this) + "/epg.xml";
            tvEpgUrl.setText(getString(R.string.epg_url, epgUrl) + " • передач: "
                    + s.epgProgrammes);
        } else if (!Config.epgEnabled(this)) {
            tvEpgUrl.setText(R.string.epg_off);
        } else {
            tvEpgUrl.setText(R.string.epg_none);
        }

        if (s.total == 0 && s.progress.isEmpty() && !PlaylistFiles.playlist(this).exists()) {
            tvProgress.setVisibility(View.VISIBLE);
            tvProgress.setText("Идёт первая загрузка каналов. Плейлист появится через несколько "
                    + "минут.");
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_INSTALL_UPDATE, false)) {
            installDownloaded();
        }
    }

    // ------------------------------------------------------------- updates

    private void checkForUpdates() {
        showUpdate(getString(R.string.update_checking));
        background.execute(new Runnable() {
            @Override
            public void run() {
                final UpdateChecker.Release release = UpdateChecker.check(MainActivity.this);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!alive) {
                            return;
                        }
                        if (!release.ok()) {
                            showUpdate(getString(R.string.update_error, release.error));
                            return;
                        }
                        if (!UpdateChecker.isNewer(release.version)) {
                            showUpdate(getString(R.string.update_latest, BuildConfig.VERSION_NAME));
                            return;
                        }
                        showUpdate(getString(R.string.update_available, release.version));
                        download(release);
                    }
                });
            }
        });
    }

    private void download(final UpdateChecker.Release release) {
        background.execute(new Runnable() {
            @Override
            public void run() {
                final File apk = UpdateChecker.download(MainActivity.this, release);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!alive) {
                            return;
                        }
                        if (apk == null) {
                            showUpdate(getString(R.string.update_error, "скачивание"));
                            return;
                        }
                        showUpdate(getString(R.string.update_installing, release.version));
                        UpdateChecker.install(MainActivity.this, apk);
                    }
                });
            }
        });
    }

    private void installDownloaded() {
        background.execute(new Runnable() {
            @Override
            public void run() {
                UpdateChecker.installLatestDownloaded(MainActivity.this);
            }
        });
    }

    private void showUpdate(String text) {
        if (tvUpdate == null) {
            return;
        }
        tvUpdate.setVisibility(View.VISIBLE);
        tvUpdate.setText(text);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The collector may have been killed by the system while the app was in
        // the background (or replaced by a package update). Opening the screen is
        // a good moment to bring it back without asking the user anything.
        if (Config.enabled(this) && !ServiceState.isRunning()) {
            ServiceControl.start(this);
        }
        // Cheap (twice a day) self-update check; the service does the same.
        UpdateChecker.ensure(this);
        alive = true;
        handler.removeCallbacks(refresh);
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        alive = false;
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        handler.removeCallbacksAndMessages(null);
        background.shutdownNow();
        super.onDestroy();
    }
}
