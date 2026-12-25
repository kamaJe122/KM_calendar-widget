package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ready-made messages about an event, filled in with its details. The user sends them from another app. */
final class MessageDialog {

    static final class Details {
        String title = "";
        String place = "";
        String person = "";
        LocalDate date = LocalDate.now();
        /** "14:00", or "" for an all-day event. */
        String time = "";
    }

    static final class Template {
        String name;
        String text;

        Template(String name, String text) {
            this.name = name;
            this.text = text;
        }
    }

    private static final String PREFS = "km_messages";
    private static final String KEY = "list";
    private static final String[] WEEK = {"一", "二", "三", "四", "五", "六", "日"};
    private static final Pattern OPTIONAL = Pattern.compile("\\[([^\\[\\]]*)]");

    private MessageDialog() {
    }

    static List<Template> load(Context context) {
        List<Template> out = new ArrayList<>();
        String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null);
        try {
            JSONArray a = new JSONArray(saved == null ? "[]" : saved);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Template(o.getString("name"), o.getString("text")));
            }
        } catch (JSONException ignored) {
        }
        if (saved == null) {
            out.add(new Template("提醒", "[{姓名}]您好，提醒您{哪天}[ {時間}]「{標題}」[，地點：{地點}]。到時候見！"));
            out.add(new Template("20 分鐘後到", "[{姓名}]您好，我大約 20 分鐘後到[{地點}]。"));
            out.add(new Template("課前提醒", "[{姓名}]您好，{哪天}[ {時間}]要上課[，地點：{地點}]，請提早 10 分鐘到。"));
            out.add(new Template("想改時間", "[{姓名}]您好，{哪天}[ {時間}]的「{標題}」想跟您改時間，請問您什麼時候方便？"));
        }
        return out;
    }

    private static void save(Context context, List<Template> list) {
        JSONArray a = new JSONArray();
        try {
            for (Template t : list) a.put(new JSONObject().put("name", t.name).put("text", t.text));
        } catch (JSONException ignored) {
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply();
    }

    /** Fills in the template. A part in [ ] is left out when the detail inside it is not known. */
    static String fill(String text, Details d, LocalDate today) {
        Matcher m = OPTIONAL.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String part = m.group(1);
            boolean missing = part.contains("{姓名}") && d.person.isEmpty()
                    || part.contains("{地點}") && d.place.isEmpty()
                    || part.contains("{時間}") && d.time.isEmpty();
            m.appendReplacement(sb, Matcher.quoteReplacement(missing ? "" : part));
        }
        return m.appendTail(sb).toString()
                .replace("{姓名}", d.person).replace("{地點}", d.place.replace('\n', ' ')).replace("{時間}", d.time)
                .replace("{標題}", d.title).replace("{哪天}", which(d.date, today));
    }

    private static String which(LocalDate day, LocalDate today) {
        long n = ChronoUnit.DAYS.between(today, day);
        String date = day.getMonthValue() + "月" + day.getDayOfMonth() + "日（週" + WEEK[day.getDayOfWeek().getValue() - 1] + "）";
        return n == 0 ? "今天" : n == 1 ? "明天 " + date : date;
    }

    static void show(Activity activity, AppTheme.Palette palette, Details details, List<String> phones) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, CalendarDialogs.dp(activity, 8));
        LinearLayout picks = new LinearLayout(activity);
        box.addView(picks);
        TextView hint = RepeatDialog.text(activity, palette, 12.5f, false);
        hint.setText("長按可以修改或刪除範本");
        box.addView(hint, RepeatDialog.margins(activity, 4));
        EditText text = new EditText(activity);
        text.setTextColor(palette.textPrimary);
        text.setTextSize(16f);
        text.setMinLines(3);
        box.addView(text, RepeatDialog.margins(activity, 6));

        final int[] chosen = {0};
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            List<Template> list = load(activity);
            List<String> names = new ArrayList<>();
            for (Template t : list) names.add(t.name);
            names.add("＋");
            picks.removeAllViews();
            FlowRow row = FlowRow.choices(activity, palette, names, i -> i == chosen[0], i -> {
                if (i == list.size()) {
                    edit(activity, palette, list, -1, draw[0]);
                    return;
                }
                chosen[0] = i;
                text.setText(fill(list.get(i).text, details, LocalDate.now()));
            });
            row.getChildAt(list.size()).setContentDescription("新增訊息範本");
            for (int i = 0; i < list.size(); i++) {
                final int index = i;
                row.getChildAt(i).setOnLongClickListener(v -> {
                    edit(activity, palette, list, index, draw[0]);
                    return true;
                });
            }
            picks.addView(row);
            if (chosen[0] >= list.size()) chosen[0] = 0;
            text.setText(list.isEmpty() ? "" : fill(list.get(chosen[0]).text, details, LocalDate.now()));
        };
        draw[0].run();

        FlowRow send = new FlowRow(activity);
        for (String phone : phones) {
            if (Phones.canText(phone)) {
                send.addView(big(activity, palette, "簡訊 " + phone, () ->
                        Phones.text(activity, phone, text.getText().toString())));
            }
        }
        send.addView(big(activity, palette, "用 LINE 或其他 App 傳", () -> Phones.start(activity,
                Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, text.getText().toString()), "傳訊息"), "找不到可以傳的 App")));
        send.addView(big(activity, palette, "複製", () -> {
            activity.getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("訊息", text.getText().toString()));
            Toast.makeText(activity, "已複製", Toast.LENGTH_SHORT).show();
        }));
        box.addView(send, RepeatDialog.margins(activity, 12));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("傳訊息" + (details.person.isEmpty() ? "" : "給 " + details.person))
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .show();
    }

    private static TextView big(Activity activity, AppTheme.Palette palette, String label, Runnable run) {
        TextView b = CalendarDialogs.makeChipButton(activity, label, palette.todayText, palette.todayFill, 14.5f);
        b.setPadding(CalendarDialogs.dp(activity, 15), 0, CalendarDialogs.dp(activity, 15), 0);
        b.setMinHeight(CalendarDialogs.dp(activity, 44));
        b.setOnClickListener(v -> run.run());
        return b;
    }

    private static void edit(Activity activity, AppTheme.Palette palette, List<Template> list, int index, Runnable done) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 6), side, 0);
        EditText name = new EditText(activity);
        name.setHint("範本名稱");
        name.setSingleLine(true);
        EditText text = new EditText(activity);
        text.setHint("訊息內容");
        text.setMinLines(3);
        for (EditText e : new EditText[]{name, text}) {
            e.setTextColor(palette.textPrimary);
            e.setHintTextColor(palette.textSecondary);
            box.addView(e);
        }
        if (index >= 0) {
            name.setText(list.get(index).name);
            text.setText(list.get(index).text);
        }
        TextView hint = RepeatDialog.text(activity, palette, 12.5f, false);
        hint.setText("會自動換成行程內容：{姓名} {哪天} {時間} {標題} {地點}\n用 [ ] 包起來的部分，沒有資料時會整段省略。");
        box.addView(hint, RepeatDialog.margins(activity, 6));
        AlertDialog.Builder b = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(index < 0 ? "新增訊息範本" : "修改訊息範本")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("儲存", (d, w) -> {
                    String n = name.getText().toString().trim();
                    String t = text.getText().toString().trim();
                    if (t.isEmpty()) return;
                    Template made = new Template(n.isEmpty() ? t.substring(0, Math.min(6, t.length())) : n, t);
                    if (index < 0) list.add(made);
                    else list.set(index, made);
                    save(activity, list);
                    done.run();
                });
        if (index >= 0) {
            b.setNeutralButton("刪除", (d, w) -> {
                list.remove(index);
                save(activity, list);
                done.run();
            });
        }
        AlertDialog dialog = b.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }
}
