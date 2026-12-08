package com.iptvcollector.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.iptvcollector.core.Config;
import com.iptvcollector.core.Logx;
import com.iptvcollector.core.ServiceControl;

/** Restores the collector after boot, app update or a quick-boot event. */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        Logx.init(context);
        Logx.i("boot", "Получено событие: " + action);
        if (Config.enabled(context)) {
            ServiceControl.start(context);
        }
    }
}
