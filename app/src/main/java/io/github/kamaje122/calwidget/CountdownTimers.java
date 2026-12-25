package io.github.kamaje122.calwidget;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Several countdowns at once; each rings like an event alarm and says its own name. */
final class CountdownTimers {

    static final class Timer {
        int id;
        String name = "";
        int minutes;
        /** 0 while it is not running. */
        long endsAt;
    }

    static final String EXTRA_TIMER_ID = "km_timer_id";

    private static final String PREFS = "km_timers";
    private static final String KEY = "list";
    private static final int REQ_BASE = 950_000;

    private CountdownTimers() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static synchronized List<Timer> load(Context context) {
        List<Timer> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(context).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Timer t = new Timer();
                t.id = o.getInt("id");
                t.name = o.optString("name");
                t.minutes = o.optInt("minutes");
                t.endsAt = o.optLong("endsAt");
                out.add(t);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static void save(Context context, List<Timer> list) {
        JSONArray a = new JSONArray();
        try {
            for (Timer t : list) {
                a.put(new JSONObject().put("id", t.id).put("name", t.name)
                        .put("minutes", t.minutes).put("endsAt", t.endsAt));
            }
        } catch (JSONException e) {
            return;
        }
        sp(context).edit().putString(KEY, a.toString()).apply();
    }

    /** Adds a timer and starts it. */
    static synchronized Timer start(Context context, String name, int minutes) {
        List<Timer> list = load(context);
        Timer t = new Timer();
        for (Timer other : list) t.id = Math.max(t.id, other.id + 1);
        t.name = name;
        t.minutes = minutes;
        list.add(t);
        save(context, list);
        restart(context, t.id);
        return t;
    }

    static synchronized void restart(Context context, int id) {
        List<Timer> list = load(context);
        for (Timer t : list) {
            if (t.id != id) continue;
            t.endsAt = System.currentTimeMillis() + t.minutes * 60_000L;
            arm(context, t);
        }
        save(context, list);
    }

    static synchronized void stop(Context context, int id) {
        List<Timer> list = load(context);
        for (Timer t : list) {
            if (t.id != id) continue;
            t.endsAt = 0L;
            AlarmManager am = context.getSystemService(AlarmManager.class);
            if (am != null) am.cancel(fireIntent(context, t));
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(REQ_BASE + t.id);
        }
        save(context, list);
    }

    static synchronized void remove(Context context, int id) {
        stop(context, id);
        List<Timer> list = load(context);
        list.removeIf(t -> t.id == id);
        save(context, list);
    }

    /** After a restart of the phone: alarms are gone, what is due meanwhile rings now. */
    static synchronized void rearm(Context context) {
        for (Timer t : load(context)) if (t.endsAt > 0L) arm(context, t);
    }

    private static PendingIntent fireIntent(Context context, Timer t) {
        EventAlarmManager.Ring ring = new EventAlarmManager.Ring();
        ring.titles.add(t.name);
        ring.details.add("計時 " + t.minutes + " 分鐘到了");
        Intent fire = ring.writeTo(new Intent(context, EventAlarmReceiver.class)
                .setAction(EventAlarmManager.ACTION_FIRE_SNOOZED).putExtra(EXTRA_TIMER_ID, t.id));
        return PendingIntent.getBroadcast(context, REQ_BASE + t.id, fire,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void arm(Context context, Timer t) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent open = PendingIntent.getActivity(context, REQ_BASE + t.id,
                new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(t.endsAt, open), fireIntent(context, t));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t.endsAt, fireIntent(context, t));
        }
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null || !EventReminderManager.canPostNotifications(context)) return;
        EventAlarmService.ensureChannels(context);
        nm.notify(REQ_BASE + t.id, new Notification.Builder(context, EventAlarmService.CHANNEL_QUIET)
                .setSmallIcon(R.drawable.ic_stat_calendar_31)
                .setContentTitle(t.name)
                .setContentText("計時 " + t.minutes + " 分鐘")
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setShowWhen(true)
                .setWhen(t.endsAt)
                .setOngoing(true)
                .setContentIntent(open)
                .build());
    }

    /** Called when a timer rings. */
    static void finished(Context context, int id) {
        stop(context, id);
    }
}
