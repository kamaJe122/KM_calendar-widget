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

import java.util.List;
import java.util.function.IntConsumer;

/** Every color a calendar or list can get, as patches to choose from. */
final class ColorPicker {

    private static final int COLUMNS = 4;

    private ColorPicker() {
    }

    /** @param withDefault offers "原本的日曆顏色", reported as color 0. */
    static void show(Activity activity, AppTheme.Palette palette, String title,
                     int currentColor, boolean withDefault, IntConsumer onPick) {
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
        IntConsumer pick = color -> {
            dialog.dismiss();
            onPick.accept(color);
        };

        if (withDefault) {
            TextView original = CalendarDialogs.makeChipButton(activity,
                    currentColor == 0 ? "✓ 原本的日曆顏色" : "原本的日曆顏色", palette.textPrimary, palette.chipBg, 14.5f);
            original.setSelected(currentColor == 0);
            original.setOnClickListener(v -> pick.accept(0));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46));
            lp.topMargin = dp(activity, 8);
            box.addView(original, lp);
        }
        addGroup(activity, palette, box, "金色系", CalendarDataRepository.goldChoices(), currentColor, pick);
        addGroup(activity, palette, box, "和金色很搭", CalendarDataRepository.goldPartnerChoices(), currentColor, pick);
        addGroup(activity, palette, box, "其他顏色", CalendarDataRepository.calendarColorChoices(), currentColor, pick);
        dialog.show();
    }

    private static void addGroup(Activity activity, AppTheme.Palette palette, LinearLayout box, String name,
                                 List<CalendarDataRepository.EventColorOption> colors, int current, IntConsumer pick) {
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
                              CalendarDataRepository.EventColorOption option, int current, IntConsumer pick) {
        boolean chosen = current != 0 && option.color == (current | 0xFF000000);
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(dp(activity, 4), dp(activity, 6), dp(activity, 4), dp(activity, 6));
        cell.setContentDescription(option.name);
        cell.setSelected(chosen);
        cell.setOnClickListener(v -> pick.accept(option.color));

        // Black-and-white mode hides colors everywhere else, but nobody can choose one without seeing it.
        TextView patch = new TextView(activity);
        patch.setText(chosen ? "✓" : "");
        patch.setTextSize(18f);
        patch.setTypeface(Typeface.DEFAULT_BOLD);
        patch.setGravity(Gravity.CENTER);
        patch.setTextColor(AppTheme.textColorOnPill(option.color));
        GradientDrawable look = palette.isMonochrome
                ? CalendarDialogs.roundedBg(option.color, dp(activity, 12))
                : Glass.swatch(option.color, palette, dp(activity, 12));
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
