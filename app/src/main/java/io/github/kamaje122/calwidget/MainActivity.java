package io.github.kamaje122.calwidget;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Main Google-Calendar-inspired Calendar App ("KM 行事曆"):
 * - Supports 5 switchable views: 時間表 (Schedule), 天 (1-Day), 3 天 (3-Day), 週 (Week), 月 (Month)
 * - Traditional Chinese Lunar dates & sexagenary year/month subtitle ("丙午年九月 - 十月")
 * - Slide-out Left Navigation Drawer with Google + Notion calendar checkboxes, theme & week-start toggles
 * - Deep-links seamlessly with Desktop Widgets & WidgetConfigActivity
 */
public class MainActivity extends Activity {

    public static final String EXTRA_TARGET_EPOCH_DAY = "km_target_epoch_day";
    public static final String EXTRA_OPEN_CREATE_EVENT = "km_open_create_event";
    static final String EXTRA_SHARED_TEXT = "km_shared_text";
    static final String EXTRA_SHARED_SUBJECT = "km_shared_subject";
    /** What was said in {@link VoiceEventActivity}, when, which of its events to open (-1: none), and for which calendar. */
    static final String EXTRA_SPOKEN_TEXT = "km_spoken_text";
    static final String EXTRA_SPOKEN_AT = "km_spoken_at";
    static final String EXTRA_SPOKEN_INDEX = "km_spoken_index";
    static final String EXTRA_SPOKEN_CALENDAR = "km_spoken_calendar";
    public static final String EXTRA_OPEN_DAY_OVERVIEW = "km_open_day_overview";
    public static final String EXTRA_FORCE_VIEW_MODE = "km_force_view_mode";
    public static final String EXTRA_SOURCE_WIDGET_ID = "km_source_widget_id";
    public static final String EXTRA_DISMISS_NOTIF_ID = "km_dismiss_notif_id";

    private static final int REQ_PERMISSIONS = 201;
    private static final int REQ_POST_NOTIF_PREVIEW = 202;
    private static final int REQ_VOICE = 203;
    private static final String[] CALENDAR_PERMS = {
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
    };

    private final ExecutorService dataExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int loadGeneration = 0;
    private boolean calendarObserverRegistered = false;

    private AppTheme.Palette palette;
    private int viewMode;
    protected String activeShortcutId = null;
    private LocalDate anchorDate = LocalDate.now();
    private LocalDate timelineBufStart = null;
    private LocalDate timelineBufEnd = null;
    private boolean hasAvailableUpdate = false;

    // Root & Shell Views
    private SlideDrawerLayout drawerLayout;
    private LinearLayout mainRoot;
    private LinearLayout topBar;
    private LinearLayout viewSwitcher;
    private String viewSwitcherLook = "";
    private LinearLayout shortcutModeStrip;
    private TextView topMonthTitle;
    private TextView topLunarSubtitle;
    private TodayBadgeIconView todayBadgeBtn;
    private SettingsBadgeIconView settingsBadgeBtn;
    private LinearLayout syncStatusStrip;
    private TextView syncStatusLabel;
    private LinearLayout permissionBanner;
    /** Shown while the calendar is narrowed down to some events; a tap shows everything again. */
    private TextView focusBanner;
    private Button permissionBtn;
    private FrameLayout viewportFrame;
    private View fabPlus;
    private FrameLayout fabMic;
    private LineIconView fabMicIcon;

    // Calendar Views
    private MonthCalendarView monthView;
    private MultiDayTimelineView timelineView;
    private ScheduleAgendaView scheduleView;

    // Drawer Views
    private ScrollView drawerScroll;
    private LinearLayout drawerContent;

    protected String resolveShortcutProfileIdFromIntent(Intent intent) {
        return null;
    }

    protected boolean isDedicatedShortcutHost() {
        return false;
    }

    public boolean isShortcutMode() {
        return !TextUtils.isEmpty(activeShortcutId);
    }

    public Set<String> getActiveHiddenCalendars() {
        if (isShortcutMode()) {
            return ShortcutProfileManager.getHiddenCalendars(this, activeShortcutId);
        }
        return AppPrefs.getAppHiddenCalendars(this);
    }

    protected void setActiveCalendarHidden(String key, boolean hidden) {
        if (isShortcutMode()) {
            ShortcutProfileManager.setCalendarHidden(this, activeShortcutId, key, hidden);
        } else {
            AppPrefs.setAppCalendarHidden(this, key, hidden);
        }
    }

    protected void setActiveCalendarKeysHidden(java.util.Collection<String> keys, boolean hidden) {
        if (isShortcutMode()) {
            ShortcutProfileManager.setCalendarKeysHidden(this, activeShortcutId, keys, hidden);
        } else {
            AppPrefs.setAppCalendarKeysHidden(this, keys, hidden);
        }
    }

    protected int loadActiveViewMode() {
        if (isShortcutMode()) {
            return ShortcutProfileManager.getViewMode(this, activeShortcutId);
        }
        return AppPrefs.getViewMode(this);
    }

    protected void saveActiveViewMode(int mode) {
        if (isShortcutMode()) {
            ShortcutProfileManager.setViewMode(this, activeShortcutId, mode);
        } else {
            AppPrefs.setViewMode(this, mode);
        }
    }

    private void openSettingsCenter() {
        Intent i = new Intent(this, WidgetConfigActivity.class);
        if (isShortcutMode()) {
            i.putExtra(WidgetConfigActivity.EXTRA_INITIAL_TAB, WidgetConfigActivity.TAB_CALENDARS);
            i.putExtra(WidgetConfigActivity.EXTRA_TARGET_SHORTCUT_ID, activeShortcutId);
        }
        startActivity(i);
    }

    private final Runnable debouncedProviderReload = () -> {
        reloadCalendarData();
        CalendarWidgetProvider.updateAll(getApplicationContext());
    };

    private final ContentObserver calendarContentObserver = new ContentObserver(mainHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            mainHandler.removeCallbacks(debouncedProviderReload);
            mainHandler.postDelayed(debouncedProviderReload, 120L);
        }
    };

    private final WhenUntouched whenUntouched = new WhenUntouched();

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        whenUntouched.onTouch(ev);
        return super.dispatchTouchEvent(ev);
    }

    private final CalendarSyncEngine.StatusListener syncStatusListener =
            new CalendarSyncEngine.StatusListener() {
                @Override
                public void onSyncStateChanged(int state, String message, CalendarSyncEngine.DirtyReport report) {
                    updateSyncStatusBanner(state, message);
                }

                @Override
                public void onSyncCompleted() {
                    reloadCalendarData();
                    rebuildDrawerContent();
                }
            };

    private final CalendarDialogs.Callbacks dialogCallbacks = new CalendarDialogs.Callbacks() {
        @Override
        public void onJumpToDateAndView(LocalDate date, int optionalViewMode) {
            anchorDate = date;
            if (optionalViewMode >= AppPrefs.VIEW_SCHEDULE && optionalViewMode <= AppPrefs.VIEW_MONTH) {
                viewMode = optionalViewMode;
                saveActiveViewMode(viewMode);
                rebuildViewSwitcher();
            }
            reloadCalendarData();
        }

        @Override
        public void onEventsMutated() {
            reloadCalendarData();
        }

        @Override
        public void onRequestWritePermission() {
            requestPermissions(CALENDAR_PERMS, REQ_PERMISSIONS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(AppTheme.activityTheme(this));
        super.onCreate(savedInstanceState);

        // Forward legacy launcher APPWIDGET_CONFIGURE intents cleanly to WidgetConfigActivity
        Intent launchIntent = getIntent();
        if (launchIntent != null && AppWidgetManager.ACTION_APPWIDGET_CONFIGURE.equals(launchIntent.getAction())) {
            Intent fwd = new Intent(this, WidgetConfigActivity.class);
            fwd.putExtras(launchIntent);
            fwd.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
            startActivity(fwd);
            finish();
            return;
        }

        activeShortcutId = resolveShortcutProfileIdFromIntent(launchIntent);
        if (isDedicatedShortcutHost()) {
            if (TextUtils.isEmpty(activeShortcutId)
                    || ShortcutProfileManager.getProfile(this, activeShortcutId) == null) {
                Toast.makeText(this, "此桌面捷徑分身已不存在，請重新建立捷徑", Toast.LENGTH_LONG).show();
                finish();
                return;
            }
        } else {
            ShortcutProfileManager.syncDynamicShortcuts(this);
            ShortcutProfileManager.syncAppEntries(this);
        }

        viewMode = loadActiveViewMode();
        palette = AppTheme.of(this);
        EventReminderManager.ensureChannel(this);

        buildUiHierarchy();
        applyThemeToShell();
        handleIncomingDeepLink(launchIntent);

        List<String> initialPerms = new ArrayList<>();
        if (!CalendarDataRepository.hasReadPermission(this) || !CalendarDataRepository.hasWritePermission(this)) {
            initialPerms.add(Manifest.permission.READ_CALENDAR);
            initialPerms.add(Manifest.permission.WRITE_CALENDAR);
        }
        if (Build.VERSION.SDK_INT >= 33
                && AppPrefs.getNotifMode(this) != AppPrefs.NOTIF_MODE_OFF
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !AppPrefs.hasAskedPostNotifications(this)) {
            AppPrefs.setAskedPostNotifications(this, true);
            initialPerms.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!initialPerms.isEmpty()) {
            requestPermissions(initialPerms.toArray(new String[0]), REQ_PERMISSIONS);
        } else {
            showMissingPermissions();
        }

        // Silent check for GitHub update badge on ⚙️ icon
        AppUpdater.checkLatestRelease(this, new AppUpdater.CheckCallback() {
            @Override
            public void onSuccess(AppUpdater.ReleaseInfo info) {
                hasAvailableUpdate = info.hasNewerUpdate;
                if (settingsBadgeBtn != null) {
                    settingsBadgeBtn.setShowDot(hasAvailableUpdate);
                }
                if (hasAvailableUpdate) rebuildDrawerContent();
            }

            @Override
            public void onError(String message) {
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        CalendarSyncEngine.addListener(syncStatusListener);
        registerCalendarObserverIfPermitted();
    }

    @Override
    protected void onStop() {
        CalendarSyncEngine.removeListener(syncStatusListener);
        unregisterCalendarObserver();
        mainHandler.removeCallbacks(debouncedProviderReload);
        super.onStop();
    }

    private void registerCalendarObserverIfPermitted() {
        if (calendarObserverRegistered || !CalendarDataRepository.hasReadPermission(this)) return;
        try {
            // CRITICAL: AOSP CalendarProvider2.notifyChange() notifies CalendarContract.CONTENT_URI
            // (content://com.android.calendar), NOT /events — register on root CONTENT_URI!
            getContentResolver().registerContentObserver(
                    CalendarContract.CONTENT_URI, true, calendarContentObserver);
            calendarObserverRegistered = true;
        } catch (RuntimeException ignored) {
        }
    }

    private void unregisterCalendarObserver() {
        if (!calendarObserverRegistered) return;
        try {
            getContentResolver().unregisterContentObserver(calendarContentObserver);
        } catch (RuntimeException ignored) {
        }
        calendarObserverRegistered = false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (isDedicatedShortcutHost()) {
            String nextId = resolveShortcutProfileIdFromIntent(intent);
            if (!TextUtils.isEmpty(nextId) && !nextId.equals(activeShortcutId)) {
                if (ShortcutProfileManager.getProfile(this, nextId) == null) {
                    Toast.makeText(this, "此桌面捷徑分身已不存在", Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }
                activeShortcutId = nextId;
                viewMode = loadActiveViewMode();
            }
        }
        refreshShortcutModeStrip();
        handleIncomingDeepLink(intent);
        rebuildDrawerContent();
        reloadCalendarData();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isDedicatedShortcutHost()
                && (TextUtils.isEmpty(activeShortcutId)
                || ShortcutProfileManager.getProfile(this, activeShortcutId) == null)) {
            finish();
            return;
        }
        palette = AppTheme.of(this);
        if (todayBadgeBtn != null) {
            todayBadgeBtn.setDayNumber(LocalDate.now().getDayOfMonth());
        }
        registerCalendarObserverIfPermitted();
        applyThemeToShell();
        refreshShortcutModeStrip();
        rebuildDrawerContent();
        reloadCalendarData();
        EventReminderManager.scheduleAsync(this);
        EventAlarmActivity.openIfRinging(this);
        // Immediately pull latest Google Calendar updates & flush any pending local changes!
        CalendarSyncEngine.syncOnForegroundResume(this);
        // Pull fresh Notion updates within <1s when returning to the app
        if (NotionManager.hasToken(this)) {
            NotionManager.SyncCallback refreshUiCb = new NotionManager.SyncCallback() {
                @Override
                public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                    reloadCalendarData();
                    rebuildDrawerContent();
                }

                @Override
                public void onError(String errorMessage) {
                }
            };
            NotionManager.ensureFilterViewsUpgradedAsync(this, refreshUiCb);
            NotionManager.refreshEventsOnlyAsync(this, 3_000L, refreshUiCb);
        }
    }

    @Override
    public void onBackPressed() {
        if (drawerLayout != null && drawerLayout.isDrawerOpen()) {
            drawerLayout.closeDrawer();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (GoogleCloudCalendarManager.handleActivityResult(this, requestCode, resultCode, data)) {
            rebuildDrawerContent();
            reloadCalendarData();
            return;
        }
        if (requestCode == REQ_VOICE) {
            if (resultCode == RESULT_OK) handleIncomingDeepLink(data); // onResume follows and loads that day
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        registerCalendarObserverIfPermitted();
        CalendarWidgetProvider.updateAll(this);
        EventReminderManager.scheduleAsync(this);
        if (requestCode == REQ_POST_NOTIF_PREVIEW && EventReminderManager.canPostNotifications(this)) {
            triggerTestNotificationPreview();
        }
        rebuildDrawerContent();
        reloadCalendarData();
        if (requestCode == REQ_PERMISSIONS) showMissingPermissions();
    }

    /** Once after every update, because the phone may have taken something back. */
    private void showMissingPermissions() {
        if (EventAlarmService.current() == null && Permissions.isDue(this)) {
            startActivity(new Intent(this, PermissionsActivity.class));
        }
    }

    private void handleIncomingDeepLink(Intent intent) {
        if (intent == null) return;
        if (intent.hasExtra(EXTRA_DISMISS_NOTIF_ID)) {
            int nid = intent.getIntExtra(EXTRA_DISMISS_NOTIF_ID, 0);
            intent.removeExtra(EXTRA_DISMISS_NOTIF_ID);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nid != 0) nm.cancel(nid);
            EventReminderManager.syncGroupSummary(this);
        }
        if (intent.hasExtra(EXTRA_TARGET_EPOCH_DAY)) {
            long epoch = intent.getLongExtra(EXTRA_TARGET_EPOCH_DAY, LocalDate.now().toEpochDay());
            anchorDate = LocalDate.ofEpochDay(epoch);
            intent.removeExtra(EXTRA_TARGET_EPOCH_DAY);
        }

        if (intent.hasExtra(EXTRA_FORCE_VIEW_MODE)) {
            int forced = intent.getIntExtra(EXTRA_FORCE_VIEW_MODE, viewMode);
            intent.removeExtra(EXTRA_FORCE_VIEW_MODE);
            if (forced >= AppPrefs.VIEW_SCHEDULE && forced <= AppPrefs.VIEW_MONTH) {
                viewMode = forced;
                saveActiveViewMode(viewMode);
                rebuildViewSwitcher();
            }
        }

        final int sourceWidgetId = intent.getIntExtra(EXTRA_SOURCE_WIDGET_ID, -1);
        intent.removeExtra(EXTRA_SOURCE_WIDGET_ID);

        final CalendarEvent tappedEvent = CalendarEvent.fromIntent(intent);
        if (tappedEvent != null) {
            intent.removeExtra(CalendarEvent.EXTRA_HAS_EVENT);
            showSoon(() -> CalendarDialogs.showEventDetailDialog(
                    this, tappedEvent, palette, dialogCallbacks));
        } else if (intent.hasExtra(EXTRA_SHARED_TEXT)) {
            final String sharedText = intent.getStringExtra(EXTRA_SHARED_TEXT);
            final String sharedSubject = intent.getStringExtra(EXTRA_SHARED_SUBJECT);
            intent.removeExtra(EXTRA_SHARED_TEXT);
            showSoon(() -> CalendarDialogs.showCreateFromSharedText(
                    this, sharedSubject, sharedText, palette, dialogCallbacks));
        } else if (intent.hasExtra(EXTRA_SPOKEN_TEXT)) {
            final String said = intent.getStringExtra(EXTRA_SPOKEN_TEXT);
            final String calendar = intent.getStringExtra(EXTRA_SPOKEN_CALENDAR);
            final int index = intent.getIntExtra(EXTRA_SPOKEN_INDEX, -1);
            final LocalDateTime at = LocalDateTime.parse(intent.getStringExtra(EXTRA_SPOKEN_AT));
            intent.removeExtra(EXTRA_SPOKEN_TEXT);
            showSoon(() -> {
                List<SpokenEvents.Item> items = SpokenEvents.parse(said, at, LunarCalendarHelper::next).items;
                CalendarDialogs.showCreateFromSpoken(this, index >= 0 && index < items.size() ? items.get(index) : null,
                        SpokenEvents.titleOnly(said), calendar, anchorDate, palette, dialogCallbacks);
            });
        } else if (intent.getBooleanExtra(EXTRA_OPEN_CREATE_EVENT, false)) {
            intent.removeExtra(EXTRA_OPEN_CREATE_EVENT);
            showSoon(() -> CalendarDialogs.showCreateEventDialog(
                    this, anchorDate, -1, palette, dialogCallbacks));
        } else if (intent.getBooleanExtra(EXTRA_OPEN_DAY_OVERVIEW, false)) {
            intent.removeExtra(EXTRA_OPEN_DAY_OVERVIEW);
            final LocalDate targetDay = anchorDate;
            dataExecutor.execute(() -> {
                Set<String> hidden = sourceWidgetId > 0
                        ? CalendarWidgetProvider.hiddenCalendars(getApplicationContext(), sourceWidgetId)
                        : getActiveHiddenCalendars();
                List<CalendarEvent> dayList = CalendarDataRepository.loadEventsInRange(
                        getApplicationContext(), targetDay, targetDay, hidden);
                if (sourceWidgetId > 0
                        && !CalendarWidgetProvider.showAllDay(getApplicationContext(), sourceWidgetId)) {
                    List<CalendarEvent> timedOnly = new ArrayList<>();
                    for (CalendarEvent ce : dayList) {
                        if (!ce.allDay) timedOnly.add(ce);
                    }
                    dayList = timedOnly;
                }
                final List<CalendarEvent> finalDayList = dayList;
                showSoon(() -> CalendarDialogs.showDayOverviewDialog(
                        MainActivity.this, targetDay, finalDayList, palette, dialogCallbacks));
            });
        }
    }

    /** Once the screen is there, unless it has been closed again. */
    private void showSoon(Runnable dialog) {
        mainHandler.post(() -> {
            if (!Screens.isGone(this)) dialog.run();
        });
    }

    private void buildUiHierarchy() {
        drawerLayout = new SlideDrawerLayout(this);
        drawerLayout.setFitsSystemWindows(true);

        // ================= MAIN CONTENT AREA =================
        mainRoot = new LinearLayout(this);
        mainRoot.setOrientation(LinearLayout.VERTICAL);

        // 1. Top App Bar (matches Google Calendar screenshot)
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(8), dp(10), dp(6));

        HamburgerIconView menuBtn = new HamburgerIconView(this);
        menuBtn.setContentDescription("開啟選單");
        menuBtn.setOnClickListener(v -> drawerLayout.openDrawer());
        topBar.addView(menuBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(6), dp(2), dp(8), dp(2));
        titleCol.setOnClickListener(v -> CalendarDialogs.showMonthYearPickerDialog(
                this, YearMonth.from(anchorDate), palette, dialogCallbacks));

        topMonthTitle = new TextView(this);
        topMonthTitle.setTextSize(24f);
        topMonthTitle.setIncludeFontPadding(false);
        topMonthTitle.setTypeface(AppTheme.titleTypeface());
        topMonthTitle.setSingleLine(true);
        titleCol.addView(topMonthTitle);

        topLunarSubtitle = new TextView(this);
        topLunarSubtitle.setTextSize(12f);
        topLunarSubtitle.setSingleLine(true);
        titleCol.addView(topLunarSubtitle);

        topBar.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 1-Tap Monochrome (Pure Black & White) Toggle button ("◐")
        MonochromeToggleIconView monoBtn = new MonochromeToggleIconView(this);
        monoBtn.setContentDescription("一鍵切換極簡黑白／彩色模式");
        monoBtn.setOnClickListener(v -> toggleMonochromeMode());
        topBar.addView(monoBtn, new LinearLayout.LayoutParams(dp(36), dp(42)));

        // Search icon button
        SearchIconView searchBtn = new SearchIconView(this);
        searchBtn.setContentDescription("搜尋行程");
        searchBtn.setOnClickListener(v -> CalendarDialogs.showSearchDialog(
                this, getActiveHiddenCalendars(), palette, dialogCallbacks));
        topBar.addView(searchBtn, new LinearLayout.LayoutParams(dp(36), dp(42)));

        // 1-Tap Instant Cloud Sync icon button ("↻")
        RefreshIconView syncNowBtn = new RefreshIconView(this);
        syncNowBtn.setContentDescription("立即雙向同步 Google 與 Notion");
        syncNowBtn.setOnClickListener(v -> triggerManualInstantSync());
        topBar.addView(syncNowBtn, new LinearLayout.LayoutParams(dp(36), dp(42)));

        // Today "[26]" icon button
        todayBadgeBtn = new TodayBadgeIconView(this, LocalDate.now().getDayOfMonth());
        todayBadgeBtn.setContentDescription("回到今天");
        todayBadgeBtn.setOnClickListener(v -> {
            anchorDate = LocalDate.now();
            reloadCalendarData();
        });
        topBar.addView(todayBadgeBtn, new LinearLayout.LayoutParams(dp(36), dp(42)));

        // Settings Center button
        settingsBadgeBtn = new SettingsBadgeIconView(this);
        settingsBadgeBtn.setContentDescription("開啟設定中心");
        settingsBadgeBtn.setOnClickListener(v -> openSettingsCenter());
        topBar.addView(settingsBadgeBtn, new LinearLayout.LayoutParams(dp(36), dp(42)));

        for (int i = 0; i < topBar.getChildCount(); i++) {
            View child = topBar.getChildAt(i);
            if (child != titleCol) applyPressFeedback(child, true);
        }

        mainRoot.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1-tap view switcher
        viewSwitcher = new LinearLayout(this);
        viewSwitcher.setOrientation(LinearLayout.HORIZONTAL);
        viewSwitcher.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams vsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        vsLp.setMargins(dp(12), 0, dp(12), dp(8));
        mainRoot.addView(viewSwitcher, vsLp);

        // 1A. Dedicated Shortcut Workspace Mode Strip (only shown when opened via a Home-Screen Shortcut Icon)
        shortcutModeStrip = new LinearLayout(this);
        shortcutModeStrip.setOrientation(LinearLayout.HORIZONTAL);
        shortcutModeStrip.setGravity(Gravity.CENTER_VERTICAL);
        shortcutModeStrip.setPadding(dp(12), dp(5), dp(10), dp(5));
        shortcutModeStrip.setVisibility(View.GONE);
        mainRoot.addView(shortcutModeStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshShortcutModeStrip();

        // 1B. Live Cloud Sync Verification & Battery-Saver Warning Strip
        syncStatusStrip = new LinearLayout(this);
        syncStatusStrip.setOrientation(LinearLayout.HORIZONTAL);
        syncStatusStrip.setGravity(Gravity.CENTER_VERTICAL);
        syncStatusStrip.setPadding(dp(14), dp(6), dp(14), dp(6));
        syncStatusStrip.setVisibility(View.GONE);
        syncStatusStrip.setOnClickListener(v ->
                CalendarSyncEngine.showSyncDiagnosticsDialog(this, palette));

        syncStatusLabel = new TextView(this);
        syncStatusLabel.setTextSize(12.2f);
        syncStatusLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        syncStatusStrip.addView(syncStatusLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mainRoot.addView(syncStatusStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Optional Permission Onboarding Strip
        focusBanner = new TextView(this);
        focusBanner.setTextSize(14f);
        focusBanner.setGravity(Gravity.CENTER_VERTICAL);
        focusBanner.setPadding(dp(16), dp(10), dp(16), dp(10));
        focusBanner.setVisibility(View.GONE);
        focusBanner.setOnClickListener(v -> {
            FocusFilter.clear();
            reloadCalendarData();
        });
        mainRoot.addView(focusBanner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        permissionBanner = new LinearLayout(this);
        permissionBanner.setOrientation(LinearLayout.HORIZONTAL);
        permissionBanner.setGravity(Gravity.CENTER_VERTICAL);
        permissionBanner.setPadding(dp(14), dp(8), dp(14), dp(8));
        permissionBanner.setVisibility(View.GONE);

        TextView permLabel = new TextView(this);
        permLabel.setText("請授權系統行事曆或連接 Notion 以顯示行程");
        permLabel.setTextSize(13f);
        permissionBanner.addView(permLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button permBtn = new Button(this);
        permBtn.setText("授權／連接");
        permBtn.setTextSize(12.5f);
        permBtn.setAllCaps(false);
        permBtn.setOnClickListener(v -> {
            if (!CalendarDataRepository.hasReadPermission(this)) {
                requestPermissions(CALENDAR_PERMS, REQ_PERMISSIONS);
            } else {
                openSettingsCenter();
            }
        });
        permissionBanner.addView(permBtn);
        permissionBtn = permBtn;
        mainRoot.addView(permissionBanner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Viewport + Floating '+' Squircle Action Button
        FrameLayout bodyOverlay = new FrameLayout(this);
        viewportFrame = new FrameLayout(this);
        bodyOverlay.addView(viewportFrame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        monthView = new MonthCalendarView(this);
        monthView.setListener(new MonthCalendarView.Listener() {
            @Override
            public void onDayClicked(LocalDate date, List<CalendarEvent> events) {
                anchorDate = date;
                CalendarDialogs.showDayOverviewDialog(MainActivity.this, date, events, palette, dialogCallbacks);
            }

            @Override
            public void onMonthSwiped(int deltaMonths) {
                YearMonth nextYm = YearMonth.from(anchorDate).plusMonths(deltaMonths);
                int day = Math.min(anchorDate.getDayOfMonth(), nextYm.lengthOfMonth());
                anchorDate = nextYm.atDay(day);
                reloadCalendarData();
            }
        });

        timelineView = new MultiDayTimelineView(this);
        timelineView.setListener(new MultiDayTimelineView.Listener() {
            @Override
            public void onStatusClicked(CalendarEvent event) {
                CalendarDialogs.showStatusMenu(MainActivity.this, event, palette,
                        () -> onEventClicked(event), () -> timelineView.invalidate(), dialogCallbacks, null);
            }

            @Override
            public void onEventClicked(CalendarEvent event) {
                CalendarDialogs.showEventDetailDialog(MainActivity.this, event, palette, dialogCallbacks);
            }

            @Override
            public void onSettleClicked(CalendarEvent event) {
                TentativeActions.settleNow(MainActivity.this, event, () -> onEventClicked(event), dialogCallbacks);
            }

            @Override
            public void onDayHeaderClicked(LocalDate date) {
                anchorDate = date;
                if (viewMode != AppPrefs.VIEW_DAY_1) {
                    viewMode = AppPrefs.VIEW_DAY_1;
                    saveActiveViewMode(viewMode);
                    rebuildViewSwitcher();
                    reloadCalendarData();
                } else {
                    CalendarDialogs.showCreateEventDialog(MainActivity.this, date, -1, palette, dialogCallbacks);
                }
            }

            @Override
            public void onEmptySlotClicked(LocalDate date, int minuteOfDay) {
                CalendarDialogs.showCreateEventDialog(
                        MainActivity.this, date, minuteOfDay, palette, dialogCallbacks);
            }

            @Override
            public void onSwipePeriod(int deltaDays) {
                anchorDate = anchorDate.plusDays(deltaDays);
                reloadCalendarData();
            }

            @Override
            public void onVisibleStartDateChanged(LocalDate newStartDate, boolean settled) {
                anchorDate = newStartDate;
                updateTopHeaderLabels();
                if (timelineBufStart == null || timelineBufEnd == null
                        || newStartDate.isBefore(timelineBufStart.plusDays(10))
                        || newStartDate.isAfter(timelineBufEnd.minusDays(14))) {
                    reloadTimelineBufferSeamless(newStartDate);
                }
            }

            @Override
            public void onEventDragged(
                    CalendarEvent event,
                    boolean allDay,
                    LocalDate newStartDate,
                    LocalDate newEndDate,
                    long newBeginMillis,
                    long newEndMillis) {
                CalendarDialogs.handleEventDragged(MainActivity.this, event, allDay,
                        newStartDate, newEndDate, newBeginMillis, newEndMillis, palette, dialogCallbacks);
            }
        });

        scheduleView = new ScheduleAgendaView(this);
        scheduleView.setListener(new ScheduleAgendaView.Listener() {
            @Override
            public void onStatusClicked(CalendarEvent event) {
                CalendarDialogs.showStatusMenu(MainActivity.this, event, palette,
                        () -> onEventClicked(event), () -> scheduleView.refreshRows(), dialogCallbacks, null);
            }

            @Override
            public void onEventClicked(CalendarEvent event) {
                CalendarDialogs.showEventDetailDialog(MainActivity.this, event, palette, dialogCallbacks);
            }

            @Override
            public void onSettleClicked(CalendarEvent event) {
                TentativeActions.settleNow(MainActivity.this, event, () -> onEventClicked(event), dialogCallbacks);
            }

            @Override
            public void onEmptyDayClicked(LocalDate date) {
                CalendarDialogs.showCreateEventDialog(MainActivity.this, date, -1, palette, dialogCallbacks);
            }
        });

        fabPlus = new PlusSquircleFabView(this);
        fabPlus.setContentDescription("新增行程");
        fabPlus.setElevation(dp(6));
        fabPlus.setOnClickListener(v ->
                CalendarDialogs.showCreateEventDialog(this, anchorDate, -1, palette, dialogCallbacks));
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM | Gravity.END);
        fabLp.setMargins(0, 0, dp(16), dp(18));
        bodyOverlay.addView(fabPlus, fabLp);

        fabMic = new FrameLayout(this);
        fabMic.setContentDescription("用說的管理行程");
        fabMic.setElevation(dp(5));
        fabMic.setOnClickListener(v -> startActivityForResult(new Intent(this, VoiceEventActivity.class), REQ_VOICE));
        FrameLayout.LayoutParams micLp = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.BOTTOM | Gravity.END);
        micLp.setMargins(0, 0, dp(84), dp(23)); // beside the + button, where it hides no dates
        bodyOverlay.addView(fabMic, micLp);

        mainRoot.addView(bodyOverlay, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ================= LEFT SLIDE-OUT NAVIGATION DRAWER =================
        drawerScroll = new ScrollView(this);
        drawerScroll.setVerticalScrollBarEnabled(false);
        drawerContent = new LinearLayout(this);
        drawerContent.setOrientation(LinearLayout.VERTICAL);
        drawerContent.setPadding(dp(16), dp(18), dp(16), dp(28));
        drawerScroll.addView(drawerContent);

        int drawerW = Math.min(dp(312), Math.round(getResources().getDisplayMetrics().widthPixels * 0.84f));
        drawerLayout.attachViews(mainRoot, drawerScroll, drawerW);
        BackGesture closesDrawer = new BackGesture(this, drawerLayout::closeDrawer);
        drawerLayout.setOnOpenChanged(() -> closesDrawer.setEnabled(drawerLayout.isDrawerOpen()));
        drawerLayout.setBeforeShown(this::finishDrawer);

        setContentView(drawerLayout);
        rebuildDrawerContent();
    }

    private void applyThemeToShell() {
        palette = AppTheme.of(this);
        drawerLayout.setBackgroundColor(palette.bgAppBar);
        mainRoot.setBackgroundColor(palette.bgAppBar);
        topBar.setBackgroundColor(palette.bgAppBar);
        rebuildViewSwitcher();
        topMonthTitle.setTextColor(palette.textPrimary);
        topLunarSubtitle.setTextColor(palette.textSecondary);
        drawerScroll.setBackgroundColor(palette.drawerBg);

        for (int i = 0; i < topBar.getChildCount(); i++) {
            topBar.getChildAt(i).invalidate();
        }
        if (fabPlus != null) {
            fabPlus.invalidate();
            fabMic.setBackground(CalendarDialogs.roundedBg(
                    AppTheme.blend(palette.fabBg, palette.cardElevated, 0.2f), dp(16)));
            if (fabMicIcon != null) fabMic.removeView(fabMicIcon);
            fabMicIcon = new LineIconView(this, LineIconView.MIC, palette.selectedStroke);
            fabMic.addView(fabMicIcon, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            fabMic.setVisibility(Features.on(this, Features.VOICE) ? View.VISIBLE : View.GONE);
        }

        Window win = getWindow();
        if (win != null) {
            win.setStatusBarColor(palette.bgAppBar);
            win.setNavigationBarColor(palette.bgCanvas);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController wic = win.getInsetsController();
                if (wic != null) {
                    int lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    wic.setSystemBarsAppearance(palette.isDark ? 0 : lightMask, lightMask);
                }
            }
        }
    }

    private void refreshShortcutModeStrip() {
        if (shortcutModeStrip == null) return;
        shortcutModeStrip.removeAllViews();
        if (!isShortcutMode()) {
            shortcutModeStrip.setVisibility(View.GONE);
            return;
        }
        ShortcutProfileManager.ShortcutProfile prof =
                ShortcutProfileManager.getProfile(this, activeShortcutId);
        if (prof == null) {
            shortcutModeStrip.setVisibility(View.GONE);
            return;
        }

        shortcutModeStrip.setVisibility(View.VISIBLE);
        int stripBg = palette.isMonochrome
                ? palette.chipBg
                : ((prof.accentColor & 0x00FFFFFF) | (palette.isDark ? 0x33000000 : 0x1E000000));
        shortcutModeStrip.setBackgroundColor(stripBg);

        int visCount = ShortcutProfileManager.countVisibleCalendars(this, activeShortcutId);
        TextView badgeTv = new TextView(this);
        badgeTv.setText(prof.displayTitle() + " · 專屬清單 (" + visCount + ")");
        badgeTv.setTextSize(12.6f);
        badgeTv.setTypeface(Typeface.DEFAULT_BOLD);
        badgeTv.setSingleLine(true);
        badgeTv.setEllipsize(TextUtils.TruncateAt.END);
        badgeTv.setTextColor(palette.textPrimary);
        badgeTv.setOnClickListener(v -> drawerLayout.openDrawer());
        shortcutModeStrip.addView(badgeTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        shortcutModeStrip.addView(makeStripActionChip("勾選清單", true,
                () -> drawerLayout.openDrawer()));
        shortcutModeStrip.addView(makeStripActionChip("編輯", false, () ->
                ShortcutProfileManager.showCreateOrEditDialog(this, palette, prof, (saved, isNew) -> {
                    refreshShortcutModeStrip();
                    rebuildDrawerContent();
                })));
        shortcutModeStrip.addView(makeStripActionChip("✕ 離開", false, this::finish));
    }

    private TextView makeStripActionChip(String text, boolean primary, Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        if (primary) {
            bg.setColor(palette.drawerActivePill);
            tv.setTextColor(palette.drawerActiveText);
        } else {
            bg.setColor(palette.bgCell);
            bg.setStroke(Math.max(1, dp(1)), palette.divider);
            tv.setTextColor(palette.textPrimary);
        }
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(5));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void updateSyncStatusBanner(int state, String message) {
        if (syncStatusStrip == null || syncStatusLabel == null || Screens.isGone(this)) return;
        if (state == CalendarSyncEngine.STATE_IDLE || TextUtils.isEmpty(message)) {
            syncStatusStrip.setVisibility(View.GONE);
            return;
        }
        syncStatusLabel.setText(message);
        if (palette.isMonochrome) {
            syncStatusStrip.setBackgroundColor(palette.chipBg);
            syncStatusLabel.setTextColor(palette.textPrimary);
        } else if (state == CalendarSyncEngine.STATE_SYNCING) {
            syncStatusStrip.setBackgroundColor(palette.chipBg);
            syncStatusLabel.setTextColor(palette.textSecondary);
        } else if (state == CalendarSyncEngine.STATE_SYNCED) {
            syncStatusStrip.setBackgroundColor(palette.isDark ? 0xFF2C3226 : 0xFFEBEFDF);
            syncStatusLabel.setTextColor(palette.isDark ? 0xFFB4C79A : 0xFF4F6330);
        } else {
            syncStatusStrip.setBackgroundColor(palette.isDark ? 0xFF3B2E1E : 0xFFF8EBD7);
            syncStatusLabel.setTextColor(AppTheme.warningText(palette));
        }
        syncStatusStrip.setVisibility(View.VISIBLE);
    }

    private void updateTopHeaderLabels() {
        final int mode = viewMode;
        final boolean startMonday = AppPrefs.isStartWeekOnMonday(this);
        final DayOfWeek firstDow = startMonday ? DayOfWeek.MONDAY : DayOfWeek.SUNDAY;
        final LocalDate anchor = anchorDate;

        LocalDate lunarStart;
        LocalDate lunarEnd;
        if (mode == AppPrefs.VIEW_MONTH) {
            YearMonth ym = YearMonth.from(anchor);
            lunarStart = ym.atDay(1);
            lunarEnd = ym.atEndOfMonth();
        } else if (mode == AppPrefs.VIEW_WEEK) {
            lunarStart = anchor.with(TemporalAdjusters.previousOrSame(firstDow));
            lunarEnd = lunarStart.plusDays(6);
        } else if (mode == AppPrefs.VIEW_DAY_3) {
            lunarStart = anchor;
            lunarEnd = anchor.plusDays(2);
        } else {
            lunarStart = anchor;
            lunarEnd = anchor;
        }

        int curYear = LocalDate.now().getYear();
        String monthText = (anchor.getYear() == curYear)
                ? (anchor.getMonthValue() + "月 ▾")
                : (anchor.getYear() + "年" + anchor.getMonthValue() + "月 ▾");
        topMonthTitle.setText(monthText);
        topLunarSubtitle.setText(LunarCalendarHelper.getRangeHeaderSubtitle(lunarStart, lunarEnd));
    }

    /** Expands the timeline's ±28-day event buffer seamlessly mid-scroll without resetting drag offset. */
    private void reloadTimelineBufferSeamless(LocalDate centerDate) {
        if (Screens.isGone(this)) return;
        final LocalDate bufS = centerDate.minusDays(28);
        final LocalDate bufE = centerDate.plusDays(34);
        timelineBufStart = bufS;
        timelineBufEnd = bufE;
        final int gen = ++loadGeneration;
        final Set<String> hiddenKeys = getActiveHiddenCalendars();
        final AppTheme.Palette pal = palette;

        dataExecutor.execute(() -> {
            List<CalendarEvent> events = CalendarDataRepository.loadEventsInRange(
                    getApplicationContext(), bufS, bufE, hiddenKeys);
            FocusFilter.apply(events);
            mainHandler.post(() -> {
                if (gen != loadGeneration || Screens.isGone(this)) return;
                if (viewMode == AppPrefs.VIEW_DAY_1
                        || viewMode == AppPrefs.VIEW_DAY_3
                        || viewMode == AppPrefs.VIEW_WEEK) {
                    timelineView.updateBufferedEvents(events, pal);
                }
            });
        });
    }

    private void reloadCalendarData() {
        if (Screens.isGone(this)) return; // e.g. Notion has answered after it was closed
        boolean hasPerm = CalendarDataRepository.hasReadPermission(this);
        boolean hasNotion = NotionManager.hasToken(this);
        permissionBanner.setVisibility((!hasPerm && !hasNotion) ? View.VISIBLE : View.GONE);
        if (permissionBanner.getVisibility() == View.VISIBLE) {
            permissionBanner.setBackgroundColor(palette.chipBg);
            ((TextView) permissionBanner.getChildAt(0)).setTextColor(palette.textPrimary);
            GradientDrawable permBg = new GradientDrawable();
            permBg.setCornerRadius(dp(10));
            permBg.setColor(palette.todayFill);
            permissionBtn.setBackground(permBg);
            permissionBtn.setTextColor(palette.todayText);
        }

        focusBanner.setVisibility(FocusFilter.isOn() ? View.VISIBLE : View.GONE);
        focusBanner.setText("只看 " + FocusFilter.label() + "　·　點這裡顯示全部 ✕");
        focusBanner.setBackgroundColor(palette.todayFill);
        focusBanner.setTextColor(palette.todayText);

        final int mode = viewMode;
        final boolean startMonday = AppPrefs.isStartWeekOnMonday(this);
        final DayOfWeek firstDow = startMonday ? DayOfWeek.MONDAY : DayOfWeek.SUNDAY;
        final LocalDate anchor = anchorDate;
        final AppTheme.Palette pal = palette;

        updateTopHeaderLabels();

        LocalDate periodStart = anchor;
        LocalDate queryStart;
        LocalDate queryEnd;

        if (mode == AppPrefs.VIEW_MONTH) {
            YearMonth ym = YearMonth.from(anchor);
            queryStart = ym.atDay(1).with(TemporalAdjusters.previousOrSame(firstDow));
            queryEnd = queryStart.plusDays(41);
        } else if (mode == AppPrefs.VIEW_WEEK) {
            periodStart = anchor.with(TemporalAdjusters.previousOrSame(firstDow));
            queryStart = periodStart.minusDays(28);
            queryEnd = periodStart.plusDays(34);
            timelineBufStart = queryStart;
            timelineBufEnd = queryEnd;
        } else if (mode == AppPrefs.VIEW_DAY_3 || mode == AppPrefs.VIEW_DAY_1) {
            periodStart = anchor;
            queryStart = periodStart.minusDays(28);
            queryEnd = periodStart.plusDays(34);
            timelineBufStart = queryStart;
            timelineBufEnd = queryEnd;
        } else {
            // VIEW_SCHEDULE
            queryStart = anchor.minusDays(60);
            queryEnd = anchor.plusDays(180);
        }

        // Ensure correct active view in viewportFrame
        View desiredView;
        if (mode == AppPrefs.VIEW_MONTH) {
            desiredView = monthView;
        } else if (mode == AppPrefs.VIEW_SCHEDULE) {
            desiredView = scheduleView;
        } else {
            desiredView = timelineView;
        }
        if (viewportFrame.getChildCount() != 1 || viewportFrame.getChildAt(0) != desiredView) {
            viewportFrame.removeAllViews();
            viewportFrame.addView(desiredView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        final int gen = ++loadGeneration;
        final Set<String> hiddenKeys = getActiveHiddenCalendars();
        final LocalDate fStart = queryStart;
        final LocalDate fEnd = queryEnd;
        final LocalDate fPeriodStart = periodStart;

        dataExecutor.execute(() -> {
            List<CalendarEvent> events = CalendarDataRepository.loadEventsInRange(
                    getApplicationContext(), fStart, fEnd, hiddenKeys);
            FocusFilter.apply(events);
            if (mode == AppPrefs.VIEW_DAY_1 || mode == AppPrefs.VIEW_DAY_3) {
                NotionManager.refreshDaysAsync(this, events, fPeriodStart, mode == AppPrefs.VIEW_DAY_1 ? 1 : 3);
            }
            Map<Long, List<CalendarEvent>> grouped = (mode == AppPrefs.VIEW_MONTH || mode == AppPrefs.VIEW_SCHEDULE)
                    ? CalendarDataRepository.groupEventsByEpochDay(events, fStart.toEpochDay(), fEnd.toEpochDay())
                    : Collections.emptyMap();

            mainHandler.post(() -> {
                if (gen != loadGeneration || Screens.isGone(this)) return;
                if (mode == AppPrefs.VIEW_MONTH) {
                    monthView.setData(YearMonth.from(anchor), anchor, startMonday, pal, grouped);
                } else if (mode == AppPrefs.VIEW_SCHEDULE) {
                    scheduleView.setData(fStart, fEnd, anchor, startMonday, pal, grouped);
                } else {
                    int cols = (mode == AppPrefs.VIEW_WEEK) ? 7 : (mode == AppPrefs.VIEW_DAY_3 ? 3 : 1);
                    timelineView.setData(fPeriodStart, cols, pal, events);
                }
            });
        });
    }

    private void toggleMonochromeMode() {
        boolean next = !AppPrefs.isMonochromeMode(this);
        AppPrefs.setMonochromeMode(this, next);
        applyThemeToShell();
        refreshShortcutModeStrip();
        rebuildDrawerContent();
        reloadCalendarData();
        CalendarWidgetProvider.updateAll(this);
        Toast.makeText(this,
                next ? "◐ 已開啟「極簡黑白模式」（全介面與小工具僅保留黑白）"
                        : "🎨 已恢復「彩色顯示模式」",
                Toast.LENGTH_SHORT).show();
    }

    /** Away from the thread that draws the screen. */
    private static final ExecutorService DRAWER_IO = Executors.newSingleThreadExecutor();
    /** How much of a frame may go into rows of a drawer that nobody sees yet. */
    private static final long DRAWER_SLICE_NS = 4_000_000L;

    private int drawerRequest;
    /** Read, but not shown yet. */
    private ReorderableCalendarList.Content drawerWaiting;
    /** What the part above the list shows. */
    private String drawerTopLook = "";
    private ReorderableCalendarList.Live drawerList;
    private TextView drawerEmptyNote;
    /** Follows every tick in the drawer. */
    private Set<String> drawerHidden = new HashSet<>();
    private final Runnable drawerSteps = this::fillDrawer;

    /**
     * Brings the buttons for the views and the drawer up to date. The drawer is long, and mostly closed and
     * unchanged: what it shows is read in the background, and only what looks different by now is built again.
     */
    private void rebuildDrawerContent() {
        rebuildViewSwitcher();
        if (drawerContent == null) return;
        final int request = ++drawerRequest;
        final Context app = getApplicationContext();
        DRAWER_IO.execute(() -> {
            ReorderableCalendarList.Content now = ReorderableCalendarList.read(app);
            mainHandler.post(() -> {
                if (request != drawerRequest || Screens.isGone(this)) return;
                drawerWaiting = now;
                whenUntouched.run(this::showWaitingDrawer);
            });
        });
    }

    private void showWaitingDrawer() {
        ReorderableCalendarList.Content now = drawerWaiting;
        drawerWaiting = null;
        if (now == null || Screens.isGone(this)) return;
        ShortcutProfileManager.ShortcutProfile activeShortcut = isShortcutMode()
                ? ShortcutProfileManager.getProfile(this, activeShortcutId) : null;
        String topLook = TextUtils.join("\n", new Object[]{
                palette.isDark, palette.isMonochrome, hasAvailableUpdate, now.unlistedCount(),
                activeShortcut == null ? "" : activeShortcut.id + "\n" + activeShortcut.displayTitle(),
                Features.on(this, Features.ROUTE), Features.on(this, Features.FREE_TIME),
                Features.on(this, Features.STATS), Features.on(this, Features.TITLE_RULES),
                Features.on(this, Features.IMPORT_EXPORT)});
        if (drawerList == null || !topLook.equals(drawerTopLook)) {
            drawerTopLook = topLook;
            buildDrawerTop(activeShortcut, now.unlistedCount());
        }
        if (!drawerList.show(now, () -> drawerHidden = getActiveHiddenCalendars())) {
            rebuildDrawerContent();
            return;
        }
        drawerEmptyNote.setVisibility(now.isEmpty() ? View.VISIBLE : View.GONE);
        fillDrawer();
    }

    /** All at once when it can be seen, otherwise a few rows per frame. */
    private void fillDrawer() {
        mainHandler.removeCallbacks(drawerSteps);
        if (drawerList == null) return;
        boolean inView = drawerLayout.isDrawerInView();
        if (!inView && whenUntouched.isTouched()) {
            mainHandler.postDelayed(drawerSteps, 200L);
            return;
        }
        long until = System.nanoTime() + DRAWER_SLICE_NS;
        while (drawerList.step()) {
            if (!inView && System.nanoTime() >= until) {
                mainHandler.postDelayed(drawerSteps, 16L);
                return;
            }
        }
    }

    /** The drawer is about to be seen. */
    private void finishDrawer() {
        if (drawerList == null && drawerWaiting == null) drawerWaiting = ReorderableCalendarList.read(this);
        showWaitingDrawer();
        while (drawerList != null && drawerList.step()) {
            // Everything is built in here.
        }
    }

    private void buildDrawerTop(ShortcutProfileManager.ShortcutProfile activeShortcut, int unlistedCount) {
        drawerContent.removeAllViews();

        // 1. Name of the app or of the shortcut view, with the version or the way to the new one
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView brandTv = new TextView(this);
        brandTv.setText(activeShortcut != null ? activeShortcut.displayTitle() : "KM 行事曆");
        brandTv.setTextSize(23f);
        brandTv.setTypeface(AppTheme.titleTypeface());
        brandTv.setTextColor(palette.textPrimary);
        brandTv.setMaxLines(1);
        brandTv.setEllipsize(TextUtils.TruncateAt.END);
        brandRow.addView(brandTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView verChip = new TextView(this);
        verChip.setTextSize(12f);
        if (hasAvailableUpdate) {
            verChip.setText("有新版");
            verChip.setTypeface(Typeface.DEFAULT_BOLD);
            verChip.setTextColor(palette.todayText);
            verChip.setBackground(CalendarDialogs.roundedBg(palette.todayFill, dp(12)));
            verChip.setPadding(dp(12), dp(6), dp(12), dp(6));
            verChip.setOnClickListener(v -> openSettingsTab(WidgetConfigActivity.TAB_SYNC_UPDATE));
        } else {
            verChip.setText("v" + AppUpdater.getCurrentVersionName(this));
            verChip.setTextColor(palette.textSecondary);
        }
        brandRow.addView(verChip);
        drawerContent.addView(brandRow);

        if (activeShortcut != null) {
            TextView scSub = new TextView(this);
            scSub.setText("專屬桌面捷徑 · 在這裡勾選不會影響主行事曆");
            scSub.setTextSize(12f);
            scSub.setTextColor(palette.isMonochrome ? palette.textSecondary : palette.selectedStroke);
            scSub.setPadding(0, dp(4), 0, 0);
            drawerContent.addView(scSub);
        }

        // 2. Tools. Views, sync, black-and-white and settings are not here: the top of the main screen has them.
        addToolGrid();

        // 3. Calendars to show, in the order that all-day events of the month view follow
        LinearLayout calTitleRow = new LinearLayout(this);
        calTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        calTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        calTitleRow.setPadding(0, dp(16), 0, 0);

        TextView calTitle = new TextView(this);
        calTitle.setText(activeShortcut != null ? "這個捷徑要顯示的日曆" : "顯示的日曆");
        calTitle.setTextSize(17f);
        calTitle.setTypeface(AppTheme.titleTypeface());
        calTitle.setTextColor(palette.textPrimary);
        calTitleRow.addView(calTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView manageTv = new TextView(this);
        manageTv.setText("管理清單");
        manageTv.setTextSize(13f);
        manageTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        manageTv.setTextColor(palette.isMonochrome ? palette.textPrimary : palette.selectedStroke);
        manageTv.setGravity(Gravity.CENTER_VERTICAL);
        manageTv.setPadding(dp(12), 0, 0, 0);
        manageTv.setMinHeight(dp(44));
        applyPressFeedback(manageTv, false);
        manageTv.setOnClickListener(v -> openSettingsTab(WidgetConfigActivity.TAB_CALENDARS));
        calTitleRow.addView(manageTv);
        drawerContent.addView(calTitleRow);

        TextView calHint = new TextView(this);
        calHint.setText("點色塊換顏色，長按「≡」拖曳排序。"
                + (unlistedCount > 0 ? "另有 " + unlistedCount + " 個已從清單隱藏。" : ""));
        calHint.setTextSize(12f);
        calHint.setTextColor(palette.textSecondary);
        calHint.setPadding(0, 0, 0, dp(10));
        drawerContent.addView(calHint);

        LinearLayout calListBox = new LinearLayout(this);
        calListBox.setOrientation(LinearLayout.VERTICAL);

        drawerList = ReorderableCalendarList.live(
                this,
                calListBox,
                drawerScroll,
                palette,
                new ReorderableCalendarList.Callbacks() {
                    @Override
                    public boolean isRowChecked(ReorderableCalendarList.CalendarRow row) {
                        return row.synced && !drawerHidden.contains(row.key);
                    }

                    @Override
                    public void onRowCheckedChanged(ReorderableCalendarList.CalendarRow row, boolean checked) {
                        if (checked) {
                            drawerHidden.remove(row.key);
                            if (!TextUtils.isEmpty(row.groupKey)) drawerHidden.remove(row.groupKey);
                        } else {
                            drawerHidden.add(row.key);
                        }
                        setActiveCalendarHidden(row.key, !checked);
                        if (checked && !TextUtils.isEmpty(row.groupKey)) {
                            setActiveCalendarHidden(row.groupKey, false);
                        }
                        refreshShortcutModeStrip();
                        reloadCalendarData();
                        // The drawer is built again by onSyncCompleted.
                        if (checked) ListSync.afterTicked(MainActivity.this, Collections.singletonList(row), null);
                    }

                    @Override
                    public void onGroupCheckedChanged(
                            List<ReorderableCalendarList.CalendarRow> groupRows, boolean checked) {
                        List<String> keys = new ArrayList<>(groupRows.size() + 1);
                        for (ReorderableCalendarList.CalendarRow r : groupRows) {
                            keys.add(r.key);
                            if (checked && !TextUtils.isEmpty(r.groupKey)) {
                                drawerHidden.remove(r.groupKey);
                                setActiveCalendarHidden(r.groupKey, false);
                            }
                        }
                        if (checked) {
                            drawerHidden.removeAll(keys);
                        } else {
                            drawerHidden.addAll(keys);
                        }
                        setActiveCalendarKeysHidden(keys, !checked);
                        refreshShortcutModeStrip();
                        reloadCalendarData();
                        if (checked) ListSync.afterTicked(MainActivity.this, groupRows, null);
                    }

                    @Override
                    public void onOrderChanged() {
                        reloadCalendarData();
                    }

                    @Override
                    public void onCalendarColorClick(ReorderableCalendarList.CalendarRow row) {
                        CalendarDialogs.showCalendarColorPicker(
                                MainActivity.this, palette, row, MainActivity.this::onCalendarColorChanged);
                    }

                    @Override
                    public void onNotionGroupColorClick(
                            String groupKey, String groupTitle,
                            List<ReorderableCalendarList.CalendarRow> groupRows) {
                        CalendarDialogs.showNotionGroupColorPicker(MainActivity.this, palette,
                                groupKey, groupTitle, groupRows, MainActivity.this::onCalendarColorChanged);
                    }

                    @Override
                    public void onNotionRemoveClick(ReorderableCalendarList.CalendarRow row) {
                        NotionManager.removeCustomSource(MainActivity.this, row.key);
                        rebuildDrawerContent();
                        reloadCalendarData();
                    }
                });

        drawerContent.addView(calListBox);

        drawerEmptyNote = new TextView(this);
        drawerEmptyNote.setText(unlistedCount > 0 ? "所有日曆都已從清單隱藏。" : "尚未讀取到日曆，請至「設定中心」授權系統日曆或連接 Notion。");
        drawerEmptyNote.setTextSize(12.5f);
        drawerEmptyNote.setTextColor(palette.textSecondary);
        drawerEmptyNote.setPadding(dp(8), dp(4), dp(8), dp(8));
        drawerContent.addView(drawerEmptyNote);
    }

    /** Two weeks of four "days": every tool sits in a cell like the ones of the month view. */
    private void addToolGrid() {
        List<View> cells = new ArrayList<>();
        cells.add(makeToolCell(LineIconView.SHIFTS, "排班·範本",
                () -> ShiftPlannerDialog.show(this, palette, anchorDate, dialogCallbacks)));
        if (Features.on(this, Features.ROUTE)) {
            cells.add(makeToolCell(LineIconView.ROUTE, "今日路線",
                    () -> RouteDialog.show(this, palette, LocalDate.now(), dialogCallbacks)));
        }
        if (Features.on(this, Features.FREE_TIME)) {
            cells.add(makeToolCell(LineIconView.GAP, "找空檔",
                    () -> FreeTimeDialog.show(this, palette, dialogCallbacks)));
        }
        cells.add(makeToolCell(LineIconView.TIMER, "計時器", () -> CountdownDialog.show(this, palette)));
        if (Features.on(this, Features.STATS)) {
            cells.add(makeToolCell(LineIconView.BARS, "統計",
                    () -> StatsDialog.show(this, palette, dialogCallbacks)));
        }
        if (Features.on(this, Features.TITLE_RULES)) {
            cells.add(makeToolCell(LineIconView.TAG, "標題規則", () -> TitleRulesDialog.show(this, palette, () -> {
                CalendarWidgetProvider.updateAll(this);
                dialogCallbacks.onEventsMutated();
            })));
        }
        if (Features.on(this, Features.IMPORT_EXPORT)) {
            cells.add(makeToolCell(LineIconView.IN_OUT, "匯入·匯出", () -> ExportDialog.show(this, palette)));
        }
        cells.add(makeToolCell(LineIconView.ADD_ICON, "桌面捷徑", () ->
                ShortcutProfileManager.showCreateOrEditDialog(this, palette, null, (saved, isNew) -> {
                    Toast.makeText(this,
                            "✅ 已建立「" + saved.displayTitle() + "」桌面捷徑！現在開啟專屬視窗供你勾選清單",
                            Toast.LENGTH_LONG).show();
                    ShortcutProfileManager.openShortcutPreview(this, saved.id);
                })));

        final int columns = 4;
        LinearLayout row = null;
        for (int i = 0; i < cells.size() || i % columns != 0; i++) {
            if (i % columns == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.topMargin = dp(i == 0 ? 16 : 4);
                drawerContent.addView(row, rowLp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(72), 1f);
            if (i % columns > 0) lp.setMarginStart(dp(4));
            row.addView(i < cells.size() ? cells.get(i) : new View(this), lp);
        }
    }

    private View makeToolCell(int icon, String label, Runnable action) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        GradientDrawable bg = CalendarDialogs.roundedBg(palette.bgCell, dp(8));
        bg.setStroke(Math.max(1, dp(1)), palette.gridBorder);
        cell.setBackground(bg);
        cell.setClipToOutline(true);
        applyPressFeedback(cell, false);
        cell.addView(new LineIconView(this, icon, palette.textPrimary, 1.1f),
                new LinearLayout.LayoutParams(dp(28), dp(28)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setMaxLines(1);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(palette.textPrimary);
        tv.setAutoSizeTextTypeUniformWithConfiguration(
                dp(9), Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f,
                        getResources().getDisplayMetrics())), 1, TypedValue.COMPLEX_UNIT_PX);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(20));
        tvLp.setMargins(dp(2), dp(4), dp(2), 0);
        cell.addView(tv, tvLp);
        cell.setOnClickListener(v -> {
            drawerLayout.closeDrawer();
            action.run();
        });
        return cell;
    }

    private void openSettingsTab(int tab) {
        drawerLayout.closeDrawer();
        startActivity(new Intent(this, WidgetConfigActivity.class)
                .putExtra(WidgetConfigActivity.EXTRA_INITIAL_TAB, tab));
    }

    private void changeTheme(int nextTheme) {
        AppPrefs.setThemeMode(this, nextTheme);
        applyThemeToShell();
        refreshShortcutModeStrip();
        rebuildDrawerContent();
        reloadCalendarData();
    }

    private void changeWeekStart(boolean startMonday) {
        AppPrefs.setStartWeekOnMonday(this, startMonday);
        rebuildDrawerContent();
        reloadCalendarData();
    }

    private void onCalendarColorChanged() {
        CalendarWidgetProvider.updateAll(this);
        rebuildDrawerContent();
        reloadCalendarData();
    }

    private void switchViewMode(int targetMode) {
        viewMode = targetMode;
        saveActiveViewMode(viewMode);
        rebuildViewSwitcher();
        reloadCalendarData();
    }

    private void rebuildViewSwitcher() {
        if (viewSwitcher == null) return;
        String look = viewMode + "\n" + palette.isDark + "\n" + palette.isMonochrome;
        if (look.equals(viewSwitcherLook)) return;
        viewSwitcherLook = look;
        viewSwitcher.removeAllViews();
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(dp(12));
        track.setColor(palette.chipBg);
        viewSwitcher.setBackground(track);
        addViewSwitcherTab(AppPrefs.VIEW_MONTH, "月");
        addViewSwitcherTab(AppPrefs.VIEW_WEEK, "週");
        addViewSwitcherTab(AppPrefs.VIEW_DAY_3, "3 天");
        addViewSwitcherTab(AppPrefs.VIEW_DAY_1, "天");
        addViewSwitcherTab(AppPrefs.VIEW_SCHEDULE, "時間表");
    }

    private void addViewSwitcherTab(int targetMode, String title) {
        boolean active = (viewMode == targetMode);
        TextView tab = new TextView(this);
        tab.setText(title);
        tab.setMaxLines(1);
        tab.setAutoSizeTextTypeUniformWithConfiguration(
                dp(9), Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13.5f,
                        getResources().getDisplayMetrics())), 1, TypedValue.COMPLEX_UNIT_PX);
        tab.setGravity(Gravity.CENTER);
        tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tab.setTextColor(active ? palette.textPrimary : palette.textSecondary);
        tab.setSelected(active);
        if (active) {
            GradientDrawable thumb = new GradientDrawable();
            thumb.setCornerRadius(dp(9));
            thumb.setColor(palette.isDark ? 0xFF55544F : palette.bgCell);
            thumb.setStroke(Math.max(1, dp(1)), palette.gridBorder);
            if (palette.isMonochrome) {
                thumb.setColor(palette.drawerActivePill);
                tab.setTextColor(palette.drawerActiveText);
            }
            tab.setBackground(thumb);
        } else {
            tab.setOnClickListener(v -> switchViewMode(targetMode));
            applyPressFeedback(tab, false);
        }
        viewSwitcher.addView(tab, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private void applyPressFeedback(View v, boolean borderless) {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(borderless
                ? android.R.attr.selectableItemBackgroundBorderless
                : android.R.attr.selectableItemBackground, tv, true)) {
            v.setForeground(getDrawable(tv.resourceId));
        }
    }

    private static String formatShortOffset(int min) {
        if (min < 0) return "不預設";
        if (min == 0) return "開始時";
        if (min % 60 == 0) return (min / 60) + "小時前";
        return min + "分前";
    }

    private void changeNotifMode(int mode) {
        AppPrefs.setNotifMode(this, mode);
        if (mode != AppPrefs.NOTIF_MODE_OFF
                && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMISSIONS);
        }
        EventReminderManager.scheduleAsync(this);
        rebuildDrawerContent();
    }

    private void showNotionDefaultReminderPicker() {
        final int[] opts = {0, 5, 10, 15, 30, 60, 120, -1};
        final String[] labels = {
                "活動開始時",
                "5 分鐘之前",
                "10 分鐘之前（預設）",
                "15 分鐘之前",
                "30 分鐘之前",
                "1 小時之前",
                "2 小時之前",
                "不自動提醒（僅單筆手動新增時提醒）"
        };
        int cur = AppPrefs.getNotionDefaultReminderMinutes(this);
        int checked = 2;
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] == cur) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("Notion 行程預設提醒時間")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    AppPrefs.setNotionDefaultReminderMinutes(this, opts[which]);
                    EventReminderManager.scheduleAsync(this);
                    rebuildDrawerContent();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSnoozeMinutesPicker() {
        final int[] opts = {5, 10, 15, 30, 60};
        final String[] labels = {
                "5 分鐘",
                "10 分鐘（預設）",
                "15 分鐘",
                "30 分鐘",
                "1 小時"
        };
        int cur = AppPrefs.getSnoozeMinutes(this);
        int checked = 1;
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] == cur) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("通知「延後」預設時間")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    AppPrefs.setSnoozeMinutes(this, opts[which]);
                    rebuildDrawerContent();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showDragHoldDelayPicker() {
        final int[] opts = {200, 350, 500, 800, 1000, 1500, 2000, -99, 0};
        final String[] labels = {
                "0.2 秒（極快）",
                "0.35 秒（快速）",
                "0.5 秒（預設推薦）",
                "0.8 秒（防誤觸）",
                "1.0 秒",
                "1.5 秒",
                "2.0 秒",
                "✏️ 自訂秒數（0.15 ～ 3.0 秒）…",
                "關閉長按拖曳改時間"
        };
        int cur = AppPrefs.getEventDragHoldMs(this);
        int checked = -1;
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] == cur) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("長按事件拖曳偵測時間")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    if (opts[which] == -99) {
                        showCustomDragHoldDialog();
                    } else {
                        AppPrefs.setEventDragHoldMs(this, opts[which]);
                        rebuildDrawerContent();
                        Toast.makeText(this,
                                opts[which] <= 0 ? "已關閉長按拖曳"
                                        : ("✅ 長按偵測時間已設為 " + AppPrefs.formatDragHoldLabel(opts[which])),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showCustomDragHoldDialog() {
        int curMs = AppPrefs.getEventDragHoldMs(this);
        float initSec = (curMs > 0 ? curMs : AppPrefs.DEFAULT_EVENT_DRAG_HOLD_MS) / 1000f;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(14), dp(22), dp(6));

        TextView tip = new TextView(this);
        tip.setText("請輸入按住事件幾秒後進入「拖曳更改時間」模式（支援小數點，範圍 0.15 ～ 3.0 秒；輸入 0 代表關閉）：");
        tip.setTextSize(13.5f);
        tip.setTextColor(palette.textSecondary);
        box.addView(tip);

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(String.format(Locale.US, curMs % 100 == 0 ? "%.1f" : "%.2f", initSec));
        input.setSelection(input.getText().length());
        input.setTextColor(palette.textPrimary);
        box.addView(input);

        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("自訂長按拖曳偵測秒數")
                .setView(box)
                .setPositiveButton("儲存", (d, w) -> {
                    String raw = input.getText().toString().trim();
                    try {
                        float sec = Float.parseFloat(raw);
                        int ms = sec <= 0f ? 0 : Math.round(sec * 1000f);
                        AppPrefs.setEventDragHoldMs(this, ms);
                        rebuildDrawerContent();
                        int saved = AppPrefs.getEventDragHoldMs(this);
                        Toast.makeText(this,
                                saved <= 0 ? "已關閉長按拖曳"
                                        : ("✅ 長按偵測時間已設為 " + AppPrefs.formatDragHoldLabel(saved)),
                                Toast.LENGTH_SHORT).show();
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "請輸入有效數字（例如 0.5 或 1.2）", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void triggerTestNotificationPreview() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIF_PREVIEW);
            return;
        }
        if (!EventReminderManager.canPostNotifications(this)) {
            Toast.makeText(this, "請先在系統設定開啟「KM 行事曆」通知權限", Toast.LENGTH_LONG).show();
            try {
                Intent settings = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(settings);
            } catch (Exception ignored) {
            }
            return;
        }
        dataExecutor.execute(() -> {
            boolean sent = EventReminderManager.sendPreviewNotifications(getApplicationContext());
            mainHandler.post(() -> {
                if (sent) {
                    Toast.makeText(MainActivity.this,
                            "✅ 已送出 2 筆預覽通知！請下拉通知欄查看摺疊／展開與「延後」效果",
                            Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void addAccountSectionHeader(String title, String subtitle) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(8), dp(12), dp(4));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(13.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(palette.textPrimary);
        col.addView(t);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView s = new TextView(this);
            s.setText(subtitle);
            s.setTextSize(11.5f);
            s.setTextColor(palette.textSecondary);
            col.addView(s);
        }
        drawerContent.addView(col);
    }

    private interface BoolConsumer {
        void accept(boolean checked);
    }

    private void addDrawerCalendarCheckbox(
            String label,
            int color,
            boolean checked,
            BoolConsumer onToggle,
            Runnable optionalColorClick) {

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(2), dp(8), dp(2));

        CheckBox cb = new CheckBox(this);
        cb.setChecked(checked);
        cb.setButtonTintList(ColorStateList.valueOf(color));
        cb.setText(label);
        cb.setTextSize(14f);
        cb.setTextColor(palette.textPrimary);
        cb.setMinHeight(dp(40));
        cb.setOnCheckedChangeListener((b, isChecked) -> onToggle.accept(isChecked));
        row.addView(cb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (optionalColorClick != null) {
            View dot = new View(this);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(6));
            bg.setColor(color);
            dot.setBackground(bg);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(20), dp(20));
            dLp.setMarginStart(dp(6));
            dot.setLayoutParams(dLp);
            dot.setOnClickListener(v -> optionalColorClick.run());
            row.addView(dot);
        }

        drawerContent.addView(row);
    }

    // ==================== CRISP CUSTOM VECTOR ICON VIEWS ====================

    private final class HamburgerIconView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        HamburgerIconView(MainActivity ctx) {
            super(ctx);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            p.setColor(palette.textPrimary);
            p.setStrokeWidth(2.1f * d);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float hw = 9f * d;
            canvas.drawLine(cx - hw, cy - 5.5f * d, cx + hw, cy - 5.5f * d, p);
            canvas.drawLine(cx - hw, cy, cx + hw, cy, p);
            canvas.drawLine(cx - hw, cy + 5.5f * d, cx + hw, cy + 5.5f * d, p);
        }
    }

    private void triggerManualInstantSync() {
        CalendarSyncEngine.enableAllAutoSyncSettings(this);
        CalendarSyncEngine.syncNowBidirectional(this, true);
        if (NotionManager.hasToken(this)) {
            NotionManager.refreshEventsOnlyAsync(this, 0L, new NotionManager.SyncCallback() {
                @Override
                public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                    reloadCalendarData();
                    rebuildDrawerContent();
                }

                @Override
                public void onError(String errorMessage) {
                    Toast.makeText(MainActivity.this, "⚠️ " + errorMessage, Toast.LENGTH_SHORT).show();
                }
            });
        } else {
            reloadCalendarData();
        }
    }

    private final class RefreshIconView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcBox = new RectF();

        RefreshIconView(MainActivity ctx) {
            super(ctx);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            p.setColor(palette.textPrimary);
            p.setStrokeWidth(2.0f * d);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = 7.8f * d;
            arcBox.set(cx - r, cy - r, cx + r, cy + r);
            canvas.drawArc(arcBox, 35f, 295f, false, p);
            // Crisp arrowhead at ~330 deg (upper-right)
            double rad = Math.toRadians(330.0);
            float tipX = cx + (float) (r * Math.cos(rad));
            float tipY = cy + (float) (r * Math.sin(rad));
            canvas.drawLine(tipX, tipY, tipX - 4.2f * d, tipY - 1.2f * d, p);
            canvas.drawLine(tipX, tipY, tipX + 0.6f * d, tipY - 4.3f * d, p);
        }
    }

    private final class SearchIconView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchIconView(MainActivity ctx) {
            super(ctx);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            p.setColor(palette.textPrimary);
            p.setStrokeWidth(2.0f * d);
            float cx = getWidth() * 0.46f;
            float cy = getHeight() * 0.46f;
            float r = 6.8f * d;
            canvas.drawCircle(cx, cy, r, p);
            canvas.drawLine(cx + r * 0.72f, cy + r * 0.72f, cx + 11.5f * d, cy + 11.5f * d, p);
        }
    }

    private final class TodayBadgeIconView extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private int dayNumber;

        TodayBadgeIconView(MainActivity ctx, int day) {
            super(ctx);
            this.dayNumber = day;
            stroke.setStyle(Paint.Style.STROKE);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Typeface.DEFAULT_BOLD);
        }

        void setDayNumber(int day) {
            this.dayNumber = day;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float half = 9.5f * d;
            box.set(cx - half, cy - half, cx + half, cy + half);

            stroke.setColor(palette.textPrimary);
            stroke.setStrokeWidth(1.9f * d);
            canvas.drawRoundRect(box, 4f * d, 4f * d, stroke);

            text.setColor(palette.textPrimary);
            text.setTextSize(10.5f * d);
            Paint.FontMetrics fm = text.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) * 0.5f + 0.5f * d;
            canvas.drawText(String.valueOf(dayNumber), cx, baseline, text);
        }
    }

    private final class MonochromeToggleIconView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        MonochromeToggleIconView(MainActivity ctx) {
            super(ctx);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            boolean mono = palette.isMonochrome;

            if (mono) {
                float hw = 14f * d;
                float hh = 13f * d;
                box.set(cx - hw, cy - hh, cx + hw, cy + hh);
                p.setStyle(Paint.Style.FILL);
                p.setColor(palette.todayFill);
                canvas.drawRoundRect(box, 8f * d, 8f * d, p);
            }

            int fg = mono ? palette.todayText : palette.textPrimary;
            float r = 8.2f * d;
            box.set(cx - r, cy - r, cx + r, cy + r);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.9f * d);
            p.setColor(fg);
            canvas.drawCircle(cx, cy, r, p);

            p.setStyle(Paint.Style.FILL);
            canvas.drawArc(box, 90f, 180f, true, p);
        }
    }

    private final class SettingsBadgeIconView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean showDot = false;

        SettingsBadgeIconView(MainActivity ctx) {
            super(ctx);
        }

        void setShowDot(boolean show) {
            this.showDot = show;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;

            p.setColor(palette.textPrimary);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.0f * d);
            float hw = 8.5f * d;
            canvas.drawLine(cx - hw, cy - 5f * d, cx + hw, cy - 5f * d, p);
            canvas.drawLine(cx - hw, cy + 5f * d, cx + hw, cy + 5f * d, p);
            p.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx - 3f * d, cy - 5f * d, 2.8f * d, p);
            canvas.drawCircle(cx + 3.5f * d, cy + 5f * d, 2.8f * d, p);

            if (showDot) {
                dotPaint.setColor(palette.bgAppBar);
                canvas.drawCircle(cx + 8.5f * d, cy - 8.5f * d, 5.2f * d, dotPaint);
                dotPaint.setColor(palette.isMonochrome ? palette.textPrimary : 0xFFD97757);
                canvas.drawCircle(cx + 8.5f * d, cy - 8.5f * d, 3.8f * d, dotPaint);
            }
        }
    }

    private final class PlusSquircleFabView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint plus = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        PlusSquircleFabView(MainActivity ctx) {
            super(ctx);
            plus.setStyle(Paint.Style.STROKE);
            plus.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            rect.set(0, 0, getWidth(), getHeight());
            bg.setColor(palette.fabBg);
            canvas.drawRoundRect(rect, 18f * d, 18f * d, bg);

            plus.setColor(palette.fabIcon);
            plus.setStrokeWidth(2.5f * d);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float arm = 8.5f * d;
            canvas.drawLine(cx - arm, cy, cx + arm, cy, plus);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, plus);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dataExecutor.shutdownNow();
    }
}
