package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;

/**
 * The card of a linked page, such as a customer: ways to reach them and every event they are linked to.
 * Shows only the columns that {@link NotionLinks} reads; anything else stays in Notion.
 */
final class ClientDialog {

    private ClientDialog() {
    }

    static void show(Activity activity, AppTheme.Palette palette, String sourceKey, NotionLinks.Field field,
                     NotionLinks.Page page, NotionLinksRow.Host host) {
        int side = CalendarDialogs.dp(activity, 20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(side, CalendarDialogs.dp(activity, 4), side, CalendarDialogs.dp(activity, 8));
        MessageDialog.Details details = host.details();
        details.person = page.title;

        for (NotionLinks.Line line : page.lines == null
                ? new java.util.ArrayList<NotionLinks.Line>() : page.lines) {
            switch (line.kind) {
                case NotionLinks.PHONE: {
                    LinearLayout row = row(activity, palette, line.label, line.value);
                    button(activity, palette, row, "撥打", () -> Phones.dial(activity, line.value));
                    button(activity, palette, row, "傳訊息", () -> MessageDialog.show(activity, palette, details,
                            java.util.Collections.singletonList(line.value)));
                    box.addView(row, RepeatDialog.margins(activity, 8));
                    break;
                }
                case NotionLinks.EMAIL: {
                    LinearLayout row = row(activity, palette, line.label, line.value);
                    button(activity, palette, row, "寫信", () -> Phones.start(activity,
                            new Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", line.value, null)),
                            "找不到可以寄信的 App"));
                    box.addView(row, RepeatDialog.margins(activity, 8));
                    break;
                }
                case NotionLinks.WEB: {
                    LinearLayout row = row(activity, palette, line.label, line.value);
                    button(activity, palette, row, "開啟", () -> EventLinks.open(activity, line.value));
                    box.addView(row, RepeatDialog.margins(activity, 8));
                    break;
                }
                case NotionLinks.PLACE: {
                    LinearLayout row = row(activity, palette, line.label, line.value);
                    button(activity, palette, row, "地圖", () -> MapLinks.open(activity, line.value));
                    box.addView(row, RepeatDialog.margins(activity, 8));
                    break;
                }
                case NotionLinks.BIRTHDAY: {
                    LocalDate b = NotionLinks.birthday(page);
                    if (b == null) break;
                    String text = b.getMonthValue() + "月" + b.getDayOfMonth() + "日"
                            + (b.getMonthValue() == details.date.getMonthValue() ? "　🎂 這個月生日" : "");
                    box.addView(row(activity, palette, line.label, text), RepeatDialog.margins(activity, 8));
                    break;
                }
                default:
                    box.addView(row(activity, palette, line.label, line.value), RepeatDialog.margins(activity, 8));
            }
        }

        TextView count = RepeatDialog.text(activity, palette, 14f, true);
        count.setText("正在讀取歷次行程…");
        box.addView(count, RepeatDialog.margins(activity, 14));
        LinearLayout past = new LinearLayout(activity);
        past.setOrientation(LinearLayout.VERTICAL);
        box.addView(past);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(page.shownTitle())
                .setView(scroll)
                .setPositiveButton("關閉", null)
                .setNeutralButton("在 Notion 開啟", (d, w) -> Phones.start(activity,
                        new Intent(Intent.ACTION_VIEW, Uri.parse(page.url.isEmpty()
                                ? "https://www.notion.so/" + NotionManager.normalizeUuid(page.id) : page.url)),
                        "打不開 Notion"))
                .create();
        NotionLinks.history(activity, sourceKey, field, page.id, events -> {
            count.setText(HistoryDialog.summary(events));
            HistoryDialog.fill(activity, palette, past, events, ev -> {
                dialog.dismiss();
                CalendarDialogs.showEventDetailDialog(activity, ev, palette, host.callbacks());
            });
        }, error -> count.setText("讀不到歷次行程：" + error));
        dialog.show();
    }

    private static LinearLayout row(Activity activity, AppTheme.Palette palette, String label, String value) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = RepeatDialog.text(activity, palette, 12.5f, false);
        name.setText(label);
        texts.addView(name);
        TextView text = RepeatDialog.text(activity, palette, 15.5f, true);
        text.setText(value);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setTextIsSelectable(true);
        texts.addView(text);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private static void button(Activity activity, AppTheme.Palette palette, LinearLayout row, String text, Runnable run) {
        TextView b = CalendarDialogs.makeChipButton(activity, text, palette.textPrimary, palette.chipBg, 14f);
        b.setPadding(CalendarDialogs.dp(activity, 13), 0, CalendarDialogs.dp(activity, 13), 0);
        b.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, CalendarDialogs.dp(activity, 40));
        lp.setMarginStart(CalendarDialogs.dp(activity, 8));
        row.addView(b, lp);
    }
}
