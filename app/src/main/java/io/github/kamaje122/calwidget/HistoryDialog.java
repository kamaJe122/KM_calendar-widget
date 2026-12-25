package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Earlier and later events at the same place, with the same title or with the same person in the title. */
final class HistoryDialog {

    private static final String[] WEEK = {"一", "二", "三", "四", "五", "六", "日"};
    private static final String SAME_PLACE = "同一個地點";
    private static final String SAME_TITLE = "同樣的標題";

    private HistoryDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, CalendarEvent ev, CalendarDialogs.Callbacks callbacks) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        TextView count = RepeatDialog.text(activity, palette, 14f, true);
        count.setText("正在讀取行程…");
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("歷次紀錄")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .create();

        final List<String> ways = ways(ev);
        final int[] way = {0};
        final List<CalendarEvent> pool = new ArrayList<>();
        final Runnable draw = () -> {
            List<CalendarEvent> found = find(pool, ev, ways.get(way[0]));
            count.setText(summary(found));
            list.removeAllViews();
            fill(activity, palette, list, found, picked -> {
                dialog.dismiss();
                CalendarDialogs.showEventDetailDialog(activity, picked, palette, callbacks);
            });
        };
        box.addView(FlowRow.choices(activity, palette, ways, i -> i == way[0], i -> {
            way[0] = i;
            if (!pool.isEmpty()) draw.run();
        }));
        box.addView(count, RepeatDialog.margins(activity, 10));
        box.addView(list);
        dialog.show();

        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            List<CalendarEvent> all = CalendarDataRepository.loadSearchPool(
                    app, AppPrefs.getAppHiddenCalendars(app));
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing()) return;
                pool.addAll(all);
                draw.run();
            });
        }, "km-history").start();
    }

    /** What the user can compare by: the place, the title, and each word of the title. */
    static List<String> ways(CalendarEvent ev) {
        List<String> out = new ArrayList<>();
        if (!Conflicts.normal(ev.location).isEmpty()) out.add(SAME_PLACE);
        out.add(SAME_TITLE);
        Set<String> words = new LinkedHashSet<>();
        for (String w : ev.title.split("[\\s\\p{Punct}　、，。：；！？（）【】「」『』｜～—–·・]+")) {
            if (w.codePointCount(0, w.length()) >= 2 && w.matches(".*\\p{L}.*")) words.add(w);
        }
        if (words.size() > 1) out.addAll(new ArrayList<>(words).subList(0, Math.min(6, words.size())));
        return out;
    }

    static List<CalendarEvent> find(List<CalendarEvent> pool, CalendarEvent ev, String way) {
        List<CalendarEvent> out = new ArrayList<>();
        String place = Conflicts.normal(ev.location);
        String title = Conflicts.normal(ev.title);
        for (CalendarEvent other : pool) {
            boolean match = SAME_PLACE.equals(way) ? place.equals(Conflicts.normal(other.location))
                    : SAME_TITLE.equals(way) ? title.equals(Conflicts.normal(other.title))
                    : CalendarDataRepository.matches(other, way.toLowerCase(Locale.ROOT));
            if (match) out.add(other);
        }
        out.sort(Comparator.<CalendarEvent>comparingLong(e -> e.startEpochDay)
                .thenComparingLong(e -> e.beginMillis).reversed());
        return out;
    }

    /** @param events newest first */
    static String summary(List<CalendarEvent> events) {
        long today = LocalDate.now().toEpochDay();
        int past = 0;
        String last = "";
        for (CalendarEvent ev : events) {
            if (ev.startEpochDay >= today) continue;
            past++;
            if (last.isEmpty()) last = "，上一次 " + day(ev);
        }
        return events.isEmpty() ? "沒有找到其他行程"
                : "過去 " + past + " 次" + last + " · 今天以後 " + (events.size() - past) + " 次";
    }

    private static String day(CalendarEvent ev) {
        LocalDate d = LocalDate.ofEpochDay(ev.startEpochDay);
        return (d.getYear() == LocalDate.now().getYear() ? "" : d.getYear() + "/")
                + d.getMonthValue() + "/" + d.getDayOfMonth() + "（" + WEEK[d.getDayOfWeek().getValue() - 1] + "）";
    }

    static void fill(Activity activity, AppTheme.Palette palette, LinearLayout list, List<CalendarEvent> events,
                     Consumer<CalendarEvent> onPick) {
        ZoneId zone = ZoneId.systemDefault();
        for (CalendarEvent ev : events.subList(0, Math.min(60, events.size()))) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(CalendarDialogs.dp(activity, 12), CalendarDialogs.dp(activity, 9),
                    CalendarDialogs.dp(activity, 12), CalendarDialogs.dp(activity, 9));
            row.setBackground(CalendarDialogs.roundedBg(palette.chipBg, CalendarDialogs.dp(activity, 10)));
            TextView when = RepeatDialog.text(activity, palette, 12.5f, false);
            when.setText(day(ev) + "　" + (ev.isMultiDay() ? "" : ev.formatTimeRange(zone))
                    + (ev.statusLabel.isEmpty() ? "" : " · " + ev.statusLabel));
            row.addView(when);
            TextView title = RepeatDialog.text(activity, palette, 15f, true);
            title.setText(ev.title);
            row.addView(title);
            String note = ev.isNotion() ? NotionManager.cachedNote(activity, ev.notionPageId)
                    : EventShareHelper.toPlainText(ev.description);
            if (note != null && !note.trim().isEmpty()) {
                TextView text = RepeatDialog.text(activity, palette, 13f, false);
                text.setText(note.trim());
                text.setMaxLines(3);
                text.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(text);
            }
            row.setOnClickListener((View v) -> onPick.accept(ev));
            list.addView(row, RepeatDialog.margins(activity, 8));
        }
    }
}
