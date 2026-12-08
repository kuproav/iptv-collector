package com.iptvcollector.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import com.iptvcollector.core.Logx;

/**
 * Result of a PackageInstaller session started by {@link com.iptvcollector.core.UpdateChecker}.
 *
 * <p>On a non-root box Android answers {@link PackageInstaller#STATUS_PENDING_USER_ACTION}
 * and hands back the confirmation screen as an Intent: the app has to open it,
 * otherwise the install silently dies. On success nothing has to happen — the
 * APK is replaced and the MY_PACKAGE_REPLACED receiver brings the service back.
 */
public final class InstallResultReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                    Logx.i("update", "показан запрос на установку");
                } catch (Throwable e) {
                    Logx.w("update", "не удалось открыть установщик: "
                            + e.getClass().getSimpleName());
                }
            }
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Logx.i("update", "установка подтверждена");
        } else {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Logx.w("update", "установка отклонена: " + status + " " + message);
        }
    }
}
