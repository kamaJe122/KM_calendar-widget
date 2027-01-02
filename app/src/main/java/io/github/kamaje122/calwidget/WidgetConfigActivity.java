package io.github.kamaje122.calwidget;

import android.Manifest;
import android.accounts.Account;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.ArrayAdapter;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 設定中心, in two parts:
 * - 全體設定: 介面互動, 日曆排序, 功能開關 and 同步更新, for the whole app. The page opens here.
 * - 桌面小工具: first a list of the widgets and shortcuts, then the settings of the one that was tapped.
 *   Nothing of a widget is shown before that, unless the page was opened from the widget itself.
 */
public class WidgetConfigActivity extends Activity {

    public static final String EXTRA_INITIAL_TAB = "km_initial_settings_tab";
    public static final String EXTRA_TARGET_SHORTCUT_ID = "km_target_shortcut_id";
    public static final int TAB_WIDGETS = 0;
    public static final int TAB_CALENDARS = 1;
    public static final int TAB_INTERFACE = 2;
    public static final int TAB_SYNC_UPDATE = 3;
    public static final int TAB_FEATURES = 4;

    private static final int PROFILE_APP_MAIN = -10;
    private static final int NOTHING_CHOSEN = -999;
    private static final String[] DIM_LABELS = {"非當月變淡", "昨天以前變淡", "全部全彩"};
    private static final int[] DIM_MODES = {
            MonthGridWidgetProvider.DIM_OUTSIDE_MONTH,
            MonthGridWidgetProvider.DIM_PAST_DAYS,
            MonthGridWidgetProvider.DIM_NONE
    };
    private static final int REQUEST_CALENDAR = 1;
    private static final int REQUEST_POST_NOTIF = 2;
    private static final String[] CALENDAR_PERMISSIONS = new String[]{
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
    };
    private static final String NOTION_INTEGRATIONS_URL = "https://www.notion.so/profile/integrations";
    private static final String GITHUB_REPO_URL = "https://github.com/" + AppUpdater.DEFAULT_GITHUB_REPO;

    private AppTheme.Palette palette;
    private boolean askedOnce;
    private int activeTab = TAB_INTERFACE;
    private int lastGeneralTab = TAB_INTERFACE;
    private int configureWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    /** The widget (or widget default) whose settings are shown, or NOTHING_CHOSEN. */
    private int editingProfileId = NOTHING_CHOSEN;
    /** The desktop shortcut whose settings are shown, or null. */
    private String editingShortcutId = null;
    /** Opened for one widget or shortcut: going back leaves the page instead of showing the list. */
    private boolean openedForOne = false;
    /** Brings the line below the name up to date after a calendar was ticked. */
    private Runnable refreshChosenNote = () -> { };
    private final WhenUntouched whenUntouched = new WhenUntouched();

    // Collapsible Notion token section when already connected (eliminates visual clutter!)
    private boolean notionTokenSectionExpanded = false;
    private String draftNotionToken = null;
    private String mapsStatus = "";
    private boolean testingMaps;
    private String transientNotionMessage = null;

    // OTA Updater state
    private String updateStatusMessage = "點「檢查更新」連線 GitHub 取得最新版本";
    private int downloadProgressPct = -1;
    private boolean checkingOrDownloadingUpdate = false;
    private AppUpdater.ReleaseInfo latestRelease;
    private File pendingInstallApk;

    // Shell Views
    private LinearLayout rootShell;
    private LinearLayout topHeader;
    private LinearLayout configStickyBar;
    private LinearLayout sectionFrame;
    private LinearLayout sectionBar;
    private LinearLayout tabBar;
    private ScrollView bodyScroll;
    private LinearLayout bodyContent;
    private final BackGesture backToList = new BackGesture(this, this::showWidgetList);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(AppTheme.activityTheme(this));
        super.onCreate(savedInstanceState);
        palette = AppTheme.of(this);
        buildShellHierarchy();
        applyIntentState(getIntent(), true);
        rebuildAll();
        checkForGithubUpdate(false);

        if (NotionManager.hasToken(this)) {
            NotionManager.CachedWorkspace ws = NotionManager.loadCache(this);
            if (ws == null || ws.events.isEmpty()) {
                transientNotionMessage = "⏳ 正在自動重新同步 Notion 資料庫與月曆行程…";
                rebuildAll();
                NotionManager.scanWorkspaceAndSyncAsync(this, new NotionManager.SyncCallback() {
                    @Override
                    public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                        transientNotionMessage = null;
                        rebuildAll();
                    }

                    @Override
                    public void onError(String errorMessage) {
                        transientNotionMessage = null;
                        rebuildAll();
                    }
                });
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntentState(intent, false);
        rebuildAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingInstallApk != null && pendingInstallApk.exists()
                && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingInstallApk;
            pendingInstallApk = null;
            AppUpdater.promptInstallApk(this, apk);
        }
        AppUpdater.setInstallProblemListener(this::showInstallProblem);
        showInstallProblem();
        CalendarWidgetProvider.requestSync(this, CalendarWidgetProvider.SYNC_ON_TOUCH_MS);
        CalendarWidgetProvider.updateAll(this);
        rebuildAll();
        if (NotionManager.hasToken(this)) {
            if (NotionManager.needsDiscoverySchemaUpgrade(this)) {
                transientNotionMessage = "⏳ 正在清理子頁面內嵌檢視，重新同步資料庫本體瀏覽模式…";
                rebuildAll();
            }
            NotionManager.ensureFilterViewsUpgradedAsync(this, new NotionManager.SyncCallback() {
                @Override
                public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                    transientNotionMessage = "";
                    rebuildAll();
                }

                @Override
                public void onError(String errorMessage) {
                    transientNotionMessage = "";
                }
            });
        }
    }

    @Override
    protected void onDestroy() {
        AppUpdater.setInstallProblemListener(null);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (canGoBackToList()) showWidgetList();
        else super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (GoogleCloudCalendarManager.handleActivityResult(this, requestCode, resultCode, data)) {
            rebuildAll();
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CALENDAR) {
            askedOnce = true;
            CalendarWidgetProvider.updateAll(this);
        } else if (requestCode == REQUEST_POST_NOTIF && EventReminderManager.canPostNotifications(this)) {
            triggerTestNotifPreview();
        }
        rebuildAll();
    }

    private void buildShellHierarchy() {
        rootShell = new LinearLayout(this);
        rootShell.setOrientation(LinearLayout.VERTICAL);
        rootShell.setFitsSystemWindows(true);

        topHeader = new LinearLayout(this);
        topHeader.setOrientation(LinearLayout.HORIZONTAL);
        topHeader.setGravity(Gravity.CENTER_VERTICAL);
        topHeader.setPadding(dp(10), dp(8), dp(12), dp(6));
        rootShell.addView(topHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        configStickyBar = new LinearLayout(this);
        configStickyBar.setOrientation(LinearLayout.HORIZONTAL);
        configStickyBar.setGravity(Gravity.CENTER_VERTICAL);
        configStickyBar.setPadding(dp(14), dp(8), dp(14), dp(8));
        configStickyBar.setVisibility(View.GONE);
        rootShell.addView(configStickyBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sectionBar = new LinearLayout(this);
        sectionBar.setOrientation(LinearLayout.HORIZONTAL);
        sectionBar.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams sectionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        sectionLp.setMargins(dp(14), dp(4), dp(14), dp(8));
        sectionFrame = new LinearLayout(this);
        sectionFrame.addView(sectionBar, sectionLp);
        rootShell.addView(sectionFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(dp(10), 0, dp(10), 0);
        rootShell.addView(tabBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View hairline = new View(this);
        hairline.setTag("shell_divider");
        rootShell.addView(hairline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        bodyScroll = new ScrollView(this);
        bodyScroll.setFillViewport(true);
        bodyContent = new LinearLayout(this);
        bodyContent.setOrientation(LinearLayout.VERTICAL);
        bodyContent.setPadding(dp(12), dp(10), dp(12), dp(24));
        bodyScroll.addView(bodyContent, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rootShell.addView(bodyScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(rootShell);
    }

    private void applyIntentState(Intent intent, boolean firstCreate) {
        int id = intent != null
                ? intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                : AppWidgetManager.INVALID_APPWIDGET_ID;

        if (id != AppWidgetManager.INVALID_APPWIDGET_ID && id > 0) {
            configureWidgetId = id;
            if (MonthGridWidgetProvider.isMonthGridWidget(this, configureWidgetId)) {
                MonthGridWidgetProvider.ensureInitialized(this, configureWidgetId);
            } else {
                CalendarWidgetProvider.ensureWidgetInitialized(this, configureWidgetId);
            }
            editingProfileId = configureWidgetId;
            editingShortcutId = null;
            openedForOne = true;
            activeTab = TAB_WIDGETS;

            Intent resultValue = new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, configureWidgetId);
            setResult(RESULT_OK, resultValue);
        } else {
            configureWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
            String shortcutId = intent != null ? intent.getStringExtra(EXTRA_TARGET_SHORTCUT_ID) : null;
            Uri dataUri = intent != null ? intent.getData() : null;
            if (dataUri != null && "kmcal".equals(dataUri.getScheme())) {
                activeTab = TAB_SYNC_UPDATE;
            } else if (!TextUtils.isEmpty(shortcutId) && ShortcutProfileManager.getProfile(this, shortcutId) != null) {
                activeTab = TAB_WIDGETS;
                editingProfileId = NOTHING_CHOSEN;
                editingShortcutId = shortcutId;
                openedForOne = true;
            } else if (intent != null && intent.hasExtra(EXTRA_INITIAL_TAB)) {
                int reqTab = intent.getIntExtra(EXTRA_INITIAL_TAB, TAB_INTERFACE);
                activeTab = reqTab >= TAB_WIDGETS && reqTab <= TAB_FEATURES ? reqTab : TAB_INTERFACE;
                clearChoice();
            } else if (firstCreate) {
                activeTab = TAB_INTERFACE;
            }
            ensureValidProfileSelections();
        }
        if (activeTab != TAB_WIDGETS) lastGeneralTab = activeTab;
    }

    private void ensureValidProfileSelections() {
        boolean validEdit = editingProfileId == CalendarWidgetProvider.PROFILE_DEFAULT
                || editingProfileId == MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT
                || editingProfileId == AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT
                || (configureWidgetId > 0 && editingProfileId == configureWidgetId);
        for (int id : MonthGridWidgetProvider.getActiveWidgetIds(this)) {
            MonthGridWidgetProvider.ensureInitialized(this, id);
            if (id == editingProfileId) validEdit = true;
        }
        for (int id : CalendarWidgetProvider.getActiveWidgetIds(this)) {
            CalendarWidgetProvider.ensureWidgetInitialized(this, id);
            if (id == editingProfileId) validEdit = true;
        }
        for (int id : AgendaWidgetProvider.getActiveWidgetIds(this)) {
            CalendarWidgetProvider.ensureWidgetInitialized(this, id);
            if (id == editingProfileId) validEdit = true;
        }
        if (!validEdit) editingProfileId = NOTHING_CHOSEN; // removed from the desktop meanwhile
        if (editingShortcutId != null && ShortcutProfileManager.getProfile(this, editingShortcutId) == null) {
            editingShortcutId = null;
        }
    }

    private boolean somethingChosen() {
        return editingProfileId != NOTHING_CHOSEN || editingShortcutId != null;
    }

    private void clearChoice() {
        editingProfileId = NOTHING_CHOSEN;
        editingShortcutId = null;
        openedForOne = false;
    }

    private void chooseWidget(int profileId) {
        clearChoice();
        editingProfileId = profileId;
        showTab(TAB_WIDGETS);
    }

    private void chooseShortcut(String shortcutId) {
        clearChoice();
        editingShortcutId = shortcutId;
        showTab(TAB_WIDGETS);
    }

    private void showWidgetList() {
        clearChoice();
        showTab(TAB_WIDGETS);
    }

    private boolean canGoBackToList() {
        return activeTab == TAB_WIDGETS && somethingChosen() && !openedForOne;
    }

    private void showTab(int tab) {
        activeTab = tab;
        if (tab != TAB_WIDGETS) lastGeneralTab = tab;
        bodyScroll.scrollTo(0, 0);
        rebuildTabBar();
        rebuildActiveTabBody();
    }

    private void finishWidgetConfiguration() {
        if (configureWidgetId > 0) {
            CalendarWidgetProvider.updateWidget(this, configureWidgetId);
            Intent resultValue = new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, configureWidgetId);
            setResult(RESULT_OK, resultValue);
        } else {
            CalendarWidgetProvider.updateAll(this);
        }
        finish();
    }

    // ======================== MASTER UI REBUILDER ========================

    private void rebuildAll() {
        if (Screens.isGone(this)) return;
        palette = AppTheme.of(this);
        ensureValidProfileSelections();

        // System Bars & Shell Background
        rootShell.setBackgroundColor(palette.bgCanvas);
        topHeader.setBackgroundColor(palette.bgAppBar);
        sectionFrame.setBackgroundColor(palette.bgAppBar);
        tabBar.setBackgroundColor(palette.bgAppBar);
        View div = rootShell.findViewWithTag("shell_divider");
        if (div != null) div.setBackgroundColor(palette.divider);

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

        rebuildTopHeader();
        rebuildConfigStickyBar();
        rebuildTabBar();
        rebuildActiveTabBody();
    }

    private void rebuildTopHeader() {
        topHeader.removeAllViews();

        TextView backBtn = new TextView(this);
        backBtn.setText(configureWidgetId > 0 ? "✕" : "←");
        backBtn.setTextSize(20f);
        backBtn.setTypeface(Typeface.DEFAULT_BOLD);
        backBtn.setTextColor(palette.textPrimary);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setContentDescription(configureWidgetId > 0 ? "關閉" : "返回");
        backBtn.setOnClickListener(v -> {
            if (configureWidgetId <= 0 && canGoBackToList()) showWidgetList();
            else finishWidgetConfiguration();
        });
        topHeader.addView(backBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(4), 0, dp(8), 0);

        TextView titleTv = new TextView(this);
        titleTv.setText("設定中心");
        titleTv.setTextSize(22f);
        titleTv.setIncludeFontPadding(false);
        titleTv.setTypeface(AppTheme.titleTypeface());
        titleTv.setTextColor(palette.textPrimary);
        titleCol.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText(String.format(Locale.US, "KM 行事曆 v%s (Build %d)",
                AppUpdater.getCurrentVersionName(this),
                AppUpdater.getCurrentVersionCode(this)));
        subTv.setTextSize(11f);
        subTv.setTextColor(palette.textSecondary);
        titleCol.addView(subTv);
        topHeader.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private void rebuildConfigStickyBar() {
        configStickyBar.removeAllViews();
        if (configureWidgetId <= 0) {
            configStickyBar.setVisibility(View.GONE);
            return;
        }
        configStickyBar.setVisibility(View.VISIBLE);
        configStickyBar.setBackgroundColor(palette.chipBg);

        TextView info = new TextView(this);
        info.setText("改了會馬上套用到桌面");
        info.setTextSize(13f);
        info.setTextColor(palette.textPrimary);
        info.setMaxLines(1);
        info.setEllipsize(TextUtils.TruncateAt.END);
        configStickyBar.addView(info, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView doneBtn = makePrimaryButton("✅ 完成返回桌面", this::finishWidgetConfiguration);
        configStickyBar.addView(doneBtn);
    }

    private void rebuildTabBar() {
        sectionBar.removeAllViews();
        sectionBar.setBackground(CalendarDialogs.roundedBg(palette.chipBg, dp(12)));
        addSection("全體設定", activeTab != TAB_WIDGETS, () -> showTab(lastGeneralTab));
        addSection("桌面小工具", activeTab == TAB_WIDGETS, () -> showTab(TAB_WIDGETS));

        tabBar.removeAllViews();
        tabBar.setVisibility(activeTab == TAB_WIDGETS ? View.GONE : View.VISIBLE);
        boolean hasUpdate = latestRelease != null && latestRelease.hasNewerUpdate;
        addMainTabItem(TAB_INTERFACE, "介面互動");
        addMainTabItem(TAB_CALENDARS, "日曆排序");
        addMainTabItem(TAB_FEATURES, "功能開關");
        addMainTabItem(TAB_SYNC_UPDATE, hasUpdate ? "同步更新 •" : "同步更新");
    }

    private void addSection(String label, boolean selected, Runnable show) {
        TextView tab = new TextView(this);
        tab.setText(label);
        tab.setTextSize(14.5f);
        tab.setMaxLines(1);
        tab.setGravity(Gravity.CENTER);
        tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tab.setTextColor(selected ? palette.textPrimary : palette.textSecondary);
        tab.setSelected(selected);
        if (selected) {
            GradientDrawable thumb = CalendarDialogs.roundedBg(palette.isMonochrome ? palette.drawerActivePill
                    : palette.isDark ? 0xFF55544F : palette.bgCell, dp(9));
            thumb.setStroke(Math.max(1, dp(1)), palette.gridBorder);
            tab.setBackground(thumb);
            if (palette.isMonochrome) tab.setTextColor(palette.drawerActiveText);
        } else {
            tab.setOnClickListener(v -> show.run());
        }
        sectionBar.addView(tab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private void addMainTabItem(final int tabId, String label) {
        boolean selected = (activeTab == tabId);
        LinearLayout tab = new LinearLayout(this);
        tab.setOrientation(LinearLayout.VERTICAL);
        tab.setSelected(selected);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setAutoSizeTextTypeUniformWithConfiguration(8, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        tv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        tv.setTextColor(selected ? palette.textPrimary : palette.textSecondary);
        tab.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        View line = new View(this);
        if (selected) line.setBackgroundColor(palette.selectedStroke);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        lineLp.setMargins(dp(8), 0, dp(8), 0);
        tab.addView(line, lineLp);
        tab.setOnClickListener(v -> {
            if (activeTab != tabId) showTab(tabId);
        });
        tabBar.addView(tab, new LinearLayout.LayoutParams(0, dp(44), 1f));
    }

    private void rebuildActiveTabBody() {
        if (Screens.isGone(this)) return;
        bodyContent.removeAllViews();
        backToList.setEnabled(canGoBackToList());
        switch (activeTab) {
            case TAB_WIDGETS:
                buildTabWidgets();
                break;
            case TAB_CALENDARS:
                buildTabCalendarsAndOrder();
                break;
            case TAB_FEATURES:
                buildTabFeatures();
                break;
            case TAB_INTERFACE:
                buildTabInterfaceAndInteraction();
                break;
            case TAB_SYNC_UPDATE:
                buildTabSyncAndUpdate();
                break;
        }
    }

    // =========================================================================
    // 桌面小工具: the list, then the settings of the chosen widget or shortcut
    // =========================================================================

    private void buildTabWidgets() {
        if (editingShortcutId != null) {
            buildShortcutSettings(ShortcutProfileManager.getProfile(this, editingShortcutId));
        } else if (editingProfileId != NOTHING_CHOSEN) {
            buildWidgetSettings();
        } else {
            buildWidgetList();
        }
    }

    private void buildWidgetList() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("選一個小工具來設定"));
        int[] monthIds = MonthGridWidgetProvider.getActiveWidgetIds(this);
        int[] listIds = CalendarWidgetProvider.getActiveWidgetIds(this);
        int[] agendaIds = AgendaWidgetProvider.getActiveWidgetIds(this);
        if (monthIds.length + listIds.length + agendaIds.length == 0) {
            card.addView(makeSubtleNote("桌面上還沒有小工具。用下面的按鈕放一個，再回來設定。"));
        }
        for (int id : monthIds) addWidgetPick(card, id);
        for (int id : listIds) addWidgetPick(card, id);
        for (int id : agendaIds) addWidgetPick(card, id);

        LinearLayout pinRow = makeEqualRow();
        pinRow.setPadding(0, dp(12), 0, 0);
        addEqualButton(pinRow, "＋ 放全月曆", false, () -> requestPin(MonthGridWidgetProvider.class));
        addEqualButton(pinRow, "＋ 放 5×2 清單", false, () -> requestPin(CalendarWidgetProvider.class));
        card.addView(pinRow);
        LinearLayout pinRow2 = makeEqualRow();
        pinRow2.setPadding(0, dp(8), 0, 0);
        addEqualButton(pinRow2, "＋ 放純行程清單", false, () -> requestPin(AgendaWidgetProvider.class));
        card.addView(pinRow2);
        bodyContent.addView(card);

        LinearLayout scCard = makeCard();
        scCard.addView(makeCardTitle("專屬桌面捷徑"));
        List<ShortcutProfileManager.ShortcutProfile> profiles = ShortcutProfileManager.loadProfiles(this);
        scCard.addView(makeSubtleNote("桌面上另外放一顆圖示，點開就是自己的日曆清單和檢視方式，不影響平常的行事曆。"));
        for (ShortcutProfileManager.ShortcutProfile p : profiles) {
            addPickRow(scCard, makeShortcutBadge(p), p.label, describeShortcut(p), () -> chooseShortcut(p.id));
        }
        LinearLayout newRow = makeEqualRow();
        newRow.setPadding(0, dp(12), 0, 0);
        addEqualButton(newRow, "＋ 新增捷徑", false, () ->
                ShortcutProfileManager.showCreateOrEditDialog(this, palette, null, (saved, isNew) -> {
                    chooseShortcut(saved.id);
                    Toast.makeText(this,
                            "✅ 已建立「" + saved.displayTitle() + "」並送出桌面捷徑！請勾選它要顯示的日曆清單",
                            Toast.LENGTH_LONG).show();
                }));
        scCard.addView(newRow);
        bodyContent.addView(scCard);

        LinearLayout defCard = makeCard();
        defCard.addView(makeCardTitle("之後新放的小工具"));
        defCard.addView(makeSubtleNote("新放到桌面的小工具，一開始就照這裡的樣子。已經在桌面上的不會改變。"));
        addWidgetPick(defCard, MonthGridWidgetProvider.PROFILE_MONTH_DEFAULT);
        addWidgetPick(defCard, CalendarWidgetProvider.PROFILE_DEFAULT);
        addWidgetPick(defCard, AgendaWidgetProvider.PROFILE_AGENDA_DEFAULT);
        bodyContent.addView(defCard);
    }

    private void addWidgetPick(LinearLayout card, int profileId) {
        addPickRow(card, makeWidgetBadge(profileId), CalendarWidgetProvider.getWidgetName(this, profileId),
                "顯示 " + countVisibleCalendarsForProfile(profileId) + " 個日曆", () -> chooseWidget(profileId));
    }

    /** A line of the list: tapping it opens the settings of that widget or shortcut. */
    private void addPickRow(LinearLayout card, View badge, String title, String subtitle, Runnable open) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(60));
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(badge, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.setMarginStart(dp(12));
        row.addView(makeNameAndNote(title, subtitle), textLp);
        TextView more = makeRowMark("›");
        more.setTextSize(20f);
        more.setTextColor(palette.textSecondary);
        row.addView(more);
        row.setOnClickListener(v -> open.run());
        card.addView(row);
    }

    private LinearLayout makeNameAndNote(String title, String note) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = new TextView(this);
        nameTv.setText(title);
        nameTv.setTextSize(15f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setTextColor(palette.textPrimary);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(nameTv);
        TextView noteTv = new TextView(this);
        noteTv.setText(note);
        noteTv.setTextSize(12.5f);
        noteTv.setTextColor(palette.textSecondary);
        col.addView(noteTv);
        return col;
    }

    private View makeWidgetBadge(int profileId) {
        View icon = new LineIconView(this, MonthGridWidgetProvider.isMonthGridWidget(this, profileId)
                ? LineIconView.CALENDAR : LineIconView.NOTE, palette.textPrimary);
        icon.setBackground(CalendarDialogs.roundedBg(palette.chipBg, dp(10)));
        return icon;
    }

    private View makeShortcutBadge(ShortcutProfileManager.ShortcutProfile p) {
        TextView badge = new TextView(this);
        badge.setText(p.emoji);
        badge.setTextSize(16f);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(CalendarDialogs.roundedBg(
                palette.isMonochrome ? palette.drawerActivePill : p.accentColor, dp(10)));
        return badge;
    }

    private String describeShortcut(ShortcutProfileManager.ShortcutProfile p) {
        return "顯示 " + ShortcutProfileManager.countVisibleCalendars(this, p.id) + " 個日曆，打開先看「"
                + ShortcutProfileManager.viewModeLabel(ShortcutProfileManager.getViewMode(this, p.id)) + "」";
    }

    /** What is being set, with its own actions below. */
    private LinearLayout addChosenCard(View badge, String title, Supplier<String> note) {
        TextView back = new TextView(this);
        back.setText("‹ 全部小工具與捷徑");
        back.setTextSize(14f);
        back.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        back.setTextColor(palette.isMonochrome ? palette.textPrimary : palette.selectedStroke);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(dp(44));
        back.setPadding(dp(6), 0, dp(12), dp(4));
        back.setOnClickListener(v -> showWidgetList());
        bodyContent.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card = makeCard();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(badge, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.setMarginStart(dp(12));
        LinearLayout text = makeNameAndNote(title, note.get());
        refreshChosenNote = () -> ((TextView) text.getChildAt(1)).setText(note.get());
        row.addView(text, textLp);
        card.addView(row);
        bodyContent.addView(card);
        return card;
    }

    private void buildWidgetSettings() {
        final int pid = editingProfileId;
        boolean isMonth = MonthGridWidgetProvider.isMonthGridWidget(this, pid);
        LinearLayout top = addChosenCard(makeWidgetBadge(pid), CalendarWidgetProvider.getWidgetName(this, pid),
                () -> "顯示 " + countVisibleCalendarsForProfile(pid) + " 個日曆");
        LinearLayout calendars = makeCalendarChecklistCard(pid, null);
        LinearLayout actionRow = makeEqualRow();
        actionRow.setPadding(0, dp(12), 0, 0);
        addEqualButton(actionRow, "勾選日曆", false, () -> bodyScroll.smoothScrollTo(0, calendars.getTop()));
        if (pid > 0) addEqualButton(actionRow, "改名", false, this::showRenameWidgetDialog);
        int others = MonthGridWidgetProvider.getActiveWidgetIds(this).length
                + CalendarWidgetProvider.getActiveWidgetIds(this).length
                + AgendaWidgetProvider.getActiveWidgetIds(this).length - (pid > 0 ? 1 : 0);
        if (others > 0) addEqualButton(actionRow, "套用全部", false, this::confirmCopyToAllWidgets);
        top.addView(actionRow);

        LinearLayout dispCard = makeCard();
        dispCard.addView(makeCardTitle("顯示方式"));
        if (isMonth) {
            // Theme
            int curTheme = MonthGridWidgetProvider.getThemeMode(this, pid);
            dispCard.addView(makeCompactChipSection("外觀主題", new String[]{
                    "跟隨系統", "淺色白底", "深色黑底", "黑白(白底)", "黑白(黑底)"
            }, new int[]{
                    MonthGridWidgetProvider.THEME_SYSTEM,
                    MonthGridWidgetProvider.THEME_LIGHT,
                    MonthGridWidgetProvider.THEME_DARK,
                    MonthGridWidgetProvider.THEME_MONO_LIGHT,
                    MonthGridWidgetProvider.THEME_MONO_DARK
            }, curTheme, val -> {
                MonthGridWidgetProvider.setThemeMode(this, pid, val);
                CalendarWidgetProvider.updateWidget(this, pid);
                rebuildActiveTabBody();
            }));

            // Opacity Stepper
            int curAlpha = MonthGridWidgetProvider.getBgAlphaPercent(this, pid);
            dispCard.addView(makeStepperRow(
                    "背景卡片不透明度",
                    curAlpha + "%",
                    () -> {
                        MonthGridWidgetProvider.setBgAlphaPercent(this, pid, Math.max(0, curAlpha - 10));
                        CalendarWidgetProvider.updateWidget(this, pid);
                        rebuildActiveTabBody();
                    },
                    () -> {
                        MonthGridWidgetProvider.setBgAlphaPercent(this, pid, Math.min(100, curAlpha + 10));
                        CalendarWidgetProvider.updateWidget(this, pid);
                        rebuildActiveTabBody();
                    }));

            // Font & Density
            int curFont = MonthGridWidgetProvider.getFontScaleMode(this, pid);
            dispCard.addView(makeCompactChipSection("字體與行程列密度", new String[]{
                    "小字多筆", "標準", "清晰大字", "特大(10×10)"
            }, new int[]{
                    MonthGridWidgetProvider.FONT_SMALL,
                    MonthGridWidgetProvider.FONT_NORMAL,
                    MonthGridWidgetProvider.FONT_LARGE,
                    MonthGridWidgetProvider.FONT_XLARGE
            }, curFont, val -> {
                MonthGridWidgetProvider.setFontScaleMode(this, pid, val);
                CalendarWidgetProvider.updateWidget(this, pid);
                rebuildActiveTabBody();
            }));

            // First Day of Week
            int curDow = MonthGridWidgetProvider.isStartOnMonday(this, pid) ? 1 : 0;
            dispCard.addView(makeCompactChipSection("每週起始日", new String[]{
                    "週日起始 (日～六)", "週一起始 (一～日)"
            }, new int[]{0, 1}, curDow, val -> {
                MonthGridWidgetProvider.setStartOnMonday(this, pid, val == 1);
                CalendarWidgetProvider.updateWidget(this, pid);
                rebuildActiveTabBody();
            }));

            // Dimming / Saturation
            int curDim = MonthGridWidgetProvider.getDimMode(this, pid);
            dispCard.addView(makeCompactChipSection("日期飽和度樣式", DIM_LABELS, DIM_MODES, curDim, val -> {
                MonthGridWidgetProvider.setDimMode(this, pid, val);
                CalendarWidgetProvider.updateWidget(this, pid);
                rebuildActiveTabBody();
            }));
            dispCard.addView(makeSubtleNote("App 裡的月曆是另一個設定，在「全體設定 → 介面互動」。"));

            // Day Tap Action
            int curTap = MonthGridWidgetProvider.getDayTapAction(this, pid);
            dispCard.addView(makeCompactChipSection("點擊日期格子動作", new String[]{
                    "單日時間軸浮窗", "開啟月視圖", "直接新增行程"
            }, new int[]{
                    MonthGridWidgetProvider.TAP_DAY_OVERVIEW,
                    MonthGridWidgetProvider.TAP_APP_MONTH,
                    MonthGridWidgetProvider.TAP_CREATE_EVENT
            }, curTap, val -> {
                MonthGridWidgetProvider.setDayTapAction(this, pid, val);
                CalendarWidgetProvider.updateWidget(this, pid);
                rebuildActiveTabBody();
            }));

            // Compact Switches
            dispCard.addView(makeCardDivider());
            dispCard.addView(makeSwitchRow("顯示全天行程",
                    CalendarWidgetProvider.showAllDay(this, pid), chk -> {
                        CalendarWidgetProvider.setShowAllDay(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                    }));
            dispCard.addView(makeSwitchRow("行程名稱前顯示 Notion 狀態圖示",
                    CalendarWidgetProvider.showStatusIcon(this, pid), chk -> {
                        CalendarWidgetProvider.setShowStatusIcon(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                    }));
            dispCard.addView(makeSwitchRow("顯示農曆（丙午年月份 ＆ 初一～三十）",
                    MonthGridWidgetProvider.isShowLunar(this, pid), chk -> {
                        MonthGridWidgetProvider.setShowLunar(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                    }));
            dispCard.addView(makeSwitchRow("右上角顯示「⚙」快速設定圖示",
                    MonthGridWidgetProvider.isShowGearButton(this, pid), chk -> {
                        MonthGridWidgetProvider.setShowGearButton(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                    }));
            dispCard.addView(makeSubtleNote(
                    "💡 桌面長按任一小工具 → 點「設定／鉛筆」亦可直接進入該小工具專屬設定；拖拉邊框最高可放大至 10×10 格。"));
        } else {
            // 5x2 Agenda List / Agenda-Only Widget Settings
            boolean agendaOnly = CalendarWidgetProvider.isAgendaOnly(this, pid);
            dispCard.addView(makeSwitchRow("只顯示行程清單（隱藏左側月曆）",
                    agendaOnly, chk -> {
                        CalendarWidgetProvider.setAgendaOnly(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                        rebuildActiveTabBody();
                    }));
            dispCard.addView(makeSwitchRow("顯示全天行程",
                    CalendarWidgetProvider.showAllDay(this, pid), chk -> {
                        CalendarWidgetProvider.setShowAllDay(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                    }));
            dispCard.addView(makeSwitchRow("行程名稱前顯示 Notion 狀態圖示",
                    CalendarWidgetProvider.showStatusIcon(this, pid), chk -> {
                        CalendarWidgetProvider.setShowStatusIcon(this, pid, chk);
                        CalendarWidgetProvider.updateWidget(this, pid);
                    }));
            int curDays = CalendarWidgetProvider.daysToShow(this, pid);
            dispCard.addView(makeStepperRow(
                    agendaOnly ? "清單顯示天數" : "右側清單顯示天數",
                    curDays + " 天",
                    () -> {
                        CalendarWidgetProvider.setDaysToShow(this, pid, curDays - 1);
                        CalendarWidgetProvider.updateWidget(this, pid);
                        rebuildActiveTabBody();
                    },
                    () -> {
                        CalendarWidgetProvider.setDaysToShow(this, pid, curDays + 1);
                        CalendarWidgetProvider.updateWidget(this, pid);
                        rebuildActiveTabBody();
                    }));
        }
        bodyContent.addView(dispCard);
        if (!isMonth) bodyContent.addView(makeExtrasCard(pid));
        addPermissionCardIfNeeded();
        bodyContent.addView(calendars);
    }

    /** What can be added above the agenda of a 5×2 widget. */
    private View makeExtrasCard(int pid) {
        final WidgetExtras.Setup s = WidgetExtras.load(this, pid);
        final Runnable save = () -> {
            WidgetExtras.save(this, pid, s);
            CalendarWidgetProvider.updateWidget(this, pid);
            rebuildActiveTabBody();
        };
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("加值顯示"));
        card.addView(makeSubtleNote("加在右側清單上面。小工具太矮的話，請把它拉高一點。"));
        card.addView(makeSwitchRow("大字顯示今天的班別或行程", s.big, on -> {
            s.big = on;
            save.run();
        }));
        card.addView(makeSwitchRow("倒數到下一個行程", s.countdown, on -> {
            s.countdown = on;
            save.run();
        }));
        if (s.countdown) {
            card.addView(makePillButton(s.countdownWord.isEmpty() ? "倒數哪些行程：全部 ▾"
                    : "倒數哪些行程：標題有「" + s.countdownWord + "」 ▾", false, () -> askText(
                    "只倒數標題有這個字的行程", "例如：開播、出餐。留空就是全部", s.countdownWord, text -> {
                        s.countdownWord = text;
                        save.run();
                    })));
        }
        card.addView(makeCardDivider());
        card.addView(makePillButton("第二個時區：" + (s.city.isEmpty() ? "不顯示" : WidgetExtras.cityName(s.city)) + " ▾",
                false, () -> {
                    String[] names = new String[WidgetExtras.CITIES.length + 1];
                    names[0] = "不顯示";
                    int now = 0;
                    for (int i = 1; i < names.length; i++) {
                        names[i] = WidgetExtras.CITIES[i - 1][0];
                        if (WidgetExtras.CITIES[i - 1][1].equals(s.city)) now = i;
                    }
                    new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                            .setTitle("第二個時區")
                            .setSingleChoiceItems(names, now, (d, w) -> {
                                d.dismiss();
                                s.city = w == 0 ? "" : WidgetExtras.CITIES[w - 1][1];
                                save.run();
                            })
                            .setNegativeButton("取消", null)
                            .show();
                }));
        card.addView(makeSubtleNote("同時顯示這裡和那裡的現在時間。"));
        card.addView(makePillButton("每位家人一行：" + (s.people.isEmpty() ? "不顯示" : String.join("、", s.people)) + " ▾",
                false, () -> askText("每位家人一行", "例如：小明、小美、爸爸", String.join("、", s.people), text -> {
                    s.people = WidgetExtras.split(text);
                    save.run();
                })));
        card.addView(makeSubtleNote("看標題或日曆名稱裡有沒有這個名字，列出每個人接下來的行程。最多 6 位。"));
        return card;
    }

    private void askText(String title, String hint, String now, java.util.function.Consumer<String> onText) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(now);
        input.setTextColor(palette.textPrimary);
        input.setHintTextColor(palette.textSecondary);
        input.setSingleLine(true);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(12), dp(20), 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton("儲存", (d, w) -> onText.accept(input.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void buildShortcutSettings(ShortcutProfileManager.ShortcutProfile p) {
        LinearLayout card = addChosenCard(makeShortcutBadge(p), p.label, () -> describeShortcut(p));
        LinearLayout btnRow = makeEqualRow();
        btnRow.setPadding(0, dp(12), 0, 0);
        addEqualButton(btnRow, "開啟", false, () -> ShortcutProfileManager.openShortcutPreview(this, p.id));
        addEqualButton(btnRow, "放到桌面", false, () -> {
            if (ShortcutProfileManager.requestPinToHomeScreen(this, p)) {
                Toast.makeText(this, "📌 已請求將「" + p.label + "」釘選到主畫面", Toast.LENGTH_SHORT).show();
            }
        });
        addEqualButton(btnRow, "編輯", false, () ->
                ShortcutProfileManager.showCreateOrEditDialog(this, palette, p,
                        (saved, isNew) -> rebuildActiveTabBody()));
        addEqualButton(btnRow, "刪除", false, () -> confirmDeleteShortcutProfile(p));
        card.addView(btnRow);

        card.addView(makeCardDivider());
        int entry = ShortcutProfileManager.appEntryOf(this, p.id);
        card.addView(makeSwitchRow(entry == 0 ? "在 App 清單顯示"
                : "在 App 清單顯示（" + ShortcutProfileManager.appEntryName(this, entry) + "）", entry > 0, on -> {
            if (!ShortcutProfileManager.setShownAsApp(this, p.id, on)) {
                Toast.makeText(this, "App 清單最多放 " + ShortcutProfileManager.APP_ENTRIES + " 個，請先關掉另一個",
                        Toast.LENGTH_LONG).show();
            } else if (on) {
                Toast.makeText(this, "已加到 App 清單，名稱是「" + ShortcutProfileManager.appEntryName(this,
                        ShortcutProfileManager.appEntryOf(this, p.id)) + "」", Toast.LENGTH_LONG).show();
            }
            rebuildActiveTabBody();
        }));
        card.addView(makeSubtleNote("想用桌面手勢叫出來：先打開這個開關，再到桌面的手勢設定選那個 App。"
                + "手勢設定裡如果有「捷徑」，也可以直接選「" + getString(R.string.pick_view_label) + "」。"));

        addPermissionCardIfNeeded();
        bodyContent.addView(makeCalendarChecklistCard(PROFILE_APP_MAIN, p.id));
    }

    private void confirmDeleteShortcutProfile(ShortcutProfileManager.ShortcutProfile p) {
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("刪除桌面捷徑分身")
                .setMessage("確定要刪除「" + p.displayTitle() + "」專屬捷徑設定嗎？（不會刪除任何日曆或 Notion 行程）")
                .setPositiveButton("刪除", (d, w) -> {
                    ShortcutProfileManager.deleteProfile(this, p.id);
                    showWidgetList();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // =========================================================================
    // 全體設定 → 日曆排序（權限 · 新增行程的預設日曆 · App 要顯示的日曆與排序）
    // =========================================================================

    private void buildTabCalendarsAndOrder() {
        addPermissionCardIfNeeded();
        bodyContent.addView(makeDefaultCreateCalendarCard());
        bodyContent.addView(makeListedCalendarsCard());
        bodyContent.addView(makeCalendarChecklistCard(PROFILE_APP_MAIN, null));
    }

    private void addPermissionCardIfNeeded() {
        if (!hasCalPermission()) {
            LinearLayout permCard = makeCard();
            permCard.addView(makeCardTitle("⚠️ 尚未授權系統行事曆權限"));
            permCard.addView(makeSubtleNote("授權後即可讀取 Google／系統日曆，並與 Notion 一併拖曳排序。"));
            String btnText = (askedOnce && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR))
                    ? "前往系統設定開啟行事曆權限"
                    : "① 立即授權系統行事曆權限";
            TextView grantBtn = makePrimaryButton(btnText, () -> {
                if (askedOnce && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR)) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null)));
                } else {
                    requestPermissions(CALENDAR_PERMISSIONS, REQUEST_CALENDAR);
                }
            });
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.topMargin = dp(8);
            permCard.addView(grantBtn, gLp);
            bodyContent.addView(permCard);
        }
    }

    /**
     * Which calendars the app (PROFILE_APP_MAIN), a widget or, with an id, a desktop shortcut shows.
     * The order is the same everywhere.
     */
    private LinearLayout makeCalendarChecklistCard(final int targetId, final String targetShortcutId) {
        final boolean isShortcutTarget = !TextUtils.isEmpty(targetShortcutId);
        final boolean forApp = !isShortcutTarget && targetId == PROFILE_APP_MAIN;
        LinearLayout listCard = makeCard();
        listCard.addView(makeCardTitle(forApp ? "App 要顯示的日曆與排序" : "要顯示的日曆"));
        listCard.addView(makeSubtleNote(forApp
                ? "• 點色塊即可更改這個日曆的顏色。\n"
                        + "• 長按左側「≡」即可拖曳排序（影響月視曆全天行程順序）。\n"
                        + "• 同一個 Notion 資料庫會收在一個群組裡：長按拖曳群組標題可以整組移動，展開後可以在組內排序，"
                        + "或點「↗ 獨立」把單一檢視拿出來單獨排。\n"
                        + "• 桌面小工具和捷徑各有自己的勾選，請到上方的「桌面小工具」選取後設定。"
                : "勾選只影響這個" + (isShortcutTarget ? "捷徑" : "小工具") + "。顏色和拖曳排序是全部共用的。"));

        final Set<String> hiddenSet = isShortcutTarget
                ? ShortcutProfileManager.getHiddenCalendars(this, targetShortcutId)
                : ((targetId == PROFILE_APP_MAIN)
                ? AppPrefs.getAppHiddenCalendars(this)
                : CalendarWidgetProvider.hiddenCalendars(this, targetId));

        LinearLayout rowsContainer = new LinearLayout(this);
        rowsContainer.setOrientation(LinearLayout.VERTICAL);
        rowsContainer.setPadding(0, dp(6), 0, 0);

        int count = ReorderableCalendarList.populate(
                this,
                rowsContainer,
                bodyScroll,
                palette,
                new ReorderableCalendarList.Callbacks() {
                    @Override
                    public boolean isRowChecked(ReorderableCalendarList.CalendarRow row) {
                        return row.synced && !hiddenSet.contains(row.key);
                    }

                    @Override
                    public void onRowCheckedChanged(ReorderableCalendarList.CalendarRow row, boolean checked) {
                        if (checked && !row.isNotion && !row.synced && row.sysCal != null) {
                            boolean ok = enableSync(row.sysCal.id, row.sysCal.accountName, row.sysCal.accountType);
                            Toast.makeText(WidgetConfigActivity.this,
                                    getString(ok ? R.string.sync_requested : R.string.sync_failed, row.title),
                                    Toast.LENGTH_LONG).show();
                        }
                        if (checked) {
                            hiddenSet.remove(row.key);
                            if (!TextUtils.isEmpty(row.groupKey)) hiddenSet.remove(row.groupKey);
                        } else {
                            hiddenSet.add(row.key);
                        }

                        if (isShortcutTarget) {
                            ShortcutProfileManager.setCalendarHidden(
                                    WidgetConfigActivity.this, targetShortcutId, row.key, !checked);
                            if (checked && !TextUtils.isEmpty(row.groupKey)) {
                                ShortcutProfileManager.setCalendarHidden(
                                        WidgetConfigActivity.this, targetShortcutId, row.groupKey, false);
                            }
                        } else if (targetId == PROFILE_APP_MAIN) {
                            AppPrefs.setAppCalendarHidden(WidgetConfigActivity.this, row.key, !checked);
                            if (checked && !TextUtils.isEmpty(row.groupKey)) {
                                AppPrefs.setAppCalendarHidden(WidgetConfigActivity.this, row.groupKey, false);
                            }
                            CalendarWidgetProvider.updateAll(WidgetConfigActivity.this);
                        } else {
                            CalendarWidgetProvider.setCalendarKeyHidden(
                                    WidgetConfigActivity.this, targetId, row.key, !checked);
                            if (checked && !TextUtils.isEmpty(row.groupKey)) {
                                CalendarWidgetProvider.setCalendarKeyHidden(
                                        WidgetConfigActivity.this, targetId, row.groupKey, false);
                            }
                            CalendarWidgetProvider.updateWidget(WidgetConfigActivity.this, targetId);
                        }
                        refreshChosenNote.run();
                        if (checked) syncTicked(java.util.Collections.singletonList(row));
                    }

                    @Override
                    public void onGroupCheckedChanged(
                            List<ReorderableCalendarList.CalendarRow> groupRows, boolean checked) {
                        List<String> keys = new ArrayList<>(groupRows.size() + 1);
                        for (ReorderableCalendarList.CalendarRow r : groupRows) {
                            keys.add(r.key);
                            if (checked && !TextUtils.isEmpty(r.groupKey)) {
                                hiddenSet.remove(r.groupKey);
                                keys.add(r.groupKey);
                            }
                        }
                        if (checked) hiddenSet.removeAll(keys);
                        else hiddenSet.addAll(keys);

                        if (isShortcutTarget) {
                            ShortcutProfileManager.setCalendarKeysHidden(
                                    WidgetConfigActivity.this, targetShortcutId, keys, !checked);
                        } else if (targetId == PROFILE_APP_MAIN) {
                            AppPrefs.setAppCalendarKeysHidden(WidgetConfigActivity.this, keys, !checked);
                            CalendarWidgetProvider.updateAll(WidgetConfigActivity.this);
                        } else {
                            CalendarWidgetProvider.setCalendarKeysHidden(
                                    WidgetConfigActivity.this, targetId, keys, !checked);
                            CalendarWidgetProvider.updateWidget(WidgetConfigActivity.this, targetId);
                        }
                        refreshChosenNote.run();
                        if (checked) syncTicked(groupRows);
                    }

                    @Override
                    public void onOrderChanged() {
                        Toast.makeText(WidgetConfigActivity.this,
                                "✅ 已更新日曆排序（月視曆全天行程順序已同步更新）",
                                Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onCalendarColorClick(ReorderableCalendarList.CalendarRow row) {
                        CalendarDialogs.showCalendarColorPicker(WidgetConfigActivity.this, palette, row,
                                WidgetConfigActivity.this::onCalendarColorChanged);
                    }

                    @Override
                    public void onNotionGroupColorClick(
                            String groupKey, String groupTitle,
                            List<ReorderableCalendarList.CalendarRow> groupRows) {
                        CalendarDialogs.showNotionGroupColorPicker(WidgetConfigActivity.this, palette,
                                groupKey, groupTitle, groupRows,
                                WidgetConfigActivity.this::onCalendarColorChanged);
                    }

                    @Override
                    public void onNotionRemoveClick(ReorderableCalendarList.CalendarRow row) {
                        NotionManager.removeCustomSource(WidgetConfigActivity.this, row.key);
                        rebuildActiveTabBody();
                    }
                });

        if (count == 0) {
            rowsContainer.addView(makeSubtleNote(ReorderableCalendarList.countUnlisted(this) > 0
                    ? "所有日曆都已從清單隱藏，可在「全體設定 → 日曆排序」重新開啟。"
                    : "目前沒有日曆。請先授權系統行事曆，或切換至「同步更新」串接 Notion。"));
        }
        listCard.addView(rowsContainer);
        return listCard;
    }

    // ---- Default calendar for new events

    private View makeDefaultCreateCalendarCard() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("新增行程的預設日曆"));

        List<CalendarDialogs.TargetDestination> dests = CalendarDialogs.loadCreateDestinations(this);
        CalendarDialogs.removeUnlistedDestinations(this, dests, "");
        if (dests.isEmpty()) {
            card.addView(makeSubtleNote("目前沒有可寫入的日曆。請先授權系統行事曆或連接 Notion。"));
            return card;
        }
        String savedKey = AppPrefs.getDefaultCreateCalendar(this);
        int idx = CalendarDialogs.indexOfDestination(dests, savedKey);
        CalendarDialogs.TargetDestination current = dests.get(Math.max(0, idx));
        String label = AppTheme.plainLabel(current.dropdownTitle);

        LinearLayout row = makeCalendarInfoRow(current.color,
                idx >= 0 ? label : "自動 · " + label,
                idx >= 0 ? current.dropdownSubtitle : "使用排序在最上面的可寫入日曆");
        row.addView(makeRowMark("▾"));
        row.setOnClickListener(v -> showDefaultCreateCalendarPicker(dests, idx));
        card.addView(row);
        card.addView(makeSubtleNote(!TextUtils.isEmpty(savedKey) && idx < 0
                ? "原本設定的日曆目前無法使用（已從清單隱藏、變成唯讀或已移除），暫時改用自動。"
                : "點一下即可更換；新增時仍可臨時改選其他日曆。"));
        return card;
    }

    private void showDefaultCreateCalendarPicker(
            List<CalendarDialogs.TargetDestination> dests, int currentIdx) {
        List<CalendarDialogs.TargetDestination> items = new ArrayList<>(dests);
        items.add(0, null); // 自動
        ArrayAdapter<CalendarDialogs.TargetDestination> adapter =
                new ArrayAdapter<CalendarDialogs.TargetDestination>(this, 0, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                CalendarDialogs.TargetDestination td = getItem(position);
                LinearLayout row = td == null
                        ? makeCalendarInfoRow(dests.get(0).color, "自動", "使用排序在最上面的可寫入日曆")
                        : makeCalendarInfoRow(td.color, AppTheme.plainLabel(td.dropdownTitle), td.dropdownSubtitle);
                row.setPadding(dp(24), dp(10), dp(24), dp(10));
                if (position == currentIdx + 1) row.addView(makeRowMark("✓"));
                return row;
            }
        };
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("新增行程的預設日曆")
                .setAdapter(adapter, (d, which) -> {
                    AppPrefs.setDefaultCreateCalendar(this, which == 0 ? "" : dests.get(which - 1).orderKey);
                    rebuildActiveTabBody();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- Which calendars appear in the lists at all

    private View makeListedCalendarsCard() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("清單中要出現的日曆"));
        int total = ReorderableCalendarList.loadOrderedCalendars(this).size();
        int unlisted = ReorderableCalendarList.countUnlisted(this);
        card.addView(makeSubtleNote("用不到的日曆可以整個從清單拿掉：側邊欄、下方勾選清單與新增行程都不再出現，"
                + "行程與提醒也一併不顯示。原本的勾選與排序會保留，隨時可以加回來，不影響雲端資料。"));
        if (total > 0) {
            LinearLayout row = makeEqualRow();
            row.setPadding(0, dp(8), 0, 0);
            addEqualButton(row, "選擇日曆（出現 " + (total - unlisted) + "／隱藏 " + unlisted + "）",
                    false, this::showListedCalendarsDialog);
            card.addView(row);
        }
        return card;
    }

    private void syncTicked(java.util.Collection<ReorderableCalendarList.CalendarRow> rows) {
        ListSync.afterTicked(this, rows, () -> whenUntouched.run(() -> {
            rebuildActiveTabBody();
        }));
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        whenUntouched.onTouch(ev);
        return super.dispatchTouchEvent(ev);
    }

    private void showListedCalendarsDialog() {
        final Set<String> unlisted = AppPrefs.getUnlistedCalendars(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(6), dp(20), dp(6));
        for (ReorderableCalendarList.CalendarRow r : ReorderableCalendarList.loadOrderedCalendars(this)) {
            LinearLayout row = makeCalendarInfoRow(r.rawColor, r.title,
                    r.difference.isEmpty() ? r.standaloneSubtitle : r.difference);
            Switch sw = makeSwitchRow("", !unlisted.contains(r.key), chk -> {
                if (chk) unlisted.remove(r.key);
                else unlisted.add(r.key);
            });
            sw.setContentDescription("在清單中顯示「" + r.title + "」");
            row.addView(sw);
            row.setOnClickListener(v -> sw.toggle());
            box.addView(row);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("清單中要出現的日曆")
                .setView(scroll)
                .setPositiveButton("儲存", (d, w) -> saveUnlistedCalendars(unlisted))
                .setNeutralButton("全部出現", (d, w) -> saveUnlistedCalendars(new HashSet<>()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveUnlistedCalendars(Set<String> keys) {
        AppPrefs.setUnlistedCalendars(this, keys);
        CalendarWidgetProvider.updateAll(this);
        EventReminderManager.scheduleAsync(this);
        rebuildActiveTabBody();
    }

    private TextView makeRowMark(String mark) {
        TextView tv = new TextView(this);
        tv.setText(mark);
        tv.setTextSize(15f);
        tv.setTextColor(palette.textPrimary);
        tv.setPadding(dp(10), 0, dp(4), 0);
        return tv;
    }

    private LinearLayout makeCalendarInfoRow(int color, String title, String subtitle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(AppTheme.displayEventColor(color, palette));
        FrostedColor.outline(dotBg, AppTheme.displayEventColor(color, palette));
        dot.setBackground(dotBg);
        row.addView(dot, new LinearLayout.LayoutParams(dp(12), dp(12)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextSize(14.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setTextColor(palette.textPrimary);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(titleTv);
        if (!TextUtils.isEmpty(subtitle)) {
            TextView subTv = new TextView(this);
            subTv.setText(subtitle);
            subTv.setTextSize(12f);
            subTv.setTextColor(palette.textSecondary);
            subTv.setMaxLines(1);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(subTv);
        }
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.setMarginStart(dp(12));
        row.addView(col, colLp);
        return row;
    }

    // =========================================================================
    // 全體設定 → 介面互動（極簡黑白模式 · 深淺色 · 長按拖曳秒數 · 提醒通知）
    // =========================================================================

    /** One switch per view for the Notion status icon; every widget has its own switch. */
    private View makeStatusIconCard() {
        final String[] labels = {"月", "週", "3 天", "天（含點日期的浮窗）", "時間表", "搜尋結果", "編輯行程的狀態選單"};
        final int[] places = {AppPrefs.VIEW_MONTH, AppPrefs.VIEW_WEEK, AppPrefs.VIEW_DAY_3, AppPrefs.VIEW_DAY_1,
                AppPrefs.VIEW_SCHEDULE, AppPrefs.STATUS_ICON_IN_SEARCH, AppPrefs.STATUS_ICON_IN_EDITOR};
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("Notion 狀態圖示"));
        card.addView(makeSubtleNote("選擇 App 裡哪些畫面要在行程名稱前顯示狀態圖示（待辦、進行中、完成）。"));
        for (int i = 0; i < places.length; i++) {
            final int place = places[i];
            card.addView(makeSwitchRow(labels[i], AppPrefs.isStatusIconShown(this, place),
                    chk -> AppPrefs.setStatusIconShown(this, place, chk)));
        }
        LinearLayout allRow = makeEqualRow();
        allRow.setPadding(0, dp(8), 0, 0);
        for (final boolean on : new boolean[]{true, false}) {
            addEqualButton(allRow, on ? "全部開啟" : "全部關閉", false, () -> {
                for (int place : places) AppPrefs.setStatusIconShown(this, place, on);
                rebuildActiveTabBody();
            });
        }
        card.addView(allRow);
        card.addView(makeSubtleNote("桌面小工具請到上方的「桌面小工具」，選取後各自開關。"));
        return card;
    }

    private void buildTabFeatures() {
        LinearLayout intro = makeCard();
        intro.addView(makeCardTitle("功能開關"));
        intro.addView(makeSubtleNote("不想要的顯示方式或按鈕，在這裡關掉就回到原本的樣子。回到日曆就會套用。"));
        intro.addView(makeCompactChipSection("點空白時段新增行程，從幾分開始",
                new String[]{"每 15 分", "每 30 分", "整點"}, new int[]{15, 30, 60},
                Features.slotMinutes(this), val -> {
                    Features.setSlotMinutes(this, val);
                    rebuildActiveTabBody();
                }));
        intro.addView(makeCompactChipSection("每天第一個行程，提前多久提醒（要先打開下面的開關）",
                new String[]{"30 分", "1 小時", "1.5 小時", "2 小時"}, new int[]{30, 60, 90, 120},
                Features.firstEventMinutes(this), val -> {
                    Features.setFirstEventMinutes(this, val);
                    EventReminderManager.scheduleAsync(this);
                    rebuildActiveTabBody();
                }));
        LinearLayout allRow = makeEqualRow();
        allRow.setPadding(0, dp(8), 0, 0);
        addEqualButton(allRow, "全部恢復成預設", false, () -> {
            Features.resetAll(this);
            applyFeatureChange();
            rebuildActiveTabBody();
        });
        intro.addView(allRow);
        bodyContent.addView(intro);

        String group = "";
        LinearLayout card = null;
        for (Features.Item item : Features.all()) {
            if (!item.group.equals(group)) {
                group = item.group;
                card = makeCard();
                card.addView(makeCardTitle(group));
                bodyContent.addView(card);
            } else {
                View line = new View(this);
                line.setBackgroundColor(palette.divider);
                LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                lineLp.setMargins(0, dp(10), 0, dp(4));
                card.addView(line, lineLp);
            }
            card.addView(makeSwitchRow(item.title, Features.on(this, item), on -> {
                Features.set(this, item, on);
                applyFeatureChange();
            }));
            card.addView(makeSubtleNote(item.note));
        }
    }

    private void applyFeatureChange() {
        CalendarWidgetProvider.updateAll(this);
        EventReminderManager.scheduleAsync(this);
    }

    private void buildTabInterfaceAndInteraction() {
        // 1. Monochrome & Theme Card
        LinearLayout uiCard = makeCard();
        uiCard.addView(makeCardTitle("◐ 介面色彩 ＆ 視覺外觀"));

        uiCard.addView(makeSwitchRow(
                "極簡黑白模式（全 App 與桌面小工具僅保留黑色與白色）",
                AppPrefs.isMonochromeMode(this),
                chk -> {
                    AppPrefs.setMonochromeMode(this, chk);
                    CalendarWidgetProvider.updateAll(this);
                    rebuildAll();
                }));

        int curTheme = AppPrefs.getThemeMode(this);
        uiCard.addView(makeCompactChipSection("底色深淺模式", new String[]{
                "淺色白底", "深色黑底", "跟隨系統"
        }, new int[]{
                AppPrefs.THEME_LIGHT, AppPrefs.THEME_DARK, AppPrefs.THEME_SYSTEM
        }, curTheme, val -> {
            AppPrefs.setThemeMode(this, val);
            CalendarWidgetProvider.updateAll(this);
            rebuildAll();
        }));

        int startMon = AppPrefs.isStartWeekOnMonday(this) ? 1 : 0;
        uiCard.addView(makeCompactChipSection("App 主畫面每週起始日", new String[]{
                "週日起始 (日～六)", "週一起始 (一～日)"
        }, new int[]{0, 1}, startMon, val -> {
            AppPrefs.setStartWeekOnMonday(this, val == 1);
            rebuildActiveTabBody();
        }));

        uiCard.addView(makeCompactChipSection("App 月曆的日期飽和度樣式", DIM_LABELS, DIM_MODES,
                AppPrefs.getMonthDimMode(this), val -> {
                    AppPrefs.setMonthDimMode(this, val);
                    rebuildActiveTabBody();
                }));
        bodyContent.addView(uiCard);

        bodyContent.addView(makeStatusIconCard());

        // 2. Event Long-Press Drag-to-Reschedule Card
        LinearLayout dragCard = makeCard();
        dragCard.addView(makeCardTitle("✋ 時間軸長按拖曳更改行程時間"));
        int curDragMs = AppPrefs.getEventDragHoldMs(this);
        boolean dragEnabled = curDragMs > 0;
        dragCard.addView(makeSwitchRow("啟用按住事件拖曳改時間／跨日移動", dragEnabled, chk -> {
            AppPrefs.setEventDragHoldMs(this, chk ? AppPrefs.DEFAULT_EVENT_DRAG_HOLD_MS : 0);
            rebuildActiveTabBody();
        }));
        if (dragEnabled) {
            LinearLayout stepRow = makeStepperRow(
                    "長按偵測秒數",
                    AppPrefs.formatDragHoldLabel(curDragMs),
                    () -> {
                        AppPrefs.setEventDragHoldMs(this, Math.max(150, curDragMs - 100));
                        rebuildActiveTabBody();
                    },
                    () -> {
                        AppPrefs.setEventDragHoldMs(this, Math.min(3000, curDragMs + 100));
                        rebuildActiveTabBody();
                    });
            TextView customBtn = makePillButton("✏️ 輸入", false, this::promptCustomDragSeconds);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.setMarginStart(dp(6));
            stepRow.addView(customBtn, cLp);
            dragCard.addView(stepRow);
        }
        bodyContent.addView(dragCard);

        // 3. Reminder Notifications Card
        LinearLayout notifCard = makeCard();
        notifCard.addView(makeCardTitle("🔔 行程提醒通知"));
        int notifMode = AppPrefs.getNotifMode(this);
        notifCard.addView(makeCompactChipSection("通知來源範圍", new String[]{
                "全部通知 (Google+Notion)", "僅 Notion", "關閉通知"
        }, new int[]{
                AppPrefs.NOTIF_MODE_ALL, AppPrefs.NOTIF_MODE_NOTION_ONLY, AppPrefs.NOTIF_MODE_OFF
        }, notifMode, val -> {
            AppPrefs.setNotifMode(this, val);
            if (val != AppPrefs.NOTIF_MODE_OFF
                    && Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_POST_NOTIF);
            }
            EventReminderManager.scheduleAsync(this);
            rebuildActiveTabBody();
        }));

        if (notifMode != AppPrefs.NOTIF_MODE_OFF) {
            int notionDef = AppPrefs.getNotionDefaultReminderMinutes(this);
            int snoozeMin = AppPrefs.getSnoozeMinutes(this);
            LinearLayout btnRow = makeEqualRow();
            btnRow.setPadding(0, dp(8), 0, 0);
            addEqualButton(btnRow, "Notion：" + formatShortOffset(notionDef) + " ▾", false,
                    this::showNotionDefaultReminderPicker);
            addEqualButton(btnRow, "延後：" + snoozeMin + "分 ▾", false,
                    this::showSnoozeMinutesPicker);
            addEqualButton(btnRow, "🔔 測試通知", true, this::triggerTestNotifPreview);
            notifCard.addView(btnRow);
        }
        bodyContent.addView(notifCard);

        // 4. Event Alarm Card
        LinearLayout alarmCard = makeCard();
        alarmCard.addView(makeCardTitle("⏰ 行程鬧鐘"));
        alarmCard.addView(makeSubtleNote("在行程編輯頁打開「鬧鐘」後，時間一到會持續響鈴並唸出行程名稱，直到按停止。"
                + "使用手機的鬧鐘音量與鬧鐘鈴聲。\n"
                + "通知：" + (EventReminderManager.canPostNotifications(this) ? "已允許" : "未允許")
                + "　鎖定畫面全螢幕：" + (EventAlarmManager.canShowFullScreen(this) ? "已允許" : "未允許")));
        LinearLayout alarmBtnRow = makeEqualRow();
        alarmBtnRow.setPadding(0, dp(8), 0, 0);
        addEqualButton(alarmBtnRow, "⏰ 測試鬧鐘", true, this::testEventAlarm);
        alarmCard.addView(alarmBtnRow);
        bodyContent.addView(alarmCard);
    }

    // =========================================================================
    // 全體設定 → 同步更新（雲端 1 秒同步診斷 · 摺疊式 Notion 串接 · GitHub 更新）
    // =========================================================================

    private void buildTabSyncAndUpdate() {
        // 0. Direct Google Calendar Official Cloud API v3 (OAuth 2.0) Card
        LinearLayout gCloudCard = makeCard();
        LinearLayout gCloudTitleRow = new LinearLayout(this);
        gCloudTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        gCloudTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView gTitle = makeCardTitle("☁️ Google Calendar 官方 API 直連（0.5 秒）");
        gCloudTitleRow.addView(gTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        gCloudTitleRow.addView(makePillButton("❓ 設定教學", false,
                () -> GoogleCloudCalendarManager.showSetupGuideDialog(this, palette)));
        gCloudCard.addView(gCloudTitleRow);

        boolean googleDirectOn = GoogleCloudCalendarManager.hasConnectedAccount(this);
        TextView gStatus = makeSubtleNote(buildGoogleDirectStatusText(googleDirectOn));
        gStatus.setTextColor(palette.textPrimary);
        gStatus.setPadding(0, dp(4), 0, dp(6));
        gCloudCard.addView(gStatus);

        if (googleDirectOn) {
            LinearLayout gRow1 = makeEqualRow();
            addEqualButton(gRow1, "⚡ 立即直連同步", true, () -> {
                GoogleCloudCalendarManager.pullRecentCloudChangesAsync(this, true);
                CalendarSyncEngine.syncNowBidirectional(this, true);
                Toast.makeText(this, "☁️ 已透過 Google 官方 API 觸發直連同步！", Toast.LENGTH_SHORT).show();
                rebuildActiveTabBody();
            });
            addEqualButton(gRow1, "➕ 連結其他帳號", false, this::startGoogleNativeConnect);
            gCloudCard.addView(gRow1);

            LinearLayout gRow2 = makeEqualRow();
            gRow2.setPadding(0, dp(6), 0, 0);
            addEqualButton(gRow2, "🖥️ Desktop JSON", false, this::showDesktopOAuthJsonDialog);
            addEqualButton(gRow2, "中斷直連", false, this::confirmDisconnectGoogleDirect);
            gCloudCard.addView(gRow2);
        } else {
            LinearLayout gRow1 = makeEqualRow();
            addEqualButton(gRow1, "⚡ 一鍵連結 Google 帳號", true, this::startGoogleNativeConnect);
            addEqualButton(gRow1, "📋 複製 SHA-1", false, this::copySha1ToClipboard);
            gCloudCard.addView(gRow1);

            LinearLayout gRow2 = makeEqualRow();
            gRow2.setPadding(0, dp(6), 0, 0);
            addEqualButton(gRow2, "🖥️ 貼 Desktop OAuth JSON（免 SHA-1 備援）", false,
                    this::showDesktopOAuthJsonDialog);
            gCloudCard.addView(gRow2);
        }
        bodyContent.addView(gCloudCard);

        // 1. Cloud Instant Sync & Diagnostics Card
        LinearLayout syncCard = makeCard();
        syncCard.addView(makeCardTitle("⚡ 系統同步診斷 ＆ 全域立即同步"));
        LinearLayout syncBtns = makeEqualRow();
        addEqualButton(syncBtns, "⚡ 同步診斷 · 省電優化", false,
                () -> CalendarSyncEngine.showSyncDiagnosticsDialog(this, palette));
        addEqualButton(syncBtns, "🔄 立即雙向同步", true, () -> {
            CalendarSyncEngine.enableAllAutoSyncSettings(this);
            CalendarSyncEngine.syncNowBidirectional(this, true);
            if (NotionManager.hasToken(this)) {
                NotionManager.refreshEventsOnlyAsync(this, 0L, new NotionManager.SyncCallback() {
                    @Override
                    public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                        rebuildActiveTabBody();
                    }

                    @Override
                    public void onError(String errorMessage) {
                    }
                });
            }
            Toast.makeText(this, "🔄 已觸發 Google ＆ Notion 立即雙向同步", Toast.LENGTH_SHORT).show();
        });
        syncCard.addView(syncBtns);
        bodyContent.addView(syncCard);

        // 2. Smart Collapsible Notion Integration Card
        LinearLayout notionCard = makeCard();
        LinearLayout notionTitleRow = new LinearLayout(this);
        notionTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        notionTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView nTitle = makeCardTitle("📓 Notion 日曆資料庫串接");
        notionTitleRow.addView(nTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView guideBtn = makePillButton("❓ 連接步驟", false, this::showNotionGuideDialog);
        notionTitleRow.addView(guideBtn);
        notionCard.addView(notionTitleRow);

        boolean connected = NotionManager.hasToken(this);
        NotionManager.CachedWorkspace ws = NotionManager.loadCache(this);

        TextView nStatus = makeSubtleNote(buildNotionStatusText(connected, ws));
        nStatus.setTextColor(palette.textPrimary);
        nStatus.setPadding(0, dp(4), 0, dp(6));
        notionCard.addView(nStatus);

        if (connected) {
            LinearLayout row1 = makeEqualRow();
            addEqualButton(row1, "🔄 同步 Notion", true, () -> runNotionFullScan(NotionManager.getToken(this)));
            addEqualButton(row1, "🔗 貼網址／ID 加入", false, this::showAddNotionByUrlDialog);
            notionCard.addView(row1);

            LinearLayout row2 = makeEqualRow();
            row2.setPadding(0, dp(6), 0, 0);
            if (ws != null && !ws.databases.isEmpty()) {
                addEqualButton(row2, "＋ 新增自訂檢視", false, this::showAddCustomNotionDialog);
            }
            addEqualButton(row2, notionTokenSectionExpanded ? "▲ 收合 Token 管理" : "🔑 Token／權限管理 ▾",
                    false, () -> {
                        notionTokenSectionExpanded = !notionTokenSectionExpanded;
                        rebuildActiveTabBody();
                    });
            notionCard.addView(row2);
        }

        if (!connected || notionTokenSectionExpanded) {
            notionCard.addView(makeCardDivider());
            final EditText tokenInput = new EditText(this);
            tokenInput.setHint("貼上 Notion Integration Secret (ntn_... / secret_...)");
            tokenInput.setText(draftNotionToken != null ? draftNotionToken : NotionManager.getToken(this));
            tokenInput.setTextSize(13.5f);
            tokenInput.setTextColor(palette.textPrimary);
            tokenInput.setHintTextColor(palette.textDim);
            tokenInput.setMaxLines(2);
            tokenInput.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            notionCard.addView(tokenInput);

            LinearLayout tokActions = makeEqualRow();
            tokActions.setPadding(0, dp(6), 0, 0);
            addEqualButton(tokActions, "🌐 取得 Token／Access", false, () -> openUrl(NOTION_INTEGRATIONS_URL));
            addEqualButton(tokActions, "💾 儲存並同步", true, () -> {
                String raw = tokenInput.getText().toString().trim();
                draftNotionToken = raw;
                if (raw.isEmpty()) {
                    Toast.makeText(this, "請先貼上 Notion Integration Token", Toast.LENGTH_SHORT).show();
                    return;
                }
                runNotionFullScan(raw);
            });
            if (connected) {
                addEqualButton(tokActions, "中斷", false, this::confirmClearNotion);
            }
            notionCard.addView(tokActions);
        }
        bodyContent.addView(notionCard);

        addGoogleMapsCard();

        // 3. GitHub In-App Updater Card
        LinearLayout updCard = makeCard();
        updCard.addView(makeCardTitle("🚀 App 內版本更新（GitHub Releases）"));
        TextView updStatus = makeSubtleNote(updateStatusMessage);
        updStatus.setTextColor(palette.textPrimary);
        updCard.addView(updStatus);

        if (downloadProgressPct >= 0) {
            ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            pb.setProgress(downloadProgressPct);
            pb.setProgressTintList(ColorStateList.valueOf(palette.selectedStroke));
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pbLp.topMargin = dp(6);
            updCard.addView(pb, pbLp);
        }

        LinearLayout updBtns = makeEqualRow();
        updBtns.setPadding(0, dp(8), 0, 0);
        addEqualButton(updBtns, checkingOrDownloadingUpdate ? "⏳ 處理中…" : "檢查更新",
                false, () -> {
                    if (!checkingOrDownloadingUpdate) checkForGithubUpdate(true);
                });
        if (latestRelease != null && !TextUtils.isEmpty(latestRelease.apkDownloadUrl)) {
            addEqualButton(updBtns,
                    latestRelease.hasNewerUpdate ? "⬇️ 下載安裝新版" : "重新下載安裝",
                    latestRelease.hasNewerUpdate,
                    () -> {
                        if (!checkingOrDownloadingUpdate) startDownloadAndInstall();
                    });
        }
        addEqualButton(updBtns, "GitHub ↗", false, () -> openUrl(GITHUB_REPO_URL));
        updCard.addView(updBtns);
        bodyContent.addView(updCard);

        // 4. What the phone has to allow
        LinearLayout permCard = makeCard();
        permCard.addView(makeCardTitle("🔐 手機權限"));
        List<Permissions.Item> missing = Permissions.missing(this);
        permCard.addView(makeSubtleNote((missing.isEmpty() ? "✅ 需要的權限都開好了。"
                : "⚠️ 還有 " + missing.size() + " 個沒開：" + Permissions.names(missing) + "。")
                + "\n每次更新後會自動檢查一次，有缺的會跳出來提醒你。"));
        LinearLayout permBtns = makeEqualRow();
        permBtns.setPadding(0, dp(8), 0, 0);
        addEqualButton(permBtns, missing.isEmpty() ? "查看權限" : "開啟權限", !missing.isEmpty(),
                () -> startActivity(new Intent(this, PermissionsActivity.class)));
        permCard.addView(permBtns);
        bodyContent.addView(permCard);
    }

    private void addGoogleMapsCard() {
        boolean ready = GoogleMaps.isReady(this);
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("🗺️ Google 地圖：自動查路程"));
        TextView status = makeSubtleNote(!mapsStatus.isEmpty() ? mapsStatus
                : ready ? "✅ 已經設定好。今天查了 " + GoogleMaps.askedToday(this) + " 次（免費金鑰每天 "
                + GoogleMaps.FREE_PER_DAY + " 次，查一種走法算 1 次）。"
                : "⚪ 還沒設定。貼上金鑰後，行程的「車程時間」會自動查你常用的走法要多久，其他走法點一下就查，出門前還會再看一次路況，塞車就提早通知。");
        status.setTextColor(palette.textPrimary);
        card.addView(status);
        if (!ready) {
            card.addView(makeSubtleNote("1. 按「取得免費金鑰」，用你的 Gmail 登入，建立 Maps Demo Key（不用信用卡）\n"
                    + "2. 複製金鑰，貼到下面\n3. 按「儲存並測試」"));
        }

        EditText keyInput = mapsInput("貼上金鑰（AIza…）", GoogleMaps.key(this),
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        card.addView(keyInput);
        card.addView(makeSubtleNote("平常從哪裡出發（家裡或公司的地址，可以晚點再填）"));
        EditText homeInput = mapsInput("例如：台中市西屯區台灣大道三段 99 號", GoogleMaps.home(this),
                InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS);
        card.addView(homeInput);

        LinearLayout buttons = makeEqualRow();
        buttons.setPadding(0, dp(8), 0, 0);
        addEqualButton(buttons, "取得免費金鑰", false, () -> openUrl(GoogleMaps.KEY_PAGE));
        addEqualButton(buttons, testingMaps ? "測試中…" : "儲存並測試", true, () -> {
            if (testingMaps) return;
            GoogleMaps.setKey(this, keyInput.getText().toString());
            GoogleMaps.setHome(this, homeInput.getText().toString());
            if (GoogleMaps.isReady(this)) {
                testMaps();
            } else {
                Toast.makeText(this, "請先貼上金鑰", Toast.LENGTH_SHORT).show();
            }
        });
        if (ready) {
            addEqualButton(buttons, "移除金鑰", false, () -> {
                GoogleMaps.setKey(this, "");
                mapsStatus = "";
                rebuildActiveTabBody();
            });
        }
        card.addView(buttons);
        card.addView(makeSubtleNote("金鑰只存在手機裡，只會傳給 Google 地圖。路程和路況來自 Google Maps。"
                + "查不到或次數用完時，還是可以自己填分鐘。"));
        bodyContent.addView(card);
    }

    private EditText mapsInput(String hint, String text, int type) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(text);
        input.setTextSize(13.5f);
        input.setTextColor(palette.textPrimary);
        input.setHintTextColor(palette.textDim);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | type);
        return input;
    }

    private void testMaps() {
        testingMaps = true;
        mapsStatus = "正在問 Google 地圖…";
        rebuildActiveTabBody();
        new Thread(() -> {
            String result;
            try {
                MapsMcp.Way way = GoogleMaps.tryKey(this);
                result = "✅ 可以用了。測試：台北車站走到台北 101 約 " + TravelTime.minutes(way.minutes())
                        + "，" + GoogleMaps.kilometers(way.meters) + "。";
                EventReminderManager.scheduleAsync(this);
            } catch (MapsMcp.Failure e) {
                result = "⚠️ " + e.getMessage();
            }
            final String shown = result;
            runOnUiThread(() -> {
                testingMaps = false;
                mapsStatus = shown;
                if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
            });
        }).start();
    }

    private String buildGoogleDirectStatusText(boolean connected) {
        if (!connected) {
            return "⚪ 尚未啟用官方 API 直連（目前使用 Android 系統背景 SyncAdapter）。\n"
                    + "啟用後新增／修改／刪除／拖曳行程皆像 Notion 一樣 ~0.5 秒 HTTPS 直寫 Google 雲端，無視 15% 省電模式限制！";
        }
        Set<String> emails = GoogleCloudCalendarManager.getConnectedEmails(this);
        long lastMs = GoogleCloudCalendarManager.getLastCloudSyncMillis(this);
        String timeStr = lastMs > 0L
                ? DateTimeFormatter.ofPattern("MM/dd HH:mm:ss", Locale.TAIWAN)
                .format(Instant.ofEpochMilli(lastMs).atZone(ZoneId.systemDefault()))
                : "剛剛";
        return "✅ 已啟用 HTTPS 雲端直連：" + TextUtils.join("、", emails)
                + "\n新增／修改／刪除／拖曳行程皆 ~0.5 秒直寫 Google 雲端（無視省電模式）· 上次直連：" + timeStr;
    }

    private void copySha1ToClipboard() {
        String sha1 = GoogleCloudCalendarManager.getAppSigningSha1(this);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("SHA-1", sha1));
        }
        Toast.makeText(this, "✅ 已複製 SHA-1 指紋：\n" + sha1, Toast.LENGTH_LONG).show();
    }

    private void startGoogleNativeConnect() {
        if (!hasCalPermission()) {
            requestPermissions(CALENDAR_PERMISSIONS, REQUEST_CALENDAR);
            Toast.makeText(this, "請先允許日曆權限，以便對應本機 Google 日曆帳號", Toast.LENGTH_SHORT).show();
            return;
        }
        GoogleCloudCalendarManager.startNativeGoogleAuthorize(this, null,
                new GoogleCloudCalendarManager.AuthCallback() {
                    @Override
                    public void onAuthorized(String email, int calendarCount) {
                        if (Screens.isGone(WidgetConfigActivity.this)) return;
                        Toast.makeText(WidgetConfigActivity.this,
                                "✅ Google 官方雲端 API 直連已啟用：" + email + "（" + calendarCount + " 個日曆）",
                                Toast.LENGTH_LONG).show();
                        rebuildAll();
                    }

                    @Override
                    public void onError(String message, boolean needsGcpSetup) {
                        if (Screens.isGone(WidgetConfigActivity.this)) return;
                        AlertDialog.Builder b = new AlertDialog.Builder(
                                WidgetConfigActivity.this, AppTheme.dialogTheme(palette))
                                .setTitle("Google 雲端 API 授權提示")
                                .setMessage(message)
                                .setNegativeButton("關閉", null);
                        if (needsGcpSetup) {
                            b.setPositiveButton("查看 2 分鐘設定教學", (d, w) ->
                                    GoogleCloudCalendarManager.showSetupGuideDialog(WidgetConfigActivity.this, palette));
                            b.setNeutralButton("貼 Desktop JSON", (d, w) ->
                                    showDesktopOAuthJsonDialog());
                        }
                        b.show();
                    }
                });
    }

    private void showDesktopOAuthJsonDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(6));

        TextView tip = new TextView(this);
        tip.setText("若不想在 Google Cloud 設定 Android SHA-1，可在「Google Cloud Console → 憑證 → 建立 OAuth 用戶端 ID」選「電腦版應用程式 (Desktop app)」，將下載的整份 JSON 內容（或 Client ID）貼在下方，點擊開始瀏覽器授權：");
        tip.setTextSize(12.8f);
        tip.setTextColor(palette.textSecondary);
        tip.setLineSpacing(dp(2), 1f);
        box.addView(tip);

        final EditText jsonInput = new EditText(this);
        jsonInput.setHint("貼上整份 client_secret_*.json 內容，或 Desktop Client ID (.apps.googleusercontent.com)");
        jsonInput.setText(GoogleCloudCalendarManager.getDesktopClientId(this));
        jsonInput.setTextSize(13f);
        jsonInput.setTextColor(palette.textPrimary);
        jsonInput.setHintTextColor(palette.textDim);
        jsonInput.setMinLines(3);
        jsonInput.setMaxLines(6);
        LinearLayout.LayoutParams jLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        jLp.topMargin = dp(8);
        box.addView(jsonInput, jLp);

        final EditText secInput = new EditText(this);
        secInput.setHint("選填：Client Secret（若上方貼的是整份 JSON 則自動解析，免填）");
        secInput.setText(GoogleCloudCalendarManager.getDesktopClientSecret(this));
        secInput.setTextSize(13f);
        secInput.setTextColor(palette.textPrimary);
        secInput.setHintTextColor(palette.textDim);
        secInput.setSingleLine(true);
        box.addView(secInput);

        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("Desktop OAuth 瀏覽器直連授權")
                .setView(box)
                .setPositiveButton("開啟瀏覽器授權", (d, w) -> {
                    String raw = jsonInput.getText().toString().trim();
                    String sec = secInput.getText().toString().trim();
                    GoogleCloudCalendarManager.startDesktopLoopbackPkceAuth(
                            this, raw, sec, new GoogleCloudCalendarManager.AuthCallback() {
                                @Override
                                public void onAuthorized(String email, int calendarCount) {
                                    if (Screens.isGone(WidgetConfigActivity.this)) return;
                                    Toast.makeText(WidgetConfigActivity.this,
                                            "✅ Google 官方雲端 API 直連已啟用：" + email + "（" + calendarCount + " 個日曆）",
                                            Toast.LENGTH_LONG).show();
                                    rebuildAll();
                                }

                                @Override
                                public void onError(String message, boolean needsGcpSetup) {
                                    if (Screens.isGone(WidgetConfigActivity.this)) return;
                                    new AlertDialog.Builder(WidgetConfigActivity.this, AppTheme.dialogTheme(palette))
                                            .setTitle("Desktop OAuth 授權失敗")
                                            .setMessage(message)
                                            .setPositiveButton("確定", null)
                                            .show();
                                }
                            });
                })
                .setNeutralButton("開啟憑證建立頁", (d, w) ->
                        openUrl(GoogleCloudCalendarManager.URL_GCP_CREDENTIALS))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDisconnectGoogleDirect() {
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("中斷 Google 官方雲端 API 直連")
                .setMessage("確定要移除已授權的 Google 雲端 API 權杖嗎？\n（中斷後本機行程不會遺失，將自動退回 Android 系統背景同步模式。）")
                .setPositiveButton("中斷直連", (d, w) -> {
                    GoogleCloudCalendarManager.disconnectAll(this);
                    Toast.makeText(this, "已中斷 Google 雲端 API 直連，改回系統背景同步", Toast.LENGTH_SHORT).show();
                    rebuildAll();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ======================== COMPACT UI BUILDING HELPERS ========================

    private interface IntConsumer {
        void accept(int val);
    }

    private interface BoolConsumer {
        void accept(boolean val);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(palette.bgCell);
        bg.setStroke(Math.max(1, dp(1)), palette.divider);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeCardTitle(String title) {
        TextView tv = new TextView(this);
        tv.setText(AppTheme.plainLabel(title));
        tv.setTextSize(17f);
        tv.setTypeface(AppTheme.titleTypeface());
        tv.setTextColor(palette.textPrimary);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private TextView makeSubtleNote(String text) {
        TextView tv = new TextView(this);
        tv.setText(AppTheme.plainLabel(text));
        tv.setTextSize(12.6f);
        tv.setTextColor(palette.textSecondary);
        tv.setLineSpacing(dp(2), 1f);
        tv.setPadding(0, dp(4), 0, dp(2));
        return tv;
    }

    private View makeCardDivider() {
        View v = new View(this);
        v.setBackgroundColor(palette.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout makeEqualRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private void addEqualButton(LinearLayout row, String label, boolean primary, Runnable onClick) {
        TextView tv = primary ? makePrimaryButton(label, onClick) : makePillButton(label, false, onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(6));
        tv.setLayoutParams(lp);
        row.addView(tv);
    }

    private TextView makePrimaryButton(String label, Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(AppTheme.plainLabel(label));
        tv.setTextSize(12.8f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(9), dp(12), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(palette.todayFill);
        tv.setBackground(bg);
        tv.setTextColor(palette.todayText);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView makePillButton(String label, boolean active, Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(AppTheme.plainLabel(label));
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(11), dp(8), dp(11), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (active) {
            bg.setColor(palette.drawerActivePill);
            tv.setTextColor(palette.drawerActiveText);
        } else {
            bg.setColor(palette.chipBg);
            bg.setStroke(Math.max(1, dp(1)), palette.divider);
            tv.setTextColor(palette.textPrimary);
        }
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private HorizontalScrollView wrapHScroll(View child) {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(child);
        return hsv;
    }

    private View makeCompactChipSection(
            String label, String[] names, int[] values, int currentVal, IntConsumer onPick) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(6), 0, dp(2));

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(12.2f);
        lb.setTypeface(Typeface.DEFAULT_BOLD);
        lb.setTextColor(palette.textSecondary);
        lb.setPadding(0, 0, 0, dp(4));
        col.addView(lb);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < names.length; i++) {
            final int v = values[i];
            TextView chip = makePillButton(names[i], currentVal == v, () -> onPick.accept(v));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            chip.setLayoutParams(lp);
            row.addView(chip);
        }
        col.addView(wrapHScroll(row));
        return col;
    }

    private LinearLayout makeStepperRow(String label, String valueText, Runnable onMinus, Runnable onPlus) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(2));

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(13.8f);
        lb.setTypeface(Typeface.DEFAULT_BOLD);
        lb.setTextColor(palette.textPrimary);
        row.addView(lb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView minus = makePillButton(" − ", false, onMinus);
        row.addView(minus);

        TextView val = new TextView(this);
        val.setText(valueText);
        val.setTextSize(14f);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setTextColor(palette.textPrimary);
        val.setGravity(Gravity.CENTER);
        val.setMinimumWidth(dp(58));
        row.addView(val);

        TextView plus = makePillButton(" ＋ ", false, onPlus);
        row.addView(plus);
        return row;
    }

    private Switch makeSwitchRow(String label, boolean checked, BoolConsumer onToggle) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(13.8f);
        sw.setTextColor(palette.textPrimary);
        sw.setMinHeight(dp(40));
        sw.setChecked(checked);
        sw.setThumbTintList(ColorStateList.valueOf(checked ? palette.selectedStroke : palette.textDim));
        sw.setTrackTintList(ColorStateList.valueOf(
                AppTheme.blend(palette.textDim, palette.bgCell, 0.45f)));
        sw.setOnCheckedChangeListener((b, chk) -> {
            sw.setThumbTintList(ColorStateList.valueOf(chk ? palette.selectedStroke : palette.textDim));
            onToggle.accept(chk);
        });
        return sw;
    }

    // ======================== ACTIONS & DIALOGS ========================

    private void requestPin(Class<?> providerClass) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(this);
        if (mgr != null && mgr.isRequestPinAppWidgetSupported()) {
            mgr.requestPinAppWidget(new ComponentName(this, providerClass), null, null);
        } else {
            Toast.makeText(this, R.string.pin_unsupported, Toast.LENGTH_LONG).show();
        }
    }

    private int countVisibleCalendarsForProfile(int profileId) {
        List<ReorderableCalendarList.CalendarRow> all = ReorderableCalendarList.loadListedCalendars(this);
        Set<String> hidden = CalendarWidgetProvider.hiddenCalendars(this, profileId);
        int vis = 0;
        for (ReorderableCalendarList.CalendarRow r : all) {
            if (r.synced && !hidden.contains(r.key)) vis++;
        }
        return vis;
    }

    private void showRenameWidgetDialog() {
        if (editingProfileId <= 0) return;
        EditText input = new EditText(this);
        input.setHint("例如：主桌面月曆、工作排班、家庭行事曆");
        input.setText(CalendarWidgetProvider.getRawWidgetNickname(this, editingProfileId));
        input.setTextColor(palette.textPrimary);
        input.setHintTextColor(palette.textSecondary);
        input.setSingleLine(true);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(12), dp(20), 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("修改小工具 #" + editingProfileId + " 名稱")
                .setView(wrap)
                .setPositiveButton("儲存", (d, w) -> {
                    CalendarWidgetProvider.setWidgetNickname(this, editingProfileId, input.getText().toString());
                    rebuildActiveTabBody();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmCopyToAllWidgets() {
        String srcName = CalendarWidgetProvider.getWidgetName(this, editingProfileId);
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("套用到所有小工具")
                .setMessage("要把「" + srcName + "」的顯示設定與勾選日曆，一併套用到手機上所有桌面小工具嗎？")
                .setPositiveButton("全部套用", (d, w) -> {
                    CalendarWidgetProvider.copyProfileToAllWidgets(this, editingProfileId);
                    Toast.makeText(this, "已套用到所有小工具", Toast.LENGTH_SHORT).show();
                    rebuildActiveTabBody();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptCustomDragSeconds() {
        int cur = AppPrefs.getEventDragHoldMs(this);
        float initSec = (cur > 0 ? cur : AppPrefs.DEFAULT_EVENT_DRAG_HOLD_MS) / 1000f;

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(String.format(Locale.US, cur % 100 == 0 ? "%.1f" : "%.2f", initSec));
        input.setTextColor(palette.textPrimary);
        input.setSelection(input.getText().length());
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(12), dp(20), 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("自訂長按拖曳偵測秒數")
                .setMessage("輸入按住事件幾秒後啟動拖曳（0.15 ～ 3.0 秒；輸入 0 關閉）：")
                .setView(wrap)
                .setPositiveButton("儲存", (d, w) -> {
                    try {
                        float sec = Float.parseFloat(input.getText().toString().trim());
                        int ms = sec <= 0f ? 0 : Math.round(sec * 1000f);
                        AppPrefs.setEventDragHoldMs(this, ms);
                        rebuildActiveTabBody();
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "請輸入有效數字（例如 0.5）", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static String formatShortOffset(int min) {
        if (min < 0) return "不預設";
        if (min == 0) return "開始時";
        if (min % 60 == 0) return (min / 60) + "小時前";
        return min + "分前";
    }

    private void showNotionDefaultReminderPicker() {
        final int[] opts = {0, 5, 10, 15, 30, 60, 120, -1};
        final String[] labels = {
                "活動開始時", "5 分鐘之前", "10 分鐘之前（預設）", "15 分鐘之前",
                "30 分鐘之前", "1 小時之前", "2 小時之前", "不自動提醒"
        };
        int cur = AppPrefs.getNotionDefaultReminderMinutes(this);
        int checked = 2;
        for (int i = 0; i < opts.length; i++) if (opts[i] == cur) checked = i;
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("Notion 行程預設提醒時間")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    AppPrefs.setNotionDefaultReminderMinutes(this, opts[which]);
                    EventReminderManager.scheduleAsync(this);
                    rebuildActiveTabBody();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSnoozeMinutesPicker() {
        final int[] opts = {5, 10, 15, 30, 60};
        final String[] labels = {"5 分鐘", "10 分鐘（預設）", "15 分鐘", "30 分鐘", "1 小時"};
        int cur = AppPrefs.getSnoozeMinutes(this);
        int checked = 1;
        for (int i = 0; i < opts.length; i++) if (opts[i] == cur) checked = i;
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("通知「延後」預設時間")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    AppPrefs.setSnoozeMinutes(this, opts[which]);
                    rebuildActiveTabBody();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void testEventAlarm() {
        if (!EventAlarmManager.ensurePermissions(this)) return;
        EventAlarmManager.Ring ring = new EventAlarmManager.Ring();
        ring.titles.add("測試行程鬧鐘");
        ring.details.add("聽得到鈴聲和行程名稱就代表正常");
        EventAlarmService.ring(this, ring);
    }

    private void triggerTestNotifPreview() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_POST_NOTIF);
            return;
        }
        if (!EventReminderManager.canPostNotifications(this)) {
            Toast.makeText(this, "請先在系統設定開啟通知權限", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            } catch (Exception ignored) {
            }
            return;
        }
        new Thread(() -> {
            boolean sent = EventReminderManager.sendPreviewNotifications(getApplicationContext());
            runOnUiThread(() -> {
                if (sent) {
                    Toast.makeText(this, "✅ 已發送測試通知，請下拉通知欄查看！", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    // ======================== NOTION & GITHUB UPDATER ========================

    private String buildNotionStatusText(boolean connected, NotionManager.CachedWorkspace ws) {
        if (!TextUtils.isEmpty(transientNotionMessage)) {
            return transientNotionMessage;
        }
        if (!connected) {
            return "尚未連接 Notion（貼上 Integration Token 即可雙向同步資料庫）";
        }
        if (ws != null) {
            long lastMs = NotionManager.getLastSyncMillis(this);
            String timeStr = lastMs > 0
                    ? Instant.ofEpochMilli(lastMs).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("HH:mm"))
                    : "--:--";
            String base = String.format(Locale.TAIWAN,
                    "✅ 已連結：%s（%d 個檢視 · %d 筆近期行程 · %s 同步）",
                    ws.workspaceName, ws.sources.size(), ws.events.size(), timeStr);
            if (ws.sources.isEmpty()) {
                base += "\n⚠️ 尚未抓到授權資料庫，請至 Integration 的 Access 分頁勾選資料庫，或點「貼網址／ID 加入」。";
            }
            return base;
        }
        return "已儲存 Token，請點「同步 Notion」開始掃描";
    }

    private void showNotionGuideDialog() {
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("Notion 串接三步驟教學")
                .setMessage(getString(R.string.notion_guide))
                .setPositiveButton("前往 Notion 設定頁 ↗", (d, w) -> openUrl(NOTION_INTEGRATIONS_URL))
                .setNegativeButton("好", null)
                .show();
    }

    private void runNotionFullScan(String rawToken) {
        NotionManager.saveToken(this, rawToken);
        draftNotionToken = null;
        transientNotionMessage = "⏳ 正在連接 Notion 並掃描資料庫與近期行程…";
        rebuildActiveTabBody();

        NotionManager.scanWorkspaceAndSyncAsync(this, new NotionManager.SyncCallback() {
            @Override
            public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                transientNotionMessage = null;
                notionTokenSectionExpanded = (sourceCount == 0);
                rebuildActiveTabBody();
                Toast.makeText(WidgetConfigActivity.this,
                        "已同步「" + workspaceName + "」：" + sourceCount + " 個檢視、" + eventCount + " 筆行程",
                        Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(String errorMessage) {
                transientNotionMessage = "❌ " + errorMessage;
                rebuildActiveTabBody();
            }
        });
    }

    private void showAddNotionByUrlDialog() {
        EditText input = new EditText(this);
        input.setHint("貼上 Notion 資料庫網址 (https://www.notion.so/...) 或 32 碼 ID");
        input.setTextColor(palette.textPrimary);
        input.setHintTextColor(palette.textSecondary);
        input.setMaxLines(3);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(12), dp(20), 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("貼上資料庫連結／ID 加入")
                .setView(wrap)
                .setPositiveButton("讀取並加入", (d, w) -> {
                    String link = input.getText().toString().trim();
                    if (link.isEmpty()) return;
                    transientNotionMessage = "⏳ 正在直接讀取指定的 Notion 資料庫…";
                    rebuildActiveTabBody();
                    NotionManager.addDatabaseByUrlOrIdAsync(this, link, new NotionManager.SyncCallback() {
                        @Override
                        public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                            transientNotionMessage = null;
                            rebuildActiveTabBody();
                            Toast.makeText(WidgetConfigActivity.this,
                                    "✅ 成功加入資料庫（共快取 " + eventCount + " 筆行程）",
                                    Toast.LENGTH_LONG).show();
                        }

                        @Override
                        public void onError(String errorMessage) {
                            transientNotionMessage = "❌ " + errorMessage;
                            rebuildActiveTabBody();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClearNotion() {
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("中斷 Notion 連結")
                .setMessage("確定要清除本機儲存的 Notion Token 與快取行程嗎？")
                .setPositiveButton("中斷並清除", (d, w) -> {
                    NotionManager.clearAccount(this);
                    draftNotionToken = "";
                    transientNotionMessage = null;
                    notionTokenSectionExpanded = false;
                    rebuildActiveTabBody();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddCustomNotionDialog() {
        NotionManager.CachedWorkspace ws = NotionManager.loadCache(this);
        if (ws == null || ws.databases.isEmpty()) {
            Toast.makeText(this, "請先同步出至少一個 Notion 資料庫", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] dbNames = new String[ws.databases.size()];
        for (int i = 0; i < ws.databases.size(); i++) {
            NotionManager.NotionDatabaseMeta db = ws.databases.get(i);
            dbNames[i] = (TextUtils.isEmpty(db.iconEmoji) ? "" : db.iconEmoji + " ") + db.title;
        }
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("選擇 Notion 資料庫")
                .setItems(dbNames, (d1, dbIdx) -> promptViewForCustomNotion(ws.databases.get(dbIdx)))
                .show();
    }

    private void promptViewForCustomNotion(NotionManager.NotionDatabaseMeta db) {
        int viewCount = db.views.size();
        String[] viewLabels = new String[viewCount + 1];
        viewLabels[0] = "📋 全部項目（不套用檢視表篩選）";
        for (int i = 0; i < viewCount; i++) {
            NotionManager.ViewOption v = db.views.get(i);
            String vName = TextUtils.isEmpty(v.name) ? ("檢視 " + (i + 1)) : v.name;
            String badge = !TextUtils.isEmpty(v.iconEmoji) ? v.iconEmoji : NotionManager.viewTypeBadge(v.type);
            String fSum = !TextUtils.isEmpty(v.filterSummary)
                    ? v.filterSummary
                    : NotionManager.summarizeFilter(v.filterJson);
            viewLabels[i + 1] = badge + " " + vName
                    + (TextUtils.isEmpty(fSum) ? "（無篩選 · 全部項目）" : ("（" + fSum + "）"));
        }
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("選擇要套用的檢視篩選清單")
                .setItems(viewLabels, (d2, viewChoice) -> {
                    NotionManager.ViewOption chosenView = viewChoice == 0 ? null : db.views.get(viewChoice - 1);
                    promptDatePropForCustomNotion(db, chosenView);
                })
                .show();
    }

    private void promptDatePropForCustomNotion(
            NotionManager.NotionDatabaseMeta db, NotionManager.ViewOption viewOrNull) {
        if (db.dateProps.size() == 1) {
            promptColorForCustomNotion(db, viewOrNull, db.dateProps.get(0));
            return;
        }
        String[] propLabels = new String[db.dateProps.size()];
        for (int i = 0; i < db.dateProps.size(); i++) {
            NotionManager.DatePropOption p = db.dateProps.get(i);
            propLabels[i] = p.name + ("date".equals(p.type) ? "" : " (" + p.type + ")");
        }
        new AlertDialog.Builder(this, AppTheme.dialogTheme(palette))
                .setTitle("選擇日期欄位")
                .setItems(propLabels, (d3, propIdx) ->
                        promptColorForCustomNotion(db, viewOrNull, db.dateProps.get(propIdx)))
                .show();
    }

    private void promptColorForCustomNotion(
            NotionManager.NotionDatabaseMeta db,
            NotionManager.ViewOption viewOrNull,
            NotionManager.DatePropOption dateProp) {
        ColorPicker.show(this, palette, "選擇代表顏色", 0, false, color -> {
            transientNotionMessage = "⏳ 正在新增自訂檢視並同步行程…";
            rebuildActiveTabBody();
            NotionManager.addCustomSourceAndSync(this, db, viewOrNull, dateProp, color,
                    new NotionManager.SyncCallback() {
                        @Override
                        public void onSuccess(String workspaceName, int sourceCount, int eventCount) {
                            transientNotionMessage = null;
                            rebuildActiveTabBody();
                            Toast.makeText(WidgetConfigActivity.this,
                                    "✅ 已新增自訂 Notion 日曆檢視", Toast.LENGTH_SHORT).show();
                        }

                        @Override
                        public void onError(String errorMessage) {
                            transientNotionMessage = "❌ " + errorMessage;
                            rebuildActiveTabBody();
                        }
                    });
        });
    }

    private void onCalendarColorChanged() {
        CalendarWidgetProvider.updateAll(this);
        rebuildActiveTabBody();
    }

    private void checkForGithubUpdate(boolean userInitiated) {
        checkingOrDownloadingUpdate = true;
        updateStatusMessage = "⏳ 正在連線 GitHub Releases 檢查最新版本…";
        if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();

        AppUpdater.checkLatestRelease(this, new AppUpdater.CheckCallback() {
            @Override
            public void onSuccess(AppUpdater.ReleaseInfo info) {
                checkingOrDownloadingUpdate = false;
                latestRelease = info;
                String sizeMb = String.format(Locale.US, "%.2f MB", info.sizeBytes / (1024.0 * 1024.0));
                if (info.hasNewerUpdate) {
                    String notes = TextUtils.isEmpty(info.changelog) ? "" : ("\n" + info.changelog);
                    updateStatusMessage = "🎉 發現新版本：" + info.title + " (" + sizeMb + ")" + notes;
                } else {
                    updateStatusMessage = "✅ 目前已是最新版本（GitHub 最新：" + info.cleanVersion + " · " + sizeMb + "）";
                }
                rebuildTabBar();
                if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
            }

            @Override
            public void onError(String message) {
                checkingOrDownloadingUpdate = false;
                updateStatusMessage = "⚠️ " + message;
                if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
                if (userInitiated) {
                    Toast.makeText(WidgetConfigActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void showInstallProblem() {
        String problem = AppUpdater.takeInstallProblem();
        if (problem == null) return;
        updateStatusMessage = problem;
        if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
    }

    private void startDownloadAndInstall() {
        if (latestRelease == null || TextUtils.isEmpty(latestRelease.apkDownloadUrl)) return;
        checkingOrDownloadingUpdate = true;
        downloadProgressPct = 0;
        updateStatusMessage = "⬇️ 正在下載更新檔… 0%";
        rebuildActiveTabBody();

        AppUpdater.downloadApk(this, latestRelease.apkDownloadUrl, new AppUpdater.DownloadCallback() {
            @Override
            public void onProgress(int percent) {
                downloadProgressPct = percent;
                updateStatusMessage = "⬇️ 正在下載更新檔… " + percent + "%";
                if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
            }

            @Override
            public void onReadyToInstall(File apkFile) {
                checkingOrDownloadingUpdate = false;
                downloadProgressPct = -1;
                boolean started = AppUpdater.promptInstallApk(WidgetConfigActivity.this, apkFile);
                if (started) {
                    updateStatusMessage = "✅ 下載完成。按「更新」後 App 會自己關閉，裝好會跳出通知。";
                } else {
                    pendingInstallApk = apkFile;
                    updateStatusMessage = "⚠️ 請允許「安裝未知應用程式」，返回後將自動啟動安裝！";
                }
                if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
            }

            @Override
            public void onError(String message) {
                checkingOrDownloadingUpdate = false;
                downloadProgressPct = -1;
                updateStatusMessage = "❌ " + message;
                if (activeTab == TAB_SYNC_UPDATE) rebuildActiveTabBody();
                Toast.makeText(WidgetConfigActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    private boolean hasCalPermission() {
        return checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean enableSync(long calendarId, String accountName, String accountType) {
        if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(CALENDAR_PERMISSIONS, REQUEST_CALENDAR);
            return false;
        }
        try {
            ContentValues cv = new ContentValues();
            cv.put(CalendarContract.Calendars.SYNC_EVENTS, 1);
            cv.put(CalendarContract.Calendars.VISIBLE, 1);
            int rows = getContentResolver().update(
                    ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, calendarId),
                    cv, null, null);
            if (rows == 0) return false;
            if (!TextUtils.isEmpty(accountName) && !TextUtils.isEmpty(accountType)) {
                Bundle extras = new Bundle();
                extras.putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true);
                extras.putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true);
                ContentResolver.requestSync(new Account(accountName, accountType),
                        CalendarContract.AUTHORITY, extras);
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
