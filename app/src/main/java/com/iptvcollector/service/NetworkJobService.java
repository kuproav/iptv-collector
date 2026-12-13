package com.iptvcollector.service;

import android.app.job.JobParameters;
import android.app.job.JobService;

import com.iptvcollector.core.Config;
import com.iptvcollector.core.Logx;
import com.iptvcollector.core.NetworkJob;
import com.iptvcollector.core.ServiceControl;

/**
 * Receives the persisted "network is up" job and starts the collector.
 *
 * <p>Android delivers it after boot even though the app process is not running,
 * which is what makes the local HTTP server answer DRM Play on the first
 * launch instead of twenty seconds later.</p>
 */
public class NetworkJobService extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        try {
            Logx.init(this);
            if (Config.enabled(this)) {
                Logx.i("net", "Сеть доступна — запускаю службу");
                ServiceControl.start(this);
            }
        } catch (Throwable t) {
            Logx.w("net", "Запуск по сети не удался: " + t.getClass().getSimpleName());
        } finally {
            // Re-arm for the next boot: a persisted job fires once.
            NetworkJob.ensure(this);
            jobFinished(params, false);
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
