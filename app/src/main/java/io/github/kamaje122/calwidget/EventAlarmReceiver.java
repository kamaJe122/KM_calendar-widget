package io.github.kamaje122.calwidget;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Receives due event alarms, starts the ringing service and arms the next alarm. */
public final class EventAlarmReceiver extends BroadcastReceiver {

    /** Slow calendar lookups must not delay the alarm; after this it rings with what was armed. */
    private static final long LOOKUP_TIMEOUT_MS = 3_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        final Context app = context.getApplicationContext();
        if (EventAlarmManager.ACTION_FIRE_SNOOZED.equals(intent.getAction())) {
            int timer = intent.getIntExtra(CountdownTimers.EXTRA_TIMER_ID, -1);
            if (timer >= 0) CountdownTimers.finished(app, timer);
            EventAlarmService.ring(app, EventAlarmManager.Ring.from(intent));
            return;
        }
        if (!EventAlarmManager.ACTION_FIRE.equals(intent.getAction())) return;

        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                fire(app, intent);
                EventAlarmManager.scheduleSync(app);
            } finally {
                if (pending != null) pending.finish();
            }
        }).start();
    }

    static void fire(Context app, Intent intent) {
        long triggerAt = intent.getLongExtra(EventAlarmManager.EXTRA_TRIGGER_AT, 0L);
        EventAlarmManager.markHandled(app, triggerAt);
        EventAlarmManager.Ring ring;
        ExecutorService lookup = Executors.newSingleThreadExecutor();
        try {
            Future<EventAlarmManager.Ring> f =
                    lookup.submit(() -> EventAlarmManager.resolveDue(app, triggerAt));
            ring = f.get(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            ring = EventAlarmManager.Ring.from(intent);
        } finally {
            lookup.shutdownNow();
        }
        if (ring == null) ring = EventAlarmManager.Ring.from(intent);
        if (!ring.titles.isEmpty()) EventAlarmService.ring(app, ring);
    }
}
