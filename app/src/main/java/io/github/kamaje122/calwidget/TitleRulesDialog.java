package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 側邊欄 → 標題規則: which words give an event a color or an icon. */
final class TitleRulesDialog {

    private static final String[] ICONS = {
            "👦", "👧", "👶", "👨", "👩", "👴", "👵", "🐶", "🏫", "🎹", "⚽", "🩺", "✈️", "🚚", "💇", "🎬", "🌾", "🌙"};

    private TitleRulesDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, Runnable onChanged) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        TextView intro = RepeatDialog.text(activity, palette, 13f, false);
        intro.setText("標題裡有這個字，就換成這個顏色或在前面加圖示。只影響這個 App 和小工具的畫面，"
                + "不會改到 Google 或 Notion；自己選過顏色的行程不受影響。");
        box.addView(intro);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);
        TextView hint = RepeatDialog.text(activity, palette, 13f, false);
        FlowRow tools = new FlowRow(activity);
        box.addView(tools, RepeatDialog.margins(activity, 12));
        box.addView(hint, RepeatDialog.margins(activity, 6));

        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            list.removeAllViews();
            List<TitleRules.Rule> rules = TitleRules.load(activity);
            for (int i = 0; i < rules.size(); i++) {
                final int index = i;
                list.addView(row(activity, palette, rules.get(i), () -> edit(activity, palette, index, () -> {
                    draw[0].run();
                    onChanged.run();
                })), RepeatDialog.margins(activity, 8));
            }
        };
        draw[0].run();
        tools.addView(button(activity, palette, "＋ 新增規則", true, () -> edit(activity, palette, -1, () -> {
            draw[0].run();
            onChanged.run();
        })));
        tools.addView(button(activity, palette, "幫常出現的標題各配一個顏色", false, () -> {
            hint.setText("正在看前後兩個月的行程…");
            final Context app = activity.getApplicationContext();
            new Thread(() -> {
                List<TitleRules.Rule> rules = TitleRules.load(app);
                List<TitleRules.Rule> more = TitleRules.suggest(CalendarDataRepository.loadEventsInRange(app,
                        LocalDate.now().minusDays(60), LocalDate.now().plusDays(60),
                        AppPrefs.getAppHiddenCalendars(app)), rules, colors(app));
                activity.runOnUiThread(() -> {
                    if (more.isEmpty()) {
                        hint.setText("前後兩個月內，沒有出現 3 次以上又還沒有顏色的標題。");
                        return;
                    }
                    List<TitleRules.Rule> all = TitleRules.load(activity);
                    all.addAll(more);
                    TitleRules.save(activity, all);
                    hint.setText("加了 " + more.size() + " 條，點一下可以修改或刪除。");
                    draw[0].run();
                    onChanged.run();
                });
            }, "km-title-rules").start();
        }));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("標題規則")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .show();
    }

    private static List<Integer> colors(Context context) {
        List<Integer> out = new ArrayList<>();
        for (CalendarDataRepository.EventColorOption o : CalendarDataRepository.loadEventColorOptions(context, "", "")) {
            out.add(o.color);
        }
        return out;
    }

    private static View row(Activity activity, AppTheme.Palette palette, TitleRules.Rule rule, Runnable onTap) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = CalendarDialogs.dp(activity, 12);
        row.setPadding(pad, 0, pad, 0);
        row.setMinimumHeight(CalendarDialogs.dp(activity, 48));
        row.setBackground(CalendarDialogs.roundedBg(palette.chipBg, CalendarDialogs.dp(activity, 10)));
        TextView look = new TextView(activity);
        look.setTextSize(14.5f);
        boolean plain = rule.color == 0;
        look.setTextColor(plain ? palette.textPrimary
                : AppTheme.textColorOnPill(AppTheme.displayEventColor(rule.color, palette)));
        look.setText(TitleRules.shown(rule.icon, rule.word));
        look.setPadding(plain ? 0 : pad, CalendarDialogs.dp(activity, 5), pad, CalendarDialogs.dp(activity, 5));
        if (!plain) {
            look.setBackground(CalendarDialogs.roundedBg(
                    AppTheme.displayEventColor(rule.color, palette), CalendarDialogs.dp(activity, 6)));
        }
        row.addView(look);
        View gap = new View(activity);
        row.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView change = RepeatDialog.text(activity, palette, 13f, false);
        change.setText("修改 ›");
        row.addView(change);
        row.setContentDescription("修改規則「" + rule.word + "」");
        row.setOnClickListener(v -> onTap.run());
        return row;
    }

    static TextView button(Activity activity, AppTheme.Palette palette, String label, boolean strong, Runnable run) {
        TextView b = CalendarDialogs.makeChipButton(activity, label, strong ? palette.todayText : palette.textPrimary,
                strong ? palette.todayFill : palette.chipBg, 14f);
        b.setPadding(CalendarDialogs.dp(activity, 14), 0, CalendarDialogs.dp(activity, 14), 0);
        b.setMinHeight(CalendarDialogs.dp(activity, 42));
        b.setOnClickListener(v -> run.run());
        return b;
    }

    private static void edit(Activity activity, AppTheme.Palette palette, int index, Runnable done) {
        final List<TitleRules.Rule> rules = TitleRules.load(activity);
        final TitleRules.Rule rule = index < 0 ? new TitleRules.Rule() : rules.get(index);
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        EditText word = TemplateEditor.field(activity, palette, "標題裡有這個字，例如：大夜、小明、數學", rule.word);
        box.addView(word);

        EditText icon = TemplateEditor.field(activity, palette, "不加圖示，或自己打一個表情符號", rule.icon);
        TemplateEditor.label(box, activity, palette, "顏色");
        final List<Integer> options = colors(activity);
        FlowRow dots = new FlowRow(activity);
        final Runnable paint = () -> {
            for (int i = 0; i < dots.getChildCount(); i++) {
                int c = i == 0 ? 0 : options.get(i - 1);
                ((TextView) dots.getChildAt(i)).setText(c == rule.color ? "✓" : i == 0 ? "預" : "");
            }
        };
        for (int i = 0; i <= options.size(); i++) {
            final int c = i == 0 ? 0 : options.get(i - 1);
            TextView dot = CalendarDialogs.makeChipButton(activity, "",
                    c == 0 ? palette.textPrimary : AppTheme.textColorOnPill(c), c == 0 ? palette.chipBg : c, 15f);
            dot.setMinWidth(CalendarDialogs.dp(activity, 40));
            dot.setMinHeight(CalendarDialogs.dp(activity, 40));
            dot.setContentDescription(c == 0 ? "跟隨日曆顏色" : CalendarDataRepository.nearestColorName(c));
            dot.setOnClickListener(v -> {
                rule.color = c;
                icon.setError(null);
                paint.run();
            });
            dots.addView(dot);
        }
        paint.run();
        box.addView(dots, RepeatDialog.margins(activity, 6));

        TemplateEditor.label(box, activity, palette, "標題前面的圖示");
        FlowRow icons = new FlowRow(activity);
        for (String s : ICONS) {
            TextView chip = CalendarDialogs.makeChipButton(activity, s, palette.textPrimary, palette.chipBg, 18f);
            chip.setMinWidth(CalendarDialogs.dp(activity, 42));
            chip.setMinHeight(CalendarDialogs.dp(activity, 42));
            chip.setOnClickListener(v -> {
                icon.setText(s.equals(icon.getText().toString()) ? "" : s);
                icon.setError(null);
            });
            icons.addView(chip);
        }
        box.addView(icons, RepeatDialog.margins(activity, 6));
        box.addView(icon);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog.Builder b = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(index < 0 ? "新增規則" : "修改規則")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("儲存", null);
        if (index >= 0) {
            b.setNeutralButton("刪除", (d, w) -> {
                rules.remove(index);
                TitleRules.save(activity, rules);
                done.run();
            });
        }
        AlertDialog dialog = b.create();
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            rule.word = word.getText().toString().trim();
            rule.icon = icon.getText().toString().trim();
            if (rule.word.isEmpty()) {
                word.setError("請先填標題裡的字");
                return;
            }
            if (rule.color == 0 && rule.icon.isEmpty()) {
                icon.setError("請選一個顏色或圖示");
                return;
            }
            if (index < 0) rules.add(rule);
            TitleRules.save(activity, rules);
            dialog.dismiss();
            done.run();
        });
    }
}
