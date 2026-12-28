package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Lists what is still not allowed, each with a button that leads to the right switch. */
public class PermissionsActivity extends Activity {

    private static final int REQ_ASK = 1;

    private AppTheme.Palette palette;
    private LinearLayout sheet;
    private Permissions.Item asked;
    private long askedAt;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        palette = AppTheme.of(this);
        Permissions.markSeen(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel("plain", Permissions.NOTIFICATION_ID);

        getWindow().setDecorFitsSystemWindows(false);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0x73000000);
        root.setOnClickListener(v -> finish());
        sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(20), dp(18), dp(20), dp(16));
        ScrollView scroll = new ScrollView(this);
        scroll.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.cardElevated);
        float r = dp(26);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        scroll.setBackground(bg);
        scroll.addView(sheet);
        int width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(560));
        root.addView(scroll, new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top + dp(24), bars.right, 0);
            sheet.setPadding(dp(20), dp(18), dp(20), bars.bottom + dp(16));
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render(); // the user may come back from the phone's settings
    }

    private void render() {
        sheet.removeAllViews();
        List<Permissions.Item> on = new ArrayList<>();
        List<Permissions.Item> off = new ArrayList<>();
        for (Permissions.Item item : Permissions.all(this)) (item.on ? on : off).add(item);
        int wanted = Permissions.missing(this).size();

        TextView heading = RepeatDialog.text(this, palette, 20f, true);
        heading.setText(wanted > 0 ? "有 " + wanted + " 個權限要開啟" : "權限都開好了");
        sheet.addView(heading);
        if (wanted > 0) {
            TextView hint = RepeatDialog.text(this, palette, 14f, false);
            hint.setText("手機在更新 App 時，可能會把其中幾個關掉。打開開關後返回，這裡會自動更新。");
            sheet.addView(hint, RepeatDialog.margins(this, 4));
        }
        for (Permissions.Item item : off) addMissing(item);
        if (!on.isEmpty()) {
            TextView done = RepeatDialog.text(this, palette, 14f, false);
            done.setText("✓ 已開啟：" + Permissions.names(on));
            sheet.addView(done, RepeatDialog.margins(this, 18));
        }

        TextView close = CalendarDialogs.makeChipButton(this, wanted > 0 ? "稍後再說" : "完成",
                wanted > 0 ? palette.textPrimary : palette.todayText, wanted > 0 ? palette.chipBg : palette.todayFill, 15f);
        close.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams closeLp = RepeatDialog.margins(this, 18);
        closeLp.height = dp(48);
        sheet.addView(close, closeLp);
    }

    private void addMissing(Permissions.Item item) {
        boolean ignored = Permissions.isIgnored(this, item);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView title = RepeatDialog.text(this, palette, 16.5f, true);
        title.setText(item.title);
        words.addView(title);
        TextView why = RepeatDialog.text(this, palette, 13.5f, false);
        why.setText(item.why);
        words.addView(why, RepeatDialog.margins(this, 2));
        TextView ignore = RepeatDialog.text(this, palette, 13f, false);
        ignore.setGravity(Gravity.CENTER_VERTICAL);
        ignore.setMinHeight(dp(36));
        if (ignored) {
            ignore.setText("以後不提醒這一項");
        } else {
            ignore.setText("我不需要，以後不用提醒");
            ignore.setPaintFlags(ignore.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
            ignore.setOnClickListener(v -> {
                Permissions.setIgnored(this, item, true);
                render();
            });
        }
        words.addView(ignore);
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView open = CalendarDialogs.makeChipButton(this, "開啟", ignored ? palette.textPrimary : palette.todayText,
                ignored ? palette.chipBg : palette.todayFill, 15f);
        open.setContentDescription("開啟「" + item.title + "」權限");
        open.setOnClickListener(v -> allow(item));
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(dp(76), dp(44));
        openLp.setMarginStart(dp(12));
        row.addView(open, openLp);
        sheet.addView(row, RepeatDialog.margins(this, 16));
    }

    private void allow(Permissions.Item item) {
        Permissions.setIgnored(this, item, false); // wanted after all
        if (item.ask.length == 0) {
            openSettings(item);
            return;
        }
        asked = item;
        askedAt = SystemClock.elapsedRealtime();
        requestPermissions(item.ask, REQ_ASK);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (results.length == 0) return; // a second tap while the phone was still asking
        Permissions.Item item = asked;
        asked = null;
        render();
        if (request != REQ_ASK || item == null) return;
        // After two refusals the phone answers at once without asking anyone; then only its settings help.
        boolean atOnce = SystemClock.elapsedRealtime() - askedAt < 500L;
        for (Permissions.Item now : Permissions.all(this)) {
            if (atOnce && now.key.equals(item.key) && !now.on) openSettings(now);
        }
        CalendarWidgetProvider.updateAll(this);
        EventReminderManager.scheduleAsync(this);
    }

    private void openSettings(Permissions.Item item) {
        try {
            startActivity(item.settings);
        } catch (ActivityNotFoundException | SecurityException e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    private int dp(int value) {
        return CalendarDialogs.dp(this, value);
    }
}
