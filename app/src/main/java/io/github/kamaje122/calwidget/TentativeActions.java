package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** What happens to 「暫定」 events once a time is settled, and to the other candidates when one is changed. */
final class TentativeActions {

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Events whose button was just tapped. Main thread only. */
    private static final Set<String> BUSY = new HashSet<>();
    /** Times that are on their way to the calendar, by group. Main thread only. */
    private static final Map<String, List<TentativeBox.Slot>> COMING = new HashMap<>();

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
        /** The event of the form went to another service, whose fields are not those of the other candidates. */
        boolean elsewhere;

        boolean countsFor(CalendarEvent ev) {
            return !elsewhere && (ev.isNotion() ? ev.sourceKey.equals(sourceKey) : sourceKey.isEmpty());
        }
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
                settled(activity, Collections.singletonList(new Kept(ev, ev.title,
                        held == null ? Collections.emptyList() : held)), Collections.emptyList(), "", callbacks);
            });
        });
    }

    /** An event that has just lost its mark, and what brings it back. */
    static final class Kept {
        final CalendarEvent ev;
        /** The title to go back to. */
        final String marked;
        /** Those that Google did not have before. */
        final List<Integer> reminders;

        Kept(CalendarEvent ev, String marked, List<Integer> reminders) {
            this.ev = ev;
            this.marked = marked;
            this.reminders = reminders;
        }
    }

    /** What the user chose in the form of one candidate. */
    static final class Choice {
        /** The event of the form if it stays; its mark is out already. */
        Kept open;
        /** Its key, also when it goes. */
        String openKey = "";
        /** Other candidates that stay and still have their mark. */
        List<CalendarEvent> others = Collections.emptyList();
        /** New times of some of them, by {@link RecentEdits#keyOf}. */
        Map<String, TentativeBox.Slot> times = Collections.emptyMap();
        /** What was changed in the form, which counts for the others as well. */
        Changes changes;
        /** The name without its mark, if it was changed; else every event keeps its own. */
        String newName;
        /** Times that were only in the form so far and become events right away. */
        List<EventWriter.Draft> added = Collections.emptyList();
        /** Null when the calendar cannot be written to. */
        CalendarDialogs.TargetDestination dest;
        NotionManager.NotionEditableSchema schema;
        /** The candidates that go. */
        List<CalendarEvent> gone = Collections.emptyList();
    }

    /**
     * Takes the mark out of every other candidate that stays. Only when all of that has worked, those that go are
     * taken away. Main thread.
     *
     * @param progress gets how many of them are done
     * @param close    closes the form; runs before anything else is shown
     */
    static void settleAll(Activity activity, Choice choice, IntConsumer progress, Runnable close,
                          CalendarDialogs.Callbacks callbacks) {
        List<Kept> kept = new ArrayList<>();
        if (choice.open != null) kept.add(choice.open);
        if (choice.others.isEmpty() && choice.added.isEmpty()) {
            close.run();
            settled(activity, kept, choice.gone, "", callbacks);
            return;
        }
        Context app = activity.getApplicationContext();
        IO.execute(() -> {
            List<String> errors = Collections.synchronizedList(new ArrayList<>());
            each(choice.others, 0, (i, next) -> {
                CalendarEvent ev = choice.others.get(i);
                String key = RecentEdits.keyOf(ev);
                boolean same = choice.changes.countsFor(ev);
                List<Integer> held = same ? choice.changes.form.reminders : Tentative.held(app, key);
                String own = Tentative.strip(ev.title);
                String title = choice.newName != null || own.isEmpty() ? Tentative.strip(choice.changes.form.title) : own;
                TentativeBox.Slot moved = choice.times.get(key);
                change(app, ev, choice.changes, moved, title, why -> notShared(app, why), error -> {
                    if (error != null) {
                        errors.add(error);
                    } else {
                        kept.add(new Kept(ev, choice.newName != null ? Tentative.add(title) : ev.title,
                                ev.isNotion() || held == null ? Collections.emptyList() : new ArrayList<>(held)));
                        RecentEdits.add(app, "修改", title, moved != null ? moved.start.toLocalDate()
                                : LocalDate.ofEpochDay(ev.startEpochDay), key);
                    }
                    MAIN.post(() -> progress.accept(i + 1));
                    next.run();
                });
            }, () -> MAIN.post(() -> createSettled(activity, choice, kept, errors, progress, close, callbacks)));
        });
    }

    private static void createSettled(Activity activity, Choice choice, List<Kept> kept, List<String> errors,
                                      IntConsumer progress, Runnable close, CalendarDialogs.Callbacks callbacks) {
        if (choice.added.isEmpty()) {
            finishSettling(activity, choice, kept, errors, "", close, callbacks);
            return;
        }
        if (choice.dest == null) {
            for (EventWriter.Draft d : choice.added) errors.add("找不到可以寫入的日曆。");
            finishSettling(activity, choice, kept, errors, "", close, callbacks);
            return;
        }
        String known = Tentative.groupOf(activity, choice.openKey);
        String group = known.isEmpty() ? Tentative.newGroup() : known;
        EventWriter.createAll(activity, choice.dest, choice.added, choice.schema,
                n -> progress.accept(choice.others.size() + n), (created, error) -> {
            for (EventWriter.Draft d : choice.added) {
                CalendarEvent ev = EventWriter.created(d, choice.dest);
                if (ev == null) errors.add(error.isEmpty() ? "這個時間沒有新增。" : error);
                else kept.add(new Kept(ev, Tentative.add(d.title), ev.isNotion() ? Collections.emptyList() : d.reminders));
            }
            finishSettling(activity, choice, kept, errors, group, close, callbacks);
        });
    }

    private static void finishSettling(Activity activity, Choice choice, List<Kept> kept, List<String> errors,
                                       String group, Runnable close, CalendarDialogs.Callbacks callbacks) {
        close.run();
        if (errors.isEmpty()) {
            settled(activity, kept, choice.gone, group, callbacks);
            return;
        }
        Context app = activity.getApplicationContext();
        for (Kept k : kept) Tentative.leaveGroup(app, RecentEdits.keyOf(k.ev));
        changed(app);
        callbacks.onEventsMutated();
        if (activity.isFinishing() || activity.isDestroyed()) return;
        CalendarDialogs.showError(activity, "有 " + errors.size() + " 個時間還沒有變成正式行程",
                (choice.gone.isEmpty() ? "" : "沒有勾選的時間先留著，還沒刪掉。\n\n") + "原因：" + errors.get(0));
    }

    /**
     * The mark is out of the title of all {@code kept}. Takes the other candidates of the same form away and shows
     * the bar with 「復原」. Main thread.
     *
     * @param group for events that were not in one yet, should they become candidates again; else ""
     */
    private static void settled(Activity activity, List<Kept> kept, List<CalendarEvent> others, String group,
                                CalendarDialogs.Callbacks callbacks) {
        Context app = activity.getApplicationContext();
        List<UndoDelete.Target> targets = new ArrayList<>();
        for (CalendarEvent ev : others) {
            targets.add(new UndoDelete.Target(ev, false, CalendarDataRepository.EDIT_SCOPE_ALL));
        }
        Runnable delete = () -> {
            for (Kept k : kept) Tentative.leaveGroup(app, RecentEdits.keyOf(k.ev));
            remove(activity, kept.get(0).ev, others, targets, () -> {
            }, callbacks);
        };
        if (activity.isFinishing() || activity.isDestroyed()) {
            delete.run(); // as when the user leaves while the bar is there
            changed(app);
            return;
        }
        Dialog bar = new Dialog(activity);
        Runnable undo = UndoDelete.hold(activity, targets, bar::dismiss, delete);
        UndoDelete.showBar(activity, bar, (kept.size() == 1 ? "已變成正式行程" : kept.size() + " 個已變成正式行程")
                + (others.isEmpty() ? "" : "，另外 " + others.size() + " 個已刪除"), () -> {
            undo.run();
            IO.execute(() -> {
                List<String> errors = Collections.synchronizedList(new ArrayList<>());
                each(kept, 0, (i, next) -> {
                    Kept k = kept.get(i);
                    if (!group.isEmpty()) Tentative.join(app, RecentEdits.keyOf(k.ev), group);
                    rename(activity, k.ev, k.marked, error -> {
                        if (error != null) errors.add(error);
                        IO.execute(() -> {
                            if (error == null && !k.ev.isNotion() && Tentative.holdsReminders(app, k.marked, false)
                                    && !k.reminders.isEmpty()) {
                                Tentative.holdRows(app, k.ev.eventId, k.reminders);
                            }
                            next.run();
                        });
                    });
                }, () -> MAIN.post(() -> {
                    changed(app);
                    callbacks.onEventsMutated();
                    if (!errors.isEmpty() && !activity.isFinishing()) {
                        CalendarDialogs.showError(activity, kept.size() == 1 ? "沒有復原"
                                : "有 " + errors.size() + " 個沒有復原", errors.get(0));
                    }
                }));
            });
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

    /**
     * @param kept   gets the files that only one of those that go has; may be null
     * @param failed runs when one of them is still there
     */
    private static void remove(Activity activity, CalendarEvent kept, List<CalendarEvent> events,
                               List<UndoDelete.Target> targets, Runnable failed, CalendarDialogs.Callbacks callbacks) {
        if (events.isEmpty()) return;
        Context app = activity.getApplicationContext();
        IO.execute(() -> {
            List<String> errors = Collections.synchronizedList(new ArrayList<>());
            each(events, 0, (i, next) -> {
                CalendarEvent ev = events.get(i);
                if (kept != null) Attachments.rescue(app, RecentEdits.keyOf(ev), RecentEdits.keyOf(kept));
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
                if (!errors.isEmpty()) failed.run();
                if (!errors.isEmpty() && !activity.isFinishing()) {
                    CalendarDialogs.showError(activity, "有 " + errors.size() + " 個候選沒有刪除", errors.get(0));
                }
            }));
        });
    }

    // ===================== One form for all candidates =====================

    /**
     * Gives the other candidates what was changed on one of them. Each keeps its own time.
     *
     * @param times those that got a new one, by {@link RecentEdits#keyOf}
     */
    static void share(Activity activity, List<CalendarEvent> all, Changes c, Map<String, TentativeBox.Slot> times,
                      CalendarDialogs.Callbacks callbacks) {
        List<CalendarEvent> others = new ArrayList<>(all);
        others.removeIf(ev -> !c.countsFor(ev) && !times.containsKey(RecentEdits.keyOf(ev)));
        if (others.isEmpty()) return;
        Context app = activity.getApplicationContext();
        IO.execute(() -> {
            List<String> errors = Collections.synchronizedList(new ArrayList<>());
            each(others, 0, (i, next) -> {
                CalendarEvent ev = others.get(i);
                change(app, ev, c, times.get(RecentEdits.keyOf(ev)), null, errors::add, error -> {
                    if (error != null) errors.add(error);
                    next.run();
                });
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

    /**
     * Writes one of the other candidates. Not for the main thread.
     *
     * @param moved   its new time; null = as it was
     * @param settled its title without the mark, which makes it an event like any other; null = still 暫定
     * @param noTravel gets the reason when only its travel time did not reach Notion
     */
    private static void change(Context app, CalendarEvent ev, Changes c, TentativeBox.Slot moved, String settled,
                               Consumer<String> noTravel, Consumer<String> done) {
        boolean same = c.countsFor(ev);
        if (same) keepOnPhone(app, ev, c.form);
        boolean allDay = same || moved != null ? c.form.allDay : ev.allDay;
        TentativeBox.Slot time = moved != null ? moved : ev.allDay == allDay ? null
                : TentativeBox.Slot.of(ev, allDay, new TentativeBox.Slot(c.form.start, c.form.end));
        String title = settled != null ? settled : same ? c.title : null;
        if (!ev.isNotion()) {
            if (same) Tentative.hold(app, RecentEdits.keyOf(ev), c.form.reminders);
            CalendarDataRepository.Patch p = new CalendarDataRepository.Patch();
            p.title = title;
            if (same) {
                p.location = c.location;
                p.description = c.description;
                p.color = c.color;
                p.calendarId = c.calendarId;
            }
            p.time = time;
            p.allDay = allDay;
            boolean ok = CalendarDataRepository.patchSystemEvent(app, ev.eventId, p);
            String error = ok ? null : failure();
            if (ok && settled != null) Tentative.releaseOne(app, ev.eventId);
            done.accept(error);
            return;
        }
        if (same && !c.travelColumn.isEmpty()) {
            NotionLinks.saveTravel(app, ev.sourceKey, ev.notionPageId, c.travelColumn, c.form.travel.travel, noTravel);
        }
        if (title == null && time == null
                && (!same || c.description == null && c.address == null && c.columns == null)) {
            done.accept(null);
            return;
        }
        ZoneId zone = ZoneId.systemDefault();
        // Its own title comes from the calendar, with the icon of the page; without a schema that is taken out.
        NotionManager.updateNotionEventAsync(app, ev.sourceKey, ev.notionPageId,
                same && settled == null ? c.schema : null, title, allDay,
                time == null ? null : time.start.toLocalDate(), time == null ? null : time.end.toLocalDate(),
                time == null ? null : time.start.atZone(zone), time == null ? null : time.end.atZone(zone), "",
                same ? c.description : null, same ? c.address : null, same ? c.columns : null, callback(done));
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
     * @param known    the other candidates that the form showed
     * @param dest     null when the calendar cannot be written to
     * @param progress gets how many of them are done
     * @param close    closes the form; runs before anything else is shown
     */
    static void addTimes(Activity activity, String key, List<CalendarEvent> known, List<TentativeBox.Slot> times,
                         EventWriter.Draft form, CalendarDialogs.TargetDestination dest,
                         NotionManager.NotionEditableSchema schema, IntConsumer progress, Runnable close,
                         CalendarDialogs.Callbacks callbacks) {
        if (dest == null) {
            close.run();
            CalendarDialogs.showError(activity, "其他候選時間沒有新增", "找不到可以寫入的日曆。這個行程本身已經儲存。");
            return;
        }
        String group = Tentative.groupOf(activity, key);
        if (group.isEmpty()) group = Tentative.newGroup();
        Tentative.join(activity, key, group);
        form.holdGroup = group;
        // Someone who does not see them yet may have filled in the same ones again.
        List<TentativeBox.Slot> coming = COMING.computeIfAbsent(group, g -> new ArrayList<>());
        List<TentativeBox.Slot> there = new ArrayList<>(coming);
        Set<String> shown = new HashSet<>();
        for (CalendarEvent ev : known) shown.add(RecentEdits.keyOf(ev));
        for (CalendarEvent ev : Tentative.siblings(activity, key)) {
            if (!shown.contains(RecentEdits.keyOf(ev))) {
                there.add(TentativeBox.Slot.of(ev, form.allDay, new TentativeBox.Slot(form.start, form.end)));
            }
        }
        List<TentativeBox.Slot> missing = new ArrayList<>(times);
        missing.removeIf(s -> there.stream().anyMatch(t -> t.sameAs(s, form.allDay)));
        if (missing.isEmpty()) {
            close.run();
            callbacks.onEventsMutated();
            Toast.makeText(activity, "這些時間已經加過了，沒有重複新增", Toast.LENGTH_SHORT).show();
            return;
        }
        coming.addAll(missing);
        List<EventWriter.Draft> drafts = new ArrayList<>();
        for (TentativeBox.Slot s : missing) drafts.add(form.at(s.start, s.end));
        EventWriter.createAll(activity, dest, drafts, schema, progress, (created, error) -> {
            coming.removeAll(missing);
            if (activity.isDestroyed()) return;
            close.run();
            callbacks.onEventsMutated();
            if (error.isEmpty()) {
                Toast.makeText(activity, "✅ 已新增 " + created + " 個暫定時間", Toast.LENGTH_SHORT).show();
            } else {
                CalendarDialogs.showError(activity, "有 " + (drafts.size() - created) + " 個候選時間沒有新增",
                        "這個行程本身已經儲存。\n\n原因：" + error);
            }
        });
    }

    /** Takes one candidate away; the others stay as they are. Runs {@code gone} at once, unless it is asked first. */
    static void delete(Activity activity, CalendarEvent ev, Runnable gone, Runnable back,
                       CalendarDialogs.Callbacks callbacks) {
        if (!ev.isNotion() && !CalendarDataRepository.hasWritePermission(activity)) {
            callbacks.onRequestWritePermission();
            return;
        }
        List<CalendarEvent> one = Collections.singletonList(ev);
        List<UndoDelete.Target> target = Collections.singletonList(
                new UndoDelete.Target(ev, false, CalendarDataRepository.EDIT_SCOPE_ALL));
        String when = TentativeBox.brief(ev);
        if (!Features.on(activity, Features.UNDO_DELETE)) {
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("刪除這個暫定時間")
                    .setMessage("確定要刪除 " + when + " 嗎？其他時間會留著。")
                    .setPositiveButton("刪除", (d, w) -> {
                        gone.run();
                        remove(activity, null, one, target, back, callbacks);
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        gone.run();
        Dialog bar = new Dialog(activity);
        Runnable undo = UndoDelete.hold(activity, target, bar::dismiss,
                () -> remove(activity, null, one, target, back, callbacks));
        UndoDelete.showBar(activity, bar, "已刪除 " + when, () -> {
            undo.run();
            back.run();
            callbacks.onEventsMutated();
        });
        callbacks.onEventsMutated();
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

    /** One after the other, also when a step only ends later. Each begins on {@link #IO}. */
    private static void each(List<?> items, int index, Step step, Runnable done) {
        if (index >= items.size()) done.run();
        else step.run(index, () -> IO.execute(() -> each(items, index + 1, step, done)));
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
