package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.StyleSpan;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Schedules & renders grouped, expandable Notion-Calendar-style event reminder notifications
 * supporting both Google/System Calendars and Notion Databases, with 1-tap Snooze (「延後」).
 */
public final class EventReminderManager {

    public static final String CHANNEL_ID = "km_event_reminders";
    public static final String GROUP_KEY = "io.github.kamaje122.calwidget.EVENT_REMINDERS";
    public static final int NOTIFICATION_ID_SUMMARY = 910_000;

    private static final String PREFS_STATE = "km_reminder_state";
    private static final String KEY_FIRED_SET = "firedKeys";
    private static final String KEY_BASELINE_MS = "baselineInitMs";

    private static final int REQ_NEXT_ALARM = 920_001;
    private static final int REQ_PERIODIC_REFRESH = 920_002;
    private static final int MAX_REMINDER_DAYS = 60;
    /** Stands in for the minutes of the morning reminder of an event nobody confirmed. */
    private static final int NAG_OFFSET = -1;
    /** Added to the minutes of a reminder that says it is time to leave. */
    private static final int LEAVE_OFFSET = 10_000_000;
    private static final long PERIODIC_REFRESH_MS = 3L * 3_600_000L; // 3h rolling sync & reschedule

    private static final ExecutorService SCHED_EXECUTOR = Executors.newSingleThreadExecutor();

    private static final class PendingTrigger {
        final CalendarEvent event;
        final long triggerAtMillis;
        final int offsetMinutes;
        final String dedupKey;

        PendingTrigger(CalendarEvent event, long triggerAtMillis, int offsetMinutes, String dedupKey) {
            this.event = event;
            this.triggerAtMillis = triggerAtMillis;
            this.offsetMinutes = offsetMinutes;
            this.dedupKey = dedupKey;
        }
    }

    private EventReminderManager() {
    }

    public static boolean canPostNotifications(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null || !nm.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 33) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    public static void ensureChannel(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = nm.getNotificationChannel(CHANNEL_ID);
        if (ch == null) {
            ch = new NotificationChannel(
                    CHANNEL_ID,
                    "行程提醒通知",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Google 行事曆與 Notion 資料庫行程提醒");
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
        }
    }

    /** Asynchronously evaluates due reminders and schedules the next exact AlarmManager wakeup. */
    public static void scheduleAsync(Context context) {
        final Context appCtx = context.getApplicationContext();
        SCHED_EXECUTOR.execute(() -> evaluateAndScheduleSync(appCtx));
    }

    /** Runs synchronously (for BroadcastReceiver goAsync() workers). */
    public static void evaluateAndScheduleSync(Context context) {
        // What is due now does not wait for the network.
        List<LeaveTraffic.Check> traffic = new ArrayList<>();
        evaluate(context, traffic);
        if (traffic.isEmpty()) return;
        LeaveTraffic.look(context, traffic);
        evaluate(context, new ArrayList<>());
    }

    /** @param traffic takes the events whose traffic has to be looked at now */
    private static synchronized void evaluate(Context context, List<LeaveTraffic.Check> traffic) {
        Tentative.release(context);
        // Event alarms are independent of the reminder-notification setting below.
        EventAlarmManager.scheduleSync(context);
        ensureChannel(context);
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;

        int mode = AppPrefs.getNotifMode(context);
        if (mode == AppPrefs.NOTIF_MODE_OFF) {
            cancelScheduledAlarms(context, am);
            // Alarms further away than the look-ahead window still need the rolling refresh.
            if (EventAlarmManager.hasAny(context)) schedulePeriodicRefresh(context, am);
            return;
        }

        long now = System.currentTimeMillis();
        SharedPreferences state = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE);
        long baselineMs = state.getLong(KEY_BASELINE_MS, 0L);
        if (baselineMs <= 0L) {
            // Avoid retroactively firing reminders that were already in the past before feature init
            baselineMs = now - 60_000L;
            state.edit().putLong(KEY_BASELINE_MS, baselineMs).apply();
        }

        if (Features.on(context, Features.STATS)) Stats.checkLimits(context);

        Map<String, Long> firedMap = loadFiredMap(state, now);

        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        Map<String, Long> important = Features.on(context, Features.IMPORTANT)
                ? ImportantEvents.all(context) : new HashMap<>();
        List<CalendarEvent> events = CalendarDataRepository.loadEventsInRange(
                context, today.minusDays(important.isEmpty() ? 1 : ImportantEvents.NAG_DAYS),
                today.plusDays(lookAheadDays(context)), silentCalendars(context));
        events.removeIf(ev -> ev.tentative); // nothing to be on time for yet

        // Batch-load Google/System reminders if mode includes Google/System calendars
        Map<Long, List<Integer>> sysReminders = new HashMap<>();
        if (mode == AppPrefs.NOTIF_MODE_ALL) {
            Set<Long> sysIds = new HashSet<>();
            for (CalendarEvent ev : events) {
                if (!ev.isNotion() && ev.eventId >= 0L) {
                    sysIds.add(ev.eventId);
                }
            }
            sysReminders = CalendarDataRepository.loadRemindersForEvents(context, sysIds);
        }

        Set<CalendarEvent> firstOfDay = Features.on(context, Features.FIRST_EVENT)
                ? firstOfEachDay(context, events, mode, zone) : new HashSet<>();

        List<PendingTrigger> dueNow = new ArrayList<>();
        long nextWakeupMillis = Long.MAX_VALUE;
        long graceWindowStart = Math.max(baselineMs, now - 15L * 60_000L);

        for (CalendarEvent ev : events) {
            boolean isNotion = ev.isNotion();
            if (!isNotion && mode == AppPrefs.NOTIF_MODE_NOTION_ONLY) continue;

            List<Integer> offsets;
            if (isNotion) {
                offsets = AppPrefs.getEffectiveNotionReminders(context, ev);
            } else {
                offsets = sysReminders.get(ev.eventId);
            }
            Long markedOn = important.get(RecentEdits.keyOf(ev));
            offsets = offsets == null ? new ArrayList<>() : new ArrayList<>(offsets);
            if (firstOfDay.contains(ev) && !offsets.contains(Features.firstEventMinutes(context))) {
                offsets.add(Features.firstEventMinutes(context));
            }
            TravelTime travel = ev.way;
            if (travel != null) {
                for (int early : travel.early) {
                    offsets.remove((Integer) (travel.travel + early)); // one notification is enough
                    offsets.add(LEAVE_OFFSET + travel.travel + early);
                }
            }
            if (markedOn != null && offsets.isEmpty()) offsets.add(0);
            if (offsets.isEmpty()) continue;

            long anchorMillis = computeEventAnchorMillis(ev, zone);
            if (anchorMillis <= 0L) continue;
            // Don't fire reminders for events that have already completely ended
            long effectiveEnd = ev.endMillis > anchorMillis ? ev.endMillis : (anchorMillis + 3_600_000L);
            if (markedOn != null && ev.startEpochDay >= markedOn
                    && ImportantEvents.acknowledgedAt(context, ev) < lastDue(anchorMillis, offsets, now)) {
                // Not confirmed: back every morning after the day it began.
                for (int k = 1; k <= ImportantEvents.NAG_DAYS; k++) {
                    LocalDate day = LocalDate.ofEpochDay(ev.startEpochDay + k);
                    long at = day.atTime(ImportantEvents.NAG_HOUR, 0).atZone(zone).toInstant().toEpochMilli();
                    if (at > now + 2_000L) {
                        nextWakeupMillis = Math.min(nextWakeupMillis, at);
                        break;
                    }
                    String key = buildDedupKey(ev, anchorMillis, -k * 1440);
                    if (day.equals(today) && !firedMap.containsKey(key)) {
                        dueNow.add(new PendingTrigger(ev, at, NAG_OFFSET, key));
                    }
                }
            }
            if (effectiveEnd < now) continue;

            LeaveTraffic.Seen seen = null;
            if (travel != null && LeaveTraffic.isOn(context, ev, travel)) {
                seen = LeaveTraffic.seen(context, ev, travel);
                long next = Long.MAX_VALUE; // the next reminder that is still to come, without a traffic jam
                for (int early : travel.early) {
                    long planned = travel.leaveAt(anchorMillis) - early * 60_000L;
                    if (!firedMap.containsKey(buildDedupKey(ev, anchorMillis, LEAVE_OFFSET + travel.travel + early))
                            && LeaveTraffic.leaveAt(planned, travel.travel, seen) > now + 2_000L) {
                        next = Math.min(next, planned);
                    }
                }
                if (next < Long.MAX_VALUE) {
                    long look = LeaveTraffic.nextCheck(next, seen == null ? 0L : seen.checkedAt, now);
                    if (look == 0L) {
                        traffic.add(new LeaveTraffic.Check(ev, travel));
                        look = LeaveTraffic.nextCheck(next, now, now);
                    }
                    nextWakeupMillis = Math.min(nextWakeupMillis, look);
                }
            }

            for (Integer minBefore : offsets) {
                if (minBefore == null) continue;
                long triggerAt = anchorMillis - minutesOf(minBefore) * 60_000L;
                if (minBefore >= LEAVE_OFFSET && travel != null) {
                    triggerAt = LeaveTraffic.leaveAt(triggerAt, travel.travel, seen);
                }
                String key = buildDedupKey(ev, anchorMillis, minBefore);
                if (firedMap.containsKey(key)) continue;

                if (triggerAt <= now + 2_000L) {
                    if (triggerAt >= graceWindowStart) {
                        dueNow.add(new PendingTrigger(ev, triggerAt, minBefore, key));
                    } else {
                        // Missed beyond 15m window; mark seen so we don't spam stale alerts
                        firedMap.put(key, now);
                    }
                } else if (triggerAt < nextWakeupMillis) {
                    nextWakeupMillis = triggerAt;
                }
            }
        }

        dueNow.sort(Comparator.comparingLong(a -> a.event.beginMillis));
        boolean postedAny = false;
        if (!dueNow.isEmpty() && canPostNotifications(context)) {
            for (PendingTrigger pt : dueNow) {
                boolean stays = important.containsKey(RecentEdits.keyOf(pt.event));
                int notifId = stableNotificationId(pt.event, stays ? NAG_OFFSET : pt.offsetMinutes);
                postSingleChildNotification(context, pt.event, notifId, now, false,
                        pt.offsetMinutes < LEAVE_OFFSET ? -1 : pt.offsetMinutes - LEAVE_OFFSET - pt.event.way.travel);
                firedMap.put(pt.dedupKey, now);
                postedAny = true;
            }
            if (postedAny) {
                syncGroupSummary(context);
            }
        } else if (!dueNow.isEmpty()) {
            // Permission not yet granted: don't mark future events lost if still before start,
            // only mark past triggers so we don't build up a backlog.
            for (PendingTrigger pt : dueNow) {
                if (pt.triggerAtMillis < now - 60_000L) {
                    firedMap.put(pt.dedupKey, now);
                } else if (pt.triggerAtMillis + 60_000L < nextWakeupMillis) {
                    nextWakeupMillis = now + 60_000L;
                }
            }
        }

        saveFiredMap(state, firedMap);

        // Schedule next exact reminder alarm
        PendingIntent checkPi = PendingIntent.getBroadcast(
                context,
                REQ_NEXT_ALARM,
                new Intent(context, EventReminderReceiver.class)
                        .setAction(EventReminderReceiver.ACTION_CHECK_REMINDERS),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        if (nextWakeupMillis < Long.MAX_VALUE) {
            scheduleExactCompat(am, nextWakeupMillis, checkPi);
        } else {
            am.cancel(checkPi);
        }

        schedulePeriodicRefresh(context, am);
    }

    private static long minutesOf(int offset) {
        return offset >= LEAVE_OFFSET ? offset - LEAVE_OFFSET : offset;
    }

    /** The latest reminder that should already have been seen, or -1 when none was due yet. */
    private static long lastDue(long anchorMillis, List<Integer> offsets, long now) {
        long last = -1L;
        for (Integer minutes : offsets) {
            long at = anchorMillis - minutesOf(minutes) * 60_000L;
            if (at <= now) last = Math.max(last, at);
        }
        return last;
    }

    /** The earliest timed event of every day. */
    private static Set<CalendarEvent> firstOfEachDay(
            Context context, List<CalendarEvent> events, int mode, ZoneId zone) {
        Set<String> hidden = AppPrefs.getAppHiddenCalendars(context);
        Map<Long, CalendarEvent> first = new HashMap<>();
        for (CalendarEvent ev : events) {
            if (ev.allDay || !ev.isNotion() && mode == AppPrefs.NOTIF_MODE_NOTION_ONLY
                    || hidden.contains(ev.sourceKey)) continue;
            first.merge(ev.startEpochDay, ev, (a, b) -> b.beginMillis < a.beginMillis ? b : a);
        }
        return new HashSet<>(first.values());
    }

    /** Calendars whose events give no reminders. */
    private static Set<String> silentCalendars(Context context) {
        return Features.on(context, Features.REMIND_UNCHECKED)
                ? new HashSet<>() : AppPrefs.getAppHiddenCalendars(context);
    }

    /** Far enough to see every event whose earliest reminder can fall within the next week. */
    private static int lookAheadDays(Context context) {
        int minutes = Math.max(AppPrefs.longestNotionReminder(context),
                Math.max(Features.firstEventMinutes(context), CalendarDataRepository.longestReminder(context)));
        return 7 + Math.min(MAX_REMINDER_DAYS, (minutes + 1439) / 1440);
    }

    /** 3h rolling refresh (also refreshes Notion cache in background). */
    private static void schedulePeriodicRefresh(Context context, AlarmManager am) {
        PendingIntent refreshPi = PendingIntent.getBroadcast(
                context,
                REQ_PERIODIC_REFRESH,
                new Intent(context, EventReminderReceiver.class)
                        .setAction(EventReminderReceiver.ACTION_PERIODIC_SYNC),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + PERIODIC_REFRESH_MS, refreshPi);
    }

    /** Posts a single event notification and updates the Notion-Calendar-style group summary. */
    public static void postImmediateEventNotification(Context context, CalendarEvent ev, int notifId) {
        if (!canPostNotifications(context) || ev == null) return;
        ensureChannel(context);
        postSingleChildNotification(context, ev, notifId, System.currentTimeMillis());
        syncGroupSummary(context);
    }

    /** An important event was swiped away without 「知道了」: put it back, without a sound. */
    static void putBackIfWaiting(Context context, CalendarEvent ev, int notifId, long shownAt) {
        if (ev != null && canPostNotifications(context) && isWaiting(context, ev, shownAt)) {
            postSingleChildNotification(context, ev, notifId, shownAt, true, -1);
        }
        syncGroupSummary(context);
    }

    private static boolean isWaiting(Context context, CalendarEvent ev, long shownAt) {
        return Features.on(context, Features.IMPORTANT)
                && ImportantEvents.all(context).containsKey(RecentEdits.keyOf(ev))
                && ImportantEvents.acknowledgedAt(context, ev) < shownAt;
    }

    static void acknowledge(Context context, CalendarEvent ev, int notifId) {
        ImportantEvents.acknowledge(context, ev);
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(notifId != 0 ? notifId : stableNotificationId(ev, NAG_OFFSET));
        syncGroupSummary(context);
        scheduleAsync(context);
    }

    /**
     * One-tap 「延後」 handler: cancels the tapped notification immediately, updates the group
     * summary, and schedules an exact snooze re-alert after the user's configured snooze minutes.
     */
    public static void snoozeNotification(Context context, CalendarEvent ev, int notifId) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null && notifId != 0) {
            nm.cancel(notifId);
        }
        syncGroupSummary(context);

        if (ev == null) return;
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;

        int snoozeMin = AppPrefs.getSnoozeMinutes(context);
        long triggerAt = System.currentTimeMillis() + snoozeMin * 60_000L;
        int snoozeId = (notifId != 0) ? notifId : stableNotificationId(ev, 0);

        Intent fire = new Intent(context, EventReminderReceiver.class)
                .setAction(EventReminderReceiver.ACTION_FIRE_SNOOZED)
                .putExtra(EventReminderReceiver.EXTRA_NOTIF_ID, snoozeId);
        ev.writeToIntent(fire);

        PendingIntent pi = PendingIntent.getBroadcast(
                context,
                snoozeId,
                fire,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        scheduleExactCompat(am, triggerAt, pi);
    }

    /**
     * Sends 2 grouped preview notifications immediately so the user can inspect both the collapsed
     * `[2 ⌄]` stack and expanded `[2 ⌃]` cards + 「延後」 button right away.
     */
    public static boolean sendPreviewNotifications(Context context) {
        if (!canPostNotifications(context)) return false;
        ensureChannel(context);

        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        List<CalendarEvent> upcoming = CalendarDataRepository.loadEventsInRange(
                context, today, today.plusDays(14), silentCalendars(context));

        long now = System.currentTimeMillis();
        List<CalendarEvent> picks = new ArrayList<>();
        for (CalendarEvent e : upcoming) {
            if (!e.allDay && e.endMillis >= now) {
                picks.add(e);
                if (picks.size() >= 2) break;
            }
        }
        for (CalendarEvent e : upcoming) {
            if (picks.size() >= 2) break;
            if (!picks.contains(e)) picks.add(e);
        }

        if (picks.isEmpty()) {
            ZonedDateTime base = ZonedDateTime.now(zone).withSecond(0).withNano(0).plusMinutes(30);
            CalendarEvent demo1 = new CalendarEvent();
            demo1.title = "出發：行程提醒預覽 ✍️";
            demo1.location = "台北市中山區民權東路一段60號";
            demo1.calendarName = "KM 行事曆";
            demo1.startEpochDay = base.toLocalDate().toEpochDay();
            demo1.endEpochDay = demo1.startEpochDay;
            demo1.beginMillis = base.toInstant().toEpochMilli();
            demo1.endMillis = base.plusMinutes(30).toInstant().toEpochMilli();
            demo1.hasExplicitEnd = true;
            picks.add(demo1);

            CalendarEvent demo2 = new CalendarEvent();
            demo2.title = "下一場待辦事項預覽 ✍️";
            demo2.description = "點擊「延後」可延後 " + AppPrefs.getSnoozeMinutes(context) + " 分鐘再提醒";
            demo2.calendarName = "Notion 日曆";
            demo2.startEpochDay = base.plusMinutes(30).toLocalDate().toEpochDay();
            demo2.endEpochDay = demo2.startEpochDay;
            demo2.beginMillis = base.plusMinutes(30).toInstant().toEpochMilli();
            demo2.endMillis = base.plusMinutes(90).toInstant().toEpochMilli();
            demo2.hasExplicitEnd = true;
            picks.add(demo2);
        } else if (picks.size() == 1) {
            CalendarEvent copy = new CalendarEvent();
            CalendarEvent src = picks.get(0);
            copy.title = "提醒預覽（展開可測試「延後」按鈕）";
            copy.location = src.location;
            copy.mapTarget = src.mapTarget;
            copy.description = "當同時有 2 筆以上通知時會自動摺疊成群組卡片";
            copy.calendarName = src.calendarName;
            copy.startEpochDay = src.startEpochDay;
            copy.endEpochDay = src.endEpochDay;
            copy.beginMillis = src.beginMillis + 1_800_000L;
            copy.endMillis = src.endMillis + 1_800_000L;
            copy.allDay = src.allDay;
            copy.hasExplicitEnd = true;
            picks.add(copy);
        }

        postSingleChildNotification(context, picks.get(0), 910_901, now);
        postSingleChildNotification(context, picks.get(1), 910_902, now);
        syncGroupSummary(context);
        return true;
    }

    /** A message that belongs to no event; a tap opens the app. */
    static void postPlain(Context context, int id, String title, String text) {
        postPlain(context, id, title, text, new Intent(context, MainActivity.class), false);
    }

    /** @param quiet no sound and no banner */
    static void postPlain(Context context, int id, String title, String text, Intent open, boolean quiet) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        ensureChannel(context);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_calendar_31)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, id, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        if (quiet) builder.setGroup("km_quiet").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY);
        nm.notify("plain", id, builder.build());
    }

    private static void postSingleChildNotification(
            Context context, CalendarEvent ev, int notifId, long whenMillis) {
        postSingleChildNotification(context, ev, notifId, whenMillis, false, -1);
    }

    /** @param early minutes before leaving for the event, or -1 when this is not about leaving */
    private static void postSingleChildNotification(
            Context context, CalendarEvent ev, int notifId, long whenMillis, boolean quiet, int early) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;

        ZoneId zone = ZoneId.systemDefault();
        String title = TextUtils.isEmpty(ev.title) ? context.getString(R.string.untitled) : ev.title;
        String timeLine = formatCompactTimeRange(ev, zone);
        String detail = resolveDetailLine(ev);
        if (early >= 0) {
            TravelTime way = ev.way;
            LeaveTraffic.Seen seen = LeaveTraffic.isOn(context, ev, way) ? LeaveTraffic.seen(context, ev, way) : null;
            int longer = seen == null ? 0 : Math.max(0, seen.minutes - way.travel);
            long leaveAt = way.leaveAt(ev.beginMillis) - longer * 60_000L;
            // The phone may be a little late, and a traffic jam can be seen too late to leave in time.
            int left = Math.round((leaveAt - whenMillis) / 60_000f);
            if (Math.abs(left - early) <= 1) left = early;
            if (longer > 0) {
                title = (left > 0 ? "塞車，提早 " + TravelTime.minutes(longer) + "出門：" : "塞車，現在就該出門：") + title;
                timeLine = "現在路況要 " + TravelTime.minutes(seen.minutes) + "，平常 " + TravelTime.minutes(way.travel)
                        + "。" + TravelTime.clock(leaveAt, ev.beginMillis, zone) + " 出發";
            } else {
                title = (left > 0 ? "再 " + (left < 60 ? left + " 分鐘" : TravelTime.minutes(left)) + "出門："
                        : "該出門了：") + title;
                timeLine = TravelTime.clock(leaveAt, ev.beginMillis, zone) + " 出發，" + way.name() + "，"
                        + CalendarEvent.formatHm(ev.beginMillis, zone) + " 開始";
            }
            if (way.isLookedUp()) detail += (detail.isEmpty() ? "" : " · ") + "Google Maps";
        }
        boolean stays = isWaiting(context, ev, whenMillis);

        // Single-line collapsed preview: "18:30–19:00 hoda創意包膜服務中心-台..."
        String collapsedText = detail.isEmpty() ? timeLine : (timeLine + " " + detail);
        // Expanded multi-line BigTextStyle:
        // Line 1: "18:00–18:30"
        // Line 2+: "hoda創意包膜服務中心-台北民權店, 104台北市中山區民權東路一段60號"
        String expandedBigText = detail.isEmpty() ? timeLine : (timeLine + "\n" + detail);

        // Content tap -> open MainActivity on that date and pop open the Unified Floating Event Sheet
        Intent openIntent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, ev.startEpochDay)
                .putExtra(MainActivity.EXTRA_DISMISS_NOTIF_ID, stays ? 0 : notifId);
        ev.writeToIntent(openIntent);
        PendingIntent contentPi = PendingIntent.getActivity(
                context,
                notifId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Swipe dismiss -> clean up group summary if < 2 children remain
        Intent delIntent = new Intent(context, EventReminderReceiver.class)
                .setAction(EventReminderReceiver.ACTION_NOTIFICATION_DISMISSED)
                .putExtra(EventReminderReceiver.EXTRA_NOTIF_ID, notifId);
        if (stays) {
            ev.writeToIntent(delIntent);
            delIntent.putExtra(EventReminderReceiver.EXTRA_SHOWN_AT, whenMillis);
        }
        PendingIntent deletePi = PendingIntent.getBroadcast(
                context,
                notifId + 100_000,
                delIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Bottom-left 「延後」 action button
        Intent snoozeIntent = new Intent(context, EventReminderReceiver.class)
                .setAction(EventReminderReceiver.ACTION_SNOOZE_REMINDER)
                .putExtra(EventReminderReceiver.EXTRA_NOTIF_ID, notifId);
        ev.writeToIntent(snoozeIntent);
        PendingIntent snoozePi = PendingIntent.getBroadcast(
                context,
                notifId + 200_000,
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Action snoozeAction = new Notification.Action.Builder(
                (Icon) null, "延後", snoozePi).build();

        Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_calendar_31)
                .setContentTitle(title)
                .setContentText(collapsedText)
                .setStyle(new Notification.BigTextStyle()
                        .setBigContentTitle(title)
                        .bigText(expandedBigText))
                .setWhen(whenMillis)
                .setShowWhen(true)
                .setCategory(Notification.CATEGORY_EVENT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(!stays)
                .setOngoing(stays)
                .setContentIntent(contentPi)
                .setDeleteIntent(deletePi)
                .setGroup(GROUP_KEY)
                .setGroupAlertBehavior(quiet
                        ? Notification.GROUP_ALERT_SUMMARY : Notification.GROUP_ALERT_CHILDREN);
        if (stays) {
            Intent ackIntent = new Intent(context, EventReminderReceiver.class)
                    .setAction(EventReminderReceiver.ACTION_ACKNOWLEDGE)
                    .putExtra(EventReminderReceiver.EXTRA_NOTIF_ID, notifId);
            ev.writeToIntent(ackIntent);
            builder.setSubText("重要")
                    .addAction(new Notification.Action.Builder((Icon) null, "知道了",
                            PendingIntent.getBroadcast(context, notifId + 500_000, ackIntent,
                                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
        }
        builder.addAction(snoozeAction);

        String meeting = Features.on(context, Features.JOIN_MEETING) ? MeetingLinks.of(context, ev) : "";
        if (!meeting.isEmpty()) {
            Intent joinIntent = new Intent(context, OpenActivity.class)
                    .setAction(OpenActivity.ACTION_OPEN_ADDRESS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(OpenActivity.EXTRA_ADDRESS, meeting);
            builder.addAction(new Notification.Action.Builder((Icon) null, "加入會議",
                    PendingIntent.getActivity(context, notifId + 400_000, joinIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
        }

        String address = ev.addressToOpen();
        boolean isMeetingLink = !meeting.isEmpty() && address.contains(meeting);
        if (!address.isEmpty() && !isMeetingLink) {
            Intent mapIntent = new Intent(context, OpenActivity.class)
                    .setAction(OpenActivity.ACTION_OPEN_ADDRESS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(OpenActivity.EXTRA_ADDRESS, address);
            PendingIntent mapPi = PendingIntent.getActivity(
                    context,
                    notifId + 300_000,
                    mapIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(
                    (Icon) null, MapLinks.opensMap(address) ? "開啟地圖" : "開啟連結", mapPi).build());
        }

        nm.notify(notifId, builder.build());
    }

    /**
     * Keeps the Android notification group summary in sync with currently active child cards:
     * - 2+ active children -> posts/updates `[N ⌄]` grouped stack summary (InboxStyle)
     * - 0 or 1 active child -> cancels summary so 1 card stands cleanly alone & 0 leaves no ghost
     */
    public static void syncGroupSummary(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;

        StatusBarNotification[] active;
        try {
            active = nm.getActiveNotifications();
        } catch (RuntimeException e) {
            return;
        }

        List<StatusBarNotification> children = new ArrayList<>();
        for (StatusBarNotification sbn : active) {
            if (sbn.getId() == NOTIFICATION_ID_SUMMARY) continue;
            if (GROUP_KEY.equals(sbn.getNotification().getGroup())) {
                children.add(sbn);
            }
        }

        if (children.size() < 2) {
            nm.cancel(NOTIFICATION_ID_SUMMARY);
            return;
        }

        children.sort((a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
        long latestWhen = children.get(0).getNotification().when;
        if (latestWhen <= 0L) latestWhen = System.currentTimeMillis();

        Notification.InboxStyle inbox = new Notification.InboxStyle();
        int limit = Math.min(6, children.size());
        for (int i = 0; i < limit; i++) {
            Notification n = children.get(i).getNotification();
            CharSequence t = n.extras.getCharSequence(Notification.EXTRA_TITLE, "");
            CharSequence txt = n.extras.getCharSequence(Notification.EXTRA_TEXT, "");
            String titleStr = t == null ? "" : t.toString();
            String bodyStr = txt == null ? "" : txt.toString();
            if (bodyStr.isEmpty()) {
                SpannableString sp = new SpannableString(titleStr);
                sp.setSpan(new StyleSpan(Typeface.BOLD), 0, titleStr.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                inbox.addLine(sp);
            } else {
                String full = titleStr + " " + bodyStr;
                SpannableString sp = new SpannableString(full);
                sp.setSpan(new StyleSpan(Typeface.BOLD), 0, titleStr.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                inbox.addLine(sp);
            }
        }

        Intent openMain = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent mainPi = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_SUMMARY,
                openMain,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification summary = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_calendar_31)
                .setContentTitle(children.size() + " 個行程提醒")
                .setContentText("展開查看詳細行程與延後選項")
                .setStyle(inbox)
                .setWhen(latestWhen)
                .setShowWhen(true)
                .setCategory(Notification.CATEGORY_EVENT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setContentIntent(mainPi)
                .setGroup(GROUP_KEY)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .build();

        nm.notify(NOTIFICATION_ID_SUMMARY, summary);
    }

    /** Formats compact time range matching `18:00–18:30` in the Notion Calendar screenshots. */
    private static String formatCompactTimeRange(CalendarEvent ev, ZoneId zone) {
        if (ev.allDay) {
            if (ev.isMultiDay()) {
                LocalDate s = LocalDate.ofEpochDay(ev.startEpochDay);
                LocalDate e = LocalDate.ofEpochDay(ev.endEpochDay);
                return String.format(Locale.TAIWAN, "%d/%d–%d/%d 全天",
                        s.getMonthValue(), s.getDayOfMonth(), e.getMonthValue(), e.getDayOfMonth());
            }
            return "全天";
        }
        ZonedDateTime b = Instant.ofEpochMilli(ev.beginMillis).atZone(zone);
        if (!ev.hasExplicitEnd || ev.endMillis <= ev.beginMillis) {
            return String.format(Locale.US, "%02d:%02d", b.getHour(), b.getMinute());
        }
        ZonedDateTime e = Instant.ofEpochMilli(ev.endMillis).atZone(zone);
        if (b.toLocalDate().equals(e.toLocalDate())) {
            return String.format(Locale.US, "%02d:%02d–%02d:%02d",
                    b.getHour(), b.getMinute(), e.getHour(), e.getMinute());
        }
        return String.format(Locale.US, "%d/%d %02d:%02d–%d/%d %02d:%02d",
                b.getMonthValue(), b.getDayOfMonth(), b.getHour(), b.getMinute(),
                e.getMonthValue(), e.getDayOfMonth(), e.getHour(), e.getMinute());
    }

    private static String resolveDetailLine(CalendarEvent ev) {
        String address = ev.addressToOpen();
        if (!address.isEmpty()) {
            String place = MapLinks.label(TextUtils.isEmpty(ev.location) ? address : ev.location)
                    .replaceAll("\\s*\\r?\\n\\s*", ", ");
            return "📍 " + (!place.isEmpty() ? place : MapLinks.opensMap(address) ? "地圖連結" : address);
        }
        String desc = EventShareHelper.toPlainText(ev.description).replaceAll("\\s*\\r?\\n\\s*", " ");
        if (desc.length() > 160) desc = desc.substring(0, 160) + "…";
        String status = ev.statusLabel == null ? "" : ev.statusLabel.trim();
        if (!desc.isEmpty() && !status.isEmpty()) {
            return status + " · " + desc;
        }
        if (!desc.isEmpty()) {
            return desc;
        }
        if (!status.isEmpty() && !TextUtils.isEmpty(ev.calendarName)) {
            return ev.calendarName + " · " + status;
        }
        if (!status.isEmpty()) {
            return status;
        }
        return ev.calendarName == null ? "" : ev.calendarName.trim();
    }

    private static long computeEventAnchorMillis(CalendarEvent ev, ZoneId zone) {
        if (ev.allDay) {
            return LocalDate.ofEpochDay(ev.startEpochDay)
                    .atTime(ev.isNotion() ? LocalTime.of(9, 0) : LocalTime.MIDNIGHT)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli();
        }
        return ev.beginMillis;
    }

    private static String buildDedupKey(CalendarEvent ev, long anchorMillis, int minBefore) {
        String idPart = ev.isNotion()
                ? ("N:" + ev.notionPageId)
                : ("G:" + ev.eventId);
        return idPart + "@" + anchorMillis + "@" + minBefore;
    }

    private static int stableNotificationId(CalendarEvent ev, int offsetMin) {
        String raw = (ev.isNotion() ? ("N:" + ev.notionPageId) : ("G:" + ev.eventId))
                + "|" + ev.beginMillis + "|" + offsetMin;
        int h = raw.hashCode() & 0x0FFF_FFFF;
        if (h == 0 || h == NOTIFICATION_ID_SUMMARY) h = 910_111;
        return h;
    }

    private static void scheduleExactCompat(AlarmManager am, long triggerAtMillis, PendingIntent pi) {
        try {
            if (am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
        }
    }

    private static void cancelScheduledAlarms(Context context, AlarmManager am) {
        PendingIntent checkPi = PendingIntent.getBroadcast(
                context,
                REQ_NEXT_ALARM,
                new Intent(context, EventReminderReceiver.class)
                        .setAction(EventReminderReceiver.ACTION_CHECK_REMINDERS),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (checkPi != null) am.cancel(checkPi);

        PendingIntent refreshPi = PendingIntent.getBroadcast(
                context,
                REQ_PERIODIC_REFRESH,
                new Intent(context, EventReminderReceiver.class)
                        .setAction(EventReminderReceiver.ACTION_PERIODIC_SYNC),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (refreshPi != null) am.cancel(refreshPi);
    }

    private static Map<String, Long> loadFiredMap(SharedPreferences sp, long now) {
        Map<String, Long> out = new HashMap<>();
        Set<String> raw = sp.getStringSet(KEY_FIRED_SET, null);
        if (raw == null) return out;
        long cutoff = now - 72L * 3_600_000L; // keep 72h history
        for (String entry : raw) {
            int sep = entry.lastIndexOf('=');
            if (sep <= 0) continue;
            try {
                long ts = Long.parseLong(entry.substring(sep + 1));
                if (ts >= cutoff) {
                    out.put(entry.substring(0, sep), ts);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static void saveFiredMap(SharedPreferences sp, Map<String, Long> map) {
        Set<String> encoded = new HashSet<>(map.size());
        for (Map.Entry<String, Long> e : map.entrySet()) {
            encoded.add(e.getKey() + "=" + e.getValue());
        }
        sp.edit().putStringSet(KEY_FIRED_SET, encoded).apply();
    }
}
