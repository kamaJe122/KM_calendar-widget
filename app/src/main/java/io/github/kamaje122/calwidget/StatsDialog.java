package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 側邊欄 → 統計: hours, numbers and money by title, person, calendar, place or linked Notion page. */
final class StatsDialog {

    private static final int SHOWN = 12;

    /** What is on screen now. The choices are kept for the next time. */
    private static final class State {
        int period;
        String by;
        String filter;
        LocalDate at = LocalDate.now();
        boolean all;
        List<CalendarEvent> events = new ArrayList<>();
        List<Stats.Group> groups = new ArrayList<>();
        int turn;
    }

    private StatsDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, CalendarDialogs.Callbacks callbacks) {
        final Context app = activity.getApplicationContext();
        final SharedPreferences sp = Stats.sp(app);
        final boolean monday = AppPrefs.isStartWeekOnMonday(activity);
        final State s = new State();
        s.period = sp.getInt("period", Stats.MONTH);
        s.by = sp.getString("by", Stats.BY_TITLE);
        s.filter = sp.getString("filter", "");

        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        final Runnable[] load = new Runnable[1];
        final Runnable[] draw = new Runnable[1];

        box.addView(FlowRow.choices(activity, palette, Arrays.asList("日", "週", "月", "年"),
                i -> i == s.period, i -> {
                    s.period = i;
                    s.at = LocalDate.now();
                    load[0].run();
                }));
        LinearLayout when = new LinearLayout(activity);
        when.setGravity(Gravity.CENTER_VERTICAL);
        TextView before = TitleRulesDialog.button(activity, palette, "‹", false, () -> {
            s.at = Stats.move(s.period, s.at, -1);
            load[0].run();
        });
        before.setContentDescription("往前");
        TextView after = TitleRulesDialog.button(activity, palette, "›", false, () -> {
            s.at = Stats.move(s.period, s.at, 1);
            load[0].run();
        });
        after.setContentDescription("往後");
        TextView label = RepeatDialog.text(activity, palette, 17f, true);
        label.setGravity(Gravity.CENTER);
        when.addView(before);
        when.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        when.addView(after);
        box.addView(when, RepeatDialog.margins(activity, 10));

        EditText filter = TemplateEditor.field(activity, palette, "只算有這個字的行程，例如：進貨、夜哨", s.filter);
        filter.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        filter.setTextSize(15f);
        filter.addTextChangedListener(new CalendarDialogs.SimpleWatcher(() -> {
            String now = filter.getText().toString().trim();
            if (now.equals(s.filter)) return;
            s.filter = now;
            load[0].run();
        }));
        box.addView(filter, RepeatDialog.margins(activity, 8));

        LinearLayout tiles = new LinearLayout(activity);
        tiles.setOrientation(LinearLayout.VERTICAL);
        box.addView(tiles, RepeatDialog.margins(activity, 12));
        LinearLayout chart = new LinearLayout(activity);
        chart.setOrientation(LinearLayout.VERTICAL);
        box.addView(chart, RepeatDialog.margins(activity, 14));
        LinearLayout ways = new LinearLayout(activity);
        box.addView(ways, RepeatDialog.margins(activity, 14));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);
        FlowRow out = new FlowRow(activity);
        out.addView(TitleRulesDialog.button(activity, palette, "匯出試算表", true, () ->
                FilesActivity.export(activity, "KM_stats", FilesActivity.CSV, s.events, true)));
        out.addView(TitleRulesDialog.button(activity, palette, "複製文字", false, () -> {
            activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("統計",
                    text(app, s.groups, s.by, Stats.label(s.period, s.at, monday), s.events)));
            Toast.makeText(activity, "已複製", Toast.LENGTH_SHORT).show();
        }));
        box.addView(out, RepeatDialog.margins(activity, 14));

        draw[0] = () -> {
            Stats.Group total = Stats.total(s.events);
            label.setText(Stats.label(s.period, s.at, monday));
            tiles.removeAllViews();
            tiles.addView(tiles(activity, palette, total, Stats.pay(app, s.by, s.groups), stopsDone(app, s.events)));
            chart.removeAllViews();
            if (s.period != Stats.DAY && total.count > 0) {
                chart(activity, palette, chart, s.events, s.period, Stats.range(s.period, s.at, monday));
            }
            ways.removeAllViews();
            ways.addView(ways(activity, palette, s, () -> {
                sp.edit().putString("by", s.by).apply();
                s.all = false;
                load[0].run();
            }));
            list.removeAllViews();
            bars(activity, palette, list, s, () -> draw[0].run(), callbacks, load[0]);
            out.setVisibility(s.events.isEmpty() ? View.GONE : View.VISIBLE);
        };
        load[0] = () -> {
            sp.edit().putInt("period", s.period).putString("filter", s.filter).apply();
            final int mine = ++s.turn;
            final LocalDate[] range = Stats.range(s.period, s.at, monday);
            final String q = s.filter;
            new Thread(() -> {
                List<CalendarEvent> events = Stats.events(app, range[0], range[1], q);
                activity.runOnUiThread(() -> {
                    if (mine != s.turn) return;
                    s.events = events;
                    if (s.by.startsWith(Stats.BY_LINK)
                            && !Stats.linkProps(events).contains(s.by.substring(Stats.BY_LINK.length()))) {
                        s.by = Stats.BY_TITLE;
                    }
                    s.groups = Stats.group(app, events, s.by);
                    draw[0].run();
                    names(app, s, () -> activity.runOnUiThread(() -> {
                        if (mine != s.turn) return;
                        s.groups = Stats.group(app, s.events, s.by);
                        draw[0].run();
                    }));
                });
            }, "km-stats").start();
        };

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("統計")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .create();
        dialog.show();
        if (dialog.getWindow() != null) {
            // The text field must be able to open the keyboard, but only when it is tapped.
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        load[0].run();
    }

    /** Reads the names of linked Notion pages the phone does not know yet. */
    private static void names(Context app, State s, Runnable done) {
        if (!s.by.startsWith(Stats.BY_LINK)) return;
        List<String> missing = new ArrayList<>();
        for (Stats.Group g : s.groups) {
            if (NotionLinks.remembered(app, g.key).title.isEmpty()) missing.add(g.key);
        }
        if (!missing.isEmpty()) NotionLinks.readNames(app, missing, done);
    }

    private static int stopsDone(Context app, List<CalendarEvent> events) {
        int n = 0;
        for (CalendarEvent ev : events) if (Routes.isDone(app, ev)) n++;
        return n;
    }

    // ===================== Parts =====================

    private static View tiles(Activity activity, AppTheme.Palette palette, Stats.Group total, double pay, int stops) {
        FlowRow row = new FlowRow(activity);
        row.addView(tile(activity, palette, "時數", Stats.hours(total.minutes)));
        row.addView(tile(activity, palette, "次數", total.count + " 次"));
        row.addView(tile(activity, palette, "天數", total.days.size() + " 天"));
        if (pay > 0) row.addView(tile(activity, palette, "薪水、鐘點費", Stats.dollars(pay)));
        if (total.money != 0) row.addView(tile(activity, palette, "行程裡的金額", Stats.dollars(total.money)));
        if (stops > 0) row.addView(tile(activity, palette, "到了", stops + " 站"));
        return row;
    }

    private static View tile(Activity activity, AppTheme.Palette palette, String label, String value) {
        LinearLayout t = new LinearLayout(activity);
        t.setOrientation(LinearLayout.VERTICAL);
        int pad = CalendarDialogs.dp(activity, 12);
        t.setPadding(pad, CalendarDialogs.dp(activity, 8), pad, CalendarDialogs.dp(activity, 8));
        t.setMinimumWidth(CalendarDialogs.dp(activity, 84));
        t.setBackground(CalendarDialogs.roundedBg(palette.chipBg, CalendarDialogs.dp(activity, 12)));
        TextView small = RepeatDialog.text(activity, palette, 12f, false);
        small.setText(label);
        TextView big = RepeatDialog.text(activity, palette, 19f, true);
        big.setText(value);
        t.addView(small);
        t.addView(big);
        return t;
    }

    private static void chart(Activity activity, AppTheme.Palette palette, LinearLayout box,
                              List<CalendarEvent> events, int period, LocalDate[] range) {
        TreeMap<LocalDate, Stats.Group> map = Stats.overTime(events, period, range);
        List<Map.Entry<LocalDate, Stats.Group>> cols = new ArrayList<>(map.entrySet());
        boolean hours = false;
        for (Map.Entry<LocalDate, Stats.Group> e : cols) hours |= e.getValue().minutes > 0;
        float[] values = new float[cols.size()];
        List<String> labels = new ArrayList<>();
        float max = 0;
        for (int i = 0; i < values.length; i++) {
            Stats.Group g = cols.get(i).getValue();
            LocalDate d = cols.get(i).getKey();
            values[i] = hours ? g.minutes : g.count;
            max = Math.max(max, values[i]);
            boolean named = period != Stats.MONTH || i == 0 || (i + 1) % 5 == 0 && i + 1 < 30 || i + 1 == values.length;
            labels.add(!named ? "" : period == Stats.YEAR ? d.getMonthValue() + "月"
                    : period == Stats.WEEK ? FreeTime.dayLabel(d).replaceAll(".*（(.)）", "$1")
                    : String.valueOf(d.getDayOfMonth()));
        }
        TextView title = RepeatDialog.text(activity, palette, 13f, false);
        String heading = (period == Stats.YEAR ? "每月" : "每天") + (hours ? "時數" : "次數");
        title.setText(heading + "，點一條看數字");
        box.addView(title);
        ColumnsView view = new ColumnsView(activity, palette, values, labels,
                hours ? Stats.hours((long) max) : (int) max + " 次", i -> {
                    LocalDate d = cols.get(i).getKey();
                    Stats.Group g = cols.get(i).getValue();
                    int stops = stopsDone(activity, g.events);
                    title.setText((period == Stats.YEAR ? d.getMonthValue() + " 月" : FreeTime.dayLabel(d)) + "　"
                            + Stats.hours(g.minutes) + " · " + g.count + " 次"
                            + (g.money != 0 ? " · " + Stats.dollars(g.money) : "")
                            + (stops > 0 ? " · 到了 " + stops + " 站" : ""));
                });
        view.setContentDescription(heading + "長條圖");
        box.addView(view, RepeatDialog.margins(activity, 4));
    }

    private static View ways(Activity activity, AppTheme.Palette palette, State s, Runnable onChange) {
        final List<String> keys = new ArrayList<>(Arrays.asList(
                Stats.BY_TITLE, Stats.BY_WORD, Stats.BY_CALENDAR, Stats.BY_PLACE));
        List<String> names = new ArrayList<>(Arrays.asList("依標題", "依標題裡的字", "依日曆", "依地點"));
        for (String prop : Stats.linkProps(s.events)) {
            keys.add(Stats.BY_LINK + prop);
            names.add("依「" + prop + "」");
        }
        return FlowRow.choices(activity, palette, names, i -> keys.get(i).equals(s.by), i -> {
            s.by = keys.get(i);
            onChange.run();
        });
    }

    private static void bars(Activity activity, AppTheme.Palette palette, LinearLayout list, State s,
                             Runnable redraw, CalendarDialogs.Callbacks callbacks, Runnable reload) {
        if (s.groups.isEmpty()) {
            TextView none = RepeatDialog.text(activity, palette, 14f, false);
            none.setText(s.events.isEmpty() ? "這段時間沒有行程" : "沒有可以這樣分的行程");
            list.addView(none, RepeatDialog.margins(activity, 12));
            return;
        }
        boolean hours = s.groups.get(0).minutes > 0;
        float max = Math.max(1, hours ? s.groups.get(0).minutes : s.groups.get(0).count);
        int shown = s.all ? s.groups.size() : Math.min(SHOWN, s.groups.size());
        for (Stats.Group g : s.groups.subList(0, shown)) {
            Stats.Terms terms = Stats.terms(activity, s.by, g.key);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, CalendarDialogs.dp(activity, 9), 0, CalendarDialogs.dp(activity, 3));
            LinearLayout line = new LinearLayout(activity);
            TextView name = RepeatDialog.text(activity, palette, 14.5f, true);
            name.setText(g.name);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            line.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView value = RepeatDialog.text(activity, palette, 13.5f, false);
            value.setText((g.minutes > 0 ? Stats.hours(g.minutes) + " · " : "") + g.count + " 次"
                    + (terms.rate > 0 ? " · " + Stats.dollars(terms.pay(g)) : ""));
            line.addView(value);
            row.addView(line);
            float part = (hours ? g.minutes : g.count) / max;
            LinearLayout track = new LinearLayout(activity);
            View bar = new View(activity);
            bar.setBackground(CalendarDialogs.roundedBg(palette.todayFill, CalendarDialogs.dp(activity, 3)));
            track.addView(bar, new LinearLayout.LayoutParams(0, CalendarDialogs.dp(activity, 7), Math.max(0.01f, part)));
            track.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, Math.max(0f, 1f - part)));
            row.addView(track, RepeatDialog.margins(activity, 5));
            if (terms.monthlyHours > 0) {
                TextView limit = RepeatDialog.text(activity, palette, 12.5f, false);
                limit.setText("每月上限 " + terms.monthlyHours + " 小時"
                        + (s.period == Stats.MONTH ? g.minutes >= terms.monthlyHours * 60L ? "　⚠ 已經滿了"
                        : "，還有 " + Stats.hours(terms.monthlyHours * 60L - g.minutes) : ""));
                row.addView(limit);
            }
            row.setContentDescription(g.name + "，" + value.getText());
            row.setOnClickListener(v -> detail(activity, palette, s, g, redraw, callbacks, reload));
            list.addView(row);
        }
        if (shown < s.groups.size()) {
            list.addView(TitleRulesDialog.button(activity, palette, "其他 " + (s.groups.size() - shown) + " 項", false,
                    () -> {
                        s.all = true;
                        redraw.run();
                    }), RepeatDialog.margins(activity, 10));
        }
        TextView hint = RepeatDialog.text(activity, palette, 12.5f, false);
        hint.setText("點一項可以看明細，也可以填時薪、每次多少錢、每月工時上限。");
        list.addView(hint, RepeatDialog.margins(activity, 10));
    }

    private static void detail(Activity activity, AppTheme.Palette palette, State s, Stats.Group g, Runnable redraw,
                               CalendarDialogs.Callbacks callbacks, Runnable reload) {
        final Stats.Terms terms = Stats.terms(activity, s.by, g.key);
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        box.addView(tiles(activity, palette, g, terms.pay(g), 0));
        TemplateEditor.label(box, activity, palette, "多少錢");
        EditText rate = TemplateEditor.field(activity, palette, "不計算",
                terms.rate > 0 ? String.valueOf(Math.round(terms.rate)) : "");
        rate.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(rate);
        box.addView(FlowRow.choices(activity, palette, Arrays.asList("每小時", "每次"),
                i -> i + 1 == terms.unit, i -> terms.unit = i + 1), RepeatDialog.margins(activity, 4));
        TemplateEditor.label(box, activity, palette, "每月最多幾小時（排到 90% 和排滿時通知你）");
        EditText limit = TemplateEditor.field(activity, palette, "不限制",
                terms.monthlyHours > 0 ? String.valueOf(terms.monthlyHours) : "");
        limit.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(limit);
        TemplateEditor.label(box, activity, palette, "明細");
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(g.name)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("儲存", (d, w) -> {
                    terms.rate = number(rate);
                    terms.monthlyHours = number(limit);
                    Stats.setTerms(activity, s.by, g.key, terms);
                    EventReminderManager.scheduleAsync(activity);
                    redraw.run();
                })
                .create();
        HistoryDialog.fill(activity, palette, list, g.events, ev -> {
            dialog.dismiss();
            CalendarDialogs.showEventDetailDialog(activity, ev, palette, callbacks);
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    private static int number(EditText field) {
        try {
            return Integer.parseInt(field.getText().toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String text(Context context, List<Stats.Group> groups, String by, String label, List<CalendarEvent> events) {
        Stats.Group total = Stats.total(events);
        double pay = Stats.pay(context, by, groups);
        StringBuilder sb = new StringBuilder(label).append("：").append(Stats.hours(total.minutes))
                .append("、").append(total.count).append(" 次、").append(total.days.size()).append(" 天");
        if (pay > 0) sb.append("、").append(Stats.dollars(pay));
        if (total.money != 0) sb.append("、行程裡的金額 ").append(Stats.dollars(total.money));
        for (Stats.Group g : groups) {
            Stats.Terms t = Stats.terms(context, by, g.key);
            sb.append("\n").append(g.name).append("：")
                    .append(g.minutes > 0 ? Stats.hours(g.minutes) + "、" : "").append(g.count).append(" 次")
                    .append(t.rate > 0 ? "、" + Stats.dollars(t.pay(g)) : "");
        }
        return sb.toString();
    }
}
