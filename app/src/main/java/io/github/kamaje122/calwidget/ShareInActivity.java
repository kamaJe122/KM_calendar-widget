package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Receives text shared from another app and opens the new-event window in the calendar's own task. */
public class ShareInActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent src = getIntent();
        CharSequence text = src == null ? null : src.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String subject = src == null ? null : src.getStringExtra(Intent.EXTRA_SUBJECT);
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_SHARED_TEXT, text == null ? "" : text.toString())
                .putExtra(MainActivity.EXTRA_SHARED_SUBJECT, subject == null ? "" : subject));
        finish();
    }
}
