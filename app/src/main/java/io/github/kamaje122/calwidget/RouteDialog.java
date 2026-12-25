package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 側邊欄 → 今日路線: every address of a day as one route. */
final class RouteDialog {

    private static final String[] WEEK = {"一", "二", "三", "四", "五", "六", "日"};

    private RouteDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, LocalDate day, CalendarDialogs.Callbacks callbacks) {
        final LocalDate[] shownDay = {day};
        final List<CalendarEvent> stops = new ArrayList<>();
        final Runnable[] draw = new Runnable[1];
        int side = CalendarDialogs.dp(activity, 18);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));

        LinearLayout dayRow = new LinearLayout(activity);
        dayRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = RepeatDialog.text(activity, palette, 17f, true);
        title.setGravity(Gravity.CENTER);
        TextView before = CalendarDialogs.makeChipButton(activity, "‹", palette.textPrimary, palette.chipBg, 20f);
        before.setContentDescription("前一天");
        TextView after = CalendarDialogs.makeChipButton(activity, "›", palette.textPrimary, palette.chipBg, 20f);
        after.setContentDescription("後一天");
        LinearLayout.LayoutParams arrow = new LinearLayout.LayoutParams(
                CalendarDialogs.dp(activity, 46), CalendarDialogs.dp(activity, 40));
        dayRow.addView(before, arrow);
        dayRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dayRow.addView(after, arrow);
        box.addView(dayRow);
        box.addView(FlowRow.choices(activity, palette, Arrays.asList(Routes.MODE_NAMES),
                i -> i == Routes.mode(activity), i -> Routes.setMode(activity, i)), RepeatDialog.margins(activity, 10));

        TextView next = CalendarDialogs.makeChipButton(activity, "", palette.todayText, palette.todayFill, 15.5f);
        next.setMinHeight(CalendarDialogs.dp(activity, 48));
        next.setPadding(CalendarDialogs.dp(activity, 14), CalendarDialogs.dp(activity, 6),
                CalendarDialogs.dp(activity, 14), CalendarDialogs.dp(activity, 6));
        box.addView(next, RepeatDialog.margins(activity, 12));
        FlowRow tools = new FlowRow(activity);
        TextView all = tool(activity, palette, "");
        TextView shorter = tool(activity, palette, "排成順路");
        TextView byTime = tool(activity, palette, "照時間排");
        tools.addView(all);
        tools.addView(shorter);
        tools.addView(byTime);
        box.addView(tools, RepeatDialog.margins(activity, 8));
        TextView hint = RepeatDialog.text(activity, palette, 12.5f, false);
        box.addView(hint, RepeatDialog.margins(activity, 6));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("今日路線")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .create();

        final Runnable load = () -> {
            stops.clear();
            stops.addAll(Routes.stops(activity, shownDay[0]));
            hint.setText("");
            draw[0].run();
        };
        draw[0] = () -> {
            LocalDate d = shownDay[0];
            title.setText((d.equals(LocalDate.now()) ? "今天 " : "") + d.getMonthValue() + "/" + d.getDayOfMonth()
                    + "（" + WEEK[d.getDayOfWeek().getValue() - 1] + "）");
            List<CalendarEvent> left = left(activity, stops);
            next.setVisibility(left.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            if (!left.isEmpty()) next.setText("導航到下一站：" + left.get(0).title);
            int once = Math.min(Routes.MAX_STOPS, left.size());
            all.setText(left.size() <= Routes.MAX_STOPS ? "整條路線（" + left.size() + " 站）" : "先開前 " + once + " 站");
            tools.setVisibility(left.size() > 1 ? android.view.View.VISIBLE : android.view.View.GONE);
            if (stops.isEmpty()) hint.setText("這天沒有寫地址的行程。");
            else if (left.isEmpty()) hint.setText("全部都到了 🎉");
            list.removeAllViews();
            for (int i = 0; i < stops.size(); i++) {
                list.addView(stopRow(activity, palette, stops, i, draw[0],
                        () -> Routes.saveOrder(activity, shownDay[0], stops)), RepeatDialog.margins(activity, 8));
            }
        };
        next.setOnClickListener(v -> {
            List<CalendarEvent> left = left(activity, stops);
            if (!left.isEmpty()) {
                Routes.open(activity, Arrays.asList(left.get(0).addressToOpen()), true);
            }
        });
        all.setOnClickListener(v -> {
            List<String> a = new ArrayList<>();
            int skipped = 0;
            for (CalendarEvent ev : left(activity, stops)) {
                if (Routes.query(ev.addressToOpen()).isEmpty()) skipped++;
                else a.add(ev.addressToOpen());
            }
            if (skipped > 0) hint.setText("有 " + skipped + " 站只有短網址，排不進整條路線，請按那一站的「導航」。");
            if (!a.isEmpty()) Routes.open(activity, a, false);
        });
        byTime.setOnClickListener(v -> {
            Routes.saveOrder(activity, shownDay[0], new ArrayList<>());
            load.run();
        });
        shorter.setOnClickListener(v -> {
            hint.setText("正在查每個地址的位置…");
            final List<CalendarEvent> left = left(activity, stops);
            new Thread(() -> {
                List<CalendarEvent> known = new ArrayList<>();
                List<CalendarEvent> unknown = new ArrayList<>();
                List<double[]> points = new ArrayList<>();
                for (CalendarEvent ev : left) {
                    double[] p = Routes.locate(activity, ev.addressToOpen());
                    if (p == null) {
                        unknown.add(ev);
                    } else {
                        known.add(ev);
                        points.add(p);
                    }
                }
                double[][] p = points.toArray(new double[0][]);
                int[] same = new int[p.length];
                for (int i = 0; i < same.length; i++) same[i] = i;
                int[] order = p.length < 2 ? same : Routes.shortOrder(p);
                double was = Routes.length(p, same);
                double now = Routes.length(p, order);
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    if (p.length < 2) {
                        hint.setText("查不到地址的位置，順序沒有改。請確認有網路，或把地址寫完整一點。");
                        return;
                    }
                    List<CalendarEvent> done = new ArrayList<>(stops);
                    done.removeAll(left);
                    stops.clear();
                    stops.addAll(done);
                    for (int i : order) stops.add(known.get(i));
                    stops.addAll(unknown);
                    Routes.saveOrder(activity, shownDay[0], stops);
                    draw[0].run();
                    hint.setText(String.format(Locale.US, "從第一站開始排，直線距離 %.1f → %.1f 公里。"
                            + "只改這裡的順序，行程時間沒有動。", was, now)
                            + (unknown.isEmpty() ? "" : "\n" + unknown.size() + " 站查不到位置，放在最後。"));
                });
            }, "km-route").start();
        });
        before.setOnClickListener(v -> {
            shownDay[0] = shownDay[0].minusDays(1);
            load.run();
        });
        after.setOnClickListener(v -> {
            shownDay[0] = shownDay[0].plusDays(1);
            load.run();
        });
        load.run();
        dialog.show();
    }

    private static List<CalendarEvent> left(Activity activity, List<CalendarEvent> stops) {
        List<CalendarEvent> out = new ArrayList<>(stops);
        out.removeIf(ev -> Routes.isDone(activity, ev));
        return out;
    }

    private static LinearLayout stopRow(Activity activity, AppTheme.Palette palette, List<CalendarEvent> stops,
                                        int i, Runnable draw, Runnable saveOrder) {
        CalendarEvent ev = stops.get(i);
        boolean done = Routes.isDone(activity, ev);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        int pad = CalendarDialogs.dp(activity, 10);
        row.setPadding(pad, pad, pad, pad);
        row.setBackground(CalendarDialogs.roundedBg(palette.chipBg, CalendarDialogs.dp(activity, 12)));
        row.setAlpha(done ? 0.55f : 1f);
        TextView name = RepeatDialog.text(activity, palette, 15.5f, true);
        name.setText((i + 1) + ". " + (ev.allDay ? "" : CalendarEvent.formatHm(ev.beginMillis, ZoneId.systemDefault()) + "　")
                + ev.title);
        row.addView(name);
        TextView place = RepeatDialog.text(activity, palette, 13f, false);
        place.setText(ev.location);
        place.setMaxLines(2);
        place.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(place);
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        CheckBox reached = new CheckBox(activity);
        reached.setText("到了");
        reached.setTextSize(14f);
        reached.setTextColor(palette.textPrimary);
        reached.setChecked(done);
        reached.setOnCheckedChangeListener((b, on) -> {
            Routes.setDone(activity, ev, on);
            draw.run();
        });
        actions.addView(reached, new LinearLayout.LayoutParams(0, CalendarDialogs.dp(activity, 42), 1f));
        String[] labels = {"↑", "↓", "導航"};
        for (int k = 0; k < 3; k++) {
            final int which = k;
            TextView b = CalendarDialogs.makeChipButton(activity, labels[k], palette.textPrimary, palette.bgCell, 14.5f);
            b.setContentDescription(k == 0 ? "往前一站" : k == 1 ? "往後一站" : "導航到「" + ev.title + "」");
            b.setOnClickListener(v -> {
                if (which == 2) {
                    Routes.open(activity, Arrays.asList(ev.addressToOpen()), true);
                    return;
                }
                int to = i + (which == 0 ? -1 : 1);
                if (to < 0 || to >= stops.size()) return;
                java.util.Collections.swap(stops, i, to);
                saveOrder.run();
                draw.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    CalendarDialogs.dp(activity, k == 2 ? 66 : 44), CalendarDialogs.dp(activity, 40));
            lp.setMarginStart(CalendarDialogs.dp(activity, 6));
            actions.addView(b, lp);
        }
        row.addView(actions, RepeatDialog.margins(activity, 4));
        return row;
    }

    private static TextView tool(Activity activity, AppTheme.Palette palette, String text) {
        TextView b = CalendarDialogs.makeChipButton(activity, text, palette.textPrimary, palette.chipBg, 14f);
        b.setPadding(CalendarDialogs.dp(activity, 13), 0, CalendarDialogs.dp(activity, 13), 0);
        b.setMinHeight(CalendarDialogs.dp(activity, 42));
        return b;
    }
}
