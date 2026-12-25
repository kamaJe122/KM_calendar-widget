package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** 側邊欄 → 匯入·匯出. */
final class ExportDialog {

    private ExportDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));

        TextView in = RepeatDialog.text(activity, palette, 16f, true);
        in.setText("匯入");
        box.addView(in);
        TextView inNote = RepeatDialog.text(activity, palette, 13f, false);
        inNote.setText("學校或公司給的 .ics 行事曆檔，或 .csv 班表。會先列出來給你勾，匯入後也能全部復原。");
        box.addView(inNote, RepeatDialog.margins(activity, 4));
        box.addView(TitleRulesDialog.button(activity, palette, "選一個檔案", true, () -> FilesActivity.pick(activity)),
                RepeatDialog.margins(activity, 8));

        TextView out = RepeatDialog.text(activity, palette, 16f, true);
        out.setText("匯出");
        box.addView(out, RepeatDialog.margins(activity, 22));
        final LocalDate today = LocalDate.now();
        final LocalDate[] range = {today.withDayOfMonth(1), today.withDayOfMonth(today.lengthOfMonth())};
        TextView from = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        TextView to = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        final Runnable dates = () -> {
            from.setText("從 " + words(range[0]));
            to.setText("到 " + words(range[1]));
        };
        final int[] preset = {0};
        final LocalDate last = today.minusMonths(1);
        final LocalDate[][] presets = {{range[0], range[1]},
                {last.withDayOfMonth(1), last.withDayOfMonth(last.lengthOfMonth())},
                {today, today.plusMonths(3)},
                {today.withDayOfYear(1), today.withDayOfYear(today.lengthOfYear())}};
        FlowRow periods = FlowRow.choices(activity, palette, Arrays.asList("這個月", "上個月", "接下來 3 個月", "今年"),
                i -> i == preset[0], i -> {
                    preset[0] = i;
                    range[0] = presets[i][0];
                    range[1] = presets[i][1];
                    dates.run();
                });
        box.addView(periods, RepeatDialog.margins(activity, 6));
        from.setOnClickListener(v -> pickDay(activity, range[0], d -> {
            range[0] = d;
            if (range[1].isBefore(d)) range[1] = d;
            preset[0] = -1;
            periods.repaint(palette, i -> false);
            dates.run();
        }));
        to.setOnClickListener(v -> pickDay(activity, range[1], d -> {
            range[1] = d;
            if (range[0].isAfter(d)) range[0] = d;
            preset[0] = -1;
            periods.repaint(palette, i -> false);
            dates.run();
        }));
        dates.run();
        FlowRow days = new FlowRow(activity);
        days.addView(from);
        days.addView(to);
        box.addView(days, RepeatDialog.margins(activity, 8));
        Switch notes = new Switch(activity);
        notes.setText("包含說明、備註和金額");
        notes.setTextColor(palette.textPrimary);
        notes.setTextSize(15f);
        notes.setMinHeight(CalendarDialogs.dp(activity, 48));
        box.addView(notes, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView note = RepeatDialog.text(activity, palette, 13f, false);
        note.setText("只匯出側邊欄有勾選的日曆。重複活動會寫成一筆一筆。");
        box.addView(note);
        FlowRow go = new FlowRow(activity);
        go.addView(TitleRulesDialog.button(activity, palette, "試算表 .csv", true, () ->
                export(activity, note, range, FilesActivity.CSV, notes.isChecked())));
        go.addView(TitleRulesDialog.button(activity, palette, "行事曆檔 .ics", true, () ->
                export(activity, note, range, FilesActivity.ICS, notes.isChecked())));
        box.addView(go, RepeatDialog.margins(activity, 10));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("匯入·匯出")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .show();
    }

    private static void export(Activity activity, TextView note, LocalDate[] range, String kind, boolean withNotes) {
        final Context app = activity.getApplicationContext();
        final LocalDate first = range[0];
        final LocalDate last = range[1];
        note.setText("正在整理…");
        new Thread(() -> {
            List<CalendarEvent> events = CalendarDataRepository.loadEventsInRange(
                    app, first, last, AppPrefs.getAppHiddenCalendars(app));
            activity.runOnUiThread(() -> {
                note.setText(events.isEmpty() ? "這段時間沒有行程。" : "共 " + events.size() + " 筆。");
                if (events.isEmpty()) return;
                DateTimeFormatter f = DateTimeFormatter.BASIC_ISO_DATE;
                FilesActivity.export(activity, "KM_" + first.format(f) + "_" + last.format(f), kind, events, withNotes);
            });
        }, "km-export-load").start();
    }

    private static String words(LocalDate d) {
        return d.getYear() + "/" + d.getMonthValue() + "/" + d.getDayOfMonth();
    }

    private static void pickDay(Activity activity, LocalDate at, Consumer<LocalDate> onPick) {
        new DatePickerDialog(activity, AppTheme.dialogTheme(activity),
                (p, y, m, d) -> onPick.accept(LocalDate.of(y, m + 1, d)),
                at.getYear(), at.getMonthValue() - 1, at.getDayOfMonth()).show();
    }
}
