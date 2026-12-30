package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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

        /** 「就選這個時間」 or 「確定這個時間」 */
        void settle();
    }

    private final Activity activity;
    private final AppTheme.Palette palette;
    private final Form form;
    private final boolean isEdit;
    /** Whether the event in the calendar has the mark; only then there is something to settle. */
    private final boolean wasOn;
    private final List<CalendarEvent> others;
    private final List<Slot> added = new ArrayList<>();
    private boolean on;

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
        this.others = others;
        this.on = on;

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
        return others;
    }

    boolean hasSeveral() {
        return on && (!added.isEmpty() || !others.isEmpty());
    }

    /** The candidates stand in the box, and the usual rows for time and date are not needed. */
    boolean showsTimes() {
        return on && (!isEdit || hasSeveral());
    }

    /** Two candidates at the very same time are a slip of the finger. */
    boolean hasTwins() {
        List<Slot> all = new ArrayList<>(added());
        all.add(form.time());
        for (CalendarEvent ev : hasSeveral() ? others : Collections.<CalendarEvent>emptyList()) all.add(timeOf(ev));
        for (int i = 0; i < all.size(); i++) {
            for (int k = 0; k < i; k++) if (all.get(i).sameAs(all.get(k), form.allDay())) return true;
        }
        return false;
    }

    // ===================== Painting =====================

    void refresh() {
        int color = form.color();
        int ink = WayStrip.textColor(color, palette);
        tag.setTextColor(ink);
        tag.setBackground(CalendarDialogs.roundedBg(WayStrip.patchColor(color, palette), dp(8)));
        toggleHint.setText(on ? "斜線顯示，標題加上 " + Tentative.MARK
                : wasOn && !others.isEmpty() ? "只有這一個變成正式行程，其他候選會留著" : "時間還沒確定");
        toggle.setThumbTintList(ColorStateList.valueOf(on ? palette.selectedStroke : palette.textDim));
        view.setPadding(0, dp(on ? 4 : 0), dp(on ? 10 : 0), dp(on ? 4 : 0));
        view.setBackground(!on ? null : CalendarDialogs.roundedBg(AppTheme.blend(palette.selectedStroke,
                palette.cardElevated, palette.isDark ? 0.16f : 0.09f), dp(14)));
        list.removeAllViews();
        if (showsTimes()) addTimes();
        if (on && form.takesMoreTimes() && added.size() + others.size() + 1 < Tentative.MAX_CANDIDATES) {
            TextView more = CalendarDialogs.makeChipButton(activity, "＋ 再加一個時間", palette.textPrimary,
                    palette.cardElevated, 16f);
            more.setMinHeight(dp(46));
            more.setOnClickListener(v -> {
                added.add(lastTime().plusDays(1));
                form.changed();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(10), dp(4), 0, dp(8));
            list.addView(more, lp);
        }
        paintSettleBox(color, ink);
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
        return Slot.of(other, form.allDay(), form.time());
    }

    private void addTimes() {
        List<Slot> saved = new ArrayList<>();
        Slot open = form.time();
        saved.add(open);
        for (CalendarEvent ev : others) saved.add(timeOf(ev));
        saved.sort(Comparator.comparing(s -> s.start)); // as they are numbered in the calendar
        int number = 1;
        for (Slot s : saved) {
            list.addView(s == open ? timeRow(number++, null, true) : otherRow(number++, s));
        }
        for (Slot s : added) list.addView(timeRow(number++, s, false));
    }

    private View timeRow(int number, Slot extra, boolean isOpen) {
        Slot s = extra == null ? form.time() : extra;
        boolean allDay = form.allDay();
        boolean marked = isOpen && isEdit && hasSeveral();
        FlowRow line = new FlowRow(activity);
        line.addView(value(CalendarDialogs.formatSheetDate(s.start.toLocalDate()), marked, "日期",
                v -> pick(extra, START_DATE)));
        boolean sameDay = s.end.toLocalDate().equals(s.start.toLocalDate());
        if (allDay) {
            line.addView(value(sameDay ? "→ 當天" : "→ " + CalendarDialogs.formatSheetDate(s.end.toLocalDate()), marked,
                    "結束日期", v -> pick(extra, END_DATE)));
        } else {
            line.addView(value(hm(s.start), marked, "開始時間", v -> pick(extra, START_TIME)));
            TextView dash = text("–", 16f, palette.textSecondary);
            dash.setGravity(Gravity.CENTER_VERTICAL);
            dash.setMinHeight(dp(40));
            line.addView(dash);
            if (!sameDay) {
                line.addView(value(CalendarDialogs.formatSheetDate(s.end.toLocalDate()), marked, "結束日期",
                        v -> pick(extra, END_DATE)));
            }
            line.addView(value(hm(s.end), marked, "結束時間", v -> pick(extra, END_TIME)));
        }
        LinearLayout row = row(number, line, LunarCalendarHelper.getFullDateLabel(s.start.toLocalDate())
                + (marked ? "　← 你點的這個" : ""));
        if (extra != null) {
            TextView remove = CalendarDialogs.makeIconButton(activity, "✕", palette.textSecondary, 16f);
            remove.setContentDescription("拿掉第 " + number + " 個時間");
            remove.setOnClickListener(v -> {
                added.remove(extra);
                form.changed();
            });
            row.addView(remove);
        }
        return row;
    }

    private View otherRow(int number, Slot s) {
        TextView time = text(describe(s, form.allDay()), 16f, palette.textPrimary);
        time.setGravity(Gravity.CENTER_VERTICAL);
        time.setMinHeight(dp(40));
        return row(number, time, LunarCalendarHelper.getFullDateLabel(s.start.toLocalDate()));
    }

    private LinearLayout row(int number, View line, String below) {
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
        return row;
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

    private void pick(Slot extra, int what) {
        if (extra == null) {
            form.pick(what);
        } else if (what == START_DATE || what == END_DATE) {
            LocalDate at = (what == START_DATE ? extra.start : extra.end).toLocalDate();
            new DatePickerDialog(activity, AppTheme.dialogTheme(activity), (p, y, m, d) -> {
                if (what == START_DATE) extra.startOn(LocalDate.of(y, m + 1, d));
                else extra.endOn(LocalDate.of(y, m + 1, d), form.allDay());
                form.changed();
            }, at.getYear(), at.getMonthValue() - 1, at.getDayOfMonth()).show();
        } else {
            LocalDateTime at = what == START_TIME ? extra.start : extra.end;
            new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (p, h, m) -> {
                if (what == START_TIME) extra.startAt(LocalTime.of(h, m));
                else extra.endAt(LocalTime.of(h, m));
                form.changed();
            }, at.getHour(), at.getMinute(), true).show();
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
        TextView button = text(others.isEmpty() ? "確定這個時間" : "就選這個時間", 18f, palette.todayText);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(56));
        button.setBackground(CalendarDialogs.roundedBg(palette.todayFill, dp(28)));
        button.setOnClickListener(v -> form.settle());
        settleBox.addView(button, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (others.isEmpty()) {
            TextView note = text(Tentative.MARK + " 會拿掉，下面的資料都留著", 14f, ink);
            note.setGravity(Gravity.CENTER);
            note.setPadding(0, dp(8), 0, 0);
            settleBox.addView(note);
            return;
        }
        addOutcome("留下", 0xFF1F6B57, describe(form.time(), form.allDay()), ink);
        addOutcome("刪掉", 0xFFA23A2A, "同一組的 " + String.join("、", shortTimes()), ink);
        addOutcome("不動", 0xFF5B5850, "其他所有暫定行程", ink);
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

    /** The days of the other candidates, with the hour where the day alone would not tell them apart. */
    private List<String> shortTimes() {
        Set<LocalDate> days = new HashSet<>();
        days.add(form.time().start.toLocalDate());
        boolean twice = false;
        for (CalendarEvent ev : others) twice |= !days.add(Slot.of(ev).start.toLocalDate());
        List<String> out = new ArrayList<>();
        for (CalendarEvent ev : others) {
            Slot s = Slot.of(ev);
            out.add(s.start.getMonthValue() + "月" + s.start.getDayOfMonth() + "日"
                    + (twice && !ev.allDay ? " " + hm(s.start) : ""));
        }
        return out;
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
