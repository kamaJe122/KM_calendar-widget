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
import java.util.List;
import java.util.Map;

/**
 * Unified, long-press drag-and-drop reorderable calendar list shared by:
 * 1) MainActivity's Left Navigation Drawer
 * 2) WidgetConfigActivity's 「日曆與排序」 Tab
 *
 * Dragging rows up/down saves the global calendar sort order (`AppPrefs.setCalendarOrder`),
 * which directly determines the vertical stacking order of all-day events in Month View
 * (`MonthCalendarView`, `MonthGridWidgetProvider`, and `MultiDayTimelineView`).
 */
public final class ReorderableCalendarList {

    public static final class CalendarRow {
        public final String key;
        public final boolean isNotion;
        public final CalendarDataRepository.SystemCalendarItem sysCal;
        public final NotionManager.NotionSource notionSrc;
        public final String title;
        public final String subtitle;
        public final int rawColor;
        public final boolean synced;

        CalendarRow(CalendarDataRepository.SystemCalendarItem sysCal) {
            this.key = String.valueOf(sysCal.id);
            this.isNotion = false;
            this.sysCal = sysCal;
            this.notionSrc = null;
            this.title = sysCal.displayName;
            String acc = TextUtils.isEmpty(sysCal.accountName) ? "手機本機日曆" : sysCal.accountName;
            this.subtitle = sysCal.synced ? acc : (acc + " · 尚未同步");
            this.rawColor = sysCal.color;
            this.synced = sysCal.synced;
        }

        CalendarRow(Context ctx, NotionManager.NotionSource src, String wsName, int evCount) {
            this.key = src.sourceKey;
            this.isNotion = true;
            this.sysCal = null;
            this.notionSrc = src;
            this.title = src.fullTitleWithIcon();
            String ws = TextUtils.isEmpty(wsName) ? "Notion" : ("Notion · " + wsName);
            this.subtitle = ws + " · " + evCount + " 筆";
            this.rawColor = NotionManager.getSourceColor(ctx, src);
            this.synced = true;
        }
    }

    public interface Callbacks {
        boolean isRowChecked(CalendarRow row);
        void onRowCheckedChanged(CalendarRow row, boolean checked);
        void onOrderChanged();
        void onNotionColorClick(NotionManager.NotionSource src);
        void onNotionRemoveClick(NotionManager.NotionSource src);
    }

    private ReorderableCalendarList() {
    }

    /** Loads all System/Google + Notion calendars sorted by the user's saved custom order. */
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
                for (NotionManager.NotionSource src : ws.sources) {
                    all.add(new CalendarRow(
                            context, src, ws.workspaceName, ws.countEventsForSource(src.sourceKey)));
                }
            }
        }

        Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(context);
        if (!rankMap.isEmpty()) {
            // Stable sort: ranked items in saved order, newly added calendars appended at bottom
            List<CalendarRow> copy = new ArrayList<>(all);
            all.sort((a, b) -> {
                Integer ra = rankMap.get(a.key);
                Integer rb = rankMap.get(b.key);
                int ia = ra != null ? ra : (100_000 + copy.indexOf(a));
                int ib = rb != null ? rb : (100_000 + copy.indexOf(b));
                return Integer.compare(ia, ib);
            });
        }

        // Persist complete order list if new calendars appeared
        if (!all.isEmpty() && rankMap.size() < all.size()) {
            List<String> keys = new ArrayList<>(all.size());
            for (CalendarRow r : all) keys.add(r.key);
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
        for (int i = 0; i < rows.size(); i++) {
            View itemView = controller.buildRowView(rows.get(i));
            container.addView(itemView);
        }
        return rows.size();
    }

    private static final class DragController {
        private final Activity activity;
        private final LinearLayout container;
        private final ScrollView parentScroll;
        private final AppTheme.Palette palette;
        private final List<CalendarRow> rows;
        private final Callbacks callbacks;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final float touchSlop;

        private View draggingView = null;
        private int draggingIndex = -1;
        private float dragAnchorRawY = 0f;
        private float lastRawY = 0f;
        private boolean orderMutated = false;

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
                        dragAnchorRawY -= actual;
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
            this.callbacks = callbacks;
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        View buildRowView(final CalendarRow row) {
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

            // 2. Color / Monochrome Dot (tappable on Notion sources to pick color)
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
                colorChip.setOnClickListener(v -> callbacks.onNotionColorClick(row.notionSrc));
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

            // 4. Optional Remove Custom Notion Source Button
            if (row.isNotion && row.notionSrc != null && row.notionSrc.customAdded && callbacks != null) {
                TextView delBtn = new TextView(activity);
                delBtn.setText("✕");
                delBtn.setTextSize(13.5f);
                delBtn.setTextColor(palette.textSecondary);
                delBtn.setPadding(dp(8), dp(4), dp(4), dp(4));
                delBtn.setOnClickListener(v -> callbacks.onNotionRemoveClick(row.notionSrc));
                item.addView(delBtn);
            }

            // 5. Visibility CheckBox
            final CheckBox cb = new CheckBox(activity);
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

            // Wire tap (toggles checkbox) + long-press anywhere OR immediate drag on grip handle!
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
                        downX[0] = ev.getX();
                        downY[0] = ev.getY();
                        downRawY[0] = ev.getRawY();
                        lastRawY = downRawY[0];
                        touchedOnGrip[0] = ev.getX() <= grip.getRight() + dp(8);
                        pendingLongPress[0] = true;
                        if (touchedOnGrip[0]) {
                            requestParentsDisallowIntercept(true);
                            handler.postDelayed(triggerDrag, 90L);
                        } else {
                            handler.postDelayed(triggerDrag, 320L);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        float dx = Math.abs(ev.getX() - downX[0]);
                        float dy = Math.abs(ev.getY() - downY[0]);
                        if (touchedOnGrip[0] && dy > dp(4) && pendingLongPress[0]) {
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
                        if (wasTap && !touchedOnGrip[0]) {
                            cb.setChecked(!cb.isChecked());
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL: {
                        pendingLongPress[0] = false;
                        handler.removeCallbacks(triggerDrag);
                        return false;
                    }
                }
                return false;
            });
        }

        private void beginDrag(View item, float rawY) {
            int idx = container.indexOfChild(item);
            if (idx < 0) return;
            draggingView = item;
            draggingIndex = idx;
            dragAnchorRawY = rawY;
            lastRawY = rawY;
            orderMutated = false;

            requestParentsDisallowIntercept(true);
            item.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            applyDraggingRowBackground(item);
            item.setElevation(dp(8));
            item.setScaleX(1.02f);
            item.setScaleY(1.02f);
        }

        private void updateDragPosition(float currentRawY) {
            if (draggingView == null || draggingIndex < 0) return;
            float dy = currentRawY - dragAnchorRawY;
            draggingView.setTranslationY(dy);

            float draggedCenterY = draggingView.getTop() + draggingView.getHeight() * 0.5f + dy;

            // Swap upward if crossed previous neighbor's midpoint
            if (draggingIndex > 0) {
                View prev = container.getChildAt(draggingIndex - 1);
                float prevMid = prev.getTop() + prev.getHeight() * 0.5f;
                if (draggedCenterY < prevMid) {
                    int shift = prev.getHeight() + dp(3);
                    swapItems(draggingIndex, draggingIndex - 1, -shift, currentRawY);
                    return;
                }
            }

            // Swap downward if crossed next neighbor's midpoint
            if (draggingIndex < container.getChildCount() - 1) {
                View next = container.getChildAt(draggingIndex + 1);
                float nextMid = next.getTop() + next.getHeight() * 0.5f;
                if (draggedCenterY > nextMid) {
                    int shift = next.getHeight() + dp(3);
                    swapItems(draggingIndex, draggingIndex + 1, shift, currentRawY);
                }
            }
        }

        private void swapItems(int fromIdx, int toIdx, int anchorShiftPx, float currentRawY) {
            CalendarRow moved = rows.remove(fromIdx);
            rows.add(toIdx, moved);

            container.removeViewAt(fromIdx);
            container.addView(draggingView, toIdx);

            draggingIndex = toIdx;
            dragAnchorRawY += anchorShiftPx;
            draggingView.setTranslationY(currentRawY - dragAnchorRawY);
            draggingView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            orderMutated = true;
        }

        private void endDrag() {
            handler.removeCallbacks(autoScrollTick);
            if (draggingView != null) {
                final View v = draggingView;
                draggingView = null;
                draggingIndex = -1;
                v.animate()
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(140L)
                        .withEndAction(() -> {
                            v.setElevation(0f);
                            applyIdleRowBackground(v);
                        })
                        .start();
            }
            requestParentsDisallowIntercept(false);

            if (orderMutated) {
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
