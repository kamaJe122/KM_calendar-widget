package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * 出門提醒: a reminder as long before the event as the way there and the preparation take.
 * Kept on this phone, except that a Notion event can have the travel time in a column of its own.
 */
final class TravelTime {

    private static final String PREFS = "km_travel";
    private static final String KEY_EVENT = "e_";
    /** The last travel time used for an address, offered again for the next event there. */
    private static final String KEY_PLACE = "p_";
    private static final String KEY_PREP = "prep";
    private static final int[] CHOICES = {0, 10, 15, 20, 30, 45, 60, 90};
    private static final int MAX = 12 * 60;

    final int travel;
    final int prep;
    /** Where the way was looked up from; empty when the user filled in the minutes. */
    final String from;
    /** How it was looked up, an index in {@link Routes#MODES}. */
    final int mode;

    TravelTime(int travel, int prep) {
        this(travel, prep, "", 0);
    }

    TravelTime(int travel, int prep, String from, int mode) {
        this.travel = Math.max(0, Math.min(MAX, travel));
        this.prep = Math.max(0, Math.min(MAX, prep));
        this.from = from;
        this.mode = Math.max(0, Math.min(Routes.MODES.length - 1, mode));
    }

    int total() {
        return travel + prep;
    }

    String label() {
        return total() == 0 ? "出門提醒 ▾" : "🚪 提前 " + minutes(total()) + "提醒出門（路程 " + minutes(travel)
                + (prep > 0 ? "＋準備 " + minutes(prep) : "") + "）▾";
    }

    static String minutes(int m) {
        return m >= 60 ? m / 60 + " 小時" + (m % 60 == 0 ? "" : " " + m % 60 + " 分") : m + " 分";
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static TravelTime parse(String s) {
        String[] p = s.split(",", 4);
        return p.length < 4 ? new TravelTime(Integer.parseInt(p[0]), Integer.parseInt(p[1]))
                : new TravelTime(Integer.parseInt(p[0]), Integer.parseInt(p[1]), p[3], Integer.parseInt(p[2]));
    }

    static TravelTime of(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        return of(context, ev, meta != null && meta.originalId > 0L ? String.valueOf(meta.originalId) : null);
    }

    /**
     * What was set here for the event, otherwise the travel time in its Notion page, otherwise null.
     *
     * @param seriesId the series a changed occurrence belongs to, or null
     */
    static TravelTime of(Context context, CalendarEvent ev, String seriesId) {
        String saved = sp(context).getString(KEY_EVENT + RecentEdits.keyOf(ev), null);
        if (saved == null && seriesId != null) saved = sp(context).getString(KEY_EVENT + "G:" + seriesId, null);
        int notion = Features.on(context, Features.TRAVEL_NOTION) ? ev.travelMinutes : 0;
        if (saved != null) {
            TravelTime t = parse(saved);
            // Changed in Notion since: the newer way there counts, the preparation stays.
            return notion > 0 && notion != t.travel && t.total() > 0 ? new TravelTime(notion, t.prep, t.from, t.mode) : t;
        }
        return notion > 0 ? new TravelTime(notion, 0) : null;
    }

    /** Changed occurrences of the series that have a travel time: event id to series id. */
    static java.util.Map<String, String> occurrences(Context context) {
        List<String> series = new java.util.ArrayList<>();
        for (String k : sp(context).getAll().keySet()) {
            if (k.startsWith(KEY_EVENT + "G:")) series.add(k.substring(KEY_EVENT.length() + 2));
        }
        return EventAlarmManager.loadExceptionIds(context, series);
    }

    static void set(Context context, String key, TravelTime t, String place) {
        SharedPreferences.Editor e = sp(context).edit();
        if (t == null) e.remove(KEY_EVENT + key);
        else e.putString(KEY_EVENT + key, t.travel + "," + t.prep + (t.from.isEmpty() ? "" : "," + t.mode + "," + t.from));
        String where = Conflicts.normal(place);
        if (t != null && t.travel > 0 && !where.isEmpty()) {
            e.putInt(KEY_PLACE + where, t.travel).putInt(KEY_PREP, t.prep);
        }
        e.apply();
    }

    /** Minutes to the place the last time, or 0. */
    static int lastTimeTo(Context context, String place) {
        String where = Conflicts.normal(place);
        return where.isEmpty() ? 0 : sp(context).getInt(KEY_PLACE + where, 0);
    }

    /**
     * @param startMillis when the event begins
     * @param except      the event that is edited, or null for a new one
     */
    static void pick(Activity activity, AppTheme.Palette palette, TravelTime current, String place, String mapTarget,
                     long startMillis, CalendarEvent except, String notionColumn, Consumer<TravelTime> onPicked) {
        int last = lastTimeTo(activity, place);
        final int[] value = {current != null ? current.travel : last > 0 ? last : 30,
                current != null ? current.prep : sp(activity).getInt(KEY_PREP, 0)};
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, 0);
        TextView total = RepeatDialog.text(activity, palette, 15f, true);
        String[] names = {"路程", "停車、搬東西、準備"};
        final Runnable[] draw = new Runnable[1];
        final boolean onMap = !place.trim().isEmpty() && MapLinks.opensMap(place);
        final TravelLookup lookup = onMap && GoogleMaps.isReady(activity)
                ? new TravelLookup(activity, palette, current, mapTarget.isEmpty() ? place : mapTarget, startMillis,
                except, () -> value[0] + value[1], minutes -> {
            value[0] = minutes;
            draw[0].run();
        }) : null;
        TextView[] shown = new TextView[2];
        FlowRow[] rows = new FlowRow[2];
        List<String> labels = Arrays.asList("0", "10 分", "15 分", "20 分", "30 分", "45 分", "1 小時", "1.5 小時");
        for (int i = 0; i < 2; i++) {
            final int which = i;
            LinearLayout line = new LinearLayout(activity);
            line.setGravity(Gravity.CENTER_VERTICAL);
            shown[i] = RepeatDialog.text(activity, palette, 16f, true);
            line.addView(shown[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            RepeatDialog.addStepper(line, palette,
                    () -> {
                        value[which] = Math.max(0, value[which] - 5);
                        draw[0].run();
                    },
                    () -> {
                        value[which] = Math.min(MAX, value[which] + 5);
                        draw[0].run();
                    }, names[i]);
            box.addView(line, RepeatDialog.margins(activity, i == 0 ? 4 : 14));
            rows[i] = FlowRow.choices(activity, palette, labels, n -> CHOICES[n] == value[which], n -> {
                value[which] = CHOICES[n];
                draw[0].run();
            });
            box.addView(rows[i], RepeatDialog.margins(activity, 8));
            if (i == 0 && lookup != null) box.addView(lookup.view, RepeatDialog.margins(activity, 12));
        }
        draw[0] = () -> {
            for (int i = 0; i < 2; i++) {
                final int which = i;
                shown[i].setText(names[i] + "　" + minutes(value[i]));
                rows[i].repaint(palette, n -> CHOICES[n] == value[which]);
            }
            total.setText(value[0] + value[1] == 0 ? "不提醒" : "開始前 " + minutes(value[0] + value[1]) + " 通知「該出門了」");
        };
        draw[0].run();
        box.addView(total, RepeatDialog.margins(activity, 16));
        if (onMap) {
            TextView check = CalendarDialogs.makeChipButton(activity, "用 Google 地圖看要多久",
                    palette.textPrimary, palette.chipBg, 14f);
            check.setPadding(CalendarDialogs.dp(activity, 14), 0, CalendarDialogs.dp(activity, 14), 0);
            check.setMinHeight(CalendarDialogs.dp(activity, 42));
            check.setOnClickListener(v -> Routes.open(activity,
                    java.util.Collections.singletonList(mapTarget.isEmpty() ? place : mapTarget), false));
            FlowRow one = new FlowRow(activity);
            one.addView(check);
            if (lookup == null) {
                TextView auto = CalendarDialogs.makeChipButton(activity, "自動查路程…",
                        palette.textPrimary, palette.chipBg, 14f);
                auto.setPadding(CalendarDialogs.dp(activity, 14), 0, CalendarDialogs.dp(activity, 14), 0);
                auto.setMinHeight(CalendarDialogs.dp(activity, 42));
                auto.setOnClickListener(v -> new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                        .setTitle("自動查路程")
                        .setMessage("在設定貼上 Google 地圖金鑰（免費、不用信用卡），之後打開出門提醒就會自動填好路程，"
                                + "出門前還會再看一次路況。\n\n正在編輯的行程會留著，設定好再回來就可以。")
                        .setPositiveButton("去設定", (d, w) -> activity.startActivity(
                                new android.content.Intent(activity, WidgetConfigActivity.class).putExtra(
                                        WidgetConfigActivity.EXTRA_INITIAL_TAB, WidgetConfigActivity.TAB_SYNC_UPDATE)))
                        .setNegativeButton("先不用", null)
                        .show());
                one.addView(auto);
            }
            box.addView(one, RepeatDialog.margins(activity, 10));
        }
        TextView hint = RepeatDialog.text(activity, palette, 12.5f, false);
        hint.setText((lookup == null ? "請看完 Google 地圖再填；同一個地址下次會自動帶入。"
                : Features.on(activity, Features.TRAVEL_LIVE)
                ? "查到的路程可以再改。出門前會再看一次路況，塞車就提早通知。" : "查到的路程可以再改。")
                + (notionColumn.isEmpty() ? "" : "\n路程也會寫進 Notion 的「" + notionColumn + "」欄位（分鐘）。"));
        box.addView(hint, RepeatDialog.margins(activity, 10));

        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(box);
        AlertDialog.Builder b = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("出門提醒")
                .setView(scroll)
                .setPositiveButton("完成", (d, w) -> onPicked.accept(
                        lookup == null ? new TravelTime(value[0], value[1])
                                : new TravelTime(value[0], value[1], lookup.usedFrom(), lookup.usedMode())))
                .setNegativeButton("取消", null);
        if (current != null && current.total() > 0) {
            b.setNeutralButton("不提醒", (d, w) -> onPicked.accept(new TravelTime(0, 0)));
        }
        AlertDialog dialog = b.show();
        if (lookup != null) lookup.start(dialog, current == null || current.travel == 0);
    }
}
