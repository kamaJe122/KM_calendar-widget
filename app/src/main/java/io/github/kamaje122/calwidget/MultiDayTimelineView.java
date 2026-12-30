package io.github.kamaje122.calwidget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Unified Google-Calendar-style Timeline View supporting:
 * - 7-Day Week View ("週")
 * - 3-Day Free-Scroll View ("3 天" — freely position any 3 consecutive days with live neighboring events)
 * - 1-Day View ("天" & floating single-day popup)
 *
 * Features:
 * - Pinned weekday + Gregorian date + Lunar day header with Today circle highlight
 * - Pinned collapsible banner row for events set to all day ("⌄" / "+N")
 * - Continuous horizontal panning showing neighboring days' events live on both sides (clipped cleanly at time gutter)
 * - Configurable long-press hold duration to drag & reschedule events across hours (15-min snap) and days
 * - 24-hour rounded slot grid with OverScroller fling & pinch-to-zoom hour height
 * - Smart side-by-side column packing for overlapping timed events
 */
public final class MultiDayTimelineView extends View {

    public interface Listener {
        void onEventClicked(CalendarEvent event);

        /** The status icon in front of an event's title was tapped. */
        default void onStatusClicked(CalendarEvent event) {
            onEventClicked(event);
        }

        /** 「確定」 on an event whose time was not settled. */
        default void onSettleClicked(CalendarEvent event) {
            onEventClicked(event);
        }

        void onDayHeaderClicked(LocalDate date);
        void onEmptySlotClicked(LocalDate date, int minuteOfDay);
        void onSwipePeriod(int deltaDays);

        /** Fired during/after continuous horizontal scrolling when the leftmost visible date shifts. */
        default void onVisibleStartDateChanged(LocalDate newStartDate, boolean settled) {
        }

        /** Fired when the user long-presses and drags an event to a new date and/or time. */
        default void onEventDragged(
                CalendarEvent event,
                boolean allDay,
                LocalDate newStartDate,
                LocalDate newEndDate,
                long newBeginMillis,
                long newEndMillis) {
        }
    }

    private static final String[] DOW_LABELS = {
            "週一", "週二", "週三", "週四", "週五", "週六", "週日"
    };

    private static final class AllDaySpan {
        final CalendarEvent event;
        final int startCol;
        final int endCol;
        int lane;
        final RectF hitRect = new RectF();
        final RectF statusRect = new RectF();

        AllDaySpan(CalendarEvent event, int startCol, int endCol) {
            this.event = event;
            this.startCol = startCol;
            this.endCol = endCol;
        }
    }

    private static final class TimedBlock {
        final CalendarEvent event;
        final int col;
        final float startMin;
        final float endMin;
        /** End used when looking for overlaps: later than the real one while a short block needs room for text. */
        float packEnd;
        int subCol;
        int spanSubCols = 1;
        int totalSubCols;
        /** Where the next event below begins; a short block may be drawn taller up to here. */
        float roomEndMin = 1440f;
        final RectF hitRect = new RectF();
        final RectF statusRect = new RectF();
        /** Of an event that shows only its first and its last hour: this is the last one. */
        boolean lastHour;
        /** Where the strip for the way there begins; {@link #startMin} when there is none. */
        float wayStart;
        /** Nothing but the strip, up to {@link #startMin}: the event is on the next day or above the hours. */
        boolean wayOnly;
        final RectF wayRect = new RectF();
        /** The 「確定」 button; empty when the block has none. */
        final RectF settleRect = new RectF();

        TimedBlock(CalendarEvent event, int col, float startMin, float endMin) {
            this.event = event;
            this.col = col;
            this.startMin = startMin;
            this.endMin = endMin;
            wayStart = startMin;
        }

        boolean contains(float x, float y) {
            return hitRect.contains(x, y) || wayRect.contains(x, y);
        }
    }

    private LocalDate startDate = LocalDate.now();
    private int columnCount = 7;
    private AppTheme.Palette palette;
    private List<CalendarEvent> events = Collections.emptyList();
    private Listener listener;

    private int minRenderCol = -5;
    private int maxRenderCol = 7;
    private final List<AllDaySpan> allDaySpans = new ArrayList<>();
    private int[] colOverflowCounts = new int[32];
    private int maxAllDayLaneUsed = 0;
    private boolean allDayExpanded = false;
    private boolean timedOnGrid = true;
    private boolean clearBlocks = true;
    private boolean bigHeader = true;

    private final List<TimedBlock> timedBlocks = new ArrayList<>();

    private float hourHeightDp = -1f;
    private float scrollYOffset = -1f;
    /** Minute of the day the user left at the top; survives size changes and is saved per view type. */
    private float topMinute = 0f;
    private boolean viewportDirty = false;
    private final Runnable saveViewportRunnable = this::flushViewport;
    private final OverScroller scroller;

    // Continuous horizontal scrolling state (positive horizScrollPx = scrolled toward future days on the right)
    private float horizScrollPx = 0f;
    private final OverScroller horizScroller;
    private int lastHorizScrollerX = 0;
    private boolean horizAnimating = false;
    private LocalDate gestureBaseStartDate = LocalDate.now();

    private final GestureDetector gestureDetector;
    private final ScaleGestureDetector scaleDetector;
    private VelocityTracker velocityTracker;

    private float downX;
    private float downY;
    private float lastTouchX;
    private float lastTouchY;
    private boolean swipingHorizontally = false;

    // Long-press drag-to-reschedule state
    private TimedBlock pendingDragTimed = null;
    private AllDaySpan pendingDragAllDay = null;
    private boolean longPressScheduled = false;
    private boolean isDraggingEvent = false;
    private CalendarEvent draggingEvent = null;
    private boolean draggingAllDay = false;
    private int dragTargetCol = 0;
    private int dragTargetStartMin = 0;
    private int dragDurationMin = 60;
    /** Minutes from the start of the dragged event to the finger; may reach back into the day before. */
    private float dragGrabOffsetMin = 0f;
    private long dragOrigStartEpoch = 0L;
    private long dragTargetStartEpoch = 0L;
    private long dragSpanDays = 0L;
    private int dragGrabColOffset = 0;
    private long lastHorizontalAutoShiftMs = 0L;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint slotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dragStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dowPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dayNumPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint lunarPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint timeGutterPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint eventTitlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint wayPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final WayStrip wayStrip = new WayStrip();
    private final TextPaint eventSubPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dragBadgePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    /** When hosted inside a floating Dialog: always keep touches inside this view. */
    private boolean floatingMode = false;
    private boolean compactDayHeader = false;
    private final ZoneId zoneForDraw = ZoneId.systemDefault();

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            longPressScheduled = false;
            if (swipingHorizontally || scaleDetector.isInProgress()) {
                pendingDragTimed = null;
                pendingDragAllDay = null;
                return;
            }
            if (pendingDragTimed != null) {
                beginTimedEventDrag(pendingDragTimed);
                pendingDragTimed = null;
            } else if (pendingDragAllDay != null) {
                beginAllDayEventDrag(pendingDragAllDay);
                pendingDragAllDay = null;
            }
        }
    };

    private final Runnable dragAutoScrollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isDraggingEvent) return;
            boolean needsNextTick = false;
            float pinnedH = getPinnedHeaderHeight();
            int h = getHeight();
            int w = getWidth();

            // 1. Vertical auto-scroll when timeline is zoomed in
            if (!draggingAllDay && !isFullDayFit() && h > 0) {
                float edgeZone = dp(42f);
                if (lastTouchY > pinnedH && lastTouchY < pinnedH + edgeZone && scrollYOffset > 0f) {
                    float factor = 1f - Math.max(0f, (lastTouchY - pinnedH) / edgeZone);
                    scrollYOffset = clampScroll(scrollYOffset - dp(8.5f) * (0.35f + factor));
                    rememberViewport();
                    updateDragTargetFromPoint(lastTouchX, lastTouchY);
                    needsNextTick = true;
                } else if (lastTouchY > h - edgeZone && scrollYOffset < getMaxVerticalScroll()) {
                    float factor = Math.min(1f, (lastTouchY - (h - edgeZone)) / edgeZone);
                    scrollYOffset = clampScroll(scrollYOffset + dp(8.5f) * (0.35f + factor));
                    rememberViewport();
                    updateDragTargetFromPoint(lastTouchX, lastTouchY);
                    needsNextTick = true;
                }
            }

            // 2. Horizontal auto-day-shift when dragging near left/right edge
            float gutterW = getGutterWidth();
            float rightPad = getRightPadding();
            float hEdge = dp(26f);
            long now = System.currentTimeMillis();
            if (w > 0 && !floatingMode) {
                int shiftStep = (columnCount == 7) ? 7 : 1;
                if (lastTouchX >= gutterW && lastTouchX < gutterW + hEdge) {
                    needsNextTick = true;
                    if (now - lastHorizontalAutoShiftMs >= 460L) {
                        lastHorizontalAutoShiftMs = now;
                        startDate = startDate.minusDays(shiftStep);
                        rebuildEventGeometry();
                        if (listener != null) listener.onVisibleStartDateChanged(startDate, false);
                        updateDragTargetFromPoint(lastTouchX, lastTouchY);
                    }
                } else if (lastTouchX > w - rightPad - hEdge) {
                    needsNextTick = true;
                    if (now - lastHorizontalAutoShiftMs >= 460L) {
                        lastHorizontalAutoShiftMs = now;
                        startDate = startDate.plusDays(shiftStep);
                        rebuildEventGeometry();
                        if (listener != null) listener.onVisibleStartDateChanged(startDate, false);
                        updateDragTargetFromPoint(lastTouchX, lastTouchY);
                    }
                }
            }

            invalidate();
            if (needsNextTick) {
                postDelayed(this, 16L);
            }
        }
    };

    public MultiDayTimelineView(Context context) {
        super(context);
        palette = AppTheme.of(context);
        scroller = new OverScroller(context);
        horizScroller = new OverScroller(context);

        dowPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        dowPaint.setTextAlign(Paint.Align.CENTER);

        dayNumPaint.setTypeface(AppTheme.titleTypeface());
        dayNumPaint.setTextAlign(Paint.Align.CENTER);

        lunarPaint.setTextAlign(Paint.Align.CENTER);

        timeGutterPaint.setTextAlign(Paint.Align.RIGHT);
        timeGutterPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        eventTitlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        wayPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));

        dragBadgePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        dragBadgePaint.setTextAlign(Paint.Align.CENTER);

        dragStrokePaint.setStyle(Paint.Style.STROKE);

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (isDraggingEvent || swipingHorizontally || scaleDetector.isInProgress()) return false;
                if (Math.abs(distanceY) > dp(2f)) {
                    cancelPendingLongPress();
                }
                scrollByVertical(distanceY);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (isDraggingEvent || swipingHorizontally || scaleDetector.isInProgress()) return false;
                int maxScroll = getMaxVerticalScroll();
                if (maxScroll > 0) {
                    scroller.fling(0, Math.round(scrollYOffset), 0, Math.round(-velocityY),
                            0, 0, 0, maxScroll);
                    postInvalidateOnAnimation();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (isDraggingEvent) return false;
                cancelPendingLongPress();
                handleSingleTap(e.getX(), e.getY());
                return true;
            }
        });
        gestureDetector.setIsLongpressEnabled(false);

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (isDraggingEvent) return false;
                cancelPendingLongPress();
                applyZoom(detector.getScaleFactor(), detector.getFocusY());
                return true;
            }

            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                if (isDraggingEvent) return false;
                cancelPendingLongPress();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            }
        });
    }

    private void applyZoom(float factor, float focusY) {
        float minHourPx = getFitHourPx();
        float maxHourPx = dp(140f);
        float oldHourPx = getEffectiveHourPx();
        float newHourPx = Math.max(minHourPx, Math.min(maxHourPx, oldHourPx * factor));

        if (newHourPx <= minHourPx + 0.5f) {
            hourHeightDp = -1f;
            scrollYOffset = 0f;
        } else {
            float density = getResources().getDisplayMetrics().density;
            hourHeightDp = newHourPx / Math.max(0.5f, density);
            if (oldHourPx > 0f) {
                float focusInView = Math.max(0f, focusY - getPinnedHeaderHeight());
                float focusInTimeline = focusInView + Math.max(0f, scrollYOffset);
                float ratio = newHourPx / oldHourPx;
                scrollYOffset = clampScroll(focusInTimeline * ratio - focusInView);
            }
        }
        rememberViewport();
        rebuildEventGeometry();
        invalidate();
    }

    /** Zoom the hour height around the viewport centre (used by −/＋ buttons). */
    public void zoomBy(float factor) {
        float centreY = getPinnedHeaderHeight() + getViewportHeight() * 0.5f;
        applyZoom(factor, centreY);
    }

    /** Snaps immediately to full 00:00–24:00 overview filling the entire viewport cleanly. */
    public void resetToFullDay() {
        if (!scroller.isFinished()) {
            scroller.abortAnimation();
        }
        hourHeightDp = -1f;
        scrollYOffset = 0f;
        rememberViewport();
        rebuildEventGeometry();
        invalidate();
    }

    public boolean isFullDayFit() {
        return hourHeightDp <= 0f;
    }

    public void setFloatingMode(boolean floating) {
        this.floatingMode = floating;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    private boolean showStatusIcon = true;

    private int stageOf(CalendarEvent event) {
        return showStatusIcon ? event.statusStage : StatusStage.NONE;
    }

    public void setData(
            LocalDate periodStart,
            int cols,
            AppTheme.Palette themePalette,
            List<CalendarEvent> rangeEvents) {
        if (!horizScroller.isFinished()) {
            horizScroller.abortAnimation();
        }
        horizAnimating = false;
        horizScrollPx = 0f;
        flushViewport(); // belongs to the previous column count
        this.startDate = periodStart;
        this.columnCount = Math.max(1, Math.min(7, cols));
        this.showStatusIcon = AppPrefs.isStatusIconShown(getContext(), columnCount == 1 ? AppPrefs.VIEW_DAY_1
                : (columnCount == 7 ? AppPrefs.VIEW_WEEK : AppPrefs.VIEW_DAY_3));
        this.palette = themePalette;
        this.events = rangeEvents != null ? rangeEvents : Collections.emptyList();
        readSwitches();
        rebuildEventGeometry();
        restoreViewport();
        rebuildEventGeometry(); // how short events are laid out depends on the zoom
        if (scrollYOffset < 0f || isFullDayFit()) {
            scrollYOffset = 0f;
        } else if (getHeight() > 0) {
            scrollYOffset = clampScroll(scrollYOffset);
        }
        invalidate();
    }

    /**
     * Refreshes the buffered event list & palette without resetting the user's active horizontal
     * scroll offset or current startDate (used during seamless background buffer expansion).
     */
    public void updateBufferedEvents(List<CalendarEvent> rangeEvents, AppTheme.Palette themePalette) {
        this.palette = themePalette;
        this.events = rangeEvents != null ? rangeEvents : Collections.emptyList();
        readSwitches();
        rebuildEventGeometry();
        invalidate();
    }

    private void readSwitches() {
        timedOnGrid = Features.on(getContext(), Features.TIMED_ON_GRID);
        clearBlocks = Features.on(getContext(), Features.CLEAR_BLOCKS);
        bigHeader = Features.on(getContext(), Features.BIG_HEADER);
    }

    /**
     * Only events set to all day live in the strip above the hour grid. One with a start and an end time
     * is drawn at those hours, however many days it covers, unless the user switched that off.
     */
    private boolean inStrip(CalendarEvent ev) {
        return ev.allDay || ev.isMultiDay() && !timedOnGrid;
    }

    private boolean isSingleDay() {
        return columnCount == 1;
    }

    /** Shows the zoom and time range last used, unless this view is already showing them. */
    private void restoreViewport() {
        flushViewport();
        float zoom = AppPrefs.getHourHeightDp(getContext(), isSingleDay());
        float top = AppPrefs.getTimelineTopMinute(getContext(), isSingleDay());
        if (scrollYOffset >= 0f && zoom == hourHeightDp && top == topMinute) return;
        scroller.abortAnimation();
        hourHeightDp = zoom;
        topMinute = top;
        applyTopMinute();
    }

    private void applyTopMinute() {
        scrollYOffset = 0f;
        // Without a size yet, onSizeChanged() places it.
        if (!isFullDayFit() && getHeight() > 0) {
            scrollYOffset = clampScroll(topMinute / 60f * getEffectiveHourPx());
        }
    }

    /** Call after the user zoomed or scrolled; written to storage once the movement settles. */
    private void rememberViewport() {
        topMinute = isFullDayFit() ? 0f : Math.max(0f, scrollYOffset) / getEffectiveHourPx() * 60f;
        viewportDirty = true;
        removeCallbacks(saveViewportRunnable);
        postDelayed(saveViewportRunnable, 250L);
    }

    private void flushViewport() {
        removeCallbacks(saveViewportRunnable);
        if (!viewportDirty) return;
        viewportDirty = false;
        AppPrefs.setTimelineViewport(getContext(), isSingleDay(), hourHeightDp, topMinute);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) flushViewport();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (h > 0) {
            applyTopMinute();
            rebuildEventGeometry();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPendingLongPress();
        removeCallbacks(dragAutoScrollRunnable);
        flushViewport();
        recycleVelocityTracker();
        super.onDetachedFromWindow();
    }

    @Override
    public void computeScroll() {
        boolean needsInvalidate = false;
        if (scroller.computeScrollOffset()) {
            scrollYOffset = clampScroll(scroller.getCurrY());
            rememberViewport();
            needsInvalidate = true;
        }
        if (horizAnimating) {
            if (horizScroller.computeScrollOffset()) {
                int currX = horizScroller.getCurrX();
                int step = currX - lastHorizScrollerX;
                lastHorizScrollerX = currX;
                horizScrollPx += step;
                if (isFreeDayScroll()) {
                    normalizeFreeHorizScroll();
                }
                needsInvalidate = true;
            }
            if (horizScroller.isFinished()) {
                horizAnimating = false;
                settleHorizontalScroll();
                needsInvalidate = true;
            }
        }
        if (needsInvalidate) {
            postInvalidateOnAnimation();
        }
    }

    private boolean isFreeDayScroll() {
        return columnCount < 7;
    }

    private float getColumnWidth() {
        return Math.max(1f, (getWidth() - getGutterWidth() - getRightPadding()) / columnCount);
    }

    private void normalizeFreeHorizScroll() {
        float colW = getColumnWidth();
        if (colW <= 1f) return;
        int wholeDays = (int) (horizScrollPx / colW);
        if (wholeDays != 0) {
            startDate = startDate.plusDays(wholeDays);
            horizScrollPx -= wholeDays * colW;
            rebuildEventGeometry();
            if (listener != null) {
                listener.onVisibleStartDateChanged(startDate, false);
            }
        }
    }

    private void settleHorizontalScroll() {
        float colW = getColumnWidth();
        if (colW > 1f) {
            int remDays = Math.round(horizScrollPx / colW);
            if (remDays != 0) {
                startDate = startDate.plusDays(remDays);
            }
        }
        horizScrollPx = 0f;
        rebuildEventGeometry();
        if (listener != null) {
            int totalDelta = (int) (startDate.toEpochDay() - gestureBaseStartDate.toEpochDay());
            listener.onVisibleStartDateChanged(startDate, true);
            if (floatingMode && totalDelta != 0) {
                listener.onSwipePeriod(totalDelta);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();

        // Active event drag mode takes exclusive ownership of touch stream
        if (isDraggingEvent) {
            switch (action) {
                case MotionEvent.ACTION_MOVE:
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                    updateDragTargetFromPoint(lastTouchX, lastTouchY);
                    removeCallbacks(dragAutoScrollRunnable);
                    post(dragAutoScrollRunnable);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    finishEventDrag(true);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    finishEventDrag(false);
                    return true;
                default:
                    return true;
            }
        }

        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
        velocityTracker.addMovement(event);

        scaleDetector.onTouchEvent(event);
        boolean gHandled = gestureDetector.onTouchEvent(event);

        if (action == MotionEvent.ACTION_DOWN) {
            if (horizAnimating) {
                horizScroller.abortAnimation();
                horizAnimating = false;
                if (isFreeDayScroll()) {
                    normalizeFreeHorizScroll();
                }
            }
            gestureBaseStartDate = startDate;
            downX = event.getX();
            downY = event.getY();
            lastTouchX = downX;
            lastTouchY = downY;
            swipingHorizontally = false;
            if (floatingMode && getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            scheduleLongPressIfOnEvent(downX, downY);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelPendingLongPress();
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        } else if (action == MotionEvent.ACTION_MOVE && !scaleDetector.isInProgress()) {
            float x = event.getX();
            float y = event.getY();
            float dxFromDown = x - downX;
            float dyFromDown = y - downY;

            if (longPressScheduled && Math.hypot(dxFromDown, dyFromDown) > dp(10f)) {
                cancelPendingLongPress();
            }

            if (!swipingHorizontally
                    && Math.abs(dxFromDown) > dp(12f)
                    && Math.abs(dxFromDown) > Math.abs(dyFromDown) * 1.25f) {
                swipingHorizontally = true;
                cancelPendingLongPress();
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }

            if (swipingHorizontally) {
                float stepDx = x - lastTouchX;
                lastTouchX = x;
                lastTouchY = y;
                horizScrollPx -= stepDx;
                if (isFreeDayScroll() && !floatingMode) {
                    normalizeFreeHorizScroll();
                } else {
                    float maxSpan = getColumnWidth() * (floatingMode ? 1.15f : 7f);
                    horizScrollPx = Math.max(-maxSpan, Math.min(maxSpan, horizScrollPx));
                }
                invalidate();
                return true;
            }
            lastTouchX = x;
            lastTouchY = y;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelPendingLongPress();
            if (swipingHorizontally) {
                swipingHorizontally = false;
                float vx = 0f;
                if (action == MotionEvent.ACTION_UP && velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000, dp(3400f));
                    vx = velocityTracker.getXVelocity();
                }
                recycleVelocityTracker();
                animateHorizontalSnap(vx, action == MotionEvent.ACTION_CANCEL);
                return true;
            }
            recycleVelocityTracker();
        }
        return gHandled || super.onTouchEvent(event);
    }

    private void animateHorizontalSnap(float velocityX, boolean canceled) {
        float colW = getColumnWidth();
        if (colW <= 1f) {
            horizScrollPx = 0f;
            invalidate();
            return;
        }

        int targetDays;
        if (canceled) {
            targetDays = 0;
        } else if (floatingMode) {
            if (Math.abs(velocityX) > dp(240f)) {
                targetDays = velocityX < 0 ? 1 : -1;
            } else if (Math.abs(horizScrollPx) > colW * 0.24f) {
                targetDays = horizScrollPx > 0 ? 1 : -1;
            } else {
                targetDays = 0;
            }
        } else if (isFreeDayScroll()) {
            // Free 1-day granularity for 3-Day & 1-Day views!
            if (Math.abs(velocityX) > dp(260f)) {
                float projectedPx = horizScrollPx - velocityX * 0.24f;
                float maxFlingPx = colW * 9f;
                projectedPx = Math.max(-maxFlingPx, Math.min(maxFlingPx, projectedPx));
                targetDays = Math.round(projectedPx / colW);
                if (targetDays == 0) {
                    targetDays = velocityX < 0 ? 1 : -1;
                }
            } else {
                targetDays = Math.round(horizScrollPx / colW);
            }
        } else {
            // 7-Day Week view snaps cleanly by ±7 days (1 full week)
            if (Math.abs(velocityX) > dp(260f)) {
                targetDays = velocityX < 0 ? 7 : -7;
            } else if (Math.abs(horizScrollPx) > colW * 1.35f) {
                targetDays = horizScrollPx > 0 ? 7 : -7;
            } else {
                targetDays = 0;
            }
        }

        int startX = Math.round(horizScrollPx);
        int destX = Math.round(targetDays * colW);
        int deltaX = destX - startX;
        if (Math.abs(deltaX) <= 1) {
            if (targetDays != 0) {
                startDate = startDate.plusDays(targetDays);
            }
            horizScrollPx = 0f;
            rebuildEventGeometry();
            if (listener != null) {
                int totalDelta = (int) (startDate.toEpochDay() - gestureBaseStartDate.toEpochDay());
                listener.onVisibleStartDateChanged(startDate, true);
                if (floatingMode && totalDelta != 0) {
                    listener.onSwipePeriod(totalDelta);
                }
            }
            invalidate();
            return;
        }

        int duration = Math.min(420, 175 + Math.abs(targetDays) * 40);
        lastHorizScrollerX = startX;
        horizAnimating = true;
        horizScroller.startScroll(startX, 0, deltaX, 0, duration);
        postInvalidateOnAnimation();
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    // ===================== Long-Press Event Drag Logic =====================

    private void scheduleLongPressIfOnEvent(float x, float y) {
        cancelPendingLongPress();
        int holdMs = AppPrefs.getEventDragHoldMs(getContext());
        if (holdMs <= 0) return;

        float gutterW = getGutterWidth();
        float rightPad = getRightPadding();
        float dayHeaderH = getDayHeaderHeight();
        float pinnedH = getPinnedHeaderHeight();
        if (x < gutterW || x > getWidth() - rightPad) return;

        if (y >= dayHeaderH && y < pinnedH) {
            for (int i = allDaySpans.size() - 1; i >= 0; i--) {
                AllDaySpan span = allDaySpans.get(i);
                if (!span.hitRect.isEmpty() && span.hitRect.contains(x, y)) {
                    pendingDragAllDay = span;
                    longPressScheduled = true;
                    postDelayed(longPressRunnable, holdMs);
                    return;
                }
            }
            return;
        }

        if (y >= pinnedH) {
            for (int i = timedBlocks.size() - 1; i >= 0; i--) {
                TimedBlock b = timedBlocks.get(i);
                if (b.contains(x, y)) {
                    if (inStrip(b.event)) return; // is moved in the strip above the hours
                    pendingDragTimed = b;
                    longPressScheduled = true;
                    postDelayed(longPressRunnable, holdMs);
                    return;
                }
            }
        }
    }

    private void cancelPendingLongPress() {
        if (longPressScheduled) {
            removeCallbacks(longPressRunnable);
            longPressScheduled = false;
        }
        pendingDragTimed = null;
        pendingDragAllDay = null;
    }

    private void beginTimedEventDrag(TimedBlock b) {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (!scroller.isFinished()) scroller.abortAnimation();
        if (!horizScroller.isFinished()) {
            horizScroller.abortAnimation();
            horizAnimating = false;
        }

        isDraggingEvent = true;
        draggingAllDay = false;
        draggingEvent = b.event;
        // The block may be a later part of an event that began on an earlier day.
        ZonedDateTime begin = Instant.ofEpochMilli(b.event.beginMillis).atZone(zoneForDraw);
        dragTargetCol = (int) (begin.toLocalDate().toEpochDay() - startDate.toEpochDay());
        dragTargetStartMin = begin.getHour() * 60 + begin.getMinute();

        long rawDurMs = (b.event.hasExplicitEnd && b.event.endMillis > b.event.beginMillis)
                ? (b.event.endMillis - b.event.beginMillis)
                : 3_600_000L;
        dragDurationMin = Math.max(1, Math.round(rawDurMs / 60_000f));

        float touchTimelineMin = ((downY - getPinnedHeaderHeight() + scrollYOffset) / getEffectiveHourPx()) * 60f;
        dragGrabOffsetMin = Math.max(b.event.way == null ? 0f : -b.event.way.travel, Math.min(dragDurationMin,
                (b.col - dragTargetCol) * 1440f + touchTimelineMin - dragTargetStartMin));
        lastHorizontalAutoShiftMs = System.currentTimeMillis();
        invalidate();
    }

    private void beginAllDayEventDrag(AllDaySpan span) {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        isDraggingEvent = true;
        draggingAllDay = true;
        draggingEvent = span.event;
        dragOrigStartEpoch = span.event.startEpochDay;
        dragTargetStartEpoch = dragOrigStartEpoch;
        dragSpanDays = Math.max(0L, span.event.endEpochDay - span.event.startEpochDay);

        float colW = getColumnWidth();
        int grabbedCol = Math.max(0, Math.min(columnCount - 1,
                (int) Math.floor((downX - getGutterWidth() + horizScrollPx) / colW)));
        long grabbedEpoch = startDate.plusDays(grabbedCol).toEpochDay();
        dragGrabColOffset = (int) (grabbedEpoch - span.event.startEpochDay);
        lastHorizontalAutoShiftMs = System.currentTimeMillis();
        invalidate();
    }

    private void updateDragTargetFromPoint(float x, float y) {
        if (!isDraggingEvent || draggingEvent == null) return;
        float gutterW = getGutterWidth();
        float colW = getColumnWidth();
        int hoveredCol = Math.max(0, Math.min(columnCount - 1,
                (int) Math.floor((x - gutterW + horizScrollPx) / colW)));

        if (draggingAllDay) {
            long hoveredEpoch = startDate.plusDays(hoveredCol).toEpochDay();
            long nextStartEpoch = hoveredEpoch - dragGrabColOffset;
            if (nextStartEpoch != dragTargetStartEpoch) {
                dragTargetStartEpoch = nextStartEpoch;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            return;
        }

        if (Math.hypot(x - downX, y - downY) < dp(5f)) {
            return;
        }

        float pinnedH = getPinnedHeaderHeight();
        float rawMin = ((y - pinnedH + scrollYOffset) / getEffectiveHourPx()) * 60f - dragGrabOffsetMin;
        int snappedMin = Math.round(rawMin / 15f) * 15;
        if (draggingEvent.isMultiDay()) {
            hoveredCol += Math.floorDiv(snappedMin, 1440);
            snappedMin = Math.floorMod(snappedMin, 1440);
        } else {
            // The last quarter of an hour from which the event still ends on the same day.
            int maxStartMin = Math.max(0, (1440 - Math.min(1440, dragDurationMin)) / 15 * 15);
            snappedMin = Math.max(0, Math.min(maxStartMin, snappedMin));
        }

        if (hoveredCol != dragTargetCol || snappedMin != dragTargetStartMin) {
            dragTargetCol = hoveredCol;
            dragTargetStartMin = snappedMin;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    private void finishEventDrag(boolean commit) {
        removeCallbacks(dragAutoScrollRunnable);
        CalendarEvent ev = draggingEvent;
        boolean wasAllDay = draggingAllDay;
        int finalCol = dragTargetCol;
        int finalStartMin = dragTargetStartMin;
        long finalStartEpoch = dragTargetStartEpoch;
        long spanDays = dragSpanDays;
        long origStartEpoch = dragOrigStartEpoch;

        isDraggingEvent = false;
        draggingEvent = null;
        recycleVelocityTracker();
        invalidate();

        if (!commit || ev == null || listener == null) return;

        if (wasAllDay) {
            if (finalStartEpoch == origStartEpoch) return;
            LocalDate newStart = LocalDate.ofEpochDay(finalStartEpoch);
            LocalDate newEnd = LocalDate.ofEpochDay(finalStartEpoch + spanDays);
            if (ev.allDay) {
                listener.onEventDragged(ev, true, newStart, newEnd, 0L, 0L);
                return;
            }
            // An event of several days with a start and an end time keeps both.
            long days = finalStartEpoch - origStartEpoch;
            ZonedDateTime begin = Instant.ofEpochMilli(ev.beginMillis).atZone(zoneForDraw).plusDays(days);
            ZonedDateTime end = Instant.ofEpochMilli(ev.endMillis).atZone(zoneForDraw).plusDays(days);
            listener.onEventDragged(ev, false, begin.toLocalDate(), end.toLocalDate(),
                    begin.toInstant().toEpochMilli(), end.toInstant().toEpochMilli());
        } else {
            LocalDate newStartDate = startDate.plusDays(finalCol);
            LocalTime newStartTime = LocalTime.of(finalStartMin / 60, finalStartMin % 60);
            ZonedDateTime newBeginZdt = newStartDate.atTime(newStartTime).atZone(zoneForDraw);
            long origDurMs = (ev.hasExplicitEnd && ev.endMillis > ev.beginMillis)
                    ? (ev.endMillis - ev.beginMillis)
                    : 3_600_000L;
            long newBeginMs = newBeginZdt.toInstant().toEpochMilli();
            long newEndMs = newBeginMs + origDurMs;
            if (Math.abs(newBeginMs - ev.beginMillis) < 60_000L) return;
            LocalDate newEndDate = Instant.ofEpochMilli(newEndMs).atZone(zoneForDraw).toLocalDate();
            listener.onEventDragged(ev, false, newStartDate, newEndDate, newBeginMs, newEndMs);
        }
    }

    // ===================== Geometry & Layout =====================

    private void scrollByVertical(float dy) {
        if (getMaxVerticalScroll() <= 0) return;
        scrollYOffset = clampScroll(scrollYOffset + dy);
        rememberViewport();
        invalidate();
    }

    private float getViewportHeight() {
        return Math.max(1f, getHeight() - getPinnedHeaderHeight());
    }

    /** Exact pixel height per hour so 00:00–24:00 fills 100% of the viewport with zero dead space. */
    private float getFitHourPx() {
        if (getHeight() <= 0) return dp(25f);
        return Math.max(dp(16f), getViewportHeight() / 24f);
    }

    private float getEffectiveHourPx() {
        float fitPx = getFitHourPx();
        if (hourHeightDp <= 0f) {
            return fitPx;
        }
        return Math.max(fitPx, dp(hourHeightDp));
    }

    private int getMaxVerticalScroll() {
        if (getHeight() <= 0 || isFullDayFit()) return 0;
        float contentH = getEffectiveHourPx() * 24f;
        return Math.max(0, Math.round(contentH - getViewportHeight()));
    }

    private float clampScroll(float raw) {
        return Math.max(0f, Math.min(getMaxVerticalScroll(), raw));
    }

    private float getGutterWidth() {
        return Math.max(dp(46f), sp(10.6f) * 2.75f + dp(9f));
    }

    private float getRightPadding() {
        return floatingMode ? dp(10f) : dp(3f);
    }

    private float getDayHeaderHeight() {
        return compactDayHeader ? dp(4f) : headerPx(52f);
    }

    private float headerTextScale() {
        float phone = getResources().getDisplayMetrics().scaledDensity / getResources().getDisplayMetrics().density;
        return Math.min(phone, bigHeader ? 1.6f : 1f);
    }

    /** A distance inside the date header, which grows together with its text. */
    private float headerPx(float v) {
        return dp(v) * Math.max(1f, headerTextScale());
    }

    private float laneStep() {
        return Math.max(dp(21.5f), eventSp(11f) * 1.45f + dp(2.3f));
    }

    /** Event text size: follows the phone's font size as far as the column still holds a few characters. */
    private float eventSp(float v) {
        float phone = getResources().getDisplayMetrics().scaledDensity / getResources().getDisplayMetrics().density;
        float limit = columnCount >= 7 ? 1.25f : (columnCount >= 3 ? 1.5f : 2f);
        return dp(v) * (clearBlocks ? Math.min(phone, limit) : phone);
    }

    /** Hide the weekday/date header row (used by the floating single-day popup, which has its own). */
    public void setCompactDayHeader(boolean compact) {
        this.compactDayHeader = compact;
        invalidate();
    }

    private int getVisibleAllDayLanes() {
        if (maxAllDayLaneUsed == 0) return 0;
        int cap = !allDayExpanded ? collapsedLanes()
                : Math.max(8, (int) (getHeight() * 0.5f / laneStep()));
        return Math.min(maxAllDayLaneUsed, cap);
    }

    /** A fourth row takes no more room than the "+1" that would stand for it. */
    private int collapsedLanes() {
        return maxAllDayLaneUsed == 4 ? 4 : 3;
    }

    private float getAllDayAreaHeight() {
        int lanes = getVisibleAllDayLanes();
        if (lanes == 0) return 0f;
        boolean hasHidden = maxAllDayLaneUsed > lanes;
        return lanes * laneStep() + (hasHidden ? Math.max(dp(16f), eventSp(11f) * 1.45f) : dp(4f));
    }

    private float getPinnedHeaderHeight() {
        return getDayHeaderHeight() + getAllDayAreaHeight();
    }

    private void rebuildEventGeometry() {
        allDaySpans.clear();
        timedBlocks.clear();
        maxAllDayLaneUsed = 0;

        int marginCols = (columnCount == 7) ? 7 : 5;
        minRenderCol = -marginCols;
        maxRenderCol = columnCount - 1 + marginCols;
        int totalCols = maxRenderCol - minRenderCol + 1;
        if (colOverflowCounts.length < totalCols) {
            colOverflowCounts = new int[totalCols];
        }
        for (int i = 0; i < totalCols; i++) colOverflowCounts[i] = 0;

        long minEpoch = startDate.plusDays(minRenderCol).toEpochDay();
        long maxEpoch = startDate.plusDays(maxRenderCol).toEpochDay();
        long baseEpoch = startDate.toEpochDay();
        ZoneId zone = ZoneId.systemDefault();

        // 1. All-Day Events across [minRenderCol, maxRenderCol]
        List<AllDaySpan> rawAllDay = new ArrayList<>();
        for (CalendarEvent ev : events) {
            if (ev.endEpochDay < minEpoch || ev.startEpochDay > maxEpoch) continue;
            if (inStrip(ev)) {
                int sCol = (int) Math.max(minRenderCol, ev.startEpochDay - baseEpoch);
                int eCol = (int) Math.min(maxRenderCol, ev.endEpochDay - baseEpoch);
                rawAllDay.add(new AllDaySpan(ev, sCol, eCol));
            }
        }
        rawAllDay.sort((a, b) -> {
            int rCmp = Integer.compare(a.event.calendarSortRank, b.event.calendarSortRank);
            if (rCmp != 0) return rCmp;
            int c1 = Integer.compare(a.startCol, b.startCol);
            if (c1 != 0) return c1;
            return Integer.compare(b.endCol - b.startCol, a.endCol - a.startCol);
        });

        // What is on screen picks its row first; the days waiting on either side fill what is left.
        List<List<AllDaySpan>> lanes = new ArrayList<>();
        for (boolean onScreen : new boolean[]{true, false}) {
            for (AllDaySpan span : rawAllDay) {
                if (onScreen != (span.endCol >= 0 && span.startCol < columnCount)) continue;
                int lane = 0;
                while (lane < lanes.size() && overlapsAny(lanes.get(lane), span)) lane++;
                if (lane == lanes.size()) lanes.add(new ArrayList<>());
                lanes.get(lane).add(span);
                span.lane = lane;
                allDaySpans.add(span);
                if (onScreen) maxAllDayLaneUsed = Math.max(maxAllDayLaneUsed, lane + 1);
            }
        }

        // 2. Timed Events across [minRenderCol, maxRenderCol]; one of several days gets a block on each of them
        for (int col = minRenderCol; col <= maxRenderCol; col++) {
            LocalDate day = startDate.plusDays(col);
            long dayStartMs = day.atStartOfDay(zone).toInstant().toEpochMilli();
            long dayEndMs = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();

            List<TimedBlock> dayList = new ArrayList<>();
            for (CalendarEvent ev : events) {
                long leave = ev.way == null ? ev.beginMillis : ev.way.leaveAt(ev.beginMillis);
                if (leave < ev.beginMillis && (inStrip(ev) || ev.beginMillis >= dayEndMs)) {
                    // The way without its event below it, such as before midnight.
                    long from = Math.max(leave, dayStartMs);
                    long to = Math.min(ev.beginMillis, dayEndMs);
                    if (from < to) {
                        float end = (to - dayStartMs) / 60_000f;
                        TimedBlock way = new TimedBlock(ev, col, end, end);
                        way.wayStart = (from - dayStartMs) / 60_000f;
                        way.wayOnly = true;
                        dayList.add(way);
                    }
                }
                if (inStrip(ev)) continue;
                for (long[] part : EndsOnly.parts(ev)) {
                    if (part[1] <= dayStartMs && part[0] < dayStartMs) continue;
                    if (part[0] >= dayEndMs) continue;

                    long clampedStart = Math.max(dayStartMs, part[0]);
                    long rawEnd = ev.hasExplicitEnd && part[1] > part[0] ? part[1] : part[0] + 3_600_000L;
                    // Real lengths, so that short events one after another do not count as overlapping.
                    long minLength = clearBlocks ? 60_000L : 1_500_000L;
                    long clampedEnd = Math.min(dayEndMs, Math.max(clampedStart + minLength, rawEnd));

                    LocalTime st = Instant.ofEpochMilli(clampedStart).atZone(zone).toLocalTime();
                    float startMin = st.getHour() * 60f + st.getMinute();
                    float durationMin = Math.max(clearBlocks ? 1f : 24f, (clampedEnd - clampedStart) / 60_000f);
                    float endMin = Math.min(1440f, startMin + durationMin);

                    TimedBlock block = new TimedBlock(ev, col, startMin, endMin);
                    block.lastHour = part[0] > ev.beginMillis;
                    if (part[0] == ev.beginMillis && ev.beginMillis >= dayStartMs) {
                        block.wayStart = Math.max(0f, startMin - (ev.beginMillis - leave) / 60_000f);
                    }
                    dayList.add(block);
                }
            }

            dayList.sort((a, b) -> {
                int c = Float.compare(a.wayStart, b.wayStart);
                if (c != 0) return c;
                return Float.compare(b.endMin, a.endMin);
            });

            float textMin = clearBlocks ? 60f * dp(13f) / getEffectiveHourPx() : 0f;
            // Side by side leaves room for the names of short events, unless the columns get too narrow.
            if (packColumnOverlaps(dayList, textMin) * getColumnWidth() < dp(40f)) {
                packColumnOverlaps(dayList, 0f);
            }
            if (clearBlocks) measureRoomBelow(dayList);
            timedBlocks.addAll(dayList);
        }
    }

    /**
     * What fits on the strip for the way there, or null when nothing does. A week is too narrow for any text.
     * Sets the size of the letters.
     */
    private String wayText(TimedBlock b, float width, float height) {
        if (columnCount >= 7) return null;
        float size = Math.min(eventSp(12f), height * 0.72f);
        if (size < dp(9f)) return null;
        wayPaint.setTextSize(size);
        TravelTime way = b.event.way;
        // On the day before, the time needs no "前一天".
        String whole = way.describe(b.wayOnly ? way.leaveAt(b.event.beginMillis) : b.event.beginMillis,
                b.event.beginMillis, zoneForDraw);
        String[] texts = columnCount > 1 ? new String[]{TravelTime.minutes(way.travel)}
                : b.wayOnly ? new String[]{whole + " · " + b.event.shownTitle(), whole, TravelTime.minutes(way.travel)}
                : new String[]{whole, TravelTime.minutes(way.travel)};
        float room = width - dp(8f);
        for (String text : texts) {
            if (WayStrip.labelWidth(text, wayPaint, dp(1f)) <= room) return text;
        }
        return null;
    }

    private void drawWay(Canvas canvas, TimedBlock b, float left, float top, float right, float bottom) {
        int color = AppTheme.displayEventColor(b.event.color, palette);
        // The event is painted over the lower end, so that its round corners show no gap.
        float under = b.wayOnly ? 0f : dp(5.5f);
        wayStrip.draw(canvas, left, top, right, bottom + under, dp(5.5f), !b.wayOnly || b.startMin >= 1440f,
                color, palette, dp(1f));
        float from = Math.max(top, scrollYOffset);
        String text = wayText(b, right - left, bottom - top);
        if (text == null || bottom - from < wayPaint.getTextSize() * 1.3f) return;
        wayStrip.label(canvas, WayStrip.icon(b.event.way), text, left + dp(4f), (from + bottom) * 0.5f, wayPaint,
                color, palette, dp(1f));
    }

    /** Also tells about the other end, as the time between is not drawn. */
    private String endsOnlyTime(TimedBlock b) {
        String begin = CalendarEvent.formatHm(b.event.beginMillis, zoneForDraw);
        String end = CalendarEvent.formatHm(b.event.endMillis, zoneForDraw);
        if (columnCount > 1) return b.lastHour ? "到 " + end : begin + " 起";
        return b.lastHour ? "到 " + end + " 結束（" + begin + " 開始）" : begin + " 開始（到 " + end + "）";
    }

    private static boolean overlapsAny(List<AllDaySpan> lane, AllDaySpan span) {
        for (AllDaySpan other : lane) {
            if (other.startCol <= span.endCol && span.startCol <= other.endCol) return true;
        }
        return false;
    }

    private static void measureRoomBelow(List<TimedBlock> day) {
        for (TimedBlock b : day) {
            float left = (float) b.subCol / b.totalSubCols;
            float right = (float) (b.subCol + b.spanSubCols) / b.totalSubCols;
            for (TimedBlock below : day) {
                if (below == b || below.wayStart < b.endMin - 0.5f || below.wayStart >= b.roomEndMin) continue;
                float l = (float) below.subCol / below.totalSubCols;
                float r = (float) (below.subCol + below.spanSubCols) / below.totalSubCols;
                if (l < right - 0.001f && r > left + 0.001f) b.roomEndMin = below.wayStart;
            }
        }
    }

    /** Returns the width of the narrowest block, as a part of the day's column. */
    private static float packColumnOverlaps(List<TimedBlock> blocks, float minMinutes) {
        for (TimedBlock b : blocks) {
            b.packEnd = b.wayOnly ? b.endMin : Math.min(1440f, Math.max(b.endMin, b.startMin + minMinutes));
        }
        List<TimedBlock> cluster = new ArrayList<>();
        float clusterMaxEnd = -1f;
        for (TimedBlock b : blocks) {
            if (!cluster.isEmpty() && b.wayStart >= clusterMaxEnd) {
                assignClusterSubColumns(cluster);
                cluster.clear();
                clusterMaxEnd = -1f;
            }
            cluster.add(b);
            if (b.packEnd > clusterMaxEnd) clusterMaxEnd = b.packEnd;
        }
        if (!cluster.isEmpty()) {
            assignClusterSubColumns(cluster);
        }
        float narrowest = 1f;
        for (TimedBlock b : blocks) narrowest = Math.min(narrowest, (float) b.spanSubCols / b.totalSubCols);
        return narrowest;
    }

    private static void assignClusterSubColumns(List<TimedBlock> cluster) {
        List<Float> colEnds = new ArrayList<>();
        for (TimedBlock b : cluster) {
            int chosen = -1;
            for (int i = 0; i < colEnds.size(); i++) {
                if (colEnds.get(i) <= b.wayStart + 0.5f) {
                    chosen = i;
                    colEnds.set(i, b.packEnd);
                    break;
                }
            }
            if (chosen < 0) {
                chosen = colEnds.size();
                colEnds.add(b.packEnd);
            }
            b.subCol = chosen;
        }
        int total = Math.max(1, colEnds.size());
        for (TimedBlock b : cluster) {
            b.totalSubCols = total;
            int span = 1;
            for (int nextCol = b.subCol + 1; nextCol < total; nextCol++) {
                boolean blocked = false;
                for (TimedBlock other : cluster) {
                    if (other.subCol == nextCol
                            && other.wayStart < b.packEnd - 0.5f
                            && other.packEnd > b.wayStart + 0.5f) {
                        blocked = true;
                        break;
                    }
                }
                if (blocked) break;
                span++;
            }
            b.spanSubCols = span;
        }
    }

    /** For a block too low or too narrow for normal text: smaller letters, or one below the other. */
    private void drawCrampedTitle(Canvas canvas, String title, int color,
            float left, float top, float right, float bottom) {
        float normal = eventTitlePaint.getTextSize();
        eventTitlePaint.setColor(color);
        canvas.save();
        canvas.clipRect(left, top, right, bottom);
        float width = right - left;
        float height = bottom - top;
        if (width >= normal * 2.2f || height < normal * 2f) {
            eventTitlePaint.setTextSize(Math.min(normal, height * 0.84f));
            Paint.FontMetrics fm = eventTitlePaint.getFontMetrics();
            int fits = eventTitlePaint.breakText(title, true, width - dp(3f), null);
            canvas.drawText(title, 0, fits, left + dp(2f), top + (height - fm.ascent - fm.descent) * 0.5f,
                    eventTitlePaint);
        } else if (width >= dp(6f)) {
            eventTitlePaint.setTextSize(Math.min(normal, width));
            float step = eventTitlePaint.getTextSize() * 1.12f;
            float y = top + dp(1.5f) - eventTitlePaint.getFontMetrics().ascent;
            for (int i = 0; i < title.length() && y - step < bottom - step * 0.6f; ) {
                int cp = title.codePointAt(i);
                String ch = new String(Character.toChars(cp));
                i += ch.length();
                if (Character.isWhitespace(cp)) continue;
                canvas.drawText(ch, left + (width - eventTitlePaint.measureText(ch)) * 0.5f, y, eventTitlePaint);
                y += step;
            }
        }
        canvas.restore();
        eventTitlePaint.setTextSize(normal);
    }

    /** The ground of the event under the finger, in {@link #tmpRect}. */
    private void drawLifted(Canvas canvas, float radius) {
        int color = AppTheme.displayEventColor(draggingEvent.color, palette);
        if (draggingEvent.tentative) {
            wayStrip.draw(canvas, tmpRect.left, tmpRect.top, tmpRect.right, tmpRect.bottom, radius, false, color,
                    palette, dp(1f));
        } else {
            FrostedColor.block(canvas, tmpRect, radius, draggingEvent.color, color, palette, false, dp(1f), pillPaint);
        }
    }

    /**
     * An event whose time is not settled: stripes, its text on quiet patches, and either which candidate it is or,
     * for one that stands alone, the 「確定」 button. Leaves the touch areas in the coordinates of the canvas.
     */
    private void drawUnsettled(Canvas canvas, TimedBlock b, int color, float left, float top, float right, float bottom,
                               float textPx, boolean wayTold) {
        CalendarEvent ev = b.event;
        wayStrip.draw(canvas, left, top, right, bottom, dp(5.5f), false, color, palette, dp(1f));
        float from = top < scrollYOffset
                ? Math.min(Math.max(top, bottom - dp(24f)), scrollYOffset + dp(2f)) : top;
        float height = bottom - from;
        float textLeft = left + dp(columnCount >= 7 ? 3f : 5f);
        int textW = (int) (right - textLeft - dp(3f));
        if (textW <= dp(6f) || height < dp(8f)) return;
        int ink = WayStrip.textColor(color, palette);

        // At the bottom: the number of the candidate, or the button. In a wide block both stand beside the text.
        float bottomTaken = 0f;
        float numberPx = eventSp(columnCount >= 7 ? 9f : 10.5f);
        eventSubPaint.setTextSize(numberPx);
        float numberW = ev.holdCount > 1 ? WayStrip.numberWidth(ev, eventSubPaint, dp(1f)) : 0f;
        boolean numberBeside = false;
        if (ev.holdCount > 1) {
            float numberH = WayStrip.numberHeight(numberPx);
            if (textW > numberW + textPx * 12f && height >= numberH + dp(7f)) {
                numberBeside = true;
                wayStrip.number(canvas, ev, right - dp(3.5f), bottom - dp(3.5f), numberPx, eventSubPaint, color, palette,
                        dp(1f));
            } else if (height >= textPx * 1.4f + numberH + dp(6f)) {
                bottomTaken = numberH + dp(3f);
                wayStrip.number(canvas, ev, right - dp(3.5f), bottom - dp(3.5f), numberPx, eventSubPaint, color, palette,
                        dp(1f));
            } else if (textW > numberW + textPx * 3f && height >= numberH) {
                numberBeside = true;
                wayStrip.number(canvas, ev, right - dp(3.5f), from + (height + numberH) * 0.5f, numberPx, eventSubPaint,
                        color, palette, dp(1f));
            }
        } else if (right - left >= dp(230f) && height >= dp(38f)) {
            textW -= (int) dp(106f);
            float middle = Math.max(from + dp(19f), Math.min((from + bottom) * 0.5f, from + dp(38f)));
            drawSettleButton(canvas, b, color, right - dp(104f), middle - dp(16f), right - dp(8f), middle + dp(16f));
        } else if (columnCount <= 3 && right - left >= dp(66f) && height >= textPx * 2.6f + dp(46f)) {
            bottomTaken = dp(41f);
            drawSettleButton(canvas, b, color, left + dp(5f), bottom - dp(39f), right - dp(5f), bottom - dp(5f));
        }

        eventTitlePaint.setTextSize(clearBlocks ? Math.min(textPx, Math.max(dp(8f), height * 0.82f)) : textPx);
        eventTitlePaint.setColor(ink);
        if (numberBeside) textW -= (int) (numberW + dp(4f));
        if (height < dp(12f) || textW < eventTitlePaint.getTextSize() * 2.2f) {
            pillPaint.setColor(WayStrip.patchColor(color, palette));
            canvas.drawRoundRect(textLeft - dp(1f), from + dp(2f), right - dp(3f), bottom - bottomTaken - dp(2f), dp(3f),
                    dp(3f), pillPaint);
            drawCrampedTitle(canvas, ev.shownTitle(), ink, textLeft - dp(1f), from, right - dp(1f), bottom - bottomTaken);
            return;
        }
        float lineH = eventSp(13f) * 1.12f;
        float room = height - bottomTaken - dp(4f);
        boolean oneLine = room < lineH * 2f;
        // As for every other event, the icon can be tapped on its own.
        setStatusRect(b.statusRect, new RectF(left, top, right, bottom), ev, textLeft,
                oneLine ? from + (height - bottomTaken) * 0.5f : from + dp(2.5f) + eventTitlePaint.getTextSize() * 0.6f);
        if (oneLine) {
            float iconW = StatusStage.draw(canvas, stageOf(ev), textLeft, from + (height - bottomTaken) * 0.5f,
                    eventTitlePaint);
            CharSequence ellip = TextUtils.ellipsize(ev.shownTitle(), eventTitlePaint, textW - iconW,
                    TextUtils.TruncateAt.END);
            Paint.FontMetrics fm = eventTitlePaint.getFontMetrics();
            wayStrip.text(canvas, ellip, textLeft + iconW,
                    from + (height - bottomTaken - fm.bottom - fm.top) * 0.5f, eventTitlePaint, color, palette, dp(1f));
            return;
        }
        String title = ev.shownTitle();
        float iconW = StatusStage.width(stageOf(ev), eventTitlePaint);
        if (eventTitlePaint.measureText(title) + iconW > textW) title = Tentative.onOwnLine(title);
        List<String> below = new ArrayList<>();
        if (EndsOnly.isSplit(ev)) {
            below.add(endsOnlyTime(b));
        } else if (columnCount < 7) {
            below.add(ev.formatTimeRange(zoneForDraw));
        }
        // A strip too low for its text: the event says it.
        if (!wayTold && columnCount == 1) below.add(ev.way.describe(ev.beginMillis, zoneForDraw));
        if (!TextUtils.isEmpty(ev.location) && !b.lastHour) {
            below.add((columnCount == 1 ? "📍 " : "") + ev.location.trim());
        }
        if (columnCount == 1 && ev.isNotion() && !TextUtils.isEmpty(ev.statusLabel)) below.add(ev.statusLabel);
        int lines = (int) (room / lineH);
        StringBuilder body = new StringBuilder(title);
        for (String line : below) {
            // What does not even begin to fit must not leave dots behind the mark.
            if (StaticLayout.Builder.obtain(body, 0, body.length(), eventTitlePaint, Math.max(1, textW - (int) iconW))
                    .build().getLineCount() >= lines) break;
            body.append("\n").append(line);
        }
        CharSequence styled = WayStrip.onPatches(StatusStage.prefix(body, stageOf(ev)), color, palette, dp(1f));
        canvas.save();
        canvas.clipRect(left, from + dp(1f), right, bottom - bottomTaken - dp(1f));
        canvas.translate(textLeft, from + dp(2.5f));
        StaticLayout.Builder.obtain(styled, 0, styled.length(), eventTitlePaint, textW)
                .setIncludePad(false)
                .setLineSpacing(dp(1f), 1f)
                .setMaxLines(lines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
                .draw(canvas);
        canvas.restore();
    }

    private void drawSettleButton(Canvas canvas, TimedBlock b, int color, float left, float top, float right,
                                  float bottom) {
        tmpRect.set(left, top, right, bottom);
        pillPaint.setColor(color);
        canvas.drawRoundRect(tmpRect, (bottom - top) * 0.5f, (bottom - top) * 0.5f, pillPaint);
        if (!palette.isMonochrome) FrostedColor.outline(canvas, tmpRect, (bottom - top) * 0.5f, b.event.color, dp(1f));
        eventTitlePaint.setTextSize(Math.min(eventSp(13f), (right - left) * 0.26f));
        eventTitlePaint.setColor(AppTheme.textColorOnPill(color));
        String label = "✓ 確定";
        Paint.FontMetrics fm = eventTitlePaint.getFontMetrics();
        canvas.drawText(label, (left + right - eventTitlePaint.measureText(label)) * 0.5f,
                (top + bottom - fm.ascent - fm.descent) * 0.5f, eventTitlePaint);
        // A little more than what is seen, up to the edge of the block.
        b.settleRect.set(left - dp(5f), top - dp(5f), right + dp(5f), bottom + dp(5f));
    }

    private void clickEvent(CalendarEvent event, boolean onStatus) {
        if (listener == null) return;
        if (onStatus) {
            listener.onStatusClicked(event);
        } else {
            listener.onEventClicked(event);
        }
    }

    /** Touch area around a status icon: bigger than the icon, but never most of the event. */
    private void setStatusRect(RectF out, RectF hit, CalendarEvent event, float iconLeft, float centerY) {
        out.setEmpty();
        if (hit.isEmpty() || stageOf(event) == StatusStage.NONE || TextUtils.isEmpty(event.notionPageId)) return;
        float right = iconLeft + StatusStage.width(stageOf(event), eventTitlePaint)
                + dp(columnCount >= 7 ? 2f : 10f);
        out.set(hit.left, Math.max(hit.top, centerY - dp(20f)),
                Math.min(right, hit.left + hit.width() * 0.6f), Math.min(hit.bottom, centerY + dp(20f)));
    }

    private void handleSingleTap(float x, float y) {
        float gutterW = getGutterWidth();
        float rightPad = getRightPadding();
        float dayHeaderH = getDayHeaderHeight();
        float pinnedH = getPinnedHeaderHeight();

        // 1. Toggle expand/collapse on All-Day chevron or tap an All-Day event pill
        if (y >= dayHeaderH && y < pinnedH) {
            if (x < gutterW && maxAllDayLaneUsed > collapsedLanes()) {
                allDayExpanded = !allDayExpanded;
                invalidate();
                return;
            }
            for (int i = allDaySpans.size() - 1; i >= 0; i--) {
                AllDaySpan span = allDaySpans.get(i);
                if (!span.hitRect.isEmpty() && span.hitRect.contains(x, y)) {
                    clickEvent(span.event, span.statusRect.contains(x, y));
                    return;
                }
            }
            if (maxAllDayLaneUsed > collapsedLanes()) {
                allDayExpanded = !allDayExpanded;
                invalidate();
            }
            return;
        }

        if (x < gutterW || x > getWidth() - rightPad) return;
        float colW = getColumnWidth();
        int col = (int) Math.floor((x - gutterW + horizScrollPx) / colW);
        LocalDate date = startDate.plusDays(col);

        // 2. Day header tap
        if (y < dayHeaderH) {
            if (listener != null) listener.onDayHeaderClicked(date);
            return;
        }

        // 3. Timed event block tap (iterate reverse for top-most Z order)
        for (int i = timedBlocks.size() - 1; i >= 0; i--) {
            TimedBlock b = timedBlocks.get(i);
            if (b.contains(x, y)) {
                if (listener != null && b.settleRect.contains(x, y)) listener.onSettleClicked(b.event);
                else clickEvent(b.event, b.statusRect.contains(x, y));
                return;
            }
        }

        // 4. Empty slot tap -> quick add event starting at that part of the hour
        float timelineY = (y - pinnedH) + scrollYOffset;
        int slot = Features.slotMinutes(getContext());
        int minute = (int) (timelineY / getEffectiveHourPx() * 60f) / slot * slot;
        if (listener != null) {
            listener.onEmptySlotClicked(date, Math.max(0, Math.min(1440 - slot, minute)));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        bgPaint.setColor(palette.bgCanvas);
        canvas.drawRect(0, 0, w, h, bgPaint);

        float gutterW = getGutterWidth();
        float rightPad = getRightPadding();
        float gridRightEdge = w - rightPad;
        float colW = getColumnWidth();
        float dayHeaderH = getDayHeaderHeight();
        float pinnedH = getPinnedHeaderHeight();
        float viewportH = Math.max(1f, h - pinnedH);
        float hourPx = getEffectiveHourPx();
        scrollYOffset = isFullDayFit() ? 0f : clampScroll(Math.max(0f, scrollYOffset));
        LocalDate today = LocalDate.now();

        int firstVisCol = Math.max(minRenderCol, (int) Math.floor(horizScrollPx / colW) - 1);
        int lastVisCol = Math.min(maxRenderCol, (int) Math.ceil((horizScrollPx + (gridRightEdge - gutterW)) / colW) + 1);

        // ================= 1A. PINNED LEFT TIME GUTTER (00:00 – 24:00) =================
        canvas.save();
        canvas.clipRect(0, pinnedH, gutterW, h);
        canvas.translate(0f, pinnedH - scrollYOffset);

        timeGutterPaint.setTextSize(Math.min(hourPx * 0.8f, hourPx < dp(29f) ? sp(9.6f) : sp(10.6f)));
        timeGutterPaint.setColor(palette.textSecondary);
        Paint.FontMetrics gFm = timeGutterPaint.getFontMetrics();
        float labelHalfH = (-gFm.ascent - gFm.descent) * 0.5f;
        // Midnight's label sits inside the grid; its neighbour gives way when they would touch.
        boolean crampedEnds = 2.5f * labelHalfH + (gFm.descent - gFm.ascent) * 0.5f + dp(2f) > hourPx;
        for (int hr = 0; hr <= 24; hr++) {
            if (crampedEnds && (hr == 1 || hr == 23)) continue;
            float baseline;
            if (hr == 0) {
                baseline = -gFm.ascent + dp(2f);
            } else if (hr == 24) {
                baseline = 24f * hourPx - gFm.descent - dp(1.5f);
            } else {
                baseline = hr * hourPx + labelHalfH;
            }
            if (baseline + gFm.ascent < scrollYOffset - dp(1f)
                    || baseline + gFm.descent > scrollYOffset + viewportH + dp(1f)) {
                continue;
            }
            canvas.drawText(String.format(Locale.US, "%02d:00", hr),
                    gutterW - dp(6f), baseline, timeGutterPaint);
        }
        canvas.restore();

        // ================= 1B. SCROLLABLE DAY COLUMNS & TIMED EVENTS =================
        canvas.save();
        canvas.clipRect(gutterW, pinnedH, gridRightEdge, h);
        canvas.translate(-horizScrollPx, pinnedH - scrollYOffset);

        // Flat day columns with hairline hour rules; today's column carries a faint accent wash.
        float gridTop = Math.max(0f, scrollYOffset);
        float gridBottom = Math.min(24f * hourPx, scrollYOffset + viewportH);
        for (int c = firstVisCol; c <= lastVisCol; c++) {
            float left = gutterW + c * colW;
            boolean tintToday = columnCount > 1 && !palette.isMonochrome && startDate.plusDays(c).equals(today);
            slotPaint.setColor(tintToday
                    ? AppTheme.blend(palette.nowIndicator, palette.bgCell, 0.07f)
                    : palette.bgCell);
            canvas.drawRect(left, gridTop, left + colW, gridBottom, slotPaint);
        }
        linePaint.setColor(palette.gridBorder);
        linePaint.setStrokeWidth(Math.max(1f, dp(0.75f)));
        for (int c = firstVisCol; c <= lastVisCol; c++) {
            float x = gutterW + c * colW;
            canvas.drawLine(x, gridTop, x, gridBottom, linePaint);
        }
        float gridLeftX = gutterW + firstVisCol * colW;
        float gridRightX = gutterW + (lastVisCol + 1) * colW;
        for (int hr = 1; hr <= 24; hr++) {
            float y = hr * hourPx;
            if (y < gridTop || y > gridBottom) continue;
            canvas.drawLine(gridLeftX, y, gridRightX, y, linePaint);
        }

        boolean compactZoom = hourPx < dp(30f);
        float blockTextPx = eventSp(columnCount >= 7 ? 10.2f : (compactZoom ? 11.2f : 12f));
        eventTitlePaint.setTextSize(blockTextPx);
        eventSubPaint.setTextSize(eventSp(columnCount >= 7 ? 9.5f : 11f));

        for (TimedBlock b : timedBlocks) {
            b.wayRect.setEmpty();
            b.settleRect.setEmpty();
            if (b.col < firstVisCol || b.col > lastVisCol) {
                b.hitRect.setEmpty();
                continue;
            }
            float colLeft = gutterW + b.col * colW + dp(1.6f);
            float usableColW = colW - dp(3.2f);
            float subW = usableColW / b.totalSubCols;

            float left = colLeft + b.subCol * subW + dp(0.6f);
            float right = left + subW * b.spanSubCols - dp(1.2f);
            float top = (b.startMin / 60f) * hourPx + dp(0.8f);
            float minBlockH = Math.min(dp(19f), hourPx * 0.85f);
            float realBottom = (b.endMin / 60f) * hourPx - dp(0.8f);
            float bottom = Math.min(24f * hourPx - dp(0.8f), Math.max(top + dp(2.5f), Math.max(realBottom,
                    Math.min(top + minBlockH, (b.roomEndMin / 60f) * hourPx - dp(0.8f)))));

            float screenLeft = Math.max(gutterW, left - horizScrollPx);
            float screenRight = Math.min(gridRightEdge, right - horizScrollPx);
            boolean isBeingDragged = isDraggingEvent && !draggingAllDay && b.event == draggingEvent;
            boolean wayTold = true;
            if (b.wayStart < b.startMin) {
                float wayTop = (b.wayStart / 60f) * hourPx + dp(0.8f);
                float wayBottom = (b.startMin / 60f) * hourPx + (b.wayOnly ? -dp(0.8f) : dp(0.8f));
                wayTold = wayText(b, right - left, wayBottom - wayTop) != null;
                if (screenRight > screenLeft) {
                    b.wayRect.set(screenLeft, wayTop + pinnedH - scrollYOffset,
                            screenRight, wayBottom + pinnedH - scrollYOffset);
                }
                if (!isBeingDragged && wayBottom > scrollYOffset - dp(6f) && wayTop < scrollYOffset + viewportH) {
                    drawWay(canvas, b, left, wayTop, right, wayBottom);
                }
            }
            if (b.wayOnly) {
                b.hitRect.setEmpty();
                b.statusRect.setEmpty();
                continue;
            }
            if (screenRight > screenLeft) {
                b.hitRect.set(screenLeft, top + pinnedH - scrollYOffset,
                        screenRight, bottom + pinnedH - scrollYOffset);
            } else {
                b.hitRect.setEmpty();
            }

            b.statusRect.setEmpty();
            if (bottom < scrollYOffset - dp(20) || top > scrollYOffset + viewportH + dp(20)) {
                continue;
            }

            int dispTimedColor = AppTheme.displayEventColor(b.event.color, palette);
            tmpRect.set(left, top, right, bottom);
            if (isBeingDragged) {
                pillPaint.setColor((dispTimedColor & 0x00FFFFFF) | 0x4A000000);
                canvas.drawRoundRect(tmpRect, dp(5.5f), dp(5.5f), pillPaint);
            } else if (b.event.tentative) {
                drawUnsettled(canvas, b, dispTimedColor, left, top, right, bottom, blockTextPx, wayTold);
                b.settleRect.offset(-horizScrollPx, pinnedH - scrollYOffset);
                b.statusRect.offset(-horizScrollPx, pinnedH - scrollYOffset);
                eventTitlePaint.setTextSize(blockTextPx);
                continue;
            } else {
                FrostedColor.block(canvas, tmpRect, dp(5.5f), b.event.color, dispTimedColor, palette, false, dp(1f),
                        pillPaint);
            }
            float textLeft = left + dp(4f) + (isBeingDragged ? 0f : AppTheme.drawCalendarStripe(
                    canvas, tmpRect, dp(5.5f), b.event, palette, false, dp(1f), pillPaint));

            float contentTop = (top < scrollYOffset)
                    ? Math.min(Math.max(top, bottom - dp(24f)), scrollYOffset + dp(2f))
                    : top;
            float visibleH = bottom - contentTop;

            int textW = (int) (right - textLeft - dp(3f));
            eventTitlePaint.setTextSize(clearBlocks
                    ? Math.min(blockTextPx, Math.max(dp(8f), visibleH * 0.82f)) : blockTextPx);
            if (clearBlocks && visibleH >= dp(8f)
                    && (visibleH < dp(12f) || textW < eventTitlePaint.getTextSize() * 2.2f)) {
                int ink = AppTheme.textColorOnPill(dispTimedColor);
                drawCrampedTitle(canvas, b.event.shownTitle(), isBeingDragged ? (ink & 0x00FFFFFF) | 0x66000000 : ink,
                        textLeft - dp(3f), contentTop, right - dp(0.6f), bottom);
            } else if (textW > dp(8f) && visibleH >= dp(12f)) {
                int baseTxt = AppTheme.textColorOnPill(dispTimedColor);
                eventTitlePaint.setColor(isBeingDragged ? ((baseTxt & 0x00FFFFFF) | 0x66000000) : baseTxt);
                float iconY = contentTop + (visibleH < dp(29f)
                        ? visibleH * 0.5f : dp(2.2f) + eventTitlePaint.getTextSize() * 0.6f);
                setStatusRect(b.statusRect, b.hitRect, b.event,
                        textLeft - horizScrollPx, iconY + pinnedH - scrollYOffset);
                if (visibleH < dp(29f)) {
                    float iconW = StatusStage.draw(canvas, stageOf(b.event),
                            textLeft, contentTop + visibleH * 0.5f, eventTitlePaint);
                    CharSequence ellip = TextUtils.ellipsize(
                            b.event.shownTitle(), eventTitlePaint, textW - iconW, TextUtils.TruncateAt.END);
                    Paint.FontMetrics fm = eventTitlePaint.getFontMetrics();
                    float baseline = contentTop + (visibleH - fm.bottom - fm.top) * 0.5f;
                    canvas.drawText(ellip, 0, ellip.length(), textLeft + iconW, baseline, eventTitlePaint);
                } else {
                    int boxH = (int) (visibleH - dp(4.5f));
                    int lines = Math.max(1, boxH / Math.max(1, Math.round(eventSp(13f))));
                    String body = b.event.shownTitle();
                    // A strip too low for its text: the event says it.
                    String way = wayTold || columnCount > 1 ? "" : "\n" + b.event.way.describe(b.event.beginMillis, zoneForDraw);
                    if (EndsOnly.isSplit(b.event) && boxH > dp(28f)) {
                        body = body + "\n" + endsOnlyTime(b) + way;
                        if (!b.lastHour && !TextUtils.isEmpty(b.event.location) && boxH > dp(46f)) {
                            body = body + "\n📍 " + b.event.location.trim();
                        }
                    } else if (columnCount == 1 && boxH > dp(28f)) {
                        body = b.event.shownTitle() + "\n" + b.event.formatTimeRange(zoneForDraw) + way;
                        if (!way.isEmpty()) boxH -= Math.round(dp(16f));
                        if (!TextUtils.isEmpty(b.event.location) && boxH > dp(46f)) {
                            body = body + "\n📍 " + b.event.location.trim();
                            if (b.event.isNotion() && !TextUtils.isEmpty(b.event.statusLabel) && boxH > dp(62f)) {
                                body = body + "\n" + b.event.statusLabel;
                            }
                        } else if (b.event.isNotion() && !TextUtils.isEmpty(b.event.statusLabel) && boxH > dp(46f)) {
                            body = body + "\n" + b.event.statusLabel;
                        }
                    } else if (!TextUtils.isEmpty(b.event.location) && boxH > dp(34f)) {
                        body = b.event.shownTitle() + "\n" + b.event.location.trim();
                    } else if (b.event.isNotion() && !TextUtils.isEmpty(b.event.statusLabel) && boxH > dp(34f)) {
                        body = b.event.shownTitle() + "\n" + b.event.statusLabel;
                    }
                    CharSequence styled = StatusStage.prefix(body, stageOf(b.event));
                    canvas.save();
                    canvas.clipRect(textLeft, contentTop + dp(2.2f), textLeft + textW, bottom - dp(2f));
                    canvas.translate(textLeft, contentTop + dp(2.2f));
                    StaticLayout sl = StaticLayout.Builder.obtain(styled, 0, styled.length(), eventTitlePaint, textW)
                            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                            .setIncludePad(false)
                            .setMaxLines(lines)
                            .setEllipsize(TextUtils.TruncateAt.END)
                            .build();
                    sl.draw(canvas);
                    canvas.restore();
                }
            }
        }

        // Live Current-Time Indicator Line + Dot on Today's Column
        for (int c = firstVisCol; c <= lastVisCol; c++) {
            if (startDate.plusDays(c).equals(today)) {
                LocalTime now = LocalTime.now();
                float nowY = ((now.getHour() * 60f + now.getMinute()) / 60f) * hourPx;
                float cLeft = gutterW + c * colW;
                float cRight = cLeft + colW;
                linePaint.setColor(palette.nowIndicator);
                linePaint.setStrokeWidth(dp(1.8f));
                canvas.drawLine(cLeft, nowY, cRight, nowY, linePaint);
                canvas.drawCircle(cLeft + dp(1.5f), nowY, dp(4.5f), linePaint);
                break;
            }
        }

        // Elevated Floating Preview Card when dragging a timed event
        if (isDraggingEvent && !draggingAllDay && draggingEvent != null) {
            // The parts after midnight, on each of the following days
            int overMin = dragTargetStartMin + dragDurationMin - 1440;
            for (int c = dragTargetCol + 1; overMin > 0 && c <= lastVisCol; c++, overMin -= 1440) {
                if (c < firstVisCol) continue;
                float nLeft = gutterW + c * colW + dp(1.5f);
                tmpRect.set(nLeft, 0f, nLeft + colW - dp(3f),
                        Math.max(dp(6f), Math.min(1440, overMin) / 60f * hourPx));
                drawLifted(canvas, dp(6.5f));
            }
            float dLeft = gutterW + dragTargetCol * colW + dp(1.5f);
            float dRight = dLeft + colW - dp(3f);
            float dTop = (dragTargetStartMin / 60f) * hourPx;
            float minDragH = Math.min(dp(20f), hourPx * 0.9f);
            float dBottom = Math.min(24f * hourPx,
                    Math.max(dTop + minDragH, ((dragTargetStartMin + dragDurationMin) / 60f) * hourPx));

            // Soft drop shadow
            tmpRect.set(dLeft + dp(1.5f), dTop + dp(3f), dRight + dp(1.5f), dBottom + dp(3f));
            pillPaint.setColor(0x44000000);
            canvas.drawRoundRect(tmpRect, dp(6.5f), dp(6.5f), pillPaint);

            // Vivid lifted block + crisp highlight border
            int dispDragColor = AppTheme.displayEventColor(draggingEvent.color, palette);
            tmpRect.set(dLeft, dTop, dRight, dBottom);
            drawLifted(canvas, dp(6.5f));
            float dragStripeW = draggingEvent.tentative ? 0f : AppTheme.drawCalendarStripe(
                    canvas, tmpRect, dp(6.5f), draggingEvent, palette, false, dp(1f), pillPaint);
            dragStrokePaint.setColor(palette.isDark ? 0xFFFFFFFF : palette.selectedStroke);
            dragStrokePaint.setStrokeWidth(dp(2f));
            canvas.drawRoundRect(tmpRect, dp(6.5f), dp(6.5f), dragStrokePaint);

            int textW = (int) ((dRight - dLeft) - dp(8f) - dragStripeW);
            float boxH = dBottom - dTop;
            if (textW > dp(8f) && boxH >= dp(12f)) {
                eventTitlePaint.setColor(draggingEvent.tentative ? WayStrip.textColor(dispDragColor, palette)
                        : AppTheme.textColorOnPill(dispDragColor));
                float textCenterY = dTop + Math.min(boxH * 0.5f, dp(12f));
                float iconW = StatusStage.draw(canvas, stageOf(draggingEvent),
                        dLeft + dragStripeW + dp(4f), textCenterY, eventTitlePaint);
                CharSequence ellip = TextUtils.ellipsize(
                        draggingEvent.shownTitle(), eventTitlePaint, textW - iconW, TextUtils.TruncateAt.END);
                Paint.FontMetrics fm = eventTitlePaint.getFontMetrics();
                float baseline = textCenterY - (fm.bottom + fm.top) * 0.5f;
                canvas.drawText(ellip, 0, ellip.length(), dLeft + dragStripeW + dp(4f) + iconW, baseline, eventTitlePaint);
            }
        }

        canvas.restore();

        // ================= 2. PINNED HEADER + ALL-DAY BANNER =================
        bgPaint.setColor(palette.bgAppBar);
        canvas.drawRect(0, 0, w, pinnedH, bgPaint);

        canvas.save();
        canvas.clipRect(gutterW, 0, gridRightEdge, pinnedH);

        float headerText = headerTextScale();
        dowPaint.setTextSize(dp(11.5f) * headerText);
        dayNumPaint.setTextSize(dp(17f) * headerText);
        lunarPaint.setTextSize(dp(10f) * headerText);

        for (int c = firstVisCol; c <= lastVisCol && !compactDayHeader; c++) {
            LocalDate d = startDate.plusDays(c);
            boolean isToday = d.equals(today);
            float cx = gutterW + c * colW + colW * 0.5f - horizScrollPx;

            dowPaint.setColor(isToday ? palette.selectedStroke : palette.textSecondary);
            canvas.drawText(DOW_LABELS[d.getDayOfWeek().getValue() - 1], cx, headerPx(15f), dowPaint);

            float badgeCy = headerPx(34.5f);
            if (isToday) {
                pillPaint.setColor(palette.todayFill);
                canvas.drawCircle(cx, badgeCy, Math.min(headerPx(15.5f), colW * 0.49f), pillPaint);
                dayNumPaint.setColor(palette.todayText);
                lunarPaint.setColor(palette.todayText);
            } else {
                dayNumPaint.setColor(palette.textPrimary);
                lunarPaint.setColor(palette.textSecondary);
            }
            String dayStr = (d.getDayOfMonth() == 1 && !isToday && columnCount <= 3)
                    ? (d.getMonthValue() + "/1")
                    : String.valueOf(d.getDayOfMonth());
            canvas.drawText(dayStr, cx, headerPx(33.5f), dayNumPaint);
            canvas.drawText(LunarCalendarHelper.getDayShort(d), cx, headerPx(45.5f), lunarPaint);
        }

        // All-Day Event Lanes
        int visLanes = getVisibleAllDayLanes();
        int totalCols = maxRenderCol - minRenderCol + 1;
        for (int i = 0; i < totalCols; i++) colOverflowCounts[i] = 0;
        for (AllDaySpan span : allDaySpans) {
            span.hitRect.setEmpty();
            if (span.lane >= visLanes) {
                for (int col = span.startCol; col <= span.endCol; col++) {
                    int idx = col - minRenderCol;
                    if (idx >= 0 && idx < totalCols) colOverflowCounts[idx]++;
                }
                continue;
            }
            float left = gutterW + span.startCol * colW + dp(1.8f) - horizScrollPx;
            float right = gutterW + (span.endCol + 1) * colW - dp(1.8f) - horizScrollPx;
            if (right <= gutterW || left >= gridRightEdge) continue;

            float top = dayHeaderH + span.lane * laneStep() + dp(1f);
            float bottom = top + laneStep() - dp(2.3f);

            span.hitRect.set(Math.max(gutterW, left), top, Math.min(gridRightEdge, right), bottom);
            boolean isBeingDragged = isDraggingEvent && draggingAllDay && span.event == draggingEvent;
            int dispSpanColor = AppTheme.displayEventColor(span.event.color, palette);
            tmpRect.set(left, top, right, bottom);
            if (isBeingDragged) {
                pillPaint.setColor((dispSpanColor & 0x00FFFFFF) | 0x4A000000);
                canvas.drawRoundRect(tmpRect, dp(5f), dp(5f), pillPaint);
            } else if (span.event.tentative) {
                wayStrip.draw(canvas, left, top, right, bottom, dp(5f), false, dispSpanColor, palette, dp(1f));
            } else {
                FrostedColor.block(canvas, tmpRect, dp(5f), span.event.color, dispSpanColor, palette, false, dp(0.7f),
                        pillPaint);
            }
            boolean unsettled = span.event.tentative && !isBeingDragged;
            float spanStripeW = isBeingDragged || unsettled ? 0f : AppTheme.drawCalendarStripe(
                    canvas, tmpRect, dp(5f), span.event, palette, false, dp(1f), pillPaint);

            // Keep spanning all-day title pinned inside the visible left edge
            float textStartX = Math.max(left + spanStripeW + dp(4.5f), gutterW + dp(4.5f));
            float availW = (Math.min(right, gridRightEdge) - dp(4f)) - textStartX;
            if (unsettled && span.event.holdCount > 1 && availW > dp(84f)) {
                eventSubPaint.setTextSize(eventSp(9.5f));
                float numberW = WayStrip.numberWidth(span.event, eventSubPaint, dp(1f));
                wayStrip.number(canvas, span.event, textStartX + availW + dp(1f),
                        (top + bottom + WayStrip.numberHeight(eventSp(9.5f))) * 0.5f, eventSp(9.5f), eventSubPaint,
                        dispSpanColor, palette, dp(1f));
                availW -= numberW + dp(4f);
            }
            span.statusRect.setEmpty();
            if (availW > dp(8f)) {
                eventTitlePaint.setTextSize(eventSp(11f));
                int baseTxt = unsettled ? WayStrip.textColor(dispSpanColor, palette)
                        : AppTheme.textColorOnPill(dispSpanColor);
                eventTitlePaint.setColor(isBeingDragged ? ((baseTxt & 0x00FFFFFF) | 0x66000000) : baseTxt);
                setStatusRect(span.statusRect, span.hitRect, span.event, textStartX, (top + bottom) * 0.5f);
                float iconW = StatusStage.draw(canvas, stageOf(span.event),
                        textStartX, (top + bottom) * 0.5f, eventTitlePaint);
                CharSequence ellip = TextUtils.ellipsize(
                        span.event.shownTitle(), eventTitlePaint, availW - iconW, TextUtils.TruncateAt.END);
                Paint.FontMetrics fm = eventTitlePaint.getFontMetrics();
                float baseline = (top + bottom - fm.bottom - fm.top) * 0.5f;
                if (unsettled) {
                    wayStrip.text(canvas, ellip, textStartX + iconW, baseline, eventTitlePaint, dispSpanColor, palette,
                            dp(1f));
                } else {
                    canvas.drawText(ellip, 0, ellip.length(), textStartX + iconW, baseline, eventTitlePaint);
                }
            }
        }

        if (maxAllDayLaneUsed > visLanes) {
            eventSubPaint.setColor(palette.textPrimary);
            eventSubPaint.setTextSize(eventSp(11f));
            float overflowBaseline = dayHeaderH + visLanes * laneStep() + Math.max(dp(12.5f), eventSp(11f) * 1.15f);
            for (int c = firstVisCol; c <= lastVisCol; c++) {
                int idx = c - minRenderCol;
                if (idx >= 0 && idx < totalCols && colOverflowCounts[idx] > 0) {
                    canvas.drawText("+" + colOverflowCounts[idx],
                            gutterW + c * colW + dp(5f) - horizScrollPx, overflowBaseline, eventSubPaint);
                }
            }
        }

        // Lifted preview for dragged All-Day event
        if (isDraggingEvent && draggingAllDay && draggingEvent != null) {
            long baseEpoch = startDate.toEpochDay();
            float sCol = dragTargetStartEpoch - baseEpoch;
            float eCol = (dragTargetStartEpoch + dragSpanDays) - baseEpoch;
            float dLeft = gutterW + sCol * colW + dp(1.8f) - horizScrollPx;
            float dRight = gutterW + (eCol + 1f) * colW - dp(1.8f) - horizScrollPx;
            float dTop = dayHeaderH + dp(1.5f);
            float dBottom = dTop + dp(19.5f);
            tmpRect.set(dLeft, dTop, dRight, dBottom);
            drawLifted(canvas, dp(5.5f));
            if (!draggingEvent.tentative) {
                AppTheme.drawCalendarStripe(
                        canvas, tmpRect, dp(5.5f), draggingEvent, palette, false, dp(1f), pillPaint);
            }
            dragStrokePaint.setColor(palette.isDark ? 0xFFFFFFFF : palette.selectedStroke);
            dragStrokePaint.setStrokeWidth(dp(1.8f));
            canvas.drawRoundRect(tmpRect, dp(5.5f), dp(5.5f), dragStrokePaint);
        }

        canvas.restore();

        if (maxAllDayLaneUsed > collapsedLanes()) {
            dowPaint.setColor(palette.textPrimary);
            dowPaint.setTextSize(sp(14f));
            canvas.drawText(allDayExpanded ? "⌃" : "⌄",
                    gutterW * 0.5f, pinnedH - dp(5f), dowPaint);
        }

        // Bottom hairline divider under pinned header
        linePaint.setColor(palette.divider);
        linePaint.setStrokeWidth(dp(1f));
        canvas.drawLine(0, pinnedH, w, pinnedH, linePaint);

        // ================= 3. FLOATING TIME TOOLTIP BADGE DURING DRAG =================
        if (isDraggingEvent && draggingEvent != null) {
            String badgeText;
            float badgeCenterX;
            float badgeTopY;
            if (draggingAllDay) {
                LocalDate dStart = LocalDate.ofEpochDay(dragTargetStartEpoch);
                LocalDate dEnd = LocalDate.ofEpochDay(dragTargetStartEpoch + dragSpanDays);
                badgeText = dragSpanDays > 0
                        ? String.format(Locale.TAIWAN, "移至 %d/%d (%s) → %d/%d",
                        dStart.getMonthValue(), dStart.getDayOfMonth(),
                        DOW_LABELS[dStart.getDayOfWeek().getValue() - 1],
                        dEnd.getMonthValue(), dEnd.getDayOfMonth())
                        : String.format(Locale.TAIWAN, "移至 %d/%d (%s) 全天",
                        dStart.getMonthValue(), dStart.getDayOfMonth(),
                        DOW_LABELS[dStart.getDayOfWeek().getValue() - 1]);
                badgeCenterX = Math.max(gutterW + dp(70f), Math.min(gridRightEdge - dp(70f), lastTouchX));
                badgeTopY = pinnedH + dp(6f);
            } else {
                LocalDate dDate = startDate.plusDays(dragTargetCol);
                int sH = dragTargetStartMin / 60;
                int sM = dragTargetStartMin % 60;
                int endTotal = dragTargetStartMin + dragDurationMin;
                int eH = (endTotal / 60) % 24;
                int eM = endTotal % 60;
                LocalDate dEnd = dDate.plusDays(endTotal / 1440);
                String endDay = endTotal <= 1440 ? "" : endTotal < 2880 ? "隔天 "
                        : dEnd.getMonthValue() + "/" + dEnd.getDayOfMonth() + " ";
                badgeText = String.format(Locale.TAIWAN, "%d/%d (%s)  %02d:%02d – %s%02d:%02d",
                        dDate.getMonthValue(), dDate.getDayOfMonth(),
                        DOW_LABELS[dDate.getDayOfWeek().getValue() - 1],
                        sH, sM, endDay, eH, eM);
                float colCenter = gutterW + dragTargetCol * colW + colW * 0.5f - horizScrollPx;
                float blockScreenTop = pinnedH - scrollYOffset + (dragTargetStartMin / 60f) * hourPx;
                float blockScreenBot = blockScreenTop + (dragDurationMin / 60f) * hourPx;
                badgeCenterX = colCenter;
                badgeTopY = (blockScreenTop - dp(28f) >= pinnedH + dp(2f))
                        ? (blockScreenTop - dp(26f))
                        : blockScreenBot + dp(4f);
                // The start may be on another day or scrolled out of sight.
                badgeTopY = Math.max(pinnedH + dp(2f), Math.min(h - dp(28f), badgeTopY));
            }

            dragBadgePaint.setTextSize(sp(11.5f));
            float tw = dragBadgePaint.measureText(badgeText);
            float padX = dp(10f);
            float bh = dp(22f);
            float left = Math.max(dp(6f), Math.min(w - tw - padX * 2f - dp(6f), badgeCenterX - tw * 0.5f - padX));
            tmpRect.set(left, badgeTopY, left + tw + padX * 2f, badgeTopY + bh);
            pillPaint.setColor(palette.isMonochrome ? 0xEE111111 : 0xEE1F1E1D);
            canvas.drawRoundRect(tmpRect, dp(11f), dp(11f), pillPaint);
            dragBadgePaint.setColor(0xFFFFFFFF);
            Paint.FontMetrics bFm = dragBadgePaint.getFontMetrics();
            float bBase = badgeTopY + (bh - bFm.bottom - bFm.top) * 0.5f;
            canvas.drawText(badgeText, tmpRect.centerX(), bBase, dragBadgePaint);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
