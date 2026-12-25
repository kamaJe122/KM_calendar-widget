package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 後面全部延後: moves an event and the later ones of the same day by the same number of minutes. */
final class DelayRestDialog {

    private static final int[] MINUTES = {10, 15, 30, 45, 60, 90};

    private DelayRestDialog() {
    }

    static void show(Activity activity, CalendarEvent first, AppTheme.Palette palette,
            CalendarDialogs.Callbacks callbacks) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate day = Instant.ofEpochMilli(first.beginMillis).atZone(zone).toLocalDate();
        List<CalendarEvent> movable = new ArrayList<>();
        int locked = 0;
        for (CalendarEvent ev : CalendarDataRepository.loadEventsInRange(
                activity, day, day, AppPrefs.getAppHiddenCalendars(activity))) {
            if (ev.allDay || ev.beginMillis < first.beginMillis || ev.startEpochDay != day.toEpochDay()) continue;
            if (canMove(activity, ev)) movable.add(ev);
            else locked++;
        }

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int side = CalendarDialogs.dp(activity, 22);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, 0);

        final int[] minutes = {30};
        List<CheckBox> rows = new ArrayList<>();
        Runnable label = () -> {
            for (int i = 0; i < rows.size(); i++) {
                CalendarEvent ev = movable.get(i);
                rows.get(i).setText(String.format(Locale.TAIWAN, "%s → %s　%s",
                        CalendarEvent.formatHm(ev.beginMillis, zone),
                        CalendarEvent.formatHm(ev.beginMillis + minutes[0] * 60_000L, zone), ev.title));
            }
        };

        LinearLayout[] lines = {new LinearLayout(activity), new LinearLayout(activity)};
        List<TextView> chips = new ArrayList<>();
        Runnable paint = () -> {
            for (int i = 0; i < chips.size(); i++) {
                boolean on = MINUTES[i] == minutes[0];
                chips.get(i).setTextColor(on ? palette.todayText : palette.textPrimary);
                chips.get(i).setBackground(CalendarDialogs.roundedBg(
                        on ? palette.todayFill : palette.chipBg, CalendarDialogs.dp(activity, 10)));
                chips.get(i).setSelected(on);
            }
        };
        for (int i = 0; i < MINUTES.length; i++) {
            final int m = MINUTES[i];
            TextView chip = CalendarDialogs.makeChipButton(
                    activity, m + " 分", palette.textPrimary, palette.chipBg, 14f);
            chip.setOnClickListener(v -> {
                minutes[0] = m;
                paint.run();
                label.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, CalendarDialogs.dp(activity, 42), 1f);
            lp.setMargins(CalendarDialogs.dp(activity, 3), CalendarDialogs.dp(activity, 3),
                    CalendarDialogs.dp(activity, 3), CalendarDialogs.dp(activity, 3));
            lines[i / 3].addView(chip, lp);
            chips.add(chip);
        }
        paint.run();
        for (LinearLayout line : lines) box.addView(line);

        for (int i = 0; i < movable.size(); i++) {
            CheckBox row = new CheckBox(activity);
            row.setChecked(true);
            row.setTextSize(15f);
            row.setTextColor(palette.textPrimary);
            row.setMinHeight(CalendarDialogs.dp(activity, 46));
            row.setMaxLines(2);
            row.setEllipsize(TextUtils.TruncateAt.END);
            rows.add(row);
            box.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        label.run();
        if (locked > 0) {
            TextView note = new TextView(activity);
            note.setText("另外 " + locked + " 筆在唯讀日曆裡，不能移動。");
            note.setTextSize(13f);
            note.setTextColor(palette.textSecondary);
            box.addView(note);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);

        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("這筆和後面的行程一起延後")
                .setView(scroll)
                .setPositiveButton("延後", (d, w) -> {
                    List<CalendarEvent> chosen = new ArrayList<>();
                    for (int i = 0; i < rows.size(); i++) if (rows.get(i).isChecked()) chosen.add(movable.get(i));
                    if (!chosen.isEmpty()) move(activity, chosen, minutes[0], callbacks);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static boolean canMove(Activity activity, CalendarEvent ev) {
        if (ev.isNotion()) return !TextUtils.isEmpty(ev.notionPageId);
        CalendarDataRepository.SystemEventMeta meta =
                CalendarDataRepository.inspectSystemEvent(activity, ev.eventId);
        return meta != null && meta.writable;
    }

    private static void move(Activity activity, List<CalendarEvent> events, int minutes,
            CalendarDialogs.Callbacks callbacks) {
        ZoneId zone = ZoneId.systemDefault();
        final int[] left = {events.size()};
        List<String> failed = new ArrayList<>();
        Runnable oneDone = () -> {
            if (--left[0] > 0) return;
            EventReminderManager.scheduleAsync(activity);
            callbacks.onEventsMutated();
            int moved = events.size() - failed.size();
            if (failed.isEmpty()) {
                Toast.makeText(activity, "✅ " + moved + " 筆行程已延後 " + minutes + " 分", Toast.LENGTH_SHORT).show();
            } else {
                CalendarDialogs.showError(activity, "有 " + failed.size() + " 筆沒有延後",
                        "已延後 " + moved + " 筆。沒有移動的：\n\n" + TextUtils.join("\n", failed));
            }
        };
        for (CalendarEvent ev : events) {
            ZonedDateTime begin = Instant.ofEpochMilli(ev.beginMillis).atZone(zone).plusMinutes(minutes);
            long length = ev.hasExplicitEnd ? ev.endMillis - ev.beginMillis : 0L;
            ZonedDateTime end = begin.plusNanos(length * 1_000_000L);
            if (ev.isNotion()) {
                CalendarDialogs.moveNotionEvent(activity, ev, false, begin.toLocalDate(), end.toLocalDate(),
                        begin.toInstant().toEpochMilli(), end.toInstant().toEpochMilli(),
                        new NotionManager.MutationCallback() {
                            @Override
                            public void onSuccess() {
                                oneDone.run();
                            }

                            @Override
                            public void onError(String message) {
                                failed.add(ev.title + "：" + message);
                                oneDone.run();
                            }
                        });
            } else {
                CalendarDataRepository.SystemEventMeta meta =
                        CalendarDataRepository.inspectSystemEvent(activity, ev.eventId);
                long id = meta == null ? -1L : CalendarDialogs.moveSystemEvent(activity, ev, meta,
                        CalendarDataRepository.EDIT_SCOPE_SINGLE, false, begin.toLocalDate(), end.toLocalDate(),
                        begin.toInstant().toEpochMilli(), end.toInstant().toEpochMilli());
                if (id < 0L) failed.add(ev.title + "：" + CalendarDataRepository.lastWriteError());
                oneDone.run();
            }
        }
    }
}
