package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The calendar by voice: a panel that listens, shows what it understood, and saves only after a button is pressed.
 * The sentence stays editable, and every change is understood anew. This class makes new events;
 * {@link VoiceCommandPanel} looks them up, changes and deletes them.
 */
public class VoiceEventActivity extends Activity {

    private static final int REQ_MIC = 1;
    private static final int REQ_CALENDAR = 2;
    private static final int REQ_SYSTEM_VOICE = 3;

    private static final String EXAMPLES = "新增　「明天下午三點到五點在公司開會」\n"
            + "　　　「每週二晚上七點上課，提前一小時提醒」\n"
            + "修改　「把明天的會議改到後天下午四點」\n"
            + "刪除　「刪除週五的聚餐」\n"
            + "查詢　「下週有什麼行程？」";

    private AppTheme.Palette palette;
    private SpeechListener speech;
    /** The moment "tomorrow" is counted from; it stays while the panel is open. */
    LocalDateTime now;
    private SpokenEvents spoken;
    private VoiceCommandPanel command;
    private final Set<Integer> dropped = new HashSet<>();
    private List<CalendarDialogs.TargetDestination> destinations = new ArrayList<>();
    private int dest = -1;
    private boolean destPicked;
    private boolean saving;

    private LinearLayout sheet;
    TextView heading;
    private LinearLayout listening;
    private TextView live;
    private TextView hint;
    private VoiceWaveView wave;
    private TextView micLabel;
    private LinearLayout result;
    EditText input;
    LinearLayout cards;
    private TextView where;
    private TextView whereNote;
    private TextView more;
    private TextView save;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        palette = AppTheme.of(this);
        now = LocalDateTime.now();
        command = new VoiceCommandPanel(this, palette);
        speech = new SpeechListener(this, new SpeechListener.Callbacks() {
            @Override
            public void onPartial(String text) {
                live.setText(text);
                live.setVisibility(View.VISIBLE);
                hint.setVisibility(View.GONE);
            }

            @Override
            public void onLevel(float level) {
                wave.push(level);
            }

            @Override
            public void onText(String text) {
                if (text.trim().isEmpty()) showNotHeard("沒聽到聲音", "再按一次麥克風，或直接打字。");
                else showResult(text.trim());
            }

            @Override
            public void onUnavailable() {
                listenWithSystem();
            }
        });
        build();
        loadDestinations();
        listen();
    }

    @Override
    protected void onStop() {
        if (speech.isListening()) {
            speech.stop(); // never listen in the background
            showNotHeard("已停止聽寫", "再按一次麥克風，或直接打字。");
        }
        super.onStop();
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        command.forget(); // something may have changed meanwhile
        if (command.isOn() && !command.isBusy()) understand();
    }

    @Override
    protected void onDestroy() {
        speech.stop();
        command.close();
        super.onDestroy();
    }

    // ===================== Listening =====================

    private void listen() {
        command.reset();
        input.setEnabled(true);
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            listenWithSystem();
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            showListening();
            speech.start();
        } else {
            showNotHeard("需要麥克風才能聽你說", "請在跳出的視窗按「允許」，或直接打字。");
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        }
    }

    /** Works without the microphone permission, because another app does the listening. */
    private void listenWithSystem() {
        showNotHeard("用說的，或直接打字", "按麥克風開始說。");
        try {
            startActivityForResult(SpeechListener.intent()
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "例如：明天下午三點開會"), REQ_SYSTEM_VOICE);
        } catch (ActivityNotFoundException e) {
            showNotHeard("這支手機沒有語音輸入", "可以直接打字，或先安裝 Google 應用程式。");
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (request == REQ_MIC) {
            if (granted) listen();
            else if (results.length > 0) listenWithSystem();
        } else if (request == REQ_CALENDAR) {
            boolean known = dest >= 0;
            loadDestinations();
            if (command.isOn()) {
                command.forget();
                understand();
                return;
            }
            if (spoken != null) {
                chooseDestination();
                drawCards();
            }
            // Saved at once only where the calendar was already on the screen.
            if (granted && CalendarDataRepository.hasWritePermission(this)) {
                if (known) save();
            } else Toast.makeText(this, "沒有行事曆權限，還不能存到 Google 日曆", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request != REQ_SYSTEM_VOICE) return;
        List<String> heard = data == null ? null : data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (code == RESULT_OK && heard != null && !heard.isEmpty() && !TextUtils.isEmpty(heard.get(0))) {
            showResult(heard.get(0));
        }
    }

    // ===================== What is on the panel =====================

    private void showListening() {
        hideKeyboard();
        heading.setText("請說…");
        live.setText("");
        live.setVisibility(View.GONE);
        hint.setText(EXAMPLES);
        hint.setVisibility(View.VISIBLE);
        wave.reset();
        wave.setVisibility(View.VISIBLE);
        micLabel.setText("說完了");
        listening.setVisibility(View.VISIBLE);
        result.setVisibility(View.GONE);
    }

    private void showNotHeard(String title, String text) {
        heading.setText(title);
        live.setText("");
        live.setVisibility(View.GONE);
        hint.setText(text + "\n\n可以這樣說：\n" + EXAMPLES);
        hint.setVisibility(View.VISIBLE);
        wave.setVisibility(View.GONE);
        micLabel.setText("開始說");
        listening.setVisibility(View.VISIBLE);
        result.setVisibility(View.GONE);
    }

    private void showResult(String text) {
        listening.setVisibility(View.GONE);
        result.setVisibility(View.VISIBLE);
        input.setText(text); // understood through the field's own listener
        input.setSelection(input.length());
    }

    /** Reads the sentence in the field again and draws the cards. */
    void understand() {
        String text = input.getText().toString();
        spoken = SpokenEvents.parse(text, now, LunarCalendarHelper::next);
        dropped.clear();
        boolean found = command.understand(text, now, !spoken.items.isEmpty());
        where.setVisibility(found ? View.GONE : View.VISIBLE);
        if (found) {
            whereNote.setVisibility(View.GONE);
            command.draw();
        } else {
            chooseDestination();
            drawCards();
        }
    }

    /** The calendar that was named, or else the usual one; what was picked by hand stays. */
    private void chooseDestination() {
        if (!destPicked) {
            int named = findDestination(spoken.calendar);
            dest = named >= 0 ? named : usualDestination();
            boolean missing = !spoken.calendar.isEmpty() && named < 0;
            whereNote.setText(missing ? "找不到叫「" + spoken.calendar + "」的日曆，請確認上面這個對不對" : "");
            whereNote.setVisibility(missing ? View.VISIBLE : View.GONE);
        }
    }

    private List<SpokenEvents.Item> kept() {
        List<SpokenEvents.Item> out = new ArrayList<>();
        for (int i = 0; spoken != null && i < spoken.items.size(); i++) {
            if (!dropped.contains(i)) out.add(spoken.items.get(i));
        }
        return out;
    }

    private void drawCards() {
        cards.removeAllViews();
        int count = kept().size();
        heading.setText(count == 0 ? "再補一點" : count == 1 ? "要新增這個行程嗎？" : "要新增這 " + count + " 個行程嗎？");
        if (count == 0) {
            TextView t = RepeatDialog.text(this, palette, 14.5f, false);
            t.setTextColor(AppTheme.warningText(palette));
            t.setText(spoken.problem.isEmpty() ? "沒有要新增的行程" : spoken.problem);
            cards.addView(t, RepeatDialog.margins(this, 4));
        }
        for (int i = 0; i < spoken.items.size(); i++) {
            if (dropped.contains(i)) continue;
            final int index = i;
            cards.addView(card(spoken.items.get(i), count > 1 ? () -> {
                dropped.add(index);
                drawCards();
            } : null), RepeatDialog.margins(this, 8));
        }
        where.setText(dest < 0 ? "還沒有可以存的日曆"
                : "存到：" + AppTheme.plainLabel(destinations.get(dest).collapsedLabel) + " ▾");
        showButtons(count == 0 ? "自己填" : count == 1 ? "更多設定" : "",
                count == 0 ? "" : count == 1 ? "新增" : "新增 " + count + " 筆");
    }

    /** An empty label takes the button away. */
    void showButtons(String second, String main) {
        more.setText(second);
        more.setVisibility(second.isEmpty() ? View.GONE : View.VISIBLE);
        save.setText(main);
        save.setVisibility(main.isEmpty() ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams moreLp = (LinearLayout.LayoutParams) more.getLayoutParams();
        moreLp.setMarginEnd(main.isEmpty() ? 0 : dp(10));
        more.setLayoutParams(moreLp); // set again, or the new margin is not used
    }

    void setBusy(boolean busy, String label) {
        if (busy) {
            hideKeyboard();
            save.setText(label);
        }
        save.setEnabled(!busy);
        input.setEnabled(!busy);
    }

    private View card(SpokenEvents.Item it, Runnable drop) {
        LinearLayout row = new LinearLayout(this);
        row.setBackground(CalendarDialogs.roundedBg(palette.isDark ? palette.bgCanvas : palette.bgCellOutsideMonth, dp(14)));
        row.setClipToOutline(true);
        View stripe = new View(this);
        stripe.setBackground(CalendarDialogs.roundedBg(AppTheme.displayEventColor(
                dest < 0 ? palette.todayFill : destinations.get(dest).color, palette), 0));
        row.addView(stripe, new LinearLayout.LayoutParams(dp(5), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(13), dp(11), dp(10), dp(12));
        TextView title = RepeatDialog.text(this, palette, 17f, true);
        title.setText(it.title.isEmpty() ? "還沒說要做什麼" : it.title);
        if (it.title.isEmpty()) title.setTextColor(AppTheme.warningText(palette));
        LinearLayout head = new LinearLayout(this);
        head.setBaselineAligned(false);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (drop != null) {
            TextView x = CalendarDialogs.makeChipButton(this, "✕", palette.textSecondary, 0, 16f);
            x.setContentDescription("不要新增「" + title.getText() + "」");
            x.setOnClickListener(v -> drop.run());
            LinearLayout.LayoutParams xLp = new LinearLayout.LayoutParams(dp(44), dp(40));
            xLp.setMargins(0, -dp(8), -dp(8), -dp(8));
            head.addView(x, xLp);
        }
        col.addView(head);
        TextView time = RepeatDialog.text(this, palette, 15f, true);
        time.setTypeface(android.graphics.Typeface.DEFAULT);
        time.setText(when(it.start, it.end, it.allDay));
        col.addView(time, RepeatDialog.margins(this, 3));
        if (it.repeat.freq != Repeat.NONE) {
            addLine(col, LineIconView.REPEAT, it.repeat.describe(it.start.toLocalDate(), it.allDay, ZoneId.systemDefault()));
        }
        if (!it.location.isEmpty()) addLine(col, LineIconView.PIN, it.location);
        List<String> bells = new ArrayList<>();
        for (int m : reminders(it)) bells.add(CalendarDialogs.formatReminder(m));
        addLine(col, LineIconView.BELL, bells.isEmpty() ? "不提醒" : String.join("、", bells));
        if (!it.description.isEmpty()) addLine(col, LineIconView.NOTE, it.description);
        if (!it.note.isEmpty()) {
            TextView note = RepeatDialog.text(this, palette, 13f, false);
            note.setTextColor(AppTheme.warningText(palette));
            note.setText("※ " + it.note);
            col.addView(note, RepeatDialog.margins(this, 6));
        }
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    TextView addLine(LinearLayout col, int icon, String text) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(new LineIconView(this, icon, palette.textSecondary), new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = RepeatDialog.text(this, palette, 14f, false);
        t.setText(text);
        t.setPadding(dp(7), 0, 0, 0);
        line.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(line, RepeatDialog.margins(this, 5));
        return t;
    }

    /** 明天 12/27（週日）15:00 – 17:00（2 小時） */
    String when(LocalDateTime start, LocalDateTime end, boolean allDay) {
        LocalDate a = start.toLocalDate();
        LocalDate b = end.toLocalDate();
        if (allDay) {
            return a.equals(b) ? day(a) + " 全天"
                    : day(a) + " – " + day(b) + " 共 " + (ChronoUnit.DAYS.between(a, b) + 1) + " 天";
        }
        if (!end.isAfter(start)) return day(a) + " " + clock(start);
        String from = day(a) + " " + clock(start) + " – ";
        long min = ChronoUnit.MINUTES.between(start, end);
        String length = (min >= 60 ? min / 60 + " 小時" : "") + (min % 60 == 0 ? "" : (min >= 60 ? " " : "") + min % 60 + " 分");
        boolean sameNight = a.equals(b) || end.equals(b.atStartOfDay()) && b.equals(a.plusDays(1));
        return sameNight ? from + (a.equals(b) ? clock(end) : "24:00") + "（" + length + "）"
                : from + day(b) + " " + clock(end);
    }

    private String day(LocalDate d) {
        long away = ChronoUnit.DAYS.between(now.toLocalDate(), d);
        String near = away == 0 ? "今天 " : away == 1 ? "明天 " : away == 2 ? "後天 " : "";
        return near + (d.getYear() == now.getYear() ? "" : d.getYear() + "/") + d.getMonthValue() + "/" + d.getDayOfMonth()
                + "（" + Repeat.weekday(d.getDayOfWeek().getValue()) + "）";
    }

    private static String clock(LocalDateTime t) {
        return String.format(Locale.US, "%d:%02d", t.getHour(), t.getMinute());
    }

    // ===================== Where it goes =====================

    void askForCalendar() {
        requestPermissions(new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR}, REQ_CALENDAR);
    }

    private void loadDestinations() {
        String key = dest >= 0 && destPicked ? destinations.get(dest).orderKey : "";
        destinations = CalendarDialogs.loadCreateDestinations(this);
        CalendarDialogs.removeUnlistedDestinations(this, destinations, key);
        dest = CalendarDialogs.indexOfDestination(destinations, key);
        destPicked = dest >= 0;
        if (dest < 0) dest = usualDestination();
    }

    private int usualDestination() {
        return destinations.isEmpty() ? -1 : Math.max(0, CalendarDialogs.indexOfDestination(
                destinations, AppPrefs.getDefaultCreateCalendar(this)));
    }

    /** The calendar with that name, or the closest one that has it in its name; -1 when there is none. */
    private int findDestination(String name) {
        String want = plain(name);
        if (want.isEmpty()) return -1;
        int found = -1;
        for (int i = 0; i < destinations.size(); i++) {
            String have = plain(AppTheme.plainLabel(destinations.get(i).dropdownTitle));
            if (have.equals(want)) return i;
            if (found < 0 && (have.contains(want) || have.length() > 1 && want.contains(have))) found = i;
        }
        return found;
    }

    private static String plain(String name) {
        return SpokenEvents.normalize(name).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "").replaceAll("(?<=.)(?:行事曆|日曆|資料庫)$", "");
    }

    private void pickDestination() {
        if (destinations.isEmpty()) {
            askForCalendar();
            return;
        }
        String[] labels = new String[destinations.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = AppTheme.plainLabel(destinations.get(i).collapsedLabel);
        new AlertDialog.Builder(this, AppTheme.dialogTheme(this))
                .setTitle("存到哪個日曆")
                .setSingleChoiceItems(labels, dest, (d, i) -> {
                    dest = i;
                    destPicked = true;
                    whereNote.setVisibility(View.GONE);
                    drawCards();
                    d.dismiss();
                })
                .show();
    }

    // ===================== Saving =====================

    /** What was said, or else the same reminder a new event gets in the editor. */
    private List<Integer> reminders(SpokenEvents.Item it) {
        if (it.reminders != null) return it.reminders;
        List<Integer> out = new ArrayList<>();
        int usual = dest >= 0 && destinations.get(dest).isNotion
                ? AppPrefs.getNotionDefaultReminderMinutes(this) : CalendarDialogs.DEFAULT_REMINDER;
        if (usual >= 0) out.add(usual);
        return out;
    }

    private void save() {
        if (saving) return;
        List<SpokenEvents.Item> items = kept();
        if (items.isEmpty()) return;
        for (SpokenEvents.Item it : items) {
            if (it.title.isEmpty()) {
                Toast.makeText(this, "還沒說要做什麼，請在上面補上", Toast.LENGTH_SHORT).show();
                input.requestFocus();
                getSystemService(InputMethodManager.class).showSoftInput(input, 0);
                return;
            }
        }
        if (dest < 0 || !destinations.get(dest).isNotion && !CalendarDataRepository.hasWritePermission(this)) {
            askForCalendar();
            return;
        }
        final CalendarDialogs.TargetDestination target = destinations.get(dest);
        // Notion has no repeating events: every date becomes a page, so there has to be a last one.
        for (SpokenEvents.Item it : items) {
            if (!target.isNotion || it.repeat.freq == Repeat.NONE || it.repeat.hasEnd()) continue;
            RepeatDialog.show(this, palette, it.repeat, it.start.toLocalDate(), it.allDay, true, picked -> {
                it.repeat = picked;
                drawCards();
                if (picked.freq == Repeat.NONE || picked.hasEnd()) save();
            });
            Toast.makeText(this, "Notion 沒有重複活動，請選重複到什麼時候", Toast.LENGTH_LONG).show();
            return;
        }

        ZoneId zone = ZoneId.systemDefault();
        final List<EventWriter.Draft> drafts = new ArrayList<>();
        List<String> clashes = new ArrayList<>();
        for (SpokenEvents.Item it : items) {
            LocalDate first = it.start.toLocalDate();
            boolean copies = target.isNotion && it.repeat.freq != Repeat.NONE;
            List<LocalDate> days = new ArrayList<>();
            if (copies) days.addAll(it.repeat.copyDates(first));
            else days.add(first);
            List<Conflicts.Slot> slots = new ArrayList<>();
            for (LocalDate day : days) {
                long shift = ChronoUnit.DAYS.between(first, day);
                EventWriter.Draft d = new EventWriter.Draft();
                d.title = it.title;
                d.location = it.location;
                d.description = it.description;
                d.allDay = it.allDay;
                d.start = it.start.plusDays(shift);
                d.end = it.end.plusDays(shift);
                d.reminders.addAll(reminders(it));
                d.rrule = copies ? "" : it.repeat.toRRule(first, it.allDay, zone);
                drafts.add(d);
                if (!d.allDay) {
                    slots.add(new Conflicts.Slot(d.start.atZone(zone).toInstant().toEpochMilli(),
                            d.end.atZone(zone).toInstant().toEpochMilli()));
                }
            }
            for (String line : Conflicts.find(this, slots, it.location, null)) {
                if (!clashes.contains(line)) clashes.add(line);
            }
        }
        Conflicts.askThen(this, clashes, () -> write(target, drafts));
    }

    private void write(CalendarDialogs.TargetDestination target, List<EventWriter.Draft> drafts) {
        if (saving) return;
        saving = true;
        setBusy(true, "儲存中…");
        EventWriter.createAll(this, target, drafts, null,
                n -> save.setText(drafts.size() == 1 ? "儲存中…" : n + " / " + drafts.size()),
                (created, error) -> {
                    saving = false;
                    if (error.isEmpty()) {
                        Toast.makeText(getApplicationContext(), "✅ 已新增" + (drafts.size() == 1
                                ? "「" + drafts.get(0).title + "」" : " " + created + " 筆"), Toast.LENGTH_SHORT).show();
                        finishWith(new Intent().putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY,
                                drafts.get(0).start.toLocalDate().toEpochDay()), false);
                        return;
                    }
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false, "");
                    drawCards();
                    // Only what is missing is written again, so nothing is there twice.
                    List<EventWriter.Draft> left = new ArrayList<>(drafts.subList(created, drafts.size()));
                    new AlertDialog.Builder(this, AppTheme.dialogTheme(this))
                            .setTitle(created == 0 ? "沒有新增成功" : "只新增了 " + created + " 筆，還有 " + left.size() + " 筆")
                            .setMessage("原因：" + error)
                            .setPositiveButton("再試一次", (d, w) -> write(target, left))
                            .setNegativeButton(created == 0 ? "回去改" : "先這樣", (d, w) -> {
                                if (created > 0) finishWith(new Intent(), false);
                            })
                            .setCancelable(created == 0)
                            .show();
                });
    }

    /** Opens the full editor, filled in with what was understood. */
    private void openEditor() {
        int index = -1;
        for (int i = 0; i < spoken.items.size(); i++) if (!dropped.contains(i)) index = i;
        finishWith(new Intent()
                .putExtra(MainActivity.EXTRA_SPOKEN_TEXT, input.getText().toString())
                .putExtra(MainActivity.EXTRA_SPOKEN_AT, now.toString())
                .putExtra(MainActivity.EXTRA_SPOKEN_INDEX, index)
                .putExtra(MainActivity.EXTRA_SPOKEN_CALENDAR, dest < 0 ? "" : destinations.get(dest).orderKey), true);
    }

    /** Hands {@code data} to the calendar below, or opens the calendar with it when this was started from elsewhere. */
    void finishWith(Intent data, boolean open) {
        if (getCallingActivity() != null) {
            setResult(RESULT_OK, data);
        } else if (open) {
            startActivity(data.setClass(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        }
        finish();
    }

    // ===================== Views =====================

    private void build() {
        getWindow().setDecorFitsSystemWindows(false);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0x73000000);
        root.setOnClickListener(v -> {
            // A tap beside the panel must not throw away what was said.
            if (result.getVisibility() != View.VISIBLE || command.isAnswer()) finish();
        });
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top + dp(24), bars.right, 0);
            sheet.setPadding(dp(18), dp(14), dp(18), bars.bottom + dp(16));
            return WindowInsets.CONSUMED;
        });

        sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        sheet.setPadding(dp(18), dp(14), dp(18), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.cardElevated);
        float r = dp(26);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        int width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(560));
        root.addView(sheet, new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        heading = RepeatDialog.text(this, palette, 19f, true);
        head.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = CalendarDialogs.makeChipButton(this, "✕", palette.textSecondary, 0, 19f);
        close.setContentDescription("關閉");
        close.setOnClickListener(v -> finish());
        head.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));
        sheet.addView(head);

        buildListening();
        buildResult();
        setContentView(root);
    }

    private void buildListening() {
        listening = new LinearLayout(this);
        listening.setOrientation(LinearLayout.VERTICAL);
        listening.setGravity(Gravity.CENTER_HORIZONTAL);
        live = RepeatDialog.text(this, palette, 21f, true);
        listening.addView(live, RepeatDialog.margins(this, 2));
        hint = RepeatDialog.text(this, palette, 14.5f, false);
        hint.setLineSpacing(dp(5), 1f);
        listening.addView(hint, RepeatDialog.margins(this, 2));
        wave = new VoiceWaveView(this, palette.selectedStroke);
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        waveLp.topMargin = dp(14);
        listening.addView(wave, waveLp);

        FrameLayout mic = new FrameLayout(this);
        mic.setBackground(CalendarDialogs.roundedBg(palette.fabBg, dp(34)));
        mic.addView(new LineIconView(this, LineIconView.MIC, palette.fabIcon, 1.35f),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mic.setContentDescription("麥克風");
        mic.setOnClickListener(v -> {
            if (speech.isListening()) speech.finishSpeaking();
            else listen();
        });
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(dp(68), dp(68));
        micLp.topMargin = dp(14);
        listening.addView(mic, micLp);
        micLabel = RepeatDialog.text(this, palette, 13.5f, false);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = dp(6);
        listening.addView(micLabel, labelLp);
        TextView type = CalendarDialogs.makeChipButton(this, "改用打字", palette.textPrimary, palette.chipBg, 14f);
        type.setPadding(dp(16), 0, dp(16), 0);
        type.setOnClickListener(v -> {
            String soFar = live.getText().toString();
            speech.stop();
            showResult(soFar);
            input.requestFocus();
            input.post(() -> getSystemService(InputMethodManager.class).showSoftInput(input, 0));
        });
        LinearLayout.LayoutParams typeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        typeLp.topMargin = dp(12);
        listening.addView(type, typeLp);
        sheet.addView(listening);
    }

    private void buildResult() {
        result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        result.setVisibility(View.GONE);

        LinearLayout said = new LinearLayout(this);
        said.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(this);
        input.setHint("例如：明天下午三點開會");
        input.setTextSize(16f);
        input.setTextColor(palette.textPrimary);
        input.setHintTextColor(palette.textSecondary);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(4);
        input.setBackground(CalendarDialogs.roundedBg(palette.chipBg, dp(12)));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.addTextChangedListener(new CalendarDialogs.SimpleWatcher(this::understand));
        said.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout again = new FrameLayout(this);
        again.setBackground(CalendarDialogs.roundedBg(palette.chipBg, dp(22)));
        again.addView(new LineIconView(this, LineIconView.MIC, palette.selectedStroke),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        again.setContentDescription("重說");
        again.setOnClickListener(v -> {
            if (!saving && !command.isBusy()) listen();
        });
        LinearLayout.LayoutParams againLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        againLp.setMarginStart(dp(8));
        said.addView(again, againLp);
        result.addView(said, RepeatDialog.margins(this, 4));

        ScrollView scroll = new ScrollView(this);
        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setPadding(0, dp(4), 0, dp(4));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(cards);
        result.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        where = CalendarDialogs.makeChipButton(this, "", palette.textPrimary, palette.chipBg, 14f);
        where.setPadding(dp(12), 0, dp(12), 0);
        where.setEllipsize(TextUtils.TruncateAt.END);
        where.setOnClickListener(v -> {
            if (!saving) pickDestination();
        });
        LinearLayout.LayoutParams whereLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        whereLp.topMargin = dp(10);
        result.addView(where, whereLp);
        whereNote = RepeatDialog.text(this, palette, 13f, false);
        whereNote.setTextColor(AppTheme.warningText(palette));
        whereNote.setVisibility(View.GONE);
        result.addView(whereNote, RepeatDialog.margins(this, 6));

        LinearLayout buttons = new LinearLayout(this);
        more = CalendarDialogs.makeChipButton(this, "更多設定", palette.textPrimary, palette.chipBg, 15f);
        more.setOnClickListener(v -> {
            if (command.isOn()) command.second();
            else if (!saving) openEditor();
        });
        save = CalendarDialogs.makeChipButton(this, "新增", palette.todayText, palette.todayFill, 15.5f);
        save.setOnClickListener(v -> {
            if (command.isOn()) command.press();
            else save();
        });
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        buttons.addView(more, moreLp);
        buttons.addView(save, new LinearLayout.LayoutParams(0, dp(48), 1.6f));
        result.addView(buttons, RepeatDialog.margins(this, 10));
        sheet.addView(result, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private void hideKeyboard() {
        if (input != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    int dp(int v) {
        return CalendarDialogs.dp(this, v);
    }
}
