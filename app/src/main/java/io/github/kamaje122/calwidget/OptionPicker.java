package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.Consumer;

/** Chooses the place of an event from the options of a Notion select column, or adds a new option. */
final class OptionPicker {

    private static final int MAX_NAME = 100;

    private OptionPicker() {
    }

    /** {@code onPick} gets the column with the chosen place as its text; empty when the place was cleared. */
    static void show(Activity activity, AppTheme.Palette palette, NotionManager.NotionAddress column, String current,
                     Consumer<NotionManager.NotionAddress> onPick) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, 0);
        EditText search = new EditText(activity);
        search.setHint("搜尋，或輸入新的" + column.prop);
        search.setSingleLine(true);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NAME)});
        search.setTextColor(palette.textPrimary);
        search.setHintTextColor(palette.textSecondary);
        box.addView(search);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        box.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.42f)));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("選擇「" + column.prop + "」")
                .setView(box)
                .setNegativeButton("取消", null);
        if (!current.isEmpty()) builder.setNeutralButton("清空", (d, w) -> onPick.accept(column.withText("")));
        AlertDialog dialog = builder.create();
        final Consumer<NotionManager.NotionAddress> pick = chosen -> {
            dialog.dismiss();
            onPick.accept(chosen);
        };

        final Runnable draw = () -> {
            list.removeAllViews();
            // Notion does not allow a comma in the name of an option.
            String typed = search.getText().toString().trim().replace(',', '，');
            if (!typed.isEmpty() && column.optionFor(typed).isEmpty()) {
                FlowRow addRow = new FlowRow(activity);
                TextView add = chip(activity, "＋ 新增「" + typed + "」", palette.selectedStroke, palette.chipBg);
                add.setOnClickListener(v -> pick.accept(column.withNewOption(typed)));
                addRow.addView(add);
                list.addView(addRow, RepeatDialog.margins(activity, 8));
                TextView note = RepeatDialog.text(activity, palette, 12.5f, false);
                note.setText("儲存行程時，會在 Notion 的「" + column.prop + "」加上這個選項。");
                list.addView(note, RepeatDialog.margins(activity, 4));
            }
            FlowRow options = new FlowRow(activity);
            String wanted = typed.toLowerCase(Locale.ROOT);
            for (NotionManager.StatusOption option : column.options) {
                if (!option.name.toLowerCase(Locale.ROOT).contains(wanted)) continue;
                boolean on = option.name.equals(current);
                int color = palette.isMonochrome ? palette.chipBg
                        : CalendarDialogs.notionOptionColor(option.color, palette.isDark);
                TextView c = chip(activity, on ? "✓ " + option.name : option.name, palette.textPrimary, color);
                c.setSelected(on);
                if (on) {
                    ((GradientDrawable) c.getBackground()).setStroke(
                            CalendarDialogs.dp(activity, 2), palette.selectedStroke);
                }
                c.setOnClickListener(v -> pick.accept(column.withText(option.name)));
                options.addView(c);
            }
            list.addView(options, RepeatDialog.margins(activity, 10));
        };
        search.addTextChangedListener(new CalendarDialogs.SimpleWatcher(draw));
        draw.run();
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }

    private static TextView chip(Activity activity, String label, int textColor, int bg) {
        TextView c = CalendarDialogs.makeChipButton(activity, label, textColor, bg, 14.5f);
        c.setTypeface(android.graphics.Typeface.DEFAULT);
        c.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.setPadding(CalendarDialogs.dp(activity, 13), 0, CalendarDialogs.dp(activity, 13), 0);
        c.setMinHeight(CalendarDialogs.dp(activity, 40));
        c.setMinWidth(CalendarDialogs.dp(activity, 40));
        return c;
    }
}
