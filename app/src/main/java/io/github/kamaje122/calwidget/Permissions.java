package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.List;

/**
 * Everything that has to be allowed on the phone for the app to work fully. The phone can take some of it back
 * when the app is updated, so this is looked through after every update.
 */
final class Permissions {

    static final class Item {
        final String key;
        final String title;
        final String why;
        final boolean on;
        /** What the phone asks for in a window of its own; empty when there is only a switch in its settings. */
        final String[] ask;
        final Intent settings;

        private Item(String key, String title, String why, boolean on, String[] ask, Intent settings) {
            this.key = key;
            this.title = title;
            this.why = why;
            this.on = on;
            this.ask = ask;
            this.settings = settings;
        }
    }

    static final int NOTIFICATION_ID = 910_950;

    private static final String PREFS = "km_permissions";
    private static final String KEY_CHECKED_VERSION = "checkedVersion";
    private static final String KEY_IGNORED = "ignored_";

    private Permissions() {
    }

    static List<Item> all(Context context) {
        Uri app = Uri.parse("package:" + context.getPackageName());
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app);
        List<Item> out = new ArrayList<>();
        out.add(new Item("calendar", "日曆", "讀取和修改手機裡的 Google 日曆",
                CalendarDataRepository.hasReadPermission(context) && CalendarDataRepository.hasWritePermission(context),
                new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR}, details));
        if (AppPrefs.getNotifMode(context) != AppPrefs.NOTIF_MODE_OFF) {
            boolean askable = Build.VERSION.SDK_INT >= 33 && !isGranted(context, Manifest.permission.POST_NOTIFICATIONS);
            out.add(new Item("notifications", "通知", "行程提醒，以及鬧鐘的「停止」按鈕",
                    EventReminderManager.canPostNotifications(context),
                    askable ? new String[]{Manifest.permission.POST_NOTIFICATIONS} : new String[0],
                    new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName())));
        }
        if (Build.VERSION.SDK_INT >= 34) {
            out.add(new Item("fullScreen", "全螢幕通知", "鎖定畫面時，鬧鐘會自動亮起並顯示「停止」",
                    EventAlarmManager.canShowFullScreen(context), new String[0],
                    new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app)));
        }
        AlarmManager am = context.getSystemService(AlarmManager.class);
        out.add(new Item("exactAlarm", "鬧鐘和提醒", "提醒和鬧鐘準時響，不會晚到",
                am == null || am.canScheduleExactAlarms(), new String[0],
                new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, app)));
        if (Features.on(context, Features.VOICE) && SpeechRecognizer.isRecognitionAvailable(context)) {
            out.add(new Item("microphone", "麥克風", "用說的新增、修改行程",
                    isGranted(context, Manifest.permission.RECORD_AUDIO),
                    new String[]{Manifest.permission.RECORD_AUDIO}, details));
        }
        out.add(new Item("install", "安裝不明應用程式", "直接在 App 裡更新到新版",
                context.getPackageManager().canRequestPackageInstalls(), new String[0],
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, app)));
        return out;
    }

    private static boolean isGranted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** What is switched off, without what the user does not want to hear about. */
    static List<Item> missing(Context context) {
        List<Item> out = new ArrayList<>();
        for (Item item : all(context)) {
            if (!item.on && !isIgnored(context, item)) out.add(item);
        }
        return out;
    }

    static String names(List<Item> items) {
        List<String> names = new ArrayList<>();
        for (Item item : items) names.add(item.title);
        return String.join("、", names);
    }

    // ===================== After an update =====================

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isIgnored(Context context, Item item) {
        return sp(context).getBoolean(KEY_IGNORED + item.key, false);
    }

    static void setIgnored(Context context, Item item, boolean ignored) {
        sp(context).edit().putBoolean(KEY_IGNORED + item.key, ignored).apply();
    }

    /** Whether this version was not looked through yet and something is missing. */
    static boolean isDue(Context context) {
        if (sp(context).getInt(KEY_CHECKED_VERSION, 0) == AppUpdater.getCurrentVersionCode(context)) return false;
        if (!missing(context).isEmpty()) return true;
        markSeen(context);
        return false;
    }

    static void markSeen(Context context) {
        sp(context).edit().putInt(KEY_CHECKED_VERSION, AppUpdater.getCurrentVersionCode(context)).apply();
    }

    /** The app is closed while it is updated, so a notification says that it is done and what is missing. */
    static void notifyUpdated(Context context) {
        if (!EventReminderManager.canPostNotifications(context)) return; // it is shown when the app is opened
        List<Item> missing = missing(context);
        String version = "已更新到 " + AppUpdater.getCurrentVersionName(context);
        if (missing.isEmpty()) {
            EventReminderManager.postPlain(context, NOTIFICATION_ID, version, "權限都開好了，點一下打開行事曆。",
                    new Intent(context, MainActivity.class), true);
        } else {
            EventReminderManager.postPlain(context, NOTIFICATION_ID,
                    version + "，有 " + missing.size() + " 個權限要開啟",
                    names(missing) + "。點一下就能開啟。", new Intent(context, PermissionsActivity.class), false);
        }
    }
}
