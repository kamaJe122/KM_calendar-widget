package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Adds, changes or deletes one template. */
final class TemplateEditor {

    static final int[] ALARM_LEADS = {-1, 0, 30, 60, 90, 120};
    private static final int[] SLOTS = {0, 5, 10, 15, 20, 30, 60};
    private static final int[] REMINDERS = {-1, 0, 10, 30, 60, 1440};

    private TemplateEditor() {
    }

    /** @param index position in the saved list, or -1 for a new one */
    static void show(Activity activity, AppTheme.Palette palette, int index, Runnable onChanged) {
        final List<EventTemplates.Template> all = EventTemplates.load(activity);
        final EventTemplates.Template t = index >= 0 ? all.get(index) : new EventTemplates.Template();
        int side = CalendarDialogs.dp(activity, 22);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 6));

        EditText name = field(activity, palette, "名稱，例如：大夜", t.name);
        EditText title = field(activity, palette, "行程標題（空白就用名稱）", t.title);
        EditText place = field(activity, palette, "地點（可以不填）", t.location);
        box.addView(name);
        box.addView(title);
        box.addView(place);

        Switch allDay = new Switch(activity);
        allDay.setText("全天");
        allDay.setTextSize(15f);
        allDay.setTextColor(palette.textPrimary);
        allDay.setChecked(t.allDay);
        allDay.setMinHeight(CalendarDialogs.dp(activity, 46));
        box.addView(allDay, RepeatDialog.margins(activity, 6));

        LinearLayout timed = new LinearLayout(activity);
        timed.setOrientation(LinearLayout.VERTICAL);
        LinearLayout hours = new LinearLayout(activity);
        TextView from = CalendarDialogs.makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 16f);
        TextView to = CalendarDialogs.makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 16f);
        TextView info = RepeatDialog.text(activity, palette, 13f, false);
        Runnable times = () -> {
            from.setText(EventTemplates.hm(t.start));
            to.setText(t.end % 1440 == 0 ? "24:00" : EventTemplates.hm(t.end));
            int len = t.length();
            info.setText("共 " + (len / 60 > 0 ? len / 60 + " 小時" : "") + (len % 60 > 0 ? " " + len % 60 + " 分" : "")
                    + (t.end % 1440 != 0 && t.end <= t.start ? "，到隔天" : "")
                    + (t.slot > 0 ? "；按一天會建立 " + Math.max(1, len / t.slot) + " 筆" : ""));
        };
        from.setOnClickListener(v -> new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (p, h, m) -> {
            t.start = h * 60 + m;
            times.run();
        }, t.start / 60 % 24, t.start % 60, true).show());
        to.setOnClickListener(v -> new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (p, h, m) -> {
            t.end = h * 60 + m;
            times.run();
        }, t.end / 60 % 24, t.end % 60, true).show());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, CalendarDialogs.dp(activity, 44), 1f);
        half.setMarginEnd(CalendarDialogs.dp(activity, 8));
        hours.addView(from, half);
        hours.addView(to, new LinearLayout.LayoutParams(0, CalendarDialogs.dp(activity, 44), 1f));
        timed.addView(hours);
        timed.addView(info, RepeatDialog.margins(activity, 4));
        label(timed, activity, palette, "切成很多筆（看診、課程、預約）");
        List<String> slots = new ArrayList<>();
        for (int s : SLOTS) slots.add(s == 0 ? "不切" : "每 " + s + " 分");
        timed.addView(FlowRow.choices(activity, palette, slots, i -> SLOTS[i] == t.slot, i -> {
            t.slot = SLOTS[i];
            times.run();
        }), RepeatDialog.margins(activity, 6));
        label(timed, activity, palette, "鬧鐘");
        List<String> leads = new ArrayList<>();
        for (int l : ALARM_LEADS) leads.add(l < 0 ? "不響" : EventAlarmManager.leadLabel(l));
        timed.addView(FlowRow.choices(activity, palette, leads, i -> ALARM_LEADS[i] == t.alarmLead,
                i -> t.alarmLead = ALARM_LEADS[i]), RepeatDialog.margins(activity, 6));
        box.addView(timed);
        times.run();
        timed.setVisibility(t.allDay ? View.GONE : View.VISIBLE);
        allDay.setOnCheckedChangeListener((b, on) -> {
            t.allDay = on;
            timed.setVisibility(on ? View.GONE : View.VISIBLE);
        });

        label(box, activity, palette, "通知");
        List<String> rem = new ArrayList<>();
        for (int r : REMINDERS) rem.add(r < 0 ? "不提醒" : CalendarDialogs.formatReminder(r));
        box.addView(FlowRow.choices(activity, palette, rem,
                i -> t.reminders.isEmpty() ? REMINDERS[i] < 0 : t.reminders.contains(REMINDERS[i]), i -> {
                    t.reminders.clear();
                    if (REMINDERS[i] >= 0) t.reminders.add(REMINDERS[i]);
                }), RepeatDialog.margins(activity, 6));

        label(box, activity, palette, "顏色");
        FlowRow colors = new FlowRow(activity);
        List<CalendarDataRepository.EventColorOption> options = CalendarDataRepository.plainEventColors();
        if (FrostedColor.is(t.color)) { // made from an event with this color
            options.add(new CalendarDataRepository.EventColorOption("", t.color, FrostedColor.name(t.color)));
        }
        Runnable paint = () -> {
            for (int i = 0; i < colors.getChildCount(); i++) {
                int c = i == 0 ? 0 : options.get(i - 1).color;
                TextView dot = (TextView) colors.getChildAt(i);
                dot.setText(c == t.color ? "✓" : i == 0 ? "預" : "");
            }
        };
        for (int i = 0; i <= options.size(); i++) {
            final int c = i == 0 ? 0 : options.get(i - 1).color;
            TextView dot = CalendarDialogs.makeChipButton(activity, "",
                    c == 0 ? palette.textPrimary : AppTheme.textColorOnPill(c), c == 0 ? palette.chipBg : c, 15f);
            dot.setMinWidth(CalendarDialogs.dp(activity, 40));
            dot.setMinHeight(CalendarDialogs.dp(activity, 40));
            dot.setContentDescription(i == 0 ? "跟隨日曆顏色" : options.get(i - 1).name);
            dot.setOnClickListener(v -> {
                t.color = c;
                paint.run();
            });
            colors.addView(dot);
        }
        paint.run();
        box.addView(colors, RepeatDialog.margins(activity, 6));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog.Builder b = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(index >= 0 ? "修改範本" : "新增範本")
                .setView(scroll)
                .setPositiveButton("儲存", null)
                .setNegativeButton("取消", null);
        if (index >= 0) {
            b.setNeutralButton("刪除", (d, w) -> {
                all.remove(index);
                EventTemplates.save(activity, all);
                onChanged.run();
            });
        }
        AlertDialog dialog = b.create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            t.name = name.getText().toString().trim();
            t.title = title.getText().toString().trim();
            t.location = place.getText().toString().trim();
            if (t.name.isEmpty()) {
                name.setError("請輸入名稱");
                return;
            }
            if (index < 0) all.add(t);
            EventTemplates.save(activity, all);
            dialog.dismiss();
            onChanged.run();
        });
    }

    static EditText field(Activity activity, AppTheme.Palette palette, String hint, String value) {
        EditText e = new EditText(activity);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setTextColor(palette.textPrimary);
        e.setHintTextColor(palette.textSecondary);
        e.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    static void label(LinearLayout box, Activity activity, AppTheme.Palette palette, String text) {
        TextView t = RepeatDialog.text(activity, palette, 13f, false);
        t.setText(text);
        box.addView(t, RepeatDialog.margins(activity, 14));
    }
}
