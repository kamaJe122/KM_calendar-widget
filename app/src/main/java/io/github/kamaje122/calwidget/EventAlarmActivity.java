package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.time.LocalTime;
import java.util.Locale;

/** Full-screen page shown over the lock screen while an event alarm rings. */
public final class EventAlarmActivity extends Activity {

    private static WeakReference<EventAlarmActivity> open;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AppTheme.Palette palette;
    private TextView clock;

    /** Shows the current time and comes back when the minute changes. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            handler.removeCallbacks(this);
            LocalTime now = LocalTime.now();
            clock.setText(String.format(Locale.US, "%02d:%02d", now.getHour(), now.getMinute()));
            handler.postDelayed(this, (60 - now.getSecond()) * 1_000L);
        }
    };

    static void openIfRinging(Context context) {
        if (EventAlarmService.current() != null) {
            context.startActivity(new Intent(context, EventAlarmActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
    }

    /** Shows newly added names, or closes the page once the alarm was stopped elsewhere. */
    static void refreshIfOpen() {
        EventAlarmActivity a = open == null ? null : open.get();
        if (a != null) a.render();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(AppTheme.activityTheme(this));
        super.onCreate(savedInstanceState);
        // No keyguard dismissal here: it would put the PIN page on top of the stop button.
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        palette = AppTheme.of(this);
        open = new WeakReference<>(this);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (EventAlarmService.current() != null) send(EventAlarmService.ACTION_UI_SHOWN);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        if (open != null && open.get() == this) open = null;
        super.onDestroy();
    }

    private void send(String action) {
        try {
            startService(EventAlarmService.command(this, action));
        } catch (IllegalStateException ignored) {
        }
    }

    private void render() {
        EventAlarmManager.Ring ring = EventAlarmService.current();
        if (ring == null) {
            finish();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(palette.bgAppBar);
        root.setFitsSystemWindows(true);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER);
        info.setPadding(dp(28), dp(24), dp(28), dp(24));

        LineIconView icon = new LineIconView(this, LineIconView.ALARM, palette.selectedStroke);
        info.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));

        clock = text("", 76f, palette.textPrimary);
        clock.setTypeface(AppTheme.titleTypeface());
        info.addView(clock);
        tick.run();

        for (int i = 0; i < ring.titles.size(); i++) {
            TextView title = text(ring.titles.get(i), 27f, palette.textPrimary);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPadding(0, dp(18), 0, 0);
            info.addView(title);
            if (!TextUtils.isEmpty(ring.details.get(i))) {
                TextView detail = text(ring.details.get(i), 16f, palette.textSecondary);
                detail.setPadding(0, dp(6), 0, 0);
                info.addView(detail);
            }
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(info, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        buttons.setPadding(dp(24), dp(8), dp(24), dp(28));
        addButton(buttons, "停止", palette.todayFill, palette.todayText, 68, EventAlarmService.ACTION_STOP);
        addButton(buttons, "延後 " + AppPrefs.getSnoozeMinutes(this) + " 分鐘",
                palette.chipBg, palette.textPrimary, 56, EventAlarmService.ACTION_SNOOZE);
        root.addView(buttons);
        setContentView(root);
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private void addButton(LinearLayout parent, String label, int fill, int textColor, int heightDp, String action) {
        TextView b = text(label, 19f, textColor);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(fill);
        b.setBackground(bg);
        b.setOnClickListener(v -> {
            send(action);
            finish();
        });
        boolean sideBySide = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams lp = sideBySide
                ? new LinearLayout.LayoutParams(0, dp(56), 1f)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp));
        lp.topMargin = dp(12);
        if (sideBySide && parent.getChildCount() > 0) lp.setMarginStart(dp(12));
        parent.addView(b, lp);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
