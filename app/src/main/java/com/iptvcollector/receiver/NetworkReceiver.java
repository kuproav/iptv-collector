package com.iptvcollector.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

import com.iptvcollector.core.Config;
import com.iptvcollector.core.Logx;
import com.iptvcollector.core.ServiceControl;

/** Recovers automatically after a network outage. */
public class NetworkReceiver extends BroadcastReceiver {

    private static long lastAttempt;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) {
            return;
        }
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            if (info == null || !info.isConnected()) {
                return;
            }
            if (!Config.enabled(context)) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastAttempt < 60_000L) {
                return;
            }
            lastAttempt = now;
            Logx.init(context);
            Logx.i("net", "Сеть доступна — проверка расписания");
            ServiceControl.tick(context);
        } catch (Throwable ignored) {
        }
    }
}
