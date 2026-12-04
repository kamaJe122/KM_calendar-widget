package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unified, crash-free long-press drag-and-drop reorderable calendar list shared by:
 * 1) MainActivity's Left Navigation Drawer
 * 2) WidgetConfigActivity's 「📅 日曆排序」 Tab
 *
 * Key behaviors:
 * - Groups all date properties / views belonging to the same Notion database into ONE unified
 *   database row (`notion:db:<uuid>`), so Notion databases never split into multiple date rows.
 * - Uses pure translationY animation during active touch (`ACTION_MOVE`) and NEVER calls
 *   `ViewGroup.removeViewAt` while a child owns the touch target (preventing Android ViewGroup
 *   synchronous `ACTION_CANCEL` null-child crashes).
 */
public final class ReorderableCalendarList {

    public static final class CalendarRow {
        public final String key;
        public final boolean isNotion;
        public final CalendarDataRepository.SystemCalendarItem sysCal;
        public final NotionManager.NotionSource notionSrc;
        public final List<NotionManager.NotionSource> notionSources;
        public final List<String> allKeys;
        public final List<String> customSourceKeys;
        public final String title;
        public final String subtitle;
        public final int rawColor;
        public final boolean synced;

        CalendarRow(CalendarDataRepository.SystemCalendarItem sysCal) {
            this.key = String.valueOf(sysCal.id);
            this.isNotion = false;
            this.sysCal = sysCal;
            this.notionSrc = null;
            this.notionSources = Collections.emptyList();
            this.allKeys = Collections.singletonList(this.key);
            this.customSourceKeys = Collections.emptyList();
            this.title = sysCal.displayName;
            String acc = TextUtils.isEmpty(sysCal.accountName) ? "手機本機日曆" : sysCal.accountName;
            this.subtitle = sysCal.synced ? acc : (acc + " · 尚未同步");
            this.rawColor = sysCal.color;
            this.synced = sysCal.synced;
        }

        CalendarRow(
                Context ctx,
                String groupKey,
                List<NotionManager.NotionSource> groupSources,
                NotionManager.NotionDatabaseMeta meta,
                String wsName,
                int evCount) {
            this.key = groupKey;
            this.isNotion = true;
            this.sysCal = null;
            this.notionSources = Collections.unmodifiableList(new ArrayList<>(groupSources));
            NotionManager.NotionSource primary = groupSources.get(0);
            this.notionSrc = primary;

            List<String> keys = new ArrayList<>(groupSources.size() + 1);
            keys.add(groupKey);
            boolean allCustom = true;
            List<String> customKeys = new ArrayList<>();
            for (NotionManager.NotionSource s : groupSources) {
                if (!keys.contains(s.sourceKey)) {
                    keys.add(s.sourceKey);
                }
                if (s.customAdded) {
                    customKeys.add(s.sourceKey);
                } else {
                    allCustom = false;
                }
            }
            this.allKeys = Collections.unmodifiableList(keys);
            this.customSourceKeys = allCustom
                    ? Collections.unmodifiableList(customKeys)
                    : Collections.emptyList();

            if (meta != null && !TextUtils.isEmpty(meta.title)) {
                this.title = meta.fullTitleWithIcon();
            } else {
                String base = !TextUtils.isEmpty(primary.shortLabel) ? primary.shortLabel : primary.displayName;
                int parenIdx = base.indexOf(" (");
                if (parenIdx > 0 && groupSources.size() > 1) {
                    base = base.substring(0, parenIdx).trim();
                }
                if (!TextUtils.isEmpty(primary.iconEmoji) && !base.startsWith(primary.iconEmoji)) {
                    this.title = primary.iconEmoji + " " + base;
                } else {
                    this.title = base;
                }
            }

            String ws = TextUtils.isEmpty(wsName) ? "Notion" : ("Notion · " + wsName);
            if (groupSources.size() > 1) {
                this.subtitle = ws + " · 合併 " + groupSources.size() + " 個日期檢視 · " + evCount + " 筆";
            } else {
                this.subtitle = ws + " · " + evCount + " 筆";
            }
            this.rawColor = NotionManager.getSourceColor(ctx, primary);
            this.synced = true;
        }

        public boolean isHiddenIn(Set<String> hiddenSet) {
            if (hiddenSet == null || hiddenSet.isEmpty()) return false;
            if (hiddenSet.contains(key)) return true;
            if (isNotion && !notionSources.isEmpty()) {
                for (NotionManager.NotionSource s : notionSources) {
                    if (!hiddenSet.contains(s.sourceKey)) {
                        return false;
                    }
                }
                return true;
            }
            return false;
        }
    }

    public interface Callbacks {
        boolean isRowChecked(CalendarRow row);
        void onRowCheckedChanged(CalendarRow row, boolean checked);
        void onOrderChanged();
        void onNotionColorClick(CalendarRow row);
        void onNotionRemoveClick(CalendarRow row);
    }

    private ReorderableCalendarList() {
    }

    private static Integer resolveSavedRank(CalendarRow row, Map<String, Integer> rankMap) {
        Integer direct = rankMap.get(row.key);
        if (direct != null) return direct;
        if (row.isNotion && !row.notionSources.isEmpty()) {
            Integer best = null;
            for (NotionManager.NotionSource s : row.notionSources) {
                Integer r = rankMap.get(s.sourceKey);
                if (r != null && (best == null || r < best)) {
                    best = r;
                }
            }
            return best;
        }
        return null;
    }

    /**
     * Loads all System/Google calendars + Notion databases (grouped 1-row-per-database)
     * sorted by the user's saved custom order.
     */
    public static List<CalendarRow> loadOrderedCalendars(Context context) {
        List<CalendarRow> all = new ArrayList<>();

        List<CalendarDataRepository.SystemCalendarItem> sysCals =
                CalendarDataRepository.loadSystemCalendars(context);
        for (CalendarDataRepository.SystemCalendarItem cal : sysCals) {
            all.add(new CalendarRow(cal));
        }

        if (NotionManager.hasToken(context)) {
            NotionManager.CachedWorkspace ws = NotionManager.loadCache(context);
            if (ws != null && !ws.sources.isEmpty()) {
                Map<String, NotionManager.NotionDatabaseMeta> metaByGroup = new HashMap<>();
                for (NotionManager.NotionDatabaseMeta db : ws.databases) {
                    metaByGroup.put(db.databaseGroupKey(), db);
                    String normDs = NotionManager.normalizeUuid(db.dataSourceId);
                    if (!normDs.isEmpty()) {
                        metaByGroup.putIfAbsent("notion:db:" + normDs, db);
                    }
                }

                LinkedHashMap<String, List<NotionManager.NotionSource>> grouped = new LinkedHashMap<>();
                for (NotionManager.NotionSource src : ws.sources) {
                    grouped.computeIfAbsent(src.databaseGroupKey(), k -> new ArrayList<>()).add(src);
                }

                for (Map.Entry<String, List<NotionManager.NotionSource>> entry : grouped.entrySet()) {
                    String groupKey = entry.getKey();
                    List<NotionManager.NotionSource> groupSources = entry.getValue();
                    NotionManager.NotionDatabaseMeta meta = metaByGroup.get(groupKey);
                    int evCount = ws.countEventsForSources(groupSources);
                    all.add(new CalendarRow(context, groupKey, groupSources, meta, ws.workspaceName, evCount));
                }
            }
        }

        Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(context);
        boolean needsNormalizedSave = false;
        if (!rankMap.isEmpty()) {
            List<CalendarRow> copy = new ArrayList<>(all);
            for (CalendarRow r : all) {
                if (!rankMap.containsKey(r.key)) {
                    needsNormalizedSave = true;
                    break;
                }
            }
            all.sort((a, b) -> {
                Integer ra = resolveSavedRank(a, rankMap);
                Integer rb = resolveSavedRank(b, rankMap);
                int ia = ra != null ? ra : (100_000 + copy.indexOf(a));
                int ib = rb != null ? rb : (100_000 + copy.indexOf(b));
                return Integer.compare(ia, ib);
            });
        } else if (!all.isEmpty()) {
            needsNormalizedSave = true;
        }

        if (!all.isEmpty() && (needsNormalizedSave || rankMap.size() != all.size())) {
            List<String> keys = new ArrayList<>(all.size());
            for (CalendarRow r : all) {
                keys.add(r.key);
            }
            AppPrefs.setCalendarOrder(context, keys);
        }

        return all;
    }

    /** Populates `container` with compact, long-press / grip-handle draggable calendar rows. */
    public static int populate(
            Activity activity,
            LinearLayout container,
            ScrollView optionalParentScroll,
            AppTheme.Palette palette,
            Callbacks callbacks) {

        container.removeAllViews();
        List<CalendarRow> rows = loadOrderedCalendars(activity);
        if (rows.isEmpty()) {
            return 0;
        }

        DragController controller = new DragController(
                activity, container, optionalParentScroll, palette, rows, callbacks);
        controller.buildAndAttachAllRows();
        return rows.size();
    }

    private static final class DragController {
        private final Activity activity;
        private final LinearLayout container;
        private final ScrollView parentScroll;
        private final AppTheme.Palette palette;
        private final List<CalendarRow> rows;
        private final List<View> itemViews;
        private final Callbacks callbacks;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final float touchSlop;

        private View draggingView = null;
        private int draggingSlot = -1;
        private float dragStartRawY = 0f;
        private float lastRawY = 0f;
        private int scrollAccumPx = 0;
        private boolean orderMutated = false;
        private Runnable pendingSettleCommit = null;

        private final Runnable autoScrollTick = new Runnable() {
            @Override
            public void run() {
                if (draggingView == null || parentScroll == null) return;
                int[] loc = new int[2];
                parentScroll.getLocationOnScreen(loc);
                float relY = lastRawY - loc[1];
                int scrollH = parentScroll.getHeight();
                int edgeZone = dp(58);
                int delta = 0;
                if (relY < edgeZone) {
                    delta = -Math.max(dp(3), Math.round((edgeZone - relY) * 0.22f));
                } else if (relY > scrollH - edgeZone) {
                    delta = Math.max(dp(3), Math.round((relY - (scrollH - edgeZone)) * 0.22f));
                }
                if (delta != 0 && parentScroll.canScrollVertically(delta)) {
                    int before = parentScroll.getScrollY();
                    parentScroll.scrollBy(0, delta);
                    int actual = parentScroll.getScrollY() - before;
                    if (actual != 0) {
                        scrollAccumPx += actual;
                        updateDragPosition(lastRawY);
                    }
                    handler.postDelayed(this, 16L);
                }
            }
        };

        DragController(
                Activity activity,
                LinearLayout container,
                ScrollView parentScroll,
                AppTheme.Palette palette,
                List<CalendarRow> rows,
                Callbacks callbacks) {
            this.activity = activity;
            this.container = container;
            this.parentScroll = parentScroll;
            this.palette = palette;
            this.rows = rows;
            this.itemViews = new ArrayList<>(rows.size());
            this.callbacks = callbacks;
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        void buildAndAttachAllRows() {
            itemViews.clear();
            for (int i = 0; i < rows.size(); i++) {
                View v = buildRowView(rows.get(i));
                itemViews.add(v);
                container.addView(v);
            }
        }

        private void flushPendingSettleIfNeeded() {
            if (pendingSettleCommit != null) {
                Runnable r = pendingSettleCommit;
                pendingSettleCommit = null;
                r.run();
            }
        }

        private View buildRowView(final CalendarRow row) {
            final LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(6), dp(5), dp(6), dp(5));
            item.setMinimumHeight(dp(44));
            applyIdleRowBackground(item);

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            itemLp.bottomMargin = dp(3);
            item.setLayoutParams(itemLp);

            // 1. Grip Handle ("≡") — quick-starts drag!
            GripIconView grip = new GripIconView(activity, palette);
            grip.setContentDescription("長按拖曳更改日曆排序");
            item.addView(grip, new LinearLayout.LayoutParams(dp(28), dp(36)));

            // 2. Color / Monochrome Dot (tappable on Notion databases to pick unified database color)
            View colorChip = new View(activity);
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setCornerRadius(dp(5));
            int dispColor = AppTheme.displayEventColor(row.rawColor, palette);
            chipBg.setColor(dispColor);
            if (palette.isMonochrome) {
                chipBg.setStroke(dp(1), palette.divider);
            }
            colorChip.setBackground(chipBg);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(dp(16), dp(16));
            chipLp.setMarginEnd(dp(8));
            colorChip.setLayoutParams(chipLp);
            if (row.isNotion && callbacks != null) {
                colorChip.setOnClickListener(v -> callbacks.onNotionColorClick(row));
            }
            item.addView(colorChip);

            // 3. Title + Compact Source Subtitle Column
            LinearLayout textCol = new LinearLayout(activity);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView titleTv = new TextView(activity);
            titleTv.setText(row.title);
            titleTv.setTextSize(14f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleTv.setTextColor(palette.textPrimary);
            titleTv.setMaxLines(1);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(titleTv);

            TextView subTv = new TextView(activity);
            subTv.setText(row.subtitle);
            subTv.setTextSize(11f);
            subTv.setTextColor(palette.textSecondary);
            subTv.setMaxLines(1);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subTv);
            item.addView(textCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // 4. Optional Remove Custom Notion Database/View Button
            if (row.isNotion && !row.customSourceKeys.isEmpty() && callbacks != null) {
                TextView delBtn = new TextView(activity);
                delBtn.setText("✕");
                delBtn.setTextSize(13.5f);
                delBtn.setTextColor(palette.textSecondary);
                delBtn.setPadding(dp(8), dp(4), dp(4), dp(4));
                delBtn.setOnClickListener(v -> callbacks.onNotionRemoveClick(row));
                item.addView(delBtn);
            }

            // 5. Visibility CheckBox (non-clickable directly so entire row supports both tap & long-press drag!)
            final CheckBox cb = new CheckBox(activity);
            cb.setClickable(false);
            cb.setFocusable(false);
            boolean checked = callbacks != null && callbacks.isRowChecked(row);
            cb.setChecked(checked);
            cb.setButtonTintList(ColorStateList.valueOf(
                    palette.isMonochrome ? palette.textPrimary : row.rawColor));
            cb.setOnCheckedChangeListener((btn, isChecked) -> {
                if (callbacks != null) {
                    callbacks.onRowCheckedChanged(row, isChecked);
                }
            });
            item.addView(cb);

            attachRowTouchGestures(item, grip, cb);
            return item;
        }

        private void attachRowTouchGestures(
                final LinearLayout item,
                final View grip,
                final CheckBox cb) {

            final float[] downX = new float[1];
            final float[] downY = new float[1];
            final float[] downRawY = new float[1];
            final boolean[] pendingLongPress = new boolean[1];
            final boolean[] touchedOnGrip = new boolean[1];

            final Runnable triggerDrag = () -> {
                if (!pendingLongPress[0]) return;
                pendingLongPress[0] = false;
                beginDrag(item, downRawY[0]);
            };

            item.setOnTouchListener((v, ev) -> {
                int action = ev.getActionMasked();
                if (draggingView != null && draggingView != item) {
                    return false;
                }
                if (draggingView == item) {
                    switch (action) {
                        case MotionEvent.ACTION_MOVE:
                            lastRawY = ev.getRawY();
                            updateDragPosition(lastRawY);
                            handler.removeCallbacks(autoScrollTick);
                            handler.post(autoScrollTick);
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            endDrag();
                            return true;
                        default:
                            return true;
                    }
                }

                switch (action) {
                    case MotionEvent.ACTION_DOWN: {
                        flushPendingSettleIfNeeded();
                        downX[0] = ev.getX();
                        downY[0] = ev.getY();
                        downRawY[0] = ev.getRawY();
                        lastRawY = downRawY[0];
                        touchedOnGrip[0] = ev.getX() <= grip.getRight() + dp(10);
                        pendingLongPress[0] = true;
                        if (touchedOnGrip[0]) {
                            requestParentsDisallowIntercept(true);
                            handler.postDelayed(triggerDrag, 75L);
                        } else {
                            handler.postDelayed(triggerDrag, 300L);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        float dx = Math.abs(ev.getX() - downX[0]);
                        float dy = Math.abs(ev.getY() - downY[0]);
                        if (touchedOnGrip[0] && dy > dp(3) && pendingLongPress[0]) {
                            handler.removeCallbacks(triggerDrag);
                            pendingLongPress[0] = false;
                            beginDrag(item, ev.getRawY());
                            return true;
                        }
                        if (dx > touchSlop || dy > touchSlop) {
                            pendingLongPress[0] = false;
                            handler.removeCallbacks(triggerDrag);
                        }
                        return false;
                    }
                    case MotionEvent.ACTION_UP: {
                        boolean wasTap = pendingLongPress[0];
                        pendingLongPress[0] = false;
                        handler.removeCallbacks(triggerDrag);
                        requestParentsDisallowIntercept(false);
                        if (wasTap && !touchedOnGrip[0]) {
                            cb.setChecked(!cb.isChecked());
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL: {
                        pendingLongPress[0] = false;
                        handler.removeCallbacks(triggerDrag);
                        requestParentsDisallowIntercept(false);
                        return false;
                    }
                }
                return false;
            });
        }

        private void beginDrag(View item, float startRawY) {
            flushPendingSettleIfNeeded();
            int idx = itemViews.indexOf(item);
            if (idx < 0) return;

            draggingView = item;
            draggingSlot = idx;
            dragStartRawY = startRawY;
            lastRawY = startRawY;
            scrollAccumPx = 0;
            orderMutated = false;

            requestParentsDisallowIntercept(true);
            item.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            applyDraggingRowBackground(item);
            item.setTranslationZ(dp(14));
            item.setElevation(dp(8));
            item.setScaleX(1.02f);
            item.setScaleY(1.02f);
        }

        private int[] computeSlotTops() {
            int n = itemViews.size();
            int[] tops = new int[n];
            int y = container.getPaddingTop();
            int gap = dp(3);
            for (int i = 0; i < n; i++) {
                tops[i] = y;
                y += itemViews.get(i).getHeight() + gap;
            }
            return tops;
        }

        private void updateDragPosition(float currentRawY) {
            final View dragged = draggingView;
            if (dragged == null || draggingSlot < 0 || draggingSlot >= itemViews.size()) return;

            float rawDelta = (currentRawY - dragStartRawY) + scrollAccumPx;
            float minTop = container.getPaddingTop() - dp(8);
            float maxTop = Math.max(
                    minTop,
                    container.getHeight() - container.getPaddingBottom() - dragged.getHeight() + dp(8));
            float visualTop = Math.max(minTop, Math.min(maxTop, dragged.getTop() + rawDelta));
            dragged.setTranslationY(visualTop - dragged.getTop());

            if (itemViews.size() <= 1) return;

            float draggedCenterY = visualTop + dragged.getHeight() * 0.5f;
            int[] slotTops = computeSlotTops();
            boolean swapped = false;

            while (draggingSlot > 0) {
                View prev = itemViews.get(draggingSlot - 1);
                float prevMid = slotTops[draggingSlot - 1] + prev.getHeight() * 0.5f;
                if (draggedCenterY < prevMid) {
                    Collections.swap(rows, draggingSlot, draggingSlot - 1);
                    Collections.swap(itemViews, draggingSlot, draggingSlot - 1);
                    draggingSlot--;
                    slotTops = computeSlotTops();
                    swapped = true;
                } else {
                    break;
                }
            }

            while (!swapped && draggingSlot < itemViews.size() - 1) {
                View next = itemViews.get(draggingSlot + 1);
                float nextMid = slotTops[draggingSlot + 1] + next.getHeight() * 0.5f;
                if (draggedCenterY > nextMid) {
                    Collections.swap(rows, draggingSlot, draggingSlot + 1);
                    Collections.swap(itemViews, draggingSlot, draggingSlot + 1);
                    draggingSlot++;
                    slotTops = computeSlotTops();
                    swapped = true;
                } else {
                    break;
                }
            }

            if (swapped) {
                orderMutated = true;
                dragged.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                for (int i = 0; i < itemViews.size(); i++) {
                    View other = itemViews.get(i);
                    if (other == dragged) continue;
                    float targetTransY = slotTops[i] - other.getTop();
                    other.animate()
                            .translationY(targetTransY)
                            .setDuration(140L)
                            .start();
                }
            }
        }

        private void endDrag() {
            handler.removeCallbacks(autoScrollTick);
            final View released = draggingView;
            final int finalSlot = draggingSlot;
            if (released == null) {
                requestParentsDisallowIntercept(false);
                return;
            }
            draggingView = null;
            draggingSlot = -1;
            requestParentsDisallowIntercept(false);

            final boolean didMutate = orderMutated;
            orderMutated = false;

            if (didMutate) {
                List<String> newOrder = new ArrayList<>(rows.size());
                for (CalendarRow r : rows) {
                    newOrder.add(r.key);
                }
                AppPrefs.setCalendarOrder(activity, newOrder);
                CalendarWidgetProvider.updateAll(activity);
                if (callbacks != null) {
                    callbacks.onOrderChanged();
                }
            }

            int[] slotTops = computeSlotTops();
            float settleTransY = (finalSlot >= 0 && finalSlot < slotTops.length)
                    ? (slotTops[finalSlot] - released.getTop())
                    : 0f;

            pendingSettleCommit = () -> {
                pendingSettleCommit = null;
                for (View v : itemViews) {
                    v.animate().cancel();
                    v.setTranslationY(0f);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    v.setElevation(0f);
                    v.setTranslationZ(0f);
                }
                applyIdleRowBackground(released);
                if (didMutate && container.isAttachedToWindow()) {
                    container.removeAllViews();
                    for (View v : itemViews) {
                        if (v.getParent() instanceof ViewGroup) {
                            ((ViewGroup) v.getParent()).removeView(v);
                        }
                        container.addView(v);
                    }
                }
            };

            released.animate()
                    .translationY(settleTransY)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120L)
                    .withEndAction(() -> handler.post(pendingSettleCommit))
                    .start();
        }

        private void requestParentsDisallowIntercept(boolean disallow) {
            ViewParent p = container.getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(disallow);
                p = p.getParent();
            }
        }

        private void applyIdleRowBackground(View v) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(palette.bgCell);
            bg.setStroke(Math.max(1, dp(1)), palette.divider);
            v.setBackground(bg);
        }

        private void applyDraggingRowBackground(View v) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(palette.cardElevated);
            bg.setStroke(dp(2), palette.selectedStroke);
            v.setBackground(bg);
        }

        private int dp(int v) {
            return Math.round(v * activity.getResources().getDisplayMetrics().density);
        }
    }

    private static final class GripIconView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final AppTheme.Palette palette;

        GripIconView(Context context, AppTheme.Palette palette) {
            super(context);
            this.palette = palette;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            paint.setColor(palette.textDim);
            paint.setStrokeWidth(1.8f * d);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float hw = 5.5f * d;
            canvas.drawLine(cx - hw, cy - 4f * d, cx + hw, cy - 4f * d, paint);
            canvas.drawLine(cx - hw, cy, cx + hw, cy, paint);
            canvas.drawLine(cx - hw, cy + 4f * d, cx + hw, cy + 4f * d, paint);
        }
    }
}
