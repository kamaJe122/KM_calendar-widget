package io.github.kamaje122.calwidget;

import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;

/** Runs what replaces views only while no finger is on the screen: a tap or drag on the old ones would get lost. */
final class WhenUntouched {

    /** A tap takes effect just after the finger is up. */
    private static final long AFTER_MS = 300L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable go = this::go;
    private boolean touched;
    private Runnable waiting;

    /** To be called with every touch of the activity. */
    void onTouch(MotionEvent ev) {
        int action = ev.getActionMasked();
        touched = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL;
        handler.removeCallbacks(go);
        if (!touched && waiting != null) handler.postDelayed(go, AFTER_MS);
    }

    boolean isTouched() {
        return touched;
    }

    /** Only the last one that is still waiting runs. */
    void run(Runnable work) {
        handler.removeCallbacks(go);
        waiting = work;
        if (!touched) go();
    }

    private void go() {
        Runnable work = waiting;
        waiting = null;
        if (work != null) work.run();
    }
}
