package com.iptvcollector.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.iptvcollector.core.Config;
import com.iptvcollector.core.Logx;
import com.iptvcollector.core.ServiceControl;

/** Scheduled wake-up: hands control back to the foreground service. */
public class AlarmReceiver extends BroadcastReceiver {

    public static final String ACTION_TICK = "com.iptvcollector.action.ALARM_TICK";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) {
            return;
        }
        Logx.init(context);
        if (!Config.enabled(context)) {
            return;
        }
        Logx.i("alarm", "Плановый запуск");
        ServiceControl.tick(context);
    }
}
