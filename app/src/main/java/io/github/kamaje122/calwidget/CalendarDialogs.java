package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import java.util.Collections;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.window.OnBackInvokedDispatcher;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Rich dialogs & two-way editors for the KM Calendar main app:
 * 1) Day Events Overview Dialog (from Month grid tap)
 * 2) Unified Two-Way Event Editor (Create, Edit & 1-Tap Duplicate synced to Google Calendar or Notion API,
 *    with unsaved-change protection & direct external jump via Google/Notion source pill)
 * 3) Long-press Drag-to-Reschedule persistence across Google (incl. 3-scope recurring) & Notion
 * 4) Instant Live Search across Google + Notion events
 * 5) Quick Year/Month & Arbitrary Date Jump Picker ("12月 ▾")
 */
public final class CalendarDialogs {

    public interface Callbacks {
        void onJumpToDateAndView(LocalDate date, int optionalViewMode);
        void onEventsMutated();
        void onRequestWritePermission();
    }

    private static final String[] DOW_NAMES = {
            "週一", "週二", "週三", "週四", "週五", "週六", "週日"
    };

    /** Minutes before a new event in a Google calendar. */
    static final int DEFAULT_REMINDER = 10;

    /** Pre-filled draft used when duplicating ("⧉ 複製") an existing event into a new editor window. */
    private static final class EventDraft {
        String title = "";
        boolean allDay;
        LocalDate startDate;
        LocalDate endDate;
        LocalTime startTime;
        LocalTime endTime;
        String location = "";
        String description = "";
        String amount = "";
        boolean targetNotion;
        long preferredCalendarId = -1L;
        /** Filled in from text shared by another app, not from an existing event. */
        boolean fromShare;
        String preferredNotionSourceKey = "";
        String notionStatus = "";
        boolean customColorEnabled;
        String chosenColorKey = "";
        int chosenCustomColor;
        String chosenColorName = "";
        final List<Integer> reminders = new ArrayList<>();
        /** {@link #reminders} counts, also when it is empty. */
        boolean remindersGiven;
        Repeat repeat;
        boolean alarmOn;
        int alarmLead;
        boolean important;
        boolean endsOnly;
        TravelTime travel;
        List<NotionLinks.Field> links = new ArrayList<>();
        /** The event this is a copy of; null for a draft that comes from elsewhere. */
        EventCopy copyOf;
        /** What was already changed before 「複製」 was tapped; the rest is read from the original again. */
        boolean titleEdited;
        boolean descEdited;
        boolean locEdited;
        boolean amountEdited;
        boolean statusPicked;
    }

    static final class TargetDestination {
        final boolean isNotion;
        final CalendarDataRepository.SystemCalendarItem sysCal;
        final NotionManager.NotionSource notionSrc;
        final int color;
        final String collapsedLabel;
        final String dropdownTitle;
        final String dropdownSubtitle;
        final String orderKey;
        final String groupOrderKey;
        final boolean synced;

        TargetDestination(CalendarDataRepository.SystemCalendarItem sysCal) {
            this.isNotion = false;
            this.sysCal = sysCal;
            this.notionSrc = null;
            this.color = sysCal.color;
            boolean sameAsAccount = !TextUtils.isEmpty(sysCal.accountName)
                    && sysCal.accountName.equalsIgnoreCase(sysCal.displayName);
            boolean isGoogle = sysCal.accountType != null && sysCal.accountType.contains("google");
            this.dropdownTitle = "📅 " + sysCal.displayName;
            this.dropdownSubtitle = TextUtils.isEmpty(sysCal.accountName)
                    ? "本機日曆"
                    : ((isGoogle ? "Google 日曆 · " : "系統日曆 · ") + sysCal.accountName);
            this.collapsedLabel = "📅 " + sysCal.displayName
                    + (!TextUtils.isEmpty(sysCal.accountName) && !sameAsAccount
                    ? "（" + sysCal.accountName + "）" : "");
            this.orderKey = String.valueOf(sysCal.id);
            this.groupOrderKey = "";
            this.synced = sysCal.synced;
        }

        TargetDestination(Context ctx, NotionManager.NotionSource src, boolean multiDatePropsInDb) {
            this.isNotion = true;
            this.sysCal = null;
            this.notionSrc = src;
            this.color = NotionManager.getSourceColor(ctx, src);
            String cleanTitle = src.writableTargetTitle(multiDatePropsInDb);
            this.dropdownTitle = "📓 " + cleanTitle;
            this.dropdownSubtitle = "Notion 資料庫"
                    + (TextUtils.isEmpty(src.datePropName) ? "" : (" · 日期欄位：" + src.datePropName));
            this.collapsedLabel = "📓 " + cleanTitle;
            this.orderKey = src.sourceKey != null ? src.sourceKey : "";
            this.groupOrderKey = src.databaseGroupKey();
            this.synced = true;
        }
    }

    private CalendarDialogs() {
    }

    // =====================================================================================
    // 1) Floating single-day popup with zoomable 24h timeline + tap-to-edit + drag-to-move
    // =====================================================================================

    private static final ExecutorService DIALOG_IO = Executors.newSingleThreadExecutor();

    public static void showDayOverviewDialog(
            Activity activity,
            LocalDate date,
            List<CalendarEvent> dayEvents,
            AppTheme.Palette palette,
            Callbacks callbacks) {

        final LocalDate[] current = {date};
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedBg(palette.cardElevated, dp(activity, 24)));
        card.setClipToOutline(true);

        // ---- Header: ‹ date › · − + · ✕
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(activity, 6), dp(activity, 12), dp(activity, 8), dp(activity, 2));

        TextView prevBtn = makeIconButton(activity, "‹", palette.textPrimary, 28f);
        TextView nextBtn = makeIconButton(activity, "›", palette.textPrimary, 28f);
        prevBtn.setContentDescription("前一天");
        nextBtn.setContentDescription("後一天");

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(activity, 2), 0, dp(activity, 2), 0);
        TextView titleTv = new TextView(activity);
        titleTv.setTextSize(17.5f);
        titleTv.setTypeface(AppTheme.titleTypeface());
        titleTv.setTextColor(palette.textPrimary);
        titleTv.setSingleLine(true);
        TextView lunarTv = new TextView(activity);
        lunarTv.setTextSize(12.5f);
        lunarTv.setTextColor(palette.textSecondary);
        lunarTv.setSingleLine(true);
        lunarTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleTv);
        titleCol.addView(lunarTv);

        TextView zoomFit = makeChipButton(activity, "00–24", palette.textSecondary, palette.chipBg, 11.5f);
        zoomFit.setPadding(dp(activity, 8), 0, dp(activity, 8), 0);
        zoomFit.setContentDescription("顯示完整 00–24 點");
        TextView zoomOut = makeChipButton(activity, "−", palette.textPrimary, palette.chipBg, 19f);
        TextView zoomIn = makeChipButton(activity, "＋", palette.textPrimary, palette.chipBg, 16.5f);
        zoomOut.setContentDescription("縮小時間軸");
        zoomIn.setContentDescription("放大時間軸");
        TextView closeBtn = makeIconButton(activity, "✕", palette.textSecondary, 19f);

        header.addView(prevBtn);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(nextBtn);
        LinearLayout.LayoutParams zFitLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 32));
        zFitLp.setMarginStart(dp(activity, 2));
        header.addView(zoomFit, zFitLp);
        LinearLayout.LayoutParams zLp = new LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 32));
        zLp.setMarginStart(dp(activity, 4));
        header.addView(zoomOut, zLp);
        LinearLayout.LayoutParams zLp2 = new LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 32));
        zLp2.setMarginStart(dp(activity, 4));
        header.addView(zoomIn, zLp2);
        header.addView(closeBtn);
        card.addView(header);

        TextView hint = new TextView(activity);
        hint.setTextSize(11.5f);
        hint.setTextColor(palette.textSecondary);
        hint.setPadding(dp(activity, 18), 0, dp(activity, 18), dp(activity, 6));
        card.addView(hint);

        // ---- Body: 1-column zoomable timeline (no pencil icon clutter; tap event to edit, hold to drag)
        MultiDayTimelineView timeline = new MultiDayTimelineView(activity);
        timeline.setFloatingMode(true);
        timeline.setCompactDayHeader(true);
        card.addView(timeline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- Bottom bar
        LinearLayout bottom = new LinearLayout(activity);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        bottom.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 12));
        Button fullBtn = makeFlatButton(activity, "⤢ 全螢幕單日", palette.textPrimary, palette.chipBg);
        Button addBtn = makeFlatButton(activity, "＋ 新增行程", palette.todayText, palette.todayFill);
        bottom.addView(fullBtn);
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addLp.setMarginStart(dp(activity, 8));
        bottom.addView(addBtn, addLp);
        card.addView(bottom);

        final int[] gen = {0};
        final Runnable[] reload = new Runnable[1];
        final java.util.function.Consumer<List<CalendarEvent>> applyData = evs -> {
            LocalDate d = current[0];
            timeline.setData(d, 1, palette, evs);
            boolean empty = true;
            for (CalendarEvent e : evs) {
                if (e.occursOn(d.toEpochDay())) {
                    empty = false;
                    break;
                }
            }
            hint.setText(empty
                    ? "這一天沒有行程 · 點任一時段即可新增"
                    : "雙指縮放 · 左右滑切換 · 點行程編輯 · 長按拖曳改時間");
        };
        final Runnable applyHeader = () -> {
            LocalDate d = current[0];
            String t = String.format(Locale.TAIWAN, "%d月%d日 %s",
                    d.getMonthValue(), d.getDayOfMonth(), DOW_NAMES[d.getDayOfWeek().getValue() - 1]);
            if (d.getYear() != LocalDate.now().getYear()) t = d.getYear() + "年" + t;
            titleTv.setText(t);
            lunarTv.setText(LunarCalendarHelper.getFullDateLabel(d)
                    + (d.equals(LocalDate.now()) ? " · 今天" : ""));
        };

        final Context appCtx = activity.getApplicationContext();
        reload[0] = () -> {
            final LocalDate d = current[0];
            applyHeader.run();
            final int g = ++gen[0];
            final Set<String> hidden = (activity instanceof MainActivity)
                    ? ((MainActivity) activity).getActiveHiddenCalendars()
                    : AppPrefs.getAppHiddenCalendars(activity);
            DIALOG_IO.execute(() -> {
                List<CalendarEvent> evs = CalendarDataRepository.loadEventsInRange(
                        appCtx, d.minusDays(5), d.plusDays(5), hidden);
                NotionManager.refreshDaysAsync(appCtx, evs, d, 1);
                activity.runOnUiThread(() -> {
                    if (g != gen[0] || !dialog.isShowing() || Screens.isGone(activity)) return;
                    applyData.accept(evs);
                });
            });
        };

        final Callbacks inner = new Callbacks() {
            @Override
            public void onJumpToDateAndView(LocalDate d, int optionalViewMode) {
                dialog.dismiss();
                callbacks.onJumpToDateAndView(d, optionalViewMode);
            }

            @Override
            public void onEventsMutated() {
                callbacks.onEventsMutated();
                if (dialog.isShowing()) reload[0].run();
            }

            @Override
            public void onRequestWritePermission() {
                callbacks.onRequestWritePermission();
            }
        };

        timeline.setListener(new MultiDayTimelineView.Listener() {
            @Override
            public void onStatusClicked(CalendarEvent event) {
                showStatusMenu(activity, event, palette,
                        () -> onEventClicked(event), timeline::invalidate, inner, null);
            }

            @Override
            public void onEventClicked(CalendarEvent event) {
                showEventEditorDialog(activity, event, current[0], -1, palette, inner);
            }

            @Override
            public void onSettleClicked(CalendarEvent event) {
                TentativeActions.settleNow(activity, event, () -> onEventClicked(event), inner);
            }

            @Override
            public void onDayHeaderClicked(LocalDate d) {
            }

            @Override
            public void onEmptySlotClicked(LocalDate d, int minuteOfDay) {
                showEventEditorDialog(activity, null, d, minuteOfDay, palette, inner);
            }

            @Override
            public void onSwipePeriod(int deltaDays) {
                current[0] = current[0].plusDays(deltaDays > 0 ? 1 : -1);
                reload[0].run();
            }

            @Override
            public void onEventDragged(
                    CalendarEvent event,
                    boolean allDay,
                    LocalDate newStartDate,
                    LocalDate newEndDate,
                    long newBeginMillis,
                    long newEndMillis) {
                handleEventDragged(activity, event, allDay,
                        newStartDate, newEndDate, newBeginMillis, newEndMillis, palette, inner);
            }
        });

        prevBtn.setOnClickListener(v -> {
            current[0] = current[0].minusDays(1);
            reload[0].run();
        });
        nextBtn.setOnClickListener(v -> {
            current[0] = current[0].plusDays(1);
            reload[0].run();
        });
        titleCol.setOnClickListener(v -> new DatePickerDialog(activity, AppTheme.dialogTheme(activity), (dp, y, m, dd) -> {
            current[0] = LocalDate.of(y, m + 1, dd);
            reload[0].run();
        }, current[0].getYear(), current[0].getMonthValue() - 1, current[0].getDayOfMonth()).show());
        zoomFit.setOnClickListener(v -> timeline.resetToFullDay());
        zoomOut.setOnClickListener(v -> timeline.zoomBy(0.78f));
        zoomIn.setOnClickListener(v -> timeline.zoomBy(1.28f));
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        fullBtn.setOnClickListener(v -> {
            dialog.dismiss();
            callbacks.onJumpToDateAndView(current[0], AppPrefs.VIEW_DAY_1);
        });
        addBtn.setOnClickListener(v -> showEventEditorDialog(activity, null, current[0], -1, palette, inner));

        applyHeader.run();
        applyData.accept(dayEvents != null ? dayEvents : new ArrayList<>());
        reload[0].run();

        final Handler uiHandler = new Handler(Looper.getMainLooper());
        final Runnable delayedDayReload = () -> {
            if (dialog.isShowing() && !Screens.isGone(activity)) {
                reload[0].run();
            }
        };
        final ContentObserver dayObserver = new ContentObserver(uiHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                uiHandler.removeCallbacks(delayedDayReload);
                uiHandler.postDelayed(delayedDayReload, 120L);
            }
        };
        // Google Calendar changes reach the observer; a Notion sync only says so here.
        final CalendarSyncEngine.StatusListener dayListener = new CalendarSyncEngine.StatusListener() {
            @Override
            public void onSyncStateChanged(int state, String message, CalendarSyncEngine.DirtyReport report) {
            }

            @Override
            public void onSyncCompleted() {
                if (activity.isDestroyed()) CalendarSyncEngine.removeListener(this);
                uiHandler.removeCallbacks(delayedDayReload);
                uiHandler.postDelayed(delayedDayReload, 120L);
            }
        };
        CalendarSyncEngine.addListener(dayListener);
        final boolean[] obsRegistered = {false};
        if (CalendarDataRepository.hasReadPermission(activity)) {
            try {
                activity.getContentResolver().registerContentObserver(
                        CalendarContract.CONTENT_URI, true, dayObserver);
                obsRegistered[0] = true;
            } catch (RuntimeException ignored) {
            }
        }
        dialog.setOnDismissListener(d -> {
            CalendarSyncEngine.removeListener(dayListener);
            uiHandler.removeCallbacks(delayedDayReload);
            if (obsRegistered[0]) {
                try {
                    activity.getContentResolver().unregisterContentObserver(dayObserver);
                } catch (RuntimeException ignored) {
                }
            }
        });

        dialog.setContentView(card);
        dialog.show();
        // Back from Notion or from the editor.
        card.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (focused && dialog.isShowing()) reload[0].run();
        });
        Window w = dialog.getWindow();
        if (w != null) {
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Math.round(dm.widthPixels * 0.94f), Math.round(dm.heightPixels * 0.86f));
            w.setGravity(Gravity.CENTER);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.5f);
        }
    }

    // =====================================================================================
    // 2) Unified Google-Calendar-style floating event sheet (view + edit + create)
    // =====================================================================================

    public static void showEventDetailDialog(
            Activity activity,
            CalendarEvent ev,
            AppTheme.Palette palette,
            Callbacks callbacks) {
        showEventEditorDialog(activity, ev,
                ev != null ? LocalDate.ofEpochDay(ev.startEpochDay) : LocalDate.now(), -1, palette, callbacks);
    }

    /** @param initialMinuteOrNeg start time in minutes after midnight, or -1 for the usual one */
    public static void showCreateEventDialog(
            Activity activity,
            LocalDate initialDate,
            int initialMinuteOrNeg,
            AppTheme.Palette palette,
            Callbacks callbacks) {
        showEventEditorDialog(activity, null, initialDate, initialMinuteOrNeg, palette, callbacks);
    }

    /** Opens a new event filled in from text that another app shared. */
    static void showCreateFromSharedText(
            Activity activity, String subject, String text, AppTheme.Palette palette, Callbacks callbacks) {
        SharedEventText shared = SharedEventText.parse(subject, text, LocalDate.now());
        EventDraft draft = new EventDraft();
        draft.fromShare = true;
        draft.title = shared.title;
        draft.location = shared.location;
        draft.description = shared.description;
        draft.allDay = shared.allDay;
        java.time.LocalDateTime start = shared.start != null ? shared.start
                : java.time.LocalDateTime.now().withMinute(0).plusHours(1);
        java.time.LocalDateTime end = shared.start != null ? shared.end : start.plusHours(1);
        draft.startDate = start.toLocalDate();
        draft.endDate = end.toLocalDate();
        draft.startTime = shared.allDay ? LocalTime.of(9, 0) : start.toLocalTime().withSecond(0).withNano(0);
        draft.endTime = shared.allDay ? LocalTime.of(10, 0) : end.toLocalTime().withSecond(0).withNano(0);
        showEventEditorDialogInternal(activity, null, draft, draft.startDate, -1, palette, callbacks);
    }

    /**
     * Opens a new event filled in with what was said.
     *
     * @param item null when no day was understood: then only the title is filled in
     * @param destKey the calendar or database that was chosen, or ""
     */
    static void showCreateFromSpoken(Activity activity, SpokenEvents.Item item, String title, String destKey,
                                     LocalDate day, AppTheme.Palette palette, Callbacks callbacks) {
        EventDraft draft = new EventDraft();
        draft.fromShare = true;
        java.time.LocalDateTime start = item != null ? item.start
                : day.atTime(LocalTime.now().withMinute(0).withSecond(0).withNano(0)).plusHours(1);
        java.time.LocalDateTime end = item != null ? item.end : start.plusHours(1);
        draft.title = item != null ? item.title : title;
        if (item != null) {
            draft.location = item.location;
            draft.description = item.description;
            draft.allDay = item.allDay;
            draft.repeat = item.repeat;
            draft.remindersGiven = item.reminders != null;
            if (item.reminders != null) draft.reminders.addAll(item.reminders);
        }
        draft.startDate = start.toLocalDate();
        draft.endDate = end.toLocalDate();
        draft.startTime = draft.allDay ? LocalTime.of(9, 0) : start.toLocalTime();
        draft.endTime = draft.allDay ? LocalTime.of(10, 0) : end.toLocalTime();
        List<TargetDestination> destinations = loadCreateDestinations(activity);
        int at = indexOfDestination(destinations, destKey);
        if (at >= 0) {
            draft.targetNotion = destinations.get(at).isNotion;
            if (draft.targetNotion) draft.preferredNotionSourceKey = destKey;
            else draft.preferredCalendarId = Long.parseLong(destKey);
        }
        showEventEditorDialogInternal(activity, null, draft, draft.startDate, -1, palette, callbacks);
    }

    /** A new event at this time, such as in a gap the user picked. */
    static void showCreateAt(Activity activity, LocalDate day, LocalTime start, int minutes,
                             AppTheme.Palette palette, Callbacks callbacks) {
        EventDraft draft = new EventDraft();
        draft.fromShare = true;
        java.time.LocalDateTime end = day.atTime(start).plusMinutes(minutes);
        draft.startDate = day;
        draft.startTime = start;
        draft.endDate = end.toLocalDate();
        draft.endTime = end.toLocalTime();
        showEventEditorDialogInternal(activity, null, draft, day, -1, palette, callbacks);
    }

    /**
     * One floating sheet for viewing, editing, duplicating and creating events — for BOTH
     * Google/system calendars (incl. reminders + 3-scope recurring edits) and Notion databases.
     */
    public static void showEventEditorDialog(
            Activity activity,
            CalendarEvent existingEvent,
            LocalDate fallbackDate,
            int initialMinuteOrNeg,
            AppTheme.Palette palette,
            Callbacks callbacks) {
        showEventEditorDialogInternal(
                activity, existingEvent, null, fallbackDate, initialMinuteOrNeg, palette, callbacks);
    }

    private static void showEventEditorDialogInternal(
            Activity activity,
            CalendarEvent existingEvent,
            EventDraft draft,
            LocalDate fallbackDate,
            int initialMinuteOrNeg,
            AppTheme.Palette palette,
            Callbacks callbacks) {

        final boolean isEdit = existingEvent != null;
        final boolean isCopyDraft = !isEdit && draft != null;
        final boolean editingNotion = isEdit && existingEvent.isNotion();
        final boolean editingSystem = isEdit && !editingNotion && existingEvent.eventId >= 0L;
        final ZoneId zone = ZoneId.systemDefault();
        final EventCopy copyOf = isCopyDraft ? draft.copyOf : null;
        final NotionManager.NotionSource copiedSrc = copyOf == null || copyOf.pageId.isEmpty() ? null
                : NotionManager.exactSource(activity, draft.preferredNotionSourceKey);
        // Whether a copy goes into the database it comes from, so that it can have every column.
        final java.util.function.Predicate<TargetDestination> sameDatabase = td -> copiedSrc != null && td != null
                && td.isNotion && td.notionSrc.dataSourceId.equals(copiedSrc.dataSourceId);

        final CalendarDataRepository.SystemEventMeta sysMeta = editingSystem
                ? CalendarDataRepository.inspectSystemEvent(activity, existingEvent.eventId)
                : null;

        final boolean readOnly;
        final String readOnlyReason;
        if (editingNotion && TextUtils.isEmpty(existingEvent.notionPageId)) {
            readOnly = true;
            readOnlyReason = "🔒 此 Notion 項目缺少頁面 ID，僅供檢視（可點上方複製圖示另存新行程）";
        } else if (isEdit && !editingNotion && !editingSystem) {
            readOnly = true;
            readOnlyReason = "🔒 此行程來源不支援編輯，僅供檢視（可點上方複製圖示另存新行程）";
        } else if (editingSystem && (sysMeta == null || !sysMeta.writable)) {
            readOnly = true;
            readOnlyReason = "🔒「" + existingEvent.calendarName + "」為唯讀日曆，僅供檢視（可點上方複製圖示另存新行程）";
        } else {
            readOnly = false;
            readOnlyReason = "";
        }
        final boolean isRecurring = sysMeta != null && sysMeta.recurring;

        // ---- Destinations (writable Google calendars + writable Notion databases, ordered by user's 日曆排序)
        final List<TargetDestination> destinations = new ArrayList<>();
        if (!isEdit || (!readOnly && editingSystem && !isRecurring)) {
            destinations.addAll(loadCreateDestinations(activity));
        }
        if (copiedSrc != null) useOwnSource(activity, destinations, copiedSrc);
        // Editing keeps the event's own calendar; a duplicate keeps the original's calendar.
        final String keepDestKey = isEdit
                ? (sysMeta != null ? String.valueOf(sysMeta.calendarId) : "")
                : (!isCopyDraft ? "" : (draft.targetNotion
                ? draft.preferredNotionSourceKey : String.valueOf(draft.preferredCalendarId)));
        removeUnlistedDestinations(activity, destinations, keepDestKey);
        final boolean showDestSpinner = !destinations.isEmpty() && (!isEdit || destinations.size() > 1);

        int initialPreselectDest = 0;
        if (showDestSpinner) {
            if (!isEdit) {
                initialPreselectDest = Math.max(0, indexOfDestination(
                        destinations, AppPrefs.getDefaultCreateCalendar(activity)));
            }
            for (int i = 0; i < destinations.size(); i++) {
                TargetDestination td = destinations.get(i);
                if (isEdit && !td.isNotion && sysMeta != null && td.sysCal.id == sysMeta.calendarId) {
                    initialPreselectDest = i;
                    break;
                } else if (isCopyDraft) {
                    if (draft.targetNotion && td.isNotion && td.notionSrc != null
                            && td.notionSrc.sourceKey.equals(draft.preferredNotionSourceKey)) {
                        initialPreselectDest = i;
                        break;
                    } else if (!draft.targetNotion && !td.isNotion && td.sysCal != null
                            && td.sysCal.id == draft.preferredCalendarId) {
                        initialPreselectDest = i;
                        break;
                    }
                }
            }
        }
        final int preselectDestIdx = initialPreselectDest;

        // ---- Date / time state
        final LocalDate[] startDate = new LocalDate[1];
        final LocalDate[] endDate = new LocalDate[1];
        final LocalTime[] startTime = new LocalTime[1];
        final LocalTime[] endTime = new LocalTime[1];
        final boolean[] allDay = new boolean[1];

        if (isCopyDraft) {
            allDay[0] = draft.allDay;
            startDate[0] = draft.startDate != null ? draft.startDate : fallbackDate;
            endDate[0] = draft.endDate != null ? draft.endDate : startDate[0];
            startTime[0] = draft.startTime != null ? draft.startTime : LocalTime.of(9, 0);
            endTime[0] = draft.endTime != null ? draft.endTime : LocalTime.of(10, 0);
        } else if (isEdit) {
            allDay[0] = existingEvent.allDay;
            startDate[0] = LocalDate.ofEpochDay(existingEvent.startEpochDay);
            endDate[0] = LocalDate.ofEpochDay(Math.max(existingEvent.startEpochDay, existingEvent.endEpochDay));
            if (existingEvent.allDay || existingEvent.beginMillis <= 0L) {
                startTime[0] = LocalTime.of(9, 0);
                endTime[0] = LocalTime.of(10, 0);
            } else {
                ZonedDateTime bZdt = Instant.ofEpochMilli(existingEvent.beginMillis).atZone(zone);
                long rawEnd = (existingEvent.hasExplicitEnd && existingEvent.endMillis > existingEvent.beginMillis)
                        ? existingEvent.endMillis : (existingEvent.beginMillis + 3_600_000L);
                ZonedDateTime eZdt = Instant.ofEpochMilli(rawEnd).atZone(zone);
                startDate[0] = bZdt.toLocalDate();
                endDate[0] = eZdt.toLocalDate();
                startTime[0] = bZdt.toLocalTime().withSecond(0).withNano(0);
                endTime[0] = eZdt.toLocalTime().withSecond(0).withNano(0);
            }
        } else {
            allDay[0] = false;
            int startMin = initialMinuteOrNeg >= 0
                    ? initialMinuteOrNeg
                    : 60 * (fallbackDate.equals(LocalDate.now())
                    ? Math.min(22, LocalTime.now().getHour() + 1) : 9);
            startDate[0] = fallbackDate;
            endDate[0] = fallbackDate;
            startTime[0] = LocalTime.of(startMin / 60, startMin % 60);
            endTime[0] = startMin >= 1380 ? LocalTime.of(23, 59) : startTime[0].plusHours(1);
        }

        final boolean[] targetNotion = {editingNotion
                || (!isEdit && !destinations.isEmpty() && destinations.get(preselectDestIdx).isNotion)};

        // ---- Per-event custom color state (Google Colors table + Notion custom override)
        final int initialBaseCalColor;
        if (editingNotion) {
            initialBaseCalColor = NotionManager.getSourceColorByKey(
                    activity, existingEvent.sourceKey, existingEvent.ownColor());
        } else if (editingSystem && sysMeta != null) {
            initialBaseCalColor = sysMeta.calendarColor;
        } else if (!destinations.isEmpty()) {
            initialBaseCalColor = destinations.get(preselectDestIdx).color;
        } else {
            initialBaseCalColor = isEdit ? existingEvent.ownColor() : palette.todayFill;
        }
        final int[] baseCalColor = {initialBaseCalColor};
        final boolean[] customColorEnabled = {false};
        final String[] chosenColorKey = {""};
        final int[] chosenCustomColor = {initialBaseCalColor};
        final String[] chosenColorName = {""};
        final List<CalendarDataRepository.EventColorOption> colorPalette = new ArrayList<>();

        if (isCopyDraft && draft.customColorEnabled) {
            customColorEnabled[0] = true;
            chosenColorKey[0] = draft.chosenColorKey != null ? draft.chosenColorKey : "";
            chosenCustomColor[0] = draft.chosenCustomColor;
            chosenColorName[0] = draft.chosenColorName != null ? draft.chosenColorName : "";
        } else if (editingSystem && sysMeta != null && sysMeta.hasCustomColor) {
            customColorEnabled[0] = true;
            chosenColorKey[0] = sysMeta.eventColorKey;
            chosenCustomColor[0] = sysMeta.eventColor != 0 ? sysMeta.eventColor : existingEvent.ownColor();
        } else if (editingNotion && AppPrefs.hasCustomNotionEventColor(activity, existingEvent.notionPageId)) {
            customColorEnabled[0] = true;
            chosenColorKey[0] = "";
            chosenCustomColor[0] = AppPrefs.getCustomNotionEventColor(
                    activity, existingEvent.notionPageId, existingEvent.ownColor());
        }

        /** 「就選這個時間」 was tapped; the next save takes the mark out and the other candidates away. */
        final boolean[] settling = {false};
        final Runnable[] performSaveRef = new Runnable[1];
        final boolean copiesEvent = isCopyDraft && !draft.fromShare;
        final boolean remindersGiven = copiesEvent || isCopyDraft && draft.remindersGiven;
        final boolean[] userTouchedReminders = {remindersGiven};
        final List<Integer> reminders = new ArrayList<>();
        final List<Integer> originalReminders = new ArrayList<>();
        /** Those that Google does not have while the time is not settled; null when it has them all. */
        final List<Integer> heldReminders = !editingSystem ? null
                : Tentative.held(activity, RecentEdits.keyOf(existingEvent));
        if (remindersGiven) {
            reminders.addAll(draft.reminders);
            originalReminders.addAll(reminders);
        } else if (editingSystem) {
            reminders.addAll(heldReminders != null ? heldReminders
                    : CalendarDataRepository.loadEventReminders(activity, existingEvent.eventId));
            originalReminders.addAll(reminders);
        } else if (editingNotion) {
            reminders.addAll(AppPrefs.getEffectiveNotionReminders(activity, existingEvent));
            originalReminders.addAll(reminders);
        } else {
            int defMin = targetNotion[0] ? AppPrefs.getNotionDefaultReminderMinutes(activity) : DEFAULT_REMINDER;
            if (defMin >= 0) reminders.add(defMin);
            originalReminders.addAll(reminders);
        }

        final boolean[] alarmOn = {isCopyDraft ? draft.alarmOn
                : isEdit && EventAlarmManager.isOn(activity, existingEvent, sysMeta)};
        final boolean[] baseAlarmOn = {alarmOn[0]};
        final int[] alarmLead = {isCopyDraft ? draft.alarmLead
                : isEdit ? EventAlarmManager.lead(activity, existingEvent, sysMeta) : 0};
        final int baseAlarmLead = alarmLead[0];
        final boolean[] important = {isCopyDraft ? draft.important
                : isEdit && ImportantEvents.isOn(activity, existingEvent, sysMeta)};
        final boolean baseImportant = important[0];
        final boolean[] endsOnly = {isCopyDraft ? draft.endsOnly
                : isEdit && EndsOnly.isOn(activity, existingEvent, sysMeta)};
        final boolean baseEndsOnly = endsOnly[0];
        final TravelTime[] travel = {isCopyDraft ? draft.travel
                : isEdit ? TravelTime.of(activity, existingEvent, sysMeta) : null};
        final TravelTime baseTravel = travel[0];
        final boolean repeatGiven = isCopyDraft && draft.repeat != null;
        final Repeat[] repeat = {repeatGiven ? draft.repeat : new Repeat()};
        final LocalDate[] repeatStart = {null};
        /** More than 0: the time is cut into one event for every this many minutes. */
        final int[] split = {0};

        // ---- 「暫定」: the title field shows the title without its mark, and the box has the switch for it
        final String[] wholeTitle = {isCopyDraft ? draft.title : isEdit ? existingEvent.title : ""};
        final Runnable[] tentativeChanged = new Runnable[1];
        final TextView[] pickers = new TextView[4];
        final Button[] saveButton = new Button[1];
        final java.util.function.BooleanSupplier saving = () -> !saveButton[0].isEnabled();
        final Runnable[] deleteRef = new Runnable[1];
        final Runnable[] shareRef = new Runnable[1];
        /** Saved, but its other times are still on their way; the form may be closed without a question. */
        final boolean[] finishing = {false};
        final TentativeBox box = readOnly || !Features.on(activity, Features.TENTATIVE) ? null : new TentativeBox(
                activity, palette, isEdit, Tentative.has(wholeTitle[0]),
                isEdit ? Tentative.siblings(activity, RecentEdits.keyOf(existingEvent)) : Collections.emptyList(),
                new TentativeBox.Form() {
                    @Override
                    public TentativeBox.Slot time() {
                        return new TentativeBox.Slot(startDate[0].atTime(startTime[0]), endDate[0].atTime(endTime[0]));
                    }

                    @Override
                    public void pick(int what) {
                        if (pickers[what].isEnabled()) pickers[what].performClick();
                    }

                    @Override
                    public boolean allDay() {
                        return allDay[0];
                    }

                    @Override
                    public boolean takesMoreTimes() {
                        return !isRecurring && repeat[0].freq == Repeat.NONE && !(editingSystem && targetNotion[0])
                                && (isEdit || !destinations.isEmpty())
                                && pickers[TentativeBox.START_DATE].isEnabled();
                    }

                    @Override
                    public int color() {
                        return AppTheme.displayEventColor(
                                customColorEnabled[0] ? chosenCustomColor[0] : baseCalColor[0], palette);
                    }

                    @Override
                    public void changed() {
                        tentativeChanged[0].run();
                    }

                    @Override
                    public void settle() {
                        if (saving.getAsBoolean()) return; // already on its way
                        settling[0] = true;
                        performSaveRef[0].run();
                    }

                    @Override
                    public void deleteOpen() {
                        deleteRef[0].run();
                    }

                    @Override
                    public void delete(CalendarEvent other, Runnable gone, Runnable back) {
                        TentativeActions.delete(activity, other, gone, back, callbacks);
                    }

                    @Override
                    public void share() {
                        if (shareRef[0] != null) shareRef[0].run();
                    }
                });

        // ================= Floating card skeleton (guarded against accidental Back / tap-out) =================
        final GuardedSheetDialog dialog = new GuardedSheetDialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final Runnable[] attemptCloseRef = {dialog::dismiss};
        dialog.onCloseAttempt = () -> attemptCloseRef[0].run();

        final MaxHeightLinearLayout card = new MaxHeightLinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedBg(palette.cardElevated, dp(activity, 26)));
        card.setClipToOutline(true);
        card.maxHeightPx = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.9f);

        // Drag handle (swipe down to dismiss — guarded by unsaved-change detector)
        FrameLayout handleArea = new FrameLayout(activity);
        View handle = new View(activity);
        handle.setBackground(roundedBg(palette.textDim, dp(activity, 3)));
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(dp(activity, 36), dp(activity, 4), Gravity.CENTER);
        handleArea.addView(handle, hLp);
        card.addView(handleArea, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 20)));

        // Top bar: ✕ · [Google ↗ / Notion ↗] (left)  ···  複製 · 分享 · 刪除 · [儲存] (right)
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(activity, 8), 0, dp(activity, 14), dp(activity, 4));

        TextView closeBtn = makeIconButton(activity, "✕", palette.textPrimary, 20f);
        closeBtn.setContentDescription("關閉");
        topBar.addView(closeBtn);

        final boolean canOpenExternal = isEdit && (editingNotion
                ? (!TextUtils.isEmpty(existingEvent.notionUrl) || !TextUtils.isEmpty(existingEvent.notionPageId))
                : editingSystem);
        TextView sourceChip = makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 13f);
        sourceChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        if (canOpenExternal) {
            GradientDrawable extChipBg = new GradientDrawable();
            extChipBg.setColor(palette.chipBg);
            extChipBg.setCornerRadius(dp(activity, 16));
            extChipBg.setStroke(dp(activity, 1), palette.divider);
            sourceChip.setBackground(extChipBg);
            sourceChip.setClickable(true);
            sourceChip.setFocusable(true);
            sourceChip.setContentDescription(editingNotion ? "點此在 Notion 開啟原事件" : "點此在 Google 日曆開啟原事件");
        }
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 32));
        scLp.setMarginStart(dp(activity, 4));
        topBar.addView(sourceChip, scLp);

        View spacer = new View(activity);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        View copyBtn = new LineIconView(activity, LineIconView.COPY, palette.textPrimary);
        copyBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 42)));
        applyRipple(copyBtn, true);
        copyBtn.setContentDescription("複製整個行程");
        copyBtn.setTooltipText("複製整個行程");
        if (isEdit) topBar.addView(copyBtn);

        View shareBtn = new LineIconView(activity, LineIconView.SHARE, palette.textPrimary);
        shareBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 42)));
        applyRipple(shareBtn, true);
        shareBtn.setContentDescription("分享");
        shareBtn.setTooltipText("分享");
        shareBtn.setVisibility(isEdit || (box != null && box.isOn()) ? View.VISIBLE : View.GONE);
        topBar.addView(shareBtn);

        View deleteBtn = new LineIconView(activity, LineIconView.TRASH, palette.textPrimary);
        deleteBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(activity, 42), dp(activity, 42)));
        applyRipple(deleteBtn, true);
        deleteBtn.setContentDescription("刪除");
        if (isEdit && !readOnly) {
            topBar.addView(deleteBtn);
        }

        Button saveBtn = makeFlatButton(activity, "儲存", palette.todayText, palette.todayFill);
        saveButton[0] = saveBtn;
        saveBtn.setPadding(dp(activity, 16), dp(activity, 6), dp(activity, 16), dp(activity, 6));
        saveBtn.setMinWidth(dp(activity, 66));
        saveBtn.setMinimumWidth(dp(activity, 66));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.setMarginStart(dp(activity, 4));
        if (!readOnly) topBar.addView(saveBtn, svLp);
        card.addView(topBar);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(activity, 6), 0, dp(activity, 18), dp(activity, 18));
        scroll.addView(body);
        card.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (readOnly) {
            TextView ro = new TextView(activity);
            ro.setText(AppTheme.plainLabel(readOnlyReason));
            ro.setTextSize(12.5f);
            ro.setTextColor(palette.textSecondary);
            ro.setBackground(roundedBg(palette.chipBg, dp(activity, 10)));
            ro.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
            LinearLayout.LayoutParams roLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            roLp.setMargins(dp(activity, 12), dp(activity, 2), 0, dp(activity, 6));
            body.addView(ro, roLp);
        }

        if (box != null) {
            LinearLayout.LayoutParams settleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            settleLp.setMargins(dp(activity, 12), dp(activity, 2), 0, dp(activity, 6));
            body.addView(box.settleBox, settleLp);
        }

        // ---- Title (large, borderless) with tappable colour square like Google Calendar
        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View colorSquare = new View(activity);
        int initialColor = customColorEnabled[0] ? chosenCustomColor[0] : initialBaseCalColor;
        colorSquare.setBackground(roundedBg(initialColor, dp(activity, 6)));
        colorSquare.setContentDescription("點選設定活動顏色");
        LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(dp(activity, 20), dp(activity, 20));
        csLp.setMarginStart(dp(activity, 12));
        csLp.setMarginEnd(dp(activity, 12));
        titleRow.addView(colorSquare, csLp);

        final boolean[] userEditedTitle = {false};
        EditText titleInput = new EditText(activity);
        titleInput.setHint("新增標題");
        titleInput.setTextSize(24f);
        titleInput.setTypeface(AppTheme.titleTypeface());
        titleInput.setTextColor(palette.textPrimary);
        titleInput.setHintTextColor(palette.textDim);
        titleInput.setBackground(null);
        titleInput.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        titleInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        titleInput.setMaxLines(3);
        titleInput.setText(box == null ? wholeTitle[0] : Tentative.strip(wholeTitle[0]));
        titleInput.addTextChangedListener(new SimpleWatcher(() -> {
            userEditedTitle[0] = true;
            if (box == null) return;
            // Typed by hand it counts as well. It stays where it is, as the keyboard may still be busy with it.
            boolean typed = Tentative.has(titleInput.getText().toString());
            if (typed && !box.isOn()) {
                box.setOn(true);
                tentativeChanged[0].run();
            }
            box.tag.setVisibility(box.isOn() && !typed ? View.VISIBLE : View.GONE);
        }));
        titleRow.addView(box == null ? titleInput : new TentativeBox.TitleLine(activity, titleInput, box.tag),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(titleRow);
        /** The title as it is saved, with its mark. */
        final java.util.function.Supplier<String> fullTitle = () -> {
            String typed = titleInput.getText().toString().trim();
            if (box == null) return typed;
            boolean had = Tentative.has(wholeTitle[0]);
            if (had == box.isOn() && typed.equals(Tentative.strip(wholeTitle[0]))) return wholeTitle[0].trim();
            return box.isOn() ? Tentative.add(typed) : Tentative.strip(typed);
        };
        /** For a title that was read just now. */
        final java.util.function.Consumer<String> showTitle = title -> {
            wholeTitle[0] = title;
            if (box != null) box.setOn(Tentative.has(title));
            titleInput.setText(box == null ? title : Tentative.strip(title));
            if (box != null) tentativeChanged[0].run();
        };

        // ---- Templates: one tap fills in a shift or another event that comes back again and again
        final java.util.function.Consumer<EventTemplates.Template>[] useTemplate = newConsumerRef();
        if (!isEdit && !isCopyDraft && Features.on(activity, Features.TEMPLATE_CHIPS)) {
            LinearLayout templates = new LinearLayout(activity);
            templates.setPadding(dp(activity, 44), dp(activity, 2), 0, dp(activity, 4));
            for (EventTemplates.Template t : EventTemplates.load(activity)) {
                TextView chip = makeChipButton(activity, t.name, palette.textPrimary, palette.chipBg, 13f);
                chip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
                chip.setContentDescription("套用範本「" + t.name + "」" + t.times());
                chip.setOnClickListener(v -> useTemplate[0].accept(t));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 34));
                lp.setMarginEnd(dp(activity, 8));
                templates.addView(chip, lp);
            }
            HorizontalScrollView templateScroll = new HorizontalScrollView(activity);
            templateScroll.setHorizontalScrollBarEnabled(false);
            templateScroll.addView(templates);
            if (templates.getChildCount() > 0) body.addView(templateScroll);
        }

        // ---- 加入會議 (only when the event has a video-call link)
        final String[] meeting = {""};
        TextView joinBtn = makeChipButton(activity, "", palette.todayText, palette.todayFill, 15f);
        LinearLayout joinRow = new LinearLayout(activity);
        joinRow.setPadding(dp(activity, 44), dp(activity, 2), 0, dp(activity, 4));
        joinRow.addView(joinBtn, new LinearLayout.LayoutParams(0, dp(activity, 44), 1f));
        joinBtn.setOnClickListener(v -> EventLinks.open(activity, meeting[0]));
        body.addView(joinRow);

        // ---- What to do about the event: call, write, look back
        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setPadding(dp(activity, 44), dp(activity, 2), 0, dp(activity, 4));
        HorizontalScrollView actionScroll = new HorizontalScrollView(activity);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.addView(actionRow);
        body.addView(actionScroll);

        // ---- Time row: 🕒 09:00 → 18:00      9 小時
        LinearLayout timeContent = new LinearLayout(activity);
        timeContent.setOrientation(LinearLayout.HORIZONTAL);
        timeContent.setGravity(Gravity.CENTER_VERTICAL);
        TextView startTimeTv = makeValueText(activity, palette, 21f);
        TextView arrowTv = new TextView(activity);
        arrowTv.setText("  →  ");
        arrowTv.setTextSize(17f);
        arrowTv.setTextColor(palette.textSecondary);
        TextView endTimeTv = makeValueText(activity, palette, 21f);
        TextView durationTv = new TextView(activity);
        durationTv.setTextSize(13.5f);
        durationTv.setTextColor(palette.textSecondary);
        durationTv.setGravity(Gravity.END);
        timeContent.addView(startTimeTv);
        timeContent.addView(arrowTv);
        timeContent.addView(endTimeTv);
        timeContent.addView(durationTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout timeRow = makeSheetRow(activity, palette, LineIconView.CLOCK, timeContent);
        body.addView(timeRow);

        // ---- Date row: 📅 11月28日 週六 → 11月28日 週六 (+ lunar)
        LinearLayout dateCol = new LinearLayout(activity);
        dateCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout dateLine = new LinearLayout(activity);
        dateLine.setOrientation(LinearLayout.HORIZONTAL);
        dateLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView startDateTv = makeValueText(activity, palette, 16f);
        TextView dateArrow = new TextView(activity);
        dateArrow.setText("  →  ");
        dateArrow.setTextSize(14f);
        dateArrow.setTextColor(palette.textSecondary);
        TextView endDateTv = makeValueText(activity, palette, 16f);
        dateLine.addView(startDateTv);
        dateLine.addView(dateArrow);
        dateLine.addView(endDateTv);
        TextView lunarDateTv = new TextView(activity);
        lunarDateTv.setTextSize(12.5f);
        lunarDateTv.setTextColor(palette.textSecondary);
        dateCol.addView(dateLine);
        dateCol.addView(lunarDateTv);
        LinearLayout dateRow = makeSheetRow(activity, palette, LineIconView.CALENDAR, dateCol);
        body.addView(dateRow);
        pickers[TentativeBox.START_DATE] = startDateTv;
        pickers[TentativeBox.END_DATE] = endDateTv;
        pickers[TentativeBox.START_TIME] = startTimeTv;
        pickers[TentativeBox.END_TIME] = endTimeTv;
        if (box != null) {
            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            boxLp.setMargins(0, dp(activity, 4), 0, dp(activity, 6));
            body.addView(box.view, boxLp);
        }

        // ---- Chips: 全天 · 時區 · 重複
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView allDayChip = makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 13f);
        allDayChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        chipRow.addView(allDayChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 32)));
        TextView delayChip = makeChipButton(activity, "後面全部延後", palette.textPrimary, palette.chipBg, 13f);
        delayChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        LinearLayout.LayoutParams delayLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 32));
        delayLp.setMarginStart(dp(activity, 8));
        if (isEdit && !readOnly && !existingEvent.allDay && Features.on(activity, Features.DELAY_REST)) {
            chipRow.addView(delayChip, delayLp);
        }
        TextView tzChip = makeChipButton(activity,
                shortTzName(),
                palette.textSecondary, palette.chipBg, 12.5f);
        tzChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        LinearLayout.LayoutParams tzLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 32));
        tzLp.setMarginStart(dp(activity, 8));
        chipRow.addView(tzChip, tzLp);
        TextView splitChip = makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 13f);
        splitChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        TextView repeatChip = makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 13f);
        repeatChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        final boolean canRepeat = !readOnly && !isRecurring && !editingNotion
                && (repeatGiven || Features.on(activity, Features.REPEAT));
        for (TextView c : new TextView[]{splitChip, repeatChip}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 32));
            lp.setMarginStart(dp(activity, 8));
            chipRow.addView(c, 1, lp);
        }
        if (isRecurring) {
            // On its own line, so that a long rule is readable as a whole.
            TextView rule = new TextView(activity);
            rule.setText("重複：" + sysMeta.recurrenceLabel());
            rule.setTextSize(14f);
            rule.setTextColor(palette.textPrimary);
            rule.setPadding(0, dp(activity, 4), 0, 0);
            dateCol.addView(rule);
        }
        HorizontalScrollView chipScroll = new HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.addView(chipRow);
        body.addView(makeSheetRow(activity, palette, LineIconView.NONE, chipScroll));

        TextView computedDateHint = new TextView(activity);
        computedDateHint.setText("⚠️ 此 Notion 檢視的日期來自公式／關聯欄位（僅可修改標題、狀態與備註）");
        computedDateHint.setTextSize(12f);
        computedDateHint.setTextColor(AppTheme.warningText(palette));
        computedDateHint.setPadding(dp(activity, 56), dp(activity, 2), 0, dp(activity, 4));
        computedDateHint.setVisibility(View.GONE);
        body.addView(computedDateHint);

        body.addView(makeDivider(activity, palette));

        // ---- 📍 Location
        LinearLayout locContent = new LinearLayout(activity);
        locContent.setOrientation(LinearLayout.HORIZONTAL);
        locContent.setGravity(Gravity.CENTER_VERTICAL);
        EditText locInput = makeBorderlessInput(activity, palette, "新增位置");
        if (isCopyDraft) {
            locInput.setText(draft.location);
        } else if (isEdit && !editingNotion) {
            locInput.setText(existingEvent.location);
        }
        TextView mapBtn = makeChipButton(activity, "地圖", palette.selectedStroke, palette.chipBg, 12.5f);
        mapBtn.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        TextView optionBtn = makeChipButton(activity, "選項", palette.selectedStroke, palette.chipBg, 12.5f);
        optionBtn.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        optionBtn.setVisibility(View.GONE);
        locContent.addView(locInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams optionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 30));
        optionLp.setMarginEnd(dp(activity, 6));
        locContent.addView(optionBtn, optionLp);
        locContent.addView(mapBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 30)));
        LinearLayout locCol = new LinearLayout(activity);
        locCol.setOrientation(LinearLayout.VERTICAL);
        TextView locLabel = new TextView(activity);
        locLabel.setTextSize(12.5f);
        locLabel.setTextColor(palette.textSecondary);
        locCol.addView(locLabel);
        locCol.addView(locContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout locRow = makeSheetRow(activity, palette, LineIconView.PIN, locCol);
        body.addView(locRow);

        // ---- 🚗 The way there; what it shows and does follows further down
        LineIconView travelIcon = new LineIconView(activity, LineIconView.CAR, palette.textSecondary);
        LinearLayout travelContent = new LinearLayout(activity);
        travelContent.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout travelRow = makeSheetRowWithIconView(activity, travelIcon, travelContent);
        body.addView(travelRow);

        final NotionManager.NotionEditableSchema[] activeNotionSchema = {null};
        // The address of a Notion event is a link to Google Maps until 編輯 is tapped.
        final NotionManager.NotionAddress[] address = {editingNotion
                ? NotionManager.cachedAddress(activity, existingEvent.notionPageId) : null};
        final boolean[] addressKnown = {!editingNotion || address[0] != null};
        final boolean[] userEditedLoc = {false};
        final boolean[] locEditing = {false};
        final boolean[] schemaAnswered = {false};
        final String[] baseLoc = {""};
        if (address[0] != null) locInput.setText(address[0].text);
        final Runnable showAddress = () -> {
            boolean notion = targetNotion[0];
            NotionManager.NotionAddress a = address[0];
            boolean empty = locInput.getText().toString().trim().isEmpty();
            boolean canEdit = a != null && a.isWritable() && !readOnly;
            locRow.setVisibility(!notion || canEdit || a != null && editingNotion && !(readOnly && empty)
                    ? View.VISIBLE : View.GONE);
            locLabel.setVisibility(notion ? View.VISIBLE : View.GONE);
            boolean choice = a != null && a.isChoice();
            optionBtn.setVisibility(notion && !editingNotion && choice && canEdit ? View.VISIBLE : View.GONE);
            if (editingNotion) {
                boolean link = !empty && !locEditing[0];
                boolean changed = choice && canEdit && addressKnown[0]
                        && !locInput.getText().toString().trim().equals(baseLoc[0]);
                locLabel.setText(a == null ? "" : "Notion 欄位：" + a.prop + (changed ? " · 按「儲存」寫回 Notion"
                        : link ? " · 點地址開啟 Google 地圖" : ""));
                locInput.setHint(canEdit ? choice ? "選擇" + a.prop : "新增地址"
                        : !choice || readOnly ? "空的，請到 Notion 填寫"
                        : schemaAnswered[0] ? "讀不到 Notion 的選項，請確認網路後再開一次" : "正在讀取 Notion 的選項…");
                locInput.setTextColor(link ? palette.selectedStroke : palette.textPrimary);
                mapBtn.setText(locEditing[0] ? "完成" : !canEdit ? "地圖" : choice ? "選項" : "編輯");
                mapBtn.setVisibility(empty && !locEditing[0] && !(choice && canEdit) ? View.GONE : View.VISIBLE);
            } else {
                locLabel.setText(a == null ? "" : "Notion 欄位：" + a.prop
                        + (canEdit && !a.takes(locInput.getText().toString()) ? " · 不是現有選項，會寫進備註" : ""));
                mapBtn.setText(EventLinks.firstUrl(locInput.getText()).isEmpty() ? "地圖" : "開啟連結");
                mapBtn.setVisibility(empty ? View.GONE : View.VISIBLE);
            }
        };
        locInput.addTextChangedListener(new SimpleWatcher(() -> {
            userEditedLoc[0] = true;
            showAddress.run();
        }));
        final Runnable openMap = () -> {
            String text = locInput.getText().toString().trim();
            boolean exact = address[0] != null && !address[0].map.isEmpty() && text.equals(address[0].text);
            MapLinks.open(activity, exact ? address[0].map : text);
        };
        final Runnable pickOption = () -> OptionPicker.show(activity, palette, address[0],
                locInput.getText().toString().trim(), chosen -> {
                    address[0] = chosen;
                    if (activeNotionSchema[0] != null) activeNotionSchema[0].address = chosen;
                    locInput.setText(chosen.text);
                });
        optionBtn.setOnClickListener(v -> pickOption.run());
        if (editingNotion) {
            final java.util.function.Consumer<Boolean> editAddress = on -> {
                if (on && address[0].isChoice()) {
                    pickOption.run();
                    return;
                }
                locEditing[0] = on;
                locInput.setSingleLine(on);
                if (!on) locInput.setMaxLines(4);
                locInput.setFocusable(on);
                locInput.setFocusableInTouchMode(on);
                locInput.setCursorVisible(on);
                showAddress.run();
                InputMethodManager imm = activity.getSystemService(InputMethodManager.class);
                if (on) {
                    locInput.requestFocus();
                    locInput.setSelection(locInput.length());
                    imm.showSoftInput(locInput, 0);
                } else {
                    imm.hideSoftInputFromWindow(locInput.getWindowToken(), 0);
                }
            };
            editAddress.accept(false);
            final java.util.function.BooleanSupplier canEdit = () ->
                    address[0] != null && address[0].isWritable() && !readOnly;
            locInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
            locInput.setOnEditorActionListener((v, action, e) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                editAddress.accept(false);
                return true;
            });
            locInput.setOnFocusChangeListener((v, focused) -> {
                if (!focused && locEditing[0]) editAddress.accept(false);
            });
            locInput.setOnClickListener(v -> {
                if (locEditing[0]) return;
                if (!locInput.getText().toString().trim().isEmpty()) {
                    openMap.run();
                } else if (canEdit.getAsBoolean()) {
                    editAddress.accept(true);
                }
            });
            mapBtn.setOnClickListener(v -> {
                if (locEditing[0]) {
                    editAddress.accept(false);
                } else if (canEdit.getAsBoolean()) {
                    editAddress.accept(true);
                } else {
                    openMap.run();
                }
            });
        } else {
            EventLinks.attach(activity, locInput, palette.selectedStroke);
            mapBtn.setOnClickListener(v -> openMap.run());
        }
        userEditedLoc[0] = false;
        showAddress.run();

        // ---- 💰 Amount: the money column of the Notion database
        LinearLayout amountContent = new LinearLayout(activity);
        amountContent.setOrientation(LinearLayout.HORIZONTAL);
        amountContent.setGravity(Gravity.CENTER_VERTICAL);
        EditText amountInput = makeBorderlessInput(activity, palette, "新增金額");
        amountInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amountInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        if (isCopyDraft) amountInput.setText(draft.amount);
        // Many number keyboards have no minus key.
        TextView signBtn = makeChipButton(activity, "＋／−", palette.selectedStroke, palette.chipBg, 12.5f);
        signBtn.setContentDescription("切換正負號");
        signBtn.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        amountContent.addView(amountInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        amountContent.addView(signBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 30)));
        LinearLayout amountCol = new LinearLayout(activity);
        amountCol.setOrientation(LinearLayout.VERTICAL);
        TextView amountLabel = new TextView(activity);
        amountLabel.setTextSize(12.5f);
        amountLabel.setTextColor(palette.textSecondary);
        amountCol.addView(amountLabel);
        amountCol.addView(amountContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout amountRow = makeSheetRow(activity, palette, LineIconView.MONEY, amountCol);
        body.addView(amountRow);
        final NotionAmount[] amount = {null};
        // An event that is already in Notion is only written to once its own amount is known.
        final boolean[] amountKnown = {!editingNotion};
        final boolean[] userEditedAmount = {false};
        final String[] baseAmount = {""};
        final java.util.function.BooleanSupplier canWriteAmount = () -> targetNotion[0] && amount[0] != null
                && amount[0].isWritable() && amountKnown[0] && !readOnly;
        final Runnable showAmount = () -> {
            boolean write = canWriteAmount.getAsBoolean();
            boolean empty = amountInput.getText().toString().trim().isEmpty();
            amountRow.setVisibility(targetNotion[0] && amount[0] != null && (write || editingNotion && !empty)
                    ? View.VISIBLE : View.GONE);
            amountLabel.setText(amount[0] == null ? "" : "Notion 欄位：" + amount[0].prop
                    + (amount[0].isWritable() ? "" : " · 由 Notion 計算，不能在這裡改"));
            amountInput.setEnabled(write);
            signBtn.setVisibility(write && !empty ? View.VISIBLE : View.GONE);
        };
        amountInput.addTextChangedListener(new SimpleWatcher(() -> {
            userEditedAmount[0] = true;
            showAmount.run();
        }));
        signBtn.setOnClickListener(v -> {
            String t = amountInput.getText().toString().trim();
            amountInput.setText(t.startsWith("-") ? t.substring(1) : "-" + t);
            amountInput.setSelection(amountInput.length());
        });
        showAmount.run();

        // ---- 📝 Description / Notion note
        final boolean[] userEditedDesc = {false};
        final String shownDesc = !isEdit || editingNotion ? ""
                : Features.on(activity, Features.PLAIN_NOTES)
                ? EventShareHelper.toPlainText(existingEvent.description) : existingEvent.description.trim();
        EditText descInput = makeBorderlessInput(activity, palette, "新增說明");
        descInput.setSingleLine(false);
        descInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        descInput.setMinLines(1);
        descInput.setMaxLines(8);
        if (isCopyDraft) {
            descInput.setText(draft.description);
        } else if (isEdit && !editingNotion) {
            descInput.setText(shownDesc);
        }
        // Show the note from the last sync at once; the live page replaces it when it arrives.
        final String cachedNote = editingNotion
                ? NotionManager.cachedNote(activity, existingEvent.notionPageId) : null;
        final boolean[] noteKnown = {!editingNotion || cachedNote != null};
        if (cachedNote != null) descInput.setText(cachedNote);
        EventLinks.attach(activity, descInput, palette.selectedStroke);
        descInput.addTextChangedListener(new SimpleWatcher(() -> userEditedDesc[0] = true));
        body.addView(makeSheetRow(activity, palette, LineIconView.NOTE, descInput));

        final boolean joinOn = isEdit && Features.on(activity, Features.JOIN_MEETING);
        final Runnable showMeeting = () -> {
            meeting[0] = !joinOn ? "" : MeetingLinks.find(locInput.getText().toString(),
                    existingEvent.mapTarget, descInput.getText().toString());
            if (joinOn && meeting[0].isEmpty() && editingSystem) {
                meeting[0] = MeetingLinks.remembered(activity, existingEvent.eventId);
            }
            joinRow.setVisibility(meeting[0].isEmpty() ? View.GONE : View.VISIBLE);
            joinBtn.setText("加入會議 · " + MeetingLinks.serviceOf(meeting[0]));
        };
        showMeeting.run();
        locInput.addTextChangedListener(new SimpleWatcher(showMeeting));
        descInput.addTextChangedListener(new SimpleWatcher(showMeeting));
        if (joinOn && editingSystem) {
            GoogleCloudCalendarManager.fetchMeetingLinkAsync(activity, sysMeta, url -> showMeeting.run());
        }

        // ---- Photos and files
        if (isEdit && !readOnly && Features.on(activity, Features.FILES)) {
            body.addView(makeSheetRow(activity, palette, LineIconView.CLIP, new AttachmentsRow(activity, palette,
                    Attachments.keyOf(existingEvent, sysMeta),
                    editingNotion ? existingEvent.notionPageId : "").view));
        }

        // ---- Notion relation columns: customers, students, projects
        final java.util.function.Supplier<MessageDialog.Details> messageDetails = () -> {
            MessageDialog.Details d = new MessageDialog.Details();
            d.title = titleInput.getText().toString().trim();
            d.place = locInput.getText().toString().trim();
            d.date = startDate[0];
            d.time = allDay[0] ? "" : String.format(java.util.Locale.US, "%02d:%02d",
                    startTime[0].getHour(), startTime[0].getMinute());
            return d;
        };
        final Runnable[] showActions = {() -> {
        }};
        final Runnable[] linksLoaded = {() -> {
        }};
        final NotionLinksRow links = new NotionLinksRow(activity, palette, readOnly, new NotionLinksRow.Host() {
            @Override
            public void onLinksChanged() {
                showActions[0].run();
                linksLoaded[0].run();
            }

            @Override
            public void onLinksSaved(NotionLinks.Field f, Set<String> added, Set<String> removed) {
                if (box != null) {
                    TentativeActions.shareLinks(activity, box.others(), existingEvent.sourceKey, f, added, removed);
                }
            }

            @Override
            public MessageDialog.Details details() {
                return messageDetails.get();
            }

            @Override
            public Callbacks callbacks() {
                return callbacks;
            }
        });
        if (isCopyDraft) links.prefill(draft.links);
        LinearLayout linksRow = makeSheetRow(activity, palette, LineIconView.PERSON, links.view);
        linksRow.setVisibility(View.GONE);
        final boolean linksOn = Features.on(activity, Features.NOTION_LINKS);
        if (linksOn) body.addView(linksRow);

        // ---- What a copy takes along although it has no field here
        TextView copiedLabel = new TextView(activity);
        copiedLabel.setText("按「儲存」時一起複製");
        copiedLabel.setTextSize(12.5f);
        copiedLabel.setTextColor(palette.textSecondary);
        TextView copiedText = new TextView(activity);
        copiedText.setTextSize(15f);
        copiedText.setTextColor(palette.textPrimary);
        copiedText.setLineSpacing(0f, 1.2f);
        LinearLayout copiedCol = new LinearLayout(activity);
        copiedCol.setOrientation(LinearLayout.VERTICAL);
        copiedCol.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        copiedCol.addView(copiedLabel);
        copiedCol.addView(copiedText);
        LinearLayout copiedRow = makeSheetRow(activity, palette, LineIconView.COPY, copiedCol);
        copiedRow.setVisibility(View.GONE);
        if (copyOf != null) body.addView(copiedRow);
        showActions[0] = () -> {
            actionRow.removeAllViews();
            if (!isEdit) return;
            java.util.Map<String, String> phones = new java.util.LinkedHashMap<>();
            for (NotionLinks.Page p : links.people()) {
                for (String n : p.values(NotionLinks.PHONE)) phones.putIfAbsent(Phones.digits(n), p.shownTitle() + " " + n);
            }
            for (String n : Phones.find(titleInput.getText() + "\n" + locInput.getText() + "\n" + descInput.getText())) {
                phones.putIfAbsent(Phones.digits(n), n);
            }
            if (Features.on(activity, Features.PHONE)) {
                for (java.util.Map.Entry<String, String> e : phones.entrySet()) {
                    TextView chip = addAction(activity, palette, actionRow, "☎ " + e.getValue(),
                            () -> Phones.dial(activity, e.getKey()));
                    chip.setContentDescription("撥打 " + e.getValue());
                }
            }
            if (Features.on(activity, Features.MESSAGE)) {
                addAction(activity, palette, actionRow, "傳訊息", () -> {
                    MessageDialog.Details d = messageDetails.get();
                    List<NotionLinks.Page> people = links.people();
                    if (people.size() == 1) d.person = people.get(0).title;
                    MessageDialog.show(activity, palette, d, new ArrayList<>(phones.keySet()));
                });
            }
            if (Features.on(activity, Features.HISTORY)) {
                addAction(activity, palette, actionRow, "歷次紀錄", () ->
                        HistoryDialog.show(activity, palette, existingEvent, callbacks));
            }
            actionScroll.setVisibility(actionRow.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        };
        showActions[0].run();
        if (!isEdit) actionScroll.setVisibility(View.GONE);
        descInput.addTextChangedListener(new SimpleWatcher(() -> showActions[0].run()));

        // ---- 🏷️ Notion status (shown when schema has status/select)
        final boolean[] statusPicked = {false};
        LinearLayout statusCol = new LinearLayout(activity);
        statusCol.setOrientation(LinearLayout.VERTICAL);
        TextView statusLabel = new TextView(activity);
        statusLabel.setText("Notion 狀態");
        statusLabel.setTextSize(12.5f);
        statusLabel.setTextColor(palette.textSecondary);
        Spinner statusSpinner = new Spinner(activity, Spinner.MODE_DROPDOWN);
        configurePaletteSpinner(activity, statusSpinner, palette);
        statusCol.addView(statusLabel);
        statusCol.addView(statusSpinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout statusRow = makeSheetRow(activity, palette, LineIconView.TAG, statusCol);
        final String[] currentStatus = {editingNotion ? existingEvent.statusLabel : ""};
        TextView statusChip = makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 14f);
        final java.util.function.IntConsumer showStatus = stage -> statusChip.setText(
                TextUtils.isEmpty(currentStatus[0]) ? "選擇狀態 ▾" : StatusStage.prefix(currentStatus[0] + " ▾",
                        AppPrefs.isStatusIconShown(activity, AppPrefs.STATUS_ICON_IN_EDITOR)
                                ? stage : StatusStage.NONE));
        final String[] statusTitle = {"Notion 狀態"};
        final int[] statusSave = {STATUS_IDLE};
        final Runnable showStatusSave = () -> {
            statusLabel.setText(statusTitle[0] + (statusSave[0] == STATUS_SAVING ? " · 正在存到 Notion…"
                    : statusSave[0] == STATUS_SAVED ? " · ✓ 已存到 Notion" : " · 選了立刻儲存"));
            statusChip.setEnabled(statusSave[0] != STATUS_SAVING);
        };
        if (editingNotion) {
            // Like Notion Calendar: right under the title, and a picked status is saved at once.
            statusSpinner.setVisibility(View.GONE);
            showStatus.accept(existingEvent.statusStage);
            statusChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 36));
            chipLp.topMargin = dp(activity, 4);
            statusCol.addView(statusChip, chipLp);
            showStatusSave.run();
            statusChip.setOnClickListener(v -> {
                existingEvent.statusLabel = currentStatus[0];
                showStatusMenu(activity, existingEvent, palette, null, () -> {
                    currentStatus[0] = existingEvent.statusLabel;
                    showStatus.accept(existingEvent.statusStage);
                    statusPicked[0] = true;
                    // Runs when a status is picked, and once more if it could not be saved.
                    statusSave[0] = statusSave[0] == STATUS_SAVING ? STATUS_IDLE : STATUS_SAVING;
                    showStatusSave.run();
                }, callbacks, () -> {
                    if (statusSave[0] == STATUS_SAVING) {
                        statusSave[0] = STATUS_SAVED;
                        if (box != null) {
                            TentativeActions.shareStatus(activity, box.others(), existingEvent.sourceKey,
                                    currentStatus[0]);
                        }
                    }
                    showStatusSave.run();
                });
            });
            statusRow.setVisibility(TextUtils.isEmpty(currentStatus[0]) ? View.GONE : View.VISIBLE);
            body.addView(statusRow, body.indexOfChild(titleRow) + 1);
        } else {
            statusRow.setVisibility(View.GONE);
            body.addView(statusRow);
        }

        // ---- 🔗 Open Notion page
        if (editingNotion && !TextUtils.isEmpty(existingEvent.notionUrl)) {
            TextView linkTv = new TextView(activity);
            linkTv.setText("在 Notion 開啟完整頁面");
            linkTv.setTextSize(15f);
            linkTv.setTextColor(palette.selectedStroke);
            linkTv.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
            linkTv.setOnClickListener(v -> openExternal(activity, existingEvent));
            body.addView(makeSheetRow(activity, palette, LineIconView.LINK, linkTv));
        }

        body.addView(makeDivider(activity, palette));

        // ---- Calendar / database row
        LinearLayout calContent = new LinearLayout(activity);
        calContent.setOrientation(LinearLayout.VERTICAL);
        TextView calNameTv = new TextView(activity);
        calNameTv.setTextSize(15.5f);
        calNameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        calNameTv.setTextColor(palette.textPrimary);
        calNameTv.setPadding(0, dp(activity, 4), 0, dp(activity, 2));
        TextView calSubTv = new TextView(activity);
        calSubTv.setTextSize(12.5f);
        calSubTv.setTextColor(palette.textSecondary);
        Spinner destSpinner = new Spinner(activity, Spinner.MODE_DROPDOWN);
        configurePaletteSpinner(activity, destSpinner, palette);
        if (showDestSpinner) {
            destSpinner.setAdapter(makeDestinationSpinnerAdapter(activity, destSpinner, destinations, palette));
            destSpinner.setSelection(preselectDestIdx);
            calContent.addView(destSpinner, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            String calName;
            if (isEdit) {
                calName = !TextUtils.isEmpty(existingEvent.calendarName) ? existingEvent.calendarName
                        : (editingNotion ? "Notion 日曆" : "系統行事曆");
                if (!TextUtils.isEmpty(existingEvent.accountName)
                        && !existingEvent.accountName.equalsIgnoreCase(calName)) {
                    calName = calName + "（" + existingEvent.accountName + "）";
                }
            } else {
                calName = "找不到可寫入的日曆（將改用系統日曆 App 新增）";
            }
            calNameTv.setText(calName);
            calContent.addView(calNameTv);
        }
        calContent.addView(calSubTv);
        View calDot = new View(activity);
        calDot.setBackground(roundedBg(initialBaseCalColor, dp(activity, 7)));
        LinearLayout calRow = makeSheetRowWithIconView(activity, calDot, calContent);
        body.addView(calRow);

        // ---- 🎨 Per-Event Color Picker Row (Google Calendar 11 Event Colors + Notion per-event color)
        LinearLayout colorCol = new LinearLayout(activity);
        colorCol.setOrientation(LinearLayout.VERTICAL);
        colorCol.setPadding(0, dp(activity, 2), 0, dp(activity, 4));

        TextView colorLabelTv = new TextView(activity);
        colorLabelTv.setTextSize(14.5f);
        colorLabelTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        colorLabelTv.setTextColor(palette.textPrimary);
        colorLabelTv.setPadding(0, dp(activity, 4), 0, dp(activity, 6));
        colorCol.addView(colorLabelTv);

        LinearLayout swatchStrip = new LinearLayout(activity);
        swatchStrip.setOrientation(LinearLayout.HORIZONTAL);
        swatchStrip.setGravity(Gravity.CENTER_VERTICAL);
        swatchStrip.setPadding(0, dp(activity, 2), dp(activity, 6), dp(activity, 4));

        HorizontalScrollView swatchScroll = new HorizontalScrollView(activity);
        swatchScroll.setHorizontalScrollBarEnabled(false);
        swatchScroll.addView(swatchStrip);
        // Gold has its own row, so that nobody has to scroll to find it.
        LinearLayout frostedStrip = new LinearLayout(activity);
        frostedStrip.setGravity(Gravity.CENTER_VERTICAL);
        frostedStrip.setPadding(0, dp(activity, 4), dp(activity, 6), dp(activity, 4));
        HorizontalScrollView frostedScroll = new HorizontalScrollView(activity);
        frostedScroll.setHorizontalScrollBarEnabled(false);
        frostedScroll.addView(frostedStrip);
        TextView frostedHint = new TextView(activity);
        frostedHint.setTextSize(12f);
        frostedHint.setTextColor(palette.textSecondary);
        if (!readOnly) {
            colorCol.addView(swatchScroll);
            colorCol.addView(frostedScroll);
            colorCol.addView(frostedHint);
        }

        View eventColorDot = new View(activity);
        eventColorDot.setBackground(roundedBg(initialColor, dp(activity, 7)));
        LinearLayout colorRow = makeSheetRowWithIconView(activity, eventColorDot, colorCol);
        if (readOnly && !customColorEnabled[0]) {
            colorRow.setVisibility(View.GONE);
        }
        body.addView(colorRow);

        final Runnable[] renderColorPicker = new Runnable[1];
        final Runnable openColorListDialog = () -> {
            if (readOnly) return;
            String defLabel = targetNotion[0] ? "預設顏色（跟隨資料庫顏色）" : "預設顏色（跟隨所屬日曆）";
            ColorPicker.show(activity, palette, "選擇此行程專屬顏色", colorPalette,
                    customColorEnabled[0] ? chosenCustomColor[0] : 0, defLabel, picked -> {
                        customColorEnabled[0] = picked != null;
                        chosenColorKey[0] = picked == null ? "" : picked.colorKey;
                        chosenColorName[0] = picked == null ? "" : picked.name;
                        if (picked != null) chosenCustomColor[0] = picked.color;
                        renderColorPicker[0].run();
                    });
        };

        if (!readOnly) {
            applyRipple(colorLabelTv, false);
            colorLabelTv.setOnClickListener(v -> openColorListDialog.run());
            colorSquare.setClickable(true);
            colorSquare.setFocusable(true);
            colorSquare.setOnClickListener(v -> openColorListDialog.run());
        }

        renderColorPicker[0] = () -> {
            int effective = customColorEnabled[0] ? chosenCustomColor[0] : baseCalColor[0];
            colorSquare.setBackground(box != null && box.isOn() ? new WayStrip.Ground(
                    AppTheme.displayEventColor(effective, palette), palette, dp(activity, 5), dp(activity, 5),
                    activity.getResources().getDisplayMetrics().density * 0.8f)
                    : customColorEnabled[0] && baseCalColor[0] != effective
                    ? twoToneSwatch(baseCalColor[0], effective, dp(activity, 20), dp(activity, 6))
                    : roundedBg(effective, dp(activity, 6)));
            if (box != null) box.refresh();
            eventColorDot.setBackground(roundedBg(effective, dp(activity, 7)));
            calDot.setBackground(roundedBg(baseCalColor[0], dp(activity, 7)));

            String defShort = targetNotion[0] ? "跟隨資料庫預設" : "跟隨日曆預設";
            if (!customColorEnabled[0]) {
                colorLabelTv.setText("活動顏色：預設（" + defShort + "）" + (readOnly ? "" : " ▾"));
            } else {
                String cName = !TextUtils.isEmpty(chosenColorName[0])
                        ? chosenColorName[0]
                        : CalendarDataRepository.colorName(chosenCustomColor[0]);
                colorLabelTv.setText("活動顏色：" + cName + (readOnly ? "" : " ▾"));
            }

            if (readOnly) return;
            boolean onlyHere = customColorEnabled[0] && FrostedColor.is(chosenCustomColor[0])
                    && !TextUtils.isEmpty(chosenColorKey[0]);
            frostedHint.setVisibility(onlyHere ? View.VISIBLE : View.GONE);
            if (onlyHere) {
                frostedHint.setText("這支手機會顯示" + CalendarDataRepository.colorName(chosenCustomColor[0])
                        + "；Google 沒有這個顏色，在 Google 日曆上會是"
                        + CalendarDataRepository.googleColorName(chosenColorKey[0]) + "。");
            }
            swatchStrip.removeAllViews();
            frostedStrip.removeAllViews();
            int size = dp(activity, 32); // all nine frosted ones fit next to each other
            int gap = dp(activity, 4);
            int subtleBorder = palette.isDark ? 0x33FFFFFF : 0x26000000;

            // Swatch 0: Default (follow calendar / Notion database color)
            TextView defCircle = new TextView(activity);
            defCircle.setGravity(Gravity.CENTER);
            defCircle.setTypeface(Typeface.DEFAULT_BOLD);
            boolean defSelected = !customColorEnabled[0];
            defCircle.setText(defSelected ? "✓" : "預");
            defCircle.setTextSize(defSelected ? 15f : 11f);
            defCircle.setTextColor(AppTheme.textColorOnPill(baseCalColor[0]));
            GradientDrawable defBg = new GradientDrawable();
            defBg.setShape(GradientDrawable.OVAL);
            FrostedColor.fill(defBg, baseCalColor[0]);
            defBg.setStroke(dp(activity, defSelected ? 3 : 1),
                    defSelected ? palette.textPrimary : subtleBorder);
            defCircle.setBackground(defBg);
            defCircle.setContentDescription("預設顏色（" + defShort + "）");
            defCircle.setOnClickListener(v -> {
                customColorEnabled[0] = false;
                chosenColorKey[0] = "";
                chosenColorName[0] = "";
                renderColorPicker[0].run();
            });
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(size, size);
            dLp.setMarginEnd(gap);
            swatchStrip.addView(defCircle, dLp);

            // Swatches 1..N: Individual event colors
            for (CalendarDataRepository.EventColorOption opt : colorPalette) {
                boolean frosted = FrostedColor.is(opt.color);
                boolean selected = customColorEnabled[0] && (
                        frosted || FrostedColor.is(chosenCustomColor[0]) || TextUtils.isEmpty(chosenColorKey[0])
                                ? opt.color == chosenCustomColor[0] : chosenColorKey[0].equals(opt.colorKey));
                TextView sw = new TextView(activity);
                sw.setGravity(Gravity.CENTER);
                sw.setTypeface(Typeface.DEFAULT_BOLD);
                sw.setText(selected ? "✓" : "");
                sw.setTextSize(15f);
                sw.setTextColor(AppTheme.textColorOnPill(opt.color));
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                FrostedColor.fill(bg, opt.color);
                bg.setStroke(dp(activity, selected ? 3 : 1),
                        selected ? palette.textPrimary : subtleBorder);
                sw.setBackground(bg);
                sw.setContentDescription(opt.name);
                sw.setOnClickListener(v -> {
                    customColorEnabled[0] = true;
                    chosenColorKey[0] = opt.colorKey;
                    chosenCustomColor[0] = opt.color;
                    chosenColorName[0] = opt.name;
                    renderColorPicker[0].run();
                });
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(size, size);
                sLp.setMarginEnd(gap);
                (frosted ? frostedStrip : swatchStrip).addView(sw, sLp);
            }
        };

        // ---- 🔔 Reminders (Google / system + Notion)
        LinearLayout reminderSection = new LinearLayout(activity);
        reminderSection.setOrientation(LinearLayout.VERTICAL);
        View reminderDivider = makeDivider(activity, palette);
        body.addView(reminderDivider);
        LinearLayout reminderList = new LinearLayout(activity);
        reminderList.setOrientation(LinearLayout.VERTICAL);
        reminderSection.addView(reminderList);
        LinearLayout reminderRow = makeSheetRow(activity, palette, LineIconView.BELL, reminderSection);
        body.addView(reminderRow);

        final Runnable[] renderReminders = new Runnable[1];
        renderReminders[0] = () -> {
            reminderList.removeAllViews();
            Collections.sort(reminders);
            for (Integer m : new ArrayList<>(reminders)) {
                LinearLayout r = new LinearLayout(activity);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                TextView label = new TextView(activity);
                label.setText(formatReminder(m));
                label.setTextSize(15f);
                label.setTextColor(palette.textPrimary);
                label.setPadding(0, dp(activity, 9), 0, dp(activity, 9));
                r.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (!readOnly) {
                    TextView x = makeIconButton(activity, "✕", palette.textSecondary, 15f);
                    x.setOnClickListener(v -> {
                        userTouchedReminders[0] = true;
                        reminders.remove(m);
                        renderReminders[0].run();
                    });
                    r.addView(x, new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 36)));
                }
                reminderList.addView(r);
            }
            if (!readOnly) {
                TextView add = new TextView(activity);
                add.setText(reminders.isEmpty() ? "新增提醒" : "＋ 新增提醒");
                add.setTextSize(15f);
                add.setTextColor(reminders.isEmpty() ? palette.textSecondary : palette.selectedStroke);
                add.setPadding(0, dp(activity, 9), 0, dp(activity, 9));
                add.setOnClickListener(v -> pickReminder(activity, palette, targetNotion[0], reminders, () -> {
                    userTouchedReminders[0] = true;
                    renderReminders[0].run();
                }));
                if (box != null && box.isOn() && !reminders.isEmpty()) {
                    TextView later = new TextView(activity);
                    later.setText("確定後才會響");
                    later.setTextSize(12.5f);
                    later.setTextColor(palette.textSecondary);
                    reminderList.addView(later);
                }
                reminderList.addView(add);
            } else if (reminders.isEmpty()) {
                TextView none = new TextView(activity);
                none.setText("沒有提醒");
                none.setTextSize(15f);
                none.setTextColor(palette.textSecondary);
                none.setPadding(0, dp(activity, 9), 0, dp(activity, 9));
                reminderList.addView(none);
            }
        };
        renderReminders[0].run();

        // ---- 🚗 The way there
        LinearLayout travelTexts = new LinearLayout(activity);
        travelTexts.setOrientation(LinearLayout.VERTICAL);
        TextView travelTv = new TextView(activity);
        travelTv.setText("車程時間");
        travelTv.setTextSize(16f);
        travelTv.setTextColor(palette.textPrimary);
        travelTexts.addView(travelTv);
        TextView travelTimesTv = new TextView(activity);
        travelTimesTv.setTextSize(13f);
        travelTimesTv.setTextColor(palette.textSecondary);
        travelTexts.addView(travelTimesTv);
        travelContent.addView(travelTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView travelMinutesTv = new TextView(activity);
        travelMinutesTv.setTextSize(15f);
        travelContent.addView(travelMinutesTv);
        LinearLayout.LayoutParams travelNextLp = new LinearLayout.LayoutParams(dp(activity, 18), dp(activity, 18));
        travelNextLp.setMarginStart(dp(activity, 8));
        travelContent.addView(new LineIconView(activity, LineIconView.NEXT, palette.textSecondary, 0.86f), travelNextLp);
        applyRipple(travelRow, false);
        final boolean canTravel = !readOnly && Features.on(activity, Features.TRAVEL);
        final Runnable showTravel = () -> {
            boolean set = travel[0] != null && travel[0].travel > 0;
            travelRow.setVisibility(canTravel && !allDay[0] ? View.VISIBLE : View.GONE);
            travelIcon.look(set ? WayStrip.icon(travel[0]) : LineIconView.CAR, palette.textSecondary);
            travelMinutesTv.setText(set ? TravelTime.minutes(travel[0].travel) : "無");
            travelMinutesTv.setTextColor(set ? palette.textPrimary : palette.textSecondary);
            travelMinutesTv.setTypeface(Typeface.create("sans-serif-medium", set ? Typeface.BOLD : Typeface.NORMAL));
            travelTimesTv.setVisibility(set ? View.VISIBLE : View.GONE);
            if (set) {
                travelTimesTv.setText(travel[0].times(startDate[0].atTime(startTime[0])
                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), ZoneId.systemDefault())
                        + (box != null && box.hasSeveral() ? "\n每個候選都會算" : ""));
            }
        };
        travelRow.setOnClickListener(v -> {
            String place = locInput.getText().toString().trim();
            boolean exact = address[0] != null && !address[0].map.isEmpty() && place.equals(address[0].text);
            TravelDialog.show(activity, palette, travel[0], place, exact ? address[0].map : place,
                    startDate[0].atTime(startTime[0]).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    isEdit ? existingEvent : null,
                    targetNotion[0] && Features.on(activity, Features.TRAVEL_NOTION) ? links.travelProp() : "",
                    customColorEnabled[0] ? chosenCustomColor[0] : baseCalColor[0],
                    picked -> {
                        travel[0] = picked;
                        showTravel.run();
                    });
        });
        showTravel.run();

        // ---- ⏰ Alarm (kept on this device only; also available for read-only calendars)
        LinearLayout alarmTexts = new LinearLayout(activity);
        alarmTexts.setOrientation(LinearLayout.VERTICAL);
        TextView alarmLabel = new TextView(activity);
        alarmLabel.setText("鬧鐘");
        alarmLabel.setTextSize(15f);
        alarmLabel.setTextColor(palette.textPrimary);
        alarmTexts.addView(alarmLabel);
        TextView alarmHint = new TextView(activity);
        alarmHint.setTextSize(12f);
        alarmHint.setTextColor(palette.textSecondary);
        alarmTexts.addView(alarmHint);
        TextView leadChip = makeChipButton(activity, "", palette.textPrimary, palette.chipBg, 13f);
        leadChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        LinearLayout.LayoutParams leadLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 34));
        leadLp.topMargin = dp(activity, 6);
        alarmTexts.addView(leadChip, leadLp);
        Switch alarmSwitch = new Switch(activity);
        alarmSwitch.setContentDescription("行程鬧鐘");
        alarmSwitch.setChecked(alarmOn[0]);
        LinearLayout alarmContent = new LinearLayout(activity);
        alarmContent.setOrientation(LinearLayout.HORIZONTAL);
        alarmContent.setGravity(Gravity.CENTER_VERTICAL);
        alarmContent.addView(alarmTexts,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        alarmContent.addView(alarmSwitch);
        LinearLayout alarmRow = makeSheetRow(activity, palette, LineIconView.ALARM, alarmContent);
        alarmRow.setOnClickListener(v -> {
            if (alarmSwitch.isEnabled()) alarmSwitch.performClick();
        });
        if (!isEdit || EventAlarmManager.canHaveAlarm(existingEvent)) {
            body.addView(makeDivider(activity, palette));
            body.addView(alarmRow);
        }
        if (Features.on(activity, Features.IMPORTANT) && (!isEdit || EventAlarmManager.canHaveAlarm(existingEvent))) {
            Switch importantSwitch = new Switch(activity);
            importantSwitch.setText("重要行程");
            importantSwitch.setTextSize(15f);
            importantSwitch.setTextColor(palette.textPrimary);
            importantSwitch.setChecked(important[0]);
            importantSwitch.setThumbTintList(ColorStateList.valueOf(
                    important[0] ? palette.selectedStroke : palette.textDim));
            importantSwitch.setTrackTintList(ColorStateList.valueOf(
                    AppTheme.blend(palette.textDim, palette.bgCell, 0.45f)));
            TextView importantHint = new TextView(activity);
            importantHint.setText("通知要按「知道了」才會消失，沒按的話每天早上 9 點再提醒");
            importantHint.setTextSize(12f);
            importantHint.setTextColor(palette.textSecondary);
            LinearLayout importantCol = new LinearLayout(activity);
            importantCol.setOrientation(LinearLayout.VERTICAL);
            importantCol.addView(importantSwitch, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            importantCol.addView(importantHint);
            body.addView(makeSheetRow(activity, palette, LineIconView.NONE, importantCol));
            importantSwitch.setOnCheckedChangeListener((b, on) -> {
                important[0] = on;
                importantSwitch.setThumbTintList(ColorStateList.valueOf(on ? palette.selectedStroke : palette.textDim));
                if (readOnly) {
                    ImportantEvents.set(activity, RecentEdits.keyOf(existingEvent), on, isRecurring);
                    EventReminderManager.scheduleAsync(activity);
                }
            });
        }
        final TextView endsOnlyHint = new TextView(activity);
        final View[] endsOnlyRow = {null};
        if (Features.on(activity, Features.ENDS_ONLY) && (!isEdit || EventAlarmManager.canHaveAlarm(existingEvent))) {
            Switch endsOnlySwitch = new Switch(activity);
            endsOnlySwitch.setText("只看頭尾");
            endsOnlySwitch.setTextSize(15f);
            endsOnlySwitch.setTextColor(palette.textPrimary);
            endsOnlySwitch.setChecked(endsOnly[0]);
            endsOnlySwitch.setThumbTintList(ColorStateList.valueOf(
                    endsOnly[0] ? palette.selectedStroke : palette.textDim));
            endsOnlySwitch.setTrackTintList(ColorStateList.valueOf(
                    AppTheme.blend(palette.textDim, palette.bgCell, 0.45f)));
            endsOnlyHint.setTextSize(12f);
            endsOnlyHint.setTextColor(palette.textSecondary);
            LinearLayout endsOnlyCol = new LinearLayout(activity);
            endsOnlyCol.setOrientation(LinearLayout.VERTICAL);
            endsOnlyCol.addView(endsOnlySwitch, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            endsOnlyCol.addView(endsOnlyHint);
            endsOnlyRow[0] = makeSheetRow(activity, palette, LineIconView.NONE, endsOnlyCol);
            body.addView(endsOnlyRow[0]);
            endsOnlySwitch.setOnCheckedChangeListener((b, on) -> {
                endsOnly[0] = on;
                endsOnlySwitch.setThumbTintList(ColorStateList.valueOf(on ? palette.selectedStroke : palette.textDim));
                if (readOnly) {
                    EndsOnly.set(activity, RecentEdits.keyOf(existingEvent), on, isRecurring);
                    CalendarWidgetProvider.updateAll(activity);
                    callbacks.onEventsMutated();
                }
            });
        }
        final Runnable refreshAlarm = () -> {
            boolean timed = !allDay[0];
            alarmSwitch.setEnabled(timed);
            alarmRow.setAlpha(timed ? 1f : 0.5f);
            alarmSwitch.setThumbTintList(ColorStateList.valueOf(
                    alarmOn[0] ? palette.selectedStroke : palette.textDim));
            alarmSwitch.setTrackTintList(ColorStateList.valueOf(
                    AppTheme.blend(palette.textDim, palette.bgCell, 0.45f)));
            alarmHint.setText(!timed ? "全天行程沒有開始時間，不會響鈴"
                    : alarmOn[0] && box != null && box.isOn() ? "確定後才會響"
                    : alarmOn[0] ? "持續響鈴並唸出名稱，直到按停止" : "響鈴並唸出行程名稱");
            leadChip.setVisibility(timed && alarmOn[0] ? View.VISIBLE : View.GONE);
            leadChip.setText("什麼時候響：" + EventAlarmManager.leadLabel(alarmLead[0]) + " ▾");
        };
        leadChip.setOnClickListener(v -> pickAlarmLead(activity, palette, alarmLead[0], minutes -> {
            alarmLead[0] = minutes;
            refreshAlarm.run();
            if (readOnly) {
                saveEventAlarm(activity, existingEvent, sysMeta, true, minutes);
                EventReminderManager.scheduleAsync(activity);
            }
        }));
        alarmSwitch.setOnCheckedChangeListener((b, on) -> {
            alarmOn[0] = on;
            refreshAlarm.run();
            if (on) EventAlarmManager.ensurePermissions(activity);
            if (readOnly) {
                // There is no save button for a read-only event, and nothing leaves the phone.
                saveEventAlarm(activity, existingEvent, sysMeta, on, alarmLead[0]);
                EventReminderManager.scheduleAsync(activity);
            }
        });

        // ================= Dynamic refreshers =================
        final Runnable refreshTime = () -> {
            boolean ad = allDay[0];
            startTimeTv.setText(String.format(Locale.US, "%02d:%02d", startTime[0].getHour(), startTime[0].getMinute()));
            endTimeTv.setText(String.format(Locale.US, "%02d:%02d", endTime[0].getHour(), endTime[0].getMinute()));
            startDateTv.setText(formatSheetDate(startDate[0]));
            boolean sameDay = endDate[0].equals(startDate[0]);
            endDateTv.setText(sameDay ? "當天" : formatSheetDate(endDate[0]));
            endDateTv.setTextColor(sameDay ? palette.textSecondary : palette.textPrimary);
            lunarDateTv.setText(LunarCalendarHelper.getFullDateLabel(startDate[0]));
            boolean timesInBox = box != null && box.showsTimes();
            boolean several = box != null && box.hasSeveral();
            timeRow.setVisibility(ad || timesInBox ? View.GONE : View.VISIBLE);
            dateRow.setVisibility(timesInBox ? View.GONE : View.VISIBLE);
            if (box != null) box.refresh();
            refreshAlarm.run();
            showTravel.run();
            if (ad) {
                long days = endDate[0].toEpochDay() - startDate[0].toEpochDay() + 1;
                durationTv.setText(days + " 天");
            } else {
                long mins = java.time.Duration.between(
                        startDate[0].atTime(startTime[0]), endDate[0].atTime(endTime[0])).toMinutes();
                durationTv.setText(formatDuration(mins));
            }
            if (endsOnlyRow[0] != null) {
                endsOnlyRow[0].setVisibility(ad ? View.GONE : View.VISIBLE);
                endsOnlyHint.setText(endsOnlyHint(startDate[0].atTime(startTime[0]), endDate[0].atTime(endTime[0])));
            }
            allDayChip.setText(ad ? "✓ 全天" : "全天");
            allDayChip.setTextColor(ad ? palette.todayText : palette.textPrimary);
            allDayChip.setBackground(roundedBg(ad ? palette.todayFill : palette.chipBg, dp(activity, 10)));
            Repeat r = repeat[0];
            if (r.freq == Repeat.WEEKLY && r.weekdays.size() == 1 && repeatStart[0] != null
                    && r.weekdays.contains(repeatStart[0].getDayOfWeek().getValue())) {
                // "Every week on this day" moves along with the day.
                r.weekdays.clear();
                r.weekdays.add(startDate[0].getDayOfWeek().getValue());
            }
            repeatStart[0] = startDate[0];
            boolean repeats = r.freq != Repeat.NONE;
            repeatChip.setVisibility(canRepeat && !several && !(editingSystem && targetNotion[0])
                    ? View.VISIBLE : View.GONE);
            repeatChip.setText(repeats ? r.describe(startDate[0], ad, zone) : "不重複 ▾");
            repeatChip.setTextColor(repeats ? palette.todayText : palette.textPrimary);
            repeatChip.setBackground(roundedBg(repeats ? palette.todayFill : palette.chipBg, dp(activity, 10)));
            splitChip.setVisibility(split[0] > 0 && !ad && !several ? View.VISIBLE : View.GONE);
            if (split[0] > 0 && !ad) {
                long whole = java.time.Duration.between(
                        startDate[0].atTime(startTime[0]), endDate[0].atTime(endTime[0])).toMinutes();
                splitChip.setText("每 " + split[0] + " 分一筆，共 " + Math.max(1, whole / split[0]) + " 筆 ✕");
            }
        };
        tentativeChanged[0] = () -> {
            userEditedTitle[0] = true; // the mark is a part of the title
            // Switched off, a mark that was typed goes as well.
            String typed = titleInput.getText().toString();
            if (!box.isOn() && Tentative.has(typed)) {
                titleInput.setText(Tentative.strip(typed));
                titleInput.setSelection(titleInput.length());
            }
            box.tag.setVisibility(box.isOn() && !Tentative.has(titleInput.getText().toString())
                    ? View.VISIBLE : View.GONE);
            shareBtn.setVisibility(isEdit || box.isOn() ? View.VISIBLE : View.GONE);
            renderColorPicker[0].run();
            renderReminders[0].run();
            refreshTime.run();
        };
        if (box != null) box.tag.setVisibility(box.isOn() ? View.VISIBLE : View.GONE);
        splitChip.setOnClickListener(v -> {
            split[0] = 0;
            refreshTime.run();
        });
        repeatChip.setOnClickListener(v -> RepeatDialog.show(activity, palette, repeat[0], startDate[0],
                allDay[0], targetNotion[0], picked -> {
                    repeat[0] = picked;
                    repeatStart[0] = startDate[0];
                    refreshTime.run();
                }));

        final Runnable showCopied = () -> {
            if (copyOf == null) return;
            String text = CopySummary.of(copyOf, targetNotion[0], showDestSpinner && !destinations.isEmpty()
                            && sameDatabase.test(destinations.get(Math.max(0, destSpinner.getSelectedItemPosition()))),
                    activeNotionSchema[0], linksOn, links.travelProp());
            copiedText.setText(text);
            copiedRow.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        };
        linksLoaded[0] = showCopied;

        final Runnable applyTargetMode = () -> {
            boolean notion = targetNotion[0];
            TargetDestination td = (showDestSpinner && !destinations.isEmpty())
                    ? destinations.get(Math.max(0, destSpinner.getSelectedItemPosition())) : null;
            if (linksOn || canTravel) {
                links.show(editingNotion ? existingEvent.sourceKey
                                : notion && td != null && td.notionSrc != null ? td.notionSrc.sourceKey : "",
                        editingNotion ? existingEvent.notionPageId : "",
                        sameDatabase.test(td) ? copyOf.pageId : "");
            }
            showCopied.run();
            baseCalColor[0] = td != null ? td.color : initialBaseCalColor;

            String accName = "";
            String acctType = "";
            if (!notion) {
                if (td != null && td.sysCal != null) {
                    accName = td.sysCal.accountName;
                    acctType = td.sysCal.accountType;
                } else if (sysMeta != null) {
                    accName = sysMeta.accountName;
                    acctType = sysMeta.accountType;
                }
            }
            colorPalette.clear();
            colorPalette.addAll(CalendarDataRepository.loadEventColorOptions(activity, accName, acctType));

            // Re-align selected custom color against active destination's colorPalette so colorKey is valid
            if (customColorEnabled[0] && !colorPalette.isEmpty()) {
                CalendarDataRepository.EventColorOption matched = CalendarDataRepository.findColor(
                        colorPalette, chosenColorKey[0], chosenCustomColor[0], chosenColorName[0]);
                if (matched != null) {
                    chosenColorKey[0] = matched.colorKey;
                    chosenCustomColor[0] = matched.color;
                    chosenColorName[0] = matched.name;
                } else {
                    chosenColorKey[0] = "";
                    chosenColorName[0] = CalendarDataRepository.nearestColorName(chosenCustomColor[0]);
                }
            }
            renderColorPicker[0].run();

            showAddress.run();
            showAmount.run();
            reminderRow.setVisibility(View.VISIBLE);
            reminderDivider.setVisibility(View.VISIBLE);
            if (!isEdit && !userTouchedReminders[0]) {
                reminders.clear();
                int defMin = notion ? AppPrefs.getNotionDefaultReminderMinutes(activity) : DEFAULT_REMINDER;
                if (defMin >= 0) reminders.add(defMin);
                renderReminders[0].run();
            }
            if (!notion) statusRow.setVisibility(View.GONE);
            if (!notion) computedDateHint.setVisibility(View.GONE);
            descInput.setHint(notion ? "Notion 備註／說明（若資料庫有文字欄位將同步）" : "新增說明");
            boolean google = acctType != null && acctType.contains("google");
            String chipBase = notion ? "Notion" : (google ? "Google" : "活動");
            // Until it is saved, an event being moved to Notion still opens in Google.
            if (!(notion && editingSystem)) {
                sourceChip.setText(canOpenExternal ? (chipBase + " ↗") : chipBase);
            }
            calSubTv.setText(notion ? (editingSystem
                    ? "儲存後搬到 Notion，並從 Google 日曆移除"
                    : "Notion 資料庫 · 儲存後直接寫回 Notion")
                    : EventCopy.busyAndAccess(copyOf != null ? copyOf.meta : sysMeta)
                            + (isRecurring ? " · 重複活動" : ""));
        };

        useTemplate[0] = t -> {
            titleInput.setText(t.eventTitle());
            titleInput.setSelection(titleInput.length());
            allDay[0] = t.allDay;
            if (t.allDay) {
                endDate[0] = startDate[0];
            } else {
                java.time.LocalDateTime from = startDate[0].atStartOfDay().plusMinutes(t.start);
                java.time.LocalDateTime to = from.plusMinutes(t.length());
                startTime[0] = from.toLocalTime();
                endDate[0] = to.toLocalDate();
                endTime[0] = to.toLocalTime();
            }
            split[0] = t.allDay ? 0 : t.slot;
            if (!t.location.isEmpty()) locInput.setText(t.location);
            customColorEnabled[0] = t.color != 0;
            chosenColorKey[0] = "";
            chosenColorName[0] = "";
            if (t.color != 0) {
                CalendarDataRepository.EventColorSelection c = EventWriter.pickColor(colorPalette, t.color);
                chosenColorKey[0] = c.colorKey;
                chosenCustomColor[0] = c.color;
            }
            if (!t.reminders.isEmpty()) {
                userTouchedReminders[0] = true;
                reminders.clear();
                reminders.addAll(t.reminders);
                renderReminders[0].run();
            }
            alarmLead[0] = Math.max(0, t.alarmLead);
            alarmSwitch.setChecked(t.alarmLead >= 0 && !t.allDay);
            renderColorPicker[0].run();
            refreshTime.run();
        };

        // ---- Baseline snapshot for unsaved-changes detection
        final String[] baseTitle = {""};
        final String[] baseDesc = {""};
        final boolean[] baseAllDay = {allDay[0]};
        final LocalDate[] baseStartDate = {startDate[0]};
        final LocalDate[] baseEndDate = {endDate[0]};
        final LocalTime[] baseStartTime = {startTime[0]};
        final LocalTime[] baseEndTime = {endTime[0]};
        final int[] baseDestPos = {preselectDestIdx};
        final int[] baseStatusPos = {0};
        final boolean[] baseCustomColor = {customColorEnabled[0]};
        final int[] baseColorVal = {customColorEnabled[0] ? chosenCustomColor[0] : 0};
        final String[] baseColorKey = {chosenColorKey[0] != null ? chosenColorKey[0] : ""};
        final Set<Integer> baseReminders = new HashSet<>();

        // ================= Interactions =================
        allDayChip.setOnClickListener(v -> {
            if (readOnly) return;
            allDay[0] = !allDay[0];
            refreshTime.run();
        });

        startTimeTv.setOnClickListener(v -> new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (tp, h, min) -> {
            java.time.LocalDateTime oldStart = startDate[0].atTime(startTime[0]);
            java.time.LocalDateTime oldEnd = endDate[0].atTime(endTime[0]);
            long dur = java.time.Duration.between(oldStart, oldEnd).toMinutes();
            if (dur <= 0) dur = 60;
            java.time.LocalDateTime ns = startDate[0].atTime(h, min);
            java.time.LocalDateTime ne = ns.plusMinutes(dur);
            startTime[0] = ns.toLocalTime();
            endDate[0] = ne.toLocalDate();
            endTime[0] = ne.toLocalTime();
            refreshTime.run();
        }, startTime[0].getHour(), startTime[0].getMinute(), true).show());

        endTimeTv.setOnClickListener(v -> new TimePickerDialog(activity, AppTheme.dialogTheme(activity), (tp, h, min) -> {
            endTime[0] = LocalTime.of(h, min);
            if (endDate[0].equals(startDate[0]) && !endTime[0].isAfter(startTime[0])) {
                endDate[0] = startDate[0].plusDays(1);
            }
            refreshTime.run();
        }, endTime[0].getHour(), endTime[0].getMinute(), true).show());

        startDateTv.setOnClickListener(v -> new DatePickerDialog(activity, AppTheme.dialogTheme(activity), (dpv, y, m, d) -> {
            LocalDate picked = LocalDate.of(y, m + 1, d);
            long span = endDate[0].toEpochDay() - startDate[0].toEpochDay();
            startDate[0] = picked;
            endDate[0] = picked.plusDays(Math.max(0, span));
            refreshTime.run();
        }, startDate[0].getYear(), startDate[0].getMonthValue() - 1, startDate[0].getDayOfMonth()).show());

        endDateTv.setOnClickListener(v -> new DatePickerDialog(activity, AppTheme.dialogTheme(activity), (dpv, y, m, d) -> {
            LocalDate picked = LocalDate.of(y, m + 1, d);
            endDate[0] = picked.isBefore(startDate[0]) ? startDate[0] : picked;
            if (!allDay[0] && endDate[0].equals(startDate[0]) && !endTime[0].isAfter(startTime[0])) {
                endTime[0] = startTime[0].plusHours(1);
                if (endTime[0].isBefore(startTime[0])) endTime[0] = LocalTime.of(23, 59);
            }
            refreshTime.run();
        }, endDate[0].getYear(), endDate[0].getMonthValue() - 1, endDate[0].getDayOfMonth()).show());

        // ---- Notion schema loader
        final List<String> statusValues = new ArrayList<>();
        final int[] schemaRound = {0};
        // The copied page was read, so what the fields show is what it has.
        final boolean[] originalRead = {false};
        final java.util.function.Consumer<String> loadNotionSchema = srcKey -> {
            final int mine = ++schemaRound[0];
            activeNotionSchema[0] = null;
            if (!editingNotion) {
                statusRow.setVisibility(View.GONE);
                address[0] = null;
                showAddress.run();
                amount[0] = null;
                baseAmount[0] = "";
                showAmount.run();
            }
            baseStatusPos[0] = 0;
            boolean fromOriginal = false;
            for (TargetDestination td : destinations) {
                fromOriginal |= srcKey.equals(td.orderKey) && sameDatabase.test(td);
            }
            String pid = editingNotion ? existingEvent.notionPageId : fromOriginal ? copyOf.pageId : null;
            NotionManager.fetchEditableSchemaAsync(activity, srcKey, pid, new NotionManager.SchemaCallback() {
                @Override
                public void onReady(NotionManager.NotionEditableSchema schema) {
                    if (!targetNotion[0] || mine != schemaRound[0]) return;
                    activeNotionSchema[0] = schema;
                    schemaAnswered[0] = true;
                    if (isCopyDraft && schema.pageLoaded) {
                        originalRead[0] = true;
                        if (!draft.titleEdited && !userEditedTitle[0] && !TextUtils.isEmpty(schema.livePlainTitle)) {
                            showTitle.accept(schema.livePlainTitle);
                            userEditedTitle[0] = false;
                        }
                        if (!draft.descEdited && !userEditedDesc[0]) {
                            descInput.setText(schema.liveNoteText);
                            userEditedDesc[0] = false;
                        }
                        if (!draft.locEdited && !userEditedLoc[0]) {
                            locInput.setText(schema.address == null ? "" : schema.address.text);
                            userEditedLoc[0] = false;
                        }
                        baseAmount[0] = schema.amount == null ? "" : NotionAmount.text(schema.amount.value);
                        if (!draft.amountEdited && !userEditedAmount[0]) {
                            amountInput.setText(baseAmount[0]);
                            userEditedAmount[0] = false;
                        }
                    }
                    if (editingNotion && !userEditedTitle[0] && !TextUtils.isEmpty(schema.livePlainTitle)) {
                        showTitle.accept(schema.livePlainTitle);
                        userEditedTitle[0] = false;
                        baseTitle[0] = schema.livePlainTitle.trim();
                    }
                    if (editingNotion && schema.pageLoaded) {
                        noteKnown[0] = true;
                        if (!userEditedDesc[0]) {
                            if (!descInput.getText().toString().equals(schema.liveNoteText)) {
                                descInput.setText(schema.liveNoteText);
                            }
                            userEditedDesc[0] = false;
                            baseDesc[0] = schema.liveNoteText.trim();
                        }
                    } else if (!noteKnown[0] && !TextUtils.isEmpty(schema.notePropName)) {
                        descInput.setHint("讀不到 Notion 備註，請同步後再開一次");
                    }
                    if (!editingNotion || address[0] == null || schema.pageLoaded && !userEditedLoc[0]) {
                        address[0] = schema.address;
                    }
                    if (editingNotion && schema.pageLoaded) {
                        addressKnown[0] = true;
                        if (!userEditedLoc[0]) {
                            String live = address[0] == null ? "" : address[0].text;
                            if (!locInput.getText().toString().equals(live)) locInput.setText(live);
                            userEditedLoc[0] = false;
                            baseLoc[0] = live.trim();
                        }
                    }
                    showAddress.run();
                    amount[0] = schema.amount;
                    if (editingNotion && schema.pageLoaded) {
                        amountKnown[0] = true;
                        if (!userEditedAmount[0]) {
                            baseAmount[0] = schema.amount == null ? "" : NotionAmount.text(schema.amount.value);
                            amountInput.setText(baseAmount[0]);
                            userEditedAmount[0] = false;
                        }
                    }
                    showAmount.run();
                    showCopied.run();
                    boolean dateOk = schema.dateEditable && !readOnly;
                    computedDateHint.setVisibility(schema.dateEditable ? View.GONE : View.VISIBLE);
                    allDayChip.setEnabled(dateOk);
                    startTimeTv.setEnabled(dateOk);
                    endTimeTv.setEnabled(dateOk);
                    startDateTv.setEnabled(dateOk);
                    endDateTv.setEnabled(dateOk);
                    if (box != null) box.refresh();

                    boolean hasStatus = !TextUtils.isEmpty(schema.statusPropName)
                            && !schema.statusOptions.isEmpty();
                    if (hasStatus && editingNotion) {
                        statusTitle[0] = "Notion 欄位：" + schema.statusPropName;
                        showStatusSave.run();
                        if (!statusPicked[0] && !TextUtils.isEmpty(schema.liveStatus)) {
                            currentStatus[0] = schema.liveStatus;
                            showStatus.accept(schema.statusStages.getOrDefault(
                                    schema.liveStatus, StatusStage.NONE));
                        }
                        statusRow.setVisibility(View.VISIBLE);
                    } else if (hasStatus) {
                        statusValues.clear();
                        statusValues.add("");
                        statusValues.addAll(schema.statusOptions);
                        List<CharSequence> display = new ArrayList<>();
                        display.add("（保持預設／不變更）");
                        boolean icons = AppPrefs.isStatusIconShown(activity, AppPrefs.STATUS_ICON_IN_EDITOR);
                        for (String option : schema.statusOptions) {
                            display.add(StatusStage.prefix(option, icons
                                    ? schema.statusStages.getOrDefault(option, StatusStage.NONE)
                                    : StatusStage.NONE));
                        }
                        statusLabel.setText("Notion 欄位：" + schema.statusPropName);
                        statusSpinner.setAdapter(makeStringSpinnerAdapter(
                                activity, statusSpinner, display, palette));
                        String target;
                        if (isCopyDraft && schema.pageLoaded && !draft.statusPicked) {
                            target = schema.liveStatus;
                        } else if (isCopyDraft && !TextUtils.isEmpty(draft.notionStatus)) {
                            target = draft.notionStatus;
                        } else {
                            target = "";
                        }
                        int sel = 0;
                        for (int i = 1; i < statusValues.size(); i++) {
                            if (statusValues.get(i).equals(target)) {
                                sel = i;
                                break;
                            }
                        }
                        statusSpinner.setSelection(sel);
                        baseStatusPos[0] = sel;
                        statusSpinner.setEnabled(!readOnly);
                        statusRow.setVisibility(View.VISIBLE);
                    }
                }

                @Override
                public void onError(String message) {
                    if (mine != schemaRound[0]) return;
                    schemaAnswered[0] = true;
                    showAddress.run();
                }
            });
        };

        if (editingNotion) {
            loadNotionSchema.accept(existingEvent.sourceKey);
        } else if (isCopyDraft && targetNotion[0] && showDestSpinner && !destinations.isEmpty()) {
            TargetDestination initTd = destinations.get(preselectDestIdx);
            if (initTd.isNotion && initTd.notionSrc != null) {
                loadNotionSchema.accept(initTd.notionSrc.sourceKey);
            }
        }
        if (showDestSpinner) {
            destSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    TargetDestination td = destinations.get(position);
                    targetNotion[0] = td.isNotion;
                    applyTargetMode.run();
                    refreshTime.run();
                    if (!isEdit && !userTouchedReminders[0] && position == baseDestPos[0]) {
                        baseReminders.clear();
                        baseReminders.addAll(reminders);
                    }
                    if (td.isNotion) {
                        loadNotionSchema.accept(td.notionSrc.sourceKey);
                    } else {
                        allDayChip.setEnabled(true);
                        startTimeTv.setEnabled(true);
                        endTimeTv.setEnabled(true);
                        startDateTv.setEnabled(true);
                        endDateTv.setEnabled(true);
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
        }

        if (readOnly) {
            titleInput.setEnabled(false);
            // Not setEnabled(false): links in a read-only event must stay tappable.
            for (EditText field : new EditText[]{locInput, descInput}) {
                field.setKeyListener(null);
                field.setFocusable(false);
                field.setCursorVisible(false);
            }
            startTimeTv.setEnabled(false);
            endTimeTv.setEnabled(false);
            startDateTv.setEnabled(false);
            endDateTv.setEnabled(false);
            if (descInput.getText().toString().trim().isEmpty()) {
                descInput.setHint("沒有說明");
            }
            if (!editingNotion && locInput.getText().toString().trim().isEmpty()) {
                locRow.setVisibility(View.GONE);
            }
        }

        // ---- 1-Tap Duplicate ("⧉ 複製"): copies entire event and opens a fresh editor window
        if (isEdit) {
            copyBtn.setOnClickListener(v -> {
                EventDraft copied = new EventDraft();
                String curTitle = fullTitle.get();
                copied.title = !curTitle.isEmpty() ? curTitle : existingEvent.title;
                copied.allDay = allDay[0];
                copied.startDate = startDate[0];
                copied.endDate = endDate[0];
                copied.startTime = startTime[0];
                copied.endTime = endTime[0];
                copied.location = locInput.getText().toString().trim();
                copied.description = descInput.getText().toString().trim();
                copied.amount = canWriteAmount.getAsBoolean() ? amountInput.getText().toString().trim() : "";
                copied.targetNotion = editingNotion;
                if (editingNotion) {
                    copied.preferredNotionSourceKey = existingEvent.sourceKey;
                    int sp = statusSpinner.getSelectedItemPosition();
                    if (editingNotion) {
                        copied.notionStatus = currentStatus[0];
                    } else if (statusRow.getVisibility() == View.VISIBLE && sp > 0 && sp < statusValues.size()) {
                        copied.notionStatus = statusValues.get(sp);
                    } else {
                        copied.notionStatus = existingEvent.statusLabel != null ? existingEvent.statusLabel : "";
                    }
                } else {
                    TargetDestination chosen = (showDestSpinner && !destinations.isEmpty())
                            ? destinations.get(Math.max(0, destSpinner.getSelectedItemPosition())) : null;
                    long fallbackCalId = -1L;
                    if (sysMeta != null) {
                        fallbackCalId = sysMeta.calendarId;
                    } else if (!TextUtils.isEmpty(existingEvent.sourceKey)) {
                        try {
                            fallbackCalId = Long.parseLong(existingEvent.sourceKey);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    copied.preferredCalendarId = (chosen != null && chosen.sysCal != null)
                            ? chosen.sysCal.id
                            : fallbackCalId;
                }
                copied.customColorEnabled = customColorEnabled[0];
                copied.chosenColorKey = chosenColorKey[0] != null ? chosenColorKey[0] : "";
                copied.chosenCustomColor = chosenCustomColor[0];
                copied.chosenColorName = chosenColorName[0] != null ? chosenColorName[0] : "";
                copied.reminders.addAll(reminders);
                copied.alarmOn = alarmOn[0];
                copied.alarmLead = alarmLead[0];
                copied.important = important[0];
                copied.endsOnly = endsOnly[0];
                copied.travel = travel[0];
                copied.links.addAll(links.fields());
                copied.titleEdited = !curTitle.isEmpty() && !curTitle.equals(baseTitle[0]);
                copied.descEdited = !copied.description.equals(baseDesc[0]);
                copied.locEdited = !copied.location.equals(baseLoc[0]);
                copied.amountEdited = canWriteAmount.getAsBoolean() && !copied.amount.equals(baseAmount[0]);
                copied.statusPicked = statusPicked[0];
                copied.copyOf = editingNotion ? EventCopy.ofNotion(activity, existingEvent.notionPageId)
                        : EventCopy.ofSystem(activity, existingEvent, sysMeta, shownDesc);
                copied.repeat = copied.copyOf.repeat;

                dialog.dismiss();
                Toast.makeText(activity, copied.repeat != null
                                ? "📋 已複製整個重複活動。只要這一天的話，點「" + copied.repeat.describe(
                                copied.startDate, copied.allDay, zone) + "」改成不重複"
                                : "📋 已複製整個事件，確認或修改後按「儲存」即可新增",
                        copied.repeat != null ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
                showEventEditorDialogInternal(
                        activity, null, copied, copied.startDate, -1, palette, callbacks);
            });
        }

        // ---- Share (link / plain text of what the editor currently shows, consolidating all tentative times)
        shareRef[0] = () -> {
            EventShareHelper.Snapshot snap = new EventShareHelper.Snapshot();
            String curTitle = fullTitle.get();
            snap.title = !curTitle.isEmpty() ? curTitle : (isEdit ? existingEvent.title : "");
            snap.location = locInput.getText().toString();
            snap.description = descInput.getText().toString();
            snap.allDay = allDay[0];
            snap.startDate = startDate[0];
            snap.endDate = endDate[0];
            snap.startTime = startTime[0];
            snap.endTime = endTime[0];
            // The editor fills in +1h when the source has no end time; don't share that as a fact.
            snap.showEnd = !isEdit || existingEvent.hasExplicitEnd || !endDate[0].atTime(endTime[0])
                    .equals(startDate[0].atTime(startTime[0]).plusHours(1));
            boolean isTentative = box != null ? box.isOn()
                    : (Tentative.isOn(activity) && Tentative.has(snap.title));
            snap.tentative = isTentative;
            String originLink = !isEdit ? "" : (editingNotion
                    ? EventShareHelper.notionPageLink(existingEvent)
                    : EventShareHelper.googleEventLink(activity, existingEvent, sysMeta));
            if (isTentative) {
                if (box != null) {
                    snap.candidates = box.candidatesForShare(activity, originLink, snap.showEnd);
                } else {
                    List<EventShareHelper.Candidate> raw = new ArrayList<>();
                    raw.add(new EventShareHelper.Candidate(
                            snap.startDate, snap.endDate, snap.startTime, snap.endTime, snap.showEnd, originLink));
                    if (isEdit) {
                        for (CalendarEvent sib : Tentative.siblings(activity, RecentEdits.keyOf(existingEvent))) {
                            TentativeBox.Slot sl = TentativeBox.Slot.of(sib);
                            raw.add(EventShareHelper.Candidate.of(sl,
                                    sib.allDay || sib.hasExplicitEnd,
                                    EventShareHelper.originLink(activity, sib, null)));
                        }
                    }
                    snap.candidates = EventShareHelper.Candidate.sortAndDedupe(raw, snap.allDay);
                }
            }
            boolean shareNotion = isEdit ? editingNotion : targetNotion[0];
            showShareDialog(activity, palette, snap, shareNotion, originLink, zone);
        };
        shareBtn.setOnClickListener(v -> shareRef[0].run());

        // ---- Delete (scope aware for recurring Google events)
        deleteRef[0] = deleteBtn::performClick;
        deleteBtn.setOnClickListener(v -> {
            if (editingNotion) {
                new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                        .setTitle("移至 Notion 垃圾桶")
                        .setMessage("確定要在 Notion 將「" + existingEvent.title + "」移至垃圾桶嗎？")
                        .setPositiveButton("刪除", (d, w) -> {
                            if (Features.on(activity, Features.UNDO_DELETE)) {
                                dialog.dismiss();
                                trashNotionWithUndo(activity, existingEvent, callbacks);
                                return;
                            }
                            deleteBtn.setEnabled(false);
                            NotionManager.trashNotionEventAsync(activity, existingEvent.notionPageId,
                                    new NotionManager.MutationCallback() {
                                        @Override
                                        public void onSuccess() {
                                            AppPrefs.clearCustomNotionEventColor(activity, existingEvent.notionPageId);
                                            EventAlarmManager.clear(activity, existingEvent);
                                            EventReminderManager.scheduleAsync(activity);
                                            Screens.close(activity, dialog);
                                            Toast.makeText(activity, "✅ 已從 Notion 移至垃圾桶", Toast.LENGTH_SHORT).show();
                                            callbacks.onEventsMutated();
                                        }

                                        @Override
                                        public void onError(String message) {
                                            deleteBtn.setEnabled(true);
                                            showError(activity, "刪除失敗", message);
                                        }
                                    });
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }
            if (!CalendarDataRepository.hasWritePermission(activity)) {
                callbacks.onRequestWritePermission();
                return;
            }
            if (isRecurring) {
                promptRecurringScope(activity, "刪除重複活動", "刪除", scope -> {
                    if (Features.on(activity, Features.UNDO_DELETE)) {
                        dialog.dismiss();
                        deleteSystemWithUndo(activity, existingEvent, true, scope, callbacks,
                                () -> CalendarDataRepository.deleteSystemEvent(activity, sysMeta, scope,
                                        existingEvent.beginMillis, existingEvent.allDay));
                        return;
                    }
                    boolean ok = CalendarDataRepository.deleteSystemEvent(activity, sysMeta, scope,
                            existingEvent.beginMillis, existingEvent.allDay);
                    afterSystemDelete(activity, dialog, callbacks, ok);
                });
            } else {
                new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                        .setTitle("刪除活動")
                        .setMessage("確定要刪除「" + existingEvent.title + "」並同步回來源日曆嗎？")
                        .setPositiveButton("刪除", (d, w) -> {
                            if (Features.on(activity, Features.UNDO_DELETE)) {
                                dialog.dismiss();
                                deleteSystemWithUndo(activity, existingEvent, false,
                                        CalendarDataRepository.EDIT_SCOPE_ALL, callbacks,
                                        () -> CalendarDataRepository.deleteSystemEvent(
                                                activity, existingEvent.eventId));
                                return;
                            }
                            boolean ok = CalendarDataRepository.deleteSystemEvent(activity, existingEvent.eventId);
                            if (ok) EventAlarmManager.clear(activity, existingEvent);
                            afterSystemDelete(activity, dialog, callbacks, ok);
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });

        // ---- Save action (invoked by Save button AND by "儲存" in the unsaved-changes guard dialog)
        final Runnable saveNow = () -> {
            // Tapped twice, or two questions answered: it is saved already, or on its way.
            if (readOnly || !dialog.isShowing() || saving.getAsBoolean()) return;
            final boolean settle = settling[0];
            settling[0] = false;
            final String marked = fullTitle.get();
            // The event that is open need not be one of the candidates that stay.
            final String title = settle && (box == null || box.keepsOpen()) ? Tentative.strip(marked) : marked;
            if (title.isEmpty() || box != null && Tentative.strip(title).isEmpty()) {
                Toast.makeText(activity, "請輸入標題", Toast.LENGTH_SHORT).show();
                titleInput.requestFocus();
                return;
            }
            final org.json.JSONObject amountProp;
            try {
                String text = amountInput.getText().toString().trim();
                // Only a change is written; an empty field empties the column.
                amountProp = !canWriteAmount.getAsBoolean() || text.equals(baseAmount[0]) ? null
                        : amount[0].write(NotionAmount.parse(text));
            } catch (NumberFormatException | org.json.JSONException e) {
                Toast.makeText(activity, "金額只能填數字", Toast.LENGTH_SHORT).show();
                amountInput.requestFocus();
                return;
            }
            final boolean ad = allDay[0];
            ZonedDateTime bZdt = startDate[0].atTime(startTime[0]).atZone(zone);
            ZonedDateTime eZdt = endDate[0].atTime(endTime[0]).atZone(zone);
            if (!ad && !eZdt.isAfter(bZdt)) {
                eZdt = bZdt.plusHours(1);
            }
            final ZonedDateTime finalBegin = bZdt;
            final ZonedDateTime finalEnd = eZdt;

            final TargetDestination chosenDest = (showDestSpinner && !destinations.isEmpty())
                    ? destinations.get(Math.max(0, destSpinner.getSelectedItemPosition())) : null;

            // ---- Several events at once: a repeat, or one long time cut into pieces
            final boolean repeats = canRepeat && repeat[0].freq != Repeat.NONE && !(editingSystem && targetNotion[0])
                    && (box == null || !box.hasSeveral());
            final boolean copies = repeats && (targetNotion[0] || repeat[0].skipDaysOff);
            if (copies && !repeat[0].exact) {
                showError(activity, "這個重複規則要重新選",
                        "「" + repeatChip.getText() + "」是在 Google 日曆設定的特殊規則，沒辦法拆成一筆一筆的"
                                + (targetNotion[0] ? " Notion 頁面" : "行程") + "。\n\n請點它重新選一次。");
                return;
            }
            if (copies && !repeat[0].hasEnd()) {
                showError(activity, "請選擇重複到什麼時候",
                        "這裡的每一次都是獨立的" + (targetNotion[0] ? " Notion 頁面" : "行程")
                                + "，請點「" + repeatChip.getText() + "」選一個結束。");
                return;
            }
            final List<LocalDate> days = !repeats ? Collections.singletonList(startDate[0])
                    : copies ? repeat[0].copyDates(startDate[0])
                    : Collections.singletonList(repeat[0].firstDate(startDate[0]));
            final String rrule = repeats && !copies ? repeat[0].toRRule(startDate[0], ad, zone) : "";
            final List<EventWriter.Draft> drafts = new ArrayList<>();
            final int pieces = split[0] <= 0 || ad || box != null && box.hasSeveral() ? 1 : (int) Math.max(1,
                    java.time.Duration.between(finalBegin, finalEnd).toMinutes() / split[0]);
            for (LocalDate day : days) {
                long shift = day.toEpochDay() - startDate[0].toEpochDay();
                for (int i = 0; i < pieces; i++) {
                    EventWriter.Draft d = new EventWriter.Draft();
                    d.title = pieces == 1 ? title : title + " " + (i + 1) + " 號";
                    d.location = locInput.getText().toString().trim();
                    d.description = descInput.getText().toString().trim();
                    d.allDay = ad;
                    d.start = finalBegin.toLocalDateTime().plusDays(shift).plusMinutes((long) i * split[0]);
                    d.end = pieces == 1 ? finalEnd.toLocalDateTime().plusDays(shift) : d.start.plusMinutes(split[0]);
                    d.color = customColorEnabled[0] ? chosenCustomColor[0] : 0;
                    d.reminders.addAll(reminders);
                    d.alarmLead = alarmOn[0] && i == 0 ? alarmLead[0] : -1;
                    d.important = important[0];
                    d.endsOnly = endsOnly[0];
                    d.travel = i == 0 ? travel[0] : null;
                    d.moreProps = targetNotion[0] ? moreProps(activity, links, linksOn, travel[0], amountProp) : null;
                    d.rrule = rrule;
                    int sp = statusSpinner.getSelectedItemPosition();
                    d.status = targetNotion[0] && statusRow.getVisibility() == View.VISIBLE
                            && sp > 0 && sp < statusValues.size() ? statusValues.get(sp) : "";
                    if (copyOf != null) {
                        d.copyOf = copyOf;
                        d.colorKey = customColorEnabled[0] ? chosenColorKey[0] : "";
                        if (!targetNotion[0]) {
                            d.description = copyOf.descriptionFor(d.description);
                        } else if (copiedSrc == null) {
                            d.description = EventShareHelper.toPlainText(d.description);
                        } else {
                            // What was not changed, or not even read yet, comes from the original page itself.
                            boolean same = sameDatabase.test(chosenDest);
                            boolean locEdited = draft.locEdited || userEditedLoc[0];
                            if (!originalRead[0] && !draft.descEdited && !userEditedDesc[0]) d.description = null;
                            if (!locEdited && (same || !originalRead[0])) d.location = null;
                            if (same && d.status.isEmpty() && (sp == baseStatusPos[0]
                                    || statusRow.getVisibility() != View.VISIBLE)) d.status = null;
                        }
                    }
                    drafts.add(d);
                }
            }
            final List<TentativeBox.Slot> moreTimes = box == null || drafts.size() != 1
                    ? Collections.emptyList() : settle ? box.addedToStay() : box.added();
            if (box != null && box.hasTwins(settle)) {
                Toast.makeText(activity, "有兩個時間一樣，請改掉或按 ✕ 刪除其中一個", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!isEdit && !moreTimes.isEmpty()) {
                EventWriter.Draft first = drafts.get(0);
                first.holdGroup = Tentative.newGroup();
                for (TentativeBox.Slot s : moreTimes) drafts.add(first.at(s.start, s.end));
            }
            // Until every time has reached Notion the form stays, or it looks as if they had not been saved.
            final boolean waits = isEdit && box != null && box.isOn()
                    && (!moreTimes.isEmpty() || settle && !box.others(true).isEmpty());
            final int all = moreTimes.size() + (settle ? box.others(true).size() : 0);
            final java.util.function.IntConsumer progress = n -> {
                String how = "儲存中 " + n + "/" + all;
                saveBtn.setText(n + "/" + all);
                box.setProgress(how);
            };
            final Runnable closeForm = () -> Screens.close(activity, dialog);
            final Runnable saved = () -> {
                if (!waits) {
                    closeForm.run();
                    return;
                }
                finishing[0] = true;
                saveBtn.setEnabled(false);
                progress.accept(0);
            };
            /** What else a saved event means for 「暫定」. True when the user was told about it. */
            final java.util.function.BiPredicate<CalendarEvent, TentativeActions.Changes> afterEdit = (now, changes) -> {
                String key = RecentEdits.keyOf(now);
                if (box == null || !box.isOn()) {
                    if (box != null) Tentative.leaveGroup(activity, key);
                    return false;
                }
                TentativeActions.Changes forAll = changes != null ? changes : new TentativeActions.Changes();
                forAll.elsewhere = changes == null;
                forAll.form = drafts.get(0);
                if (!settle) {
                    TentativeActions.share(activity, box.others(), forAll, box.moved(), callbacks);
                    if (changes == null) {
                        closeForm.run();
                        return false;
                    }
                }
                if (!settle && moreTimes.isEmpty()) return false;
                EventWriter.Draft form = drafts.get(0).at(drafts.get(0).start, drafts.get(0).end);
                TargetDestination dest;
                if (moreTimes.isEmpty()) {
                    dest = null; // nothing to add
                } else if (now.isNotion()) {
                    NotionManager.NotionSource src = NotionManager.exactSource(activity, now.sourceKey);
                    dest = src == null ? null : new TargetDestination(activity, src, false);
                    form.copyOf = EventCopy.ofNotion(activity, now.notionPageId);
                    form.location = null; // the page has it all by now
                    form.description = null;
                    form.status = null;
                    form.moreProps = moreProps(activity, links, false, travel[0], null);
                } else {
                    dest = chosenDest(destinations, forAll.calendarId > 0L ? forAll.calendarId
                            : sysMeta == null ? -1L : sysMeta.calendarId);
                    form.copyOf = EventCopy.ofSystem(activity, existingEvent, sysMeta, shownDesc);
                    form.description = form.copyOf.descriptionFor(form.description);
                    form.colorKey = customColorEnabled[0] ? chosenColorKey[0] : "";
                }
                NotionManager.NotionEditableSchema schema = now.isNotion() ? activeNotionSchema[0] : null;
                if (settle) {
                    TentativeActions.Choice choice = new TentativeActions.Choice();
                    String name = Tentative.strip(marked);
                    if (box.keepsOpen()) {
                        choice.open = new TentativeActions.Kept(now, marked,
                                heldReminders == null ? Collections.emptyList() : reminders);
                    }
                    choice.openKey = key;
                    choice.others = box.others(true);
                    choice.gone = box.others(false);
                    if (!box.keepsOpen()) choice.gone.add(now);
                    choice.times = box.moved();
                    choice.changes = forAll;
                    choice.newName = name.equals(Tentative.strip(baseTitle[0])) ? null : name;
                    form.title = name;
                    choice.added = new ArrayList<>();
                    for (TentativeBox.Slot s : moreTimes) choice.added.add(form.at(s.start, s.end));
                    choice.dest = dest;
                    choice.schema = schema;
                    TentativeActions.settleAll(activity, choice, progress, closeForm, callbacks);
                    return true;
                }
                TentativeActions.addTimes(activity, key, box.others(), moreTimes, form, dest, schema, progress,
                        closeForm, callbacks);
                callbacks.onEventsMutated();
                return true;
            };
            if (!isEdit && chosenDest != null && (repeats || drafts.size() > 1 || copyOf != null)) {
                if (!targetNotion[0] && !CalendarDataRepository.hasWritePermission(activity)) {
                    callbacks.onRequestWritePermission();
                    return;
                }
                final Runnable create = () -> {
                    if (!saveBtn.isEnabled()) return; // already on its way
                    saveBtn.setEnabled(false);
                    if (copyOf != null) {
                        copyOf.left.clear();
                        saveBtn.setText("複製中…");
                    }
                    EventWriter.createAll(activity, chosenDest, drafts, activeNotionSchema[0],
                            n -> saveBtn.setText(drafts.size() == 1 ? "儲存中…" : n + "/" + drafts.size()),
                            (created, error) -> {
                                if (created == 0) {
                                    saveBtn.setEnabled(true);
                                    saveBtn.setText("儲存");
                                    showError(activity, copyOf != null ? "沒有複製成功" : "沒有新增", error);
                                    return;
                                }
                                closeForm.run();
                                callbacks.onEventsMutated();
                                if (!error.isEmpty()) {
                                    showError(activity, "只新增了 " + created + " 筆", "還有 "
                                            + (drafts.size() - created) + " 筆沒有新增。\n\n原因：" + error);
                                } else if (copyOf != null && !copyOf.left.isEmpty()) {
                                    showError(activity, "已複製，但有些東西帶不過去", "・"
                                            + String.join("\n・", new ArrayList<>(copyOf.left))
                                            + "\n\n其他內容都已經複製好了。");
                                } else {
                                    Toast.makeText(activity, !moreTimes.isEmpty()
                                            ? "✅ 已新增 " + created + " 個暫定時間"
                                            : drafts.size() > 1 ? "✅ 已新增 " + created + " 筆"
                                            : copyOf == null ? "✅ 已新增重複活動" : "✅ 已完整複製",
                                            Toast.LENGTH_SHORT).show();
                                }
                            });
                };
                if (copyOf == null || copyOf.guests.isEmpty() || targetNotion[0]
                        || !String.valueOf(chosenDest.sysCal.accountType).contains("google")) {
                    create.run();
                    return;
                }
                // Others hear of it only when that is wanted.
                new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                        .setTitle("要邀請原本的 " + copyOf.guests.size() + " 位來賓嗎？")
                        .setMessage("「一起邀請」：複製的活動也有同樣的來賓，Google 可能會寄邀請信給他們。\n\n"
                                + "「不邀請」：只複製內容，沒有人會收到通知。")
                        .setPositiveButton("一起邀請", (d, w) -> {
                            copyOf.invite = true;
                            create.run();
                        })
                        .setNegativeButton("不邀請", (d, w) -> {
                            copyOf.invite = false;
                            create.run();
                        })
                        .setNeutralButton("取消", null)
                        .show();
                return;
            }

            if (targetNotion[0]) {
                // A Google event switched to a Notion database: create the page first, and remove the
                // original only once Notion has confirmed it.
                final boolean movingToNotion = editingSystem;
                if (movingToNotion && !CalendarDataRepository.hasWritePermission(activity)) {
                    callbacks.onRequestWritePermission();
                    return;
                }
                int sp = statusSpinner.getSelectedItemPosition();
                // When editing, the status was already saved the moment it was picked.
                final String chosenStatus = !editingNotion && statusRow.getVisibility() == View.VISIBLE
                        && sp > 0 && sp < statusValues.size() ? statusValues.get(sp) : "";
                String noteText = descInput.getText().toString().trim();
                final String locText = locInput.getText().toString().trim();
                if (movingToNotion) noteText = EventShareHelper.toPlainText(noteText);
                final NotionManager.NotionAddress addressVal = editingNotion && address[0] != null
                        && !locText.equals(baseLoc[0]) ? address[0].withText(locText) : null;
                if (addressVal != null && !addressKnown[0]) {
                    showError(activity, "還沒讀到原本的地址",
                            "現在儲存可能會蓋掉 Notion 原有的地址。請先關閉，重新同步後再編輯。");
                    return;
                }
                if (editingNotion && !noteKnown[0] && !noteText.isEmpty()
                        && (activeNotionSchema[0] == null
                        || !TextUtils.isEmpty(activeNotionSchema[0].notePropName))) {
                    showError(activity, "還沒讀到原本的備註",
                            "現在儲存會蓋掉 Notion 原有的備註。請先清空備註欄再儲存，或關閉後重新同步再編輯。");
                    return;
                }
                // Untouched notes are left out, so saving never overwrites what is in Notion.
                final String noteVal = editingNotion && noteText.equals(baseDesc[0]) ? null : noteText;
                // Only what was changed is written; the rest of the page stays as it is in Notion.
                final String titleVal = editingNotion && title.equals(baseTitle[0]) ? null : title;
                final boolean dateChanged = !editingNotion || ad != baseAllDay[0]
                        || !startDate[0].equals(baseStartDate[0]) || !endDate[0].equals(baseEndDate[0])
                        || !ad && (!startTime[0].equals(baseStartTime[0]) || !endTime[0].equals(baseEndTime[0]));
                final boolean writePage = titleVal != null || dateChanged || noteVal != null
                        || addressVal != null || amountProp != null;
                final CalendarEvent now = new CalendarEvent();
                now.title = title;
                now.allDay = ad;
                now.startEpochDay = startDate[0].toEpochDay();
                now.sourceKey = editingNotion ? existingEvent.sourceKey
                        : chosenDest != null && chosenDest.notionSrc != null ? chosenDest.notionSrc.sourceKey : "";
                now.notionPageId = editingNotion ? existingEvent.notionPageId : "";
                final String group = movingToNotion
                        ? Tentative.groupOf(activity, RecentEdits.keyOf(existingEvent)) : "";
                final TentativeActions.Changes changes = !editingNotion ? null : new TentativeActions.Changes();
                if (changes != null) {
                    changes.title = titleVal;
                    changes.description = noteVal;
                    changes.sourceKey = existingEvent.sourceKey;
                    changes.schema = activeNotionSchema[0];
                    changes.address = addressVal;
                    changes.columns = amountProp;
                }
                NotionManager.MutationCallback mutCb = new NotionManager.MutationCallback() {
                    @Override
                    public void onSuccess() {
                        if (editingNotion && !TextUtils.isEmpty(existingEvent.notionPageId)) {
                            if (userTouchedReminders[0]) {
                                AppPrefs.setCustomNotionReminders(activity, existingEvent.notionPageId, reminders);
                            }
                            saveEventAlarm(activity, existingEvent, null, alarmOn[0], alarmLead[0]);
                            ImportantEvents.set(activity, RecentEdits.keyOf(existingEvent), important[0], false);
                            EndsOnly.set(activity, RecentEdits.keyOf(existingEvent), endsOnly[0], false);
                            if (travel[0] != baseTravel) {
                                TravelTime.set(activity, RecentEdits.keyOf(existingEvent), travel[0], locText);
                                if (travel[0].travel > 0 && !links.travelProp().isEmpty()
                                        && Features.on(activity, Features.TRAVEL_NOTION)) {
                                    changes.travelColumn = links.travelProp();
                                    NotionLinks.saveTravel(activity, existingEvent.sourceKey,
                                            existingEvent.notionPageId, links.travelProp(), travel[0].travel, why -> {
                                                showError(activity, "車程沒有存到 Notion",
                                                        why + "\n\n這支手機的車程時間已經設定好了。");
                                            });
                                }
                            }
                            RecentEdits.add(activity, "修改", title, startDate[0], RecentEdits.keyOf(existingEvent));
                            if (customColorEnabled[0]) {
                                AppPrefs.setCustomNotionEventColor(
                                        activity, existingEvent.notionPageId, chosenCustomColor[0]);
                            } else {
                                AppPrefs.clearCustomNotionEventColor(activity, existingEvent.notionPageId);
                            }
                        }
                        boolean originalRemoved = true;
                        if (movingToNotion) {
                            originalRemoved = CalendarDataRepository.deleteSystemEvent(
                                    activity, existingEvent.eventId);
                            if (originalRemoved) EventAlarmManager.clear(activity, existingEvent);
                        }
                        CalendarWidgetProvider.updateAll(activity);
                        EventReminderManager.scheduleAsync(activity);
                        saved.run();
                        if (isEdit && originalRemoved && !now.notionPageId.isEmpty() && afterEdit.test(now, changes)) {
                            return;
                        }
                        closeForm.run();
                        if (originalRemoved) {
                            Toast.makeText(activity, movingToNotion ? "✅ 已搬到 Notion"
                                            : !editingNotion ? "✅ 已新增至 Notion"
                                            : writePage ? "✅ 已儲存並同步回 Notion"
                                            : statusSave[0] == STATUS_SAVING ? "狀態還在存到 Notion，好了會通知你"
                                            : "✅ 已儲存",
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            showError(activity, "原本的 Google 行程還在",
                                    "已經在 Notion 建立好了，但刪不掉原本的 Google 行程，請手動刪除。");
                        }
                        callbacks.onEventsMutated();
                    }

                    @Override
                    public void onCreatedPage(String pageId) {
                        if (!TextUtils.isEmpty(pageId)) {
                            if (userTouchedReminders[0] || movingToNotion) {
                                AppPrefs.setCustomNotionReminders(activity, pageId, reminders);
                            }
                            String key = EventAlarmManager.notionKey(pageId);
                            now.notionPageId = pageId;
                            Tentative.join(activity, key, group);
                            EventAlarmManager.set(activity, key, alarmOn[0], false);
                            EventAlarmManager.setLead(activity, key, alarmOn[0] ? alarmLead[0] : 0);
                            ImportantEvents.set(activity, key, important[0], false);
                            EndsOnly.set(activity, key, endsOnly[0], false);
                            TravelTime.set(activity, key, travel[0], locText);
                            if (movingToNotion) {
                                Attachments.move(activity, Attachments.keyOf(existingEvent, sysMeta), key);
                            }
                            RecentEdits.add(activity, movingToNotion ? "修改" : "新增", title, startDate[0], key);
                            if (customColorEnabled[0]) {
                                AppPrefs.setCustomNotionEventColor(activity, pageId, chosenCustomColor[0]);
                            }
                        }
                        onSuccess();
                    }

                    @Override
                    public void onError(String message) {
                        saveBtn.setEnabled(true);
                        saveBtn.setText("儲存");
                        showError(activity, "寫入 Notion 失敗", message);
                    }
                };
                if (!writePage) {
                    mutCb.onSuccess(); // reminder, alarm and color live on the phone; the status is already saved
                    return;
                }
                final Runnable writeToNotion = () -> {
                    if (!saveBtn.isEnabled()) return; // already on its way
                    saveBtn.setEnabled(false);
                    saveBtn.setText("同步中…");
                    if (editingNotion) {
                        NotionManager.updateNotionEventAsync(activity, existingEvent.sourceKey,
                                existingEvent.notionPageId, activeNotionSchema[0], titleVal, ad,
                                dateChanged ? startDate[0] : null, endDate[0],
                                finalBegin, finalEnd, chosenStatus, noteVal, addressVal, amountProp, mutCb);
                    } else if (chosenDest != null && chosenDest.notionSrc != null) {
                        NotionManager.createNotionEventAsync(activity, chosenDest.notionSrc.sourceKey,
                                activeNotionSchema[0], title, ad, startDate[0], endDate[0],
                                finalBegin, finalEnd, chosenStatus, noteVal, locText,
                                moreProps(activity, links, linksOn, travel[0], amountProp), null, mutCb);
                    }
                };
                if (!movingToNotion) {
                    writeToNotion.run();
                    return;
                }
                new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                        .setTitle("搬到 Notion")
                        .setMessage("會先在 Notion 建立「" + title + "」，成功後再從 Google 日曆刪除原本的行程。"
                                + (locText.isEmpty() ? "" : activeNotionSchema[0] == null
                                ? "\n\n地點也會一起搬到 Notion。" : address[0] != null && address[0].takes(locText)
                                ? "\n\n地點會寫進 Notion 的「" + address[0].prop + "」欄位。"
                                : "\n\n地點會寫進 Notion 備註。")
                                + "\n\n如果這個行程有邀請其他人，他們的行程也會一起取消。")
                        .setPositiveButton("搬移", (d, w) -> writeToNotion.run())
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }

            // ---- Google / system calendar
            if (!CalendarDataRepository.hasWritePermission(activity)) {
                callbacks.onRequestWritePermission();
                return;
            }
            final String locVal = locInput.getText().toString().trim();
            final String typedDesc = descInput.getText().toString().trim();
            // Untouched text goes back as it came, formatting included.
            final String descVal = isEdit && typedDesc.equals(shownDesc) ? existingEvent.description : typedDesc;
            // A repeat may begin later than the day shown: the next chosen weekday, or after a holiday.
            final long later = days.get(0).toEpochDay() - startDate[0].toEpochDay();
            final long beginMs = finalBegin.plusDays(later).toInstant().toEpochMilli();
            final long endMs = finalEnd.plusDays(later).toInstant().toEpochMilli();
            final CalendarDataRepository.EventColorSelection colorSel = customColorEnabled[0]
                    ? CalendarDataRepository.EventColorSelection.custom(chosenColorKey[0], chosenCustomColor[0])
                    : CalendarDataRepository.EventColorSelection.calendarDefault();

            if (!isEdit) {
                if (chosenDest == null || chosenDest.sysCal == null) {
                    Intent insert = new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                            .putExtra(CalendarContract.Events.TITLE, title)
                            .putExtra(CalendarContract.Events.EVENT_LOCATION, locVal)
                            .putExtra(CalendarContract.Events.DESCRIPTION, descVal)
                            .putExtra(CalendarContract.Events.ALL_DAY, ad)
                            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMs)
                            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs);
                    dialog.dismiss();
                    try {
                        activity.startActivity(insert);
                    } catch (ActivityNotFoundException ignored) {
                    }
                    return;
                }
                long newId = CalendarDataRepository.insertSystemEvent(activity, chosenDest.sysCal.id,
                        title, locVal, descVal, ad, startDate[0], endDate[0], beginMs, endMs, colorSel);
                if (newId >= 0) {
                    String key = EventAlarmManager.systemKey(newId);
                    if (Tentative.holdsReminders(activity, title, false)) {
                        Tentative.hold(activity, key, reminders);
                    } else if (!reminders.isEmpty()) {
                        CalendarDataRepository.saveEventReminders(activity, newId, reminders);
                    }
                    EventAlarmManager.set(activity, key, alarmOn[0], false);
                    EventAlarmManager.setLead(activity, key, alarmOn[0] ? alarmLead[0] : 0);
                    ImportantEvents.set(activity, key, important[0], false);
                    EndsOnly.set(activity, key, endsOnly[0], false);
                    TravelTime.set(activity, key, travel[0], locVal);
                    RecentEdits.add(activity, "新增", title, startDate[0], key);
                    EventReminderManager.scheduleAsync(activity);
                    dialog.dismiss();
                    Toast.makeText(activity, "✅ 已新增，正在上傳到日曆雲端…", Toast.LENGTH_SHORT).show();
                    callbacks.onEventsMutated();
                } else {
                    Toast.makeText(activity, "新增失敗，請確認日曆寫入權限", Toast.LENGTH_SHORT).show();
                }
                return;
            }

            final long targetCalId = (chosenDest != null && chosenDest.sysCal != null)
                    ? chosenDest.sysCal.id : (sysMeta != null ? sysMeta.calendarId : -1L);
            final boolean remindersChanged = !new HashSet<>(reminders)
                    .equals(new HashSet<>(originalReminders));

            final boolean hold = Tentative.holdsReminders(activity, title, isRecurring || repeats);
            java.util.function.IntConsumer doUpdate = scope -> {
                if (!dialog.isShowing()) return; // asked twice, answered twice
                String oldKey = RecentEdits.keyOf(existingEvent);
                // Before the mark goes, or they would be given back as they were.
                if (!hold && heldReminders != null) Tentative.hold(activity, oldKey, Collections.emptyList());
                long resultId = CalendarDataRepository.updateSystemEvent(activity, sysMeta, scope,
                        targetCalId, existingEvent.beginMillis, existingEvent.allDay,
                        title, locVal, descVal, ad, startDate[0].plusDays(later), endDate[0].plusDays(later),
                        beginMs, endMs, colorSel);
                if (resultId >= 0) {
                    boolean newRow = resultId != existingEvent.eventId;
                    if (hold) {
                        Tentative.holdRows(activity, resultId, reminders);
                    } else if (remindersChanged || heldReminders != null || (newRow && !reminders.isEmpty())) {
                        CalendarDataRepository.saveEventReminders(activity, resultId, reminders);
                    }
                    String key = EventAlarmManager.systemKey(resultId);
                    EventAlarmManager.set(activity, key, alarmOn[0], isRecurring);
                    EventAlarmManager.setLead(activity, key, alarmOn[0] ? alarmLead[0] : 0);
                    ImportantEvents.set(activity, key, important[0], isRecurring);
                    EndsOnly.set(activity, key, endsOnly[0], isRecurring);
                    if (newRow || travel[0] != baseTravel) TravelTime.set(activity, key, travel[0], locVal);
                    Attachments.follow(activity, existingEvent, sysMeta, scope, resultId,
                            startDate[0].plusDays(later).toEpochDay() - existingEvent.startEpochDay);
                    RecentEdits.add(activity, "修改", title, startDate[0], key);
                    if (newRow && scope == CalendarDataRepository.EDIT_SCOPE_ALL) {
                        // Opened from a changed occurrence: "all events" covers that one as well.
                        saveEventAlarm(activity, existingEvent, sysMeta, alarmOn[0], alarmLead[0]);
                        ImportantEvents.set(activity, RecentEdits.keyOf(existingEvent), important[0], true);
                        EndsOnly.set(activity, RecentEdits.keyOf(existingEvent), endsOnly[0], true);
                        TravelTime.set(activity, RecentEdits.keyOf(existingEvent), travel[0], locVal);
                    }
                    if (repeats) {
                        EventWriter.Draft first = drafts.get(0);
                        if (!rrule.isEmpty() && !CalendarDataRepository.makeRecurring(activity, resultId, targetCalId,
                                rrule, ad, first.start.toLocalDate(), first.end.toLocalDate(),
                                first.start.atZone(zone).toInstant().toEpochMilli(),
                                first.end.atZone(zone).toInstant().toEpochMilli())) {
                            showWriteError(activity, "沒有改成重複活動", "其他修改已經儲存。");
                        }
                        if (copies && drafts.size() > 1 && chosenDest(destinations, targetCalId) != null) {
                            EventWriter.createAll(activity, chosenDest(destinations, targetCalId),
                                    drafts.subList(1, drafts.size()), null, n -> {
                                    }, (created, error) -> {
                                        callbacks.onEventsMutated();
                                        if (!error.isEmpty()) {
                                            showError(activity, "只新增了 " + created + " 筆重複的行程", error);
                                        }
                                    });
                        }
                    }
                    EventReminderManager.scheduleAsync(activity);
                    saved.run();
                    CalendarEvent now = new CalendarEvent();
                    now.eventId = resultId;
                    now.title = title;
                    now.allDay = ad;
                    now.startEpochDay = startDate[0].plusDays(later).toEpochDay();
                    TentativeActions.Changes changes = new TentativeActions.Changes();
                    changes.title = title.equals(baseTitle[0]) ? null : title;
                    changes.location = locVal.equals(baseLoc[0]) ? null : locVal;
                    changes.description = typedDesc.equals(shownDesc) ? null : typedDesc;
                    changes.calendarId = sysMeta != null && targetCalId > 0L && targetCalId != sysMeta.calendarId
                            ? targetCalId : 0L;
                    if (changes.calendarId > 0L || customColorEnabled[0] != baseCustomColor[0] || customColorEnabled[0]
                            && (chosenCustomColor[0] != baseColorVal[0] || !Objects.equals(chosenColorKey[0], baseColorKey[0]))) {
                        changes.color = colorSel;
                    }
                    if (afterEdit.test(now, isRecurring || repeats ? null : changes)) return;
                    dialog.dismiss();
                    Toast.makeText(activity, "✅ 已儲存，正在上傳到日曆雲端…", Toast.LENGTH_SHORT).show();
                    callbacks.onEventsMutated();
                } else {
                    if (!hold && heldReminders != null) Tentative.hold(activity, oldKey, heldReminders);
                    showWriteError(activity, "更新失敗", "行程沒有被修改。");
                }
            };

            if (isRecurring) {
                promptRecurringScope(activity, "儲存重複活動", "儲存", doUpdate);
            } else {
                doUpdate.accept(CalendarDataRepository.EDIT_SCOPE_SINGLE);
            }
        };

        // ---- Looks for clashes first; nothing is asked when neither the time nor the place changed
        final Runnable performSave = () -> {
            List<TentativeBox.Slot> candidates = box == null ? Collections.emptyList() : box.newTimes(settling[0]);
            boolean openGoes = settling[0] && box != null && !box.keepsOpen();
            boolean moved = !candidates.isEmpty() || !openGoes && (!isEdit
                    || repeat[0].freq != Repeat.NONE || allDay[0] != baseAllDay[0]
                    || !startDate[0].equals(baseStartDate[0]) || !endDate[0].equals(baseEndDate[0])
                    || !startTime[0].equals(baseStartTime[0]) || !endTime[0].equals(baseEndTime[0])
                    || !locInput.getText().toString().trim().equals(baseLoc[0]));
            if (readOnly || allDay[0] || !moved || titleInput.getText().toString().trim().isEmpty()) {
                saveNow.run();
                return;
            }
            java.time.LocalDateTime from = startDate[0].atTime(startTime[0]);
            java.time.LocalDateTime to = endDate[0].atTime(endTime[0]);
            if (!to.isAfter(from)) to = from.plusHours(1);
            List<Conflicts.Slot> slots = new ArrayList<>();
            List<LocalDate> days = !canRepeat || repeat[0].freq == Repeat.NONE
                    ? Collections.singletonList(startDate[0])
                    : repeat[0].skipDaysOff ? repeat[0].copyDates(startDate[0]) : repeat[0].dates(startDate[0], 12);
            for (LocalDate day : openGoes ? Collections.<LocalDate>emptyList() : days) {
                long shift = day.toEpochDay() - startDate[0].toEpochDay();
                if (shift > 370) break;
                CalendarEvent planned = new CalendarEvent();
                planned.beginMillis = from.plusDays(shift).atZone(zone).toInstant().toEpochMilli();
                planned.endMillis = to.plusDays(shift).atZone(zone).toInstant().toEpochMilli();
                planned.endsOnly = endsOnly[0] && Features.on(activity, Features.ENDS_ONLY);
                for (long[] part : EndsOnly.parts(planned)) slots.add(new Conflicts.Slot(part[0], part[1]));
            }
            for (TentativeBox.Slot s : candidates) {
                CalendarEvent planned = new CalendarEvent();
                planned.beginMillis = s.start.atZone(zone).toInstant().toEpochMilli();
                planned.endMillis = s.end.atZone(zone).toInstant().toEpochMilli();
                planned.endsOnly = endsOnly[0] && Features.on(activity, Features.ENDS_ONLY);
                for (long[] part : EndsOnly.parts(planned)) slots.add(new Conflicts.Slot(part[0], part[1]));
            }
            Conflicts.askThen(activity, Conflicts.find(activity, slots,
                    locInput.getText().toString(), isEdit ? existingEvent : null), saveNow);
        };
        performSaveRef[0] = performSave;
        saveBtn.setOnClickListener(v -> {
            settling[0] = false;
            if (box == null || !box.ticksChanged() || box.staying() == 0) {
                performSave.run();
                return;
            }
            // Saving alone keeps every candidate as it is, which is not what the ticks look like.
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("要一起確定嗎？")
                    .setMessage("你勾選了 " + box.staying() + " 個時間。只按「儲存」的話，它們還是暫定行程。")
                    .setPositiveButton(box.settleLabel(), (d, w) -> {
                        settling[0] = true;
                        performSave.run();
                    })
                    .setNegativeButton("先存著，還是暫定", (d, w) -> performSave.run())
                    .show();
        });

        refreshTime.run();
        applyTargetMode.run();

        // Capture initial form state after initial UI population
        baseTitle[0] = fullTitle.get();
        baseLoc[0] = locInput.getText().toString().trim();
        baseDesc[0] = descInput.getText().toString().trim();
        baseAllDay[0] = allDay[0];
        baseStartDate[0] = startDate[0];
        baseEndDate[0] = endDate[0];
        baseStartTime[0] = startTime[0];
        baseEndTime[0] = endTime[0];
        baseDestPos[0] = showDestSpinner ? Math.max(0, destSpinner.getSelectedItemPosition()) : 0;
        baseCustomColor[0] = customColorEnabled[0];
        baseColorVal[0] = customColorEnabled[0] ? chosenCustomColor[0] : 0;
        baseColorKey[0] = chosenColorKey[0] != null ? chosenColorKey[0] : "";
        baseReminders.clear();
        baseReminders.addAll(reminders);

        final java.util.function.BooleanSupplier hasUnsavedChanges = () -> {
            if (readOnly) return false;
            if (isCopyDraft) return true;
            if (!Objects.equals(fullTitle.get(), baseTitle[0])) return true;
            if (box != null && (!box.newTimes(false).isEmpty() || box.ticksChanged())) return true;
            if (!Objects.equals(locInput.getText().toString().trim(), baseLoc[0])) return true;
            if (!Objects.equals(descInput.getText().toString().trim(), baseDesc[0])) return true;
            if (canWriteAmount.getAsBoolean()
                    && !amountInput.getText().toString().trim().equals(baseAmount[0])) return true;
            if (allDay[0] != baseAllDay[0]) return true;
            if (!Objects.equals(startDate[0], baseStartDate[0])) return true;
            if (!Objects.equals(endDate[0], baseEndDate[0])) return true;
            if (!allDay[0] && (!Objects.equals(startTime[0], baseStartTime[0])
                    || !Objects.equals(endTime[0], baseEndTime[0]))) {
                return true;
            }
            if (showDestSpinner && Math.max(0, destSpinner.getSelectedItemPosition()) != baseDestPos[0]) {
                return true;
            }
            if (!editingNotion && statusRow.getVisibility() == View.VISIBLE
                    && statusSpinner.getSelectedItemPosition() != baseStatusPos[0]) {
                return true;
            }
            if (customColorEnabled[0] != baseCustomColor[0]) return true;
            if (customColorEnabled[0]) {
                String curKey = chosenColorKey[0] != null ? chosenColorKey[0] : "";
                if (chosenCustomColor[0] != baseColorVal[0] || !Objects.equals(curKey, baseColorKey[0])) {
                    return true;
                }
            }
            if (alarmOn[0] != baseAlarmOn[0]) return true;
            if (alarmOn[0] && alarmLead[0] != baseAlarmLead) return true;
            if (endsOnly[0] != baseEndsOnly) return true;
            if (important[0] != baseImportant || repeat[0].freq != Repeat.NONE) return true;
            if (travel[0] != baseTravel || !editingNotion && links.changed()) return true;
            return !new HashSet<>(reminders).equals(baseReminders);
        };

        final boolean[] confirmShowing = {false};
        attemptCloseRef[0] = () -> {
            if (finishing[0] || !hasUnsavedChanges.getAsBoolean()) {
                dialog.dismiss();
                return;
            }
            if (confirmShowing[0]) return;
            confirmShowing[0] = true;
            AlertDialog confirm = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle(copiesEvent ? "尚未儲存複製的行程" : isCopyDraft ? "尚未儲存新行程" : "尚未儲存變更")
                    .setMessage(isCopyDraft && !copiesEvent
                            ? "這筆從其他 App 分享來的行程還沒儲存，是否要儲存？"
                            : isCopyDraft
                            ? "您剛複製了此行程但尚未儲存，是否要儲存？"
                            : "偵測到您已修改內容但尚未儲存，是否要儲存變更？")
                    .setPositiveButton("儲存", (d, w) -> saveBtn.performClick())
                    .setNegativeButton("不要儲存", (d, w) -> dialog.dismiss())
                    .setNeutralButton("繼續編輯", null)
                    .create();
            confirm.setOnDismissListener(d -> confirmShowing[0] = false);
            confirm.show();
        };

        closeBtn.setOnClickListener(v -> attemptCloseRef[0].run());
        delayChip.setOnClickListener(v -> {
            if (hasUnsavedChanges.getAsBoolean()) {
                Toast.makeText(activity, "請先儲存這筆的修改，再延後後面的行程", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            DelayRestDialog.show(activity, existingEvent, palette, callbacks);
        });
        attachSwipeToDismiss(handleArea, card, dialog, hasUnsavedChanges, () -> attemptCloseRef[0].run());
        attachSwipeToDismiss(topBar, card, dialog, hasUnsavedChanges, () -> attemptCloseRef[0].run());

        // Left Google / Notion source button jumps straight to original event in Google Calendar or Notion
        if (canOpenExternal) {
            sourceChip.setOnClickListener(v -> {
                if (!hasUnsavedChanges.getAsBoolean()) {
                    dialog.dismiss();
                }
                openExternal(activity, existingEvent);
            });
        }

        if (!isEdit && !isCopyDraft) {
            titleInput.requestFocus();
        }

        dialog.setContentView(card);
        dialog.show();
        if (Build.VERSION.SDK_INT >= 33) {
            dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> attemptCloseRef[0].run());
        }
        Window w = dialog.getWindow();
        if (w != null) {
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Math.round(dm.widthPixels * 0.96f), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.y = dp(activity, 10);
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | ((isEdit || isCopyDraft) ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    : WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE));
            w.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }

    // =====================================================================================
    // 2b) Status menu: pick a status and it is written to Notion at once
    // =====================================================================================

    private static final int STATUS_IDLE = 0;
    private static final int STATUS_SAVING = 1;
    private static final int STATUS_SAVED = 2;

    private static final String[] STAGE_NAMES = {"", "待辦（To-do）", "進行中（In progress）", "完成（Complete）"};

    /**
     * @param openEvent opens the event itself; adds a button for it (null = no button)
     * @param repaint   run whenever {@code ev} changed: after picking, and again if saving failed
     * @param onClosed  run when nothing is left on screen: cancelled, saved, or the error was closed
     */
    static void showStatusMenu(Activity activity, CalendarEvent ev, AppTheme.Palette palette,
                               Runnable openEvent, Runnable repaint, Callbacks callbacks, Runnable onClosed) {
        final Runnable closed = onClosed != null ? onClosed : () -> {
        };
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(activity, 12), dp(activity, 4), dp(activity, 12), dp(activity, 4));
        TextView message = new TextView(activity);
        message.setText("正在讀取狀態選項…");
        message.setTextSize(14f);
        message.setTextColor(palette.textSecondary);
        message.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        list.addView(message);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(ev.title)
                .setView(scroll)
                .setNegativeButton("取消", null);
        if (openEvent != null) builder.setNeutralButton("開啟行程", (d, w) -> openEvent.run());
        AlertDialog dialog = builder.create();
        final boolean[] picked = {false};
        dialog.setOnDismissListener(d -> {
            if (!picked[0]) closed.run();
        });
        dialog.show();

        NotionManager.fetchStatusFieldAsync(activity, ev.sourceKey, ev.notionPageId,
                new NotionManager.StatusFieldCallback() {
            @Override
            public void onReady(NotionManager.StatusField field) {
                if (!dialog.isShowing()) return;
                message.setText("Notion 欄位：" + field.propName);
                for (int stage : new int[]{StatusStage.TODO, StatusStage.IN_PROGRESS,
                        StatusStage.COMPLETE, StatusStage.NONE}) {
                    boolean first = true;
                    for (NotionManager.StatusOption option : field.options) {
                        if (option.stage != stage) continue;
                        if (first && stage != StatusStage.NONE) {
                            TextView header = new TextView(activity);
                            header.setText(StatusStage.prefix(" " + STAGE_NAMES[stage], stage));
                            header.setTextSize(13f);
                            header.setTextColor(palette.textSecondary);
                            header.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 2));
                            list.addView(header);
                        }
                        first = false;
                        boolean current = option.name.equals(ev.statusLabel);
                        list.addView(makeStatusOptionRow(activity, palette, option, current, () -> {
                            picked[0] = !current;
                            dialog.dismiss();
                            if (!current) {
                                saveStatus(activity, ev, field, option, repaint, callbacks, closed);
                            }
                        }));
                    }
                }
            }

            @Override
            public void onError(String error) {
                message.setText(error);
            }
        });
    }

    private static View makeStatusOptionRow(Activity activity, AppTheme.Palette palette,
                                            NotionManager.StatusOption option, boolean current, Runnable onPick) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(activity, 46));
        row.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        TextView pill = new TextView(activity);
        pill.setText(option.name);
        pill.setTextSize(15f);
        pill.setTextColor(palette.textPrimary);
        pill.setPadding(dp(activity, 12), dp(activity, 5), dp(activity, 12), dp(activity, 5));
        pill.setBackground(roundedBg(palette.isMonochrome ? palette.chipBg
                : notionOptionColor(option.color, palette.isDark), dp(activity, 14)));
        LinearLayout pillBox = new LinearLayout(activity);
        pillBox.addView(pill);
        row.addView(pillBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (current) {
            TextView check = new TextView(activity);
            check.setText("✓");
            check.setTextSize(18f);
            check.setTextColor(palette.selectedStroke);
            check.setContentDescription("目前狀態");
            row.addView(check);
        }
        applyRipple(row, false);
        row.setOnClickListener(v -> onPick.run());
        return row;
    }

    /** Background of a Notion option tag, in Notion's own light and dark colors. */
    static int notionOptionColor(String name, boolean dark) {
        switch (name) {
            case "brown":
                return dark ? 0xFF603B2C : 0xFFEEE0DA;
            case "orange":
                return dark ? 0xFF854C1D : 0xFFFADEC9;
            case "yellow":
                return dark ? 0xFF89632A : 0xFFFDECC8;
            case "green":
                return dark ? 0xFF2B593F : 0xFFDBEDDB;
            case "blue":
                return dark ? 0xFF28456C : 0xFFD3E5EF;
            case "purple":
                return dark ? 0xFF492F64 : 0xFFE8DEEE;
            case "pink":
                return dark ? 0xFF69314C : 0xFFF5E0E9;
            case "red":
                return dark ? 0xFF6E3630 : 0xFFFFE2DD;
            default:
                return dark ? 0xFF5A5A5A : 0xFFE3E2E0;
        }
    }

    /** Shows the new status right away and puts the old one back if Notion does not accept it. */
    private static void saveStatus(Activity activity, CalendarEvent ev, NotionManager.StatusField field,
                                   NotionManager.StatusOption option, Runnable repaint,
                                   Callbacks callbacks, Runnable closed) {
        final Context app = activity.getApplicationContext();
        final String oldLabel = ev.statusLabel;
        final int oldStage = ev.statusStage;
        ev.statusLabel = option.name;
        ev.statusStage = option.stage;
        repaint.run();
        NotionManager.updateStatusAsync(activity, ev.sourceKey, ev.notionPageId, field, option.name,
                new NotionManager.MutationCallback() {
                    @Override
                    public void onSuccess() {
                        EventReminderManager.scheduleAsync(app);
                        Toast.makeText(app, "✅ 狀態已改為「" + option.name + "」", Toast.LENGTH_SHORT).show();
                        if (callbacks != null) callbacks.onEventsMutated();
                        closed.run();
                    }

                    @Override
                    public void onError(String message) {
                        if (option.name.equals(ev.statusLabel)) { // not changed again in the meantime
                            ev.statusLabel = oldLabel;
                            ev.statusStage = oldStage;
                            repaint.run();
                        }
                        if (Screens.isGone(activity)) {
                            Toast.makeText(app, "狀態沒有改成功：" + message, Toast.LENGTH_LONG).show();
                            closed.run();
                            return;
                        }
                        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                                .setTitle("狀態沒有改成功")
                                .setMessage(message)
                                .setPositiveButton("好", null)
                                .setOnDismissListener(d -> closed.run())
                                .show();
                    }
                });
    }

    // =====================================================================================
    // 3) Long-Press Drag-to-Reschedule Persistence (Google single/recurring + Notion)
    // =====================================================================================

    public static void handleEventDragged(
            Activity activity,
            CalendarEvent ev,
            boolean allDay,
            LocalDate newStartDate,
            LocalDate newEndDate,
            long newBeginMillis,
            long newEndMillis,
            AppTheme.Palette palette,
            Callbacks callbacks) {
        if (ev == null) return;
        final ZoneId zone = ZoneId.systemDefault();

        if (ev.isNotion()) {
            if (TextUtils.isEmpty(ev.notionPageId)) {
                Toast.makeText(activity, "🔒 此 Notion 項目缺少頁面 ID，無法直接拖曳修改", Toast.LENGTH_SHORT).show();
                callbacks.onEventsMutated();
                return;
            }
            moveNotionEvent(activity, ev, allDay, newStartDate, newEndDate, newBeginMillis, newEndMillis,
                    new NotionManager.MutationCallback() {
                        @Override
                        public void onSuccess() {
                            EventReminderManager.scheduleAsync(activity);
                            Toast.makeText(activity, "✅ 已拖曳調整時間並同步至 Notion", Toast.LENGTH_SHORT).show();
                            callbacks.onEventsMutated();
                        }

                        @Override
                        public void onError(String message) {
                            showError(activity, "拖曳同步 Notion 失敗", message);
                            callbacks.onEventsMutated();
                        }
                    });
            return;
        }

        if (!CalendarDataRepository.hasWritePermission(activity)) {
            callbacks.onRequestWritePermission();
            return;
        }
        final CalendarDataRepository.SystemEventMeta sysMeta =
                CalendarDataRepository.inspectSystemEvent(activity, ev.eventId);
        if (sysMeta == null || !sysMeta.writable) {
            Toast.makeText(activity,
                    "🔒「" + ev.calendarName + "」為唯讀日曆，無法拖曳修改時間",
                    Toast.LENGTH_SHORT).show();
            callbacks.onEventsMutated();
            return;
        }

        java.util.function.IntConsumer applyMove = scope -> {
            long resId = moveSystemEvent(activity, ev, sysMeta, scope,
                    allDay, newStartDate, newEndDate, newBeginMillis, newEndMillis);
            if (resId >= 0) {
                EventReminderManager.scheduleAsync(activity);
                String summary;
                if (allDay) {
                    summary = String.format(Locale.TAIWAN, "✅ 已移至 %d/%d 全天",
                            newStartDate.getMonthValue(), newStartDate.getDayOfMonth());
                } else {
                    LocalTime sLt = Instant.ofEpochMilli(newBeginMillis).atZone(zone).toLocalTime();
                    LocalTime eLt = Instant.ofEpochMilli(newEndMillis).atZone(zone).toLocalTime();
                    long days = newEndDate.toEpochDay() - newStartDate.toEpochDay();
                    String endDay = days <= 0 ? "" : days == 1 ? "隔天 "
                            : newEndDate.getMonthValue() + "/" + newEndDate.getDayOfMonth() + " ";
                    summary = String.format(Locale.TAIWAN, "✅ 已移至 %d/%d %02d:%02d–%s%02d:%02d",
                            newStartDate.getMonthValue(), newStartDate.getDayOfMonth(),
                            sLt.getHour(), sLt.getMinute(), endDay, eLt.getHour(), eLt.getMinute());
                }
                Toast.makeText(activity, summary, Toast.LENGTH_SHORT).show();
                callbacks.onEventsMutated();
            } else {
                showWriteError(activity, "移動失敗", "行程沒有被移動。");
                callbacks.onEventsMutated();
            }
        };

        if (sysMeta.recurring) {
            promptRecurringScope(activity, "移動重複活動時間", "儲存", applyMove);
        } else {
            applyMove.accept(CalendarDataRepository.EDIT_SCOPE_SINGLE);
        }
    }

    private static String endsOnlyHint(java.time.LocalDateTime from, java.time.LocalDateTime to) {
        if (!to.isAfter(from.plusHours(2))) return "超過 2 小時的行程才有差別：只顯示開頭和結尾各 1 小時";
        java.time.format.DateTimeFormatter hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        return "只顯示 " + hm.format(from) + "–" + hm.format(from.plusHours(1)) + " 和 "
                + hm.format(to.minusHours(1)) + "–" + hm.format(to) + "，中間不顯示，也當成空檔";
    }

    /** Changes only the time of a Google event; returns the id of the row that now holds it, or -1. */
    static long moveSystemEvent(Activity activity, CalendarEvent ev,
            CalendarDataRepository.SystemEventMeta sysMeta, int scope, boolean allDay,
            LocalDate newStartDate, LocalDate newEndDate, long newBeginMillis, long newEndMillis) {
        return changeSystemEvent(activity, ev, sysMeta, scope, ev.title, ev.location,
                allDay, newStartDate, newEndDate, newBeginMillis, newEndMillis);
    }

    /** Changes the name, the place and the time; everything else about the event stays as it is. */
    static long changeSystemEvent(Activity activity, CalendarEvent ev,
            CalendarDataRepository.SystemEventMeta sysMeta, int scope, String title, String location, boolean allDay,
            LocalDate newStartDate, LocalDate newEndDate, long newBeginMillis, long newEndMillis) {
        CalendarDataRepository.EventColorSelection colorSel = sysMeta.hasCustomColor
                ? CalendarDataRepository.EventColorSelection.custom(
                sysMeta.eventColorKey, sysMeta.eventColor != 0 ? sysMeta.eventColor : ev.ownColor())
                : CalendarDataRepository.EventColorSelection.calendarDefault();
        boolean alarmWasOn = EventAlarmManager.isOn(activity, ev, sysMeta);
        int alarmLead = EventAlarmManager.lead(activity, ev, sysMeta);
        boolean wasImportant = ImportantEvents.isOn(activity, ev, sysMeta);
        boolean wasEndsOnly = EndsOnly.isOn(activity, ev, sysMeta);
        TravelTime travel = TravelTime.of(activity, ev, sysMeta);
        List<Integer> existingRems = CalendarDataRepository.loadEventReminders(activity, ev.eventId);
        long resId = CalendarDataRepository.updateSystemEvent(
                activity, sysMeta, scope, sysMeta.calendarId,
                ev.beginMillis, ev.allDay,
                title, location, ev.description,
                allDay, newStartDate, newEndDate, newBeginMillis, newEndMillis, colorSel);
        if (resId >= 0 && resId != ev.eventId) {
            if (!existingRems.isEmpty()) {
                CalendarDataRepository.saveEventReminders(activity, resId, existingRems);
            }
            String key = EventAlarmManager.systemKey(resId);
            EventAlarmManager.set(activity, key, alarmWasOn, true);
            EventAlarmManager.setLead(activity, key, alarmWasOn ? alarmLead : 0);
            ImportantEvents.set(activity, key, wasImportant, true);
            EndsOnly.set(activity, key, wasEndsOnly, true);
            TravelTime.set(activity, key, travel, location);
        }
        if (resId >= 0) {
            RecentEdits.add(activity, "修改", title, newStartDate, EventAlarmManager.systemKey(resId));
        }
        return resId;
    }

    /** Changes only the date of a Notion page. */
    static void moveNotionEvent(Activity activity, CalendarEvent ev, boolean allDay,
            LocalDate newStartDate, LocalDate newEndDate, long newBeginMillis, long newEndMillis,
            NotionManager.MutationCallback callback) {
        ZoneId zone = ZoneId.systemDefault();
        NotionManager.fetchEditableSchemaAsync(activity, ev.sourceKey, null, new NotionManager.SchemaCallback() {
            @Override
            public void onReady(NotionManager.NotionEditableSchema schema) {
                if (!schema.dateEditable) {
                    callback.onError("這個 Notion 日期來自公式或關聯欄位，不能從這裡改時間。");
                    return;
                }
                ZonedDateTime bZdt = allDay
                        ? newStartDate.atStartOfDay(zone) : Instant.ofEpochMilli(newBeginMillis).atZone(zone);
                ZonedDateTime eZdt = allDay
                        ? newEndDate.atStartOfDay(zone) : Instant.ofEpochMilli(newEndMillis).atZone(zone);
                NotionManager.updateNotionEventAsync(activity, ev.sourceKey, ev.notionPageId,
                        schema, null, allDay, newStartDate, newEndDate, bZdt, eZdt, "", null, null, null,
                        callback);
            }

            @Override
            public void onError(String message) {
                callback.onError("讀取 Notion 欄位失敗：" + message);
            }
        });
    }

    // ---------------------------- Sheet helpers ----------------------------

    /** Google Calendar's 3-way prompt for recurring events. */
    private static void promptRecurringScope(
            Activity activity, String title, String positive, java.util.function.IntConsumer onChosen) {
        promptRecurringScope(activity, title, positive, 0, onChosen);
    }

    /** @param first which of the three is chosen to begin with */
    static void promptRecurringScope(Activity activity, String title, String positive, int first,
            java.util.function.IntConsumer onChosen) {
        final String[] items = {
                "只修改這一次活動",
                "這個和後續活動（包含這件事情跟後面全部）",
                "所有活動"
        };
        if (positive.equals("刪除")) {
            items[0] = "只刪除這一次活動";
            items[1] = "這個和後續活動";
            items[2] = "所有活動（整個重複系列）";
        }
        final int[] chosen = {first};
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(title)
                .setSingleChoiceItems(items, first, (d, which) -> chosen[0] = which)
                .setPositiveButton(positive, (d, w) -> {
                    int scope = chosen[0] == 0 ? CalendarDataRepository.EDIT_SCOPE_SINGLE
                            : (chosen[0] == 1 ? CalendarDataRepository.EDIT_SCOPE_THIS_AND_FOLLOWING
                            : CalendarDataRepository.EDIT_SCOPE_ALL);
                    onChosen.accept(scope);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @SuppressWarnings("unchecked")
    private static <T> java.util.function.Consumer<T>[] newConsumerRef() {
        return new java.util.function.Consumer[1];
    }

    private static TargetDestination chosenDest(List<TargetDestination> destinations, long calendarId) {
        for (TargetDestination td : destinations) {
            if (!td.isNotion && td.sysCal.id == calendarId) return td;
        }
        return null;
    }

    /** Google keeps at most 5 reminders, none more than 4 weeks ahead. */
    private static final int GOOGLE_MAX_REMINDERS = 5;
    private static final int GOOGLE_MAX_REMINDER = 40_320;
    private static final int NOTION_MAX_REMINDER = 60 * 1440;
    private static final int[] DEADLINE_SET = {40_320, 20_160, 10_080, 4_320, 1_440};

    private static void pickReminder(Activity activity, AppTheme.Palette palette, boolean notion,
                                     List<Integer> reminders, Runnable onChanged) {
        final int[] opts = {0, 5, 10, 15, 30, 60, 120, 1440, 2880, 10080};
        String[] labels = new String[opts.length + 2];
        for (int i = 0; i < opts.length; i++) labels[i] = formatReminder(opts[i]);
        labels[opts.length] = "自訂時間…";
        labels[opts.length + 1] = "期限組合：28、14、7、3、1 天之前";
        java.util.function.IntConsumer add = minutes -> {
            if (!reminders.contains(minutes) && !notion && reminders.size() >= GOOGLE_MAX_REMINDERS) {
                showError(activity, "Google 最多 5 個提醒", "請先按 ✕ 刪掉一個，再新增。");
                return;
            }
            if (!reminders.contains(minutes)) reminders.add(minutes);
            onChanged.run();
        };
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("新增提醒")
                .setItems(labels, (d, which) -> {
                    if (which < opts.length) {
                        add.accept(opts[which]);
                    } else if (which == opts.length) {
                        askMinutes(activity, palette, "多久以前提醒", new int[]{1, 60, 1440, 10080},
                                notion ? NOTION_MAX_REMINDER : GOOGLE_MAX_REMINDER, add);
                    } else {
                        // Replaces the others: Google has no room for more than these five.
                        reminders.clear();
                        for (int m : DEADLINE_SET) reminders.add(m);
                        onChanged.run();
                    }
                })
                .show();
    }

    static void pickAlarmLead(Activity activity, AppTheme.Palette palette, int current,
                              java.util.function.IntConsumer onPicked) {
        final int[] opts = {0, 10, 30, 60, 90, 120};
        String[] labels = new String[opts.length + 1];
        int checked = opts.length;
        for (int i = 0; i < opts.length; i++) {
            labels[i] = EventAlarmManager.leadLabel(opts[i]);
            if (opts[i] == current) checked = i;
        }
        labels[opts.length] = checked == opts.length
                ? "自訂（" + EventAlarmManager.leadLabel(current) + "）…" : "自訂…";
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("鬧鐘什麼時候響")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    if (which < opts.length) {
                        onPicked.accept(opts[which]);
                    } else {
                        askMinutes(activity, palette, "開始前多久響", new int[]{1, 60},
                                EventAlarmManager.MAX_LEAD_MINUTES, onPicked);
                    }
                })
                .show();
    }

    /** Asks for a number and a unit; {@code units} holds the minutes in each unit offered. */
    private static void askMinutes(Activity activity, AppTheme.Palette palette, String title, int[] units, int max,
                                   java.util.function.IntConsumer onPicked) {
        EditText number = new EditText(activity);
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        number.setHint("數字");
        number.setTextSize(20f);
        number.setTextColor(palette.textPrimary);
        number.setHintTextColor(palette.textSecondary);
        final int[] unit = {units.length > 2 ? 2 : units.length - 1};
        List<String> names = new ArrayList<>();
        for (int u : units) names.add(u == 1 ? "分鐘" : u == 60 ? "小時" : u == 1440 ? "天" : "週");
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 22), dp(activity, 8), dp(activity, 22), dp(activity, 4));
        box.addView(number);
        box.addView(FlowRow.choices(activity, palette, names, i -> i == unit[0], i -> unit[0] = i),
                RepeatDialog.margins(activity, 8));
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(title)
                .setView(box)
                .setPositiveButton("好", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            long minutes;
            try {
                minutes = Long.parseLong(number.getText().toString().trim()) * units[unit[0]];
            } catch (NumberFormatException e) {
                number.setError("請輸入數字");
                return;
            }
            if (minutes > max) {
                number.setError("最多 " + (max >= 1440 * 2 ? max / 1440 + " 天" : max / 60 + " 小時"));
                return;
            }
            dialog.dismiss();
            onPicked.accept((int) minutes);
        });
    }

    private static void saveEventAlarm(Activity activity, CalendarEvent ev,
                                       CalendarDataRepository.SystemEventMeta meta, boolean on, int lead) {
        String key = !TextUtils.isEmpty(ev.notionPageId)
                ? EventAlarmManager.notionKey(ev.notionPageId)
                : EventAlarmManager.systemKey(ev.eventId);
        EventAlarmManager.set(activity, key, on, meta != null && meta.recurring);
        EventAlarmManager.setLead(activity, key, on ? lead : 0);
    }

    /** Links, amount and travel time to write together with a new Notion page; null when there are none. */
    private static org.json.JSONObject moreProps(Activity activity, NotionLinksRow links, boolean linksOn,
                                                 TravelTime travel, org.json.JSONObject amountProp) {
        org.json.JSONObject picked = linksOn ? links.picked() : null;
        if (amountProp != null) {
            try {
                if (picked == null) picked = new org.json.JSONObject();
                NotionManager.putAll(picked, amountProp);
            } catch (org.json.JSONException ignored) {
            }
        }
        if (travel == null || travel.travel <= 0 || links.travelProp().isEmpty()
                || !Features.on(activity, Features.TRAVEL_NOTION)) return picked;
        try {
            return (picked == null ? new org.json.JSONObject() : picked).put(links.travelProp(),
                    new org.json.JSONObject().put("number", travel.travel));
        } catch (org.json.JSONException e) {
            return picked;
        }
    }

    private static TextView addAction(Activity activity, AppTheme.Palette palette, LinearLayout row,
                                      String label, Runnable run) {
        TextView chip = makeChipButton(activity, label, palette.textPrimary, palette.chipBg, 13.5f);
        chip.setPadding(dp(activity, 13), 0, dp(activity, 13), 0);
        chip.setMaxWidth(dp(activity, 230));
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 40));
        lp.setMarginEnd(dp(activity, 8));
        row.addView(chip, lp);
        return chip;
    }

    private static void deleteSystemWithUndo(Activity activity, CalendarEvent ev, boolean recurring, int scope,
            Callbacks callbacks, java.util.function.BooleanSupplier delete) {
        UndoDelete.Target target = new UndoDelete.Target(ev, recurring, scope);
        UndoDelete.start(activity, ev.title, target, callbacks::onEventsMutated, () -> {
            boolean ok = delete.getAsBoolean();
            UndoDelete.settled(target);
            if (ok) afterSystemDelete(activity, ev, recurring, scope);
            EventReminderManager.scheduleAsync(activity);
            callbacks.onEventsMutated();
            if (!ok) showWriteError(activity, "刪除失敗", "行程沒有被刪除。");
        });
    }

    /** Drops what this app had kept for an event that is gone. */
    static void afterSystemDelete(Context context, CalendarEvent ev, boolean recurring, int scope) {
        if (!recurring) EventAlarmManager.clear(context, ev);
        else if (scope == CalendarDataRepository.EDIT_SCOPE_ALL) Attachments.removeAll(context, RecentEdits.keyOf(ev));
    }

    static void afterNotionDelete(Context context, CalendarEvent ev) {
        AppPrefs.clearCustomNotionEventColor(context, ev.notionPageId);
        EventAlarmManager.clear(context, ev);
    }

    private static void trashNotionWithUndo(Activity activity, CalendarEvent ev, Callbacks callbacks) {
        UndoDelete.Target target = new UndoDelete.Target(ev, false, CalendarDataRepository.EDIT_SCOPE_ALL);
        UndoDelete.start(activity, ev.title, target, callbacks::onEventsMutated,
                () -> NotionManager.trashNotionEventAsync(activity, ev.notionPageId,
                        new NotionManager.MutationCallback() {
                            @Override
                            public void onSuccess() {
                                UndoDelete.settled(target);
                                afterNotionDelete(activity, ev);
                                EventReminderManager.scheduleAsync(activity);
                                callbacks.onEventsMutated();
                            }

                            @Override
                            public void onError(String message) {
                                UndoDelete.settled(target);
                                callbacks.onEventsMutated();
                                showError(activity, "刪除失敗", message);
                            }
                        }));
    }

    private static void afterSystemDelete(Activity activity, Dialog dialog, Callbacks callbacks, boolean ok) {
        if (ok) {
            EventReminderManager.scheduleAsync(activity);
            dialog.dismiss();
            Toast.makeText(activity, "✅ 已刪除並啟動秒速雲端同步", Toast.LENGTH_SHORT).show();
            callbacks.onEventsMutated();
        } else {
            showWriteError(activity, "刪除失敗", "行程沒有被刪除。");
        }
    }

    private static void openExternal(Activity activity, CalendarEvent ev) {
        if (ev == null) return;
        try {
            if (ev.isNotion()) {
                String url = ev.notionUrl;
                if (TextUtils.isEmpty(url) && !TextUtils.isEmpty(ev.notionPageId)) {
                    url = "https://www.notion.so/" + ev.notionPageId.replace("-", "");
                }
                if (!TextUtils.isEmpty(url)) {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                }
            } else if (ev.eventId >= 0L) {
                Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, ev.eventId);
                Intent googleIntent = new Intent(Intent.ACTION_VIEW, uri)
                        .setPackage("com.google.android.calendar")
                        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.beginMillis)
                        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.endMillis);
                if (googleIntent.resolveActivity(activity.getPackageManager()) != null) {
                    activity.startActivity(googleIntent);
                } else {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, uri)
                            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.beginMillis)
                            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.endMillis));
                }
            }
        } catch (ActivityNotFoundException ignored) {
        }
    }

    /** Lets the user pick the color of one calendar or Notion source; stored in this app only. */
    static void showCalendarColorPicker(Activity activity, AppTheme.Palette palette,
            ReorderableCalendarList.CalendarRow row, Runnable onChanged) {
        final boolean system = row.sysCal != null;
        final boolean overridden = system && AppPrefs.hasCalendarColor(activity, row.sysCal.id);
        ColorPicker.show(activity, palette, "「" + row.title + "」的顏色",
                overridden || !system ? row.rawColor : 0, system, color -> {
                    if (!system) NotionManager.setSourceColor(activity, row.key, color);
                    else if (color == 0) AppPrefs.clearCalendarColor(activity, row.sysCal.id);
                    else AppPrefs.setCalendarColor(activity, row.sysCal.id, color);
                    onChanged.run();
                });
    }

    static void showNotionGroupColorPicker(Activity activity, AppTheme.Palette palette,
            String groupKey, String groupTitle,
            List<ReorderableCalendarList.CalendarRow> groupRows, Runnable onChanged) {
        ColorPicker.show(activity, palette, "整組「" + groupTitle + "」的顏色",
                groupRows.isEmpty() ? 0 : groupRows.get(0).rawColor, false, color -> {
                    List<NotionManager.NotionSource> srcs = new ArrayList<>(groupRows.size());
                    for (ReorderableCalendarList.CalendarRow r : groupRows) {
                        if (r.notionSrc != null) srcs.add(r.notionSrc);
                    }
                    NotionManager.setDatabaseGroupColor(activity, groupKey, srcs, color);
                    onChanged.run();
                });
    }

    /** Left half = calendar color, right half = the event's own color. */
    private static Drawable twoToneSwatch(int calendarColor, int ownColor, int sizePx, int radiusPx) {
        GradientDrawable right = roundedBg(ownColor, radiusPx);
        GradientDrawable left = roundedBg(calendarColor, 0);
        left.setCornerRadii(new float[]{radiusPx, radiusPx, 0, 0, 0, 0, radiusPx, radiusPx});
        LayerDrawable both = new LayerDrawable(new Drawable[]{right, left});
        both.setLayerInset(1, 0, 0, sizePx / 2, 0);
        return both;
    }

    /** Writable calendars + Notion databases for new events, ordered by the user's 日曆排序. */
    static List<TargetDestination> loadCreateDestinations(Activity activity) {
        List<TargetDestination> out = new ArrayList<>();
        for (CalendarDataRepository.SystemCalendarItem c : CalendarDataRepository.loadSystemCalendars(activity)) {
            if (c.writable) out.add(new TargetDestination(c));
        }
        List<NotionManager.NotionSource> writableNotion = NotionManager.getWritableNotionSources(activity);
        Map<String, Integer> dbPropCounts = new HashMap<>();
        for (NotionManager.NotionSource ns : writableNotion) {
            dbPropCounts.merge(ns.databaseGroupKey(), 1, Integer::sum);
        }
        for (NotionManager.NotionSource ns : writableNotion) {
            boolean multiProps = dbPropCounts.getOrDefault(ns.databaseGroupKey(), 1) > 1;
            out.add(new TargetDestination(activity, ns, multiProps));
        }
        sortDestinations(activity, out);
        return out;
    }

    /**
     * A copy goes where the original is. The list has one entry for all views of a database, and none for a view
     * whose dates are worked out by Notion, so the original's own view takes its place there.
     */
    private static void useOwnSource(
            Activity activity, List<TargetDestination> destinations, NotionManager.NotionSource src) {
        int at = -1;
        boolean moreDates = false;
        for (int i = 0; i < destinations.size(); i++) {
            TargetDestination td = destinations.get(i);
            if (!td.isNotion || !td.notionSrc.dataSourceId.equals(src.dataSourceId)) continue;
            if (Objects.equals(td.notionSrc.datePropName, src.datePropName)) at = i;
            else moreDates = true;
        }
        TargetDestination own = new TargetDestination(activity, src, moreDates);
        if (at >= 0) destinations.set(at, own);
        else destinations.add(0, own);
    }

    private static void sortDestinations(Activity activity, List<TargetDestination> destinations) {
        if (destinations.size() < 2) return;
        Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(activity);
        Set<String> hiddenSet = (activity instanceof MainActivity)
                ? ((MainActivity) activity).getActiveHiddenCalendars()
                : AppPrefs.getAppHiddenCalendars(activity);
        List<TargetDestination> origCopy = new ArrayList<>(destinations);
        destinations.sort((a, b) -> {
            boolean visA = a.synced && !hiddenSet.contains(a.orderKey);
            boolean visB = b.synced && !hiddenSet.contains(b.orderKey);
            Integer ra = rankMap.get(a.orderKey);
            if (ra == null && !TextUtils.isEmpty(a.groupOrderKey)) ra = rankMap.get(a.groupOrderKey);
            Integer rb = rankMap.get(b.orderKey);
            if (rb == null && !TextUtils.isEmpty(b.groupOrderKey)) rb = rankMap.get(b.groupOrderKey);
            if (ra != null && rb != null && !ra.equals(rb)) return Integer.compare(ra, rb);
            if (ra != null && rb == null) return -1;
            if (ra == null && rb != null) return 1;
            if (visA != visB) return visA ? -1 : 1;
            return Integer.compare(origCopy.indexOf(a), origCopy.indexOf(b));
        });
    }

    /** Drops calendars removed from the list; never leaves the user without any destination. */
    static void removeUnlistedDestinations(
            Context context, List<TargetDestination> destinations, String keepKey) {
        Set<String> unlisted = AppPrefs.getUnlistedCalendars(context);
        if (unlisted.isEmpty()) return;
        // One Notion destination stands for every view of that database + date column.
        Set<String> listedNotion = new HashSet<>();
        NotionManager.CachedWorkspace ws = NotionManager.loadCache(context);
        if (ws != null) {
            for (NotionManager.NotionSource src : ws.sources) {
                if (!unlisted.contains(src.sourceKey)) {
                    listedNotion.add(src.dataSourceId + "|" + src.datePropName);
                }
            }
        }
        List<TargetDestination> kept = new ArrayList<>();
        for (TargetDestination td : destinations) {
            if (td.orderKey.equals(keepKey) || !unlisted.contains(td.orderKey)
                    || (td.isNotion && listedNotion.contains(
                            td.notionSrc.dataSourceId + "|" + td.notionSrc.datePropName))) {
                kept.add(td);
            }
        }
        if (!kept.isEmpty()) {
            destinations.clear();
            destinations.addAll(kept);
        }
    }

    static int indexOfDestination(List<TargetDestination> destinations, String key) {
        if (TextUtils.isEmpty(key)) return -1;
        for (int i = 0; i < destinations.size(); i++) {
            if (key.equals(destinations.get(i).orderKey)) return i;
        }
        return -1;
    }

    private static void showShareDialog(Activity activity, AppTheme.Palette palette,
            EventShareHelper.Snapshot snap, boolean notion, String originLink, ZoneId zone) {
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 4));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int n = snap.tentative ? EventShareHelper.effectiveCandidates(snap, originLink).size() : 1;
        String dialogTitle = !snap.tentative ? "分享行程"
                : n > 1 ? "分享暫定行程（共 " + n + " 個候選時間）" : "分享暫定行程";
        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(dialogTitle)
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();

        if (snap.tentative) {
            LinearLayout preview = new LinearLayout(activity);
            preview.setOrientation(LinearLayout.VERTICAL);
            preview.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
            preview.setBackground(roundedBg(AppTheme.blend(palette.selectedStroke,
                    palette.chipBg, palette.isDark ? 0.18f : 0.10f), dp(activity, 12)));
            TextView head = new TextView(activity);
            head.setText(n > 1
                    ? "已自動統整全部 " + n + " 個暫定時間（依時間排序）："
                    : "暫定時間（待確認）：");
            head.setTextSize(12.5f);
            head.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            head.setTextColor(palette.isMonochrome ? palette.textPrimary : palette.selectedStroke);
            preview.addView(head);
            TextView times = new TextView(activity);
            times.setText(EventShareHelper.buildCandidatePreviewLines(snap, zone));
            times.setTextSize(13.5f);
            times.setTextColor(palette.textPrimary);
            times.setLineSpacing(dp(activity, 2), 1.0f);
            times.setPadding(0, dp(activity, 4), 0, 0);
            preview.addView(times);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.setMargins(dp(activity, 4), 0, dp(activity, 4), dp(activity, 6));
            list.addView(preview, pLp);

            addShareRow(activity, palette, dialog, list, LineIconView.HOLD,
                    "快速詢問確認（聊天室推薦）",
                    n > 1 ? "附詢問語＋編號列出全部 " + n + " 個暫定時間，方便對方直接回覆號碼"
                            : "附詢問語＋暫定時間，方便傳訊息請對方回覆確認",
                    snap, EventShareHelper.buildConfirmRequestText(snap, zone));
            addShareRow(activity, palette, dialog, list, LineIconView.NOTE,
                    "純文字（完整資訊）",
                    n > 1 ? "統整標題、全部 " + n + " 個暫定時間、地點與說明"
                            : "標題、暫定時間、地點與說明，適合貼到群組或信件",
                    snap, EventShareHelper.buildPlainText(snap));
            if (!TextUtils.isEmpty(EventShareHelper.toPlainText(snap.description))) {
                addShareRow(activity, palette, dialog, list, LineIconView.NOTE,
                        "純文字，不含備註",
                        n > 1 ? "統整標題、全部 " + n + " 個暫定時間與地點，隱藏內部備註"
                                : "只有標題、暫定時間與地點，內部備註不會給出去",
                        snap, EventShareHelper.buildPlainText(snap, false, true));
            }
            addShareRow(activity, palette, dialog, list, LineIconView.CLOCK,
                    "精簡清單",
                    n > 1 ? "只有標題與全部 " + n + " 個暫定時間清單，最簡潔"
                            : "只有標題與暫定時間，最簡潔",
                    snap, EventShareHelper.buildPlainText(snap, false, false));
            addShareRow(activity, palette, dialog, list, LineIconView.CALENDAR,
                    "「加入行事曆」連結",
                    n > 1 ? "統整全部 " + n + " 個暫定時間，每個時段皆附一鍵加入 Google 日曆連結"
                            : "任何人都能打開，一鍵把此暫定時間加進 Google 日曆",
                    snap, EventShareHelper.buildAddToCalendarShareText(snap, zone));
            if (EventShareHelper.hasAnyOriginLink(snap, originLink)) {
                addShareRow(activity, palette, dialog, list, LineIconView.LINK,
                        notion ? "Notion 原始頁面連結" : "Google 原始活動連結",
                        notion ? (n > 1 ? "統整各暫定時間與對應的 Notion 頁面連結（需頁面權限）"
                                : "附上暫定時間與 Notion 原始頁面連結（需頁面權限）")
                                : (n > 1 ? "統整各暫定時間與對應的 Google 活動連結（需檢視權限）"
                                : "附上暫定時間與 Google 原始活動連結（需檢視權限）"),
                        snap, EventShareHelper.buildOriginLinksShareText(snap, originLink, notion));
            }
        } else {
            addShareRow(activity, palette, dialog, list, LineIconView.CALENDAR, "「加入行事曆」連結",
                    "任何人都能打開，一鍵加進自己的 Google 日曆",
                    snap, EventShareHelper.buildAddToCalendarLink(snap, zone));
            if (!TextUtils.isEmpty(originLink)) {
                addShareRow(activity, palette, dialog, list, LineIconView.LINK,
                        notion ? "Notion 原始頁面連結" : "Google 原始活動連結",
                        notion ? "對方需要有這個 Notion 頁面的權限" : "對方需要有這個日曆的檢視權限",
                        snap, originLink);
            }
            addShareRow(activity, palette, dialog, list, LineIconView.NOTE, "純文字",
                    "標題、時間、地點與說明，適合貼到聊天室",
                    snap, EventShareHelper.buildPlainText(snap));
            if (!TextUtils.isEmpty(EventShareHelper.toPlainText(snap.description))) {
                addShareRow(activity, palette, dialog, list, LineIconView.NOTE, "純文字，不含備註",
                        "只有標題、時間、地點，內部備註不會給出去",
                        snap, EventShareHelper.buildPlainText(snap, false, true));
            }
            addShareRow(activity, palette, dialog, list, LineIconView.CLOCK, "精簡版",
                    "只有標題和時間，適合給家人看",
                    snap, EventShareHelper.buildPlainText(snap, false, false));
        }
        dialog.show();
    }

    private static void addShareRow(Activity activity, AppTheme.Palette palette, Dialog dialog,
            LinearLayout list, int icon, String title, String subtitle,
            EventShareHelper.Snapshot snap, String text) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(activity, 4), dp(activity, 10), dp(activity, 4), dp(activity, 10));
        applyRipple(row, false);
        row.addView(new LineIconView(activity, icon, palette.textPrimary),
                new LinearLayout.LayoutParams(dp(activity, 42), dp(activity, 42)));

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(activity);
        titleTv.setText(title);
        titleTv.setTextSize(15.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setTextColor(palette.textPrimary);
        col.addView(titleTv);
        TextView subTv = new TextView(activity);
        subTv.setText(subtitle);
        subTv.setTextSize(12.5f);
        subTv.setTextColor(palette.textSecondary);
        col.addView(subTv);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.setMarginStart(dp(activity, 6));
        row.addView(col, colLp);

        View copyIcon = new LineIconView(activity, LineIconView.COPY, palette.textSecondary);
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 38));
        copyLp.setMarginStart(dp(activity, 4));
        copyIcon.setLayoutParams(copyLp);
        applyRipple(copyIcon, true);
        copyIcon.setContentDescription("直接複製「" + title + "」");
        copyIcon.setTooltipText("直接複製文字");
        copyIcon.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(EventShareHelper.displayTitle(snap), text));
                Toast.makeText(activity, "📋 已複製「" + title + "」", Toast.LENGTH_SHORT).show();
            }
            dialog.dismiss();
        });
        row.addView(copyIcon);

        row.setOnClickListener(v -> {
            dialog.dismiss();
            activity.startActivity(EventShareHelper.buildShareIntent(
                    EventShareHelper.displayTitle(snap), text));
        });
        list.addView(row);
    }

    /** On a screen that is closed by now, it is said at the bottom of the phone instead. */
    static void showError(Activity activity, String title, String message) {
        if (Screens.isGone(activity)) {
            Toast.makeText(activity.getApplicationContext(), title + "：" + message, Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("好", null)
                .show();
    }

    /** Says what the phone's calendar storage answered, so a failure can be traced. */
    static void showWriteError(Activity activity, String title, String message) {
        String why = CalendarDataRepository.lastWriteError();
        showError(activity, title, message + "\n\n原因："
                + (why.isEmpty() ? "手機的日曆沒有接受這次變更，也沒有說明原因" : why)
                + "\nApp 版本：v" + AppUpdater.getCurrentVersionName(activity));
    }

    static String formatReminder(int minutes) {
        if (minutes == 0) return "活動開始時";
        if (minutes % 10080 == 0) return (minutes / 10080) + " 週之前";
        if (minutes % 1440 == 0) return (minutes / 1440) + " 天之前";
        if (minutes % 60 == 0) return (minutes / 60) + " 小時之前";
        return minutes + " 分鐘之前";
    }

    private static String formatDuration(long mins) {
        if (mins <= 0) return "";
        long d = mins / 1440;
        long h = (mins % 1440) / 60;
        long m = mins % 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append(" 天 ");
        if (h > 0) sb.append(h).append(" 小時 ");
        if (m > 0) sb.append(m).append(" 分鐘");
        return sb.toString().trim();
    }

    static String formatSheetDate(LocalDate d) {
        String s = String.format(Locale.TAIWAN, "%d月%d日 %s",
                d.getMonthValue(), d.getDayOfMonth(), DOW_NAMES[d.getDayOfWeek().getValue() - 1]);
        if (d.getYear() != LocalDate.now().getYear()) s = d.getYear() + "年" + s;
        return s;
    }

    private static String shortTzName() {
        String n = TimeZone.getDefault().getDisplayName(false, TimeZone.LONG, Locale.TAIWAN);
        return n == null ? "" : n;
    }

    static LinearLayout makeSheetRow(Context ctx, AppTheme.Palette palette, int icon, View content) {
        return makeSheetRowWithIconView(ctx, new LineIconView(ctx, icon, palette.textSecondary), content);
    }

    private static LinearLayout makeSheetRowWithIconView(Context ctx, View iconView, View content) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(0, dp(ctx, 3), 0, dp(ctx, 3));
        boolean isDot = !(iconView instanceof TextView) && !(iconView instanceof LineIconView);
        LinearLayout.LayoutParams iLp = isDot
                ? new LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14))
                : new LinearLayout.LayoutParams(dp(ctx, 44),
                iconView instanceof LineIconView ? dp(ctx, 24) : ViewGroup.LayoutParams.WRAP_CONTENT);
        if (isDot) {
            iLp.setMarginStart(dp(ctx, 15));
            iLp.setMarginEnd(dp(ctx, 15));
        }
        row.addView(iconView, iLp);
        row.addView(content, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private static View makeDivider(Context ctx, AppTheme.Palette palette) {
        View v = new View(ctx);
        v.setBackgroundColor(palette.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1));
        lp.setMargins(dp(ctx, 44), dp(ctx, 6), 0, dp(ctx, 6));
        v.setLayoutParams(lp);
        return v;
    }

    private static TextView makeValueText(Context ctx, AppTheme.Palette palette, float sp) {
        TextView t = new TextView(ctx);
        t.setTextSize(sp);
        t.setTextColor(palette.textPrimary);
        t.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        applyRipple(t, false);
        return t;
    }

    private static EditText makeBorderlessInput(Context ctx, AppTheme.Palette palette, String hint) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setTextSize(15.5f);
        e.setTextColor(palette.textPrimary);
        e.setHintTextColor(palette.textSecondary);
        e.setBackground(null);
        e.setSingleLine(true);
        e.setPadding(0, dp(ctx, 10), 0, dp(ctx, 10));
        return e;
    }

    static TextView makeIconButton(Context ctx, String glyph, int color, float sp) {
        TextView t = new TextView(ctx);
        t.setText(glyph);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 42)));
        t.setMinWidth(dp(ctx, 42));
        t.setMinHeight(dp(ctx, 42));
        applyRipple(t, true);
        return t;
    }

    static TextView makeChipButton(Context ctx, String label, int textColor, int bgColor, float sp) {
        TextView t = new TextView(ctx);
        t.setText(label);
        t.setTextSize(sp);
        t.setTextColor(textColor);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine(true);
        t.setBackground(roundedBg(bgColor, dp(ctx, 10)));
        return t;
    }

    static GradientDrawable roundedBg(int color, int radiusPx) {
        GradientDrawable g = new GradientDrawable();
        FrostedColor.fill(g, color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    private static void configurePaletteSpinner(Activity activity, Spinner spinner, AppTheme.Palette palette) {
        applyRipple(spinner, false);
        spinner.setPadding(0, 0, 0, 0);
        GradientDrawable popupBg = new GradientDrawable();
        popupBg.setColor(palette.cardElevated);
        popupBg.setCornerRadius(dp(activity, 14));
        popupBg.setStroke(dp(activity, 1), palette.gridBorder);
        spinner.setPopupBackgroundDrawable(popupBg);
    }

    private static ArrayAdapter<TargetDestination> makeDestinationSpinnerAdapter(
            Activity activity,
            Spinner spinner,
            List<TargetDestination> items,
            AppTheme.Palette palette) {
        return new ArrayAdapter<TargetDestination>(activity, 0, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TargetDestination td = items.get(position);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(activity, 5), dp(activity, 4), dp(activity, 5));

                TextView tv = new TextView(activity);
                tv.setText(td.collapsedLabel);
                tv.setTextSize(15.5f);
                tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tv.setTextColor(palette.textPrimary);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(tv, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView arrow = new TextView(activity);
                arrow.setText("▾");
                arrow.setTextSize(14f);
                arrow.setTypeface(Typeface.DEFAULT_BOLD);
                arrow.setTextColor(palette.textSecondary);
                arrow.setPadding(dp(activity, 8), 0, dp(activity, 4), 0);
                row.addView(arrow);
                return row;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TargetDestination td = items.get(position);
                boolean selected = (position == spinner.getSelectedItemPosition());

                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11));
                row.setBackgroundColor(selected ? palette.chipBg : palette.cardElevated);

                View dot = new View(activity);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(td.color);
                dotBg.setStroke(dp(activity, 1), palette.divider);
                dot.setBackground(dotBg);
                row.addView(dot, new LinearLayout.LayoutParams(dp(activity, 12), dp(activity, 12)));

                LinearLayout col = new LinearLayout(activity);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                colLp.setMarginStart(dp(activity, 12));

                TextView titleTv = new TextView(activity);
                titleTv.setText(td.dropdownTitle);
                titleTv.setTextSize(14.5f);
                titleTv.setTypeface(selected
                        ? Typeface.DEFAULT_BOLD
                        : Typeface.create("sans-serif-medium", Typeface.NORMAL));
                titleTv.setTextColor(palette.textPrimary);
                titleTv.setMaxLines(2);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(titleTv);

                if (!TextUtils.isEmpty(td.dropdownSubtitle)) {
                    TextView subTv = new TextView(activity);
                    subTv.setText(td.dropdownSubtitle);
                    subTv.setTextSize(12f);
                    subTv.setTextColor(palette.textSecondary);
                    subTv.setMaxLines(1);
                    subTv.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(subTv);
                }
                row.addView(col, colLp);

                TextView checkTv = new TextView(activity);
                checkTv.setText(selected ? "✓" : "");
                checkTv.setTextSize(15f);
                checkTv.setTypeface(Typeface.DEFAULT_BOLD);
                checkTv.setTextColor(palette.textPrimary);
                checkTv.setPadding(dp(activity, 8), 0, 0, 0);
                row.addView(checkTv);
                return row;
            }
        };
    }

    private static ArrayAdapter<CharSequence> makeStringSpinnerAdapter(
            Activity activity,
            Spinner spinner,
            List<? extends CharSequence> items,
            AppTheme.Palette palette) {
        return new ArrayAdapter<CharSequence>(activity, 0, new ArrayList<>(items)) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(activity, 6), dp(activity, 4), dp(activity, 6));

                TextView tv = new TextView(activity);
                tv.setText(items.get(position));
                tv.setTextSize(15f);
                tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tv.setTextColor(palette.textPrimary);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(tv, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView arrow = new TextView(activity);
                arrow.setText("▾");
                arrow.setTextSize(14f);
                arrow.setTypeface(Typeface.DEFAULT_BOLD);
                arrow.setTextColor(palette.textSecondary);
                arrow.setPadding(dp(activity, 8), 0, dp(activity, 4), 0);
                row.addView(arrow);
                return row;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                boolean selected = (position == spinner.getSelectedItemPosition());
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
                row.setBackgroundColor(selected ? palette.chipBg : palette.cardElevated);

                TextView tv = new TextView(activity);
                tv.setText(items.get(position));
                tv.setTextSize(14.5f);
                tv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                tv.setTextColor(palette.textPrimary);
                row.addView(tv, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView checkTv = new TextView(activity);
                checkTv.setText(selected ? "✓" : "");
                checkTv.setTextSize(15f);
                checkTv.setTypeface(Typeface.DEFAULT_BOLD);
                checkTv.setTextColor(palette.textPrimary);
                checkTv.setPadding(dp(activity, 8), 0, 0, 0);
                row.addView(checkTv);
                return row;
            }
        };
    }

    static void applyRipple(View v, boolean borderless) {
        TypedValue tv = new TypedValue();
        if (v.getContext().getTheme().resolveAttribute(borderless
                ? android.R.attr.selectableItemBackgroundBorderless
                : android.R.attr.selectableItemBackground, tv, true)) {
            v.setBackgroundResource(tv.resourceId);
        }
        v.setClickable(true);
        v.setFocusable(true);
    }

    /** Drag the sheet down by its handle / top bar to dismiss (respecting unsaved-change prompt). */
    private static void attachSwipeToDismiss(
            View dragArea,
            View sheet,
            Dialog dialog,
            java.util.function.BooleanSupplier isDirty,
            Runnable onDirtyCloseAttempt) {
        final float[] downY = {0f};
        final boolean[] dragging = {false};
        final float threshold = 110f * dragArea.getResources().getDisplayMetrics().density;
        dragArea.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = e.getRawY();
                    dragging[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = e.getRawY() - downY[0];
                    if (dy > 12f) dragging[0] = true;
                    if (dragging[0]) sheet.setTranslationY(Math.max(0f, dy));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = e.getRawY() - downY[0];
                    if (dragging[0] && dy > threshold) {
                        if (isDirty != null && isDirty.getAsBoolean()) {
                            sheet.animate().translationY(0f).setDuration(150)
                                    .withEndAction(() -> {
                                        if (onDirtyCloseAttempt != null) onDirtyCloseAttempt.run();
                                    }).start();
                        } else {
                            sheet.animate().translationY(sheet.getHeight()).setDuration(160)
                                    .withEndAction(dialog::dismiss).start();
                        }
                    } else {
                        sheet.animate().translationY(0f).setDuration(160).start();
                    }
                    return true;
                }
                default:
                    return false;
            }
        });
    }

    /** Custom Dialog intercepting Back gestures and outside backdrop taps when edits are unsaved. */
    private static final class GuardedSheetDialog extends Dialog {
        Runnable onCloseAttempt;

        GuardedSheetDialog(Context context) {
            super(context);
        }

        @Override
        public void onBackPressed() {
            if (onCloseAttempt != null) {
                onCloseAttempt.run();
            } else {
                super.onBackPressed();
            }
        }

        @Override
        public void cancel() {
            if (onCloseAttempt != null) {
                onCloseAttempt.run();
            } else {
                super.cancel();
            }
        }
    }

    private static final class MaxHeightLinearLayout extends LinearLayout {
        int maxHeightPx = Integer.MAX_VALUE;

        MaxHeightLinearLayout(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int size = MeasureSpec.getSize(heightMeasureSpec);
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int cap = (mode == MeasureSpec.UNSPECIFIED) ? maxHeightPx : Math.min(size, maxHeightPx);
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
        }
    }

    static final class SimpleWatcher implements TextWatcher {
        private final Runnable onChange;

        SimpleWatcher(Runnable onChange) {
            this.onChange = onChange;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            onChange.run();
        }

        @Override
        public void afterTextChanged(Editable s) {
        }
    }

    public static void showSearchDialog(
            Activity activity,
            Set<String> hiddenCalendars,
            AppTheme.Palette palette,
            Callbacks callbacks) {

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 18), dp(activity, 12));
        root.setBackground(roundedBg(palette.cardElevated, dp(activity, 24)));

        TextView title = new TextView(activity);
        title.setText("搜尋行程（Google ＋ Notion）");
        title.setTextSize(21f);
        title.setTypeface(AppTheme.titleTypeface());
        title.setTextColor(palette.textPrimary);
        root.addView(title);

        EditText searchInput = new EditText(activity);
        searchInput.setHint("輸入關鍵字（標題、地點、日曆名稱、Notion 狀態）");
        searchInput.setTextColor(palette.textPrimary);
        searchInput.setHintTextColor(palette.textSecondary);
        searchInput.setSingleLine(true);
        root.addView(searchInput);

        // ---- Look in one calendar only · show only these events in the calendar itself
        final String[] onlyKey = {""};
        LinearLayout tools = new LinearLayout(activity);
        TextView calendarChip = makeChipButton(activity, "所有日曆 ▾", palette.textPrimary, palette.chipBg, 13.5f);
        calendarChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        calendarChip.setEllipsize(TextUtils.TruncateAt.END);
        TextView focusChip = makeChipButton(activity, "日曆只看這些", palette.todayText, palette.todayFill, 13.5f);
        focusChip.setPadding(dp(activity, 12), 0, dp(activity, 12), 0);
        focusChip.setVisibility(View.GONE);
        LinearLayout.LayoutParams focusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 38));
        focusLp.setMarginStart(dp(activity, 8));
        tools.addView(calendarChip, new LinearLayout.LayoutParams(0, dp(activity, 38), 1f));
        tools.addView(focusChip, focusLp);
        root.addView(tools);

        TextView countHint = new TextView(activity);
        final String idleHint = "可以找到 2 年前到 3 年後的行程";
        countHint.setText(idleHint);
        countHint.setTextSize(12.5f);
        countHint.setTextColor(palette.textSecondary);
        countHint.setPadding(0, dp(activity, 4), 0, dp(activity, 6));
        root.addView(countHint);

        ListView resultList = new ListView(activity);
        resultList.setDividerHeight(0);
        final List<CalendarEvent> results = new ArrayList<>();
        final int[] upcoming = {0};
        final boolean[] recent = {false};

        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setView(root)
                .setNegativeButton("關閉", null)
                .create();

        ArrayAdapter<CalendarEvent> resAdapter = new ArrayAdapter<CalendarEvent>(activity, 0, results) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                CalendarEvent ev = results.get(position);
                int dispColor = AppTheme.displayEventColor(ev.color, palette);
                LinearLayout card = new LinearLayout(activity);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(activity, 10));
                FrostedColor.fill(bg, dispColor);
                if (ev.hasOwnColor() && !palette.isMonochrome) {
                    GradientDrawable cal = roundedBg(
                            AppTheme.displayEventColor(ev.calendarColor, palette), dp(activity, 10));
                    LayerDrawable both = new LayerDrawable(new Drawable[]{cal, bg});
                    both.setLayerInset(1, dp(activity, 6), 0, 0, 0);
                    card.setPadding(dp(activity, 18), dp(activity, 8), dp(activity, 12), dp(activity, 8));
                    card.setBackground(both);
                } else {
                    card.setBackground(bg);
                }

                TextView t = new TextView(activity);
                t.setText(StatusStage.prefix(ev.shownTitle(),
                        AppPrefs.isStatusIconShown(activity, AppPrefs.STATUS_ICON_IN_SEARCH)
                                ? ev.statusStage : StatusStage.NONE));
                t.setTextSize(14.5f);
                t.setTypeface(Typeface.DEFAULT_BOLD);
                t.setTextColor(AppTheme.textColorOnPill(dispColor));
                card.addView(t);

                LocalDate d = LocalDate.ofEpochDay(ev.startEpochDay);
                String meta = String.format(Locale.TAIWAN, "%d/%02d/%02d (%s) · %s · %s",
                        d.getYear(), d.getMonthValue(), d.getDayOfMonth(),
                        DOW_NAMES[d.getDayOfWeek().getValue() - 1],
                        ev.formatTimeRange(ZoneId.systemDefault()),
                        ev.calendarName);
                TextView sub = new TextView(activity);
                sub.setText(meta);
                sub.setTextSize(12f);
                sub.setTextColor(AppTheme.subTextColorOnPill(dispColor));
                card.addView(sub);

                LinearLayout wrap = new LinearLayout(activity);
                wrap.setOrientation(LinearLayout.VERTICAL);
                wrap.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
                if (position == 0 || position == upcoming[0]) {
                    TextView section = new TextView(activity);
                    section.setText(recent[0] ? "最近改過的 " + results.size() + " 筆"
                            : position < upcoming[0] ? "未來" : "過去");
                    section.setTextSize(13.5f);
                    section.setTypeface(Typeface.DEFAULT_BOLD);
                    section.setTextColor(palette.textPrimary);
                    section.setPadding(dp(activity, 2), dp(activity, 6), 0, dp(activity, 6));
                    wrap.addView(section);
                }
                wrap.addView(card, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return wrap;
            }
        };
        resultList.setAdapter(resAdapter);
        resultList.setOnItemClickListener((parent, view, position, id) -> {
            CalendarEvent ev = results.get(position);
            dialog.dismiss();
            callbacks.onJumpToDateAndView(LocalDate.ofEpochDay(ev.startEpochDay), -1);
            showEventDetailDialog(activity, ev, palette, callbacks);
        });

        root.addView(resultList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 340)));

        final List<CalendarEvent> pool = new ArrayList<>();
        final boolean[] poolReady = {false};
        final Runnable runSearch = () -> {
            String q = searchInput.getText().toString().trim();
            results.clear();
            upcoming[0] = 0;
            recent[0] = q.isEmpty() && onlyKey[0].isEmpty();
            focusChip.setVisibility(recent[0] ? View.GONE : View.VISIBLE);
            if (recent[0]) {
                countHint.setText(idleHint);
                if (Features.on(activity, Features.RECENT)) results.addAll(recentlyEdited(activity, pool));
                upcoming[0] = results.size();
            } else if (!poolReady[0]) {
                countHint.setText("正在讀取行程…");
            } else {
                List<CalendarEvent> where = new ArrayList<>(pool);
                if (!onlyKey[0].isEmpty()) where.removeIf(ev -> !onlyKey[0].equals(ev.sourceKey));
                CalendarDataRepository.SearchResult found =
                        CalendarDataRepository.search(where, q, System.currentTimeMillis());
                results.addAll(found.upcoming);
                results.addAll(found.past);
                upcoming[0] = found.upcoming.size();
                countHint.setText("未來 " + found.upcoming.size() + " 筆 · 過去 " + found.past.size() + " 筆"
                        + (found.repeatsCut ? "（重複活動各列最近 " + CalendarDataRepository.SEARCH_REPEATS
                        + " 次）" : ""));
            }
            resAdapter.notifyDataSetChanged();
        };
        searchInput.addTextChangedListener(new SimpleWatcher(runSearch));
        calendarChip.setOnClickListener(v -> {
            Map<String, String> names = new java.util.LinkedHashMap<>();
            names.put("", "所有日曆");
            for (CalendarEvent ev : pool) names.putIfAbsent(ev.sourceKey, ev.calendarName);
            List<String> keys = new ArrayList<>(names.keySet());
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("搜尋哪個日曆")
                    .setSingleChoiceItems(names.values().toArray(new String[0]), keys.indexOf(onlyKey[0]), (d, i) -> {
                        onlyKey[0] = keys.get(i);
                        calendarChip.setText(names.get(keys.get(i)) + " ▾");
                        runSearch.run();
                        d.dismiss();
                    })
                    .show();
        });
        focusChip.setOnClickListener(v -> {
            String q = searchInput.getText().toString().trim();
            FocusFilter.set(q, onlyKey[0], q.isEmpty()
                    ? calendarChip.getText().toString().replace(" ▾", "") : "「" + q + "」");
            dialog.dismiss();
            callbacks.onEventsMutated();
        });
        final Context appCtx = activity.getApplicationContext();
        DIALOG_IO.execute(() -> {
            List<CalendarEvent> loaded = CalendarDataRepository.loadSearchPool(appCtx, hiddenCalendars);
            activity.runOnUiThread(() -> {
                pool.addAll(loaded);
                poolReady[0] = true;
                runSearch.run();
            });
        });

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }

    /** The events changed last that still exist, newest change first. */
    private static List<CalendarEvent> recentlyEdited(Activity activity, List<CalendarEvent> pool) {
        List<CalendarEvent> out = new ArrayList<>();
        for (RecentEdits.Entry entry : RecentEdits.load(activity)) {
            CalendarEvent best = null;
            for (CalendarEvent ev : pool) {
                boolean same = entry.key.isEmpty()
                        ? ev.startEpochDay == entry.day.toEpochDay() && ev.title.startsWith(entry.title)
                        : entry.key.equals(RecentEdits.keyOf(ev));
                if (same && (best == null || Math.abs(ev.startEpochDay - entry.day.toEpochDay())
                        < Math.abs(best.startEpochDay - entry.day.toEpochDay()))) {
                    best = ev;
                }
            }
            if (best != null && !out.contains(best)) out.add(best);
        }
        return out;
    }

    public static void showMonthYearPickerDialog(
            Activity activity,
            YearMonth currentYm,
            AppTheme.Palette palette,
            Callbacks callbacks) {

        final int[] yearHolder = {currentYm.getYear()};

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 18), dp(activity, 16));
        root.setBackground(roundedBg(palette.cardElevated, dp(activity, 24)));

        LinearLayout yearRow = new LinearLayout(activity);
        yearRow.setOrientation(LinearLayout.HORIZONTAL);
        yearRow.setGravity(Gravity.CENTER_VERTICAL);

        Button prevY = makeFlatButton(activity, "◀", palette.textPrimary, palette.chipBg);
        Button nextY = makeFlatButton(activity, "▶", palette.textPrimary, palette.chipBg);
        TextView yearLabel = new TextView(activity);
        yearLabel.setText(yearHolder[0] + " 年");
        yearLabel.setTextSize(22f);
        yearLabel.setTypeface(AppTheme.titleTypeface());
        yearLabel.setTextColor(palette.textPrimary);
        yearLabel.setGravity(Gravity.CENTER);

        prevY.setOnClickListener(v -> {
            yearHolder[0]--;
            yearLabel.setText(yearHolder[0] + " 年");
        });
        nextY.setOnClickListener(v -> {
            yearHolder[0]++;
            yearLabel.setText(yearHolder[0] + " 年");
        });

        yearRow.addView(prevY);
        yearRow.addView(yearLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        yearRow.addView(nextY);
        root.addView(yearRow);

        AlertDialog dialog = new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setView(root)
                .create();

        for (int r = 0; r < 3; r++) {
            LinearLayout mRow = new LinearLayout(activity);
            mRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(activity, 10);
            mRow.setLayoutParams(rLp);

            for (int c = 0; c < 4; c++) {
                final int month = r * 4 + c + 1;
                boolean isCurrent = (month == currentYm.getMonthValue() && yearHolder[0] == currentYm.getYear());
                Button mBtn = makeFlatButton(activity, month + "月",
                        isCurrent ? palette.todayText : palette.textPrimary,
                        isCurrent ? palette.todayFill : palette.chipBg);
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) bLp.setMarginStart(dp(activity, 6));
                mBtn.setLayoutParams(bLp);
                mBtn.setOnClickListener(v -> {
                    dialog.dismiss();
                    callbacks.onJumpToDateAndView(LocalDate.of(yearHolder[0], month, 1), -1);
                });
                mRow.addView(mBtn);
            }
            root.addView(mRow);
        }

        Button exactDateBtn = makeFlatButton(activity, "選定指定日期（跳至任意起始日）",
                palette.selectedStroke, palette.chipBg);
        LinearLayout.LayoutParams edLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        edLp.topMargin = dp(activity, 14);
        exactDateBtn.setLayoutParams(edLp);
        exactDateBtn.setOnClickListener(v -> {
            dialog.dismiss();
            LocalDate base = LocalDate.now();
            int initDay = Math.min(base.getDayOfMonth(),
                    YearMonth.of(yearHolder[0], currentYm.getMonthValue()).lengthOfMonth());
            new DatePickerDialog(activity, AppTheme.dialogTheme(activity), (dpv, y, m, d) ->
                    callbacks.onJumpToDateAndView(LocalDate.of(y, m + 1, d), -1),
                    yearHolder[0], currentYm.getMonthValue() - 1, initDay).show();
        });
        root.addView(exactDateBtn);

        dialog.show();
    }

    private static TextView addDetailRow(
            Context ctx, LinearLayout parent, String text, int color, float spSize, int topMarginDp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(spSize);
        tv.setTextColor(color);
        tv.setLineSpacing(dp(ctx, 3), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, topMarginDp);
        parent.addView(tv, lp);
        return tv;
    }

    private static Button makeFlatButton(Context ctx, String label, int textColor, int bgColor) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(textColor);
        b.setMinimumHeight(dp(ctx, 40));
        b.setMinHeight(dp(ctx, 40));
        b.setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 12));
        bg.setColor(bgColor);
        b.setBackground(bg);
        return b;
    }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
