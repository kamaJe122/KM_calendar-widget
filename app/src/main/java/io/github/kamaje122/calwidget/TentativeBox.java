package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The 「暫定」 part of the event editor: the switch, the candidate times and, for an event that is already in the
 * calendar, the button that settles the time. Every other field of the editor counts for all candidates.
 */
final class TentativeBox {

    /** One candidate time. For an all-day event only the dates count, and {@code end} is its last day. */
    static final class Slot {
        LocalDateTime start;
        LocalDateTime end;

        Slot(LocalDateTime start, LocalDateTime end) {
            this.start = start;
            this.end = end;
        }

        static Slot of(CalendarEvent ev) {
            if (ev.allDay) {
                return new Slot(LocalDate.ofEpochDay(ev.startEpochDay).atTime(9, 0),
                        LocalDate.ofEpochDay(ev.endEpochDay).atTime(10, 0));
            }
            ZoneId zone = ZoneId.systemDefault();
            long end = ev.hasExplicitEnd && ev.endMillis > ev.beginMillis ? ev.endMillis : ev.beginMillis + 3_600_000L;
            return new Slot(Instant.ofEpochMilli(ev.beginMillis).atZone(zone).toLocalDateTime(),
                    Instant.ofEpochMilli(end).atZone(zone).toLocalDateTime());
        }

        /** The time of an event after it was made an all-day one like the form, or the other way round. */
        static Slot of(CalendarEvent ev, boolean allDay, Slot form) {
            Slot s = of(ev);
            if (!ev.allDay || allDay) return s;
            LocalDateTime start = s.start.toLocalDate().atTime(form.start.toLocalTime());
            return new Slot(start, start.plus(Duration.between(form.start, form.end)));
        }

        Slot plusDays(long days) {
            return new Slot(start.plusDays(days), end.plusDays(days));
        }

        boolean sameAs(Slot other, boolean allDay) {
            return allDay ? start.toLocalDate().equals(other.start.toLocalDate())
                    && end.toLocalDate().equals(other.end.toLocalDate())
                    : start.equals(other.start) && end.equals(other.end);
        }

        // The same rules as for the time of any other event.

        void startAt(LocalTime time) {
            long length = Duration.between(start, end).toMinutes();
            start = start.toLocalDate().atTime(time);
            end = start.plusMinutes(length <= 0 ? 60 : length);
        }

        void endAt(LocalTime time) {
            end = end.toLocalDate().atTime(time);
            if (!end.isAfter(start) && end.toLocalDate().equals(start.toLocalDate())) end = end.plusDays(1);
        }

        void startOn(LocalDate day) {
            long days = day.toEpochDay() - start.toLocalDate().toEpochDay();
            start = start.plusDays(days);
            end = end.plusDays(days);
        }

        void endOn(LocalDate day, boolean allDay) {
            end = (day.isBefore(start.toLocalDate()) ? start.toLocalDate() : day).atTime(end.toLocalTime());
            if (!allDay && !end.isAfter(start)) end = start.plusHours(1);
        }
    }

    static final int START_DATE = 0;
    static final int END_DATE = 1;
    static final int START_TIME = 2;
    static final int END_TIME = 3;

    /** What the box has to know about the editor around it. */
    interface Form {
        /** The time of the event that is open. */
        Slot time();

        /** Lets the user change one of its four values. */
        void pick(int what);

        boolean allDay();

        /** False for an event that repeats, or whose time cannot be changed. */
        boolean takesMoreTimes();

        /** The color in which the event is shown. */
        int color();

        /** The switch was used or the list has changed: repaint, which calls {@link #refresh}. */
        void changed();

        /** The button that turns the ticked times into events like any other. */
        void settle();

        /** The user does not want the event that is open. */
        void deleteOpen();

        /**
         * The user does not want this candidate.
         *
         * @param gone runs once it is taken away
         * @param back runs when it is there again
         */
        void delete(CalendarEvent other, Runnable gone, Runnable back);

        /** Opens the share dialog with all tentative candidate times consolidated. */
        void share();
    }

    private final Activity activity;
    private final AppTheme.Palette palette;
    private final Form form;
    private final boolean isEdit;
    /** Whether the event in the calendar has the mark; only then there is something to settle. */
    private final boolean wasOn;
    private final List<CalendarEvent> others;
    private final List<Slot> added = new ArrayList<>();
    /** New times of the other candidates, by {@link RecentEdits#keyOf}. */
    private final Map<String, Slot> moved = new HashMap<>();
    /** The times that stay once the button is pressed: {@link #OPEN}, some of {@link #others} and {@link #added}. */
    private final Set<Object> ticked = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The event that is open. */
    private static final Object OPEN = new Object();
    private boolean on;
    /** How far saving has come, while it takes a while; else null. */
    private String progress;

    /** Above everything else, for an event whose time is not settled. */
    final LinearLayout settleBox;
    /** In place of the usual rows for time and date, or below them. */
    final LinearLayout view;
    /** 「(暫定)」 beside the title. */
    final TextView tag;
    private final Switch toggle;
    private final TextView toggleHint;
    private final LinearLayout list;

    /** @param others the candidates that were filled in together with this event */
    TentativeBox(Activity activity, AppTheme.Palette palette, boolean isEdit, boolean on, List<CalendarEvent> others,
                 Form form) {
        this.activity = activity;
        this.palette = palette;
        this.form = form;
        this.isEdit = isEdit;
        this.wasOn = isEdit && on;
        this.others = new ArrayList<>(others);
        this.on = on;
        ticked.add(OPEN);

        tag = new TextView(activity);
        tag.setText(Tentative.MARK);
        tag.setTextSize(19f);
        tag.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tag.setSingleLine(true);
        tag.setPadding(dp(6), dp(2), dp(6), dp(2));

        settleBox = new LinearLayout(activity);
        settleBox.setOrientation(LinearLayout.VERTICAL);
        settleBox.setPadding(dp(12), dp(12), dp(12), dp(12));

        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = text("暫定", 16f, palette.textPrimary);
        texts.addView(name);
        toggleHint = text("", 12.5f, palette.textSecondary);
        texts.addView(toggleHint);
        toggle = new Switch(activity);
        toggle.setContentDescription("暫定");
        toggle.setChecked(on);
        toggle.setTrackTintList(ColorStateList.valueOf(AppTheme.blend(palette.textDim, palette.bgCell, 0.45f)));
        LinearLayout content = new LinearLayout(activity);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(toggle);
        LinearLayout row = CalendarDialogs.makeSheetRow(activity, palette, LineIconView.HOLD, content);
        row.setOnClickListener(v -> toggle.performClick());
        view.addView(row);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        view.addView(list);
        toggle.setOnCheckedChangeListener((b, checked) -> {
            if (this.on == checked) return;
            this.on = checked;
            form.changed();
        });
    }

    boolean isOn() {
        return on;
    }

    /** For a mark that was typed, or read from Notion. The caller repaints. */
    void setOn(boolean on) {
        this.on = on;
        toggle.setChecked(on);
    }

    /** Times that are only in this form so far, besides the one of the event itself. */
    List<Slot> added() {
        return on ? added : Collections.emptyList();
    }

    List<CalendarEvent> others() {
        return new ArrayList<>(others);
    }

    /** Several times take a while to reach Notion; meanwhile the button says how far it is. */
    void setProgress(String progress) {
        this.progress = progress;
        paintSettleBox(form.color(), WayStrip.textColor(form.color(), palette));
    }

    boolean hasSeveral() {
        return on && (!added.isEmpty() || !others.isEmpty());
    }

    /** Whether the user ticks which times stay. */
    private boolean hasTicks() {
        return wasOn && hasSeveral();
    }

    boolean keepsOpen() {
        return !hasTicks() || ticked.contains(OPEN);
    }

    /** The other candidates that stay, or those that go. */
    List<CalendarEvent> others(boolean stay) {
        List<CalendarEvent> out = new ArrayList<>(others);
        out.removeIf(ev -> (hasTicks() && ticked.contains(ev)) != stay);
        return out;
    }

    /** Like {@link #added()}, but only those that stay. */
    List<Slot> addedToStay() {
        List<Slot> out = new ArrayList<>(added());
        out.removeIf(s -> !hasTicks() || !ticked.contains(s));
        return out;
    }

    /** How many times become events like any other. */
    int staying() {
        return (keepsOpen() ? 1 : 0) + others(true).size() + addedToStay().size();
    }

    /** Whether the ticks are no longer as they were when the form was opened. */
    boolean ticksChanged() {
        return hasTicks() && !(staying() == 1 && keepsOpen());
    }

    /** Other candidates that got another time in this form, by {@link RecentEdits#keyOf}. */
    Map<String, Slot> moved() {
        Map<String, Slot> out = new HashMap<>();
        for (CalendarEvent ev : hasSeveral() ? others : Collections.<CalendarEvent>emptyList()) {
            if (isMoved(ev)) out.put(RecentEdits.keyOf(ev), timeOf(ev));
        }
        return out;
    }

    private boolean isMoved(CalendarEvent ev) {
        return moved.containsKey(RecentEdits.keyOf(ev)) && !timeOf(ev).sameAs(savedTime(ev), form.allDay());
    }

    /** Times besides that of the open event that are new in the calendar. */
    List<Slot> newTimes(boolean settling) {
        List<Slot> out = new ArrayList<>(settling ? addedToStay() : added());
        for (CalendarEvent ev : hasSeveral() ? others : Collections.<CalendarEvent>emptyList()) {
            if (isMoved(ev) && (!settling || ticked.contains(ev))) out.add(timeOf(ev));
        }
        return out;
    }

    /** The candidates stand in the box, and the usual rows for time and date are not needed. */
    boolean showsTimes() {
        return on && (!isEdit || hasSeveral());
    }

    /**
     * Two candidates at the very same time are a slip of the finger.
     *
     * @param settling only those that stay count
     */
    boolean hasTwins(boolean settling) {
        List<Slot> all = new ArrayList<>(settling ? addedToStay() : added());
        if (!settling || keepsOpen()) all.add(form.time());
        for (CalendarEvent ev : settling ? others(true) : hasSeveral() ? others : Collections.<CalendarEvent>emptyList()) {
            all.add(timeOf(ev));
        }
        for (int i = 0; i < all.size(); i++) {
            for (int k = 0; k < i; k++) if (all.get(i).sameAs(all.get(k), form.allDay())) return true;
        }
        return false;
    }

    /** Collects all active candidate times currently in the form, sorted chronologically. */
    List<EventShareHelper.Candidate> candidatesForShare(Context context, String openOriginLink, boolean openShowEnd) {
        boolean ad = form.allDay();
        List<EventShareHelper.Candidate> raw = new ArrayList<>();
        raw.add(EventShareHelper.Candidate.of(form.time(), ad || openShowEnd, openOriginLink));
        for (CalendarEvent other : others) {
            Slot s = timeOf(other);
            boolean showEnd = ad || isMoved(other) || (other.allDay ? openShowEnd : other.hasExplicitEnd);
            raw.add(EventShareHelper.Candidate.of(s, showEnd, EventShareHelper.originLink(context, other, null)));
        }
        for (Slot s : added) {
            raw.add(EventShareHelper.Candidate.of(s, ad || openShowEnd, ""));
        }
        return EventShareHelper.Candidate.sortAndDedupe(raw, ad);
    }

    // ===================== Painting =====================

    void refresh() {
        int color = form.color();
        int ink = WayStrip.textColor(color, palette);
        tag.setTextColor(ink);
        tag.setBackground(CalendarDialogs.roundedBg(WayStrip.patchColor(color, palette), dp(8)));
        toggleHint.setText(hasTicks() ? "勾選要留下的，點時間可調整，按 ✕ 刪除"
                : on ? "斜線顯示，標題加上 " + Tentative.MARK
                : wasOn && !others.isEmpty() ? "只有這一個變成正式行程，其他候選會留著" : "時間還沒確定");
        toggle.setThumbTintList(ColorStateList.valueOf(on ? palette.selectedStroke : palette.textDim));
        view.setPadding(0, dp(on ? 4 : 0), dp(on ? 10 : 0), dp(on ? 4 : 0));
        view.setBackground(!on ? null : CalendarDialogs.roundedBg(AppTheme.blend(palette.selectedStroke,
                palette.cardElevated, palette.isDark ? 0.16f : 0.09f), dp(14)));
        list.removeAllViews();
        if (showsTimes()) addTimes();
        if (on) {
            boolean canAddMore = form.takesMoreTimes() && added.size() + others.size() + 1 < Tentative.MAX_CANDIDATES;
            int totalCandidates = 1 + others.size() + added.size();
            LinearLayout btnRow = new LinearLayout(activity);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.setMargins(dp(10), dp(4), 0, dp(8));
            if (canAddMore) {
                TextView more = CalendarDialogs.makeChipButton(activity, "＋ 再加一個時間", palette.textPrimary,
                        palette.cardElevated, 14.5f);
                more.setMinHeight(dp(46));
                more.setSingleLine(true);
                more.setEllipsize(TextUtils.TruncateAt.END);
                more.setOnClickListener(v -> pickNew());
                LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                moreLp.setMarginEnd(dp(8));
                btnRow.addView(more, moreLp);
            }
            String shareLabel = totalCandidates > 1
                    ? "↗ 分享 " + totalCandidates + " 個時間"
                    : "↗ 分享暫定時間";
            TextView share = CalendarDialogs.makeChipButton(activity, shareLabel,
                    palette.isMonochrome ? palette.textPrimary : palette.selectedStroke,
                    palette.cardElevated, 14.5f);
            share.setMinHeight(dp(46));
            share.setSingleLine(true);
            share.setEllipsize(TextUtils.TruncateAt.END);
            share.setOnClickListener(v -> form.share());
            btnRow.addView(share, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            list.addView(btnRow, rowLp);
        }
        paintSettleBox(color, ink);
    }

    /** Asks for the day and then for the time of one more candidate. Without an answer nothing is added. */
    private void pickNew() {
        if (progress != null) return; // it is being written right now
        Slot next = lastTime().plusDays(1);
        pickDay(next.start.toLocalDate(), day -> {
            next.startOn(day);
            if (form.allDay()) {
                add(next);
                return;
            }
            pickHour(next.start, time -> {
                next.startAt(time); // as long as the one before
                add(next);
            });
        });
    }

    private void add(Slot slot) {
        List<Slot> all = new ArrayList<>(added);
        all.add(form.time());
        for (CalendarEvent ev : others) all.add(timeOf(ev));
        for (Slot s : all) {
            if (!s.sameAs(slot, form.allDay())) continue;
            Toast.makeText(activity, "這個時間已經在清單裡了", Toast.LENGTH_SHORT).show();
            return;
        }
        added.add(slot);
        form.changed();
    }

    private void pickDay(LocalDate at, Consumer<LocalDate> picked) {
        new DatePickerDialog(activity, AppTheme.dialogTheme(activity),
                (p, y, m, d) -> picked.accept(LocalDate.of(y, m + 1, d)),
                at.getYear(), at.getMonthValue() - 1, at.getDayOfMonth()).show();
    }

    private void pickHour(LocalDateTime at, Consumer<LocalTime> picked) {
        new TimePickerDialog(activity, AppTheme.dialogTheme(activity),
                (p, h, m) -> picked.accept(LocalTime.of(h, m)), at.getHour(), at.getMinute(), true).show();
    }

    /** The last one in the list, which the next one follows. */
    private Slot lastTime() {
        if (!added.isEmpty()) return added.get(added.size() - 1);
        Slot last = form.time();
        for (CalendarEvent ev : others) {
            Slot s = timeOf(ev);
            if (s.start.isAfter(last.start)) last = s;
        }
        return last;
    }

    private Slot timeOf(CalendarEvent other) {
        Slot s = moved.get(RecentEdits.keyOf(other));
        return s != null ? s : savedTime(other);
    }

    private Slot savedTime(CalendarEvent other) {
        return Slot.of(other, form.allDay(), form.time());
    }

    private void addTimes() {
        List<Object> saved = new ArrayList<>(others);
        saved.add(OPEN);
        saved.sort(Comparator.comparing(c -> slotOf(c).start)); // as they are numbered in the calendar
        int number = 1;
        for (Object c : saved) list.addView(timeRow(number++, c));
        for (Slot s : added) list.addView(timeRow(number++, s));
    }

    private Slot slotOf(Object candidate) {
        return candidate == OPEN ? form.time()
                : candidate instanceof Slot ? (Slot) candidate : timeOf((CalendarEvent) candidate);
    }

    /** @param candidate {@link #OPEN}, one of {@link #others} or one of {@link #added} */
    private View timeRow(int number, Object candidate) {
        Slot s = slotOf(candidate);
        CalendarEvent other = candidate instanceof CalendarEvent ? (CalendarEvent) candidate : null;
        if (other != null && !form.takesMoreTimes()) return row(number, plainTime(s), dayBelow(s), candidate);
        boolean allDay = form.allDay();
        boolean marked = candidate == OPEN && isEdit && hasSeveral();
        FlowRow line = new FlowRow(activity);
        line.addView(value(CalendarDialogs.formatSheetDate(s.start.toLocalDate()), marked, "日期",
                v -> pick(candidate, START_DATE)));
        boolean sameDay = s.end.toLocalDate().equals(s.start.toLocalDate());
        if (allDay) {
            line.addView(value(sameDay ? "→ 當天" : "→ " + CalendarDialogs.formatSheetDate(s.end.toLocalDate()), marked,
                    "結束日期", v -> pick(candidate, END_DATE)));
        } else {
            // From and until of one day stay side by side, however narrow the phone is.
            LinearLayout hours = new LinearLayout(activity);
            ViewGroup to = sameDay ? hours : line;
            to.addView(value(hm(s.start), marked, "開始時間", v -> pick(candidate, START_TIME)));
            TextView dash = text("–", 16f, palette.textSecondary);
            dash.setGravity(Gravity.CENTER_VERTICAL);
            dash.setMinHeight(dp(40));
            if (sameDay) dash.setPadding(dp(4), 0, dp(4), 0);
            to.addView(dash);
            if (sameDay) {
                line.addView(hours);
            } else {
                line.addView(value(CalendarDialogs.formatSheetDate(s.end.toLocalDate()), marked, "結束日期",
                        v -> pick(candidate, END_DATE)));
            }
            to.addView(value(hm(s.end), marked, "結束時間", v -> pick(candidate, END_TIME)));
        }
        return row(number, line, other != null && isMoved(other)
                ? "原本是 " + describe(savedTime(other), allDay).replace('　', ' ')
                : dayBelow(s) + (marked ? "　← 你點的這個" : ""), candidate);
    }

    private static String dayBelow(Slot s) {
        return LunarCalendarHelper.getFullDateLabel(s.start.toLocalDate());
    }

    private View plainTime(Slot s) {
        TextView time = text(describe(s, form.allDay()), 16f, palette.textPrimary);
        time.setGravity(Gravity.CENTER_VERTICAL);
        time.setMinHeight(dp(40));
        return time;
    }

    private View row(int number, View line, String below, Object candidate) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(2), 0, dp(4));
        TextView circle = text(String.valueOf(number), 14f, palette.todayText);
        circle.setTypeface(Typeface.DEFAULT_BOLD);
        circle.setGravity(Gravity.CENTER);
        circle.setBackground(CalendarDialogs.roundedBg(palette.todayFill, dp(13)));
        LinearLayout.LayoutParams circleLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        circleLp.setMarginEnd(dp(8));
        row.addView(circle, circleLp);
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(line);
        texts.addView(text(below, 12.5f, palette.textSecondary));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (candidate instanceof Slot || hasTicks() && !others.isEmpty()) {
            TextView remove = CalendarDialogs.makeIconButton(activity, "✕", palette.textSecondary, 16f);
            remove.setMinWidth(0);
            remove.setContentDescription((candidate instanceof Slot ? "拿掉第 " : "刪除第 ") + number + " 個時間");
            remove.setOnClickListener(v -> remove(candidate));
            row.addView(remove, new LinearLayout.LayoutParams(dp(38), dp(48)));
        }
        if (hasTicks()) {
            CheckBox tick = new CheckBox(activity);
            tick.setChecked(ticked.contains(candidate));
            tick.setContentDescription("留下第 " + number + " 個時間");
            tick.setButtonTintList(ColorStateList.valueOf(palette.selectedStroke));
            tick.setMinimumHeight(dp(48));
            tick.setOnCheckedChangeListener((b, checked) -> {
                if (checked) ticked.add(candidate);
                else ticked.remove(candidate);
                paintSettleBox(form.color(), WayStrip.textColor(form.color(), palette));
            });
            row.addView(tick);
        }
        return row;
    }

    private void remove(Object candidate) {
        if (progress != null) return; // it is being written right now
        if (candidate == OPEN) {
            form.deleteOpen();
            return;
        }
        if (candidate instanceof Slot) {
            added.remove(candidate);
            ticked.remove(candidate);
            form.changed();
            return;
        }
        CalendarEvent ev = (CalendarEvent) candidate;
        boolean stayed = ticked.contains(ev);
        form.delete(ev, () -> {
            others.remove(ev);
            ticked.remove(ev);
            form.changed();
        }, () -> {
            others.add(ev);
            if (stayed) ticked.add(ev);
            form.changed();
        });
    }

    private TextView value(String label, boolean bold, String what, View.OnClickListener onClick) {
        TextView t = text(label, 16f, palette.textPrimary);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(40));
        t.setContentDescription(what + " " + label);
        CalendarDialogs.applyRipple(t, false);
        t.setOnClickListener(onClick);
        return t;
    }

    private void pick(Object candidate, int what) {
        if (candidate == OPEN) {
            form.pick(what);
            return;
        }
        Slot now = slotOf(candidate);
        Slot extra = candidate instanceof Slot ? now : new Slot(now.start, now.end);
        Runnable picked = () -> {
            if (candidate instanceof CalendarEvent) moved.put(RecentEdits.keyOf((CalendarEvent) candidate), extra);
            form.changed();
        };
        if (what == START_DATE || what == END_DATE) {
            pickDay((what == START_DATE ? extra.start : extra.end).toLocalDate(), day -> {
                if (what == START_DATE) extra.startOn(day);
                else extra.endOn(day, form.allDay());
                picked.run();
            });
        } else {
            pickHour(what == START_TIME ? extra.start : extra.end, time -> {
                if (what == START_TIME) extra.startAt(time);
                else extra.endAt(time);
                picked.run();
            });
        }
    }

    // ===================== Settling =====================

    private void paintSettleBox(int color, int ink) {
        settleBox.removeAllViews();
        settleBox.setVisibility(wasOn && on ? View.VISIBLE : View.GONE);
        if (!wasOn || !on) return;
        GradientDrawable ground = CalendarDialogs.roundedBg(WayStrip.patchColor(color, palette), dp(18));
        ground.setStroke(Math.max(1, dp(1.3f)), WayStrip.readable(color, palette.bgCell, palette.textPrimary, 1.8),
                dp(4.5f), dp(3));
        settleBox.setBackground(ground);
        int staying = staying();
        TextView button = text(progress != null ? progress : settleLabel(), 18f, palette.todayText);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(56));
        button.setBackground(CalendarDialogs.roundedBg(palette.todayFill, dp(28)));
        button.setAlpha(staying == 0 || progress != null ? 0.45f : 1f);
        button.setOnClickListener(v -> {
            if (staying > 0) form.settle();
            else Toast.makeText(activity, "請先在下面勾選要留下的時間", Toast.LENGTH_SHORT).show();
        });
        settleBox.addView(button, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!hasTicks()) {
            TextView note = text(Tentative.MARK + " 會拿掉，下面的資料都留著", 14f, ink);
            note.setGravity(Gravity.CENTER);
            note.setPadding(0, dp(8), 0, 0);
            settleBox.addView(note);
            return;
        }
        List<Object> all = new ArrayList<>(others);
        all.add(OPEN);
        all.addAll(added());
        all.sort(Comparator.comparing(c -> slotOf(c).start));
        List<Object> stay = new ArrayList<>(all);
        stay.removeIf(c -> !ticked.contains(c));
        List<Object> go = new ArrayList<>(all);
        go.removeIf(ticked::contains);
        // Always the same lines, so that the ticks below do not move away from the finger.
        addOutcome("留下", 0xFF1F6B57, staying == 0 ? "還沒勾選" : staying == 1
                ? describe(slotOf(stay.get(0)), form.allDay()) : shortTimes(stay, all), ink);
        addOutcome("刪掉", 0xFFA23A2A, staying == 0 || go.isEmpty() ? "沒有"
                : "同一組的 " + shortTimes(go, all), ink);
        addOutcome("不動", 0xFF5B5850, "其他所有暫定行程", ink);
    }

    String settleLabel() {
        int staying = staying();
        return !hasTicks() ? "確定這個時間" : staying == 0 ? "先勾選要留下的時間"
                : !ticksChanged() ? "就選這個時間" : staying == 1 ? "確定勾選的時間" : "確定這 " + staying + " 個時間";
    }

    private void addOutcome(String what, int color, String which, int ink) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, 0);
        TextView label = text(what, 14f, palette.isMonochrome ? palette.todayText : 0xFFFFFFFF);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dp(9), dp(1), dp(9), dp(2));
        label.setBackground(CalendarDialogs.roundedBg(palette.isMonochrome ? palette.todayFill : color, dp(8)));
        row.addView(label);
        TextView text = text(which, 15f, ink);
        text.setPadding(dp(10), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settleBox.addView(row);
    }

    /** Their days, with the hour where the day alone would not tell one of all the candidates from another. */
    private String shortTimes(List<Object> some, List<Object> all) {
        Map<LocalDate, LocalDateTime> days = new HashMap<>();
        boolean twice = false;
        for (Object c : all) {
            LocalDateTime start = slotOf(c).start;
            LocalDateTime first = days.putIfAbsent(start.toLocalDate(), start);
            twice |= first != null && !first.equals(start);
        }
        List<String> out = new ArrayList<>();
        for (Object c : some) {
            LocalDateTime start = slotOf(c).start;
            out.add(start.getMonthValue() + "月" + start.getDayOfMonth() + "日"
                    + (twice && !form.allDay() ? " " + hm(start) : ""));
        }
        return String.join("、", out);
    }

    /** 「1月5日 14:00」 */
    static String brief(CalendarEvent ev) {
        LocalDateTime start = Slot.of(ev).start;
        return start.getMonthValue() + "月" + start.getDayOfMonth() + "日" + (ev.allDay ? "" : " " + hm(start));
    }

    /** 「1月5日 週二　14:00–17:00」 */
    static String describe(Slot s, boolean allDay) {
        String day = CalendarDialogs.formatSheetDate(s.start.toLocalDate());
        boolean sameDay = s.end.toLocalDate().equals(s.start.toLocalDate());
        String endDay = sameDay ? "" : CalendarDialogs.formatSheetDate(s.end.toLocalDate());
        if (allDay) return sameDay ? day : day + " – " + endDay;
        return day + "　" + hm(s.start) + "–" + (sameDay ? "" : endDay + " ") + hm(s.end);
    }

    private static String hm(LocalDateTime t) {
        return String.format(Locale.US, "%02d:%02d", t.getHour(), t.getMinute());
    }

    private TextView text(String text, float sp, int color) {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    /** The title with something that stays beside it, however long the title is. */
    static final class TitleLine extends ViewGroup {
        private final View title;
        private final View tag;
        private final int gap;

        TitleLine(Context context, View title, View tag) {
            super(context);
            this.title = title;
            this.tag = tag;
            gap = CalendarDialogs.dp(context, 4);
            addView(title);
            addView(tag);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int height = 0;
            if (tag.getVisibility() == GONE) {
                title.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), free);
            } else {
                tag.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), free);
                title.measure(MeasureSpec.makeMeasureSpec(Math.max(0, width - tag.getMeasuredWidth() - gap),
                        MeasureSpec.AT_MOST), free);
                height = tag.getMeasuredHeight();
            }
            setMeasuredDimension(width, Math.max(height, title.getMeasuredHeight()));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int height = b - t;
            int top = (height - title.getMeasuredHeight()) / 2;
            title.layout(0, top, title.getMeasuredWidth(), top + title.getMeasuredHeight());
            if (tag.getVisibility() == GONE) return;
            int left = title.getMeasuredWidth() + gap;
            top = (height - tag.getMeasuredHeight()) / 2;
            tag.layout(left, top, left + tag.getMeasuredWidth(), top + tag.getMeasuredHeight());
        }
    }
}
