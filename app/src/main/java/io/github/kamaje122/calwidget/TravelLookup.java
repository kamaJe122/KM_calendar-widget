package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.Dialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** The part of 出門提醒 that asks Google Maps how long the way takes. */
final class TravelLookup {

    /** An event that ends at most this long before is where the user comes from. */
    private static final long COMES_FROM_THERE_MS = 2L * 3_600_000L;

    final LinearLayout view;
    private final Activity activity;
    private final AppTheme.Palette palette;
    private final String to;
    private final long startMillis;
    private final CalendarEvent except;
    private final IntSupplier guess;
    private final IntConsumer onMinutes;
    private final EditText from;
    private final FlowRow places;
    private final TextView ask;
    private final TextView answer;
    /** Where the minutes that are shown now were looked up from. */
    private String usedFrom;
    private int usedMode;
    /** Where the event before this one is, or "". */
    private String there = "";
    private boolean typed;
    private int asked;
    private Dialog dialog;

    /**
     * @param guess     minutes from leaving to the beginning, as filled in now
     * @param onMinutes takes the minutes that were found
     */
    TravelLookup(Activity activity, AppTheme.Palette palette, TravelTime current, String to, long startMillis,
                 CalendarEvent except, IntSupplier guess, IntConsumer onMinutes) {
        this.activity = activity;
        this.palette = palette;
        this.to = to;
        this.startMillis = startMillis;
        this.except = except;
        this.guess = guess;
        this.onMinutes = onMinutes;
        usedFrom = current == null ? "" : current.from;
        usedMode = usedFrom.isEmpty() ? Routes.mode(activity) : current.mode;
        typed = !usedFrom.isEmpty();

        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        int pad = CalendarDialogs.dp(activity, 12);
        view.setPadding(pad, pad, pad, pad);
        android.graphics.drawable.GradientDrawable frame = CalendarDialogs.roundedBg(0, CalendarDialogs.dp(activity, 12));
        frame.setStroke(CalendarDialogs.dp(activity, 1), palette.divider);
        view.setBackground(frame);

        TextView label = RepeatDialog.text(activity, palette, 13f, false);
        label.setText("從哪裡出發");
        view.addView(label);
        from = new EditText(activity);
        from.setTextSize(15f);
        from.setTextColor(palette.textPrimary);
        from.setHintTextColor(palette.textDim);
        from.setHint("地址或地名");
        from.setSingleLine(true);
        from.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        from.setText(typed ? usedFrom : GoogleMaps.home(activity));
        from.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (from.hasFocus()) typed = true;
            }
        });
        view.addView(from);
        places = new FlowRow(activity);
        places.setVisibility(View.GONE);
        view.addView(places, RepeatDialog.margins(activity, 4));

        view.addView(FlowRow.choices(activity, palette, Arrays.asList(Routes.MODE_NAMES),
                i -> i == Routes.mode(activity), i -> {
                    if (i == Routes.mode(activity)) return;
                    Routes.setMode(activity, i);
                    if (!from().isEmpty()) look();
                }), RepeatDialog.margins(activity, 8));

        LinearLayout line = new LinearLayout(activity);
        line.setGravity(Gravity.CENTER_VERTICAL);
        ask = CalendarDialogs.makeChipButton(activity, "查路程", palette.todayText, palette.todayFill, 14f);
        ask.setPadding(CalendarDialogs.dp(activity, 16), 0, CalendarDialogs.dp(activity, 16), 0);
        ask.setMinHeight(CalendarDialogs.dp(activity, 42));
        ask.setOnClickListener(v -> look());
        line.addView(ask);
        answer = RepeatDialog.text(activity, palette, 13f, false);
        answer.setPadding(CalendarDialogs.dp(activity, 12), 0, 0, 0);
        line.addView(answer, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        view.addView(line, RepeatDialog.margins(activity, 10));
    }

    private String from() {
        return from.getText().toString().trim();
    }

    /** Empty when nothing was looked up, so the minutes are the user's own. */
    String usedFrom() {
        return usedFrom;
    }

    int usedMode() {
        return usedMode;
    }

    /** Finds out where the user comes from and, with {@code now}, looks the way up at once. */
    void start(Dialog dialog, boolean now) {
        this.dialog = dialog;
        new Thread(() -> {
            CalendarEvent before = eventBefore();
            activity.runOnUiThread(() -> {
                if (gone()) return;
                offer(before);
                if (now && !from().isEmpty()) look();
            });
        }).start();
    }

    private boolean gone() {
        return activity.isDestroyed() || dialog == null || !dialog.isShowing();
    }

    private void offer(CalendarEvent before) {
        String home = GoogleMaps.home(activity);
        if (!home.isEmpty()) place("平常的出發地", home);
        if (before == null) return;
        there = before.addressToOpen();
        place("上一個行程：" + before.title, there);
        if (!typed && startMillis - end(before) <= COMES_FROM_THERE_MS) from.setText(there);
    }

    private void place(String label, String address) {
        TextView chip = CalendarDialogs.makeChipButton(activity, label, palette.textPrimary, palette.chipBg, 13f);
        chip.setPadding(CalendarDialogs.dp(activity, 12), 0, CalendarDialogs.dp(activity, 12), 0);
        chip.setMinHeight(CalendarDialogs.dp(activity, 38));
        chip.setMaxWidth(CalendarDialogs.dp(activity, 240));
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setOnClickListener(v -> {
            typed = true;
            from.setText(address);
            look();
        });
        places.addView(chip);
        places.setVisibility(View.VISIBLE);
    }

    /** The last event with an address that is over before this one begins, on the same day. */
    private CalendarEvent eventBefore() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate day = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate();
        List<CalendarEvent> stops = Routes.stops(activity, day);
        CalendarEvent last = null;
        for (CalendarEvent ev : stops) {
            if (ev.allDay || end(ev) > startMillis
                    || except != null && RecentEdits.keyOf(ev).equals(RecentEdits.keyOf(except))) continue;
            if (last == null || end(ev) > end(last)) last = ev;
        }
        return last;
    }

    private static long end(CalendarEvent ev) {
        return Math.max(ev.beginMillis, ev.endMillis);
    }

    private void look() {
        final String origin = from();
        if (origin.isEmpty()) {
            answer.setText("請先填從哪裡出發。");
            from.requestFocus();
            return;
        }
        final int mode = Routes.mode(activity);
        final int minutes = guess.getAsInt();
        final int mine = ++asked;
        ask.setEnabled(false);
        ask.setAlpha(0.5f);
        answer.setText("查詢中…");
        new Thread(() -> {
            MapsMcp.Way way = null;
            String why = "";
            try {
                way = GoogleMaps.way(activity, origin, to, mode, startMillis, minutes);
            } catch (MapsMcp.Failure e) {
                why = e.getMessage();
            }
            final MapsMcp.Way found = way;
            final String problem = why;
            activity.runOnUiThread(() -> {
                if (gone() || mine != asked) return;
                ask.setEnabled(true);
                ask.setAlpha(1f);
                if (found == null) {
                    answer.setText(problem + "\n也可以自己填分鐘。");
                    return;
                }
                usedFrom = origin;
                usedMode = mode;
                boolean isHome = GoogleMaps.home(activity).isEmpty() && !origin.equals(there);
                if (isHome) GoogleMaps.setHome(activity, origin);
                onMinutes.accept(found.minutes());
                answer.setText(describe(found, mode, minutes) + (isHome ? "\n已記住出發地，下次自動帶入。" : ""));
            });
        }).start();
    }

    private String describe(MapsMcp.Way way, int mode, int guess) {
        String text = Routes.MODE_NAMES[mode] + " " + TravelTime.minutes(way.minutes());
        if (way.meters > 0) text += "，" + kilometers(way.meters);
        if (mode < 2) {
            long leave = startMillis - guess * 60_000L;
            if (leave > System.currentTimeMillis()) {
                LocalTime at = Instant.ofEpochMilli(leave).atZone(ZoneId.systemDefault()).toLocalTime();
                text += String.format(Locale.US, "\n%d:%02d 出發的預估路況", at.getHour(), at.getMinute());
            } else {
                text += "\n現在的路況";
            }
        }
        return text + "\nGoogle Maps";
    }

    static String kilometers(int meters) {
        return meters < 1000 ? meters + " 公尺" : String.format(Locale.US, "%.1f 公里", meters / 1000f);
    }
}
