package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 車程時間: from where, by what, and when to remind. Only the usual way of getting there is looked up by itself, the
 * others when they are tapped, because a free key may not ask much in one day.
 */
final class TravelDialog {

    /** An event that ends at most this long before is where the user comes from. */
    private static final long COMES_FROM_THERE_MS = 2L * 3_600_000L;
    private static final int HOME = 0;
    private static final int BEFORE = 1;
    private static final int OTHER = 2;
    /** After the modes of {@link Routes#MODES}: the user fills in the minutes. */
    private static final int OWN = Routes.MODES.length;
    private static final int[] ICONS = {LineIconView.CAR, LineIconView.SCOOTER, LineIconView.TRANSIT,
            LineIconView.WALK, LineIconView.PENCIL};
    private static final int[] OWN_MINUTES = {5, 15, 30, 60, 90, 120};
    private static final String[] OWN_LABELS = {"5 分", "15 分", "30 分", "1 時", "1.5 時", "2 時"};
    private static final int[] EARLY = {0, 5, 10, 15, 30, 60};

    private final Activity activity;
    private final AppTheme.Palette palette;
    private final TravelTime current;
    /** Where the event is, as Google Maps understands it. */
    private final String to;
    private final long startMillis;
    private final CalendarEvent except;
    private final int color;
    private final ZoneId zone = ZoneId.systemDefault();
    /** Google Maps can be asked about this place. */
    private final boolean maps;
    private final boolean onMap;

    private boolean on;
    private int source = HOME;
    /** What the user wants; {@link #mode()} tells what is possible. */
    private int wanted;
    private int own;
    private final List<Integer> early = new ArrayList<>();
    private boolean sourcePicked;
    private String home;
    /** Address and title of the event before this one, or "". */
    private String before = "";
    private String beforeTitle = "";
    private final MapsMcp.Way[] ways = new MapsMcp.Way[OWN];
    private final boolean[] waiting = new boolean[OWN];
    /** Why a way was not found, or null. */
    private final String[] problems = new String[OWN];
    /** Goes up when answers that are still on their way do not count any more. */
    private int asked;
    /** When the user would leave according to the question that was asked; 0 for now. */
    private final long[] askedLeave = new long[OWN];

    private AlertDialog dialog;
    private final LinearLayout root;
    private final TextView offNote;
    private final LinearLayout onBox;
    private final LinearLayout[] places = new LinearLayout[3];
    private final TextView[] placeNotes = new TextView[3];
    private final LinearLayout typeRow;
    private final EditText typed;
    private final LinearLayout[] rows = new LinearLayout[OWN + 1];
    private final LineIconView[] rowIcons = new LineIconView[OWN + 1];
    private final TextView[] rowNames = new TextView[OWN + 1];
    private final TextView[] rowWays = new TextView[OWN + 1];
    private final TextView[] rowMinutes = new TextView[OWN + 1];
    private final LineIconView[] rowChecks = new LineIconView[OWN + 1];
    private final LinearLayout ownBox;
    private final TextView[] ownChips = new TextView[OWN_MINUTES.length];
    private final TextView note;
    /** Other ways to find out how long it takes. */
    private final FlowRow help;
    private final List<Integer> earlyChoices = new ArrayList<>();
    private final List<TextView> earlyChips = new ArrayList<>();
    private final Times times;

    /**
     * @param place        what the event has as its place
     * @param mapTarget    the same, or something more exact
     * @param startMillis  when the event begins
     * @param except       the event that is edited, or null for a new one
     * @param notionColumn where the minutes are written to as well, or ""
     * @param color        the event's color
     */
    static void show(Activity activity, AppTheme.Palette palette, TravelTime current, String place, String mapTarget,
                     long startMillis, CalendarEvent except, String notionColumn, int color,
                     Consumer<TravelTime> onPicked) {
        new TravelDialog(activity, palette, current, place, mapTarget, startMillis, except, notionColumn, color)
                .open(onPicked);
    }

    private TravelDialog(Activity activity, AppTheme.Palette palette, TravelTime current, String place,
                         String mapTarget, long startMillis, CalendarEvent except, String notionColumn, int color) {
        this.activity = activity;
        this.palette = palette;
        this.current = current;
        to = mapTarget.isEmpty() ? place : mapTarget;
        this.startMillis = startMillis;
        this.except = except;
        this.color = AppTheme.displayEventColor(color, palette);
        onMap = !place.trim().isEmpty() && MapLinks.opensMap(place);
        maps = onMap && GoogleMaps.isReady(activity);
        home = GoogleMaps.home(activity);

        boolean set = current != null && current.travel > 0;
        int last = TravelTime.lastTimeTo(activity, place);
        on = current == null || set;
        own = set ? current.travel : last > 0 ? last : 30;
        wanted = !set ? Routes.mode(activity) : current.isLookedUp() ? current.mode : OWN;
        for (int m : set ? current.early : TravelTime.usualReminders(activity)) early.add(m);
        if (set && current.isLookedUp()) {
            sourcePicked = true;
            source = current.from.equals(home) ? HOME : OTHER;
        }

        root = column();
        root.setFocusableInTouchMode(true); // so that no keyboard opens by itself
        int side = dp(20);

        // ---- Title and switch
        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(side, dp(14), side, dp(4));
        TextView title = text(21f, palette.textPrimary, false);
        title.setText("車程時間");
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch onSwitch = new Switch(activity);
        onSwitch.setContentDescription("車程時間");
        onSwitch.setMinHeight(dp(44));
        onSwitch.setChecked(on);
        tint(onSwitch);
        onSwitch.setOnCheckedChangeListener((b, checked) -> {
            on = checked;
            tint(onSwitch);
            if (on && !foundAny()) look();
            draw();
        });
        head.addView(onSwitch);
        root.addView(head);

        LinearLayout body = column();
        body.setPadding(side, 0, side, dp(12));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        offNote = text(15f, palette.textSecondary, false);
        offNote.setText("關閉：行事曆上不顯示車程，也不提醒出門。");
        body.addView(offNote, margins(10));
        onBox = column();
        body.addView(onBox);

        // ---- From where
        TextView fromLabel = label("從哪裡出發");
        onBox.addView(fromLabel, margins(6));
        LinearLayout placeRow = new LinearLayout(activity);
        String[] names = {"平常的出發地", "上一個行程", "其他地點"};
        for (int i = 0; i < 3; i++) {
            final int which = i;
            places[i] = column();
            places[i].setGravity(Gravity.CENTER_VERTICAL);
            places[i].setPadding(dp(8), dp(6), dp(6), dp(6));
            places[i].setMinimumHeight(dp(54));
            TextView name = text(14f, palette.textPrimary, true);
            name.setText(names[i]);
            oneLine(name, 8);
            places[i].addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(20)));
            placeNotes[i] = text(12.5f, palette.textSecondary, false);
            placeNotes[i].setSingleLine(true);
            placeNotes[i].setEllipsize(TextUtils.TruncateAt.END);
            places[i].addView(placeNotes[i]);
            places[i].setOnClickListener(v -> pickSource(which));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) lp.setMarginStart(dp(6));
            placeRow.addView(places[i], lp);
        }
        onBox.addView(placeRow, margins(6));

        typeRow = new LinearLayout(activity);
        typeRow.setGravity(Gravity.CENTER_VERTICAL);
        typed = new EditText(activity);
        typed.setTextSize(16f);
        typed.setTextColor(palette.textPrimary);
        typed.setHintTextColor(palette.textDim);
        typed.setHint("地址或地名");
        typed.setSingleLine(true);
        typed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        typed.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        GradientDrawable frame = CalendarDialogs.roundedBg(palette.bgCell, dp(12));
        frame.setStroke(dp(1), palette.textDim);
        typed.setBackground(frame);
        typed.setPadding(dp(12), 0, dp(12), 0);
        if (source == OTHER) typed.setText(current.from);
        typed.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (source == BEFORE) return;
                forget(); // what was found belongs to another place
                draw();
            }
        });
        typed.setOnEditorActionListener((v, action, e) -> {
            look();
            return false;
        });
        typeRow.addView(typed, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView ask = CalendarDialogs.makeChipButton(activity, "查車程", palette.todayText, palette.todayFill, 14f);
        ask.setPadding(dp(14), 0, dp(14), 0);
        ask.setOnClickListener(v -> look());
        LinearLayout.LayoutParams askLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        askLp.setMarginStart(dp(6));
        typeRow.addView(ask, askLp);
        onBox.addView(typeRow, margins(6));

        // ---- How
        onBox.addView(label("怎麼去"), margins(12));
        for (int i = 0; i <= OWN; i++) onBox.addView(modeRow(i), margins(i == 0 ? 4 : 0));
        ownBox = column();
        LinearLayout chips = new LinearLayout(activity);
        for (int i = 0; i < OWN_MINUTES.length; i++) {
            final int m = OWN_MINUTES[i];
            ownChips[i] = chip(OWN_LABELS[i], 13f, () -> own = m);
            oneLine(ownChips[i], 9);
            chips.addView(ownChips[i], share(i));
        }
        ownBox.addView(chips);
        LinearLayout stepper = new LinearLayout(activity);
        stepper.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        TextView stepNote = text(12.5f, palette.textSecondary, false);
        stepNote.setText("一次加減 5 分");
        stepper.addView(stepNote);
        RepeatDialog.addStepper(stepper, palette, () -> {
            own = Math.max(5, own - 5);
            draw();
        }, () -> {
            own = Math.min(TravelTime.MAX, own + 5);
            draw();
        }, "車程");
        ownBox.addView(stepper, margins(6));
        onBox.addView(ownBox, margins(6));

        note = text(12f, palette.textSecondary, false);
        note.setPadding(dp(12), 0, dp(12), 0);
        onBox.addView(note, margins(4));
        help = helpButtons();
        onBox.addView(help, margins(8));

        // ---- When to remind
        onBox.addView(label("什麼時候提醒我（最多選兩個）"), margins(14));
        for (int m : EARLY) earlyChoices.add(m);
        for (int m : early) if (!earlyChoices.contains(m)) earlyChoices.add(m);
        Collections.sort(earlyChoices);
        LinearLayout line = null;
        for (int i = 0; i < earlyChoices.size(); i++) {
            if (i % 3 == 0) {
                line = new LinearLayout(activity);
                onBox.addView(line, margins(6));
            }
            final Integer m = earlyChoices.get(i);
            TextView chip = chip(m == 0 ? "出發時" : "提早 " + TravelTime.minutes(m), 13.5f, () -> {
                if (early.remove(m)) return;
                early.add(m);
                if (early.size() > TravelTime.MAX_REMINDERS) early.remove(0);
            });
            oneLine(chip, 9);
            earlyChips.add(chip);
            line.addView(chip, share(i % 3));
        }
        for (int i = earlyChoices.size(); i % 3 != 0; i++) line.addView(new View(activity), share(i % 3));

        if (!notionColumn.isEmpty()) {
            TextView notion = text(12f, palette.textSecondary, false);
            notion.setText("分鐘也會寫進 Notion 的「" + notionColumn + "」欄位。");
            onBox.addView(notion, margins(10));
        }

        times = new Times();
        root.addView(times);
        for (View v : new View[]{fromLabel, placeRow}) v.setVisibility(maps ? View.VISIBLE : View.GONE);
        draw();
    }

    // ---- Parts

    private int dp(float v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams margins(int top) {
        return RepeatDialog.margins(activity, top);
    }

    private LinearLayout.LayoutParams share(int index) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        if (index > 0) lp.setMarginStart(dp(6));
        return lp;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(activity);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(float size, int color, boolean strong) {
        TextView t = new TextView(activity);
        t.setTextSize(size);
        t.setTextColor(color);
        if (strong) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    private TextView label(String s) {
        TextView t = text(13f, palette.textSecondary, true);
        t.setText(s);
        return t;
    }

    /** Smaller letters rather than half a word, when the phone's letters are large. */
    private static void oneLine(TextView t, int smallestSp) {
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(smallestSp, Math.max(smallestSp + 1,
                Math.round(t.getTextSize() / t.getResources().getDisplayMetrics().scaledDensity)), 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
    }

    private TextView chip(String s, float size, Runnable pick) {
        TextView t = CalendarDialogs.makeChipButton(activity, s, palette.textPrimary, palette.chipBg, size);
        t.setSingleLine(false); // letters only shrink without it
        t.setPadding(dp(2), 0, dp(2), 0);
        t.setOnClickListener(v -> {
            pick.run();
            draw();
        });
        return t;
    }

    private void paint(TextView chip, boolean picked) {
        chip.setSelected(picked);
        chip.setTextColor(picked ? palette.todayText : palette.textPrimary);
        chip.setBackground(CalendarDialogs.roundedBg(picked ? palette.todayFill : palette.chipBg, dp(12)));
    }

    private void tint(Switch s) {
        s.setThumbTintList(ColorStateList.valueOf(s.isChecked() ? palette.selectedStroke : palette.textDim));
        s.setTrackTintList(ColorStateList.valueOf(AppTheme.blend(palette.textDim, palette.bgCell, 0.45f)));
    }

    private int softFill() {
        return AppTheme.blend(palette.todayFill, palette.bgCell, palette.isDark ? 0.2f : 0.11f);
    }

    private LinearLayout modeRow(int i) {
        LinearLayout row = new LinearLayout(activity);
        rows[i] = row;
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), 0, dp(10), 0);
        row.setMinimumHeight(dp(44));
        rowIcons[i] = new LineIconView(activity, ICONS[i], palette.textSecondary);
        row.addView(rowIcons[i], new LinearLayout.LayoutParams(dp(22), dp(22)));
        rowNames[i] = text(15.5f, palette.textPrimary, false);
        rowNames[i].setText(i == OWN ? "自己填" : Routes.MODE_NAMES[i]);
        rowNames[i].setPadding(dp(12), 0, dp(6), 0);
        rowNames[i].setMaxLines(1);
        row.addView(rowNames[i]);
        // Gets what is left: on a narrow screen it is the kilometers that are cut off.
        rowWays[i] = text(12.5f, palette.textSecondary, false);
        rowWays[i].setGravity(Gravity.END);
        rowWays[i].setMaxLines(1);
        rowWays[i].setEllipsize(TextUtils.TruncateAt.END);
        row.addView(rowWays[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowMinutes[i] = text(15f, palette.textPrimary, false);
        rowMinutes[i].setGravity(Gravity.END);
        rowMinutes[i].setMinWidth(dp(70));
        rowMinutes[i].setPadding(dp(8), 0, 0, 0);
        rowMinutes[i].setMaxLines(1);
        row.addView(rowMinutes[i]);
        rowChecks[i] = new LineIconView(activity, LineIconView.CHECK, palette.selectedStroke, 0.86f).bold();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(18), dp(18));
        lp.setMarginStart(dp(10));
        row.addView(rowChecks[i], lp);
        row.setOnClickListener(v -> {
            wanted = i;
            if (i < OWN && minutesOf(i) == 0 && !waiting[i]) look(i);
            draw();
        });
        if (i < OWN && !maps) row.setVisibility(View.GONE);
        return row;
    }

    /** Look at the map oneself, or get a key. */
    private FlowRow helpButtons() {
        FlowRow both = new FlowRow(activity);
        String[] names = maps ? new String[]{"用 Google 地圖看要多久"}
                : new String[]{"用 Google 地圖看要多久", "自動查車程…"};
        for (int i = 0; i < names.length; i++) {
            TextView b = CalendarDialogs.makeChipButton(activity, names[i], palette.textPrimary, palette.chipBg, 14f);
            b.setPadding(dp(14), 0, dp(14), 0);
            b.setMinHeight(dp(42));
            b.setOnClickListener(i == 0 ? v -> Routes.open(activity, Collections.singletonList(to), false)
                    : v -> new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("自動查車程")
                    .setMessage("在設定貼上 Google 地圖金鑰（免費、不用信用卡），這裡就會自動查你常用的走法要多久，"
                            + "其他走法點一下就查，出門前還會再看一次路況。\n\n正在編輯的行程會留著，設定好再回來就可以。")
                    .setPositiveButton("去設定", (d, w) -> activity.startActivity(
                            new Intent(activity, WidgetConfigActivity.class).putExtra(
                                    WidgetConfigActivity.EXTRA_INITIAL_TAB, WidgetConfigActivity.TAB_SYNC_UPDATE)))
                    .setNegativeButton("先不用", null)
                    .show());
            both.addView(b);
        }
        return both;
    }

    // ---- What is chosen

    private String origin() {
        return source == BEFORE ? before
                : source == HOME && !home.isEmpty() ? home : typed.getText().toString().trim();
    }

    /** 0 while nobody knows. */
    private int minutesOf(int mode) {
        if (mode == OWN) return own;
        if (ways[mode] != null) return ways[mode].minutes();
        return current != null && current.isLookedUp() && current.mode == mode && current.from.equals(origin())
                ? current.travel : 0;
    }

    private boolean foundAny() {
        return Arrays.stream(ways).anyMatch(w -> w != null);
    }

    private boolean isWaiting() {
        for (boolean w : waiting) if (w) return true;
        return false;
    }

    /** The mode that counts: the wanted one, unless Google Maps does not know the way. */
    private int mode() {
        if (!maps || wanted == OWN || minutesOf(wanted) > 0 || waiting[wanted]) return maps ? wanted : OWN;
        for (int m = 0; m < OWN; m++) if (minutesOf(m) > 0) return m;
        return isWaiting() || problems[wanted] == null ? wanted : OWN;
    }

    private int[] reminders() {
        return early.stream().mapToInt(Integer::intValue).toArray();
    }

    private TravelTime picked() {
        int mode = mode();
        if (mode != OWN) return new TravelTime(minutesOf(mode), origin(), mode, reminders());
        // Without a key nothing can be looked up again, but what was found before still holds.
        boolean kept = !maps && current != null && own == current.travel;
        return new TravelTime(own, kept ? current.from : "", kept ? current.mode : 0, reminders());
    }

    private void pickSource(int which) {
        if (which == BEFORE && before.isEmpty()) return;
        sourcePicked = true;
        if (source == which) return;
        source = which;
        forget();
        look();
        draw();
        if (typeRow.getVisibility() == View.VISIBLE && typed.getText().length() == 0) {
            typed.requestFocus();
            typed.post(() -> keyboard().showSoftInput(typed, 0));
        }
    }

    private InputMethodManager keyboard() {
        return activity.getSystemService(InputMethodManager.class);
    }

    // ---- Google Maps

    private void open(Consumer<TravelTime> onPicked) {
        dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setView(root)
                .setPositiveButton("完成", (d, w) -> {
                    if (on) {
                        TravelTime t = picked();
                        TravelTime.rememberReminders(activity, t.early);
                        if (t.isLookedUp()) Routes.setMode(activity, t.mode);
                        onPicked.accept(t.equals(current) ? current : t);
                    } else if (current != null) {
                        onPicked.accept(current.travel == 0 ? current : TravelTime.OFF);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
        draw();
        if (!maps) return;
        new Thread(() -> {
            CalendarEvent found = eventBefore();
            activity.runOnUiThread(() -> {
                if (gone()) return;
                if (found != null) {
                    before = found.addressToOpen();
                    beforeTitle = found.title;
                    boolean straight = !sourcePicked && startMillis - end(found) <= COMES_FROM_THERE_MS;
                    if (straight || source == OTHER && current != null && before.equals(current.from)
                            && before.equals(typed.getText().toString())) {
                        source = BEFORE;
                    }
                }
                if (on) look();
                draw();
            });
        }).start();
    }

    private boolean gone() {
        return activity.isDestroyed() || dialog == null || !dialog.isShowing();
    }

    /** The last event with an address that is over before this one begins, on the same day. */
    private CalendarEvent eventBefore() {
        LocalDate day = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate();
        CalendarEvent last = null;
        for (CalendarEvent ev : Routes.stops(activity, day)) {
            if (ev.allDay || end(ev) > startMillis
                    || except != null && RecentEdits.keyOf(ev).equals(RecentEdits.keyOf(except))) continue;
            if (last == null || end(ev) > end(last)) last = ev;
        }
        return last;
    }

    private static long end(CalendarEvent ev) {
        return Math.max(ev.beginMillis, ev.endMillis);
    }

    /** Drops what was found, also what is still on its way. */
    private void forget() {
        asked++;
        Arrays.fill(ways, null);
        Arrays.fill(waiting, false);
        Arrays.fill(problems, null);
    }

    /** Asks only for the way that is wanted; the others wait until they are tapped. */
    private void look() {
        forget();
        look(wanted == OWN ? Routes.mode(activity) : wanted);
    }

    private void look(int m) {
        if (!maps || dialog == null) return;
        final String origin = origin();
        if (origin.isEmpty()) return;
        keyboard().hideSoftInputFromWindow(typed.getWindowToken(), 0); // it would hide what is found
        int guess = current != null && current.travel > 0 ? current.travel : own;
        final int mine = asked;
        final boolean isNewHome = source == HOME && home.isEmpty();
        waiting[m] = true;
        problems[m] = null;
        askedLeave[m] = Math.max(0L, startMillis - guess * 60_000L);
        draw();
        new Thread(() -> {
            MapsMcp.Way way = null;
            String why = null;
            try {
                way = GoogleMaps.recentWay(activity, origin, to, m, startMillis, guess);
            } catch (MapsMcp.Failure e) {
                why = e.getMessage();
            }
            final MapsMcp.Way found = way;
            final String problem = why;
            activity.runOnUiThread(() -> {
                if (gone() || mine != asked) return;
                waiting[m] = false;
                ways[m] = found;
                problems[m] = problem;
                if (found != null && isNewHome && home.isEmpty()) {
                    GoogleMaps.setHome(activity, origin);
                    home = origin;
                }
                draw();
            });
        }).start();
    }

    // ---- Shown

    /** "開車、機車：" and why, for everything that was not found; "" when all is well. */
    private String whatIsWrong() {
        Map<String, String> who = new LinkedHashMap<>();
        for (int m = 0; m < OWN; m++) {
            if (problems[m] != null) who.merge(problems[m], Routes.MODE_NAMES[m], (a, b) -> a + "、" + b);
        }
        List<String> lines = new ArrayList<>();
        who.forEach((why, names) -> lines.add(names + "：" + why));
        return String.join("\n", lines);
    }

    private String noteText() {
        if (!maps) {
            return onMap ? "同一個地址下次會自動帶入。" : "行程有地點時，可以自動查車程。";
        }
        if (isWaiting()) return "正在問 Google 地圖…";
        String wrong = whatIsWrong();
        if (!foundAny()) {
            return !wrong.isEmpty() ? wrong + "\n也可以自己填分鐘。"
                    : source == HOME && home.isEmpty() ? "填一次平常從哪裡出發，之後會自動帶入。"
                    : origin().isEmpty() ? "填好從哪裡出發，再按「查車程」。" : "";
        }
        int mode = mode();
        String by = "Google Maps";
        if (mode < 2 && ways[mode] != null) { // there is no traffic for the others
            by = (askedLeave[mode] > System.currentTimeMillis()
                    ? TravelTime.clock(askedLeave[mode], startMillis, zone) + " 出發的預估路況 · " : "現在的路況 · ") + by;
        }
        return wrong.isEmpty() ? by : by + "\n" + wrong;
    }

    private void draw() {
        offNote.setVisibility(on ? View.GONE : View.VISIBLE);
        onBox.setVisibility(on ? View.VISIBLE : View.GONE);
        times.setVisibility(on ? View.VISIBLE : View.GONE);
        int mode = mode();

        placeNotes[HOME].setText(home.isEmpty() ? "還沒填" : home);
        placeNotes[BEFORE].setText(before.isEmpty() ? "當天沒有" : beforeTitle);
        placeNotes[OTHER].setText("自己輸入");
        for (int i = 0; i < 3; i++) {
            GradientDrawable bg = CalendarDialogs.roundedBg(source == i ? softFill()
                    : AppTheme.blend(palette.chipBg, palette.bgCell, 0.55f), dp(14));
            if (source == i) bg.setStroke(dp(2), palette.todayFill);
            places[i].setBackground(bg);
            places[i].setSelected(source == i);
            places[i].setAlpha(i == BEFORE && before.isEmpty() ? 0.5f : 1f);
        }
        typeRow.setVisibility(maps && (source == OTHER || source == HOME && home.isEmpty()) ? View.VISIBLE : View.GONE);

        for (int i = 0; i <= OWN; i++) {
            boolean picked = mode == i;
            rows[i].setSelected(picked);
            rows[i].setBackground(picked ? CalendarDialogs.roundedBg(softFill(), dp(12)) : null);
            rowIcons[i].look(ICONS[i], picked ? palette.selectedStroke : palette.textSecondary);
            Typeface face = Typeface.create(picked ? "sans-serif-medium" : "sans-serif",
                    picked ? Typeface.BOLD : Typeface.NORMAL);
            rowNames[i].setTypeface(face);
            rowMinutes[i].setTypeface(face);
            rowChecks[i].setVisibility(picked ? View.VISIBLE : View.INVISIBLE);
            int minutes = minutesOf(i);
            boolean known = i == OWN ? picked : minutes > 0;
            rowMinutes[i].setText(known ? TravelTime.minutes(minutes) : i == OWN ? "選分鐘" : waiting[i] ? "…"
                    : problems[i] != null ? "查不到" : origin().isEmpty() ? "－" : "點一下查");
            rowMinutes[i].setTextColor(known ? palette.textPrimary : palette.textSecondary);
            rowWays[i].setText(i < OWN && i != 2 && ways[i] != null && ways[i].meters > 0
                    ? GoogleMaps.kilometers(ways[i].meters) : "");
        }
        ownBox.setVisibility(mode == OWN ? View.VISIBLE : View.GONE);
        for (int i = 0; i < ownChips.length; i++) paint(ownChips[i], OWN_MINUTES[i] == own);
        String said = noteText();
        note.setText(said);
        note.setVisibility(said.isEmpty() ? View.GONE : View.VISIBLE);
        help.setVisibility(onMap && (!maps || !whatIsWrong().isEmpty() && !isWaiting() && !foundAny())
                ? View.VISIBLE : View.GONE);
        for (int i = 0; i < earlyChips.size(); i++) paint(earlyChips.get(i), early.contains(earlyChoices.get(i)));

        times.show(minutesOf(mode), reminders(), isWaiting() ? "正在查車程…" : "還不知道要多久");
        Button done = dialog == null ? null : dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (done != null) {
            done.setEnabled(!on || minutesOf(mode) > 0);
        }
    }

    /** Reminder, leaving and beginning on one line. */
    private final class Times extends View {

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<String> clocks = new ArrayList<>();
        private final List<String> names = new ArrayList<>();
        /** Room for each, as a share of the width. */
        private final List<Float> shares = new ArrayList<>();
        private String unknown = "";
        private final int ink = WayStrip.textColor(color, palette);
        private final int line = WayStrip.readable(color, palette.bgAppBar, palette.textPrimary, 1.8);

        Times() {
            super(activity);
            setBackgroundColor(palette.bgAppBar);
            setPadding(dp(20), dp(12), dp(20), dp(10));
        }

        private float sp(float v) {
            return v * getResources().getDisplayMetrics().scaledDensity;
        }

        /** @param unknown what to say as long as {@code travel} is 0 */
        void show(int travel, int[] reminders, String unknown) {
            this.unknown = unknown;
            clocks.clear();
            names.clear();
            shares.clear();
            if (travel > 0) {
                TravelTime t = new TravelTime(travel, "", 0, reminders);
                long leave = t.leaveAt(startMillis);
                for (int m : t.early) {
                    if (m > 0) add(leave - m * 60_000L, "提醒", 1f);
                }
                boolean atLeaving = t.early.length > 0 && t.early[t.early.length - 1] == 0;
                add(leave, atLeaving ? "提醒＋出發" : "出發", 1.2f);
                add(startMillis, "開始", 0.6f);
            }
            StringBuilder said = new StringBuilder();
            for (int i = 0; i < clocks.size(); i++) said.append(clocks.get(i)).append(' ').append(names.get(i)).append("，");
            setContentDescription(clocks.isEmpty() ? unknown : said);
            invalidate();
        }

        private void add(long at, String name, float share) {
            String clock = TravelTime.clock(at, startMillis, zone);
            int space = clock.indexOf(' ');
            clocks.add(clock.substring(space + 1));
            names.add(space < 0 ? name : "前一天" + name);
            shares.add(share);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), Math.round(getPaddingTop() + getPaddingBottom()
                    + sp(17f) * 1.25f + dp(18) + sp(12.5f) * 1.3f));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            paint.setPathEffect(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette.divider);
            canvas.drawRect(0, 0, getWidth(), dp(1), paint);
            float x = getPaddingLeft();
            float width = getWidth() - getPaddingLeft() - getPaddingRight();
            float all = 0f;
            for (float s : shares) all += s;
            float first = getPaddingTop() + sp(17f);
            float middle = getPaddingTop() + sp(17f) * 1.25f + dp(9);
            float last = middle + dp(9) + sp(12.5f);
            float r = dp(4.5f);
            if (clocks.isEmpty()) {
                paint.setTypeface(Typeface.DEFAULT);
                paint.setTextSize(sp(14f));
                paint.setColor(palette.textSecondary);
                canvas.drawText(unknown, x, middle, paint);
                return;
            }
            for (int i = 0; i < clocks.size(); i++) {
                boolean begin = i == clocks.size() - 1;
                boolean leave = i == clocks.size() - 2;
                float next = x + width * shares.get(i) / all;
                int dot = begin || leave ? line : palette.todayFill;
                paint.setStyle(Paint.Style.STROKE);
                if (!begin) {
                    paint.setColor(leave ? line : AppTheme.blend(palette.todayFill, palette.bgAppBar, 0.55f));
                    paint.setStrokeWidth(leave ? dp(3.5f) : dp(1.6f));
                    paint.setPathEffect(leave ? null : new DashPathEffect(new float[]{dp(4), dp(3)}, 0f));
                    canvas.drawLine(x + 2 * r + dp(1.5f), middle, next - dp(1.5f), middle, paint);
                    paint.setPathEffect(null);
                }
                paint.setColor(dot);
                paint.setStrokeWidth(dp(3));
                if (begin) paint.setStyle(Paint.Style.FILL_AND_STROKE);
                canvas.drawCircle(x + r, middle, r, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                paint.setTextSize(sp(17f));
                paint.setColor(begin ? palette.textPrimary : leave ? ink : palette.selectedStroke);
                canvas.drawText(clocks.get(i), x - dp(1), first, paint);
                paint.setTypeface(Typeface.DEFAULT);
                paint.setTextSize(sp(12.5f));
                paint.setColor(palette.textSecondary);
                canvas.drawText(names.get(i), x - dp(1), last, paint);
                x = next;
            }
        }
    }
}
