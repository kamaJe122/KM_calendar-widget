package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 側邊欄 → 計時器: start several countdowns side by side. */
final class CountdownDialog {

    private static final int[] MINUTES = {3, 5, 8, 10, 15, 20, 30, 45, 60};

    private CountdownDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 6));

        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] draw = new Runnable[1];

        EditText name = new EditText(activity);
        name.setHint("名稱，例如：燉飯");
        name.setSingleLine(true);
        name.setTextColor(palette.textPrimary);
        name.setHintTextColor(palette.textSecondary);
        EditText custom = new EditText(activity);
        custom.setHint("幾分鐘");
        custom.setInputType(InputType.TYPE_CLASS_NUMBER);
        custom.setTextColor(palette.textPrimary);
        custom.setHintTextColor(palette.textSecondary);
        java.util.function.IntConsumer begin = minutes -> {
            if (minutes <= 0 || minutes > 24 * 60) return;
            String n = name.getText().toString().trim();
            CountdownTimers.start(activity, n.isEmpty() ? minutes + " 分鐘計時" : n, minutes);
            name.setText("");
            custom.setText("");
            EventAlarmManager.ensurePermissions(activity);
            draw[0].run();
        };
        String[] labels = new String[MINUTES.length];
        for (int i = 0; i < MINUTES.length; i++) labels[i] = MINUTES[i] + " 分";
        box.addView(name);
        box.addView(FlowRow.choices(activity, palette, Arrays.asList(labels), i -> false,
                i -> begin.accept(MINUTES[i])), RepeatDialog.margins(activity, 6));
        LinearLayout customRow = new LinearLayout(activity);
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        customRow.addView(custom, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView go = CalendarDialogs.makeChipButton(activity, "開始", palette.todayText, palette.todayFill, 14f);
        go.setOnClickListener(v -> {
            try {
                begin.accept(Integer.parseInt(custom.getText().toString().trim()));
            } catch (NumberFormatException ignored) {
            }
        });
        customRow.addView(go, new LinearLayout.LayoutParams(
                CalendarDialogs.dp(activity, 76), CalendarDialogs.dp(activity, 40)));
        box.addView(customRow, RepeatDialog.margins(activity, 4));
        box.addView(list, RepeatDialog.margins(activity, 10));

        final Handler tick = new Handler(Looper.getMainLooper());
        final List<Runnable> clocks = new ArrayList<>();
        final Runnable[] everySecond = new Runnable[1];
        everySecond[0] = () -> {
            for (Runnable r : new ArrayList<>(clocks)) r.run();
            if (!clocks.isEmpty()) tick.postDelayed(everySecond[0], 1000L);
        };
        draw[0] = () -> {
            tick.removeCallbacks(everySecond[0]);
            clocks.clear();
            List<CountdownTimers.Timer> timers = CountdownTimers.load(activity);
            list.removeAllViews();
            for (CountdownTimers.Timer t : timers) {
                long left = t.endsAt - System.currentTimeMillis();
                boolean on = t.endsAt > 0L && left > 0L;
                LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                TextView label = RepeatDialog.text(activity, palette, 16f, true);
                label.setText(t.name + "\n" + (on ? clock(left) : t.minutes + " 分鐘"));
                if (on) {
                    clocks.add(() -> {
                        long rest = t.endsAt - System.currentTimeMillis();
                        if (rest <= 0L) draw[0].run();
                        else label.setText(t.name + "\n" + clock(rest));
                    });
                }
                row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView toggle = CalendarDialogs.makeChipButton(activity, on ? "停止" : "再計一次",
                        palette.textPrimary, palette.chipBg, 13.5f);
                toggle.setOnClickListener(v -> {
                    if (on) CountdownTimers.stop(activity, t.id);
                    else CountdownTimers.restart(activity, t.id);
                    draw[0].run();
                });
                row.addView(toggle, new LinearLayout.LayoutParams(
                        CalendarDialogs.dp(activity, 84), CalendarDialogs.dp(activity, 40)));
                TextView remove = CalendarDialogs.makeChipButton(activity, "✕",
                        palette.textSecondary, 0, 15f);
                remove.setContentDescription("刪除「" + t.name + "」");
                remove.setOnClickListener(v -> {
                    CountdownTimers.remove(activity, t.id);
                    draw[0].run();
                });
                row.addView(remove, new LinearLayout.LayoutParams(
                        CalendarDialogs.dp(activity, 44), CalendarDialogs.dp(activity, 44)));
                list.addView(row, RepeatDialog.margins(activity, 8));
            }
            if (!clocks.isEmpty()) tick.postDelayed(everySecond[0], 1000L);
        };
        draw[0].run();

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("計時器（可以同時跑好幾個）")
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .create();
        dialog.setOnDismissListener(d -> tick.removeCallbacks(everySecond[0]));
        dialog.show();
    }

    static String clock(long millis) {
        long s = (millis + 999L) / 1000L;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }
}
