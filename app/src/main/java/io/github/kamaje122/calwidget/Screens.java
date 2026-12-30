package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.Dialog;

/** For answers from Notion, Google or the phone's storage: the screen that asked may be closed by then. */
final class Screens {

    private Screens() {
    }

    /** Nothing can be shown on it any more; trying to would end the whole app. */
    static boolean isGone(Activity screen) {
        return screen.isFinishing() || screen.isDestroyed();
    }

    /** A dialog goes with its screen, and must not be closed again after that. */
    static void close(Activity screen, Dialog dialog) {
        if (!screen.isDestroyed()) dialog.dismiss();
    }
}
