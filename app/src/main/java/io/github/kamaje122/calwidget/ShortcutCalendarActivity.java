package io.github.kamaje122.calwidget;

import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;

/**
 * Isolated Home-Screen Shortcut Calendar Activity:
 * - Launched exclusively when the user taps a custom pinned Home-Screen Shortcut Icon (or dynamic
 *   app-icon shortcut) created via {@link ShortcutProfileManager}, or its entry in the app list
 *   (the {@code .ViewApp} aliases in the manifest).
 * - Runs in an independent task (`taskAffinity="io.github.kamaje122.calwidget.shortcut"`,
 *   `excludeFromRecents="true"`), so whether the user exits via Back, Home swipe, or the top
 *   「✕ 離開」 button, opening the regular KM Calendar app icon or tapping any desktop widget always
 *   opens {@link MainActivity} with the user's normal calendar checklist and view mode untouched.
 */
public class ShortcutCalendarActivity extends MainActivity {

    public static final String ACTION_OPEN_SHORTCUT =
            "io.github.kamaje122.calwidget.OPEN_SHORTCUT_PROFILE";
    public static final String EXTRA_SHORTCUT_ID = "km_shortcut_profile_id";

    @Override
    protected String resolveShortcutProfileIdFromIntent(Intent intent) {
        if (intent == null) return activeShortcutId;
        String fromAppList = ShortcutProfileManager.profileOfAppEntry(this, intent.getComponent());
        if (fromAppList != null) return fromAppList;
        String id = intent.getStringExtra(EXTRA_SHORTCUT_ID);
        if (TextUtils.isEmpty(id)) {
            Uri data = intent.getData();
            if (data != null && "kmcal".equals(data.getScheme())
                    && "shortcut".equals(data.getHost())) {
                String seg = data.getLastPathSegment();
                if (!TextUtils.isEmpty(seg)) {
                    id = seg;
                }
            }
        }
        return TextUtils.isEmpty(id) ? activeShortcutId : id.trim();
    }

    @Override
    protected boolean isDedicatedShortcutHost() {
        return true;
    }
}
