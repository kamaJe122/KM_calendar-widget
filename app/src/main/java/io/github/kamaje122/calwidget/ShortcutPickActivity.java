package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;

import java.util.List;

/** Lets a launcher take one of the user's views as a shortcut, for example to open it by a gesture. */
public class ShortcutPickActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setResult(RESULT_CANCELED);
        if (!Intent.ACTION_CREATE_SHORTCUT.equals(getIntent().getAction())) {
            finish();
            return;
        }
        List<ShortcutProfileManager.ShortcutProfile> views = ShortcutProfileManager.loadProfiles(this);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this, AppTheme.dialogTheme(AppTheme.of(this)))
                .setNegativeButton("取消", null)
                .setOnDismissListener(d -> finish());
        if (views.isEmpty()) {
            dialog.setTitle("還沒有專屬檢視")
                    .setMessage("請先在「設定中心 → 小工具 → 專屬桌面捷徑 Icon」按「新增捷徑 Icon」建立一個，再回來選。")
                    .setPositiveButton("去建立", (d, w) -> startActivity(new Intent(this, WidgetConfigActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
                    .show();
            return;
        }
        CharSequence[] names = new CharSequence[views.size()];
        for (int i = 0; i < names.length; i++) names[i] = views.get(i).displayTitle();
        dialog.setTitle("要打開哪一個檢視？")
                .setItems(names, (d, which) ->
                        setResult(RESULT_OK, ShortcutProfileManager.createPickResult(this, views.get(which))))
                .show();
    }
}
