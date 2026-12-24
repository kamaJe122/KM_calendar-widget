package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;

/** Transparent screen that shows only the status menu, so a widget can change a status over the home screen. */
public class StatusPickActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CalendarEvent ev = CalendarEvent.fromIntent(getIntent());
        if (ev == null) {
            finish();
            return;
        }
        CalendarDialogs.showStatusMenu(this, ev, AppTheme.of(this),
                () -> {
                    Intent open = new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra(MainActivity.EXTRA_TARGET_EPOCH_DAY,
                                    getIntent().getLongExtra(OpenActivity.EXTRA_EPOCH_DAY, ev.startEpochDay));
                    ev.writeToIntent(open);
                    startActivity(open);
                },
                // Stays alive until the status is saved, but lets the home screen be used meanwhile.
                () -> getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE),
                null,
                this::finish);
    }
}
