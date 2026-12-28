package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Crash-free, group-aware drag-and-drop calendar reorder list shared by:
 * 1) MainActivity's Left Navigation Drawer
 * 2) WidgetConfigActivity's 日曆排序 page, and the settings of one widget or shortcut
 *
 * Capabilities:
 * - Same-database Notion date columns/views are NOT merged; by default they are organized together
 *   inside a Notion Database Group Card (`📁 資料庫名稱`), with individual checkboxes, colors, and sort ranks.
 * - Dragging a Notion Group Header (`≡`) reorders the ENTIRE Notion group among Google/system calendars.
 * - Dragging an item INSIDE a Notion group reorders items within that database group.
 * - Dragging an item PAST the top/bottom of its Notion group (or tapping `↗`) pulls that single Notion
 *   date view OUT of the group so it can be sorted independently anywhere among Google calendars
 *   (and tapping `↩ 歸組` puts a pulled-out Notion view right back into its database group).
 * - Uses pure `translationY` during active touch (`ACTION_MOVE`) and NEVER calls `removeView` inside
 *   touch dispatch, eliminating Android `ViewGroup` touch-target cancellation crashes.
 */
public final class ReorderableCalendarList {

    public static final class CalendarRow {
        public final String key;
        public final boolean isNotion;
        public final CalendarDataRepository.SystemCalendarItem sysCal;
        public final NotionManager.NotionSource notionSrc;
        public final String groupKey;
        public final String groupTitle;
        public final int totalSiblingsInDb;
        public boolean detached;
        public final String title;
        public final String inGroupTitle;
        public final String standaloneSubtitle;
        public final String inGroupSubtitle;
        public final int eventCount;
        public final int rawColor;
        public final boolean synced;
        /** What tells this list apart from others of the same name; "" when its name is the only one. */
        String difference = "";

        CalendarRow(CalendarDataRepository.SystemCalendarItem sysCal) {
            this.key = String.valueOf(sysCal.id);
            this.isNotion = false;
            this.sysCal = sysCal;
            this.notionSrc = null;
            this.groupKey = "";
            this.groupTitle = "";
            this.totalSiblingsInDb = 1;
            this.detached = false;
            this.title = sysCal.displayName;
            this.inGroupTitle = sysCal.displayName;
            String acc = TextUtils.isEmpty(sysCal.accountName) ? "手機本機日曆" : sysCal.accountName;
            this.standaloneSubtitle = sysCal.synced ? acc : (acc + " · 尚未同步");
            this.inGroupSubtitle = this.standaloneSubtitle;
            this.eventCount = 0;
            this.rawColor = sysCal.color;
            this.synced = sysCal.synced;
        }

        CalendarRow(
                Context ctx,
                NotionManager.NotionSource src,
                String resolvedGroupTitle,
                String pureDbTitle,
                int totalSiblingsInDb,
                boolean detached,
                String wsName,
                int evCount) {
            this.key = src.sourceKey;
            this.isNotion = true;
            this.sysCal = null;
            this.notionSrc = src;
            this.groupKey = src.databaseGroupKey();
            this.groupTitle = resolvedGroupTitle;
            this.totalSiblingsInDb = totalSiblingsInDb;
            this.detached = detached;
            this.eventCount = evCount;
            this.title = src.fullTitleWithIcon();

            String propName = TextUtils.isEmpty(src.datePropName) ? "日期" : src.datePropName;
            String ws = TextUtils.isEmpty(wsName) ? "Notion" : ("Notion · " + wsName);

            if (src.isDateColumnSource()) {
                this.inGroupTitle = "🗓️ [日期欄位] " + propName;
                this.inGroupSubtitle = "無篩選（全部項目）· " + evCount + " 筆";
                this.standaloneSubtitle = ws + " · 日期欄位：" + propName + "（全部項目）· " + evCount + " 筆";
            } else {
                String concise = src.displayName == null ? "" : src.displayName.trim();
                if (!TextUtils.isEmpty(pureDbTitle) && concise.startsWith(pureDbTitle)) {
                    String rem = concise.substring(pureDbTitle.length()).trim();
                    if (rem.startsWith("·")) rem = rem.substring(1).trim();
                    if (!rem.isEmpty()) {
                        concise = rem;
                    }
                }
                String vBadge = src.resolvedBadge();
                String baseInGroup = concise.isEmpty() ? this.title : concise;
                this.inGroupTitle = baseInGroup.startsWith(vBadge) ? baseInGroup : (vBadge + " " + baseInGroup);

                String filterSummary = src.resolvedFilterSummary();
                String modeName = NotionManager.viewTypeLabelTw(src.viewType);
                String modeWithHint = !TextUtils.isEmpty(src.layoutHint)
                        ? (modeName + " · " + src.layoutHint)
                        : modeName;

                if (src.hasNoDateColumn()) {
                    String noDate = modeName + " · 此瀏覽模式的資料來源無日期欄位或尚未授權 Integration · 0 筆";
                    this.inGroupSubtitle = noDate;
                    this.standaloneSubtitle = noDate;
                } else if (!TextUtils.isEmpty(filterSummary)) {
                    String extraHint = !TextUtils.isEmpty(src.layoutHint)
                            && src.layoutHint.contains("分組：")
                            ? (" · " + src.layoutHint) : "";
                    this.inGroupSubtitle = filterSummary + extraHint + " · 日期：" + propName + " · " + evCount + " 筆";
                    this.standaloneSubtitle = filterSummary + extraHint + " · 日期：" + propName + " · " + evCount + " 筆";
                } else {
                    this.inGroupSubtitle = modeWithHint + " · 無篩選（" + propName + "）· " + evCount + " 筆";
                    this.standaloneSubtitle = modeWithHint + " · 無篩選（" + propName + "）· " + evCount + " 筆";
                }
            }
            this.rawColor = NotionManager.getSourceColor(ctx, src);
            this.synced = true;
        }

        /** Two rows with the same look need no new views. Also holds what is only seen after a tap. */
        private String look() {
            return TextUtils.join("\n", new Object[]{
                    key, title, inGroupTitle, standaloneSubtitle, inGroupSubtitle, groupKey, groupTitle,
                    totalSiblingsInDb, detached, eventCount, rawColor, synced, difference,
                    sysCal == null ? "" : sysCal.accountName + "\n" + sysCal.accountType + "\n" + sysCal.writable,
                    notionSrc == null ? "" : notionSrc.look()});
        }
    }

    public interface Callbacks {
        boolean isRowChecked(CalendarRow row);
        void onRowCheckedChanged(CalendarRow row, boolean checked);
        void onGroupCheckedChanged(List<CalendarRow> groupRows, boolean checked);
        void onOrderChanged();
        void onCalendarColorClick(CalendarRow row);
        void onNotionGroupColorClick(String groupKey, String groupTitle, List<CalendarRow> groupRows);
        void onNotionRemoveClick(CalendarRow row);
    }

    private ReorderableCalendarList() {
    }

    /**
     * Loads all individual leaf System/Google calendars + individual Notion date views/sources,
     * sorted by the user's saved custom order (with seamless fallback to v3.8.2 groupKey ranks).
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

                Map<String, Integer> siblingCounts = new HashMap<>();
                for (NotionManager.NotionSource src : ws.sources) {
                    String gk = src.databaseGroupKey();
                    siblingCounts.put(gk, siblingCounts.getOrDefault(gk, 0) + 1);
                }

                Set<String> detachedSet = AppPrefs.getDetachedNotionSources(context);
                Map<String, String> differences = SameNameLists.differences(ws.sources);
                for (NotionManager.NotionSource src : ws.sources) {
                    String gk = src.databaseGroupKey();
                    int totalSibs = siblingCounts.getOrDefault(gk, 1);
                    NotionManager.NotionDatabaseMeta meta = metaByGroup.get(gk);

                    String pureTitle;
                    String groupTitleWithIcon;
                    if (meta != null && !TextUtils.isEmpty(meta.title)) {
                        pureTitle = meta.title;
                        groupTitleWithIcon = meta.fullTitleWithIcon();
                    } else {
                        String base = !TextUtils.isEmpty(src.shortLabel) ? src.shortLabel : src.displayName;
                        int parenIdx = base != null ? base.indexOf(" (") : -1;
                        if (parenIdx > 0 && totalSibs > 1) {
                            base = base.substring(0, parenIdx).trim();
                        }
                        pureTitle = base == null ? "Notion 資料庫" : base;
                        groupTitleWithIcon = (!TextUtils.isEmpty(src.iconEmoji) && !pureTitle.startsWith(src.iconEmoji))
                                ? (src.iconEmoji + " " + pureTitle)
                                : pureTitle;
                    }

                    boolean isDetached = totalSibs >= 2 && detachedSet.contains(src.sourceKey);
                    int evCount = ws.countEventsForSource(src.sourceKey);
                    CalendarRow row = new CalendarRow(
                            context, src, groupTitleWithIcon, pureTitle,
                            totalSibs, isDetached, ws.workspaceName, evCount);
                    row.difference = differences.getOrDefault(src.sourceKey, "");
                    all.add(row);
                }
            }
        }

        Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(context);
        if (!rankMap.isEmpty()) {
            List<CalendarRow> copy = new ArrayList<>(all);
            all.sort((a, b) -> {
                Integer ra = rankMap.get(a.key);
                if (ra == null && a.isNotion && !TextUtils.isEmpty(a.groupKey)) {
                    ra = rankMap.get(a.groupKey);
                }
                Integer rb = rankMap.get(b.key);
                if (rb == null && b.isNotion && !TextUtils.isEmpty(b.groupKey)) {
                    rb = rankMap.get(b.groupKey);
                }
                int ia = ra != null ? ra : (100_000 + copy.indexOf(a));
                int ib = rb != null ? rb : (100_000 + copy.indexOf(b));
                if (ia != ib) return Integer.compare(ia, ib);
                return Integer.compare(copy.indexOf(a), copy.indexOf(b));
            });
        }

        return all;
    }

    /** Same order, without the calendars the user removed from the list in 設定中心. */
    public static List<CalendarRow> loadListedCalendars(Context context) {
        List<CalendarRow> rows = loadOrderedCalendars(context);
        Set<String> unlisted = AppPrefs.getUnlistedCalendars(context);
        rows.removeIf(r -> unlisted.contains(r.key));
        return rows;
    }

    /** The calendars as they are now. Reading them takes a moment, so the main screen does it in the background. */
    static final class Content {
        private final List<CalendarRow> all;
        private final List<CalendarRow> listed = new ArrayList<>();
        private final List<String> order;
        private final Set<String> detached;
        private final Set<String> collapsed;
        private final Set<String> unlisted;

        private Content(Context context) {
            order = AppPrefs.getCalendarOrder(context);
            detached = AppPrefs.getDetachedNotionSources(context);
            collapsed = AppPrefs.getCollapsedNotionGroups(context);
            unlisted = AppPrefs.getUnlistedCalendars(context);
            all = loadOrderedCalendars(context);
            for (CalendarRow r : all) {
                if (!unlisted.contains(r.key)) listed.add(r);
            }
        }

        boolean isEmpty() {
            return listed.isEmpty();
        }

        int unlistedCount() {
            return all.size() - listed.size();
        }

        private boolean isOutdated(Context context) {
            return !order.equals(AppPrefs.getCalendarOrder(context))
                    || !detached.equals(AppPrefs.getDetachedNotionSources(context))
                    || !collapsed.equals(AppPrefs.getCollapsedNotionGroups(context))
                    || !unlisted.equals(AppPrefs.getUnlistedCalendars(context));
        }
    }

    static Content read(Context context) {
        return new Content(context);
    }

    /** A list that stays on the screen while its content changes. */
    interface Live {
        /**
         * Only what looks different by now is taken away; {@link #step()} then builds it again.
         *
         * @param takeNewTicks makes {@link Callbacks#isRowChecked} answer with the ticks as they are now
         * @return false when the user sorted or folded something since the content was read: read it again
         */
        boolean show(Content content, Runnable takeNewTicks);

        /** Builds one more row. False when there was nothing left to build. */
        boolean step();
    }

    static Live live(Activity activity, LinearLayout container, ScrollView parentScroll,
                     AppTheme.Palette palette, Callbacks callbacks) {
        container.setClipChildren(false);
        container.setClipToPadding(false);
        return new DragController(activity, container, parentScroll, palette, new ArrayList<>(), callbacks);
    }

    /** Calendars that still exist but were removed from the list (stale keys are not counted). */
    public static int countUnlisted(Context context) {
        return loadOrderedCalendars(context).size() - loadListedCalendars(context).size();
    }

    /**
     * Saves the order of the listed calendars while every unlisted one keeps its own slot,
     * so putting it back in the list restores its former position.
     */
    private static void saveOrderKeepingUnlisted(
            Context context, List<CalendarRow> all, List<String> listedOrder) {
        Set<String> listed = new HashSet<>(listedOrder);
        List<String> merged = new ArrayList<>();
        int next = 0;
        for (CalendarRow r : all) {
            merged.add(listed.contains(r.key) && next < listedOrder.size() ? listedOrder.get(next++) : r.key);
        }
        while (next < listedOrder.size()) merged.add(listedOrder.get(next++));
        if (!merged.equals(AppPrefs.getCalendarOrder(context))) {
            AppPrefs.setCalendarOrder(context, merged);
        }
    }

    /** Populates `container` with grouped Notion database cards + standalone calendars. */
    public static int populate(
            Activity activity,
            LinearLayout container,
            ScrollView optionalParentScroll,
            AppTheme.Palette palette,
            Callbacks callbacks) {

        container.removeAllViews();
        container.setClipChildren(false);
        container.setClipToPadding(false);

        Content content = read(activity);
        if (content.isEmpty()) {
            return 0;
        }

        List<TopBlock> blocks = buildTopBlocks(activity, content);

        DragController controller = new DragController(
                activity, container, optionalParentScroll, palette, blocks, callbacks);
        controller.renderAllBlocksIntoContainer();
        return content.listed.size();
    }

    private static List<TopBlock> buildTopBlocks(Context context, Content content) {
        List<TopBlock> blocks = new ArrayList<>();
        Map<String, TopBlock> activeGroups = new HashMap<>();

        for (CalendarRow row : content.listed) {
            if (!row.isNotion || row.totalSiblingsInDb < 2 || row.detached) {
                blocks.add(TopBlock.single(row));
            } else {
                TopBlock grp = activeGroups.get(row.groupKey);
                if (grp == null) {
                    grp = TopBlock.group(
                            row.groupKey,
                            row.groupTitle,
                            row.rawColor,
                            content.collapsed.contains(row.groupKey));
                    activeGroups.put(row.groupKey, grp);
                    blocks.add(grp);
                }
                grp.members.add(new MemberEntry(row));
            }
        }
        // Normalize saved leaf order so grouped non-detached siblings stay contiguous in rankMap
        saveOrderKeepingUnlisted(context, content.all, flattenOrderKeys(blocks));
        return blocks;
    }

    private static List<String> flattenOrderKeys(List<TopBlock> blocks) {
        List<String> keys = new ArrayList<>();
        for (TopBlock b : blocks) {
            if (b.isGroup) {
                for (MemberEntry m : b.members) {
                    keys.add(m.row.key);
                }
            } else if (b.singleRow != null) {
                keys.add(b.singleRow.key);
            }
        }
        return keys;
    }

    private static Set<String> collectDetachedKeys(List<TopBlock> blocks) {
        Set<String> out = new HashSet<>();
        for (TopBlock b : blocks) {
            if (!b.isGroup && b.singleRow != null && b.singleRow.isNotion
                    && b.singleRow.totalSiblingsInDb >= 2 && b.singleRow.detached) {
                out.add(b.singleRow.key);
            }
        }
        return out;
    }

    private static final class MemberEntry {
        final CalendarRow row;
        View view;
        TextView titleTv;
        TextView subTv;

        MemberEntry(CalendarRow row) {
            this.row = row;
        }
    }

    private static final class TopBlock {
        final boolean isGroup;
        // Single-row fields
        final CalendarRow singleRow;
        View singleView;
        // Group fields
        final String groupKey;
        final String groupTitle;
        final int groupAccentColor;
        boolean collapsed;
        View headerView;
        TextView headerSubtitleTv;
        CheckBox headerCheckBox;
        boolean suppressHeaderCbCallback = false;
        final List<MemberEntry> members = new ArrayList<>();

        private TopBlock(
                boolean isGroup,
                CalendarRow singleRow,
                String groupKey,
                String groupTitle,
                int groupAccentColor,
                boolean collapsed) {
            this.isGroup = isGroup;
            this.singleRow = singleRow;
            this.groupKey = groupKey;
            this.groupTitle = groupTitle;
            this.groupAccentColor = groupAccentColor;
            this.collapsed = collapsed;
        }

        static TopBlock single(CalendarRow row) {
            return new TopBlock(false, row, "", "", row.rawColor, false);
        }

        static TopBlock singleWithView(CalendarRow row, View existingView) {
            TopBlock b = new TopBlock(false, row, "", "", row.rawColor, false);
            b.singleView = existingView;
            return b;
        }

        static TopBlock group(String groupKey, String groupTitle, int accentColor, boolean collapsed) {
            return new TopBlock(true, null, groupKey, groupTitle, accentColor, collapsed);
        }

        List<CalendarRow> memberRows() {
            List<CalendarRow> list = new ArrayList<>(members.size());
            for (MemberEntry m : members) list.add(m.row);
            return list;
        }

        String id() {
            return isGroup ? groupKey : singleRow.key;
        }

        boolean isBuilt() {
            return (isGroup ? headerView : singleView) != null;
        }

        int viewCount() {
            if (!isBuilt()) return 0;
            return isGroup && !collapsed ? 1 + members.size() : 1;
        }

        void forgetViews() {
            singleView = null;
            headerView = null;
            for (MemberEntry m : members) m.view = null;
        }
    }

    private static final class DragController implements Live {
        private static final int DRAG_NONE = 0;
        private static final int DRAG_SINGLE_BLOCK = 1;
        private static final int DRAG_GROUP_BLOCK = 2;
        private static final int DRAG_GROUP_MEMBER = 3;

        private final Activity activity;
        private final LinearLayout container;
        private final ScrollView parentScroll;
        private final AppTheme.Palette palette;
        private final List<TopBlock> topBlocks;
        private final Callbacks callbacks;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final float touchSlop;

        private int dragKind = DRAG_NONE;
        private View primaryTouchOwner = null;
        private final List<View> activeDraggedViews = new ArrayList<>();
        private int dragBlockIdx = -1;
        private TopBlock dragGroupBlock = null;
        private int dragMemberIdx = -1;

        private float dragStartRawY = 0f;
        private float lastRawY = 0f;
        private int scrollAccumPx = 0;
        private boolean orderMutated = false;
        private boolean detachMutated = false;
        private Runnable pendingSettleCommit = null;

        private final Runnable autoScrollTick = new Runnable() {
            @Override
            public void run() {
                if (dragKind == DRAG_NONE || parentScroll == null) return;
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
                List<TopBlock> topBlocks,
                Callbacks callbacks) {
            this.activity = activity;
            this.container = container;
            this.parentScroll = parentScroll;
            this.palette = palette;
            this.topBlocks = topBlocks;
            this.callbacks = callbacks;
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        void renderAllBlocksIntoContainer() {
            startOver();
            buildTheRest();
        }

        /** Builds one block again; the views of the others stay. */
        private void renderAgain(TopBlock block) {
            takeAway(block);
            goToFirst();
            buildTheRest();
        }

        /** Where {@link #step()} goes on: the block, its member (-1 before its header) and the place of the view. */
        private int nextBlock;
        private int nextMember = -1;
        private int nextChild;

        private void goToFirst() {
            nextBlock = 0;
            nextMember = -1;
            nextChild = 0;
        }

        private void startOver() {
            container.removeAllViews();
            for (TopBlock b : topBlocks) b.forgetViews();
            goToFirst();
        }

        private void buildTheRest() {
            while (step()) {
                // Everything is built in here.
            }
        }

        private void takeAway(TopBlock block) {
            if (block.isBuilt()) {
                container.removeView(block.isGroup ? block.headerView : block.singleView);
                for (MemberEntry m : block.members) {
                    if (m.view != null) container.removeView(m.view);
                }
            }
            block.forgetViews();
        }

        private void put(View v, boolean lastOfBlock) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = lastOfBlock ? dp(5) : 0;
            container.addView(v, nextChild++, lp);
        }

        @Override
        public boolean step() {
            while (nextBlock < topBlocks.size()) {
                TopBlock block = topBlocks.get(nextBlock);
                if (nextMember >= 0) {
                    MemberEntry member = block.members.get(nextMember);
                    boolean isLast = nextMember == block.members.size() - 1;
                    member.view = buildGroupMemberRowView(block, member, isLast);
                    put(member.view, isLast);
                    nextMember = isLast ? -1 : nextMember + 1;
                    if (isLast) nextBlock++;
                    return true;
                }
                if (block.isBuilt() || (block.isGroup && block.members.isEmpty())) {
                    nextChild += block.viewCount();
                    nextBlock++;
                    continue;
                }
                if (!block.isGroup) {
                    block.singleView = buildStandaloneRowView(block);
                    put(block.singleView, true);
                    nextBlock++;
                    return true;
                }
                block.headerView = buildGroupHeaderView(block);
                put(block.headerView, block.collapsed);
                if (block.collapsed) {
                    nextBlock++;
                } else {
                    nextMember = 0;
                }
                return true;
            }
            return false;
        }

        @Override
        public boolean show(Content content, Runnable takeNewTicks) {
            flushPendingSettleIfNeeded();
            if (content.isOutdated(activity)) return false; // showing it would undo what the user did
            boolean finished = nextBlock >= topBlocks.size();
            List<String> shown = new ArrayList<>();
            for (TopBlock b : topBlocks) shown.add(look(b));
            takeNewTicks.run();

            List<TopBlock> now = buildTopBlocks(activity, content);
            boolean sameBlocks = finished && now.size() == topBlocks.size();
            for (int i = 0; sameBlocks && i < now.size(); i++) {
                sameBlocks = now.get(i).id().equals(topBlocks.get(i).id());
            }
            if (!sameBlocks) {
                topBlocks.clear();
                topBlocks.addAll(now);
                startOver();
                return true;
            }
            for (int i = 0; i < now.size(); i++) {
                if (look(now.get(i)).equals(shown.get(i))) continue;
                takeAway(topBlocks.get(i));
                topBlocks.set(i, now.get(i));
            }
            goToFirst();
            return true;
        }

        private String look(TopBlock block) {
            StringBuilder sb = new StringBuilder(block.id()).append('\n').append(block.collapsed);
            for (CalendarRow row : block.isGroup ? block.memberRows() : Collections.singletonList(block.singleRow)) {
                sb.append('\n').append(callbacks == null || callbacks.isRowChecked(row)).append('\n').append(row.look());
            }
            return sb.toString();
        }

        private void flushPendingSettleIfNeeded() {
            if (pendingSettleCommit != null) {
                Runnable r = pendingSettleCommit;
                pendingSettleCommit = null;
                r.run();
            }
        }

        // ======================== ROW VIEW BUILDERS ========================

        private View buildStandaloneRowView(final TopBlock block) {
            final CalendarRow row = block.singleRow;
            final LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(6), dp(5), dp(6), dp(5));
            item.setMinimumHeight(dp(44));
            final View whole = withDifference(item, row, dp(40));
            applyStandaloneIdleBackground(whole);

            GripIconView grip = new GripIconView(activity, palette);
            grip.setContentDescription("長按拖曳更改日曆排序");
            item.addView(grip, new LinearLayout.LayoutParams(dp(28), dp(36)));

            View colorChip = buildColorChip(row.rawColor);
            if (callbacks != null) {
                colorChip.setContentDescription("更改「" + row.title + "」的顏色");
                colorChip.setOnClickListener(v -> callbacks.onCalendarColorClick(row));
            }
            item.addView(colorChip);

            LinearLayout textCol = new LinearLayout(activity);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView titleTv = new TextView(activity);
            titleTv.setText(row.title);
            titleTv.setTextSize(13.8f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleTv.setTextColor(palette.textPrimary);
            titleTv.setMaxLines(1);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(titleTv);

            TextView subTv = new TextView(activity);
            subTv.setText(row.standaloneSubtitle);
            subTv.setTextSize(11f);
            subTv.setTextColor(palette.textSecondary);
            subTv.setMaxLines(1);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subTv);
            item.addView(textCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (row.isNotion && row.notionSrc != null) {
                TextView infoBtn = makeMiniActionBadge("ⓘ", "查看此清單的篩選條件與設定詳情");
                infoBtn.setOnClickListener(v -> showNotionSourceDetailDialog(row));
                item.addView(infoBtn);
            }

            // If this Notion date view was pulled out of a multi-view Notion Database Group, show 1-tap 「↩ 歸組」!
            if (row.isNotion && row.totalSiblingsInDb >= 2 && row.detached) {
                TextView regroupBtn = makeMiniActionBadge("↩ 歸組", "放回「" + row.groupTitle + "」群組");
                regroupBtn.setOnClickListener(v -> handleRegroupClicked(block));
                item.addView(regroupBtn);
            }

            if (row.isNotion && row.notionSrc != null && row.notionSrc.customAdded && callbacks != null) {
                TextView delBtn = makeDeleteButton(() -> callbacks.onNotionRemoveClick(row));
                item.addView(delBtn);
            }

            final CheckBox cb = buildPassiveCheckBox(
                    callbacks != null && callbacks.isRowChecked(row),
                    row.rawColor,
                    isChecked -> {
                        if (callbacks != null) callbacks.onRowCheckedChanged(row, isChecked);
                    });
            item.addView(cb);

            attachTouchHandler(
                    whole,
                    grip,
                    () -> cb.setChecked(!cb.isChecked()),
                    startRawY -> beginSingleBlockDrag(block, startRawY));
            return whole;
        }

        private View buildGroupHeaderView(final TopBlock group) {
            final LinearLayout hdr = new LinearLayout(activity);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            hdr.setPadding(dp(6), dp(6), dp(6), dp(6));
            hdr.setMinimumHeight(dp(44));
            applyGroupHeaderBackground(hdr, group.collapsed, false);

            GripIconView grip = new GripIconView(activity, palette);
            grip.setContentDescription("拖曳整個 Notion 資料庫群組");
            hdr.addView(grip, new LinearLayout.LayoutParams(dp(28), dp(36)));

            int repColor = !group.members.isEmpty() ? group.members.get(0).row.rawColor : group.groupAccentColor;
            View colorChip = buildColorChip(repColor);
            if (callbacks != null) {
                colorChip.setOnClickListener(v -> callbacks.onNotionGroupColorClick(
                        group.groupKey, group.groupTitle, group.memberRows()));
            }
            hdr.addView(colorChip);

            LinearLayout textCol = new LinearLayout(activity);
            textCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(activity);
            String titlePrefix = group.groupTitle.startsWith("📁") ? "" : "📁 ";
            titleTv.setText(titlePrefix + group.groupTitle);
            titleTv.setTextSize(13.8f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleTv.setTextColor(palette.textPrimary);
            titleTv.setMaxLines(1);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(titleTv);

            TextView subTv = new TextView(activity);
            group.headerSubtitleTv = subTv;
            updateGroupHeaderSubtitle(group);
            subTv.setTextSize(10.8f);
            subTv.setTextColor(palette.textSecondary);
            subTv.setMaxLines(1);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subTv);
            hdr.addView(textCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView foldBtn = makeMiniActionBadge(
                    group.collapsed ? "▸ 展開" : "▾ 收合",
                    group.collapsed ? "展開群組內檢視" : "收合群組內檢視");
            foldBtn.setOnClickListener(v -> toggleGroupCollapsed(group));
            hdr.addView(foldBtn);

            boolean anyChecked = isAnyMemberChecked(group);
            final CheckBox masterCb = new CheckBox(activity);
            group.headerCheckBox = masterCb;
            masterCb.setChecked(anyChecked);
            masterCb.setButtonTintList(ColorStateList.valueOf(
                    palette.isMonochrome ? palette.textPrimary : repColor));
            masterCb.setOnCheckedChangeListener((btn, isChecked) -> {
                if (group.suppressHeaderCbCallback) return;
                if (callbacks != null) {
                    callbacks.onGroupCheckedChanged(group.memberRows(), isChecked);
                }
                flushPendingSettleIfNeeded();
                renderAgain(group);
            });
            hdr.addView(masterCb);

            // Tap on group title/body toggles expand/collapse; grip or long-press drags the WHOLE group!
            attachTouchHandler(
                    hdr,
                    grip,
                    () -> toggleGroupCollapsed(group),
                    startRawY -> beginGroupBlockDrag(group, startRawY));
            return hdr;
        }

        private View buildGroupMemberRowView(
                final TopBlock group,
                final MemberEntry member,
                final boolean isLastMember) {
            final CalendarRow row = member.row;
            final LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(14), dp(4), dp(6), dp(4));
            item.setMinimumHeight(dp(42));
            final View whole = withDifference(item, row, dp(52));
            applyGroupMemberIdleBackground(whole, isLastMember);

            // Subtle vertical tree connector bar showing group membership
            View branchBar = new View(activity);
            int barColor = palette.isMonochrome
                    ? palette.divider
                    : Color.argb(130, Color.red(row.rawColor), Color.green(row.rawColor), Color.blue(row.rawColor));
            branchBar.setBackgroundColor(barColor);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(2), dp(26));
            barLp.setMarginEnd(dp(4));
            item.addView(branchBar, barLp);

            GripIconView grip = new GripIconView(activity, palette);
            grip.setContentDescription("組內拖曳排序，或拖出群組外獨立排列");
            item.addView(grip, new LinearLayout.LayoutParams(dp(26), dp(34)));

            View colorChip = buildColorChip(row.rawColor);
            if (callbacks != null) {
                colorChip.setOnClickListener(v -> callbacks.onCalendarColorClick(row));
            }
            item.addView(colorChip);

            LinearLayout textCol = new LinearLayout(activity);
            textCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(activity);
            member.titleTv = titleTv;
            titleTv.setText(row.inGroupTitle);
            titleTv.setTextSize(13.3f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleTv.setTextColor(palette.textPrimary);
            titleTv.setMaxLines(1);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(titleTv);

            TextView subTv = new TextView(activity);
            member.subTv = subTv;
            subTv.setText(row.inGroupSubtitle);
            subTv.setTextSize(10.8f);
            subTv.setTextColor(palette.textSecondary);
            subTv.setMaxLines(1);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(subTv);
            item.addView(textCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (row.notionSrc != null) {
                TextView infoBtn = makeMiniActionBadge("ⓘ", "查看此清單的篩選條件與設定詳情");
                infoBtn.setOnClickListener(v -> showNotionSourceDetailDialog(row));
                item.addView(infoBtn);
            }

            // 1-tap detach button ("↗ 獨立") in addition to continuous drag-out-of-group!
            TextView detachBtn = makeMiniActionBadge("↗ 獨立", "移出群組獨立排序");
            detachBtn.setOnClickListener(v -> handleDetachClicked(group, member));
            item.addView(detachBtn);

            if (row.notionSrc != null && row.notionSrc.customAdded && callbacks != null) {
                TextView delBtn = makeDeleteButton(() -> callbacks.onNotionRemoveClick(row));
                item.addView(delBtn);
            }

            final CheckBox cb = buildPassiveCheckBox(
                    callbacks != null && callbacks.isRowChecked(row),
                    row.rawColor,
                    isChecked -> {
                        if (callbacks != null) {
                            callbacks.onRowCheckedChanged(row, isChecked);
                        }
                        syncGroupHeaderMasterCheckbox(group);
                    });
            item.addView(cb);

            attachTouchHandler(
                    whole,
                    grip,
                    () -> cb.setChecked(!cb.isChecked()),
                    startRawY -> beginGroupMemberDrag(group, member, startRawY));
            return whole;
        }

        /** The row, with a line below that says what is different about a list whose name is there twice. */
        private View withDifference(LinearLayout item, CalendarRow row, int indent) {
            if (row.difference.isEmpty()) return item;
            LinearLayout whole = new LinearLayout(activity);
            whole.setOrientation(LinearLayout.VERTICAL);
            whole.addView(item, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView tv = new TextView(activity);
            tv.setText("↳ " + row.difference);
            tv.setTextSize(12.5f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setTextColor(palette.isMonochrome ? palette.textPrimary : palette.selectedStroke);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(indent, 0, dp(10), dp(8));
            whole.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return whole;
        }

        private void showNotionSourceDetailDialog(CalendarRow row) {
            if (row == null || row.notionSrc == null) return;
            String detailText = NotionManager.buildFullSourceDetailText(
                    row.notionSrc, row.groupTitle, row.eventCount);
            if (!row.difference.isEmpty()) detailText = "👥 和同名清單的差別：" + row.difference + "\n\n" + detailText;
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(palette))
                    .setTitle(row.inGroupTitle)
                    .setMessage(detailText)
                    .setPositiveButton("知道了", null)
                    .show();
        }

        private View buildColorChip(int rawColor) {
            View colorChip = new View(activity);
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setCornerRadius(dp(5));
            int dispColor = AppTheme.displayEventColor(rawColor, palette);
            FrostedColor.fill(chipBg, dispColor);
            if (palette.isMonochrome) {
                chipBg.setStroke(dp(1), palette.divider);
            }
            colorChip.setBackground(chipBg);
            // Finger-sized touch target around the small swatch
            FrameLayout box = new FrameLayout(activity);
            box.addView(colorChip, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(dp(34), dp(40));
            boxLp.setMarginEnd(dp(2));
            box.setLayoutParams(boxLp);
            return box;
        }

        private TextView makeMiniActionBadge(String text, String contentDesc) {
            TextView tv = new TextView(activity);
            tv.setText(text);
            tv.setContentDescription(contentDesc);
            tv.setTextSize(10.5f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(palette.textSecondary);
            tv.setPadding(dp(7), dp(4), dp(7), dp(4));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(8));
            bg.setColor(palette.chipBg);
            bg.setStroke(Math.max(1, dp(1)), palette.divider);
            tv.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(4));
            lp.setMarginEnd(dp(2));
            tv.setLayoutParams(lp);
            return tv;
        }

        private TextView makeDeleteButton(Runnable onClick) {
            TextView delBtn = new TextView(activity);
            delBtn.setText("✕");
            delBtn.setTextSize(13f);
            delBtn.setTextColor(palette.textSecondary);
            delBtn.setPadding(dp(6), dp(4), dp(4), dp(4));
            delBtn.setOnClickListener(v -> onClick.run());
            return delBtn;
        }

        private interface CheckedAction {
            void onChanged(boolean checked);
        }

        private CheckBox buildPassiveCheckBox(boolean checked, int rawColor, CheckedAction onChanged) {
            CheckBox cb = new CheckBox(activity);
            cb.setClickable(false);
            cb.setFocusable(false);
            cb.setChecked(checked);
            cb.setButtonTintList(ColorStateList.valueOf(
                    palette.isMonochrome ? palette.textPrimary : rawColor));
            cb.setOnCheckedChangeListener((btn, isChecked) -> onChanged.onChanged(isChecked));
            return cb;
        }

        private boolean isAnyMemberChecked(TopBlock group) {
            if (callbacks == null) return true;
            for (MemberEntry m : group.members) {
                if (callbacks.isRowChecked(m.row)) return true;
            }
            return false;
        }

        private void syncGroupHeaderMasterCheckbox(TopBlock group) {
            if (group.headerCheckBox == null) return;
            boolean any = isAnyMemberChecked(group);
            if (group.headerCheckBox.isChecked() != any) {
                group.suppressHeaderCbCallback = true;
                group.headerCheckBox.setChecked(any);
                group.suppressHeaderCbCallback = false;
            }
        }

        private void updateGroupHeaderSubtitle(TopBlock group) {
            if (group.headerSubtitleTv == null) return;
            int dateCols = 0;
            int viewModes = 0;
            int customCount = 0;
            for (MemberEntry m : group.members) {
                NotionManager.NotionSource ns = m.row.notionSrc;
                if (ns != null && ns.sourceKey != null && ns.sourceKey.startsWith("notion:custom:")) {
                    // User-added custom lists are NOT Notion 瀏覽模式 — count separately so the
                    // header always matches Notion's own "N 個瀏覽模式".
                    customCount++;
                } else if (ns != null && ns.isDateColumnSource()) {
                    dateCols++;
                } else {
                    viewModes++;
                }
            }
            List<String> parts = new ArrayList<>(3);
            if (dateCols > 0) parts.add(dateCols + " 個日期欄位");
            if (viewModes > 0) parts.add(viewModes + " 個瀏覽模式");
            if (customCount > 0) parts.add(customCount + " 個自訂");
            String counts = parts.isEmpty() ? "0 個清單" : TextUtils.join(" ＋ ", parts);
            String state = group.collapsed
                    ? "已收合 · 點此展開"
                    : "點「ⓘ」看篩選條件 · 拖出或點「↗獨立」可單獨排";
            group.headerSubtitleTv.setText(counts + " · " + state);
        }

        // ======================== 1-TAP GROUP ACTIONS ========================

        private void toggleGroupCollapsed(TopBlock group) {
            flushPendingSettleIfNeeded();
            group.collapsed = !group.collapsed;
            AppPrefs.setNotionGroupCollapsed(activity, group.groupKey, group.collapsed);
            renderAgain(group);
        }

        private void handleDetachClicked(TopBlock group, MemberEntry member) {
            flushPendingSettleIfNeeded();
            int gIdx = topBlocks.indexOf(group);
            if (gIdx < 0) return;

            group.members.remove(member);
            member.row.detached = true;

            // Place the newly detached Notion view immediately above its group
            topBlocks.add(gIdx, TopBlock.single(member.row));
            if (group.members.isEmpty()) {
                topBlocks.remove(group);
            }

            persistModelAndNotify();
            renderAllBlocksIntoContainer();
            Toast.makeText(activity,
                    "↗ 已將「" + member.row.title + "」拉出群組，可自由與其他日曆混排",
                    Toast.LENGTH_SHORT).show();
        }

        private void handleRegroupClicked(TopBlock standaloneBlock) {
            flushPendingSettleIfNeeded();
            CalendarRow row = standaloneBlock.singleRow;
            if (row == null || !row.isNotion) return;

            int sIdx = topBlocks.indexOf(standaloneBlock);
            if (sIdx < 0) return;

            row.detached = false;

            // Find existing NotionGroupItem for this database, or recreate it right here!
            TopBlock targetGroup = null;
            for (TopBlock b : topBlocks) {
                if (b.isGroup && row.groupKey.equals(b.groupKey)) {
                    targetGroup = b;
                    break;
                }
            }

            if (targetGroup != null) {
                topBlocks.remove(sIdx);
                targetGroup.collapsed = false;
                AppPrefs.setNotionGroupCollapsed(activity, targetGroup.groupKey, false);
                targetGroup.members.add(new MemberEntry(row));
            } else {
                TopBlock recreated = TopBlock.group(row.groupKey, row.groupTitle, row.rawColor, false);
                AppPrefs.setNotionGroupCollapsed(activity, row.groupKey, false);
                recreated.members.add(new MemberEntry(row));
                topBlocks.set(sIdx, recreated);
            }

            persistModelAndNotify();
            renderAllBlocksIntoContainer();
            Toast.makeText(activity,
                    "↩ 已將「" + row.inGroupTitle + "」歸回「" + row.groupTitle + "」群組",
                    Toast.LENGTH_SHORT).show();
        }

        private void persistModelAndNotify() {
            saveOrderKeepingUnlisted(activity, loadOrderedCalendars(activity), flattenOrderKeys(topBlocks));
            Set<String> detached = AppPrefs.getDetachedNotionSources(activity);
            detached.retainAll(AppPrefs.getUnlistedCalendars(activity));
            detached.addAll(collectDetachedKeys(topBlocks));
            AppPrefs.setDetachedNotionSources(activity, detached);
            CalendarWidgetProvider.updateAll(activity);
            if (callbacks != null) {
                callbacks.onOrderChanged();
            }
        }

        // ======================== ZERO-CRASH TRANSLATION DRAG ENGINE ========================

        private interface DragStarter {
            void start(float startRawY);
        }

        private void attachTouchHandler(
                final View rowView,
                final View gripView,
                final Runnable onQuickTap,
                final DragStarter dragStarter) {

            final float[] downX = new float[1];
            final float[] downY = new float[1];
            final float[] downRawY = new float[1];
            final boolean[] pendingLongPress = new boolean[1];
            final boolean[] touchedOnGrip = new boolean[1];

            final Runnable triggerDrag = () -> {
                if (!pendingLongPress[0]) return;
                pendingLongPress[0] = false;
                dragStarter.start(downRawY[0]);
            };

            rowView.setOnTouchListener((v, ev) -> {
                int action = ev.getActionMasked();
                if (dragKind != DRAG_NONE && primaryTouchOwner != rowView) {
                    return false;
                }
                if (dragKind != DRAG_NONE && primaryTouchOwner == rowView) {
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
                        touchedOnGrip[0] = ev.getX() <= gripView.getRight() + dp(10);
                        pendingLongPress[0] = true;
                        if (touchedOnGrip[0]) {
                            requestParentsDisallowIntercept(true);
                            handler.postDelayed(triggerDrag, 70L);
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
                            dragStarter.start(ev.getRawY());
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
                        if (wasTap && !touchedOnGrip[0] && onQuickTap != null) {
                            onQuickTap.run();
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

        private void beginSingleBlockDrag(TopBlock block, float startRawY) {
            flushPendingSettleIfNeeded();
            int idx = topBlocks.indexOf(block);
            if (idx < 0 || block.singleView == null) return;

            dragKind = DRAG_SINGLE_BLOCK;
            primaryTouchOwner = block.singleView;
            activeDraggedViews.clear();
            activeDraggedViews.add(block.singleView);
            dragBlockIdx = idx;
            dragGroupBlock = null;
            dragMemberIdx = -1;
            initCommonDragState(startRawY);

            applyDraggingStandaloneBackground(block.singleView);
            liftView(block.singleView, 1.02f);
        }

        private void beginGroupBlockDrag(TopBlock group, float startRawY) {
            flushPendingSettleIfNeeded();
            int idx = topBlocks.indexOf(group);
            if (idx < 0 || group.headerView == null) return;

            dragKind = DRAG_GROUP_BLOCK;
            primaryTouchOwner = group.headerView;
            activeDraggedViews.clear();
            activeDraggedViews.add(group.headerView);
            if (!group.collapsed) {
                for (MemberEntry m : group.members) {
                    if (m.view != null) activeDraggedViews.add(m.view);
                }
            }
            dragBlockIdx = idx;
            dragGroupBlock = group;
            dragMemberIdx = -1;
            initCommonDragState(startRawY);

            applyGroupHeaderBackground(group.headerView, group.collapsed, true);
            for (View gv : activeDraggedViews) {
                liftView(gv, 1.01f);
            }
        }

        private void beginGroupMemberDrag(TopBlock group, MemberEntry member, float startRawY) {
            flushPendingSettleIfNeeded();
            int mIdx = group.members.indexOf(member);
            if (mIdx < 0 || member.view == null) return;

            dragKind = DRAG_GROUP_MEMBER;
            primaryTouchOwner = member.view;
            activeDraggedViews.clear();
            activeDraggedViews.add(member.view);
            dragBlockIdx = topBlocks.indexOf(group);
            dragGroupBlock = group;
            dragMemberIdx = mIdx;
            initCommonDragState(startRawY);

            applyDraggingStandaloneBackground(member.view);
            liftView(member.view, 1.02f);
        }

        private void initCommonDragState(float startRawY) {
            dragStartRawY = startRawY;
            lastRawY = startRawY;
            scrollAccumPx = 0;
            orderMutated = false;
            detachMutated = false;
            requestParentsDisallowIntercept(true);
            if (primaryTouchOwner != null) {
                primaryTouchOwner.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        }

        private void liftView(View v, float scale) {
            v.setTranslationZ(dp(14));
            v.setElevation(dp(8));
            v.setScaleX(scale);
            v.setScaleY(scale);
        }

        private int computeBlockVisualHeight(TopBlock block) {
            if (!block.isGroup) {
                return block.singleView != null ? block.singleView.getHeight() : 0;
            }
            if (block.members.isEmpty() || block.headerView == null) return 0;
            int h = block.headerView.getHeight();
            if (!block.collapsed) {
                for (MemberEntry m : block.members) {
                    if (m.view != null) h += m.view.getHeight();
                }
            }
            return h;
        }

        private Map<View, Integer> computeLayoutTargets(int[] outBlockTops, int[] outBlockHeights) {
            Map<View, Integer> targets = new IdentityHashMap<>();
            int y = container.getPaddingTop();
            int outerGap = dp(5);

            for (int i = 0; i < topBlocks.size(); i++) {
                TopBlock b = topBlocks.get(i);
                if (outBlockTops != null && i < outBlockTops.length) {
                    outBlockTops[i] = y;
                }
                int bHeight = 0;
                if (!b.isGroup) {
                    if (b.singleView != null) {
                        targets.put(b.singleView, y);
                        bHeight = b.singleView.getHeight();
                        y += bHeight + outerGap;
                    }
                } else if (!b.members.isEmpty() && b.headerView != null) {
                    targets.put(b.headerView, y);
                    int hdrH = b.headerView.getHeight();
                    y += hdrH;
                    bHeight += hdrH;
                    if (!b.collapsed) {
                        for (MemberEntry m : b.members) {
                            if (m.view != null) {
                                targets.put(m.view, y);
                                int mh = m.view.getHeight();
                                y += mh;
                                bHeight += mh;
                            }
                        }
                    }
                    y += outerGap;
                }
                if (outBlockHeights != null && i < outBlockHeights.length) {
                    outBlockHeights[i] = bHeight;
                }
            }
            return targets;
        }

        private void animateAllNonDraggedViews(Map<View, Integer> targets) {
            for (Map.Entry<View, Integer> e : targets.entrySet()) {
                View v = e.getKey();
                if (activeDraggedViews.contains(v)) continue;
                float targetTransY = e.getValue() - v.getTop();
                v.animate()
                        .translationY(targetTransY)
                        .setDuration(140L)
                        .start();
            }
        }

        private void updateDragPosition(float currentRawY) {
            if (dragKind == DRAG_NONE || primaryTouchOwner == null) return;
            float rawDelta = (currentRawY - dragStartRawY) + scrollAccumPx;

            if (dragKind == DRAG_GROUP_MEMBER) {
                updateGroupMemberDrag(rawDelta);
                return;
            }

            // DRAG_SINGLE_BLOCK or DRAG_GROUP_BLOCK
            if (dragBlockIdx < 0 || dragBlockIdx >= topBlocks.size()) return;
            TopBlock draggedBlock = topBlocks.get(dragBlockIdx);
            View leadView = activeDraggedViews.get(0);
            int totalH = Math.max(leadView.getHeight(), computeBlockVisualHeight(draggedBlock));

            float minTop = container.getPaddingTop() - dp(10);
            float maxTop = Math.max(
                    minTop,
                    container.getHeight() - container.getPaddingBottom() - totalH + dp(16));
            float visualTop = Math.max(minTop, Math.min(maxTop, leadView.getTop() + rawDelta));
            float appliedDelta = visualTop - leadView.getTop();
            for (View gv : activeDraggedViews) {
                gv.setTranslationY(appliedDelta);
            }

            if (topBlocks.size() <= 1) return;

            float draggedCenterY = visualTop + totalH * 0.5f;
            int n = topBlocks.size();
            int[] blockTops = new int[n];
            int[] blockHeights = new int[n];
            Map<View, Integer> targets = computeLayoutTargets(blockTops, blockHeights);
            boolean swapped = false;

            while (dragBlockIdx > 0) {
                float prevMid = blockTops[dragBlockIdx - 1] + blockHeights[dragBlockIdx - 1] * 0.5f;
                if (draggedCenterY < prevMid) {
                    Collections.swap(topBlocks, dragBlockIdx, dragBlockIdx - 1);
                    dragBlockIdx--;
                    targets = computeLayoutTargets(blockTops, blockHeights);
                    swapped = true;
                } else {
                    break;
                }
            }

            while (!swapped && dragBlockIdx < topBlocks.size() - 1) {
                float nextMid = blockTops[dragBlockIdx + 1] + blockHeights[dragBlockIdx + 1] * 0.5f;
                if (draggedCenterY > nextMid) {
                    Collections.swap(topBlocks, dragBlockIdx, dragBlockIdx + 1);
                    dragBlockIdx++;
                    targets = computeLayoutTargets(blockTops, blockHeights);
                    swapped = true;
                } else {
                    break;
                }
            }

            if (swapped) {
                orderMutated = true;
                primaryTouchOwner.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                animateAllNonDraggedViews(targets);
            }
        }

        private void updateGroupMemberDrag(float rawDelta) {
            if (dragGroupBlock == null || dragMemberIdx < 0
                    || dragMemberIdx >= dragGroupBlock.members.size()) {
                return;
            }
            MemberEntry member = dragGroupBlock.members.get(dragMemberIdx);
            View dragged = member.view;
            if (dragged == null) return;

            float minTop = container.getPaddingTop() - dp(18);
            float maxTop = Math.max(
                    minTop,
                    container.getHeight() - container.getPaddingBottom() - dragged.getHeight() + dp(28));
            float visualTop = Math.max(minTop, Math.min(maxTop, dragged.getTop() + rawDelta));
            dragged.setTranslationY(visualTop - dragged.getTop());

            int n = topBlocks.size();
            int[] blockTops = new int[n];
            int[] blockHeights = new int[n];
            Map<View, Integer> targets = computeLayoutTargets(blockTops, blockHeights);

            Integer grpHdrTopObj = targets.get(dragGroupBlock.headerView);
            int grpHdrTop = grpHdrTopObj != null ? grpHdrTopObj : dragGroupBlock.headerView.getTop();
            int grpBottom = grpHdrTop + computeBlockVisualHeight(dragGroupBlock);

            // Check if user dragged this Notion date view OUT above or below its parent group!
            boolean escapeAbove = visualTop <= grpHdrTop - dp(2);
            boolean escapeBelow = (visualTop + dragged.getHeight()) >= (grpBottom + dp(14));

            if (escapeAbove || escapeBelow) {
                int gIdx = topBlocks.indexOf(dragGroupBlock);
                if (gIdx >= 0) {
                    dragGroupBlock.members.remove(dragMemberIdx);
                    member.row.detached = true;
                    if (member.titleTv != null) {
                        member.titleTv.setText(member.row.title);
                    }
                    if (member.subTv != null) {
                        member.subTv.setText(member.row.standaloneSubtitle);
                    }

                    TopBlock newStandalone = TopBlock.singleWithView(member.row, dragged);
                    int insertIdx = escapeAbove ? gIdx : (gIdx + 1);
                    topBlocks.add(insertIdx, newStandalone);

                    if (dragGroupBlock.members.isEmpty()) {
                        if (dragGroupBlock.headerView != null) {
                            dragGroupBlock.headerView.animate().alpha(0f).setDuration(100L).start();
                        }
                        int emptyIdx = topBlocks.indexOf(dragGroupBlock);
                        if (emptyIdx >= 0) {
                            topBlocks.remove(emptyIdx);
                        }
                    } else {
                        updateGroupHeaderSubtitle(dragGroupBlock);
                    }

                    dragKind = DRAG_SINGLE_BLOCK;
                    dragBlockIdx = topBlocks.indexOf(newStandalone);
                    dragGroupBlock = null;
                    dragMemberIdx = -1;
                    orderMutated = true;
                    detachMutated = true;

                    dragged.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    Map<View, Integer> updatedTargets = computeLayoutTargets(null, null);
                    animateAllNonDraggedViews(updatedTargets);
                    return;
                }
            }

            // Otherwise, reorder smoothly INSIDE the Notion Database Group!
            float draggedCenterY = visualTop + dragged.getHeight() * 0.5f;
            boolean swappedInGroup = false;

            while (dragMemberIdx > 0) {
                MemberEntry prev = dragGroupBlock.members.get(dragMemberIdx - 1);
                Integer prevTop = targets.get(prev.view);
                if (prevTop == null) break;
                float prevMid = prevTop + prev.view.getHeight() * 0.5f;
                if (draggedCenterY < prevMid) {
                    Collections.swap(dragGroupBlock.members, dragMemberIdx, dragMemberIdx - 1);
                    dragMemberIdx--;
                    targets = computeLayoutTargets(blockTops, blockHeights);
                    swappedInGroup = true;
                } else {
                    break;
                }
            }

            while (!swappedInGroup && dragMemberIdx < dragGroupBlock.members.size() - 1) {
                MemberEntry next = dragGroupBlock.members.get(dragMemberIdx + 1);
                Integer nextTop = targets.get(next.view);
                if (nextTop == null) break;
                float nextMid = nextTop + next.view.getHeight() * 0.5f;
                if (draggedCenterY > nextMid) {
                    Collections.swap(dragGroupBlock.members, dragMemberIdx, dragMemberIdx + 1);
                    dragMemberIdx++;
                    targets = computeLayoutTargets(blockTops, blockHeights);
                    swappedInGroup = true;
                } else {
                    break;
                }
            }

            if (swappedInGroup) {
                orderMutated = true;
                dragged.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                animateAllNonDraggedViews(targets);
            }
        }

        private void endDrag() {
            handler.removeCallbacks(autoScrollTick);
            if (dragKind == DRAG_NONE) {
                requestParentsDisallowIntercept(false);
                return;
            }

            final List<View> releasedViews = new ArrayList<>(activeDraggedViews);
            final boolean didMutate = orderMutated || detachMutated;
            final boolean didDetach = detachMutated;

            dragKind = DRAG_NONE;
            primaryTouchOwner = null;
            activeDraggedViews.clear();
            dragBlockIdx = -1;
            dragGroupBlock = null;
            dragMemberIdx = -1;
            orderMutated = false;
            detachMutated = false;
            requestParentsDisallowIntercept(false);

            if (didMutate) {
                persistModelAndNotify();
                if (didDetach) {
                    Toast.makeText(activity,
                            "↗ 已單獨拉出群組並更新排序（可隨時點「↩ 歸組」放回）",
                            Toast.LENGTH_SHORT).show();
                }
            }

            Map<View, Integer> targets = computeLayoutTargets(null, null);

            pendingSettleCommit = () -> {
                pendingSettleCommit = null;
                if (!container.isAttachedToWindow()) return;
                for (int i = 0; i < container.getChildCount(); i++) {
                    View c = container.getChildAt(i);
                    c.animate().cancel();
                    c.setTranslationY(0f);
                    c.setScaleX(1f);
                    c.setScaleY(1f);
                    c.setElevation(0f);
                    c.setTranslationZ(0f);
                    c.setAlpha(1f);
                }
                renderAllBlocksIntoContainer();
            };

            if (releasedViews.isEmpty()) {
                handler.post(pendingSettleCommit);
                return;
            }

            for (int i = 0; i < releasedViews.size(); i++) {
                View rv = releasedViews.get(i);
                Integer targetY = targets.get(rv);
                float settleTransY = (targetY != null) ? (targetY - rv.getTop()) : 0f;
                if (i == 0) {
                    rv.animate()
                            .translationY(settleTransY)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(120L)
                            .withEndAction(() -> handler.post(pendingSettleCommit))
                            .start();
                } else {
                    rv.animate()
                            .translationY(settleTransY)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(120L)
                            .start();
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

        // ======================== VISUAL CARD STYLING ========================

        private void applyStandaloneIdleBackground(View v) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(palette.bgCell);
            bg.setStroke(Math.max(1, dp(1)), palette.divider);
            v.setBackground(bg);
        }

        private void applyDraggingStandaloneBackground(View v) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(palette.cardElevated);
            bg.setStroke(dp(2), palette.selectedStroke);
            v.setBackground(bg);
        }

        private void applyGroupHeaderBackground(View v, boolean collapsed, boolean dragging) {
            GradientDrawable bg = new GradientDrawable();
            float r = dp(11);
            if (collapsed) {
                bg.setCornerRadius(r);
            } else {
                bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
            }
            bg.setColor(dragging ? palette.cardElevated : palette.chipBg);
            bg.setStroke(dragging ? dp(2) : Math.max(1, dp(1)),
                    dragging ? palette.selectedStroke : palette.divider);
            v.setBackground(bg);
        }

        private void applyGroupMemberIdleBackground(View v, boolean isLast) {
            GradientDrawable bg = new GradientDrawable();
            float r = dp(11);
            if (isLast) {
                bg.setCornerRadii(new float[]{0f, 0f, 0f, 0f, r, r, r, r});
            } else {
                bg.setCornerRadius(0f);
            }
            bg.setColor(palette.bgCell);
            bg.setStroke(Math.max(1, dp(1)), palette.divider);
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
