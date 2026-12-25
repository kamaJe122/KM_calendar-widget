package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Chooses pages of a linked Notion database: search, tick, or add a new one. */
final class PagePicker {

    private PagePicker() {
    }

    static void show(Activity activity, AppTheme.Palette palette, NotionLinks.Field field,
                     Consumer<List<NotionLinks.Page>> onDone) {
        final Map<String, NotionLinks.Page> chosen = new LinkedHashMap<>();
        for (NotionLinks.Page p : field.linked) chosen.put(NotionManager.normalizeUuid(p.id), p);

        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, 0);
        EditText search = new EditText(activity);
        search.setHint("輸入名稱搜尋");
        search.setSingleLine(true);
        search.setTextColor(palette.textPrimary);
        search.setHintTextColor(palette.textSecondary);
        box.addView(search);
        TextView hint = RepeatDialog.text(activity, palette, 12.5f, false);
        box.addView(hint);
        FlowRow addRow = new FlowRow(activity);
        box.addView(addRow, RepeatDialog.margins(activity, 4));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        box.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.42f)));

        final List<NotionLinks.Page> found = new ArrayList<>();
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            list.removeAllViews();
            Map<String, NotionLinks.Page> shown = new LinkedHashMap<>();
            if (search.length() == 0) shown.putAll(chosen);
            for (NotionLinks.Page p : found) shown.putIfAbsent(NotionManager.normalizeUuid(p.id), p);
            for (Map.Entry<String, NotionLinks.Page> e : shown.entrySet()) {
                CheckBox c = new CheckBox(activity);
                NotionLinks.Page p = e.getValue();
                List<String> phones = p.values(NotionLinks.PHONE);
                c.setText(p.shownTitle() + (phones.isEmpty() ? "" : "\n" + phones.get(0)));
                c.setTextSize(15.5f);
                c.setTextColor(palette.textPrimary);
                c.setPadding(CalendarDialogs.dp(activity, 8), CalendarDialogs.dp(activity, 9), 0,
                        CalendarDialogs.dp(activity, 9));
                c.setChecked(chosen.containsKey(e.getKey()));
                c.setOnCheckedChangeListener((b, on) -> {
                    if (on) chosen.put(e.getKey(), p);
                    else chosen.remove(e.getKey());
                });
                list.addView(c, RepeatDialog.margins(activity, 0));
            }
            addRow.removeAllViews();
            String typed = search.getText().toString().trim();
            boolean exists = found.stream().anyMatch(p -> p.title.equals(typed));
            if (typed.isEmpty() || exists) return;
            TextView add = CalendarDialogs.makeChipButton(activity, "＋ 新增「" + typed + "」",
                    palette.selectedStroke, palette.chipBg, 14f);
            add.setPadding(CalendarDialogs.dp(activity, 13), 0, CalendarDialogs.dp(activity, 13), 0);
            add.setMinHeight(CalendarDialogs.dp(activity, 40));
            add.setOnClickListener(v -> {
                add.setEnabled(false);
                add.setText("正在新增…");
                NotionLinks.create(activity, field, typed, p -> {
                    chosen.put(NotionManager.normalizeUuid(p.id), p);
                    search.setText("");
                }, error -> {
                    draw[0].run();
                    if (!activity.isDestroyed()) CalendarDialogs.showError(activity, "沒有新增", error);
                });
            });
            addRow.addView(add);
        };

        final Handler wait = new Handler(Looper.getMainLooper());
        final int[] round = {0};
        final Runnable query = () -> {
            final int mine = ++round[0];
            hint.setText("正在讀取 Notion…");
            NotionLinks.find(activity, field, search.getText().toString().trim(), pages -> {
                if (mine != round[0]) return;
                found.clear();
                found.addAll(pages);
                hint.setText(search.length() == 0 ? "最近改過的 " + pages.size() + " 筆"
                        : pages.isEmpty() ? "找不到符合的名稱" : "找到 " + pages.size() + (pages.size() == 30 ? " 筆以上" : " 筆"));
                draw[0].run();
            }, error -> {
                if (mine == round[0]) hint.setText("讀不到 Notion：" + error);
            });
        };
        search.addTextChangedListener(new CalendarDialogs.SimpleWatcher(() -> {
            draw[0].run();
            wait.removeCallbacksAndMessages(null);
            wait.postDelayed(query, 450L);
        }));
        draw[0].run();
        query.run();

        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("連結到「" + field.prop + "」")
                .setView(box)
                .setPositiveButton("完成", (d, w) -> onDone.accept(new ArrayList<>(chosen.values())))
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnDismissListener(d -> {
            wait.removeCallbacksAndMessages(null);
            round[0]++;
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }
}
