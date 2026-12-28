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
        if (status == PackageInstaller.STATUS_SUCCESS) return;
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) { // the phone shows nothing for these
            AppUpdater.reportInstallProblem(installProblem(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)));
            return;
        }
        String apk = intent.getStringExtra(EXTRA_APK);
        if (apk != null && new File(apk).exists()) AppUpdater.openWithInstaller(context, new File(apk));
    }

    /** Says in plain words why the phone stopped, from its own text such as "INSTALL_FAILED_VERIFICATION_FAILURE: …". */
    static String installProblem(String reason) {
        if (reason != null && reason.contains("VERIFICATION")) {
            return "❌ 沒有更新：沒有通過手機的安全檢查（通常是 Google Play 安全防護）。"
                    + "\n再按一次「下載安裝新版」，出現掃描畫面時照著完成；"
                    + "還是不行的話，到 Play 商店 → 右上角頭像 → Play 安全防護，看有沒有這個 App 的紀錄。"
                    + "\n手機的原文：" + reason;
        }
        if (reason != null && reason.contains("User rejected")) return "已取消，沒有更新。";
        return "❌ 沒有更新：安裝中斷了，請再按一次「下載安裝新版」。"
                + (reason == null || reason.isEmpty() ? "" : "\n手機的原文：" + reason);
    }
}
