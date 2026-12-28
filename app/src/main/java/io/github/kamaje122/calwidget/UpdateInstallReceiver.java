package io.github.kamaje122.calwidget;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import java.io.File;

/** Hears from the phone how the installation of an update goes on, see {@link AppUpdater#promptInstallApk}. */
public final class UpdateInstallReceiver extends BroadcastReceiver {

    static final String EXTRA_APK = "km_apk";

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        // Once it succeeded, the new version is told by the phone and shows a notification.
        if (status == PackageInstaller.STATUS_SUCCESS || status == PackageInstaller.STATUS_FAILURE_ABORTED) return;
        String apk = intent.getStringExtra(EXTRA_APK);
        if (apk != null && new File(apk).exists()) AppUpdater.openWithInstaller(context, new File(apk));
    }
}
