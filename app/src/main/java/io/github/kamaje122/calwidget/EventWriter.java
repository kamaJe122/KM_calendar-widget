package io.github.kamaje122.calwidget;

import android.content.ContentUris;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.text.TextUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/** Creates several events, one after the other, in a Google calendar or a Notion database. */
final class EventWriter {

    static final class Draft {
        String title = "";
        String location = "";
        String description = "";
        boolean allDay;
        /** For an all-day event only the dates count, and {@code end} is its last day. */
        LocalDateTime start;
        LocalDateTime end;
        /** 0 = the calendar's own color. */
        int color;
        /** The same color in the account's own list, or "" to look it up. */
        String colorKey = "";
        List<Integer> reminders = new ArrayList<>();
        /** Minutes before the start at which the alarm rings; negative = no alarm. */
        int alarmLead = -1;
        boolean important;
        boolean endsOnly;
        TravelTime travel;
        /** Further columns of a Notion page; may be null. */
        org.json.JSONObject moreProps;
        String rrule = "";
        String status = "";
        /** The event this one is a copy of; may be null. Then a null status, description or location stays the same. */
        EventCopy copyOf;
        /** Candidate times of one plan have the same one; "" for an event that stands alone. See {@link Tentative}. */
        String holdGroup = "";
        /** Set once it exists: what {@link #removeAll} needs to take it back. */
        String createdKey = "";

        /** The same event at another time. */
        Draft at(LocalDateTime start, LocalDateTime end) {
            Draft d = new Draft();
            d.title = title;
            d.location = location;
            d.description = description;
            d.allDay = allDay;
            d.start = start;
            d.end = end;
            d.color = color;
            d.colorKey = colorKey;
            d.reminders.addAll(reminders);
            d.alarmLead = alarmLead;
            d.important = important;
            d.endsOnly = endsOnly;
            d.travel = travel;
            d.moreProps = moreProps;
            d.rrule = rrule;
            d.status = status;
            d.copyOf = copyOf;
            d.holdGroup = holdGroup;
            return d;
        }
    }

    interface Done {
        /** @param error empty when everything was created */
        void onDone(int created, String error);
    }

    private static final String SYSTEM = "event:";
    private static final String PAGE = "page:";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private EventWriter() {
    }

    /** Both callbacks run on the main thread. */
    static void createAll(Context context, CalendarDialogs.TargetDestination dest, List<Draft> drafts,
                          NotionManager.NotionEditableSchema schema, IntConsumer progress, Done done) {
        if (drafts.isEmpty()) {
            done.onDone(0, "");
        } else if (dest.isNotion) {
            createPage(context.getApplicationContext(), dest, drafts, 0, schema, progress, done);
        } else {
            createRows(context.getApplicationContext(), dest, drafts, progress, done);
        }
    }

    private static void createRows(Context app, CalendarDialogs.TargetDestination dest, List<Draft> drafts,
                                   IntConsumer progress, Done done) {
        final List<CalendarDataRepository.EventColorOption> colors = CalendarDataRepository.loadEventColorOptions(
                app, dest.sysCal.accountName, dest.sysCal.accountType);
        IO.execute(() -> {
            int created = 0;
            for (Draft d : drafts) {
                ZonedDateTime begin = d.start.atZone(ZoneId.systemDefault());
                ZonedDateTime end = d.end.atZone(ZoneId.systemDefault());
                boolean hold = Tentative.holdsReminders(app, d.title, !d.rrule.isEmpty());
                List<Integer> reminders = hold ? new ArrayList<>() : d.reminders;
                long id = CalendarDataRepository.insertRow(app, dest.sysCal.id, d.title, d.location, d.description,
                        d.allDay, d.start.toLocalDate(), d.end.toLocalDate(), begin.toInstant().toEpochMilli(),
                        end.toInstant().toEpochMilli(), d.colorKey.isEmpty() ? pickColor(colors, d.color)
                                : CalendarDataRepository.EventColorSelection.custom(d.colorKey, d.color),
                        d.rrule, d.copyOf, reminders);
                if (id < 0L) break;
                d.createdKey = SYSTEM + id;
                Tentative.join(app, EventAlarmManager.systemKey(id), d.holdGroup);
                if (hold) Tentative.hold(app, EventAlarmManager.systemKey(id), d.reminders);
                if (d.copyOf != null) {
                    d.copyOf.finishRow(app, id, d);
                } else if (!reminders.isEmpty()) {
                    CalendarDataRepository.saveEventReminders(app, id, reminders);
                }
                setAlarm(app, EventAlarmManager.systemKey(id), d);
                created++;
                final int n = created;
                MAIN.post(() -> progress.accept(n));
            }
            if (created > 0) {
                RecentEdits.add(app, "新增", drafts.get(0).title, drafts.get(0).start.toLocalDate(), "");
                CalendarSyncEngine.pushCalendarImmediate(app, dest.sysCal.id);
                CalendarWidgetProvider.updateAll(app);
                EventReminderManager.scheduleAsync(app);
            }
            final int total = created;
            String why = CalendarDataRepository.lastWriteError();
            MAIN.post(() -> done.onDone(total, total == drafts.size() ? ""
                    : TextUtils.isEmpty(why) ? "手機的日曆沒有接受這筆行程" : why));
        });
    }

    private static void createPage(Context app, CalendarDialogs.TargetDestination dest, List<Draft> drafts, int index,
                                   NotionManager.NotionEditableSchema schema, IntConsumer progress, Done done) {
        final Draft d = drafts.get(index);
        final ZoneId zone = ZoneId.systemDefault();
        NotionManager.createNotionEventAsync(app, dest.notionSrc.sourceKey, schema, d.title, d.allDay,
                d.start.toLocalDate(), d.end.toLocalDate(), d.start.atZone(zone), d.end.atZone(zone),
                d.status, d.description, d.location, d.moreProps, d.copyOf, new NotionManager.MutationCallback() {
                    @Override
                    public void onCreatedPage(String pageId) {
                        if (!TextUtils.isEmpty(pageId)) {
                            d.createdKey = PAGE + pageId;
                            Tentative.join(app, EventAlarmManager.notionKey(pageId), d.holdGroup);
                            AppPrefs.setCustomNotionReminders(app, pageId, d.reminders);
                            setAlarm(app, EventAlarmManager.notionKey(pageId), d);
                            if (d.color != 0) AppPrefs.setCustomNotionEventColor(app, pageId, d.color);
                            if (d.copyOf != null) {
                                IO.execute(() -> d.copyOf.copyFiles(app, EventAlarmManager.notionKey(pageId), true));
                            }
                        }
                        onSuccess();
                    }

                    @Override
                    public void onSuccess() {
                        progress.accept(index + 1);
                        if (index + 1 < drafts.size()) {
                            createPage(app, dest, drafts, index + 1, schema, progress, done);
                            return;
                        }
                        RecentEdits.add(app, "新增", drafts.get(0).title, drafts.get(0).start.toLocalDate(), "");
                        CalendarWidgetProvider.updateAll(app);
                        EventReminderManager.scheduleAsync(app);
                        done.onDone(index + 1, "");
                    }

                    @Override
                    public void onError(String message) {
                        done.onDone(index, message);
                    }
                });
    }

    /** What {@link #createAll} has made of it; null when it does not exist. */
    static CalendarEvent created(Draft d, CalendarDialogs.TargetDestination dest) {
        if (d.createdKey.isEmpty()) return null;
        CalendarEvent ev = new CalendarEvent();
        ev.title = d.title;
        ev.allDay = d.allDay;
        ev.startEpochDay = d.start.toLocalDate().toEpochDay();
        if (d.createdKey.startsWith(PAGE)) {
            ev.sourceKey = dest.notionSrc.sourceKey;
            ev.notionPageId = d.createdKey.substring(PAGE.length());
        } else {
            ev.eventId = Long.parseLong(d.createdKey.substring(SYSTEM.length()));
        }
        return ev;
    }

    /** Deletes events that were just created. {@code done} gets the number that is still there, on the main thread. */
    static void removeAll(Context context, List<String> createdKeys, IntConsumer done) {
        final Context app = context.getApplicationContext();
        IO.execute(() -> {
            int left = 0;
            List<String> pages = new ArrayList<>();
            boolean local = false;
            for (String key : createdKeys) {
                if (key.startsWith(PAGE)) {
                    pages.add(key.substring(PAGE.length()));
                    continue;
                }
                local = true;
                try {
                    if (app.getContentResolver().delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI,
                            Long.parseLong(key.substring(SYSTEM.length()))), null, null) < 1) left++;
                } catch (RuntimeException e) {
                    left++;
                }
            }
            if (local) {
                CalendarSyncEngine.requestAllExpeditedPull(app);
                CalendarWidgetProvider.updateAll(app);
            }
            removePages(app, pages, 0, left, done);
        });
    }

    private static void removePages(Context app, List<String> pages, int index, int left, IntConsumer done) {
        if (index >= pages.size()) {
            MAIN.post(() -> done.accept(left));
            return;
        }
        NotionManager.trashNotionEventAsync(app, pages.get(index), new NotionManager.MutationCallback() {
            @Override
            public void onSuccess() {
                removePages(app, pages, index + 1, left, done);
            }

            @Override
            public void onError(String message) {
                removePages(app, pages, index + 1, left + 1, done);
            }
        });
    }

    private static void setAlarm(Context app, String key, Draft d) {
        if (d.important) ImportantEvents.set(app, key, true, false);
        if (d.endsOnly) EndsOnly.set(app, key, true, false);
        if (d.travel != null) TravelTime.set(app, key, d.travel, d.location);
        if (d.alarmLead < 0) return;
        EventAlarmManager.set(app, key, true, false);
        EventAlarmManager.setLead(app, key, d.alarmLead);
    }

    /** The account's own version of a color, so that Google shows the same one. */
    static CalendarDataRepository.EventColorSelection pickColor(
            List<CalendarDataRepository.EventColorOption> options, int color) {
        if (color == 0) return CalendarDataRepository.EventColorSelection.calendarDefault();
        CalendarDataRepository.EventColorOption o = CalendarDataRepository.findColor(options, "", color, "");
        return o != null ? CalendarDataRepository.EventColorSelection.custom(o.colorKey, o.color)
                : CalendarDataRepository.EventColorSelection.custom("", color);
    }
}
