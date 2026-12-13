package com.iptvcollector.core;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;

import com.iptvcollector.service.NetworkJobService;

/**
 * Persisted job that starts the collector once a network is available.
 *
 * <p>Cold boot order on the SberBox was: launcher 15:32:11 → DRM Play
 * 15:32:16 → collector 15:32:35. The player opened its playlist URL before the
 * service existed, and the manifest receiver for {@code CONNECTIVITY_CHANGE}
 * never fired at all (implicit broadcasts are not delivered to apps targeting
 * API 26+). A {@code setPersisted(true)} job with a network requirement is
 * delivered by the system right after boot as soon as the network validates,
 * so the service and its local HTTP server are up while the player is still
 * starting.</p>
 */
public final class NetworkJob {

    private static final int JOB_ID = 4211;

    private NetworkJob() {
    }

    /** Schedules the job once; safe to call from anywhere. */
    public static void ensure(Context c) {
        if (c == null || Build.VERSION.SDK_INT < 24) {
            return;
        }
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null || js.getPendingJob(JOB_ID) != null) {
                return;
            }
            JobInfo job = new JobInfo.Builder(JOB_ID,
                    new ComponentName(c, NetworkJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build();
            js.schedule(job);
            Logx.i("net", "Задача запуска по сети поставлена");
        } catch (Throwable t) {
            Logx.w("net", "Задача запуска по сети не поставлена: "
                    + t.getClass().getSimpleName());
        }
    }

    public static void cancel(Context c) {
        if (c == null || Build.VERSION.SDK_INT < 24) {
            return;
        }
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) {
                js.cancel(JOB_ID);
            }
        } catch (Throwable ignored) {
        }
    }
}
