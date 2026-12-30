package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** What happens to 「暫定」 events once a time is settled, and to the other candidates when one is changed. */
final class TentativeActions {

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Events whose button was just tapped. Main thread only. */
    private static final Set<String> BUSY = new HashSet<>();

    /** The fields that were changed on one candidate; null = not changed. The rest lives on the phone only. */
    static final class Changes {
        String title;
        String description;
        /** Google only. */
        String location;
        CalendarDataRepository.EventColorSelection color;
        long calendarId;
        /** Notion only. */
        String sourceKey = "";
        NotionManager.NotionEditableSchema schema;
        NotionManager.NotionAddress address;
        org.json.JSONObject columns;
        /** Travel minutes go here, or "" when they did not change. */
        String travelColumn = "";
        /** The event as it is in the form. Its time only counts when it became an all-day event, or no longer is one. */
        EventWriter.Draft form;
    }

    private TentativeActions() {
    }

    // ===================== Settling =====================

    /**
     * 「確定」 on an event in the calendar. Only the mark is taken out. One of several candidates is opened instead,
     * where the user sees what happens to the others, and so is an event that cannot be changed that simply.
     */
    static void settleNow(Activity activity, CalendarEvent ev, Runnable open, CalendarDialogs.Callbacks callbacks) {
        String title = Tentative.strip(ev.title);
        String key = RecentEdits.keyOf(ev);
        if (ev.holdCount > 1 || title.isEmpty() || ev.isNotion() && ev.notionPageId.isEmpty()) {
            open.run();
            return;
        }
        if (!ev.isNotion() && !CalendarDataRepository.hasWritePermission(activity)) {
            callbacks.onRequestWritePermission();
            return;
        }
        if (!BUSY.add(key)) return;
        if (ev.isNotion()) Toast.makeText(activity, "正在存到 Notion…", Toast.LENGTH_SHORT).show();
        IO.execute(() -> {
            CalendarDataRepository.SystemEventMeta meta = ev.isNotion() ? null
                    : CalendarDataRepository.inspectSystemEvent(activity, ev.eventId);
            if (!ev.isNotion() && (meta == null || !meta.writable || meta.recurring)) {
                MAIN.post(() -> {
                    BUSY.remove(key);
                    if (!activity.isFinishing()) open.run();
                });
                return;
            }
            List<Integer> held = Tentative.held(activity, key);
            rename(activity, ev, title, error -> {
                BUSY.remove(key);
                if (activity.isFinishing()) return;
                if (error != null) {
                    CalendarDialogs.showError(activity, "還沒有變成正式行程", error);
                    return;
                }
                RecentEdits.add(activity, "修改", title, LocalDate.ofEpochDay(ev.startEpochDay), key);
                settled(activity, ev, ev.title, held == null ? Collections.emptyList() : held,
                        Collections.emptyList(), callbacks);
            });
        });
    }

    /**
     * The mark is out of the title of {@code kept}. Takes the other candidates of the same form away and shows the
     * bar with 「復原」. Main thread.
     *
     * @param marked    the title to go back to
     * @param reminders those of {@code kept} that Google did not have before
     */
    static void settled(Activity activity, CalendarEvent kept, String marked, List<Integer> reminders,
                        List<CalendarEvent> others, CalendarDialogs.Callbacks callbacks) {
        Context app = activity.getApplicationContext();
        List<UndoDelete.Target> targets = new ArrayList<>();
        for (CalendarEvent ev : others) {
            targets.add(new UndoDelete.Target(ev, false, CalendarDataRepository.EDIT_SCOPE_ALL));
        }
        Dialog bar = new Dialog(activity);
        Runnable undo = UndoDelete.hold(activity, targets, bar::dismiss, () -> {
            Tentative.leaveGroup(app, RecentEdits.keyOf(kept));
            remove(activity, kept, others, targets, callbacks);
        });
        UndoDelete.showBar(activity, bar, others.isEmpty() ? "已變成正式行程"
                : "已變成正式行程，另外 " + others.size() + " 個已刪除", () -> {
            undo.run();
            IO.execute(() -> rename(activity, kept, marked, error -> {
                if (error == null && !kept.isNotion() && Tentative.holdsReminders(app, marked, false)
                        && !reminders.isEmpty()) {
                    IO.execute(() -> Tentative.holdRows(app, kept.eventId, reminders));
                }
                changed(app);
                callbacks.onEventsMutated();
                if (error != null && !activity.isFinishing()) CalendarDialogs.showError(activity, "沒有復原", error);
            }));
        });
        changed(app);
        callbacks.onEventsMutated();
    }

    /** Not for the main thread. {@code done} gets null or what went wrong, on the main thread. */
    private static void rename(Context context, CalendarEvent ev, String title, Consumer<String> done) {
        if (ev.isNotion()) {
            NotionManager.updateNotionEventAsync(context, ev.sourceKey, ev.notionPageId, null, title, ev.allDay, null,
                    null, null, null, "", null, null, null, callback(done));
            return;
        }
        CalendarDataRepository.Patch p = new CalendarDataRepository.Patch();
        p.title = title;
        boolean ok = CalendarDataRepository.patchSystemEvent(context, ev.eventId, p);
        if (ok && !Tentative.has(title)) Tentative.releaseOne(context, ev.eventId);
        String error = ok ? null : failure();
        MAIN.post(() -> done.accept(error));
    }

    private static void remove(Activity activity, CalendarEvent kept, List<CalendarEvent> events,
                               List<UndoDelete.Target> targets, CalendarDialogs.Callbacks callbacks) {
        if (events.isEmpty()) return;
        Context app = activity.getApplicationContext();
        IO.execute(() -> {
            List<String> errors = Collections.synchronizedList(new ArrayList<>());
            each(events, 0, (i, next) -> {
                CalendarEvent ev = events.get(i);
                Attachments.rescue(app, RecentEdits.keyOf(ev), RecentEdits.keyOf(kept));
                Consumer<String> gone = error -> {
                    if (error != null) errors.add(error);
                    else if (ev.isNotion()) CalendarDialogs.afterNotionDelete(app, ev);
                    else CalendarDialogs.afterSystemDelete(app, ev, false, CalendarDataRepository.EDIT_SCOPE_ALL);
                    UndoDelete.settled(targets.get(i));
                    next.run();
                };
                if (ev.isNotion()) NotionManager.trashNotionEventAsync(app, ev.notionPageId, callback(gone));
                else gone.accept(CalendarDataRepository.deleteSystemEvent(app, ev.eventId) ? null : failure());
            }, () -> MAIN.post(() -> {
                changed(app);
                callbacks.onEventsMutated();
                if (!errors.isEmpty() && !activity.isFinishing()) {
                    CalendarDialogs.showError(activity, "有 " + errors.size() + " 個候選沒有刪除", errors.get(0));
                }
            }));
        });
    }

    // ===================== One form for all candidates =====================

    /** Gives the other candidates what was changed on one of them. Each keeps its own time. */
    static void share(Activity activity, List<CalendarEvent> all, Changes c, CalendarDialogs.Callbacks callbacks) {
        List<CalendarEvent> others = new ArrayList<>(all);
        // One that was moved to another service has other fields.
        others.removeIf(ev -> ev.isNotion() ? !ev.sourceKey.equals(c.sourceKey) : !c.sourceKey.isEmpty());
        if (others.isEmpty()) return;
        Context app = activity.getApplicationContext();
        IO.execute(() -> {
            List<String> errors = Collections.synchronizedList(new ArrayList<>());
            each(others, 0, (i, next) -> {
                CalendarEvent ev = others.get(i);
                keepOnPhone(app, ev, c.form);
                Consumer<String> done = error -> {
                    if (error != null) errors.add(error);
                    next.run();
                };
                TentativeBox.Slot time = ev.allDay == c.form.allDay ? null
                        : TentativeBox.Slot.of(ev, c.form.allDay, new TentativeBox.Slot(c.form.start, c.form.end));
                if (!ev.isNotion()) {
                    Tentative.hold(app, RecentEdits.keyOf(ev), c.form.reminders);
                    CalendarDataRepository.Patch p = new CalendarDataRepository.Patch();
                    p.title = c.title;
                    p.location = c.location;
                    p.description = c.description;
                    p.color = c.color;
                    p.calendarId = c.calendarId;
                    p.time = time;
                    p.allDay = c.form.allDay;
                    done.accept(CalendarDataRepository.patchSystemEvent(app, ev.eventId, p) ? null : failure());
                    return;
                }
                if (!c.travelColumn.isEmpty()) {
                    NotionLinks.saveTravel(app, ev.sourceKey, ev.notionPageId, c.travelColumn, c.form.travel.travel,
                            errors::add);
                }
                if (c.title == null && c.description == null && c.address == null && c.columns == null
                        && time == null) {
                    done.accept(null);
                } else {
                    ZoneId zone = ZoneId.systemDefault();
                    NotionManager.updateNotionEventAsync(app, ev.sourceKey, ev.notionPageId, c.schema, c.title,
                            c.form.allDay, time == null ? null : time.start.toLocalDate(),
                            time == null ? null : time.end.toLocalDate(), time == null ? null : time.start.atZone(zone),
                            time == null ? null : time.end.atZone(zone), "", c.description, c.address, c.columns,
                            callback(done));
                }
            }, () -> MAIN.post(() -> {
                changed(app);
                callbacks.onEventsMutated();
                if (!errors.isEmpty() && !activity.isFinishing()) {
                    CalendarDialogs.showError(activity, "其他候選沒有一起改到", "有 " + errors.size()
                            + " 個候選還是原本的內容。\n\n原因：" + errors.get(0));
                }
            }));
        });
    }

    /** A status that was picked, which Notion has at once. */
    static void shareStatus(Context context, List<CalendarEvent> others, String sourceKey, String status) {
        for (CalendarEvent ev : others) {
            if (!ev.isNotion() || !ev.sourceKey.equals(sourceKey) || status.isEmpty()) continue;
            NotionManager.updateNotionEventAsync(context, sourceKey, ev.notionPageId, null, null, ev.allDay, null,
                    null, null, null, status, null, null, null, callback(error -> notShared(context, error)));
        }
    }

    static void shareLinks(Context context, List<CalendarEvent> others, String sourceKey, NotionLinks.Field f,
                           Set<String> added, Set<String> removed) {
        for (CalendarEvent ev : others) {
            if (!ev.isNotion() || !ev.sourceKey.equals(sourceKey)) continue;
            NotionLinks.change(context, sourceKey, ev.notionPageId, f, added, removed,
                    callback(error -> notShared(context, error)));
        }
    }

    private static void notShared(Context context, String error) {
        if (error != null) {
            Toast.makeText(context.getApplicationContext(), "其他候選沒有一起改到：" + error, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Times that were added to an event that is already there. Each becomes an event with everything the first
     * one has.
     *
     * @param dest null when the calendar cannot be written to
     */
    static void addTimes(Activity activity, String key, List<TentativeBox.Slot> times, EventWriter.Draft form,
                         CalendarDialogs.TargetDestination dest, NotionManager.NotionEditableSchema schema,
                         CalendarDialogs.Callbacks callbacks) {
        if (dest == null) {
            CalendarDialogs.showError(activity, "其他候選時間沒有新增", "找不到可以寫入的日曆。這個行程本身已經儲存。");
            return;
        }
        String group = Tentative.groupOf(activity, key);
        if (group.isEmpty()) group = Tentative.newGroup();
        Tentative.join(activity, key, group);
        form.holdGroup = group;
        List<EventWriter.Draft> drafts = new ArrayList<>();
        for (TentativeBox.Slot s : times) drafts.add(form.at(s.start, s.end));
        EventWriter.createAll(activity, dest, drafts, schema, n -> {
        }, (created, error) -> {
            if (activity.isDestroyed()) return;
            callbacks.onEventsMutated();
            if (error.isEmpty()) {
                Toast.makeText(activity, "✅ 已新增 " + created + " 個暫定時間", Toast.LENGTH_SHORT).show();
            } else {
                CalendarDialogs.showError(activity, "有 " + (drafts.size() - created) + " 個候選時間沒有新增",
                        "這個行程本身已經儲存。\n\n原因：" + error);
            }
        });
    }

    private static void keepOnPhone(Context app, CalendarEvent ev, EventWriter.Draft form) {
        String key = RecentEdits.keyOf(ev);
        EventAlarmManager.set(app, key, form.alarmLead >= 0, false);
        EventAlarmManager.setLead(app, key, Math.max(0, form.alarmLead));
        ImportantEvents.set(app, key, form.important, false);
        EndsOnly.set(app, key, form.endsOnly, false);
        TravelTime.set(app, key, form.travel, form.location == null ? "" : form.location);
        if (!ev.isNotion()) return;
        AppPrefs.setCustomNotionReminders(app, ev.notionPageId, form.reminders);
        if (form.color != 0) AppPrefs.setCustomNotionEventColor(app, ev.notionPageId, form.color);
        else AppPrefs.clearCustomNotionEventColor(app, ev.notionPageId);
    }

    // ===================== Helpers =====================

    private interface Step {
        void run(int index, Runnable next);
    }

    /** One after the other, also when a step only ends later. */
    private static void each(List<?> items, int index, Step step, Runnable done) {
        if (index >= items.size()) done.run();
        else step.run(index, () -> each(items, index + 1, step, done));
    }

    private static NotionManager.MutationCallback callback(Consumer<String> done) {
        return new NotionManager.MutationCallback() {
            @Override
            public void onSuccess() {
                done.accept(null);
            }

            @Override
            public void onError(String message) {
                done.accept(String.valueOf(message));
            }
        };
    }

    private static String failure() {
        String why = CalendarDataRepository.lastWriteError();
        return why.isEmpty() ? "手機的日曆沒有接受這次變更。" : why;
    }

    private static void changed(Context app) {
        CalendarWidgetProvider.updateAll(app);
        EventReminderManager.scheduleAsync(app);
    }
}
