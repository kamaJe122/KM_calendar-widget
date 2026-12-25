package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** 側邊欄 → 找空檔: free times to send to somebody, or to compare with theirs. */
final class FreeTimeDialog {

    private static final int[] DAYS = {1, 3, 7, 14, 30};
    private static final int[] LENGTHS = {30, 45, 60, 90, 120, 180, 240};
    private static final int[] GAPS = {0, 10, 15, 30, 60};

    private FreeTimeDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, CalendarDialogs.Callbacks callbacks) {
        final ZoneId zone = ZoneId.systemDefault();
        final FreeTime.Wish wish = FreeTime.wish(activity);
        final List<FreeTime.Span> theirs = new ArrayList<>();
        final List<FreeTime.Span> shown = new ArrayList<>();
        final int[] turn = {0};
        final Runnable[] load = new Runnable[1];

        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));

        List<String> days = new ArrayList<>();
        for (int d : DAYS) days.add(d == 1 ? "今天" : d + " 天內");
        box.addView(FlowRow.choices(activity, palette, days, i -> DAYS[i] == wish.days, i -> {
            wish.days = DAYS[i];
            load[0].run();
        }));

        TemplateEditor.label(box, activity, palette, "每天的這段時間");
        FlowRow hours = new FlowRow(activity);
        TextView from = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        TextView to = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        final Runnable times = () -> {
            from.setText("從 " + EventTemplates.hm(wish.from));
            to.setText("到 " + (wish.to % 1440 == 0 ? "24:00" : EventTemplates.hm(wish.to)));
        };
        from.setOnClickListener(v -> new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (p, h, m) -> {
            wish.from = h * 60 + m;
            times.run();
            load[0].run();
        }, wish.from / 60 % 24, wish.from % 60, true).show());
        to.setOnClickListener(v -> new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (p, h, m) -> {
            wish.to = h * 60 + m;
            times.run();
            load[0].run();
        }, wish.to / 60 % 24, wish.to % 60, true).show());
        times.run();
        hours.addView(from);
        hours.addView(to);
        hours.addView(toggle(activity, palette, "週末也算", wish.weekends, on -> {
            wish.weekends = on;
            load[0].run();
        }));
        box.addView(hours, RepeatDialog.margins(activity, 6));

        TemplateEditor.label(box, activity, palette, "至少要多長");
        List<String> lengths = new ArrayList<>();
        for (int l : LENGTHS) lengths.add(TravelTime.minutes(l));
        box.addView(FlowRow.choices(activity, palette, lengths, i -> LENGTHS[i] == wish.length, i -> {
            wish.length = LENGTHS[i];
            load[0].run();
        }), RepeatDialog.margins(activity, 6));

        TemplateEditor.label(box, activity, palette, "和前後行程之間留");
        List<String> gaps = new ArrayList<>();
        for (int g : GAPS) gaps.add(g == 0 ? "不用留" : TravelTime.minutes(g));
        box.addView(FlowRow.choices(activity, palette, gaps, i -> GAPS[i] == wish.gap, i -> {
            wish.gap = GAPS[i];
            load[0].run();
        }), RepeatDialog.margins(activity, 6));

        FlowRow more = new FlowRow(activity);
        more.addView(toggle(activity, palette, "全天行程當成沒空", wish.allDayBusy, on -> {
            wish.allDayBusy = on;
            load[0].run();
        }));
        TextView which = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        final List<ReorderableCalendarList.CalendarRow> rows = ReorderableCalendarList.loadListedCalendars(activity);
        final Runnable count = () -> {
            int on = 0;
            for (ReorderableCalendarList.CalendarRow r : rows) if (!wish.ignored.contains(r.key)) on++;
            which.setText("看 " + on + " 個日曆 ▾");
        };
        count.run();
        which.setOnClickListener(v -> pickCalendars(activity, rows, wish, () -> {
            count.run();
            load[0].run();
        }));
        more.addView(which);
        TextView paste = TitleRulesDialog.button(activity, palette, "", false, () -> {
        });
        final Runnable pasteLabel = () -> paste.setText(theirs.isEmpty() ? "貼上對方的空檔" : "只留兩邊都有空 ✕");
        pasteLabel.run();
        paste.setOnClickListener(v -> {
            if (!theirs.isEmpty()) {
                theirs.clear();
                pasteLabel.run();
                load[0].run();
                return;
            }
            askTheirs(activity, palette, spans -> {
                theirs.addAll(spans);
                pasteLabel.run();
                load[0].run();
            });
        });
        more.addView(paste);
        box.addView(more, RepeatDialog.margins(activity, 14));

        TextView head = RepeatDialog.text(activity, palette, 14f, true);
        box.addView(head, RepeatDialog.margins(activity, 16));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);

        FlowRow send = new FlowRow(activity);
        send.addView(TitleRulesDialog.button(activity, palette, "用 LINE 或其他 App 傳", true, () -> Phones.start(activity,
                Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, message(shown, zone)), "傳出空檔"), "找不到可以傳的 App")));
        send.addView(TitleRulesDialog.button(activity, palette, "複製", true, () -> {
            activity.getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("空檔", message(shown, zone)));
            Toast.makeText(activity, "已複製", Toast.LENGTH_SHORT).show();
        }));
        box.addView(send, RepeatDialog.margins(activity, 14));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("找空檔")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .create();

        final Context app = activity.getApplicationContext();
        load[0] = () -> {
            FreeTime.save(app, wish);
            final int mine = ++turn[0];
            head.setText("正在找…");
            new Thread(() -> {
                List<FreeTime.Span> found = FreeTime.find(app, wish, LocalDate.now());
                activity.runOnUiThread(() -> {
                    if (mine != turn[0]) return;
                    shown.clear();
                    shown.addAll(theirs.isEmpty() ? found : FreeTime.common(found, theirs, wish.length));
                    head.setText(shown.isEmpty()
                            ? (theirs.isEmpty() ? "這段時間沒有夠長的空檔" : "兩邊沒有同時有空的時間")
                            : "找到 " + shown.size() + " 段，點一段就新增行程");
                    send.setVisibility(shown.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
                    fill(activity, palette, list, shown, zone, wish.length, (day, start) -> {
                        dialog.dismiss();
                        CalendarDialogs.showCreateAt(activity, day, start, wish.length, palette, callbacks);
                    });
                });
            }, "km-free-time").start();
        };
        dialog.show();
        load[0].run();
    }

    static String message(List<FreeTime.Span> spans, ZoneId zone) {
        return "這幾天可以約的時間：\n" + FreeTime.text(spans, zone);
    }

    private interface OnStart {
        void pick(LocalDate day, LocalTime start);
    }

    private static void fill(Activity activity, AppTheme.Palette palette, LinearLayout list,
                             List<FreeTime.Span> spans, ZoneId zone, int length, OnStart onStart) {
        list.removeAllViews();
        LocalDate last = null;
        FlowRow row = null;
        for (FreeTime.Span s : spans) {
            LocalDate day = FreeTime.day(s, zone);
            if (!day.equals(last)) {
                TextView label = RepeatDialog.text(activity, palette, 13f, false);
                label.setText(FreeTime.dayLabel(day));
                list.addView(label, RepeatDialog.margins(activity, 10));
                row = new FlowRow(activity);
                list.addView(row, RepeatDialog.margins(activity, 4));
                last = day;
            }
            row.addView(TitleRulesDialog.button(activity, palette, FreeTime.times(s, zone), false, () -> {
                List<LocalTime> starts = FreeTime.starts(s, length, zone);
                if (starts.size() <= 1) {
                    onStart.pick(day, starts.isEmpty() ? LocalTime.of(9, 0) : starts.get(0));
                    return;
                }
                String[] names = new String[starts.size()];
                for (int i = 0; i < names.length; i++) {
                    names[i] = starts.get(i) + "–" + starts.get(i).plusMinutes(length);
                }
                new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                        .setTitle(FreeTime.dayLabel(day) + " 幾點開始")
                        .setItems(names, (d, w) -> onStart.pick(day, starts.get(w)))
                        .setNegativeButton("取消", null)
                        .show();
            }));
        }
    }

    private static TextView toggle(Activity activity, AppTheme.Palette palette, String label, boolean on,
                                   java.util.function.Consumer<Boolean> onChange) {
        final boolean[] state = {on};
        TextView b = TitleRulesDialog.button(activity, palette, label, false, () -> {
        });
        final Runnable paint = () -> {
            b.setText((state[0] ? "✓ " : "") + label);
            b.setTextColor(state[0] ? palette.todayText : palette.textPrimary);
            b.setBackground(CalendarDialogs.roundedBg(state[0] ? palette.todayFill : palette.chipBg,
                    CalendarDialogs.dp(activity, 10)));
            b.setSelected(state[0]);
        };
        paint.run();
        b.setOnClickListener(v -> {
            state[0] = !state[0];
            paint.run();
            onChange.accept(state[0]);
        });
        return b;
    }

    private static void pickCalendars(Activity activity, List<ReorderableCalendarList.CalendarRow> rows,
                                      FreeTime.Wish wish, Runnable done) {
        String[] names = new String[rows.size()];
        boolean[] on = new boolean[rows.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = rows.get(i).title;
            on[i] = !wish.ignored.contains(rows.get(i).key);
        }
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("哪些日曆的行程算沒空")
                .setMultiChoiceItems(names, on, (d, w, checked) -> on[w] = checked)
                .setNegativeButton("取消", null)
                .setPositiveButton("好", (d, w) -> {
                    for (int i = 0; i < on.length; i++) {
                        if (on[i]) wish.ignored.remove(rows.get(i).key);
                        else wish.ignored.add(rows.get(i).key);
                    }
                    done.run();
                })
                .show();
    }

    private static void askTheirs(Activity activity, AppTheme.Palette palette,
                                  java.util.function.Consumer<List<FreeTime.Span>> onRead) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, 0);
        TextView hint = RepeatDialog.text(activity, palette, 13f, false);
        hint.setText("把對方傳來的空檔貼在這裡，每行一天，例如：\n12/28（一）10:00–12:00、14:00–18:00");
        box.addView(hint);
        EditText text = new EditText(activity);
        text.setMinLines(4);
        text.setTextColor(palette.textPrimary);
        box.addView(text);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("對方的空檔")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("比對", null)
                .create();
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<FreeTime.Span> spans = FreeTime.parse(
                    text.getText().toString(), LocalDate.now(), ZoneId.systemDefault());
            if (spans.isEmpty()) {
                text.setError("沒有看到日期和時間");
                return;
            }
            dialog.dismiss();
            onRead.accept(spans);
        });
    }
}
