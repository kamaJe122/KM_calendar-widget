package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** The colors a list or an event can get, as patches to choose from. */
final class ColorPicker {

    private static final int COLUMNS = 4;

    private ColorPicker() {
    }

    /** For a list. @param withDefault offers "原本的日曆顏色", reported as color 0. */
    static void show(Activity activity, AppTheme.Palette palette, String title,
                     int currentColor, boolean withDefault, IntConsumer onPick) {
        List<CalendarDataRepository.EventColorOption> colors = CalendarDataRepository.frostedChoices();
        colors.addAll(CalendarDataRepository.calendarColorChoices());
        show(activity, palette, title, colors, currentColor, withDefault ? "原本的日曆顏色" : "",
                o -> onPick.accept(o == null ? 0 : o.color));
    }

    /** @param defaultName what no color of its own is called, reported as null; "" = not offered */
    static void show(Activity activity, AppTheme.Palette palette, String title,
                     List<CalendarDataRepository.EventColorOption> colors, int currentColor, String defaultName,
                     Consumer<CalendarDataRepository.EventColorOption> onPick) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 16);
        box.setPadding(side, dp(activity, 4), side, dp(activity, 8));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(title)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        Consumer<CalendarDataRepository.EventColorOption> pick = color -> {
            dialog.dismiss();
            onPick.accept(color);
        };

        if (!defaultName.isEmpty()) {
            TextView original = CalendarDialogs.makeChipButton(activity,
                    currentColor == 0 ? "✓ " + defaultName : defaultName, palette.textPrimary, palette.chipBg, 14.5f);
            original.setSelected(currentColor == 0);
            original.setOnClickListener(v -> pick.accept(null));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46));
            lp.topMargin = dp(activity, 8);
            box.addView(original, lp);
        }
        List<CalendarDataRepository.EventColorOption> golds = new ArrayList<>();
        List<CalendarDataRepository.EventColorOption> partners = new ArrayList<>();
        List<CalendarDataRepository.EventColorOption> neutrals = new ArrayList<>();
        List<CalendarDataRepository.EventColorOption> others = new ArrayList<>();
        for (CalendarDataRepository.EventColorOption o : colors) {
            int group = FrostedColor.group(o.color);
            (group == 0 ? golds : group == 1 ? partners : group == 2 ? neutrals : others).add(o);
        }
        addGroup(activity, palette, box, "金色毛玻璃", golds, currentColor, pick);
        addGroup(activity, palette, box, "和金色很搭的毛玻璃", partners, currentColor, pick);
        addGroup(activity, palette, box, "白色和黑色", neutrals, currentColor, pick);
        addGroup(activity, palette, box, "其他顏色", others, currentColor, pick);
        dialog.show();
    }

    private static void addGroup(Activity activity, AppTheme.Palette palette, LinearLayout box, String name,
                                 List<CalendarDataRepository.EventColorOption> colors, int current,
                                 Consumer<CalendarDataRepository.EventColorOption> pick) {
        TextView head = new TextView(activity);
        head.setText(name);
        head.setTextSize(13f);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.setTextColor(palette.textSecondary);
        head.setPadding(dp(activity, 4), dp(activity, 14), 0, dp(activity, 2));
        box.addView(head);
        LinearLayout row = null;
        for (int i = 0; i < colors.size() || i % COLUMNS != 0; i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(activity);
                box.addView(row);
            }
            row.addView(i < colors.size() ? patch(activity, palette, colors.get(i), current, pick) : new View(activity),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
    }

    private static View patch(Activity activity, AppTheme.Palette palette,
                              CalendarDataRepository.EventColorOption option, int current,
                              Consumer<CalendarDataRepository.EventColorOption> pick) {
        boolean chosen = current != 0 && option.color == (current | 0xFF000000);
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(dp(activity, 4), dp(activity, 6), dp(activity, 4), dp(activity, 6));
        cell.setContentDescription(option.name);
        cell.setSelected(chosen);
        cell.setOnClickListener(v -> pick.accept(option));

        // Black-and-white mode hides colors everywhere else, but nobody can choose one without seeing it.
        TextView patch = new TextView(activity);
        patch.setText(chosen ? "✓" : "");
        patch.setTextSize(18f);
        patch.setTypeface(Typeface.DEFAULT_BOLD);
        patch.setGravity(Gravity.CENTER);
        patch.setTextColor(AppTheme.textColorOnPill(option.color));
        GradientDrawable look = CalendarDialogs.roundedBg(palette.isMonochrome ? option.color
                : AppTheme.displayEventColor(option.color, palette), dp(activity, 12));
        if (chosen) look.setStroke(dp(activity, 3), palette.textPrimary);
        patch.setBackground(look);
        cell.addView(patch, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 44)));

        TextView label = new TextView(activity);
        label.setText(option.name);
        label.setTextSize(12f);
        label.setTextColor(palette.textPrimary);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setPadding(0, dp(activity, 4), 0, 0);
        cell.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return cell;
    }

    private static int dp(Activity activity, int v) {
        return CalendarDialogs.dp(activity, v);
    }
}
