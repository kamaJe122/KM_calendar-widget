package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.os.Build;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * Takes the back gesture while a screen has something of its own to close first. Android 16 no longer
 * calls onBackPressed(), older versions only call that, so a screen needs both.
 */
final class BackGesture {
    private final Activity activity;
    private final Runnable action;
    private OnBackInvokedCallback registered;

    BackGesture(Activity activity, Runnable action) {
        this.activity = activity;
        this.action = action;
    }

    void setEnabled(boolean on) {
        if (Build.VERSION.SDK_INT < 33 || on == (registered != null)) return;
        OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
        if (on) {
            registered = action::run;
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, registered);
        } else {
            dispatcher.unregisterOnBackInvokedCallback(registered);
            registered = null;
        }
    }
}
