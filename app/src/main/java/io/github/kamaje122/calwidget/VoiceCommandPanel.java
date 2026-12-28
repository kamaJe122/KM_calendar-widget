package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.Intent;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/**
 * The part of the voice panel for events that are already there: it answers questions, deletes and changes.
 * What will happen is shown first, and nothing is written before the button is pressed.
 */
final class VoiceCommandPanel {

    private static final int SHOWN = 30;
    /** 有空嗎 without a time of day looks at these hours. */
    private static final int DAY_FROM = 8 * 60;
    private static final int DAY_TO = 22 * 60;
    private static final String NO_PERMISSION = "還沒有行事曆權限，所以沒有找 Google 日曆。";

    private final VoiceEventActivity panel;
    private final AppTheme.Palette palette;
    private final ZoneId zone = ZoneId.systemDefault();
    private final ExecutorService reader = Executors.newSingleThreadExecutor();

    /** Everything that can be found; null until it is needed. */
    private List<CalendarEvent> pool;
    private int loads;
    private boolean loading;
    private boolean askedPermission;

    private SpokenCommand command;
    private SpokenCommand.Found found;
    /** The user said that a new event was meant. */
    private boolean asNew;
    /** The ones to delete, or the one to change. */
    private final Set<CalendarEvent> chosen = new LinkedHashSet<>();
    private boolean busy;
    private List<CalendarEvent> deleted;
    private Runnable undo;

    VoiceCommandPanel(VoiceEventActivity panel, AppTheme.Palette palette) {
        this.panel = panel;
        this.palette = palette;
    }

    // ===================== What the panel around it needs =====================

    /** Before something new is said. */
    void reset() {
        UndoDelete.flush();
        deleted = null;
        command = null;
        asNew = false;
        forget();
    }

    /** The calendar may have changed: read it again when it is needed. */
    void forget() {
        pool = null;
        loads++;
        loading = false;
    }

    void close() {
        reader.shutdown();
    }

    /** @return false when the sentence is a new event */
    boolean understand(String text, LocalDateTime now, boolean canBeNew) {
        if (deleted != null) return true;
        command = asNew ? null : SpokenCommand.parse(text, now, LunarCalendarHelper::next);
        found = null;
        chosen.clear();
        if (command == null) return false;
        if (!command.problem.isEmpty()) return true;
        if (pool == null) {
            load();
            return true;
        }
        found = command.find(pool, zone);
        if (!command.sure && canBeNew && (found.list.isEmpty() || found.loose || found.others)) {
            command = null;
            return false;
        }
        choose();
        return true;
    }

    boolean isOn() {
        return command != null;
    }

    boolean isBusy() {
        return busy;
    }

    /** An answer may go away with a tap beside the panel; anything else has to be kept or closed on purpose. */
    boolean isAnswer() {
        return isOn() && command.kind == SpokenCommand.ASK;
    }

    private void load() {
        if (!CalendarDataRepository.hasReadPermission(panel) && !askedPermission) {
            askedPermission = true;
            panel.askForCalendar();
        }
        if (loading) return;
        loading = true;
        final int mine = ++loads;
        final Context app = panel.getApplicationContext();
        reader.execute(() -> {
            List<CalendarEvent> all = CalendarDataRepository.loadSearchPool(app, AppPrefs.getAppHiddenCalendars(app));
            panel.runOnUiThread(() -> {
                if (mine != loads || panel.isDestroyed()) return;
                loading = false;
                pool = all;
                panel.understand();
            });
        });
    }

    /** What is ticked to begin with: only what was clearly meant. */
    private void choose() {
        List<CalendarEvent> list = shown();
        if (command.kind == SpokenCommand.ASK || found.loose || found.others) return;
        if (list.size() == 1) {
            chosen.add(list.get(0));
        } else if (command.kind == SpokenCommand.DELETE && (command.query.all || found.several && namesDiffer(list))) {
            for (CalendarEvent ev : list) {
                // 刪除明天所有行程 does not mean the trip that began last week.
                if (command.query.from == null || ev.startEpochDay >= command.query.from.toEpochDay()) chosen.add(ev);
            }
        }
    }

    private static boolean namesDiffer(List<CalendarEvent> list) {
        Set<String> names = new HashSet<>();
        for (CalendarEvent ev : list) if (!names.add(ev.title)) return false;
        return true;
    }

    private List<CalendarEvent> shown() {
        return found.list.subList(0, Math.min(SHOWN, found.list.size()));
    }

    // ===================== What is on the panel =====================

    void draw() {
        LinearLayout cards = panel.cards;
        cards.removeAllViews();
        if (deleted != null) {
            drawDeleted();
        } else if (!command.problem.isEmpty()) {
            panel.heading.setText("再補一點");
            say(command.problem, true);
            buttons("我要新增行程", "");
        } else if (found == null) {
            panel.heading.setText("正在找行程…");
            buttons("", "");
        } else if (command.kind == SpokenCommand.ASK) {
            drawAnswer();
        } else if (found.list.isEmpty()) {
            panel.heading.setText("找不到" + command.what());
            sayWhyNothing();
            buttons("我要新增行程", "");
        } else if (command.kind == SpokenCommand.DELETE) {
            drawDelete();
        } else {
            drawChange();
        }
    }

    private void buttons(String second, String main) {
        panel.showButtons(second, main);
    }

    private void drawAnswer() {
        SpokenCommand.Query q = command.query;
        String when = command.when();
        List<CalendarEvent> list = new ArrayList<>(found.list);
        List<CalendarEvent> wholeDay = new ArrayList<>();
        if (q.hasTime()) {
            for (CalendarEvent ev : list) if (ev.allDay) wholeDay.add(ev);
            list.removeAll(wholeDay);
        }
        int n = list.size();
        boolean named = !q.words.isEmpty() || !q.calendar.isEmpty();
        String title;
        if (found.loose) {
            title = "找不到" + command.what();
        } else if (named) {
            title = n == 0 ? "找不到" + command.what()
                    : q.pick != SpokenCommand.ANY ? when + which(q.pick) + name()
                    : found.moreDates ? name() + "接下來的時間"
                    : when.isEmpty() && command.isOver(list.get(0), zone) ? name() + "接下來沒有了"
                    : (when.isEmpty() ? "找到" : when + (q.rest ? "還有" : "有")) + " " + n + " 筆" + name();
        } else if (q.free) {
            title = n == 0 ? when + "有空" : (q.times.isEmpty() ? when + "有 " : when + "沒空，有 ") + n + " 個行程";
        } else if (q.pick != SpokenCommand.ANY) {
            title = n == 0 ? "沒有找到行程" : when + which(q.pick) + "行程";
        } else {
            title = n == 0 ? when + (q.rest ? "沒有其他行程了" : "沒有行程") : when + (q.rest ? "還有 " : "有 ") + n + " 個行程";
        }
        panel.heading.setText(title);

        if (found.loose) say("相近的有：", false);
        else if (n == 0 && named) sayWhyNothing();
        else if (!CalendarDataRepository.hasReadPermission(panel)) say(NO_PERMISSION, true);
        List<CalendarEvent> over = new ArrayList<>();
        for (CalendarEvent ev : list) if (command.isOver(ev, zone)) over.add(ev);
        boolean split = !over.isEmpty() && over.size() < n;
        if (split) list.removeAll(over);
        else if (!over.isEmpty() && named && when.isEmpty() && q.pick == SpokenCommand.ANY) say("最近的是：", false);
        int room = addAnswers(list, SHOWN);
        if (found.moreDates) say("重複的行程只列最近 3 次。", false);
        if (q.free) sayGaps();
        if (split) {
            say("已經過了", false);
            room = addAnswers(over, room);
        }
        if (!wholeDay.isEmpty()) {
            say("全天的行程", false);
            room = addAnswers(wholeDay, room);
        }
        if (found.list.size() > SHOWN) say("還有 " + (found.list.size() - SHOWN) + " 筆沒有列出來，可以說得更明確一點。", false);
        buttons("我要新增行程", dayToShow() == null ? "" : "看日曆");
    }

    private int addAnswers(List<CalendarEvent> list, int room) {
        for (CalendarEvent ev : list.subList(0, Math.min(room, list.size()))) {
            View row = eventCard(ev, found.list.size() <= 5, false, false);
            row.setOnClickListener(v -> open(ev));
            panel.cards.addView(row, RepeatDialog.margins(panel, 8));
        }
        return Math.max(0, room - list.size());
    }

    private static String which(int pick) {
        return pick == SpokenCommand.NEXT ? "下一個" : pick == SpokenCommand.PREVIOUS ? "上一個"
                : pick == SpokenCommand.EARLIEST ? "最早的" : "最晚的";
    }

    private String name() {
        SpokenCommand.Query q = command.query;
        return q.words.isEmpty() ? "「" + q.calendar + "」日曆的行程" : "「" + q.words + "」";
    }

    /** The free hours of the days that were asked about. */
    private void sayGaps() {
        SpokenCommand.Query q = command.query;
        LocalDate today = panel.now.toLocalDate();
        if (q.from == null || !q.times.isEmpty() && q.until < 0) return;
        LocalDate first = q.from.isBefore(today) ? today : q.from;
        long days = ChronoUnit.DAYS.between(first, q.to) + 1;
        if (days < 1) return;
        FreeTime.Wish w = new FreeTime.Wish();
        w.days = (int) Math.min(days, 14);
        w.length = 30;
        w.from = q.until >= 0 ? q.times.get(q.times.size() - 1) : q.hourFrom >= 0 ? q.hourFrom : DAY_FROM;
        w.to = q.until >= 0 ? q.until : q.hourTo >= 0 ? q.hourTo : DAY_TO;
        if (w.to > 1440) w.to -= 1440;
        List<FreeTime.Span> spans = FreeTime.find(pool, w, first, zone, System.currentTimeMillis());
        say("有空的時間（" + hm(w.from) + "–" + hm(w.to) + "）", false);
        LinearLayout box = new LinearLayout(panel);
        box.setBackground(CalendarDialogs.roundedBg(cardColor(), panel.dp(14)));
        TextView t = RepeatDialog.text(panel, palette, 15f, true);
        t.setPadding(panel.dp(14), panel.dp(11), panel.dp(14), panel.dp(12));
        t.setLineSpacing(panel.dp(4), 1f);
        t.setText(spans.isEmpty() ? "沒有 30 分鐘以上的空檔" : FreeTime.text(spans, zone));
        box.addView(t);
        panel.cards.addView(box, RepeatDialog.margins(panel, 8));
    }

    private static String hm(int minutes) {
        return minutes / 60 + ":" + (minutes % 60 < 10 ? "0" : "") + minutes % 60;
    }

    private void drawDelete() {
        int n = shown().size();
        int ticked = chosen.size();
        if (found.loose || found.others) {
            panel.heading.setText("找不到" + command.what());
            say(found.loose ? "是這個嗎？要刪的請打勾。" : "這段時間的行程有這些，要刪的請打勾。", false);
        } else if (n == 1) {
            panel.heading.setText("要刪除這個行程嗎？");
        } else {
            panel.heading.setText(ticked == 0 ? "要刪除哪一個？" : "要刪除這 " + ticked + " 個行程嗎？");
        }
        boolean only = n == 1 && !found.loose && !found.others;
        for (CalendarEvent ev : shown()) {
            View row = eventCard(ev, true, !only, chosen.contains(ev));
            if (!only) {
                row.setOnClickListener(v -> {
                    if (busy) return;
                    if (!chosen.remove(ev)) chosen.add(ev);
                    draw();
                });
            }
            panel.cards.addView(row, RepeatDialog.margins(panel, 8));
        }
        sayRest();
        buttons("我要新增行程", ticked == 0 ? "" : ticked == 1 ? "刪除" : "刪除 " + ticked + " 筆");
    }

    private void drawChange() {
        if (chosen.isEmpty()) {
            boolean near = found.loose || found.others;
            panel.heading.setText(near ? "找不到" + command.what() : "要改哪一個？");
            if (near) say(found.loose ? "是這個嗎？請點要改的那一個。" : "這段時間的行程有這些，請點要改的那一個。", false);
            else if (command.query.all) say("一次改一個，請點要改的那一個。", false);
            for (CalendarEvent ev : shown()) {
                View row = eventCard(ev, true, false, false);
                row.setOnClickListener(v -> {
                    chosen.add(ev);
                    draw();
                });
                panel.cards.addView(row, RepeatDialog.margins(panel, 8));
            }
            sayRest();
            buttons("我要新增行程", "");
            return;
        }
        CalendarEvent ev = chosen.iterator().next();
        SpokenCommand.After after = after(ev);
        panel.heading.setText(after.problem.isEmpty() ? "要這樣改嗎？" : "再補一點");
        panel.cards.addView(changeCard(ev, after), RepeatDialog.margins(panel, 8));
        if (!after.problem.isEmpty()) say(after.problem, true);
        if (!after.note.isEmpty()) say("※ " + after.note, true);
        boolean others = found.list.size() > 1 || found.loose || found.others;
        buttons(others ? "改別的" : "我要新增行程", after.problem.isEmpty() ? "修改" : "");
    }

    private void drawDeleted() {
        int n = deleted.size();
        panel.heading.setText(n == 1 ? "已刪除「" + title(deleted.get(0)) + "」" : "已刪除 " + n + " 個行程");
        if (undo != null) say(UndoDelete.WAIT_MS / 1000 + " 秒內可以按「復原」救回來。", false);
        buttons(undo == null ? "" : "復原", "完成");
    }

    private void sayWhyNothing() {
        SpokenCommand.Query q = command.query;
        LocalDate today = panel.now.toLocalDate();
        List<String> why = new ArrayList<>();
        if (found.noCalendar) why.add("沒有叫「" + q.calendar + "」的日曆，或裡面沒有行程。");
        if (q.from != null && (q.to.isBefore(today.minusYears(2)) || q.from.isAfter(today.plusYears(3)))) {
            why.add("只找得到前 2 年到後 3 年的行程。");
        }
        if (!CalendarDataRepository.hasReadPermission(panel)) {
            why.add(NO_PERMISSION);
        } else if (!AppPrefs.getAppHiddenCalendars(panel).isEmpty()) {
            why.add("沒有勾選顯示的日曆不會找。");
        }
        why.add("可以改上面那句話，只說名稱的一部分也行。");
        say(String.join("\n", why), false);
    }

    private void sayRest() {
        if (found.list.size() > SHOWN) say("還有 " + (found.list.size() - SHOWN) + " 筆沒有列出來，可以說得更明確一點。", false);
    }

    private void say(String text, boolean warn) {
        TextView t = RepeatDialog.text(panel, palette, 14f, false);
        if (warn) t.setTextColor(AppTheme.warningText(palette));
        t.setLineSpacing(panel.dp(3), 1f);
        t.setText(text);
        panel.cards.addView(t, RepeatDialog.margins(panel, 10));
    }

    // ===================== Cards =====================

    private int cardColor() {
        return palette.isDark ? palette.bgCanvas : palette.bgCellOutsideMonth;
    }

    private static String title(CalendarEvent ev) {
        return ev.title.isEmpty() ? "沒有標題" : ev.title;
    }

    private LinearLayout column(LinearLayout row, CalendarEvent ev) {
        row.setBackground(CalendarDialogs.roundedBg(cardColor(), panel.dp(14)));
        row.setClipToOutline(true);
        View stripe = new View(panel);
        stripe.setBackground(CalendarDialogs.roundedBg(AppTheme.displayEventColor(ev.color, palette), 0));
        row.addView(stripe, new LinearLayout.LayoutParams(panel.dp(5), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout col = new LinearLayout(panel);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(panel.dp(13), panel.dp(10), panel.dp(12), panel.dp(11));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return col;
    }

    private View eventCard(CalendarEvent ev, boolean full, boolean tick, boolean ticked) {
        LinearLayout row = new LinearLayout(panel);
        LinearLayout col = column(row, ev);
        TextView name = RepeatDialog.text(panel, palette, 16.5f, true);
        name.setText(ev.title.isEmpty() ? title(ev) : ev.shownTitle());
        col.addView(name);
        TextView time = RepeatDialog.text(panel, palette, 14.5f, true);
        time.setTypeface(android.graphics.Typeface.DEFAULT);
        time.setText(panel.when(start(ev), end(ev), ev.allDay));
        col.addView(time, RepeatDialog.margins(panel, 2));
        if (!ev.location.isEmpty()) panel.addLine(col, LineIconView.PIN, ev.location);
        if (full && !ev.calendarName.isEmpty()) {
            panel.addLine(col, LineIconView.CALENDAR, AppTheme.plainLabel(ev.calendarName));
        }
        if (tick) {
            TextView box = CalendarDialogs.makeChipButton(panel, ticked ? "✓" : "", palette.todayText, 0, 15f);
            android.graphics.drawable.GradientDrawable circle = CalendarDialogs.roundedBg(
                    ticked ? palette.todayFill : 0, panel.dp(14));
            if (!ticked) circle.setStroke(panel.dp(2), palette.textDim);
            box.setBackground(circle);
            box.setContentDescription(ticked ? "已選" : "未選");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(panel.dp(28), panel.dp(28));
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.setMarginEnd(panel.dp(14));
            row.addView(box, lp);
        }
        return row;
    }

    /** The old values crossed out, with the new ones under them. */
    private View changeCard(CalendarEvent ev, SpokenCommand.After after) {
        LinearLayout row = new LinearLayout(panel);
        LinearLayout col = column(row, ev);
        boolean ok = after.problem.isEmpty();
        boolean renamed = ok && !after.title.equals(ev.title);
        TextView name = RepeatDialog.text(panel, palette, renamed ? 14.5f : 17f, !renamed);
        name.setText(title(ev));
        col.addView(name);
        if (renamed) {
            cross(name);
            TextView now = RepeatDialog.text(panel, palette, 17f, true);
            now.setText(after.title);
            col.addView(now, RepeatDialog.margins(panel, 1));
        }
        String was = panel.when(start(ev), end(ev), ev.allDay);
        compare(col, LineIconView.CLOCK, was,
                ok && after.moved ? panel.when(after.start, after.end, after.allDay) : was);
        if (!ev.location.isEmpty() || ok && !after.location.isEmpty()) {
            compare(col, LineIconView.PIN, ev.location, ok ? after.location : ev.location);
        }
        if (ok && after.reminders != null) {
            List<String> bells = new ArrayList<>();
            for (int m : after.reminders) bells.add(CalendarDialogs.formatReminder(m));
            compare(col, LineIconView.BELL, "", bells.isEmpty() ? "不提醒" : String.join("、", bells));
        }
        if (!ev.calendarName.isEmpty()) panel.addLine(col, LineIconView.CALENDAR, AppTheme.plainLabel(ev.calendarName));
        return row;
    }

    private void compare(LinearLayout col, int icon, String was, String now) {
        if (was.equals(now)) {
            panel.addLine(col, icon, was);
            return;
        }
        if (!was.isEmpty()) cross(panel.addLine(col, icon, was));
        TextView t = panel.addLine(col, was.isEmpty() ? icon : LineIconView.NONE, now.isEmpty() ? "（清空）" : now);
        t.setTextSize(15.5f);
        t.setTextColor(palette.textPrimary);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }

    private static void cross(TextView t) {
        t.setPaintFlags(t.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
    }

    private LocalDateTime start(CalendarEvent ev) {
        return ev.allDay ? LocalDate.ofEpochDay(ev.startEpochDay).atStartOfDay()
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(ev.beginMillis), zone);
    }

    private LocalDateTime end(CalendarEvent ev) {
        return ev.allDay ? LocalDate.ofEpochDay(Math.max(ev.startEpochDay, ev.endEpochDay)).atStartOfDay()
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(
                        ev.hasExplicitEnd ? Math.max(ev.beginMillis, ev.endMillis) : ev.beginMillis), zone);
    }

    private SpokenCommand.After after(CalendarEvent ev) {
        return command.apply(start(ev), end(ev), ev.allDay, ev.title, ev.location);
    }

    // ===================== The two buttons =====================

    /** 復原, 改別的 or 我要新增行程. */
    void second() {
        if (busy) return;
        if (undo != null) {
            undo.run();
            deleted = null;
            panel.input.setEnabled(true);
            panel.understand();
        } else if (command.kind == SpokenCommand.CHANGE && !chosen.isEmpty() && found != null
                && (found.list.size() > 1 || found.loose || found.others)) {
            chosen.clear();
            draw();
        } else {
            asNew = true;
            panel.understand();
        }
    }

    /** 看日曆, 刪除, 修改 or 完成. */
    void press() {
        if (busy) return;
        if (deleted != null) {
            LocalDate day = start(deleted.get(0)).toLocalDate();
            UndoDelete.flush();
            panel.finishWith(new Intent().putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, day.toEpochDay()), false);
        } else if (command.kind == SpokenCommand.ASK) {
            panel.finishWith(new Intent().putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, dayToShow().toEpochDay()), true);
        } else if (command.kind == SpokenCommand.DELETE) {
            delete(new ArrayList<>(chosen));
        } else {
            change(chosen.iterator().next());
        }
    }

    private void open(CalendarEvent ev) {
        Intent data = new Intent().putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY, ev.startEpochDay);
        ev.writeToIntent(data);
        panel.finishWith(data, true);
    }

    /** The day the calendar opens at: the first event that is still to come, or the day that was asked about. */
    private LocalDate dayToShow() {
        LocalDate today = panel.now.toLocalDate();
        LocalDate from = command.query.from;
        LocalDate to = command.query.to;
        for (CalendarEvent ev : found.list) {
            if (command.isOver(ev, zone)) continue;
            LocalDate day = LocalDate.ofEpochDay(ev.startEpochDay);
            return from != null && day.isBefore(from) ? from : day;
        }
        if (from != null) return from.isBefore(today) && !to.isBefore(today) ? today : from;
        return found.list.isEmpty() ? null : LocalDate.ofEpochDay(found.list.get(0).startEpochDay);
    }

    /** @return the row in the phone's calendar, or null after saying why it cannot be changed */
    private CalendarDataRepository.SystemEventMeta writable(CalendarEvent ev, String what) {
        CalendarDataRepository.SystemEventMeta meta = CalendarDataRepository.inspectSystemEvent(panel, ev.eventId);
        if (meta != null && meta.writable) return meta;
        CalendarDialogs.showError(panel, "不能" + what + "「" + title(ev) + "」", meta == null
                ? "找不到這個行程，可能已經被刪除或移走了。" : "「" + ev.calendarName + "」是唯讀日曆，只能看不能改。");
        return null;
    }

    private boolean needsPermission(List<CalendarEvent> list) {
        for (CalendarEvent ev : list) {
            if (ev.isNotion() || CalendarDataRepository.hasWritePermission(panel)) continue;
            panel.askForCalendar();
            return true;
        }
        return false;
    }

    // ===================== Deleting =====================

    private void delete(List<CalendarEvent> list) {
        if (list.isEmpty() || needsPermission(list)) return;
        int repeating = 0;
        for (CalendarEvent ev : list) {
            if (ev.isNotion()) continue;
            CalendarDataRepository.SystemEventMeta meta = writable(ev, "刪除");
            if (meta == null) return;
            if (meta.recurring) repeating++;
        }
        if (repeating == 0) {
            delete(list, CalendarDataRepository.EDIT_SCOPE_SINGLE);
        } else {
            CalendarDialogs.promptRecurringScope(panel, repeating == 1 ? "刪除重複活動" : "刪除 " + repeating + " 個重複活動",
                    "刪除", wholeSeries() ? 2 : 0, scope -> delete(list, scope));
        }
    }

    /** 每週三的英文課, or 所有英文課 without a day, means the series and not one date of it. */
    private boolean wholeSeries() {
        return command.query.series || command.query.all && command.query.from == null;
    }

    private void delete(List<CalendarEvent> list, int scope) {
        list.sort(Comparator.comparingLong(ev -> ev.beginMillis));
        List<CalendarEvent> going = new ArrayList<>();
        List<UndoDelete.Target> targets = new ArrayList<>();
        Set<Long> series = new HashSet<>();
        for (CalendarEvent ev : list) {
            boolean one = ev.isNotion() || scope == CalendarDataRepository.EDIT_SCOPE_SINGLE;
            if (!one && !series.add(ev.eventId)) continue; // goes with the first date of it
            going.add(ev);
            targets.add(new UndoDelete.Target(ev, !ev.isNotion(), ev.isNotion()
                    ? CalendarDataRepository.EDIT_SCOPE_ALL : scope));
        }
        Runnable write = () -> {
            for (int i = 0; i < going.size(); i++) delete(going.get(i), targets.get(i));
            EventReminderManager.scheduleAsync(panel.getApplicationContext());
        };
        deleted = list;
        if (Features.on(panel, Features.UNDO_DELETE)) {
            undo = UndoDelete.hold(panel, targets, () -> {
                undo = null;
                draw();
            }, write);
        } else {
            write.run();
        }
        pool = null; // read again without them
        panel.input.setEnabled(false); // the sentence is done with; the microphone starts the next one
        draw();
    }

    /** The panel may be closed by now, so what goes wrong is said wherever the user is. */
    private void delete(CalendarEvent ev, UndoDelete.Target target) {
        final Context app = panel.getApplicationContext();
        if (ev.isNotion()) {
            NotionManager.trashNotionEventAsync(app, ev.notionPageId, new NotionManager.MutationCallback() {
                @Override
                public void onSuccess() {
                    UndoDelete.settled(target);
                    CalendarDialogs.afterNotionDelete(app, ev);
                }

                @Override
                public void onError(String message) {
                    UndoDelete.settled(target);
                    notDeleted(app, ev, message);
                }
            });
            return;
        }
        // Looked up anew: when several dates of a series go, each one changes it, and the last may already be gone.
        CalendarDataRepository.SystemEventMeta meta = CalendarDataRepository.inspectSystemEvent(app, ev.eventId);
        boolean repeating = meta != null && meta.recurring;
        boolean ok = meta == null || (repeating
                ? CalendarDataRepository.deleteSystemEvent(app, meta, target.scope, ev.beginMillis, ev.allDay)
                : CalendarDataRepository.deleteSystemEvent(app, ev.eventId));
        UndoDelete.settled(target);
        if (ok) CalendarDialogs.afterSystemDelete(app, ev, repeating, target.scope);
        else notDeleted(app, ev, CalendarDataRepository.lastWriteError());
    }

    private static void notDeleted(Context app, CalendarEvent ev, String why) {
        Toast.makeText(app, "「" + title(ev) + "」沒有刪除成功" + (TextUtils.isEmpty(why) ? "" : "：" + why),
                Toast.LENGTH_LONG).show();
    }

    // ===================== Changing =====================

    private void change(CalendarEvent ev) {
        SpokenCommand.After after = after(ev);
        if (!after.problem.isEmpty()) return;
        List<CalendarEvent> one = new ArrayList<>();
        one.add(ev);
        if (needsPermission(one)) return;
        if (ev.isNotion()) {
            unlessClash(ev, after, () -> changePage(ev, after));
            return;
        }
        CalendarDataRepository.SystemEventMeta meta = writable(ev, "修改");
        if (meta == null) return;
        IntConsumer write = scope -> unlessClash(ev, after, () -> changeRow(ev, meta, scope, after));
        if (meta.recurring) {
            CalendarDialogs.promptRecurringScope(panel, "修改重複活動", "儲存", wholeSeries() ? 2 : 0, write);
        } else {
            write.accept(CalendarDataRepository.EDIT_SCOPE_SINGLE);
        }
    }

    private void unlessClash(CalendarEvent ev, SpokenCommand.After after, Runnable write) {
        List<Conflicts.Slot> slots = new ArrayList<>();
        if (after.moved && !after.allDay) slots.add(new Conflicts.Slot(millis(after.start), millis(after.end)));
        Conflicts.askThen(panel, Conflicts.find(panel, slots, after.location, ev), write);
    }

    private long millis(LocalDateTime t) {
        return t.atZone(zone).toInstant().toEpochMilli();
    }

    private void changeRow(CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta, int scope,
                           SpokenCommand.After after) {
        long id = CalendarDialogs.changeSystemEvent(panel, ev, meta, scope, after.title, after.location, after.allDay,
                after.start.toLocalDate(), after.end.toLocalDate(), millis(after.start), millis(after.end));
        if (id < 0L) {
            CalendarDialogs.showWriteError(panel, "修改失敗", "行程沒有被修改。");
            return;
        }
        if (after.reminders != null) CalendarDataRepository.saveEventReminders(panel, id, after.reminders);
        changed(after);
    }

    private void changePage(CalendarEvent ev, SpokenCommand.After after) {
        busy(true);
        NotionManager.fetchEditableSchemaAsync(panel, ev.sourceKey, null, new NotionManager.SchemaCallback() {
            @Override
            public void onReady(NotionManager.NotionEditableSchema schema) {
                boolean newPlace = !after.location.equals(ev.location);
                String newTitle = after.title.equals(ev.title) ? null : after.title;
                if (after.moved && !schema.dateEditable) {
                    notChanged("這個 Notion 日期來自公式或關聯欄位，不能從這裡改時間。");
                    return;
                }
                if (newPlace && (schema.address == null || !schema.address.isWritable())) {
                    notChanged("這個 Notion 資料庫沒有可以直接寫字的地點欄位，請到 Notion 修改地點。");
                    return;
                }
                if (newPlace && !schema.address.takes(after.location)) {
                    notChanged("「" + after.location + "」不是 Notion「" + schema.address.prop
                            + "」現有的選項。請點開這個行程，在「" + schema.address.prop + "」選擇或新增。");
                    return;
                }
                if (newTitle == null && !newPlace && !after.moved) {
                    pageChanged(ev, after);
                    return;
                }
                NotionManager.updateNotionEventAsync(panel, ev.sourceKey, ev.notionPageId, schema, newTitle,
                        after.allDay, after.moved ? after.start.toLocalDate() : null, after.end.toLocalDate(),
                        after.start.atZone(zone), after.end.atZone(zone), "", null,
                        newPlace ? schema.address.withText(after.location) : null, null,
                        new NotionManager.MutationCallback() {
                            @Override
                            public void onSuccess() {
                                pageChanged(ev, after);
                            }

                            @Override
                            public void onError(String message) {
                                notChanged(message);
                            }
                        });
            }

            @Override
            public void onError(String message) {
                notChanged("讀取 Notion 欄位失敗：" + message);
            }
        });
    }

    private void pageChanged(CalendarEvent ev, SpokenCommand.After after) {
        Context app = panel.getApplicationContext();
        if (after.reminders != null) AppPrefs.setCustomNotionReminders(app, ev.notionPageId, after.reminders);
        RecentEdits.add(app, "修改", after.title, after.start.toLocalDate(), RecentEdits.keyOf(ev));
        changed(after);
    }

    private void changed(SpokenCommand.After after) {
        busy = false;
        Context app = panel.getApplicationContext();
        CalendarWidgetProvider.updateAll(app);
        EventReminderManager.scheduleAsync(app);
        Toast.makeText(app, "✅ 已修改「" + after.title + "」", Toast.LENGTH_SHORT).show();
        panel.finishWith(new Intent().putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY,
                after.start.toLocalDate().toEpochDay()), false);
    }

    private void notChanged(String why) {
        busy(false);
        if (panel.isFinishing() || panel.isDestroyed()) {
            Toast.makeText(panel.getApplicationContext(), "修改失敗：" + why, Toast.LENGTH_LONG).show();
        } else {
            CalendarDialogs.showError(panel, "修改失敗", why);
        }
    }

    private void busy(boolean on) {
        busy = on;
        draw();
        panel.setBusy(on, "儲存中…");
    }
}
