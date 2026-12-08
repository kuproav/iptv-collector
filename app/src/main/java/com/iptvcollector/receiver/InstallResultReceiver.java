package com.iptvcollector.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import com.iptvcollector.core.Logx;

/**
 * Result of a PackageInstaller session started by {@link com.iptvcollector.core.UpdateChecker}.
 * Nothing has to happen on success: Android replaces the APK and the
 * MY_PACKAGE_REPLACED receiver brings the service back.
 */
public final class InstallResultReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Logx.i("update", "установка подтверждена");
        } else {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Logx.w("update", "установка отклонена: " + status + " " + message);
        }
    }
}
