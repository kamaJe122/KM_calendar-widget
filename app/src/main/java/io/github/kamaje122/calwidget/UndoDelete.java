package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 刪除後可以復原: the event disappears from every screen at once, but is only deleted when the bar
 * with the 「復原」 button goes away. Leaving the app counts as that too, so nothing stays half done.
 */
final class UndoDelete {

    static final long WAIT_MS = 6_000L;

    /** Which occurrences are going away. */
    static final class Target {
        final long eventId;
        final String notionPageId;
        final int scope;
        final boolean recurring;
        final long beginMillis;

        Target(CalendarEvent ev, boolean recurring, int scope) {
            this.eventId = ev.eventId;
            this.notionPageId = ev.notionPageId == null ? "" : ev.notionPageId;
            this.recurring = recurring;
            this.scope = scope;
            this.beginMillis = ev.beginMillis;
        }

        boolean covers(CalendarEvent ev) {
            if (!notionPageId.isEmpty()) return notionPageId.equals(ev.notionPageId);
            if (ev.isNotion() || ev.eventId != eventId) return false;
            if (!recurring || scope == CalendarDataRepository.EDIT_SCOPE_ALL) return true;
            return scope == CalendarDataRepository.EDIT_SCOPE_THIS_AND_FOLLOWING
                    ? ev.beginMillis >= beginMillis : ev.beginMillis == beginMillis;
        }
    }

    private static final List<Target> HIDDEN = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable commitPending;

    private UndoDelete() {
    }

    static void removeHidden(List<CalendarEvent> events) {
        if (HIDDEN.isEmpty()) return;
        events.removeIf(ev -> {
            for (Target t : HIDDEN) if (t.covers(ev)) return true;
            return false;
        });
    }

    /** The deletion has reached the calendar, or failed: stop hiding the event. */
    static void settled(Target target) {
        HIDDEN.remove(target);
    }

    /**
     * @param refresh redraws the screen
     * @param delete  does the deletion; must call {@link #settled} when it is over
     */
    static void start(Activity activity, String title, Target target, Runnable refresh, Runnable delete) {
        Dialog bar = new Dialog(activity);
        Runnable undo = hold(activity, Collections.singletonList(target), bar::dismiss, delete);
        showBar(activity, bar, title, () -> {
            undo.run();
            refresh.run();
        });
        refresh.run();
    }

    /**
     * Hides the events at once and deletes them a little later, or as soon as the user leaves the screen.
     *
     * @param over   runs when the time is up, just before {@code delete}, and also when it is taken back
     * @param delete as in {@link #start}
     * @return takes the deletion back
     */
    static Runnable hold(Activity activity, List<Target> targets, Runnable over, Runnable delete) {
        flush();
        HIDDEN.addAll(targets);
        Application.ActivityLifecycleCallbacks onLeave = new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityStopped(Activity a) {
                flush();
            }

            @Override
            public void onActivityCreated(Activity a, Bundle b) {
            }

            @Override
            public void onActivityStarted(Activity a) {
            }

            @Override
            public void onActivityResumed(Activity a) {
            }

            @Override
            public void onActivityPaused(Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle b) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        };
        Runnable close = () -> {
            MAIN.removeCallbacksAndMessages(HIDDEN);
            commitPending = null;
            activity.unregisterActivityLifecycleCallbacks(onLeave);
            over.run();
        };
        Runnable commit = () -> {
            close.run();
            delete.run();
        };
        commitPending = commit;
        activity.registerActivityLifecycleCallbacks(onLeave);
        MAIN.postDelayed(UndoDelete::flush, HIDDEN, WAIT_MS);
        return () -> {
            if (commitPending != commit) return; // too late
            close.run();
            HIDDEN.removeAll(targets);
        };
    }

    static void flush() {
        if (commitPending != null) commitPending.run();
    }

    private static void showBar(Activity activity, Dialog bar, String title, Runnable undo) {
        AppTheme.Palette palette = AppTheme.of(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(CalendarDialogs.dp(activity, 18), CalendarDialogs.dp(activity, 4),
                CalendarDialogs.dp(activity, 6), CalendarDialogs.dp(activity, 4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.textPrimary);
        bg.setCornerRadius(CalendarDialogs.dp(activity, 14));
        row.setBackground(bg);

        TextView text = new TextView(activity);
        text.setText("已刪除「" + title + "」");
        text.setTextSize(14.5f);
        text.setTextColor(palette.bgCanvas);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView button = new TextView(activity);
        button.setText("復原");
        button.setTextSize(15.5f);
        button.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        button.setTextColor(palette.bgCanvas);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(CalendarDialogs.dp(activity, 72));
        button.setMinHeight(CalendarDialogs.dp(activity, 48));
        button.setOnClickListener(v -> undo.run());
        row.addView(button);

        bar.requestWindowFeature(Window.FEATURE_NO_TITLE);
        bar.setContentView(row);
        bar.setCanceledOnTouchOutside(false);
        Window w = bar.getWindow();
        // The screen behind stays usable while the bar is up.
        w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.y = CalendarDialogs.dp(activity, 88); // above the ＋ button
        w.setAttributes(lp);
        bar.show();
        w.setLayout(Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.92f),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
