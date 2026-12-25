package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** Picks how a new event repeats, and shows the result in plain words with the first dates. */
final class RepeatDialog {

    private static final String[] UNITS = {"", "天", "週", "個月", "年"};

    private RepeatDialog() {
    }

    /** @param copiesOnly the destination has no repeating events (Notion): every date becomes its own page */
    static void show(Activity activity, AppTheme.Palette palette, Repeat current, LocalDate start,
                     boolean allDay, boolean copiesOnly, Consumer<Repeat> onPicked) {
        final Repeat r = current.copy();
        final ZoneId zone = ZoneId.systemDefault();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int side = CalendarDialogs.dp(activity, 22);
        box.setPadding(side, CalendarDialogs.dp(activity, 8), side, CalendarDialogs.dp(activity, 8));

        final LinearLayout options = new LinearLayout(activity);
        options.setOrientation(LinearLayout.VERTICAL);
        final TextView summary = text(activity, palette, 16f, true);
        final TextView next = text(activity, palette, 13.5f, false);
        final Runnable[] draw = new Runnable[1];
        final Runnable sum = () -> {
            summary.setText(r.describe(start, allDay, zone));
            if (r.freq == Repeat.NONE) {
                next.setText("");
                return;
            }
            boolean copies = copiesOnly || r.skipDaysOff;
            if (copies && !r.hasEnd()) {
                next.setText(copiesOnly ? "Notion 沒有重複活動，每一次都是一個獨立頁面，所以要選一個結束。"
                        : "順延假日時，每一次都是獨立的行程，所以要選一個結束。");
                return;
            }
            List<LocalDate> dates = copies ? r.copyDates(start) : r.dates(start, 4);
            StringBuilder sb = new StringBuilder(copies ? "會建立 " + dates.size() + " 筆"
                    + (copiesOnly ? "獨立頁面" : "獨立行程") + "：" : "接下來：");
            for (int i = 0; i < Math.min(4, dates.size()); i++) {
                LocalDate d = dates.get(i);
                sb.append(i == 0 ? "" : "、").append(d.getYear() == start.getYear() ? "" : d.getYear() + "/")
                        .append(d.getMonthValue()).append("/").append(d.getDayOfMonth())
                        .append("（").append(Repeat.weekday(d.getDayOfWeek().getValue()).substring(1)).append("）");
            }
            if (dates.size() > 4 || !copies && dates.size() == 4) sb.append("…");
            if (copies && dates.size() >= Repeat.MAX_COPIES) {
                sb.append("\n一次最多建立 ").append(Repeat.MAX_COPIES).append(" 筆。");
            }
            if (r.skipDaysOff && dates.get(dates.size() - 1).getYear() > Workdays.LAST_KNOWN_YEAR) {
                sb.append("\n").append(Workdays.LAST_KNOWN_YEAR + 1)
                        .append(" 年起的國定假日還沒公布，那幾年只避開週六、週日。");
            }
            next.setText(sb);
        };

        draw[0] = () -> {
            options.removeAllViews();
            if (r.freq != Repeat.NONE) {
                LinearLayout every = new LinearLayout(activity);
                every.setGravity(Gravity.CENTER_VERTICAL);
                TextView label = text(activity, palette, 15f, false);
                Runnable show = () -> label.setText("每 " + r.interval + " " + UNITS[r.freq]);
                show.run();
                every.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                addStepper(every, palette, () -> {
                    r.interval = Math.max(1, r.interval - 1);
                    show.run();
                    sum.run();
                }, () -> {
                    r.interval = Math.min(99, r.interval + 1);
                    show.run();
                    sum.run();
                }, "間隔");
                options.addView(every, margins(activity, 10));
            }
            if (r.freq == Repeat.WEEKLY) {
                if (r.weekdays.isEmpty()) r.weekdays.add(start.getDayOfWeek().getValue());
                options.addView(FlowRow.choices(activity, palette, Arrays.asList("一", "二", "三", "四", "五", "六", "日"),
                        i -> r.weekdays.contains(i + 1), i -> {
                            if (!r.weekdays.remove(i + 1)) r.weekdays.add(i + 1);
                            if (r.weekdays.isEmpty()) r.weekdays.add(i + 1);
                            sum.run();
                        }), margins(activity, 6));
            } else if (r.freq == Repeat.MONTHLY) {
                int nth = Repeat.nthOf(start);
                options.addView(FlowRow.choices(activity, palette, Arrays.asList(
                        "每月 " + start.getDayOfMonth() + " 日",
                        (nth < 0 ? "最後一個" : "第 " + nth + " 個") + Repeat.weekday(start.getDayOfWeek().getValue())),
                        i -> r.monthlyByWeekday == (i == 1), i -> {
                            r.monthlyByWeekday = i == 1;
                            sum.run();
                        }), margins(activity, 6));
            }
            if (r.freq != Repeat.NONE) {
                TextView endLabel = text(activity, palette, 13f, false);
                endLabel.setText("什麼時候結束");
                options.addView(endLabel, margins(activity, 14));
                List<String> ends = new ArrayList<>();
                ends.add("不結束");
                ends.add(r.until == null ? "到某一天…" : "到 " + r.until.getYear() + "/"
                        + r.until.getMonthValue() + "/" + r.until.getDayOfMonth());
                ends.add(r.count > 0 ? "共 " + r.count + " 次" : "次數");
                options.addView(FlowRow.choices(activity, palette, ends,
                        i -> i == 0 ? !r.hasEnd() : i == 1 ? r.until != null : r.count > 0, i -> {
                            if (i == 0) {
                                r.until = null;
                                r.count = 0;
                                draw[0].run();
                            } else if (i == 1) {
                                LocalDate d = r.until != null ? r.until : start.plusMonths(r.freq >= Repeat.MONTHLY ? 12 : 4);
                                new DatePickerDialog(activity, AppTheme.dialogTheme(activity), (v, y, m, day) -> {
                                    LocalDate picked = LocalDate.of(y, m + 1, day);
                                    r.until = picked.isBefore(start) ? start : picked;
                                    r.count = 0;
                                    draw[0].run();
                                }, d.getYear(), d.getMonthValue() - 1, d.getDayOfMonth()).show();
                            } else {
                                r.until = null;
                                if (r.count == 0) r.count = 10;
                                draw[0].run();
                            }
                        }), margins(activity, 6));
                if (r.count > 0) {
                    LinearLayout times = new LinearLayout(activity);
                    times.setGravity(Gravity.CENTER_VERTICAL);
                    TextView label = text(activity, palette, 15f, false);
                    label.setText("共 " + r.count + " 次");
                    times.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    addStepper(times, palette, () -> {
                        r.count = Math.max(1, r.count - 1);
                        draw[0].run();
                    }, () -> {
                        r.count = Math.min(copiesOnly || r.skipDaysOff ? Repeat.MAX_COPIES : 999, r.count + 1);
                        draw[0].run();
                    }, "次數");
                    options.addView(times, margins(activity, 8));
                }
                Switch roll = new Switch(activity);
                roll.setText("遇到假日，順延到下一個上班日");
                roll.setTextSize(15f);
                roll.setTextColor(palette.textPrimary);
                roll.setChecked(r.skipDaysOff);
                roll.setMinHeight(CalendarDialogs.dp(activity, 48));
                roll.setOnCheckedChangeListener((b, on) -> {
                    r.skipDaysOff = on;
                    sum.run();
                });
                options.addView(roll, margins(activity, 10));
            }
            sum.run();
        };

        box.addView(FlowRow.choices(activity, palette, Arrays.asList("不重複", "每天", "每週", "每月", "每年"),
                i -> r.freq == i, i -> {
                    r.freq = i;
                    draw[0].run();
                }));
        box.addView(options);
        box.addView(summary, margins(activity, 14));
        box.addView(next, margins(activity, 4));
        draw[0].run();

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("重複")
                .setView(scroll)
                .setPositiveButton("好", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (r.freq != Repeat.NONE && (copiesOnly || r.skipDaysOff) && !r.hasEnd()) {
                CalendarDialogs.showError(activity, "請選擇什麼時候結束",
                        "選「到某一天」或「次數」，才知道要建立幾筆。");
                return;
            }
            dialog.dismiss();
            onPicked.accept(r);
        });
    }

    static void addStepper(LinearLayout row, AppTheme.Palette palette, Runnable less, Runnable more, String what) {
        for (int i = 0; i < 2; i++) {
            final Runnable action = i == 0 ? less : more;
            TextView b = CalendarDialogs.makeChipButton(row.getContext(), i == 0 ? "－" : "＋",
                    palette.textPrimary, palette.chipBg, 17f);
            b.setContentDescription((i == 0 ? "減少" : "增加") + what);
            b.setOnClickListener(v -> action.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    CalendarDialogs.dp(row.getContext(), 46), CalendarDialogs.dp(row.getContext(), 40));
            lp.setMarginStart(CalendarDialogs.dp(row.getContext(), 8));
            row.addView(b, lp);
        }
    }

    static TextView text(Activity activity, AppTheme.Palette palette, float size, boolean strong) {
        TextView t = new TextView(activity);
        t.setTextSize(size);
        t.setTextColor(strong ? palette.textPrimary : palette.textSecondary);
        if (strong) t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        return t;
    }

    static LinearLayout.LayoutParams margins(Activity activity, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = CalendarDialogs.dp(activity, topDp);
        return lp;
    }
}
