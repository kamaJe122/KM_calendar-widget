package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 側邊欄 → 排班·範本: pick a template, tap the days, save them all at once. */
final class ShiftPlannerDialog {

    private ShiftPlannerDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, LocalDate anchor,
                     CalendarDialogs.Callbacks callbacks) {
        final List<CalendarDialogs.TargetDestination> destinations = CalendarDialogs.loadCreateDestinations(activity);
        CalendarDialogs.removeUnlistedDestinations(activity, destinations, "");
        if (destinations.isEmpty()) {
            CalendarDialogs.showError(activity, "沒有可以寫入的日曆", "請先連結 Google 日曆，或到設定中心連結 Notion。");
            return;
        }
        final int[] dest = {Math.max(0, CalendarDialogs.indexOfDestination(
                destinations, AppPrefs.getDefaultCreateCalendar(activity)))};
        final YearMonth[] month = {YearMonth.from(anchor)};
        final int[] chosen = {0};
        final Map<LocalDate, List<EventTemplates.Template>> planned = new TreeMap<>();
        final boolean monday = AppPrefs.isStartWeekOnMonday(activity);

        int side = CalendarDialogs.dp(activity, 16);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 4), side, CalendarDialogs.dp(activity, 4));

        TextView where = CalendarDialogs.makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 13.5f);
        where.setPadding(CalendarDialogs.dp(activity, 12), 0, CalendarDialogs.dp(activity, 12), 0);
        where.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(where, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, CalendarDialogs.dp(activity, 40)));

        LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.VERTICAL);
        box.addView(chips, RepeatDialog.margins(activity, 10));
        TextView hint = RepeatDialog.text(activity, palette, 13f, false);
        box.addView(hint, RepeatDialog.margins(activity, 6));

        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView monthLabel = RepeatDialog.text(activity, palette, 18f, true);
        monthLabel.setGravity(Gravity.CENTER);
        TextView prev = CalendarDialogs.makeChipButton(activity, "‹", palette.textPrimary, 0, 24f);
        prev.setContentDescription("上個月");
        TextView nextBtn = CalendarDialogs.makeChipButton(activity, "›", palette.textPrimary, 0, 24f);
        nextBtn.setContentDescription("下個月");
        int arrow = CalendarDialogs.dp(activity, 48);
        head.addView(prev, new LinearLayout.LayoutParams(arrow, arrow));
        head.addView(monthLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(nextBtn, new LinearLayout.LayoutParams(arrow, arrow));
        box.addView(head);
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        box.addView(grid);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        final AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("排班")
                .setView(scroll)
                .setPositiveButton("儲存", null)
                .setNegativeButton("關閉", null)
                .create();

        final Runnable[] drawGrid = new Runnable[1];
        final Runnable[] drawChips = new Runnable[1];
        final Runnable showWhere = () -> where.setText("存到：" + AppTheme.plainLabel(destinations.get(dest[0]).collapsedLabel) + " ▾");
        final Runnable count = () -> {
            int n = 0;
            for (Map.Entry<LocalDate, List<EventTemplates.Template>> e : planned.entrySet()) {
                for (EventTemplates.Template t : e.getValue()) n += t.on(e.getKey()).size();
            }
            TextView save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (save != null) {
                save.setText(n == 0 ? "儲存" : "儲存 " + n + " 筆");
                save.setEnabled(n > 0);
            }
        };
        drawChips[0] = () -> {
            List<EventTemplates.Template> all = EventTemplates.load(activity);
            chosen[0] = Math.max(0, Math.min(chosen[0], all.size() - 1));
            List<String> names = new ArrayList<>();
            for (EventTemplates.Template t : all) names.add(t.name);
            names.add("＋ 新增");
            Runnable describe = () -> hint.setText(all.isEmpty() ? "先新增一個範本"
                    : "「" + all.get(chosen[0]).name + "」" + all.get(chosen[0]).times()
                    + "。點日期填入，再點一次取消；長按上面的按鈕可以修改。");
            FlowRow row = FlowRow.choices(activity, palette, names, i -> i == chosen[0] && i < all.size(), i -> {
                if (i == all.size()) {
                    TemplateEditor.show(activity, palette, -1, drawChips[0]);
                    return;
                }
                chosen[0] = i;
                describe.run();
            });
            for (int i = 0; i < all.size(); i++) {
                final int index = i;
                row.getChildAt(i).setOnLongClickListener(v -> {
                    TemplateEditor.show(activity, palette, index, drawChips[0]);
                    return true;
                });
            }
            chips.removeAllViews();
            chips.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            describe.run();
        };

        drawGrid[0] = () -> {
            grid.removeAllViews();
            monthLabel.setText(month[0].getYear() + " 年 " + month[0].getMonthValue() + " 月");
            LocalDate first = month[0].atDay(1).with(TemporalAdjusters.previousOrSame(
                    monday ? DayOfWeek.MONDAY : DayOfWeek.SUNDAY));
            Map<Long, List<CalendarEvent>> busy = CalendarDataRepository.groupEventsByEpochDay(
                    CalendarDataRepository.loadEventsInRange(activity, first, first.plusDays(41),
                            AppPrefs.getAppHiddenCalendars(activity)),
                    first.toEpochDay(), first.toEpochDay() + 41);
            LinearLayout names = new LinearLayout(activity);
            for (int d = 0; d < 7; d++) {
                TextView t = RepeatDialog.text(activity, palette, 12f, false);
                t.setText(Repeat.weekday(first.plusDays(d).getDayOfWeek().getValue()).substring(1));
                t.setGravity(Gravity.CENTER);
                names.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            grid.addView(names);
            for (int week = 0; week < 6; week++) {
                LocalDate monStart = first.plusWeeks(week);
                if (week > 3 && !YearMonth.from(monStart).equals(month[0])) break;
                LinearLayout row = new LinearLayout(activity);
                for (int d = 0; d < 7; d++) {
                    LocalDate day = monStart.plusDays(d);
                    row.addView(cell(activity, palette, day, YearMonth.from(day).equals(month[0]),
                            planned.getOrDefault(day, Collections.emptyList()),
                            busy.getOrDefault(day.toEpochDay(), Collections.emptyList()).size(), () -> {
                                List<EventTemplates.Template> all = EventTemplates.load(activity);
                                if (all.isEmpty()) return;
                                toggle(planned, day, all.get(chosen[0]));
                                drawGrid[0].run();
                            }), new LinearLayout.LayoutParams(0, CalendarDialogs.dp(activity, 58), 1f));
                }
                grid.addView(row);
            }
            count.run();
        };
        prev.setOnClickListener(v -> {
            month[0] = month[0].minusMonths(1);
            drawGrid[0].run();
        });
        nextBtn.setOnClickListener(v -> {
            month[0] = month[0].plusMonths(1);
            drawGrid[0].run();
        });
        where.setOnClickListener(v -> {
            String[] labels = new String[destinations.size()];
            for (int i = 0; i < labels.length; i++) {
                labels[i] = AppTheme.plainLabel(destinations.get(i).collapsedLabel).toString();
            }
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("存到哪個日曆")
                    .setSingleChoiceItems(labels, dest[0], (d, i) -> {
                        dest[0] = i;
                        showWhere.run();
                        d.dismiss();
                    })
                    .show();
        });

        showWhere.run();
        drawChips[0].run();
        dialog.show();
        drawGrid[0].run();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<EventWriter.Draft> drafts = new ArrayList<>();
            for (Map.Entry<LocalDate, List<EventTemplates.Template>> e : planned.entrySet()) {
                for (EventTemplates.Template t : e.getValue()) drafts.addAll(t.on(e.getKey()));
            }
            if (drafts.isEmpty()) return;
            if (!destinations.get(dest[0]).isNotion && !CalendarDataRepository.hasWritePermission(activity)) {
                callbacks.onRequestWritePermission();
                return;
            }
            List<Conflicts.Slot> slots = new ArrayList<>();
            for (EventWriter.Draft d : drafts) {
                if (!d.allDay) {
                    slots.add(new Conflicts.Slot(d.start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                            d.end.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()));
                }
            }
            Conflicts.askThen(activity, Conflicts.find(activity, slots, "", null), () -> {
                TextView save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                save.setEnabled(false);
                dialog.setCancelable(false);
                EventWriter.createAll(activity, destinations.get(dest[0]), drafts, null,
                        n -> save.setText(n + " / " + drafts.size()),
                        (created, error) -> {
                            Screens.close(activity, dialog);
                            callbacks.onEventsMutated();
                            if (error.isEmpty()) {
                                Toast.makeText(activity, "✅ 已新增 " + created + " 筆", Toast.LENGTH_SHORT).show();
                            } else {
                                CalendarDialogs.showError(activity, "只新增了 " + created + " 筆",
                                        "還有 " + (drafts.size() - created) + " 筆沒有新增。\n\n原因：" + error);
                            }
                        });
            });
        });
    }

    private static void toggle(Map<LocalDate, List<EventTemplates.Template>> planned, LocalDate day,
                               EventTemplates.Template t) {
        List<EventTemplates.Template> list = planned.computeIfAbsent(day, k -> new ArrayList<>());
        if (!list.removeIf(o -> o.name.equals(t.name) && o.times().equals(t.times()))) list.add(t);
        if (list.isEmpty()) planned.remove(day);
    }

    private static View cell(Activity activity, AppTheme.Palette palette, LocalDate day, boolean inMonth,
                             List<EventTemplates.Template> planned, int busy, Runnable onTap) {
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(CalendarDialogs.dp(activity, 1), CalendarDialogs.dp(activity, 4),
                CalendarDialogs.dp(activity, 1), 0);
        TextView number = RepeatDialog.text(activity, palette, 14f, inMonth);
        number.setText(day.getDayOfMonth() + (busy > 0 ? "·" + busy : ""));
        number.setAlpha(inMonth ? 1f : 0.55f);
        cell.addView(number);
        for (int i = 0; i < Math.min(2, planned.size()); i++) {
            EventTemplates.Template t = planned.get(i);
            int color = t.color == 0 ? palette.todayFill : AppTheme.displayEventColor(t.color, palette);
            TextView pill = new TextView(activity);
            pill.setText(planned.size() > 2 && i == 1 ? "+" + (planned.size() - 1) : t.name);
            pill.setTextSize(10.5f);
            pill.setSingleLine(true);
            pill.setGravity(Gravity.CENTER);
            pill.setTextColor(AppTheme.textColorOnPill(color));
            pill.setBackground(CalendarDialogs.roundedBg(color, CalendarDialogs.dp(activity, 4)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = CalendarDialogs.dp(activity, 1);
            cell.addView(pill, lp);
        }
        GradientDrawable bg = CalendarDialogs.roundedBg(planned.isEmpty() ? 0 : palette.chipBg,
                CalendarDialogs.dp(activity, 8));
        if (day.equals(LocalDate.now())) bg.setStroke(CalendarDialogs.dp(activity, 1), palette.todayFill);
        cell.setBackground(bg);
        cell.setContentDescription(day.getMonthValue() + "月" + day.getDayOfMonth() + "日，已有 " + busy + " 筆"
                + (planned.isEmpty() ? "" : "，要新增 " + planned.size() + " 個範本"));
        cell.setOnClickListener(v -> onTap.run());
        return cell;
    }
}
