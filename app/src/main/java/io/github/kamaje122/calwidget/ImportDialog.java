package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** What a calendar file holds, before anything is added; and the way back afterwards. */
final class ImportDialog {

    private static final int SHOWN = 200;

    private ImportDialog() {
    }

    static List<EventWriter.Draft> parse(Context context, String text) {
        return IcsFile.looksRight(text) ? IcsFile.read(text, ZoneId.systemDefault())
                : SheetFile.read(text, LocalDate.now(), EventTemplates.load(context));
    }

    static void show(Activity activity, AppTheme.Palette palette, List<EventWriter.Draft> drafts, Set<Integer> have,
                     Runnable onClosed) {
        final List<CalendarDialogs.TargetDestination> destinations = CalendarDialogs.loadCreateDestinations(activity);
        if (destinations.isEmpty()) {
            AlertDialog d = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("沒有可以寫入的日曆")
                    .setMessage("請先打開 KM 行事曆，允許讀寫手機的日曆，或連結 Notion。")
                    .setPositiveButton("好", null).create();
            d.setOnDismissListener(x -> onClosed.run());
            d.show();
            return;
        }
        final int[] dest = {Math.max(0, CalendarDialogs.indexOfDestination(
                destinations, AppPrefs.getDefaultCreateCalendar(activity)))};
        final boolean[] on = new boolean[drafts.size()];
        for (int i = 0; i < on.length; i++) on[i] = !have.contains(i);

        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        TextView where = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        final Runnable showWhere = () -> where.setText("存到："
                + AppTheme.plainLabel(destinations.get(dest[0]).collapsedLabel) + " ▾");
        showWhere.run();
        box.addView(where);
        if (!have.isEmpty()) {
            TextView note = RepeatDialog.text(activity, palette, 13f, false);
            note.setText("有 " + have.size() + " 筆在行事曆裡已經有了（標題和時間一樣），先幫你取消勾選。");
            box.addView(note, RepeatDialog.margins(activity, 8));
        }
        FlowRow quick = new FlowRow(activity);
        box.addView(quick, RepeatDialog.margins(activity, 10));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);

        final AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("檔案裡有 " + drafts.size() + " 筆行程")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("匯入", null)
                .create();
        final boolean[] done = {false};
        dialog.setOnDismissListener(d -> {
            if (!done[0]) onClosed.run();
        });
        final Runnable count = () -> {
            int n = 0;
            for (boolean b : on) if (b) n++;
            TextView go = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            go.setText("匯入 " + n + " 筆");
            go.setEnabled(n > 0);
        };
        final List<CheckBox> boxes = new ArrayList<>();
        for (int i = 0; i < Math.min(SHOWN, drafts.size()); i++) {
            final int index = i;
            EventWriter.Draft d = drafts.get(i);
            CheckBox c = new CheckBox(activity);
            c.setText(when(d) + "\n" + d.title + (d.location.isEmpty() ? "" : "　📍 " + d.location));
            c.setTextSize(14f);
            c.setTextColor(palette.textPrimary);
            c.setButtonTintList(android.content.res.ColorStateList.valueOf(palette.todayFill));
            c.setPadding(CalendarDialogs.dp(activity, 6), CalendarDialogs.dp(activity, 7), 0, CalendarDialogs.dp(activity, 7));
            c.setChecked(on[i]);
            c.setOnCheckedChangeListener((b, checked) -> {
                on[index] = checked;
                count.run();
            });
            boxes.add(c);
            list.addView(c);
        }
        if (drafts.size() > SHOWN) {
            TextView more = RepeatDialog.text(activity, palette, 13f, false);
            more.setText("還有 " + (drafts.size() - SHOWN) + " 筆沒有列出來，會一起匯入。");
            list.addView(more, RepeatDialog.margins(activity, 8));
        }
        quick.addView(TitleRulesDialog.button(activity, palette, "全選", false, () -> setAll(on, boxes, i -> true)));
        quick.addView(TitleRulesDialog.button(activity, palette, "全不選", false, () -> setAll(on, boxes, i -> false)));
        quick.addView(TitleRulesDialog.button(activity, palette, "只選今天以後", false, () -> setAll(on, boxes,
                i -> !have.contains(i) && !drafts.get(i).end.toLocalDate().isBefore(LocalDate.now()))));
        where.setOnClickListener(v -> {
            String[] names = new String[destinations.size()];
            for (int i = 0; i < names.length; i++) {
                names[i] = AppTheme.plainLabel(destinations.get(i).collapsedLabel);
            }
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("存到哪個日曆")
                    .setSingleChoiceItems(names, dest[0], (d, w) -> {
                        dest[0] = w;
                        showWhere.run();
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
        dialog.show();
        count.run();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<EventWriter.Draft> chosen = new ArrayList<>();
            for (int i = 0; i < on.length; i++) if (on[i]) chosen.add(drafts.get(i));
            if (!destinations.get(dest[0]).isNotion && !CalendarDataRepository.hasWritePermission(activity)) {
                CalendarDialogs.showError(activity, "還沒有允許寫入日曆", "請先打開 KM 行事曆，允許讀寫手機的日曆。");
                return;
            }
            TextView go = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            go.setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            dialog.setCancelable(false);
            EventWriter.createAll(activity, destinations.get(dest[0]), chosen, null,
                    n -> go.setText(n + " / " + chosen.size()),
                    (created, error) -> {
                        if (Screens.isGone(activity)) return;
                        done[0] = true;
                        dialog.dismiss();
                        result(activity, chosen, created, error, onClosed);
                    });
        });
    }

    private static void setAll(boolean[] on, List<CheckBox> boxes, java.util.function.IntPredicate which) {
        for (int i = 0; i < on.length; i++) {
            on[i] = which.test(i);
            if (i < boxes.size()) boxes.get(i).setChecked(on[i]);
        }
        // Rows that are not listed change nothing on screen, so the count is refreshed through a listed one.
        if (!boxes.isEmpty()) {
            CheckBox first = boxes.get(0);
            boolean was = first.isChecked();
            first.setChecked(!was);
            first.setChecked(was);
        }
    }

    private static void result(Activity activity, List<EventWriter.Draft> chosen, int created, String error,
                               Runnable onClosed) {
        List<String> keys = new ArrayList<>();
        for (EventWriter.Draft d : chosen) if (!d.createdKey.isEmpty()) keys.add(d.createdKey);
        AlertDialog.Builder b = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(error.isEmpty() ? "✅ 已匯入 " + created + " 筆" : "只匯入了 " + created + " 筆")
                .setMessage(error.isEmpty() ? "選錯日曆或檔案的話，可以按「全部復原」刪掉剛才這 " + created + " 筆。"
                        : "還有 " + (chosen.size() - created) + " 筆沒有匯入。\n\n原因：" + error)
                .setPositiveButton("好", null);
        final boolean[] undoing = {false};
        if (!keys.isEmpty()) {
            b.setNegativeButton("全部復原", (d, w) -> {
                undoing[0] = true;
                Toast.makeText(activity, "正在復原…", Toast.LENGTH_SHORT).show();
                EventWriter.removeAll(activity, keys, left -> {
                    Toast.makeText(activity, left == 0 ? "已復原，刪掉 " + keys.size() + " 筆"
                            : "有 " + left + " 筆沒有刪掉，請在行事曆裡手動刪除", Toast.LENGTH_LONG).show();
                    onClosed.run();
                });
            });
        }
        AlertDialog dialog = b.create();
        dialog.setOnDismissListener(d -> {
            if (!undoing[0]) onClosed.run();
        });
        dialog.show();
    }

    static String when(EventWriter.Draft d) {
        LocalDate day = d.start.toLocalDate();
        LocalDate last = d.end.toLocalDate();
        String year = day.getYear() == LocalDate.now().getYear() ? "" : day.getYear() + "/";
        if (d.allDay) {
            return year + FreeTime.dayLabel(day) + (last.isAfter(day) ? "–" + FreeTime.dayLabel(last) : "") + "　全天";
        }
        return year + FreeTime.dayLabel(day) + "　" + hm(d.start.toLocalTime()) + "–" + hm(d.end.toLocalTime())
                + (last.isAfter(day) && d.end.toLocalTime().toSecondOfDay() > 0 ? "（隔天）" : "");
    }

    private static String hm(LocalTime t) {
        return EventTemplates.hm(t.getHour() * 60 + t.getMinute());
    }

    /** Which of them the calendar already has: the same title at the same time. */
    static Set<Integer> already(Context context, List<EventWriter.Draft> drafts) {
        Set<Integer> out = new HashSet<>();
        if (drafts.isEmpty()) return out;
        LocalDate first = null;
        LocalDate last = null;
        for (EventWriter.Draft d : drafts) {
            LocalDate day = d.start.toLocalDate();
            if (first == null || day.isBefore(first)) first = day;
            if (last == null || day.isAfter(last)) last = day;
        }
        Set<String> known = new HashSet<>();
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(context, first, last, new HashSet<>())) {
            known.add(ev.title.trim() + "|" + (ev.allDay ? "d" + ev.startEpochDay : String.valueOf(ev.beginMillis)));
        }
        for (int i = 0; i < drafts.size(); i++) {
            EventWriter.Draft d = drafts.get(i);
            if (known.contains(d.title.trim() + "|" + (d.allDay ? "d" + d.start.toLocalDate().toEpochDay()
                    : String.valueOf(d.start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())))) out.add(i);
        }
        return out;
    }
}
