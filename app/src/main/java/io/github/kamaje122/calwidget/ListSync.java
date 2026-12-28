package io.github.kamaje122.calwidget;

import android.content.Context;
import android.text.TextUtils;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Reads the Notion lists that were just ticked, so that their events show up without pressing 「同步」. */
final class ListSync {

    private ListSync() {
    }

    /** @param done runs when the number of events in the lists may have changed */
    static void afterTicked(Context context, Collection<ReorderableCalendarList.CalendarRow> rows, Runnable done) {
        List<String> keys = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean anyEmpty = false;
        for (ReorderableCalendarList.CalendarRow r : rows) {
            if (!r.isNotion || r.notionSrc == null || r.notionSrc.hasNoDateColumn()) continue;
            keys.add(r.key);
            names.add(r.inGroupTitle);
            anyEmpty |= r.eventCount == 0;
        }
        if (keys.isEmpty()) return;
        // Lists that already show something are brought up to date without a word.
        final boolean tell = anyEmpty;
        if (tell) toast(context, "正在從 Notion 讀取" + named(names) + "…");
        final Context app = context.getApplicationContext();
        NotionManager.syncListsAsync(app, keys, (events, problem) -> {
            if (tell) toast(app, result(names, events, problem));
            if (done != null) done.run();
        });
    }

    private static String result(List<String> names, int events, String problem) {
        if (!problem.isEmpty()) return named(names) + "沒有讀完：" + problem;
        return events == 0 ? named(names) + "現在沒有符合條件的行程" : "已讀取" + named(names) + "，共 " + events + " 筆行程";
    }

    private static String named(List<String> names) {
        return "「" + names.get(0) + "」" + (names.size() > 1 ? "等 " + names.size() + " 個清單" : "");
    }

    private static void toast(Context context, String text) {
        if (!TextUtils.isEmpty(text)) Toast.makeText(context.getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }
}
