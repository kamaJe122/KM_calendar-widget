package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Manages custom Home-Screen Pinned Shortcut Profiles ("專屬桌面捷徑分身"):
 * - Each shortcut icon pinned to the Android Home Screen has its own independent calendar/Notion
 *   visibility checklist, default view mode (Month / Week / 3-Day / 1-Day / Schedule), label,
 *   emoji symbol, and adaptive icon color.
 * - Tapping a shortcut icon opens {@link ShortcutCalendarActivity} in an isolated task; leaving it
 *   and opening the regular KM Calendar app icon or any desktop widget always follows the normal
 *   main-app rules untouched.
 */
public final class ShortcutProfileManager {

    private static final String PREFS_NAME = "km_shortcut_profiles";
    private static final String KEY_PROFILES_JSON = "profiles_json";
    private static final String KEY_SEQ = "next_seq";
    private static final String PREFIX_HIDDEN = "hidden_";
    private static final String PREFIX_VIEW_MODE = "view_mode_";
    private static final String PREFIX_APP_ENTRY = "app_entry_";

    /** As many as there are {@code .ViewApp} aliases in the manifest; Android allows no more at run time. */
    static final int APP_ENTRIES = 4;

    public static final String[] PRESET_EMOJIS = {
            "💼", "📓", "🏠", "⭐", "🎯", "📚", "✈️", "🗓️"
    };

    public static final int[] PRESET_COLORS = {
            0xFF1A73E8, // Google 藍
            0xFFE5484D, // 珊瑚紅
            0xFF1E8E3E, // 森林綠
            0xFF8E24AA, // 紫羅蘭
            0xFFF4511E, // 活力橘
            0xFF00897B, // 湖水綠
            0xFF3949AB, // 靛青藍
            0xFF1F1F1F  // 極簡黑
    };

    public static final class ShortcutProfile {
        public final String id;
        public final String label;
        public final String emoji;
        public final int accentColor;
        public final int defaultViewMode;

        public ShortcutProfile(String id, String label, String emoji, int accentColor, int defaultViewMode) {
            this.id = id;
            this.label = TextUtils.isEmpty(label) ? "專屬行事曆" : label.trim();
            this.emoji = TextUtils.isEmpty(emoji) ? "🗓️" : emoji.trim();
            this.accentColor = accentColor | 0xFF000000;
            this.defaultViewMode = clampViewMode(defaultViewMode);
        }

        public String displayTitle() {
            return emoji + " " + label;
        }
    }

    public interface DialogCallback {
        void onSaved(ShortcutProfile profile, boolean isNew);
    }

    private ShortcutProfileManager() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static int clampViewMode(int mode) {
        return (mode < AppPrefs.VIEW_SCHEDULE || mode > AppPrefs.VIEW_MONTH)
                ? AppPrefs.VIEW_MONTH : mode;
    }

    public static String viewModeLabel(int mode) {
        switch (mode) {
            case AppPrefs.VIEW_SCHEDULE:
                return "時間表";
            case AppPrefs.VIEW_DAY_1:
                return "天";
            case AppPrefs.VIEW_DAY_3:
                return "3 天";
            case AppPrefs.VIEW_WEEK:
                return "週";
            case AppPrefs.VIEW_MONTH:
            default:
                return "月";
        }
    }

    // =========================================================================
    // 1. Profile CRUD & Independent Calendar Checklist / View Mode Storage
    // =========================================================================

    public static List<ShortcutProfile> loadProfiles(Context context) {
        String raw = sp(context).getString(KEY_PROFILES_JSON, "");
        if (TextUtils.isEmpty(raw)) return new ArrayList<>();
        List<ShortcutProfile> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "").trim();
                if (id.isEmpty()) continue;
                out.add(new ShortcutProfile(
                        id,
                        o.optString("label", "專屬行事曆"),
                        o.optString("emoji", "🗓️"),
                        o.optInt("color", PRESET_COLORS[0]),
                        o.optInt("viewMode", AppPrefs.VIEW_MONTH)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void saveProfilesList(Context context, List<ShortcutProfile> list) {
        JSONArray arr = new JSONArray();
        for (ShortcutProfile p : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("label", p.label);
                o.put("emoji", p.emoji);
                o.put("color", p.accentColor);
                o.put("viewMode", p.defaultViewMode);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        sp(context).edit().putString(KEY_PROFILES_JSON, arr.toString()).apply();
    }

    public static ShortcutProfile getProfile(Context context, String profileId) {
        if (TextUtils.isEmpty(profileId)) return null;
        for (ShortcutProfile p : loadProfiles(context)) {
            if (profileId.equals(p.id)) return p;
        }
        return null;
    }

    public static ShortcutProfile createProfile(
            Context context,
            String label,
            String emoji,
            int accentColor,
            int viewMode,
            Set<String> initialHiddenCalendars) {
        SharedPreferences prefs = sp(context);
        int seq = prefs.getInt(KEY_SEQ, 1);
        String id = "sc_" + seq + "_" + (System.currentTimeMillis() % 100000L);
        ShortcutProfile created = new ShortcutProfile(id, label, emoji, accentColor, viewMode);

        List<ShortcutProfile> all = loadProfiles(context);
        all.add(created);
        saveProfilesList(context, all);

        Set<String> cleanHidden = initialHiddenCalendars == null
                ? new HashSet<>() : new HashSet<>(initialHiddenCalendars);
        prefs.edit()
                .putInt(KEY_SEQ, seq + 1)
                .putStringSet(PREFIX_HIDDEN + id, cleanHidden)
                .putInt(PREFIX_VIEW_MODE + id, created.defaultViewMode)
                .apply();

        syncDynamicShortcuts(context);
        return created;
    }

    public static ShortcutProfile updateProfileMeta(
            Context context,
            String profileId,
            String newLabel,
            String newEmoji,
            int newAccentColor,
            int newViewMode) {
        List<ShortcutProfile> all = loadProfiles(context);
        ShortcutProfile updated = null;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(profileId)) {
                updated = new ShortcutProfile(profileId, newLabel, newEmoji, newAccentColor, newViewMode);
                all.set(i, updated);
                break;
            }
        }
        if (updated == null) return null;
        saveProfilesList(context, all);
        sp(context).edit().putInt(PREFIX_VIEW_MODE + profileId, updated.defaultViewMode).apply();

        try {
            ShortcutManager sm = context.getSystemService(ShortcutManager.class);
            if (sm != null) {
                sm.updateShortcuts(Collections.singletonList(buildShortcutInfo(context, updated)));
            }
        } catch (Exception ignored) {
        }
        syncDynamicShortcuts(context);
        return updated;
    }

    public static void deleteProfile(Context context, String profileId) {
        if (TextUtils.isEmpty(profileId)) return;
        setShownAsApp(context, profileId, false);
        List<ShortcutProfile> all = loadProfiles(context);
        all.removeIf(p -> profileId.equals(p.id));
        saveProfilesList(context, all);
        sp(context).edit()
                .remove(PREFIX_HIDDEN + profileId)
                .remove(PREFIX_VIEW_MODE + profileId)
                .apply();
        try {
            ShortcutManager sm = context.getSystemService(ShortcutManager.class);
            if (sm != null) {
                sm.removeDynamicShortcuts(Collections.singletonList(profileId));
                sm.disableShortcuts(Collections.singletonList(profileId), "此行事曆捷徑分身已刪除");
            }
        } catch (Exception ignored) {
        }
        syncDynamicShortcuts(context);
    }

    public static int getViewMode(Context context, String profileId) {
        ShortcutProfile p = getProfile(context, profileId);
        int def = p != null ? p.defaultViewMode : AppPrefs.VIEW_MONTH;
        return clampViewMode(sp(context).getInt(PREFIX_VIEW_MODE + profileId, def));
    }

    public static void setViewMode(Context context, String profileId, int mode) {
        if (TextUtils.isEmpty(profileId)) return;
        sp(context).edit().putInt(PREFIX_VIEW_MODE + profileId, clampViewMode(mode)).apply();
    }

    public static Set<String> getHiddenCalendars(Context context, String profileId) {
        if (TextUtils.isEmpty(profileId)) return AppPrefs.getAppHiddenCalendars(context);
        return new HashSet<>(sp(context).getStringSet(PREFIX_HIDDEN + profileId, Collections.emptySet()));
    }

    public static void setCalendarHidden(Context context, String profileId, String key, boolean hidden) {
        if (TextUtils.isEmpty(profileId) || TextUtils.isEmpty(key)) return;
        Set<String> set = getHiddenCalendars(context, profileId);
        if (hidden) {
            set.add(key);
        } else {
            set.remove(key);
        }
        sp(context).edit().putStringSet(PREFIX_HIDDEN + profileId, set).apply();
    }

    public static void setCalendarKeysHidden(
            Context context, String profileId, Collection<String> keys, boolean hidden) {
        if (TextUtils.isEmpty(profileId) || keys == null || keys.isEmpty()) return;
        Set<String> set = getHiddenCalendars(context, profileId);
        if (hidden) {
            set.addAll(keys);
        } else {
            set.removeAll(keys);
        }
        sp(context).edit().putStringSet(PREFIX_HIDDEN + profileId, set).apply();
    }

    public static boolean isVisibleInAnyShortcut(Context context, String calendarKey) {
        if (TextUtils.isEmpty(calendarKey)) return false;
        List<ShortcutProfile> all = loadProfiles(context);
        if (all.isEmpty()) return false;
        for (ShortcutProfile p : all) {
            if (!getHiddenCalendars(context, p.id).contains(calendarKey)) {
                return true;
            }
        }
        return false;
    }

    public static int countVisibleCalendars(Context context, String profileId) {
        List<ReorderableCalendarList.CalendarRow> all = ReorderableCalendarList.loadListedCalendars(context);
        Set<String> hidden = getHiddenCalendars(context, profileId);
        int vis = 0;
        for (ReorderableCalendarList.CalendarRow r : all) {
            if (r.synced && !hidden.contains(r.key)) vis++;
        }
        return vis;
    }

    // =========================================================================
    // 2. Launcher Pinned Shortcut & Adaptive Icon Generator
    // =========================================================================

    public static Intent buildLaunchIntent(Context context, String profileId) {
        return new Intent(context, ShortcutCalendarActivity.class)
                .setAction(ShortcutCalendarActivity.ACTION_OPEN_SHORTCUT)
                .setData(Uri.parse("kmcal://shortcut/" + profileId))
                .putExtra(ShortcutCalendarActivity.EXTRA_SHORTCUT_ID, profileId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    public static void openShortcutPreview(Context context, String profileId) {
        context.startActivity(buildLaunchIntent(context, profileId));
    }

    public static boolean requestPinToHomeScreen(Context context, ShortcutProfile profile) {
        if (profile == null) return false;
        try {
            ShortcutManager sm = context.getSystemService(ShortcutManager.class);
            if (sm == null || !sm.isRequestPinShortcutSupported()) {
                Toast.makeText(context, "目前的桌面啟動器不支援自動釘選捷徑圖示", Toast.LENGTH_LONG).show();
                return false;
            }
            ShortcutInfo info = buildShortcutInfo(context, profile);
            sm.updateShortcuts(Collections.singletonList(info));
            return sm.requestPinShortcut(info, null);
        } catch (Exception e) {
            Toast.makeText(context, "建立桌面捷徑失敗：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** What a launcher gets that asks for a shortcut (Intent.ACTION_CREATE_SHORTCUT), in the new and in the old form. */
    @SuppressWarnings("deprecation")
    static Intent createPickResult(Context context, ShortcutProfile profile) {
        Intent result = null;
        try {
            ShortcutManager sm = context.getSystemService(ShortcutManager.class);
            if (sm != null) result = sm.createShortcutResultIntent(buildShortcutInfo(context, profile));
        } catch (Exception ignored) {
        }
        if (result == null) result = new Intent();
        return result
                .putExtra(Intent.EXTRA_SHORTCUT_INTENT, buildLaunchIntent(context, profile.id))
                .putExtra(Intent.EXTRA_SHORTCUT_NAME, profile.label)
                .putExtra(Intent.EXTRA_SHORTCUT_ICON, roundIcon(renderShortcutBitmap(profile)));
    }

    // Entries in the app list: aliases of ShortcutCalendarActivity that are off until the user wants one.
    // Every launcher can open an app by a gesture, not every one can open a shortcut.

    private static ComponentName appEntry(Context context, int number) {
        return new ComponentName(context, ShortcutProfileManager.class.getPackage().getName() + ".ViewApp" + number);
    }

    static String appEntryName(Context context, int number) {
        return context.getString(R.string.view_app_name, number);
    }

    /** @return 1 to {@link #APP_ENTRIES}, or 0 when it is not in the app list */
    static int appEntryOf(Context context, String profileId) {
        for (int n = 1; n <= APP_ENTRIES; n++) {
            if (!TextUtils.isEmpty(profileId) && profileId.equals(sp(context).getString(PREFIX_APP_ENTRY + n, ""))) {
                return n;
            }
        }
        return 0;
    }

    /** @return null when this is no entry of the app list, "" when nothing belongs to it any more */
    static String profileOfAppEntry(Context context, ComponentName component) {
        for (int n = 1; component != null && n <= APP_ENTRIES; n++) {
            if (component.equals(appEntry(context, n))) return sp(context).getString(PREFIX_APP_ENTRY + n, "");
        }
        return null;
    }

    /** @return false when all entries are taken */
    static boolean setShownAsApp(Context context, String profileId, boolean shown) {
        int number = appEntryOf(context, profileId);
        if (shown == number > 0) return true;
        if (shown) {
            for (int n = APP_ENTRIES; n >= 1; n--) {
                if (sp(context).getString(PREFIX_APP_ENTRY + n, "").isEmpty()) number = n;
            }
            if (number == 0) return false;
            sp(context).edit().putString(PREFIX_APP_ENTRY + number, profileId).apply();
        } else {
            sp(context).edit().remove(PREFIX_APP_ENTRY + number).apply();
        }
        syncAppEntries(context);
        return true;
    }

    /** Also needed after a restore: the settings come back, the state of the aliases does not. */
    static void syncAppEntries(Context context) {
        PackageManager pm = context.getPackageManager();
        for (int n = 1; n <= APP_ENTRIES; n++) {
            boolean on = getProfile(context, sp(context).getString(PREFIX_APP_ENTRY + n, "")) != null;
            int wanted = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            try {
                if (pm.getComponentEnabledSetting(appEntry(context, n)) != wanted) {
                    pm.setComponentEnabledSetting(appEntry(context, n), wanted, PackageManager.DONT_KILL_APP);
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    public static void syncDynamicShortcuts(Context context) {
        try {
            ShortcutManager sm = context.getSystemService(ShortcutManager.class);
            if (sm == null) return;
            List<ShortcutProfile> all = loadProfiles(context);
            int max = Math.min(all.size(), Math.max(1, Math.min(4, sm.getMaxShortcutCountPerActivity())));
            List<ShortcutInfo> dyn = new ArrayList<>(max);
            for (int i = 0; i < max; i++) {
                dyn.add(buildShortcutInfo(context, all.get(i)));
            }
            sm.setDynamicShortcuts(dyn);
        } catch (Exception ignored) {
        }
    }

    private static ShortcutInfo buildShortcutInfo(Context context, ShortcutProfile profile) {
        return new ShortcutInfo.Builder(context, profile.id)
                .setActivity(new ComponentName(context, MainActivity.class)) // not one of the entries above
                .setShortLabel(profile.label)
                .setLongLabel(profile.displayTitle())
                .setIcon(Icon.createWithAdaptiveBitmap(renderShortcutBitmap(profile)))
                .setIntent(buildLaunchIntent(context, profile.id))
                .build();
    }

    /**
     * Renders a 288x288 adaptive launcher icon bitmap (108dp @ xxhdpi, 72dp inner safe zone)
     * featuring the chosen accent background, a crisp white mini-calendar card, and the emoji/badge.
     */
    private static Bitmap renderShortcutBitmap(ShortcutProfile profile) {
        final String emoji = profile.emoji;
        final String label = profile.label;
        final int accentColor = profile.accentColor;
        final int size = 288;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        // Full-bleed adaptive background
        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(accentColor | 0xFF000000);
        c.drawRect(0, 0, size, size, bgPaint);

        // Inner calendar card within 66% adaptive safe zone (76..212)
        RectF card = new RectF(78f, 80f, 210f, 212f);
        Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowPaint.setColor(0x26000000);
        c.drawRoundRect(new RectF(card.left, card.top + 5f, card.right, card.bottom + 5f), 28f, 28f, shadowPaint);

        Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardPaint.setColor(0xFFFFFFFF);
        c.drawRoundRect(card, 28f, 28f, cardPaint);

        // Top binder accent bar + 2 rings
        Paint topBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        topBarPaint.setColor(0x22000000);
        c.drawRoundRect(new RectF(card.left + 14f, card.top + 12f, card.right - 14f, card.top + 24f),
                6f, 6f, topBarPaint);

        // Center emoji or first character
        String glyph = !TextUtils.isEmpty(emoji) ? emoji.trim()
                : (!TextUtils.isEmpty(label) ? label.trim().substring(0, 1) : "📅");
        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setColor(accentColor | 0xFF000000);
        textPaint.setTextSize(68f);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textCenterY = card.centerY() + 10f - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(glyph, card.centerX(), textCenterY, textPaint);

        return bmp;
    }

    /** The middle of an adaptive icon as a circle, for launchers that take a plain picture. */
    private static Bitmap roundIcon(Bitmap adaptive) {
        final int size = 144;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Path circle = new Path();
        circle.addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW);
        c.clipPath(circle);
        int edge = adaptive.getWidth() / 6; // 18 of 108 dp
        c.drawBitmap(adaptive, new Rect(edge, edge, adaptive.getWidth() - edge, adaptive.getHeight() - edge),
                new Rect(0, 0, size, size), new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    // =========================================================================
    // 3. Create / Edit Shortcut Profile Dialog
    // =========================================================================

    public static void showCreateOrEditDialog(
            Activity activity,
            AppTheme.Palette palette,
            ShortcutProfile existing,
            DialogCallback callback) {

        final boolean isNew = (existing == null);
        final String[] chosenEmoji = {isNew ? PRESET_EMOJIS[0] : existing.emoji};
        final int[] chosenColor = {isNew ? PRESET_COLORS[0] : existing.accentColor};
        final int[] chosenViewMode = {isNew ? AppPrefs.VIEW_MONTH : existing.defaultViewMode};
        // 0 = 先全不選（進去自己勾）, 1 = 複製目前主行事曆勾選, 2 = 全部勾選
        final int[] initListMode = {0};

        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 18);
        root.setPadding(pad, dp(activity, 14), pad, dp(activity, 8));
        root.setBackground(Glass.insideDialog(palette, 0));
        scroll.addView(root);

        // Live Icon + Name Preview Banner
        LinearLayout previewBox = new LinearLayout(activity);
        previewBox.setOrientation(LinearLayout.HORIZONTAL);
        previewBox.setGravity(Gravity.CENTER_VERTICAL);
        previewBox.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        GradientDrawable prevBg = new GradientDrawable();
        prevBg.setCornerRadius(dp(activity, 14));
        prevBg.setColor(palette.bgCell);
        prevBg.setStroke(Math.max(1, dp(activity, 1)), palette.divider);
        previewBox.setBackground(prevBg);

        final TextView previewBadge = new TextView(activity);
        previewBadge.setGravity(Gravity.CENTER);
        previewBadge.setTextSize(20f);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(activity, 44), dp(activity, 44));
        badgeLp.setMarginEnd(dp(activity, 12));
        previewBox.addView(previewBadge, badgeLp);

        LinearLayout previewTextCol = new LinearLayout(activity);
        previewTextCol.setOrientation(LinearLayout.VERTICAL);
        final TextView previewTitle = new TextView(activity);
        previewTitle.setTextSize(15.5f);
        previewTitle.setTypeface(Typeface.DEFAULT_BOLD);
        previewTitle.setTextColor(palette.textPrimary);
        previewTextCol.addView(previewTitle);

        TextView previewSub = new TextView(activity);
        previewSub.setText("專屬桌面捷徑 · 獨立記憶顯示清單（離開後不影響主行事曆）");
        previewSub.setTextSize(11.5f);
        previewSub.setTextColor(palette.textSecondary);
        previewTextCol.addView(previewSub);
        previewBox.addView(previewTextCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(previewBox);

        // 1. Name Input
        root.addView(makeSectionLabel(activity, palette, "捷徑名稱（顯示於手機主畫面圖示下方）"));
        final EditText nameInput = new EditText(activity);
        nameInput.setHint("例如：工作專用、Notion 專案、家庭行程");
        nameInput.setText(isNew ? "" : existing.label);
        nameInput.setSingleLine(true);
        nameInput.setTextSize(14.5f);
        nameInput.setTextColor(palette.textPrimary);
        nameInput.setHintTextColor(palette.textDim);
        root.addView(nameInput);

        final Runnable refreshPreview = () -> {
            GradientDrawable iconBg = new GradientDrawable();
            iconBg.setCornerRadius(dp(activity, 12));
            iconBg.setColor(chosenColor[0]);
            previewBadge.setBackground(iconBg);
            previewBadge.setText(chosenEmoji[0]);
            String rawName = nameInput.getText().toString().trim();
            previewTitle.setText(rawName.isEmpty() ? "專屬行事曆" : rawName);
        };
        nameInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                refreshPreview.run();
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });

        // 2. Emoji Picker Row
        root.addView(makeSectionLabel(activity, palette, "圖示符號"));
        final LinearLayout emojiRow = new LinearLayout(activity);
        emojiRow.setOrientation(LinearLayout.HORIZONTAL);
        final Runnable[] rebuildEmojiRow = new Runnable[1];
        rebuildEmojiRow[0] = () -> {
            emojiRow.removeAllViews();
            for (String em : PRESET_EMOJIS) {
                boolean sel = em.equals(chosenEmoji[0]);
                TextView chip = makeChip(activity, palette, em, sel, () -> {
                    chosenEmoji[0] = em;
                    rebuildEmojiRow[0].run();
                    refreshPreview.run();
                });
                chip.setTextSize(17f);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(dp(activity, 6));
                emojiRow.addView(chip, lp);
            }
        };
        rebuildEmojiRow[0].run();
        root.addView(wrapHScroll(activity, emojiRow));

        // 3. Accent Color Picker Row
        root.addView(makeSectionLabel(activity, palette, "圖示底色"));
        final LinearLayout colorRow = new LinearLayout(activity);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        final Runnable[] rebuildColorRow = new Runnable[1];
        rebuildColorRow[0] = () -> {
            colorRow.removeAllViews();
            for (int col : PRESET_COLORS) {
                boolean sel = (col | 0xFF000000) == (chosenColor[0] | 0xFF000000);
                TextView swatch = new TextView(activity);
                swatch.setText(sel ? "✓" : "");
                swatch.setTextColor(0xFFFFFFFF);
                swatch.setTypeface(Typeface.DEFAULT_BOLD);
                swatch.setGravity(Gravity.CENTER);
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                gd.setColor(col | 0xFF000000);
                if (sel) {
                    gd.setStroke(dp(activity, 3), palette.textPrimary);
                }
                swatch.setBackground(gd);
                swatch.setOnClickListener(v -> {
                    chosenColor[0] = col;
                    rebuildColorRow[0].run();
                    refreshPreview.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 36));
                lp.setMarginEnd(dp(activity, 8));
                colorRow.addView(swatch, lp);
            }
        };
        rebuildColorRow[0].run();
        root.addView(wrapHScroll(activity, colorRow));

        // 4. Default View Mode Picker
        root.addView(makeSectionLabel(activity, palette, "點開此捷徑時的預設檢視模式"));
        final LinearLayout viewRow = new LinearLayout(activity);
        viewRow.setOrientation(LinearLayout.HORIZONTAL);
        final int[] viewModes = {
                AppPrefs.VIEW_MONTH, AppPrefs.VIEW_WEEK, AppPrefs.VIEW_DAY_3,
                AppPrefs.VIEW_DAY_1, AppPrefs.VIEW_SCHEDULE
        };
        final Runnable[] rebuildViewRow = new Runnable[1];
        rebuildViewRow[0] = () -> {
            viewRow.removeAllViews();
            for (int vm : viewModes) {
                boolean sel = (chosenViewMode[0] == vm);
                TextView chip = makeChip(activity, palette, viewModeLabel(vm), sel, () -> {
                    chosenViewMode[0] = vm;
                    rebuildViewRow[0].run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(dp(activity, 6));
                viewRow.addView(chip, lp);
            }
        };
        rebuildViewRow[0].run();
        root.addView(wrapHScroll(activity, viewRow));

        // 5. Initial Calendar Checklist Seed (only on creation)
        if (isNew) {
            root.addView(makeSectionLabel(activity, palette, "初始顯示日曆清單"));
            final LinearLayout seedRow = new LinearLayout(activity);
            seedRow.setOrientation(LinearLayout.HORIZONTAL);
            final String[] seedLabels = {
                    "先清空（進去自己勾）",
                    "複製主行事曆目前勾選",
                    "全部勾選"
            };
            final Runnable[] rebuildSeedRow = new Runnable[1];
            rebuildSeedRow[0] = () -> {
                seedRow.removeAllViews();
                for (int i = 0; i < seedLabels.length; i++) {
                    final int idx = i;
                    TextView chip = makeChip(activity, palette, seedLabels[i], initListMode[0] == idx, () -> {
                        initListMode[0] = idx;
                        rebuildSeedRow[0].run();
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.setMarginEnd(dp(activity, 6));
                    seedRow.addView(chip, lp);
                }
            };
            rebuildSeedRow[0].run();
            root.addView(wrapHScroll(activity, seedRow));
        }

        refreshPreview.run();

        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(palette))
                .setTitle(isNew ? "新增專屬桌面捷徑 Icon" : "編輯桌面捷徑分身")
                .setView(scroll)
                .setPositiveButton(isNew ? "建立並加到主畫面" : "儲存變更", null)
                .setNegativeButton("取消", null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String rawLabel = nameInput.getText().toString().trim();
            if (rawLabel.isEmpty()) {
                Toast.makeText(activity, "請輸入捷徑名稱（例如：工作專用）", Toast.LENGTH_SHORT).show();
                nameInput.requestFocus();
                return;
            }
            ShortcutProfile saved;
            if (isNew) {
                Set<String> initHidden;
                if (initListMode[0] == 0) {
                    initHidden = new HashSet<>();
                    for (ReorderableCalendarList.CalendarRow r : ReorderableCalendarList.loadOrderedCalendars(activity)) {
                        initHidden.add(r.key);
                    }
                } else if (initListMode[0] == 1) {
                    initHidden = AppPrefs.getAppHiddenCalendars(activity);
                } else {
                    initHidden = Collections.emptySet();
                }
                saved = createProfile(activity, rawLabel, chosenEmoji[0], chosenColor[0],
                        chosenViewMode[0], initHidden);
                requestPinToHomeScreen(activity, saved);
            } else {
                saved = updateProfileMeta(activity, existing.id, rawLabel, chosenEmoji[0],
                        chosenColor[0], chosenViewMode[0]);
            }
            dialog.dismiss();
            if (callback != null && saved != null) {
                callback.onSaved(saved, isNew);
            }
        }));

        dialog.show();
    }

    private static TextView makeSectionLabel(Context ctx, AppTheme.Palette palette, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(12.2f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(palette.textSecondary);
        tv.setPadding(0, dp(ctx, 10), 0, dp(ctx, 4));
        return tv;
    }

    private static TextView makeChip(
            Context ctx, AppTheme.Palette palette, String label, boolean active, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(12.8f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 14));
        if (active) {
            bg.setColor(palette.drawerActivePill);
            tv.setTextColor(palette.drawerActiveText);
        } else {
            bg.setColor(palette.chipBg);
            bg.setStroke(Math.max(1, dp(ctx, 1)), palette.divider);
            tv.setTextColor(palette.textPrimary);
        }
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static HorizontalScrollView wrapHScroll(Context ctx, View child) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(child);
        return hsv;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
