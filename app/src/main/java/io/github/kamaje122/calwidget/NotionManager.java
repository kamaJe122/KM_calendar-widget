package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Bulletproof Notion Calendar / Database & Views sync manager:
 * - Multi-pronged discovery (2026-03-11 data_source search + page parent/child_database crawl + 2022-06-28 fallback)
 * - Manual database URL / ID addition
 * - 4-tier query fallback (without Wiki-only result_type bug; supports status group filters, "me" person resolution,
 *   date, formula date, rollup date, created_time, last_edited_time)
 * - Per-widget visibility & color customization
 */
public final class NotionManager {

    private static final String PREFS_NOTION = "notion_prefs";
    private static final String KEY_TOKEN = "notion_token";
    private static final String KEY_WORKSPACE_NAME = "workspace_name";
    private static final String KEY_OWNER_USER_ID = "owner_user_id";
    private static final String KEY_LAST_SYNC_MS = "last_sync_ms";
    private static final String KEY_STATUS_STAGES = "status_stages";
    private static final String KEY_AMOUNT_PROPS = "amount_props";
    private static final String KEY_STATUS_STAGES_SYNC_MS = "status_stages_sync_ms";
    private static final String KEY_LAST_VIEW_FILTER_SYNC_MS = "last_view_filter_sync_ms";
    /** Background refreshes re-read view filters at most this often; manual refreshes always do. */
    private static final long VIEW_FILTER_SYNC_INTERVAL_MS = 10L * 60_000L;
    private static final String KEY_COLOR_PREFIX = "color_";
    private static final String KEY_DISCOVERY_SCHEMA_VER = "discovery_schema_ver";
    private static final int CURRENT_DISCOVERY_SCHEMA_VER = 4;

    private static final String CACHE_FILE_NAME = "notion_cache_v2.json";
    private static final String API_BASE = "https://api.notion.com/v1";

    /** Answers in place of Notion. Only tests set it. */
    interface Server {
        HttpResult answer(String method, String path, String body) throws Exception;
    }

    static Server testServer;
    private static final String NOTION_VERSION_PRIMARY = "2026-03-11";
    private static final String NOTION_VERSION_FALLBACK = "2025-09-03";
    private static final String NOTION_VERSION_LEGACY = "2022-06-28";
    private static final String BETA_STATUS_GROUP = "status-group-filters-2026-10-06";

    private static final Pattern HEX32_PATTERN = Pattern.compile(
            "([0-9a-fA-F]{8}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{12})");

    public static final int[] NOTION_PALETTE = new int[]{
            0xFF2E90FA, // 藍 Blue
            0xFF9B51E0, // 紫 Purple
            0xFFE5484D, // 紅 Red
            0xFF30A46C, // 綠 Green
            0xFFF59E0B, // 黃 Yellow
            0xFFF97316, // 橘 Orange
            0xFFF4937A, // 粉橘 Peach
            0xFF6366F1, // 靛藍 Indigo
            0xFF14B8A6, // 青綠 Teal
            0xFF8E8E93  // 灰 Grey
    };

    public static final String[] NOTION_PALETTE_NAMES = new String[]{
            "天空藍", "羅蘭紫", "珊瑚紅", "翡翠綠", "琥珀黃",
            "活力橘", "蜜桃粉", "靛青藍", "松石綠", "石墨灰"
    };

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean SYNC_IN_PROGRESS = new AtomicBoolean(false);

    private static volatile long cachedFileMtime = -1L;
    private static volatile CachedWorkspace cachedWorkspace = null;

    public static final class DatePropOption {
        public final String id;
        public final String name;
        public final String type; // "date", "formula", "rollup", "created_time", "last_edited_time"

        DatePropOption(String id, String name, String type) {
            this.id = id;
            this.name = name;
            this.type = type;
        }
    }

    public static final class ViewOption {
        public final String id;
        public final String name;
        public final String type;
        public final String iconEmoji;
        public final String datePropId;
        public final String endDatePropId;
        public final String filterJson;
        public final String filterSummary;
        public final String filterDetail;
        public final String layoutHint;
        /** The data source this 瀏覽模式 actually reads from (may differ from the database's primary source). */
        public final String targetDataSourceId;

        ViewOption(String id, String name, String type, String datePropId, String endDatePropId, String filterJson) {
            this(id, name, type, "", datePropId, endDatePropId, filterJson, "", "", "", "");
        }

        ViewOption(String id, String name, String type, String iconEmoji,
                   String datePropId, String endDatePropId, String filterJson,
                   String filterSummary, String filterDetail, String layoutHint) {
            this(id, name, type, iconEmoji, datePropId, endDatePropId, filterJson,
                    filterSummary, filterDetail, layoutHint, "");
        }

        ViewOption(String id, String name, String type, String iconEmoji,
                   String datePropId, String endDatePropId, String filterJson,
                   String filterSummary, String filterDetail, String layoutHint,
                   String targetDataSourceId) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.iconEmoji = iconEmoji == null ? "" : iconEmoji;
            this.datePropId = datePropId;
            this.endDatePropId = endDatePropId;
            this.filterJson = filterJson;
            this.filterSummary = filterSummary == null ? "" : filterSummary;
            this.filterDetail = filterDetail == null ? "" : filterDetail;
            this.layoutHint = layoutHint == null ? "" : layoutHint;
            this.targetDataSourceId = targetDataSourceId == null ? "" : targetDataSourceId;
        }
    }

    public static final class NotionDatabaseMeta {
        public final String dataSourceId;
        public final String databaseId;
        public final String title;
        public final String iconEmoji;
        public final List<DatePropOption> dateProps;
        public final List<ViewOption> views;

        NotionDatabaseMeta(String dataSourceId, String databaseId, String title, String iconEmoji,
                           List<DatePropOption> dateProps, List<ViewOption> views) {
            this.dataSourceId = dataSourceId;
            this.databaseId = databaseId;
            this.title = title;
            this.iconEmoji = iconEmoji;
            this.dateProps = dateProps;
            this.views = views;
        }

        public String databaseGroupKey() {
            String raw = !TextUtils.isEmpty(databaseId) ? databaseId : dataSourceId;
            String norm = normalizeUuid(raw);
            return !norm.isEmpty() ? ("notion:db:" + norm) : ("notion:db:" + title);
        }

        public String fullTitleWithIcon() {
            if (!TextUtils.isEmpty(iconEmoji) && !title.startsWith(iconEmoji)) {
                return iconEmoji + " " + title;
            }
            return title;
        }
    }

    public static final class NotionSource {
        public final String sourceKey;
        public final String dataSourceId;
        public final String databaseId;
        public final String viewId;
        public final String viewType;
        public final String viewEmoji;
        public final String displayName;
        public final String shortLabel;
        public final String iconEmoji;
        public final String datePropId;
        public final String datePropName;
        public final String datePropType;
        public final String endDatePropName;
        public final String filterJson;
        public final String filterSummary;
        public final String filterDetail;
        public final String layoutHint;
        public final int defaultColorIndex;
        public final boolean customAdded;
        /** Stays the same when the column is renamed; empty when it is not known. */
        String endDatePropId = "";

        NotionSource(String sourceKey, String dataSourceId, String databaseId, String viewId,
                     String viewType, String displayName, String shortLabel, String iconEmoji,
                     String datePropId, String datePropName, String datePropType,
                     String endDatePropName, String filterJson, int defaultColorIndex,
                     boolean customAdded) {
            this(sourceKey, dataSourceId, databaseId, viewId, viewType, "",
                    displayName, shortLabel, iconEmoji, datePropId, datePropName, datePropType,
                    endDatePropName, filterJson, "", "", "", defaultColorIndex, customAdded);
        }

        NotionSource(String sourceKey, String dataSourceId, String databaseId, String viewId,
                     String viewType, String viewEmoji, String displayName, String shortLabel,
                     String iconEmoji, String datePropId, String datePropName, String datePropType,
                     String endDatePropName, String filterJson, String filterSummary,
                     String filterDetail, String layoutHint, int defaultColorIndex,
                     boolean customAdded) {
            this.sourceKey = sourceKey;
            this.dataSourceId = dataSourceId;
            this.databaseId = databaseId;
            this.viewId = viewId;
            this.viewType = viewType;
            this.viewEmoji = viewEmoji == null ? "" : viewEmoji;
            this.displayName = displayName;
            this.shortLabel = shortLabel;
            this.iconEmoji = iconEmoji;
            this.datePropId = datePropId;
            this.datePropName = datePropName;
            this.datePropType = datePropType;
            this.endDatePropName = endDatePropName;
            this.filterJson = filterJson;
            this.filterSummary = filterSummary == null ? "" : filterSummary;
            this.filterDetail = filterDetail == null ? "" : filterDetail;
            this.layoutHint = layoutHint == null ? "" : layoutHint;
            this.defaultColorIndex = defaultColorIndex;
            this.customAdded = customAdded;
        }

        /** Everything that the list of calendars and its details can show about it. */
        String look() {
            return TextUtils.join("\n", new Object[]{
                    sourceKey, viewId, viewType, viewEmoji, displayName, shortLabel, iconEmoji,
                    datePropName, datePropType, endDatePropName, filterJson, filterSummary, filterDetail,
                    layoutHint, defaultColorIndex, customAdded});
        }

        private NotionSource withFilter(String filterJson, String filterSummary, String filterDetail) {
            return changed(displayName, shortLabel, datePropName, endDatePropName,
                    filterJson, filterSummary, filterDetail, customAdded);
        }

        private NotionSource asCustomAdded() {
            return changed(displayName, shortLabel, datePropName, endDatePropName,
                    filterJson, filterSummary, filterDetail, true);
        }

        private NotionSource changed(String displayName, String shortLabel, String datePropName,
                                     String endDatePropName, String filterJson, String filterSummary,
                                     String filterDetail, boolean customAdded) {
            NotionSource s = new NotionSource(sourceKey, dataSourceId, databaseId, viewId, viewType, viewEmoji,
                    displayName, shortLabel, iconEmoji, datePropId, datePropName, datePropType, endDatePropName,
                    filterJson, filterSummary, filterDetail, layoutHint, defaultColorIndex, customAdded);
            s.endDatePropId = endDatePropId;
            return s;
        }

        public boolean isDateColumnSource() {
            return "date_prop".equals(viewType)
                    || "database".equals(viewType)
                    || (TextUtils.isEmpty(viewId) && !"custom".equals(viewType));
        }

        public String resolvedBadge() {
            if (isDateColumnSource()) return "🗓️";
            if (!TextUtils.isEmpty(viewEmoji)) return viewEmoji;
            return viewTypeBadge(viewType);
        }

        /** True when this 瀏覽模式's data source has no usable date column (or isn't shared with the Integration). */
        public boolean hasNoDateColumn() {
            return "none".equals(datePropType);
        }

        public String resolvedFilterSummary() {
            if (!TextUtils.isEmpty(filterSummary)) return filterSummary;
            return summarizeFilter(filterJson);
        }

        public String resolvedFilterDetail() {
            if (!TextUtils.isEmpty(filterDetail)) return filterDetail;
            return summarizeFilterDetailed(filterJson);
        }

        public String fullTitleWithIcon() {
            if (!TextUtils.isEmpty(iconEmoji) && !displayName.startsWith(iconEmoji)) {
                return iconEmoji + " " + displayName;
            }
            return displayName;
        }

        /** Clean database title (without internal `[日期欄位]` tags) for event editor target dropdowns. */
        public String writableTargetTitle(boolean includeDateProp) {
            String base = !TextUtils.isEmpty(displayName) ? displayName : shortLabel;
            if (base == null) base = "Notion 資料庫";
            int tagIdx = base.indexOf(" · [日期欄位]");
            if (tagIdx > 0) {
                base = base.substring(0, tagIdx).trim();
            } else if (!TextUtils.isEmpty(shortLabel)) {
                int parenIdx = shortLabel.lastIndexOf(" (");
                base = (parenIdx > 0 && !includeDateProp)
                        ? shortLabel.substring(0, parenIdx).trim()
                        : shortLabel.trim();
            }
            if (includeDateProp && !TextUtils.isEmpty(datePropName)
                    && !base.endsWith("(" + datePropName + ")")
                    && !base.endsWith("（" + datePropName + "）")) {
                base = base + "（" + datePropName + "）";
            }
            if (!TextUtils.isEmpty(iconEmoji) && !base.startsWith(iconEmoji)) {
                return iconEmoji + " " + base;
            }
            return base;
        }

        /** Canonical database-level key uniting all date columns / views of the same Notion database. */
        public String databaseGroupKey() {
            String raw = !TextUtils.isEmpty(databaseId) ? databaseId : dataSourceId;
            String norm = normalizeUuid(raw);
            return !norm.isEmpty() ? ("notion:db:" + norm) : sourceKey;
        }
    }

    public static final class NotionCachedEvent {
        public final String sourceKey;
        public final String pageId;
        public final String title;
        public final String statusLabel;
        public final String notionUrl;
        public final boolean allDay;
        public final long startEpochDay;
        public final long endEpochDay;
        public final long beginMillis;
        public final long endMillis;
        public final boolean hasExplicitEnd;
        /** Text of the note column; null when it has not been read yet or the database has none. */
        String note;
        /** The address column; null when it has not been read yet or the database has none. */
        NotionAddress address;
        /** Minutes from the travel time column; 0 when it is empty or the database has none. */
        int travel;
        /** Linked page ids by relation column; null when the database has no relations. */
        JSONObject links;
        /** The amount column; NaN when it is empty or the database has none. */
        double amount = Double.NaN;
        /** When Notion says the page was last edited, to the minute; "" when not known. */
        String edited = "";

        NotionCachedEvent(String sourceKey, String pageId, String title, String statusLabel,
                          String notionUrl, boolean allDay, long startEpochDay, long endEpochDay,
                          long beginMillis, long endMillis, boolean hasExplicitEnd) {
            this.sourceKey = sourceKey;
            this.pageId = pageId;
            this.title = title;
            this.statusLabel = statusLabel;
            this.notionUrl = notionUrl;
            this.allDay = allDay;
            this.startEpochDay = startEpochDay;
            this.endEpochDay = endEpochDay;
            this.beginMillis = beginMillis;
            this.endMillis = endMillis;
            this.hasExplicitEnd = hasExplicitEnd;
        }
    }

    public static final class CachedWorkspace {
        public final String workspaceName;
        public final List<NotionSource> sources;
        public final List<NotionDatabaseMeta> databases;
        public final List<NotionCachedEvent> events;
        public final String diagnosticNote;

        CachedWorkspace(String workspaceName, List<NotionSource> sources,
                        List<NotionDatabaseMeta> databases, List<NotionCachedEvent> events,
                        String diagnosticNote) {
            this.workspaceName = workspaceName;
            this.sources = sources;
            this.databases = databases;
            this.events = events;
            this.diagnosticNote = diagnosticNote == null ? "" : diagnosticNote;
        }

        public int countEventsForSource(String sourceKey) {
            int count = 0;
            for (NotionCachedEvent ev : events) {
                if (sourceKey.equals(ev.sourceKey)) count++;
            }
            return count;
        }

        public int countEventsForSources(List<NotionSource> groupSources) {
            if (groupSources == null || groupSources.isEmpty()) return 0;
            Set<String> keys = new HashSet<>(groupSources.size() * 2);
            for (NotionSource s : groupSources) {
                keys.add(s.sourceKey);
            }
            int count = 0;
            for (NotionCachedEvent ev : events) {
                if (keys.contains(ev.sourceKey)) count++;
            }
            return count;
        }
    }

    public interface SyncCallback {
        void onSuccess(String workspaceName, int sourceCount, int eventCount);
        void onError(String errorMessage);
    }

    private NotionManager() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NOTION, Context.MODE_PRIVATE);
    }

    public static String getToken(Context context) {
        return prefs(context).getString(KEY_TOKEN, "").trim();
    }

    public static boolean hasToken(Context context) {
        return !getToken(context).isEmpty();
    }

    public static void saveToken(Context context, String rawToken) {
        String clean = rawToken == null ? "" : rawToken.trim();
        if (clean.regionMatches(true, 0, "Bearer ", 0, 7)) {
            clean = clean.substring(7).trim();
        }
        prefs(context).edit().putString(KEY_TOKEN, clean).apply();
    }

    public static synchronized void clearAccount(Context context) {
        prefs(context).edit().clear().apply();
        RECENT_PAGES.clear();
        RECENT_LISTS.clear();
        DS_SCHEMA_MEM_CACHE.clear();
        COLUMN_IDS.clear();
        File f = new File(context.getFilesDir(), CACHE_FILE_NAME);
        if (f.exists()) f.delete();
        cachedFileMtime = -1L;
        cachedWorkspace = null;
    }

    public static long getLastSyncMillis(Context context) {
        return prefs(context).getLong(KEY_LAST_SYNC_MS, 0L);
    }

    public static int getSourceColor(Context context, NotionSource source) {
        int fallback = NOTION_PALETTE[Math.floorMod(source.defaultColorIndex, NOTION_PALETTE.length)];
        SharedPreferences sp = prefs(context);
        if (sp.contains(KEY_COLOR_PREFIX + source.sourceKey)) {
            return sp.getInt(KEY_COLOR_PREFIX + source.sourceKey, fallback) | 0xFF000000;
        }
        String groupKey = source.databaseGroupKey();
        if (sp.contains(KEY_COLOR_PREFIX + groupKey)) {
            return sp.getInt(KEY_COLOR_PREFIX + groupKey, fallback) | 0xFF000000;
        }
        return fallback | 0xFF000000;
    }

    public static void setSourceColor(Context context, String sourceKey, int color) {
        prefs(context).edit().putInt(KEY_COLOR_PREFIX + sourceKey, color | 0xFF000000).apply();
    }

    public static void setDatabaseGroupColor(
            Context context, String groupKey, List<NotionSource> groupSources, int color) {
        int opaque = color | 0xFF000000;
        SharedPreferences.Editor ed = prefs(context).edit();
        if (!TextUtils.isEmpty(groupKey)) {
            ed.putInt(KEY_COLOR_PREFIX + groupKey, opaque);
        }
        if (groupSources != null) {
            for (NotionSource s : groupSources) {
                ed.putInt(KEY_COLOR_PREFIX + s.sourceKey, opaque);
            }
        }
        ed.apply();
    }

    public static int getSourceColorByKey(Context context, String sourceKey, int fallbackColor) {
        if (TextUtils.isEmpty(sourceKey)) return fallbackColor;
        CachedWorkspace ws = loadCache(context);
        if (ws != null) {
            for (NotionSource s : ws.sources) {
                if (sourceKey.equals(s.sourceKey)) {
                    return getSourceColor(context, s);
                }
            }
        }
        return prefs(context).getInt(KEY_COLOR_PREFIX + sourceKey, fallbackColor) | 0xFF000000;
    }

    public static boolean needsDiscoverySchemaUpgrade(Context context) {
        return hasToken(context)
                && prefs(context).getInt(KEY_DISCOVERY_SCHEMA_VER, 0) < CURRENT_DISCOVERY_SCHEMA_VER;
    }

    /**
     * Automatically triggers a one-time full Notion workspace & view discovery upgrade
     * when upgrading to v3.8.5+, cleaning out embedded sub-page linked views and building
     * each database's clean [日期欄位] + [資料庫本體瀏覽模式] lists.
     */
    public static void ensureFilterViewsUpgradedAsync(Context context, SyncCallback optionalCallback) {
        if (!needsDiscoverySchemaUpgrade(context)) return;
        scanWorkspaceAndSyncAsync(context, optionalCallback);
    }

    public static String viewTypeBadge(String viewType) {
        if (viewType == null) return "⊞";
        switch (viewType) {
            case "date_prop":
            case "database":
                return "🗓️";
            case "calendar":
                return "📅";
            case "timeline":
                return "📊";
            case "board":
                return "▤";
            case "list":
                return "☰";
            case "gallery":
                return "▦";
            case "map":
                return "⌖";
            case "table":
                return "⊞";
            case "custom":
                return "✎";
            default:
                return "📅";
        }
    }

    public static String viewTypeLabelTw(String viewType) {
        if (viewType == null) return "瀏覽模式";
        switch (viewType) {
            case "date_prop":
            case "database":
                return "日期欄位清單";
            case "calendar":
                return "日曆模式";
            case "timeline":
                return "時間軸模式";
            case "board":
                return "看板模式";
            case "list":
                return "清單模式";
            case "gallery":
                return "畫廊模式";
            case "map":
                return "地圖模式";
            case "table":
                return "表格模式";
            case "custom":
                return "自訂檢視";
            default:
                return "瀏覽模式";
        }
    }

    /** Produces a concise 1-line human-readable Traditional Chinese summary of a Notion view's filter JSON. */
    public static String summarizeFilter(String filterJson) {
        return summarizeFilterWithEntities(filterJson, null);
    }

    private static String summarizeFilterWithEntities(String filterJson, Map<String, String> entityCache) {
        if (TextUtils.isEmpty(filterJson)) return "";
        try {
            JSONObject root = new JSONObject(filterJson);
            List<String> parts = new ArrayList<>(6);
            collectFilterSummaries(root, parts, entityCache, false, 8);
            if (parts.isEmpty()) return "🔍 已套用檢視篩選";
            int show = Math.min(2, parts.size());
            StringBuilder sb = new StringBuilder("🔍 ");
            for (int i = 0; i < show; i++) {
                if (i > 0) sb.append(" · ");
                sb.append(parts.get(i));
            }
            if (parts.size() > show) {
                sb.append("（另 +").append(parts.size() - show).append(" 項條件）");
            }
            return sb.toString();
        } catch (Exception e) {
            return "🔍 已套用檢視篩選";
        }
    }

    /** Produces a full multi-line human-readable Traditional Chinese breakdown of all filter conditions. */
    public static String summarizeFilterDetailed(String filterJson) {
        return summarizeFilterDetailedWithEntities(filterJson, null);
    }

    private static String summarizeFilterDetailedWithEntities(String filterJson, Map<String, String> entityCache) {
        if (TextUtils.isEmpty(filterJson)) return "";
        try {
            JSONObject root = new JSONObject(filterJson);
            List<String> lines = new ArrayList<>();
            collectFilterSummaries(root, lines, entityCache, true, 50);
            if (lines.isEmpty()) return "• 已套用自訂篩選條件";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) {
                if (i > 0) sb.append('\n');
                sb.append("• ").append(lines.get(i));
            }
            return sb.toString();
        } catch (Exception e) {
            return "• 已套用自訂篩選條件";
        }
    }

    /** Builds a full human-readable inspection sheet for the ⓘ button on any Notion row. */
    public static String buildFullSourceDetailText(NotionSource src, String dbTitle, int evCount) {
        if (src == null) return "";
        StringBuilder sb = new StringBuilder();
        if (!TextUtils.isEmpty(dbTitle)) {
            sb.append("📁 所屬資料庫：").append(dbTitle).append('\n');
        }
        if (src.isDateColumnSource()) {
            sb.append("🏷️ 清單性質：日期欄位清單（依此欄位讀取全部項目）\n");
        } else {
            sb.append("🏷️ 清單性質：資料庫頂層瀏覽模式（")
                    .append(viewTypeLabelTw(src.viewType))
                    .append("）\n");
        }
        if (!TextUtils.isEmpty(src.datePropName)) {
            sb.append("📅 排程日期欄位：").append(src.datePropName);
            if (!TextUtils.isEmpty(src.endDatePropName) && !src.endDatePropName.equals(src.datePropName)) {
                sb.append(" ～ ").append(src.endDatePropName);
            }
            sb.append('\n');
        }
        if (!TextUtils.isEmpty(src.layoutHint) && !src.isDateColumnSource()) {
            sb.append("⚙️ 檢視呈現設定：").append(src.layoutHint).append('\n');
        }
        sb.append("📊 目前同步行程：").append(evCount).append(" 筆\n\n");

        sb.append("🔍 篩選條件明細：\n");
        if (src.isDateColumnSource()) {
            sb.append("無篩選條件 — 直接顯示此資料庫中所有在「")
                    .append(TextUtils.isEmpty(src.datePropName) ? "日期" : src.datePropName)
                    .append("」欄位填有日期的項目。");
        } else if (TextUtils.isEmpty(src.filterJson)) {
            sb.append("無篩選條件 — 此瀏覽模式在 Notion 中未設定任何 Filter（顯示全部具備日期的項目）。");
        } else {
            String detail = src.resolvedFilterDetail();
            sb.append(TextUtils.isEmpty(detail) ? "• 已套用 Notion 檢視篩選" : detail);
        }
        return sb.toString();
    }

    private static void collectFilterSummaries(
            JSONObject node,
            List<String> out,
            Map<String, String> entityCache,
            boolean detailed,
            int maxItems) {
        if (node == null || out.size() >= maxItems) return;
        if (node.has("and")) {
            JSONArray arr = node.optJSONArray("and");
            if (arr != null) {
                for (int i = 0; i < arr.length() && out.size() < maxItems; i++) {
                    collectFilterSummaries(arr.optJSONObject(i), out, entityCache, detailed, maxItems);
                }
            }
            return;
        }
        if (node.has("or")) {
            JSONArray arr = node.optJSONArray("or");
            if (arr != null) {
                List<String> orParts = new ArrayList<>();
                int orCap = detailed ? 12 : 3;
                for (int i = 0; i < arr.length() && orParts.size() < orCap; i++) {
                    collectFilterSummaries(arr.optJSONObject(i), orParts, entityCache, detailed, orCap);
                }
                if (!orParts.isEmpty()) {
                    String joined = TextUtils.join(" 或 ", orParts);
                    out.add(detailed && orParts.size() > 1 ? ("符合任一：（" + joined + "）") : joined);
                }
            }
            return;
        }

        String prop = optCleanString(node, "property");
        if (prop.isEmpty()) prop = optCleanString(node, "timestamp");
        if (prop.isEmpty()) return;
        if ("created_time".equals(prop)) prop = "建立時間";
        else if ("last_edited_time".equals(prop)) prop = "最後編輯時間";
        else prop = humanizeNotionSystemPropName(prop);

        Iterator<String> keys = node.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if ("property".equals(k) || "timestamp".equals(k) || "type".equals(k)) continue;
            JSONObject cond = node.optJSONObject(k);
            if (cond != null && cond.length() > 0) {
                String desc = describeConditionObject(prop, cond, entityCache, detailed);
                if (!desc.isEmpty()) {
                    out.add(desc);
                    return;
                }
            }
        }
    }

    private static String describeConditionObject(
            String prop, JSONObject cond, Map<String, String> entityCache, boolean detailed) {
        Iterator<String> ops = cond.keys();
        while (ops.hasNext()) {
            String op = ops.next();
            Object rawVal = cond.opt(op);

            // Zero-argument operators (value in Notion JSON is `true` or `{}`)
            switch (op) {
                case "is_empty":
                    return detailed ? ("「" + prop + "」為空白") : (prop + "(空)");
                case "is_not_empty":
                    return detailed ? ("「" + prop + "」不為空白") : (prop + "(有值)");
                case "past_week":
                    return detailed ? ("「" + prop + "」在過去一週內") : (prop + ":過去一週");
                case "past_month":
                    return detailed ? ("「" + prop + "」在過去一個月內") : (prop + ":過去一月");
                case "past_year":
                    return detailed ? ("「" + prop + "」在過去一年內") : (prop + ":過去一年");
                case "next_week":
                    return detailed ? ("「" + prop + "」在未來一週內") : (prop + ":未來一週");
                case "next_month":
                    return detailed ? ("「" + prop + "」在未來一個月內") : (prop + ":未來一月");
                case "next_year":
                    return detailed ? ("「" + prop + "」在未來一年內") : (prop + ":未來一年");
                case "this_week":
                    return detailed ? ("「" + prop + "」在本週") : (prop + ":本週");
                case "this_month":
                    return detailed ? ("「" + prop + "」在本月") : (prop + ":本月");
                case "this_year":
                    return detailed ? ("「" + prop + "」在今年") : (prop + ":今年");
                default:
                    break;
            }

            // Nested formula / rollup condition wrapper (e.g. formula.checkbox.equals, rollup.any.select.equals)
            if (rawVal instanceof JSONObject) {
                JSONObject subObj = (JSONObject) rawVal;
                if (subObj.length() > 0) {
                    String prefixProp = prop;
                    if ("none".equals(op)) prefixProp = prop + "(皆不滿足)";
                    String nested = describeConditionObject(prefixProp, subObj, entityCache, detailed);
                    if (!nested.isEmpty()) return nested;
                }
            }

            String valStr = formatFilterValue(rawVal, entityCache, detailed);
            switch (op) {
                case "equals":
                case "group_equals":
                    return detailed ? ("「" + prop + "」等於 " + valStr) : (prop + " = " + valStr);
                case "does_not_equal":
                case "group_does_not_equal":
                    return detailed ? ("「" + prop + "」不等於 " + valStr) : (prop + " ≠ " + valStr);
                case "contains":
                    return detailed ? ("「" + prop + "」包含 " + valStr) : (prop + " 含 " + valStr);
                case "does_not_contain":
                    return detailed ? ("「" + prop + "」不包含 " + valStr) : (prop + " 不含 " + valStr);
                case "starts_with":
                    return detailed ? ("「" + prop + "」開頭為 " + valStr) : (prop + "開頭:" + valStr);
                case "ends_with":
                    return detailed ? ("「" + prop + "」結尾為 " + valStr) : (prop + "結尾:" + valStr);
                case "greater_than":
                    return detailed ? ("「" + prop + "」> " + valStr) : (prop + " > " + valStr);
                case "less_than":
                    return detailed ? ("「" + prop + "」< " + valStr) : (prop + " < " + valStr);
                case "greater_than_or_equal_to":
                    return detailed ? ("「" + prop + "」≥ " + valStr) : (prop + " ≥ " + valStr);
                case "less_than_or_equal_to":
                    return detailed ? ("「" + prop + "」≤ " + valStr) : (prop + " ≤ " + valStr);
                case "before":
                    return detailed ? ("「" + prop + "」早於 " + valStr) : (prop + " 早於 " + valStr);
                case "after":
                    return detailed ? ("「" + prop + "」晚於 " + valStr) : (prop + " 晚於 " + valStr);
                case "on_or_before":
                    return detailed ? ("「" + prop + "」不晚於 " + valStr) : (prop + " ≤ " + valStr);
                case "on_or_after":
                    return detailed ? ("「" + prop + "」不早於 " + valStr) : (prop + " ≥ " + valStr);
                default:
                    if (!valStr.isEmpty() && !"{}".equals(valStr)) {
                        return detailed ? ("「" + prop + "」：" + valStr) : (prop + ":" + valStr);
                    }
                    return prop;
            }
        }
        return "";
    }

    /** Translates Notion relative-date filter tokens (e.g. `today`, `one_week_ago`) into 中文. */
    private static String translateRelativeDateToken(String raw) {
        if (raw == null) return "";
        switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "today": return "今天";
            case "tomorrow": return "明天";
            case "yesterday": return "昨天";
            case "one_week_ago": return "一週前";
            case "one_week_from_now": return "一週後";
            case "one_month_ago": return "一個月前";
            case "one_month_from_now": return "一個月後";
            case "this_week": return "本週";
            case "next_week": return "下週";
            case "last_week": return "上週";
            case "this_month": return "本月";
            case "next_month": return "下個月";
            case "last_month": return "上個月";
            default: return "";
        }
    }

    private static String formatFilterValue(Object rawVal, Map<String, String> entityCache, boolean detailed) {
        if (rawVal == null) return "";
        if (rawVal instanceof Boolean) {
            return ((Boolean) rawVal) ? "已勾選" : "未勾選";
        }
        if (rawVal instanceof JSONArray) {
            JSONArray a = (JSONArray) rawVal;
            List<String> items = new ArrayList<>();
            int limit = detailed ? a.length() : Math.min(3, a.length());
            for (int i = 0; i < limit; i++) {
                items.add(formatFilterValue(a.opt(i), entityCache, detailed));
            }
            String sep = detailed ? "、" : "/";
            return TextUtils.join(sep, items) + (a.length() > limit ? "…" : "");
        }
        String s = String.valueOf(rawVal).trim();
        if ("me".equalsIgnoreCase(s)) return "我";
        if ("To-do".equalsIgnoreCase(s)) return detailed ? "「待辦 (To-do)」" : "待辦";
        if ("In progress".equalsIgnoreCase(s)) return detailed ? "「進行中 (In progress)」" : "進行中";
        if ("Complete".equalsIgnoreCase(s)) return detailed ? "「已完成 (Complete)」" : "已完成";
        String relDate = translateRelativeDateToken(s);
        if (!relDate.isEmpty()) return detailed ? ("「" + relDate + "」") : relDate;

        // Never show raw 32/36-char UUID hex strings in UI! Resolve to entity/page title or clean Chinese label.
        String normHex = s.replace("-", "");
        if (normHex.length() == 32 && HEX32_PATTERN.matcher(s).matches()) {
            String key = normHex.toLowerCase(Locale.ROOT);
            String resolved = entityCache != null ? entityCache.get(key) : null;
            if (TextUtils.isEmpty(resolved)) {
                CachedWorkspace ws = cachedWorkspace;
                if (ws != null) {
                    for (NotionCachedEvent ev : ws.events) {
                        if (key.equals(normalizeUuid(ev.pageId)) && !TextUtils.isEmpty(ev.title)) {
                            resolved = ev.title;
                            break;
                        }
                    }
                }
            }
            if (!TextUtils.isEmpty(resolved)) {
                return "「" + resolved + "」";
            }
            return "「指定關聯項目」";
        }
        return detailed ? ("「" + s + "」") : s;
    }

    /**
     * Full workspace discovery + event sync.
     */
    public static void scanWorkspaceAndSyncAsync(Context context, SyncCallback callback) {
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            if (!SYNC_IN_PROGRESS.compareAndSet(false, true)) {
                postErr(callback, "正在同步 Notion 中，請稍候…");
                return;
            }
            final long startedAt = SystemClock.elapsedRealtime();
            try {
                String token = getToken(appContext);
                if (token.isEmpty()) {
                    postErr(callback, "請先貼上 Notion Integration Secret Token");
                    return;
                }

                // 1. Verify token & resolve workspace name + owner user UUID (for "me" filters)
                HttpResult meRes = requestNotion(token, "GET", "/users/me", null, null);
                if (meRes.code == 401) {
                    postErr(callback, "Notion Token 無效 (HTTP 401)，請確認複製了正確的 Internal Integration Secret");
                    return;
                }
                if (meRes.code != 200) {
                    postErr(callback, "連線 Notion 失敗 (HTTP " + meRes.code + ")：" + meRes.errorMsg);
                    return;
                }

                JSONObject meJson = new JSONObject(meRes.body);
                String workspaceName = "Notion";
                String ownerUserId = "";
                JSONObject botObj = meJson.optJSONObject("bot");
                if (botObj != null) {
                    if (!TextUtils.isEmpty(botObj.optString("workspace_name"))) {
                        workspaceName = botObj.optString("workspace_name");
                    }
                    JSONObject owner = botObj.optJSONObject("owner");
                    if (owner != null && "user".equals(owner.optString("type"))) {
                        JSONObject u = owner.optJSONObject("user");
                        if (u != null) ownerUserId = optCleanString(u, "id");
                    }
                } else if (!TextUtils.isEmpty(meJson.optString("name"))) {
                    workspaceName = meJson.optString("name");
                }
                if (ownerUserId.isEmpty()) {
                    ownerUserId = discoverFirstPersonUserId(token);
                }

                final int prevSchemaVer = prefs(appContext).getInt(KEY_DISCOVERY_SCHEMA_VER, 0);
                CachedWorkspace oldCache = loadCache(appContext);
                List<NotionSource> preservedManualCustom = new ArrayList<>();
                Set<String> urlAddedDsIds = new HashSet<>();
                if (oldCache != null) {
                    for (NotionSource s : oldCache.sources) {
                        if (s.sourceKey != null && s.sourceKey.startsWith("notion:custom:")) {
                            preservedManualCustom.add(s);
                        } else if (s.customAdded && !TextUtils.isEmpty(s.dataSourceId)) {
                            urlAddedDsIds.add(s.dataSourceId);
                        }
                    }
                }

                // 2. Multi-pronged discovery of all accessible data_sources
                Map<String, JSONObject> dbContainerCache = new HashMap<>();
                Map<String, String> entityNameCache = new HashMap<>();
                List<JSONObject> rawDataSources = discoverAllDataSources(token, dbContainerCache);
                DiscoveryCtx scanCtx = new DiscoveryCtx(dbContainerCache, entityNameCache);

                Set<String> seenDsNorm = new HashSet<>();
                for (JSONObject ds : rawDataSources) {
                    String id = optCleanString(ds, "id");
                    if (!id.isEmpty()) seenDsNorm.add(normalizeUuid(id));
                }
                // Ensure any database previously added by URL is also cleanly rebuilt under v3 rules
                for (String extraDsId : urlAddedDsIds) {
                    if (!seenDsNorm.contains(normalizeUuid(extraDsId))) {
                        HttpResult dsRes = requestNotion(token, "GET", "/data_sources/" + extraDsId, null, null);
                        if (dsRes.code == 200) {
                            rawDataSources.add(new JSONObject(dsRes.body));
                            seenDsNorm.add(normalizeUuid(extraDsId));
                        }
                    }
                }

                List<NotionDatabaseMeta> discoveredDbs = new ArrayList<>();
                List<NotionSource> discoveredSources = new ArrayList<>();
                int colorCounter = 0;

                for (JSONObject ds : rawDataSources) {
                    if (ds.optBoolean("in_trash", false) || ds.optBoolean("is_archived", false)
                            || ds.optBoolean("archived", false)) {
                        continue;
                    }
                    String dsId = optCleanString(ds, "id");
                    if (dsId.isEmpty()) continue;

                    BuildDbResult built = buildMetaAndSourcesForDataSource(
                            token, ds, scanCtx, colorCounter);
                    if (built != null) {
                        discoveredDbs.add(built.meta);
                        boolean wasUrlAdded = urlAddedDsIds.contains(dsId);
                        if (wasUrlAdded) {
                            for (NotionSource s : built.sources) {
                                discoveredSources.add(s.asCustomAdded());
                            }
                        } else {
                            discoveredSources.addAll(built.sources);
                        }
                        colorCounter = built.nextColorCounter;
                    }
                }

                // Re-attach user-created custom sources (`notion:custom:...`)
                Set<String> existingKeys = new HashSet<>();
                for (NotionSource s : discoveredSources) existingKeys.add(s.sourceKey);
                Set<String> dateColumnSigs = new HashSet<>();
                for (NotionSource s : discoveredSources) {
                    if ("date_prop".equals(s.viewType)) {
                        dateColumnSigs.add(normalizeUuid(s.dataSourceId) + "|" + s.datePropName);
                    }
                }
                for (NotionSource custom : preservedManualCustom) {
                    // v4 cleanup: a nameless custom list without view/filter (e.g. "✨ (Date)") is an exact
                    // duplicate of the auto-generated [日期欄位] row and only confused the 瀏覽模式 count.
                    if (prevSchemaVer < 4
                            && TextUtils.isEmpty(custom.viewId)
                            && TextUtils.isEmpty(custom.filterJson)
                            && dateColumnSigs.contains(normalizeUuid(custom.dataSourceId) + "|" + custom.datePropName)) {
                        continue;
                    }
                    if (!existingKeys.contains(custom.sourceKey)) {
                        discoveredSources.add(custom);
                        existingKeys.add(custom.sourceKey);
                    }
                }

                // 3. Query events for all NotionSources visible on at least one widget
                refreshStatusStages(appContext, token, discoveredSources, false, true);
                QueryBatchResult qRes = queryEventsForSources(
                        appContext, token, ownerUserId, discoveredSources,
                        oldCache != null ? oldCache.events : Collections.emptyList());

                CachedWorkspace newWs = new CachedWorkspace(
                        workspaceName, discoveredSources, discoveredDbs, qRes.events, qRes.diagnosticNote);
                saveSyncedCache(appContext, newWs, startedAt);
                prefs(appContext).edit()
                        .putString(KEY_WORKSPACE_NAME, workspaceName)
                        .putString(KEY_OWNER_USER_ID, ownerUserId)
                        .putInt(KEY_DISCOVERY_SCHEMA_VER, CURRENT_DISCOVERY_SCHEMA_VER)
                        .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
                        .putLong(KEY_LAST_VIEW_FILTER_SYNC_MS, System.currentTimeMillis())
                        .apply();
                if (prevSchemaVer < 4) {
                    resetNotionLeafOrderToNativeViewOrder(appContext, oldCache, discoveredSources);
                }

                calendarChanged(appContext);

                final String finalWsName = workspaceName;
                final int srcCount = discoveredSources.size();
                final int evCount = qRes.events.size();
                if (callback != null) {
                    MAIN_HANDLER.post(() -> callback.onSuccess(finalWsName, srcCount, evCount));
                }
            } catch (Exception e) {
                postErr(callback, "Notion 同步發生錯誤：" + e.getMessage());
            } finally {
                SYNC_IN_PROGRESS.set(false);
            }
        });
    }

    /**
     * One-time v4 upgrade: collapses every stale per-view entry of a Notion database in the saved
     * calendar order into a single database-group slot (keeping its position among Google calendars),
     * and clears old "detached" flags — so each group starts again in Notion's exact 瀏覽模式 tab order.
     */
    private static void resetNotionLeafOrderToNativeViewOrder(
            Context context, CachedWorkspace oldCache, List<NotionSource> newSources) {
        try {
            Map<String, String> keyToGroup = new HashMap<>();
            if (oldCache != null) {
                for (NotionSource s : oldCache.sources) keyToGroup.put(s.sourceKey, s.databaseGroupKey());
            }
            for (NotionSource s : newSources) keyToGroup.put(s.sourceKey, s.databaseGroupKey());

            List<String> oldOrder = AppPrefs.getCalendarOrder(context);
            List<String> migrated = new ArrayList<>(oldOrder.size());
            Set<String> placedGroups = new HashSet<>();
            for (String k : oldOrder) {
                String g = keyToGroup.get(k);
                if (g == null && k.startsWith("notion:db:")) g = k;
                if (g == null && k.startsWith("notion:")) continue; // stale key of a removed view
                if (g == null) {
                    migrated.add(k);
                } else if (placedGroups.add(g)) {
                    migrated.add(g);
                }
            }
            AppPrefs.setCalendarOrder(context, migrated);
            AppPrefs.setDetachedNotionSources(context, Collections.emptySet());
        } catch (Exception ignored) {
        }
    }

    /**
     * Directly adds a Notion database by pasted Notion URL or 32-char ID (bypasses search index lag).
     */
    public static void addDatabaseByUrlOrIdAsync(Context context, String rawInput, SyncCallback callback) {
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            String token = getToken(appContext);
            if (token.isEmpty()) {
                postErr(callback, "請先貼上 Notion Token 並儲存");
                return;
            }
            String extractedId = extractNotionUuid(rawInput);
            if (extractedId.isEmpty()) {
                postErr(callback, "無法從輸入內容辨識出 32 碼 Notion 資料庫網址或 ID");
                return;
            }

            if (!SYNC_IN_PROGRESS.compareAndSet(false, true)) {
                postErr(callback, "正在同步 Notion 中，請稍候…");
                return;
            }
            try {
                Map<String, JSONObject> dbCache = new HashMap<>();
                Map<String, String> entityNameCache = new HashMap<>();
                List<JSONObject> targetDataSources = new ArrayList<>();

                // Try as database_id first (most Notion URLs contain database_id before ?v=...)
                HttpResult dbRes = requestNotion(token, "GET", "/databases/" + extractedId, null, null);
                if (dbRes.code == 200) {
                    JSONObject dbObj = new JSONObject(dbRes.body);
                    dbCache.put(formatUuid(extractedId), dbObj);
                    dbCache.put(extractedId, dbObj);
                    JSONArray dsStubs = dbObj.optJSONArray("data_sources");
                    if (dsStubs != null && dsStubs.length() > 0) {
                        for (int i = 0; i < dsStubs.length(); i++) {
                            String dsId = dsStubs.getJSONObject(i).optString("id", "");
                            if (!dsId.isEmpty()) {
                                HttpResult dsRes = requestNotion(token, "GET", "/data_sources/" + dsId, null, null);
                                if (dsRes.code == 200) {
                                    targetDataSources.add(new JSONObject(dsRes.body));
                                }
                            }
                        }
                    }
                } else if (dbRes.code == 403) {
                    postErr(callback, "權限不足 (HTTP 403)：請到 Notion Integration 設定確認已開啟「Read content（讀取內容）」權限！");
                    return;
                }

                // Also try directly as data_source_id
                if (targetDataSources.isEmpty()) {
                    HttpResult dsRes = requestNotion(token, "GET", "/data_sources/" + extractedId, null, null);
                    if (dsRes.code == 200) {
                        targetDataSources.add(new JSONObject(dsRes.body));
                    } else if (dbRes.code == 404) {
                        postErr(callback, "Notion 回傳找不到此資料庫 (HTTP 404)！\n這代表該「原始資料庫」尚未授權給你的 Integration。\n請在 Notion 打開該資料庫本體 → 右上角「•••」→「Connections」加入你的 Integration，或到 Notion Integration 的「Access」分頁勾選它！");
                        return;
                    } else {
                        postErr(callback, "讀取資料庫失敗 (HTTP " + dbRes.code + ")：" + dbRes.errorMsg);
                        return;
                    }
                }

                CachedWorkspace ws = loadCache(appContext);
                String wsName = ws != null ? ws.workspaceName : prefs(appContext).getString(KEY_WORKSPACE_NAME, "Notion");
                List<NotionDatabaseMeta> dbs = ws != null ? new ArrayList<>(ws.databases) : new ArrayList<>();
                List<NotionSource> sources = ws != null ? new ArrayList<>(ws.sources) : new ArrayList<>();
                Set<String> existingKeys = new HashSet<>();
                for (NotionSource s : sources) existingKeys.add(s.sourceKey);
                Set<String> existingDsIds = new HashSet<>();
                for (NotionDatabaseMeta m : dbs) existingDsIds.add(normalizeUuid(m.dataSourceId));

                int addedCount = 0;
                int colorCounter = sources.size();
                DiscoveryCtx addCtx = new DiscoveryCtx(dbCache, entityNameCache);
                for (JSONObject ds : targetDataSources) {
                    BuildDbResult built = buildMetaAndSourcesForDataSource(
                            token, ds, addCtx, colorCounter);
                    if (built == null) continue;
                    colorCounter = built.nextColorCounter;
                    if (!existingDsIds.contains(normalizeUuid(built.meta.dataSourceId))) {
                        dbs.add(built.meta);
                        existingDsIds.add(normalizeUuid(built.meta.dataSourceId));
                    }
                    for (NotionSource s : built.sources) {
                        NotionSource asCustom = s.asCustomAdded();
                        if (existingKeys.add(asCustom.sourceKey)) {
                            sources.add(asCustom);
                            addedCount++;
                        }
                    }
                }

                if (addedCount == 0 && existingKeys.isEmpty()) {
                    postErr(callback, "此資料庫中沒有找到可用的日期欄位");
                    return;
                }

                String ownerUserId = prefs(appContext).getString(KEY_OWNER_USER_ID, "");
                refreshStatusStages(appContext, token, sources, false, true);
                QueryBatchResult qRes = queryEventsForSources(
                        appContext, token, ownerUserId, sources,
                        ws != null ? ws.events : Collections.emptyList());
                CachedWorkspace updated = new CachedWorkspace(wsName, sources, dbs, qRes.events, qRes.diagnosticNote);
                saveCache(appContext, updated);
                prefs(appContext).edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply();
                CalendarWidgetProvider.updateAll(appContext);

                final int totalSrc = sources.size();
                final int totalEv = qRes.events.size();
                if (callback != null) {
                    MAIN_HANDLER.post(() -> callback.onSuccess(wsName, totalSrc, totalEv));
                }
            } catch (Exception e) {
                postErr(callback, "加入資料庫失敗：" + e.getMessage());
            } finally {
                SYNC_IN_PROGRESS.set(false);
            }
        });
    }

    private static final class BuildDbResult {
        final NotionDatabaseMeta meta;
        final List<NotionSource> sources;
        final int nextColorCounter;

        BuildDbResult(NotionDatabaseMeta meta, List<NotionSource> sources, int nextColorCounter) {
            this.meta = meta;
            this.sources = sources;
            this.nextColorCounter = nextColorCounter;
        }
    }

    /** Shared per-scan caches so each database's 瀏覽模式 are fetched exactly once. */
    private static final class DiscoveryCtx {
        final Map<String, JSONObject> dbContainerCache;
        final Map<String, String> entityNameCache;
        final Map<String, JSONObject> dsJsonCache = new HashMap<>();
        final Map<String, SchemaInfo> schemaCache = new HashMap<>();
        final Map<String, List<ViewOption>> viewsByDb = new HashMap<>();
        final Set<String> claimedViewDbs = new HashSet<>();

        DiscoveryCtx(Map<String, JSONObject> dbContainerCache, Map<String, String> entityNameCache) {
            this.dbContainerCache = dbContainerCache;
            this.entityNameCache = entityNameCache;
        }
    }

    /** Date-capable property index of one data source. */
    private static final class SchemaInfo {
        final List<DatePropOption> primary = new ArrayList<>();
        final List<DatePropOption> formulaOrRollup = new ArrayList<>();
        final List<DatePropOption> all = new ArrayList<>();
        final Map<String, DatePropOption> lookup = new HashMap<>();
        final Map<String, String> propIdToName = new HashMap<>();

        static SchemaInfo fromProperties(JSONObject propsObj) {
            SchemaInfo info = new SchemaInfo();
            if (propsObj == null) return info;
            Iterator<String> keys = propsObj.keys();
            while (keys.hasNext()) {
                String propName = keys.next();
                JSONObject p = propsObj.optJSONObject(propName);
                if (p == null) continue;
                String pType = p.optString("type", "");
                String pId = p.optString("id", propName);
                info.propIdToName.put(pId, propName);
                info.propIdToName.put(decodePropId(pId), propName);
                info.propIdToName.put(propName, propName);
                if ("date".equals(pType) || "formula".equals(pType) || "rollup".equals(pType)
                        || "created_time".equals(pType) || "last_edited_time".equals(pType)) {
                    DatePropOption opt = new DatePropOption(pId, propName, pType);
                    info.all.add(opt);
                    info.lookup.put(pId, opt);
                    info.lookup.put(decodePropId(pId), opt);
                    info.lookup.put(propName, opt);
                    if ("date".equals(pType)) {
                        info.primary.add(opt);
                    } else if ("formula".equals(pType) || "rollup".equals(pType)) {
                        info.formulaOrRollup.add(opt);
                    }
                }
            }
            return info;
        }
    }

    private static JSONObject getDatabaseContainer(String token, String dbId, DiscoveryCtx ctx) {
        if (TextUtils.isEmpty(dbId)) return null;
        JSONObject dbObj = ctx.dbContainerCache.get(dbId);
        if (dbObj == null) dbObj = ctx.dbContainerCache.get(formatUuid(dbId));
        if (dbObj != null) return dbObj;
        try {
            HttpResult dbRes = requestNotion(token, "GET", "/databases/" + dbId, null, null);
            if (dbRes.code == 200) {
                dbObj = new JSONObject(dbRes.body);
                ctx.dbContainerCache.put(dbId, dbObj);
            }
        } catch (Exception ignored) {
        }
        return dbObj;
    }

    /** Returns (cached) schema of any data source, or null when it is unshared / unavailable. */
    private static SchemaInfo getSchemaForDataSource(String token, String dsId, DiscoveryCtx ctx) {
        String norm = normalizeUuid(dsId);
        if (norm.isEmpty()) return null;
        if (ctx.schemaCache.containsKey(norm)) return ctx.schemaCache.get(norm);
        SchemaInfo info = null;
        try {
            JSONObject dsJson = ctx.dsJsonCache.get(norm);
            if (dsJson == null) {
                HttpResult res = requestNotion(token, "GET", "/data_sources/" + dsId, null, null);
                if (res.code == 200) {
                    dsJson = new JSONObject(res.body);
                    ctx.dsJsonCache.put(norm, dsJson);
                }
            }
            if (dsJson != null && dsJson.optJSONObject("properties") != null) {
                rememberSchema(dsId, dsJson.getJSONObject("properties"));
            }
            if (dsJson != null) {
                info = SchemaInfo.fromProperties(dsJson.optJSONObject("properties"));
            }
        } catch (Exception ignored) {
        }
        ctx.schemaCache.put(norm, info);
        return info;
    }

    private static BuildDbResult buildMetaAndSourcesForDataSource(
            String token,
            JSONObject ds,
            DiscoveryCtx ctx,
            int colorCounter) throws Exception {

        String dsId = optCleanString(ds, "id");
        if (dsId.isEmpty()) return null;

        String dbId = "";
        JSONObject parent = ds.optJSONObject("parent");
        if (parent != null) {
            dbId = optCleanString(parent, "database_id");
        }

        String dsTitle = extractPlainText(ds.optJSONArray("title")).trim();
        String iconEmoji = extractEmoji(ds.optJSONObject("icon"));
        JSONObject propsObj = ds.optJSONObject("properties");

        if (dbId.isEmpty() || propsObj == null || propsObj.length() == 0) {
            HttpResult fullDsRes = requestNotion(token, "GET", "/data_sources/" + dsId, null, null);
            if (fullDsRes.code == 200) {
                JSONObject fullDs = new JSONObject(fullDsRes.body);
                if (dbId.isEmpty()) {
                    JSONObject fullParent = fullDs.optJSONObject("parent");
                    if (fullParent != null) {
                        dbId = optCleanString(fullParent, "database_id");
                    }
                }
                if (propsObj == null || propsObj.length() == 0) {
                    propsObj = fullDs.optJSONObject("properties");
                }
                if (dsTitle.isEmpty()) {
                    dsTitle = extractPlainText(fullDs.optJSONArray("title")).trim();
                }
                if (iconEmoji.isEmpty()) {
                    iconEmoji = extractEmoji(fullDs.optJSONObject("icon"));
                }
            }
        }
        if (propsObj == null) return null;

        // Always prefer the owning database container's LIVE title (e.g. renamed "李哲逸 LI CHE YI"),
        // because a data source keeps its original name after the database header is renamed.
        JSONObject dbObj = getDatabaseContainer(token, dbId, ctx);
        if (dbObj != null) {
            String containerTitle = extractPlainText(dbObj.optJSONArray("title")).trim();
            String containerEmoji = extractEmoji(dbObj.optJSONObject("icon"));
            JSONArray dsStubs = dbObj.optJSONArray("data_sources");
            boolean multiSource = dsStubs != null && dsStubs.length() > 1;
            if (!containerTitle.isEmpty()) {
                if (multiSource && !dsTitle.isEmpty() && !"Default".equalsIgnoreCase(dsTitle)
                        && !dsTitle.equalsIgnoreCase(containerTitle)) {
                    dsTitle = containerTitle + " · " + dsTitle;
                } else {
                    dsTitle = containerTitle;
                }
            }
            if (!containerEmoji.isEmpty()) {
                iconEmoji = containerEmoji;
            }
        }
        if (dsTitle.isEmpty()) dsTitle = "未命名資料庫";

        rememberSchema(dsId, propsObj);
        SchemaInfo local = SchemaInfo.fromProperties(propsObj);
        ctx.schemaCache.put(normalizeUuid(dsId), local);
        if (local.all.isEmpty()) return null;

        // Every top-level 瀏覽模式 of the database container, in Notion's own tab order. Fetched once per
        // database; views that read a DIFFERENT data source keep their own target schema.
        String normDb = normalizeUuid(dbId);
        boolean alreadyClaimed = !normDb.isEmpty() && ctx.claimedViewDbs.contains(normDb);
        List<ViewOption> topLevelViews = alreadyClaimed
                ? new ArrayList<>()
                : fetchViewsForDatabase(token, dsId, dbId, local.propIdToName, ctx);

        boolean hasCalOrTimelineTopView = false;
        for (ViewOption v : topLevelViews) {
            if ("calendar".equals(v.type) || "timeline".equals(v.type)) {
                hasCalOrTimelineTopView = true;
                break;
            }
        }

        // Only treat as a calendar-relevant database if it has at least one `date` property
        // OR an explicit Calendar / Timeline top-level view on the database itself.
        if (local.primary.isEmpty() && !hasCalOrTimelineTopView) {
            return null;
        }
        if (!normDb.isEmpty() && !topLevelViews.isEmpty()) {
            ctx.claimedViewDbs.add(normDb);
        }

        NotionDatabaseMeta meta = new NotionDatabaseMeta(
                dsId, dbId, dsTitle, iconEmoji, local.all, topLevelViews);
        List<NotionSource> sources = new ArrayList<>();

        // Category 1: 每個「日期欄位 (`date` property)」各自一個清單
        boolean singleSourceOnly = local.primary.size() == 1 && topLevelViews.isEmpty();
        for (DatePropOption dp : local.primary) {
            String displayName = singleSourceOnly
                    ? dsTitle
                    : (dsTitle + " · [日期欄位] " + dp.name);
            String shortLabel = singleSourceOnly ? dsTitle : (dsTitle + " (" + dp.name + ")");
            sources.add(new NotionSource(
                    "notion:ds:" + dsId + ":" + dp.id,
                    dsId,
                    dbId,
                    "",
                    "date_prop",
                    "🗓️",
                    displayName,
                    shortLabel,
                    iconEmoji,
                    dp.id,
                    dp.name,
                    dp.type,
                    "",
                    "",
                    "",
                    "",
                    "讀取此日期欄位的全部項目",
                    colorCounter++,
                    false
            ));
        }

        // Category 2: 資料庫本體頂層的每個「瀏覽模式 (View)」各自一格 — 1:1 with Notion's view switcher.
        for (int idx = 0; idx < topLevelViews.size(); idx++) {
            ViewOption v = topLevelViews.get(idx);
            String targetDs = !TextUtils.isEmpty(v.targetDataSourceId) ? v.targetDataSourceId : dsId;
            SchemaInfo info = normalizeUuid(targetDs).equals(normalizeUuid(dsId))
                    ? local : getSchemaForDataSource(token, targetDs, ctx);

            DatePropOption resolvedStart = null;
            DatePropOption resolvedEnd = null;
            if (info != null && !info.all.isEmpty()) {
                if (!TextUtils.isEmpty(v.datePropId)) {
                    resolvedStart = resolveDateProp(
                            v.datePropId, info.lookup, info.primary, info.formulaOrRollup, info.all);
                } else if (!TextUtils.isEmpty(v.filterJson)) {
                    resolvedStart = inferDatePropFromFilter(v.filterJson, info.primary, info.all);
                }
                if (resolvedStart == null) {
                    resolvedStart = resolveDateProp("", info.lookup, info.primary, info.formulaOrRollup, info.all);
                }
                if (!TextUtils.isEmpty(v.endDatePropId)) {
                    resolvedEnd = info.lookup.get(v.endDatePropId);
                    if (resolvedEnd == null) resolvedEnd = info.lookup.get(decodePropId(v.endDatePropId));
                }
            }

            String viewLabel = v.name == null ? "" : v.name.trim();
            if (viewLabel.isEmpty()) {
                viewLabel = viewTypeLabelTw(v.type) + " " + (idx + 1);
            }

            String displayName = dsTitle + " · " + viewLabel;
            String shortLabel = dsTitle + " (" + viewLabel + ")";

            NotionSource view = new NotionSource(
                    "notion:view:" + v.id,
                    targetDs,
                    dbId,
                    v.id,
                    v.type,
                    v.iconEmoji,
                    displayName,
                    shortLabel,
                    iconEmoji,
                    resolvedStart != null ? resolvedStart.id : "",
                    resolvedStart != null ? resolvedStart.name : "",
                    resolvedStart != null ? resolvedStart.type : "none",
                    resolvedEnd != null ? resolvedEnd.name : "",
                    v.filterJson,
                    v.filterSummary,
                    v.filterDetail,
                    v.layoutHint,
                    colorCounter++,
                    false
            );
            if (resolvedEnd != null) view.endDatePropId = resolvedEnd.id;
            sources.add(view);
        }

        return new BuildDbResult(meta, sources, colorCounter);
    }

    private static DatePropOption inferDatePropFromFilter(
            String filterJson,
            List<DatePropOption> primaryDateProps,
            List<DatePropOption> allDateProps) {
        if (TextUtils.isEmpty(filterJson)) return null;
        for (DatePropOption dp : primaryDateProps) {
            if (!TextUtils.isEmpty(dp.name) && filterJson.contains("\"" + dp.name + "\"")) {
                return dp;
            }
        }
        for (DatePropOption dp : allDateProps) {
            if (!TextUtils.isEmpty(dp.name) && filterJson.contains("\"" + dp.name + "\"")) {
                return dp;
            }
        }
        return null;
    }

    /**
     * Multi-pronged discovery:
     * 1. POST /search (2026-03-11, filter=data_source)
     * 2. POST /search (2026-03-11, filter=page) -> inspect parent data_source_id/database_id
     *    + crawl child_database blocks on shared dashboard/parent pages!
     * 3. Fallback POST /search (2022-06-28, filter=database) -> GET /databases/{id}
     */
    private static List<JSONObject> discoverAllDataSources(
            String token, Map<String, JSONObject> dbContainerCache) throws Exception {
        LinkedHashMap<String, JSONObject> byDsId = new LinkedHashMap<>();
        Set<String> extraDbIdsToResolve = new HashSet<>();
        Set<String> extraDsIdsToResolve = new HashSet<>();

        // Prong 1: Standard 2026-03-11 data_source search
        String nextCursor = null;
        for (int page = 0; page < 5; page++) {
            JSONObject body = new JSONObject();
            body.put("filter", new JSONObject().put("property", "object").put("value", "data_source"));
            body.put("page_size", 100);
            if (!TextUtils.isEmpty(nextCursor)) body.put("start_cursor", nextCursor);

            HttpResult res = requestNotion(token, "POST", "/search", body.toString(), null);
            if (res.code != 200) break;

            JSONObject json = new JSONObject(res.body);
            JSONArray results = json.optJSONArray("results");
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item != null && "data_source".equals(item.optString("object"))) {
                        String id = optCleanString(item, "id");
                        if (!id.isEmpty()) byDsId.put(normalizeUuid(id), item);
                    }
                }
            }
            if (!json.optBoolean("has_more", false)) break;
            nextCursor = optCleanString(json, "next_cursor");
            if (nextCursor.isEmpty()) break;
        }

        // Prong 2: Page search -> catch parent data_sources + child_database blocks inside shared parent pages
        HttpResult pageSearch = requestNotion(token, "POST", "/search",
                new JSONObject()
                        .put("filter", new JSONObject().put("property", "object").put("value", "page"))
                        .put("page_size", 100)
                        .toString(),
                null);
        if (pageSearch.code == 200) {
            JSONArray pages = new JSONObject(pageSearch.body).optJSONArray("results");
            if (pages != null) {
                List<String> standalonePagesToCrawl = new ArrayList<>();
                for (int i = 0; i < pages.length(); i++) {
                    JSONObject p = pages.optJSONObject(i);
                    if (p == null || p.optBoolean("in_trash", false) || p.optBoolean("archived", false)) continue;
                    JSONObject parent = p.optJSONObject("parent");
                    if (parent == null) continue;
                    String pType = parent.optString("type", "");
                    String pDsId = optCleanString(parent, "data_source_id");
                    String pDbId = optCleanString(parent, "database_id");
                    if (!pDsId.isEmpty() && !byDsId.containsKey(normalizeUuid(pDsId))) {
                        extraDsIdsToResolve.add(pDsId);
                    } else if (!pDbId.isEmpty()) {
                        extraDbIdsToResolve.add(pDbId);
                    } else if ("workspace".equals(pType) || "page_id".equals(pType)) {
                        if (standalonePagesToCrawl.size() < 12) {
                            standalonePagesToCrawl.add(optCleanString(p, "id"));
                        }
                    }
                }

                // Crawl top-level shared pages for inline/linked child_database blocks
                for (String pageId : standalonePagesToCrawl) {
                    if (pageId.isEmpty()) continue;
                    HttpResult blkRes = requestNotion(token, "GET",
                            "/blocks/" + pageId + "/children?page_size=100", null, null);
                    if (blkRes.code != 200) continue;
                    JSONArray blocks = new JSONObject(blkRes.body).optJSONArray("results");
                    if (blocks == null) continue;
                    for (int b = 0; b < blocks.length(); b++) {
                        JSONObject blk = blocks.optJSONObject(b);
                        if (blk == null) continue;
                        if ("child_database".equals(blk.optString("type"))) {
                            String childDbId = optCleanString(blk, "id");
                            if (!childDbId.isEmpty()) {
                                extraDbIdsToResolve.add(childDbId);
                                // Also check views on linked database blocks!
                                HttpResult vRes = requestNotion(token, "GET",
                                        "/views?database_id=" + childDbId + "&page_size=20", null, null);
                                if (vRes.code == 200) {
                                    JSONArray vStubs = new JSONObject(vRes.body).optJSONArray("results");
                                    if (vStubs != null) {
                                        for (int vi = 0; vi < Math.min(vStubs.length(), 10); vi++) {
                                            String vid = vStubs.getJSONObject(vi).optString("id", "");
                                            if (!vid.isEmpty()) {
                                                HttpResult vd = requestNotion(token, "GET", "/views/" + vid, null, null);
                                                if (vd.code == 200) {
                                                    String linkedDs = optCleanString(new JSONObject(vd.body), "data_source_id");
                                                    if (!linkedDs.isEmpty() && !byDsId.containsKey(normalizeUuid(linkedDs))) {
                                                        extraDsIdsToResolve.add(linkedDs);
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Prong 3: Legacy 2022-06-28 database search fallback if nothing found yet
        if (byDsId.isEmpty() && extraDsIdsToResolve.isEmpty() && extraDbIdsToResolve.isEmpty()) {
            HttpResult legRes = executeNotionHttp(token, "POST", "/search",
                    new JSONObject()
                            .put("filter", new JSONObject().put("property", "object").put("value", "database"))
                            .put("page_size", 100)
                            .toString(),
                    NOTION_VERSION_LEGACY, null);
            if (legRes.code == 200) {
                JSONArray dbs = new JSONObject(legRes.body).optJSONArray("results");
                if (dbs != null) {
                    for (int i = 0; i < dbs.length(); i++) {
                        String dbId = optCleanString(dbs.optJSONObject(i), "id");
                        if (!dbId.isEmpty()) extraDbIdsToResolve.add(dbId);
                    }
                }
            }
        }

        for (String dbId : extraDbIdsToResolve) {
            HttpResult dbRes = requestNotion(token, "GET", "/databases/" + dbId, null, null);
            if (dbRes.code == 200) {
                JSONObject dbObj = new JSONObject(dbRes.body);
                dbContainerCache.put(dbId, dbObj);
                JSONArray dsArr = dbObj.optJSONArray("data_sources");
                if (dsArr != null) {
                    for (int i = 0; i < dsArr.length(); i++) {
                        String dsId = optCleanString(dsArr.optJSONObject(i), "id");
                        if (!dsId.isEmpty() && !byDsId.containsKey(normalizeUuid(dsId))) {
                            extraDsIdsToResolve.add(dsId);
                        }
                    }
                }
            }
        }

        for (String dsId : extraDsIdsToResolve) {
            if (byDsId.containsKey(normalizeUuid(dsId))) continue;
            HttpResult dsRes = requestNotion(token, "GET", "/data_sources/" + dsId, null, null);
            if (dsRes.code == 200) {
                byDsId.put(normalizeUuid(dsId), new JSONObject(dsRes.body));
            }
        }

        return new ArrayList<>(byDsId.values());
    }

    public static void addCustomSourceAndSync(Context context, NotionDatabaseMeta db,
                                              ViewOption viewOrNull, DatePropOption dateProp,
                                              int chosenColor, SyncCallback callback) {
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            CachedWorkspace ws = loadCache(appContext);
            if (ws == null) {
                postErr(callback, "請先連接並掃描 Notion 工作區");
                return;
            }
            String key = "notion:custom:" + UUID.randomUUID().toString().substring(0, 8);
            String suffix = (viewOrNull != null ? viewOrNull.name + " · " : "") + dateProp.name;
            String displayName = db.title + "（" + suffix + "）";
            NotionSource customSource = new NotionSource(
                    key,
                    db.dataSourceId,
                    db.databaseId,
                    viewOrNull != null ? viewOrNull.id : "",
                    viewOrNull != null ? viewOrNull.type : "custom",
                    viewOrNull != null ? viewOrNull.iconEmoji : "✨",
                    displayName,
                    db.title,
                    db.iconEmoji,
                    dateProp.id,
                    dateProp.name,
                    dateProp.type,
                    "",
                    viewOrNull != null ? viewOrNull.filterJson : "",
                    viewOrNull != null ? viewOrNull.filterSummary : "",
                    viewOrNull != null ? viewOrNull.filterDetail : "",
                    viewOrNull != null ? viewOrNull.layoutHint : "",
                    ws.sources.size(),
                    true
            );
            setSourceColor(appContext, key, chosenColor);
            List<NotionSource> updatedSources = new ArrayList<>(ws.sources);
            updatedSources.add(customSource);
            saveCache(appContext, new CachedWorkspace(
                    ws.workspaceName, updatedSources, ws.databases, ws.events, ws.diagnosticNote));
            refreshEventsOnlyAsync(appContext, 0L, callback);
        });
    }

    public static void removeCustomSource(Context context, String sourceKey) {
        if (TextUtils.isEmpty(sourceKey)) return;
        removeCustomSources(context, Collections.singleton(sourceKey));
    }

    public static void removeCustomSources(Context context, java.util.Collection<String> sourceKeys) {
        if (sourceKeys == null || sourceKeys.isEmpty()) return;
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return;
        Set<String> targetSet = new HashSet<>(sourceKeys);
        List<NotionSource> keptSources = new ArrayList<>();
        for (NotionSource s : ws.sources) {
            if (!targetSet.contains(s.sourceKey)) keptSources.add(s);
        }
        List<NotionCachedEvent> keptEvents = new ArrayList<>();
        for (NotionCachedEvent ev : ws.events) {
            if (!targetSet.contains(ev.sourceKey)) keptEvents.add(ev);
        }
        saveCache(context, new CachedWorkspace(
                ws.workspaceName, keptSources, ws.databases, keptEvents, ws.diagnosticNote));
        CalendarWidgetProvider.updateAll(context);
    }

    public static boolean isSourceHidden(Set<String> hiddenCalendars, NotionSource s) {
        if (hiddenCalendars == null || hiddenCalendars.isEmpty() || s == null) return false;
        return hiddenCalendars.contains(s.sourceKey);
    }

    public static void refreshEventsOnlyAsync(Context context, long minIntervalMs, SyncCallback callback) {
        final Context appContext = context.getApplicationContext();
        String token = getToken(appContext);
        if (token.isEmpty()) return;

        long now = System.currentTimeMillis();
        long last = getLastSyncMillis(appContext);
        if (minIntervalMs > 0L && now >= last && (now - last) < minIntervalMs) {
            return;
        }

        EXECUTOR.execute(() -> {
            if (!SYNC_IN_PROGRESS.compareAndSet(false, true)) return;
            final long startedAt = SystemClock.elapsedRealtime();
            try {
                CachedWorkspace ws = loadCache(appContext);
                if (ws == null || ws.sources.isEmpty()) {
                    SYNC_IN_PROGRESS.set(false);
                    scanWorkspaceAndSyncAsync(appContext, callback);
                    return;
                }
                String ownerUserId = prefs(appContext).getString(KEY_OWNER_USER_ID, "");
                List<NotionSource> sources = ws.sources;
                long sinceFilters = System.currentTimeMillis()
                        - prefs(appContext).getLong(KEY_LAST_VIEW_FILTER_SYNC_MS, 0L);
                if (minIntervalMs <= 0L || sinceFilters < 0L || sinceFilters >= VIEW_FILTER_SYNC_INTERVAL_MS) {
                    sources = refreshViewFilters(appContext, token, ws.sources, true);
                }
                refreshStatusStages(appContext, token, sources, minIntervalMs <= 0L, true);
                sources = withCurrentColumns(sources);
                QueryBatchResult qRes = queryEventsForSources(
                        appContext, token, ownerUserId, sources, ws.events);
                CachedWorkspace updated = new CachedWorkspace(
                        ws.workspaceName, sources, ws.databases, qRes.events, qRes.diagnosticNote);
                saveSyncedCache(appContext, updated, startedAt);
                prefs(appContext).edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply();
                calendarChanged(appContext);
                if (callback != null) {
                    final String wsName = ws.workspaceName;
                    final int sCount = ws.sources.size();
                    final int eCount = qRes.events.size();
                    MAIN_HANDLER.post(() -> callback.onSuccess(wsName, sCount, eCount));
                }
            } catch (Exception e) {
                postErr(callback, "同步 Notion 行程失敗：" + e.getMessage());
            } finally {
                SYNC_IN_PROGRESS.set(false);
            }
        });
    }

    /**
     * Re-reads the current filter of every visible 瀏覽模式, so a filter edited in Notion after the last
     * full scan takes effect on an ordinary refresh. Any view that cannot be read keeps its known filter.
     *
     * @param all false when {@code sources} are only some of the lists
     */
    private static List<NotionSource> refreshViewFilters(
            Context context, String token, List<NotionSource> sources, boolean all) {
        DiscoveryCtx ctx = new DiscoveryCtx(new HashMap<>(), new HashMap<>());
        Map<String, JSONObject> viewById = new HashMap<>();
        List<NotionSource> out = new ArrayList<>(sources.size());
        boolean anyRead = false;
        for (NotionSource s : sources) {
            NotionSource current = s;
            if (!TextUtils.isEmpty(s.viewId) && !s.hasNoDateColumn()
                    && !CalendarWidgetProvider.isHiddenInAllProfiles(context, s.sourceKey)) {
                try {
                    if (!viewById.containsKey(s.viewId)) {
                        HttpResult res = requestView(token, s.viewId);
                        viewById.put(s.viewId, res.code == 200 ? new JSONObject(res.body) : null);
                    }
                    JSONObject view = viewById.get(s.viewId);
                    if (view != null) {
                        current = withCurrentFilter(token, s, view, ctx);
                        anyRead = true;
                    }
                } catch (Exception ignored) {
                }
            }
            out.add(current);
        }
        if (anyRead && all) {
            prefs(context).edit().putLong(KEY_LAST_VIEW_FILTER_SYNC_MS, System.currentTimeMillis()).apply();
        }
        return out;
    }

    private static NotionSource withCurrentFilter(
            String token, NotionSource s, JSONObject view, DiscoveryCtx ctx) {
        JSONObject cfg = view.optJSONObject("configuration");
        if (s.endDatePropId.isEmpty() && !TextUtils.isEmpty(s.endDatePropName) && cfg != null) {
            s.endDatePropId = optCleanString(cfg, "end_date_property_id");
        }
        JSONObject filter = view.optJSONObject("filter");
        JSONObject quickFilters = view.optJSONObject("quick_filters");
        String filterJson = "";
        if ((filter != null && filter.length() > 0) || (quickFilters != null && quickFilters.length() > 0)) {
            SchemaInfo schema = getSchemaForDataSource(token, s.dataSourceId, ctx);
            if (schema == null) return s;
            filterJson = combineViewFilterAndQuickFilters(filter, quickFilters, schema.propIdToName);
        }
        if (filterJson.equals(s.filterJson == null ? "" : s.filterJson)) return s;

        String summary = "";
        String detail = "";
        if (!filterJson.isEmpty()) {
            resolveFilterEntityNames(token, filterJson, ctx.entityNameCache);
            summary = summarizeFilterWithEntities(filterJson, ctx.entityNameCache);
            detail = summarizeFilterDetailedWithEntities(filterJson, ctx.entityNameCache);
        }
        return s.withFilter(filterJson, summary, detail);
    }

    private static HttpResult requestView(String token, String viewId) {
        HttpResult res = requestNotion(token, "GET", "/views/" + viewId, null, BETA_STATUS_GROUP);
        if (res.code == 400) {
            // Some views (e.g. legacy status filters) reject the beta header — retry plain.
            res = requestNotion(token, "GET", "/views/" + viewId, null, null);
        }
        return res;
    }

    private static List<NotionCachedEvent> sortCachedEventsBySourcePriority(
            Context context, List<NotionCachedEvent> rawEvents, Map<String, NotionSource> activeSources) {
        Map<String, Integer> rankMap = AppPrefs.getCalendarOrderRankMap(context);
        List<NotionCachedEvent> ordered = new ArrayList<>(rawEvents.size());
        for (NotionCachedEvent nev : rawEvents) {
            if (activeSources.containsKey(nev.sourceKey)) {
                ordered.add(nev);
            }
        }
        ordered.sort((a, b) -> {
            NotionSource sa = activeSources.get(a.sourceKey);
            NotionSource sb = activeSources.get(b.sourceKey);
            int ra = resolveSourcePriorityRank(sa, rankMap);
            int rb = resolveSourcePriorityRank(sb, rankMap);
            if (ra != rb) return Integer.compare(ra, rb);
            // When unranked/tied, prefer specific filtered views over unfiltered "全部" views
            boolean fa = sa != null && !TextUtils.isEmpty(sa.filterJson);
            boolean fb = sb != null && !TextUtils.isEmpty(sb.filterJson);
            if (fa != fb) return fa ? -1 : 1;
            return 0;
        });
        return ordered;
    }

    private static int resolveSourcePriorityRank(NotionSource s, Map<String, Integer> rankMap) {
        if (s == null || rankMap.isEmpty()) return Integer.MAX_VALUE;
        Integer r = rankMap.get(s.sourceKey);
        if (r != null) return r;
        Integer gr = rankMap.get(s.databaseGroupKey());
        return gr != null ? gr : Integer.MAX_VALUE;
    }

    private static String buildPageOccurrenceDedupKey(NotionCachedEvent nev) {
        String pid = normalizeUuid(nev.pageId);
        if (pid.isEmpty()) return "";
        return pid + "|" + nev.allDay + "|" + nev.startEpochDay + "|" + nev.endEpochDay
                + "|" + (nev.allDay ? 0L : nev.beginMillis);
    }

    public static List<CalendarWidgetProvider.Event> loadEventsForDay(
            Context context,
            LocalDate day,
            ZoneId zone,
            boolean filterEndedToday,
            boolean showAllDay,
            Set<String> hiddenCalendars) {

        if (!hasToken(context)) return Collections.emptyList();
        CachedWorkspace ws = loadCache(context);
        if (ws == null || ws.events.isEmpty()) return Collections.emptyList();

        Map<String, NotionSource> activeSources = new HashMap<>();
        Map<String, Integer> sourceColors = new HashMap<>();
        for (NotionSource s : ws.sources) {
            if (!isSourceHidden(hiddenCalendars, s)) {
                activeSources.put(s.sourceKey, s);
                sourceColors.put(s.sourceKey, getSourceColor(context, s));
            }
        }
        if (activeSources.isEmpty()) return Collections.emptyList();

        JSONObject stages = loadStatusStages(context);
        long targetEpochDay = day.toEpochDay();
        long dayStartMillis = day.atStartOfDay(zone).toInstant().toEpochMilli();
        long dayEndMillis = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        long nowMillis = System.currentTimeMillis();

        List<NotionCachedEvent> prioritized = sortCachedEventsBySourcePriority(context, ws.events, activeSources);
        Set<String> seenOccurrences = new HashSet<>();
        List<CalendarWidgetProvider.Event> out = new ArrayList<>();

        for (NotionCachedEvent nev : prioritized) {
            NotionSource src = activeSources.get(nev.sourceKey);
            if (src == null) continue;

            if (nev.allDay) {
                if (!showAllDay) continue;
                if (targetEpochDay < nev.startEpochDay || targetEpochDay > nev.endEpochDay) {
                    continue;
                }
            } else {
                boolean startsToday = nev.beginMillis >= dayStartMillis && nev.beginMillis < dayEndMillis;
                boolean spansToday = nev.beginMillis < dayStartMillis && nev.endMillis > dayStartMillis;
                if (!startsToday && !spansToday) continue;
                if (filterEndedToday && nev.endMillis <= nowMillis && nev.endMillis > nev.beginMillis) {
                    continue;
                }
            }

            String dedupKey = buildPageOccurrenceDedupKey(nev);
            if (!dedupKey.isEmpty() && !seenOccurrences.add(dedupKey)) {
                continue;
            }

            CalendarWidgetProvider.Event ev = new CalendarWidgetProvider.Event();
            ev.eventId = -1L;
            ev.notionPageId = nev.pageId == null ? "" : nev.pageId;
            ev.sourceKey = nev.sourceKey;
            ev.orderKey = src.databaseGroupKey();
            ev.notionUrl = nev.notionUrl;
            ev.allDay = nev.allDay;
            ev.startEpochDay = nev.startEpochDay;
            ev.endEpochDay = nev.endEpochDay;
            ev.hasExplicitEnd = nev.hasExplicitEnd;
            ev.travelMinutes = nev.travel;
            ev.calendarName = src.fullTitleWithIcon();
            ev.statusLabel = nev.statusLabel == null ? "" : nev.statusLabel;
            ev.statusStage = stageOf(stages, src, ev.statusLabel);
            ev.location = nev.address == null ? "" : MapLinks.label(nev.address.text);
            ev.begin = nev.allDay ? dayStartMillis : nev.beginMillis;
            ev.end = nev.allDay ? dayEndMillis : nev.endMillis;
            int baseColor = sourceColors.getOrDefault(nev.sourceKey, NOTION_PALETTE[0]);
            ev.color = AppPrefs.resolveNotionEventColor(context, nev.pageId, baseColor);
            ev.calendarColor = baseColor;
            ev.title = TextUtils.isEmpty(nev.title) ? context.getString(R.string.untitled) : nev.title;

            StringBuilder sub = new StringBuilder();
            String onDay = CalendarWidgetProvider.timeOnDay(context, ev, targetEpochDay, zone);
            if (!onDay.isEmpty()) {
                sub.append(onDay);
            } else if (nev.allDay) {
                sub.append(context.getString(R.string.all_day));
            } else if (nev.hasExplicitEnd) {
                sub.append(CalendarWidgetProvider.hm(nev.beginMillis, zone))
                        .append("–")
                        .append(CalendarWidgetProvider.hm(nev.endMillis, zone));
            } else {
                sub.append(CalendarWidgetProvider.hm(nev.beginMillis, zone));
            }
            if (!ev.location.isEmpty()) {
                sub.append(" · ").append(ev.location.replaceAll("\\s+", " "));
            }
            if (!TextUtils.isEmpty(src.shortLabel)) {
                sub.append(" · ").append(src.shortLabel);
            }
            if (!TextUtils.isEmpty(nev.statusLabel)) {
                sub.append(" · ").append(nev.statusLabel);
            }
            ev.subtitle = sub.toString();
            out.add(ev);
        }
        return out;
    }

    /**
     * Loads all Notion events intersecting [startDay, endDay] for the full Calendar App views.
     */
    public static List<CalendarEvent> loadAppEventsInRange(
            Context context,
            LocalDate startDay,
            LocalDate endDay,
            Set<String> hiddenCalendars) {
        if (!hasToken(context)) return Collections.emptyList();
        CachedWorkspace ws = loadCache(context);
        if (ws == null || ws.events.isEmpty()) return Collections.emptyList();

        Map<String, NotionSource> activeSources = new HashMap<>();
        Map<String, Integer> sourceColors = new HashMap<>();
        for (NotionSource s : ws.sources) {
            if (!isSourceHidden(hiddenCalendars, s)) {
                activeSources.put(s.sourceKey, s);
                sourceColors.put(s.sourceKey, getSourceColor(context, s));
            }
        }
        if (activeSources.isEmpty()) return Collections.emptyList();

        JSONObject stages = loadStatusStages(context);
        long minEpoch = startDay.toEpochDay();
        long maxEpoch = endDay.toEpochDay();
        String accountLabel = "Notion · " + ws.workspaceName;
        List<NotionCachedEvent> prioritized = sortCachedEventsBySourcePriority(context, ws.events, activeSources);
        Set<String> seenOccurrences = new HashSet<>();
        List<CalendarEvent> out = new ArrayList<>();

        for (NotionCachedEvent nev : prioritized) {
            NotionSource src = activeSources.get(nev.sourceKey);
            if (src == null) continue;
            if (nev.endEpochDay < minEpoch || nev.startEpochDay > maxEpoch) continue;

            String dedupKey = buildPageOccurrenceDedupKey(nev);
            if (!dedupKey.isEmpty() && !seenOccurrences.add(dedupKey)) {
                continue;
            }

            out.add(toCalendarEvent(context, nev, src, stages, accountLabel,
                    sourceColors.getOrDefault(nev.sourceKey, NOTION_PALETTE[0])));
        }
        return out;
    }

    /** What the last sync knows about these pages. */
    static List<CalendarEvent> cachedEvents(Context context, Set<String> pageIds) {
        List<CalendarEvent> out = new ArrayList<>();
        CachedWorkspace ws = hasToken(context) ? loadCache(context) : null;
        if (ws == null) return out;
        Set<String> wanted = new HashSet<>();
        for (String id : pageIds) wanted.add(normalizeUuid(id));
        for (NotionCachedEvent nev : ws.events) {
            if (nev.pageId == null || !wanted.contains(normalizeUuid(nev.pageId))) continue;
            for (NotionSource src : ws.sources) {
                if (!src.sourceKey.equals(nev.sourceKey)) continue;
                wanted.remove(normalizeUuid(nev.pageId)); // a page can be in several lists
                out.add(toCalendarEvent(context, nev, src, loadStatusStages(context),
                        "Notion · " + ws.workspaceName, getSourceColor(context, src)));
                break;
            }
        }
        return out;
    }

    /** Query results as events of the app, in the same order; pages without a date are left out. */
    static List<CalendarEvent> toEvents(Context context, NotionSource src, JSONArray pages, ZoneId zone) {
        CachedWorkspace ws = loadCache(context);
        String amountProp = amountProp(context, src);
        List<CalendarEvent> out = new ArrayList<>();
        for (int i = 0; pages != null && i < pages.length(); i++) {
            NotionCachedEvent ev = parsePageToEvent(pages.optJSONObject(i), src, zone, amountProp);
            if (ev != null) {
                out.add(toCalendarEvent(context, ev, src, loadStatusStages(context),
                        "Notion · " + (ws == null ? "" : ws.workspaceName), getSourceColor(context, src)));
            }
        }
        return out;
    }

    private static CalendarEvent toCalendarEvent(Context context, NotionCachedEvent nev, NotionSource src,
                                                 JSONObject stages, String accountLabel, int baseColor) {
        CalendarEvent ce = new CalendarEvent();
        ce.eventId = -1L;
        ce.notionPageId = nev.pageId == null ? "" : nev.pageId;
        ce.sourceKey = nev.sourceKey;
        ce.orderKey = src.databaseGroupKey();
        ce.title = TextUtils.isEmpty(nev.title) ? context.getString(R.string.untitled) : nev.title;
        ce.calendarName = src.fullTitleWithIcon();
        ce.accountName = accountLabel;
        ce.statusLabel = nev.statusLabel == null ? "" : nev.statusLabel;
        ce.statusStage = stageOf(stages, src, ce.statusLabel);
        ce.location = nev.address == null ? "" : MapLinks.label(nev.address.text);
        ce.mapTarget = nev.address == null ? ""
                : nev.address.map.isEmpty() ? nev.address.text : nev.address.map;
        ce.notionUrl = nev.notionUrl == null ? "" : nev.notionUrl;
        ce.travelMinutes = nev.travel;
        ce.links = nev.links;
        ce.amount = nev.amount;
        ce.color = AppTheme.normalizePillColor(
                AppPrefs.resolveNotionEventColor(context, nev.pageId, baseColor));
        ce.calendarColor = AppTheme.normalizePillColor(baseColor);
        ce.allDay = nev.allDay;
        ce.startEpochDay = nev.startEpochDay;
        ce.endEpochDay = Math.max(nev.startEpochDay, nev.endEpochDay);
        ce.beginMillis = nev.beginMillis;
        ce.endMillis = nev.endMillis;
        ce.hasExplicitEnd = nev.hasExplicitEnd;
        return ce;
    }

    public static CachedWorkspace loadCache(Context context) {
        // First without the lock: a sync holds it while it writes the file, and the screen would have to wait.
        long mtime = cachedFileMtime;
        CachedWorkspace ws = cachedWorkspace;
        if (ws != null && mtime == new File(context.getFilesDir(), CACHE_FILE_NAME).lastModified()) return ws;
        return readCache(context);
    }

    private static synchronized CachedWorkspace readCache(Context context) {
        File f = new File(context.getFilesDir(), CACHE_FILE_NAME);
        if (!f.exists()) {
            cachedFileMtime = -1L;
            cachedWorkspace = null;
            return null;
        }
        long mtime = f.lastModified();
        if (cachedWorkspace != null && mtime == cachedFileMtime) {
            return cachedWorkspace;
        }
        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            JSONObject root = new JSONObject(sb.toString());
            String wsName = root.optString("workspaceName", "Notion");
            String diag = root.optString("diagnosticNote", "");

            List<NotionSource> rawLoadedSources = new ArrayList<>();
            JSONArray sArr = root.optJSONArray("sources");
            if (sArr != null) {
                for (int i = 0; i < sArr.length(); i++) {
                    JSONObject o = sArr.getJSONObject(i);
                    NotionSource loaded = new NotionSource(
                            o.optString("sourceKey"),
                            o.optString("dataSourceId"),
                            o.optString("databaseId"),
                            o.optString("viewId"),
                            o.optString("viewType"),
                            o.optString("viewEmoji"),
                            o.optString("displayName"),
                            o.optString("shortLabel"),
                            o.optString("iconEmoji"),
                            o.optString("datePropId"),
                            o.optString("datePropName"),
                            o.optString("datePropType", "date"),
                            o.optString("endDatePropName"),
                            o.optString("filterJson"),
                            o.optString("filterSummary"),
                            o.optString("filterDetail"),
                            o.optString("layoutHint"),
                            o.optInt("defaultColorIndex", i),
                            o.optBoolean("customAdded", false)
                    );
                    loaded.endDatePropId = o.optString("endDatePropId");
                    rawLoadedSources.add(loaded);
                }
            }

            // Instant pre-sync guard: if disk cache was created by v3.8.4 (before schema v3 upgrade finishes),
            // immediately hide mass-duplicated sub-page template linked views (e.g. 20x "今天會有好事發生" with UUID filters)
            List<NotionSource> sources;
            if (prefs(context).getInt(KEY_DISCOVERY_SCHEMA_VER, 0) < CURRENT_DISCOVERY_SCHEMA_VER) {
                Map<String, Integer> dupNameCount = new HashMap<>();
                for (NotionSource s : rawLoadedSources) {
                    if (!TextUtils.isEmpty(s.viewId) && !TextUtils.isEmpty(s.filterJson)
                            && HEX32_PATTERN.matcher(s.filterJson).find()) {
                        String sig = s.databaseGroupKey() + "|" + s.displayName;
                        dupNameCount.put(sig, dupNameCount.getOrDefault(sig, 0) + 1);
                    }
                }
                sources = new ArrayList<>(rawLoadedSources.size());
                for (NotionSource s : rawLoadedSources) {
                    String sig = s.databaseGroupKey() + "|" + s.displayName;
                    if (dupNameCount.getOrDefault(sig, 0) >= 3) {
                        continue;
                    }
                    sources.add(s);
                }
            } else {
                sources = rawLoadedSources;
            }

            List<NotionDatabaseMeta> dbs = new ArrayList<>();
            JSONArray dbArr = root.optJSONArray("databases");
            if (dbArr != null) {
                for (int i = 0; i < dbArr.length(); i++) {
                    JSONObject d = dbArr.getJSONObject(i);
                    List<DatePropOption> dps = new ArrayList<>();
                    JSONArray dpArr = d.optJSONArray("dateProps");
                    if (dpArr != null) {
                        for (int j = 0; j < dpArr.length(); j++) {
                            JSONObject p = dpArr.getJSONObject(j);
                            dps.add(new DatePropOption(p.optString("id"), p.optString("name"), p.optString("type", "date")));
                        }
                    }
                    List<ViewOption> vws = new ArrayList<>();
                    JSONArray vwArr = d.optJSONArray("views");
                    if (vwArr != null) {
                        for (int j = 0; j < vwArr.length(); j++) {
                            JSONObject v = vwArr.getJSONObject(j);
                            vws.add(new ViewOption(
                                    v.optString("id"),
                                    v.optString("name"),
                                    v.optString("type"),
                                    v.optString("iconEmoji"),
                                    v.optString("datePropId"),
                                    v.optString("endDatePropId"),
                                    v.optString("filterJson"),
                                    v.optString("filterSummary"),
                                    v.optString("filterDetail"),
                                    v.optString("layoutHint"),
                                    v.optString("targetDataSourceId")
                            ));
                        }
                    }
                    dbs.add(new NotionDatabaseMeta(
                            d.optString("dataSourceId"),
                            d.optString("databaseId"),
                            d.optString("title"),
                            d.optString("iconEmoji"),
                            dps,
                            vws
                    ));
                }
            }

            List<NotionCachedEvent> events = new ArrayList<>();
            JSONArray eArr = root.optJSONArray("events");
            if (eArr != null) {
                for (int i = 0; i < eArr.length(); i++) {
                    JSONObject e = eArr.getJSONObject(i);
                    NotionCachedEvent cached = new NotionCachedEvent(
                            e.optString("sourceKey"),
                            e.optString("pageId"),
                            e.optString("title"),
                            e.optString("statusLabel"),
                            e.optString("notionUrl"),
                            e.optBoolean("allDay"),
                            e.optLong("startEpochDay"),
                            e.optLong("endEpochDay"),
                            e.optLong("beginMillis"),
                            e.optLong("endMillis"),
                            e.optBoolean("hasExplicitEnd", false)
                    );
                    cached.note = e.has("note") ? e.optString("note") : null;
                    cached.address = NotionAddress.fromCache(e.optJSONObject("address"));
                    cached.travel = e.optInt("travel");
                    cached.links = e.optJSONObject("links");
                    cached.amount = e.optDouble("amount");
                    cached.edited = e.optString("edited");
                    events.add(cached);
                }
            }

            CachedWorkspace parsed = new CachedWorkspace(wsName, sources, dbs, events, diag);
            cachedWorkspace = parsed;
            cachedFileMtime = mtime;
            return parsed;
        } catch (Exception e) {
            return null;
        }
    }

    static synchronized void saveCache(Context context, CachedWorkspace ws) {
        try {
            JSONObject root = new JSONObject();
            root.put("workspaceName", ws.workspaceName);
            root.put("diagnosticNote", ws.diagnosticNote);

            JSONArray sArr = new JSONArray();
            for (NotionSource s : ws.sources) {
                JSONObject o = new JSONObject();
                o.put("sourceKey", s.sourceKey);
                o.put("dataSourceId", s.dataSourceId);
                o.put("databaseId", s.databaseId);
                o.put("viewId", s.viewId);
                o.put("viewType", s.viewType);
                o.put("viewEmoji", s.viewEmoji);
                o.put("displayName", s.displayName);
                o.put("shortLabel", s.shortLabel);
                o.put("iconEmoji", s.iconEmoji);
                o.put("datePropId", s.datePropId);
                o.put("datePropName", s.datePropName);
                o.put("datePropType", s.datePropType);
                o.put("endDatePropName", s.endDatePropName);
                if (!s.endDatePropId.isEmpty()) o.put("endDatePropId", s.endDatePropId);
                o.put("filterJson", s.filterJson);
                o.put("filterSummary", s.filterSummary);
                o.put("filterDetail", s.filterDetail);
                o.put("layoutHint", s.layoutHint);
                o.put("defaultColorIndex", s.defaultColorIndex);
                o.put("customAdded", s.customAdded);
                sArr.put(o);
            }
            root.put("sources", sArr);

            JSONArray dbArr = new JSONArray();
            for (NotionDatabaseMeta d : ws.databases) {
                JSONObject o = new JSONObject();
                o.put("dataSourceId", d.dataSourceId);
                o.put("databaseId", d.databaseId);
                o.put("title", d.title);
                o.put("iconEmoji", d.iconEmoji);
                JSONArray dpArr = new JSONArray();
                for (DatePropOption p : d.dateProps) {
                    JSONObject po = new JSONObject();
                    po.put("id", p.id);
                    po.put("name", p.name);
                    po.put("type", p.type);
                    dpArr.put(po);
                }
                o.put("dateProps", dpArr);
                JSONArray vwArr = new JSONArray();
                for (ViewOption v : d.views) {
                    JSONObject vo = new JSONObject();
                    vo.put("id", v.id);
                    vo.put("name", v.name);
                    vo.put("type", v.type);
                    vo.put("iconEmoji", v.iconEmoji);
                    vo.put("datePropId", v.datePropId);
                    vo.put("endDatePropId", v.endDatePropId);
                    vo.put("filterJson", v.filterJson);
                    vo.put("filterSummary", v.filterSummary);
                    vo.put("filterDetail", v.filterDetail);
                    vo.put("layoutHint", v.layoutHint);
                    vo.put("targetDataSourceId", v.targetDataSourceId);
                    vwArr.put(vo);
                }
                o.put("views", vwArr);
                dbArr.put(o);
            }
            root.put("databases", dbArr);

            JSONArray eArr = new JSONArray();
            for (NotionCachedEvent e : ws.events) {
                eArr.put(eventJson(e));
            }
            root.put("events", eArr);

            File tmp = new File(context.getFilesDir(), CACHE_FILE_NAME + ".tmp");
            File target = new File(context.getFilesDir(), CACHE_FILE_NAME);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (tmp.renameTo(target)) {
                cachedWorkspace = ws;
                cachedFileMtime = target.lastModified();
            } else {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
                }
                cachedWorkspace = ws;
                cachedFileMtime = target.lastModified();
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Fetches EVERY top-level 瀏覽模式 of the owning database container (`dbId`) in Notion's tab order,
     * paginating `GET /views?database_id=` (NEVER `?data_source_id=`, which also returns linked views
     * embedded in sub-page templates such as "今天會有好事發生").
     * A view scoped to another data source is kept (with its own schema) instead of being dropped.
     */
    private static List<ViewOption> fetchViewsForDatabase(
            String token,
            String primaryDsId,
            String dbId,
            Map<String, String> primaryPropIdToName,
            DiscoveryCtx ctx) {
        String normOwningDb = normalizeUuid(dbId);
        if (normOwningDb.isEmpty()) return new ArrayList<>();
        List<ViewOption> cached = ctx.viewsByDb.get(normOwningDb);
        if (cached != null) return new ArrayList<>(cached);

        List<ViewOption> out = new ArrayList<>();
        try {
            List<JSONObject> stubs = new ArrayList<>();
            String cursor = null;
            for (int page = 0; page < 3; page++) {
                String path = "/views?database_id=" + dbId + "&page_size=100"
                        + (cursor != null ? "&start_cursor=" + cursor : "");
                HttpResult listRes = requestNotion(token, "GET", path, null, BETA_STATUS_GROUP);
                if (listRes.code == 400) {
                    listRes = requestNotion(token, "GET", path, null, null);
                }
                if (listRes.code != 200) break;
                JSONObject listJson = new JSONObject(listRes.body);
                JSONArray arr = listJson.optJSONArray("results");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject st = arr.optJSONObject(i);
                        if (st != null) stubs.add(st);
                    }
                }
                cursor = optCleanString(listJson, "next_cursor");
                if (!listJson.optBoolean("has_more", false) || cursor.isEmpty()) break;
            }

            String normPrimaryDs = normalizeUuid(primaryDsId);
            Map<String, ViewOption> dedup = new LinkedHashMap<>();
            for (JSONObject stub : stubs) {
                String viewId = optCleanString(stub, "id");
                if (viewId.isEmpty() || dedup.containsKey(viewId)) continue;

                HttpResult vRes = requestView(token, viewId);
                JSONObject vObj = vRes.code == 200 ? new JSONObject(vRes.body) : stub;

                // Skip internal sub-widget views inside a dashboard
                if (!optCleanString(vObj, "dashboard_view_id").isEmpty()) {
                    continue;
                }
                JSONObject vParent = vObj.optJSONObject("parent");
                if (vParent != null) {
                    String vParentDb = optCleanString(vParent, "database_id");
                    if (!vParentDb.isEmpty() && !normalizeUuid(vParentDb).equals(normOwningDb)) {
                        continue;
                    }
                }
                String vType = vObj.optString("type", "");
                if ("dashboard".equals(vType) || "form".equals(vType) || "chart".equals(vType)) {
                    continue;
                }
                String vName = optCleanString(vObj, "name").trim();
                if (vRes.code != 200 && vName.isEmpty()) {
                    continue; // nothing meaningful to show for an unreadable stub
                }

                String vDsId = optCleanString(vObj, "data_source_id");
                Map<String, String> propIdToName = primaryPropIdToName;
                if (!vDsId.isEmpty() && !normalizeUuid(vDsId).equals(normPrimaryDs)) {
                    SchemaInfo other = getSchemaForDataSource(token, vDsId, ctx);
                    propIdToName = other != null ? other.propIdToName : new HashMap<>();
                }

                String vEmoji = extractEmoji(vObj.optJSONObject("icon"));
                String datePropId = "";
                String endDatePropId = "";
                JSONObject cfg = vObj.optJSONObject("configuration");
                if (cfg != null) {
                    datePropId = optCleanString(cfg, "date_property_id");
                    endDatePropId = optCleanString(cfg, "end_date_property_id");
                }
                String layoutHint = extractViewLayoutHint(vObj, cfg, propIdToName);

                JSONObject filterObj = vObj.optJSONObject("filter");
                JSONObject quickFiltersObj = vObj.optJSONObject("quick_filters");
                String filterStr = combineViewFilterAndQuickFilters(filterObj, quickFiltersObj, propIdToName);

                String filterSum = "";
                String filterDet = "";
                if (!filterStr.isEmpty()) {
                    resolveFilterEntityNames(token, filterStr, ctx.entityNameCache);
                    filterSum = summarizeFilterWithEntities(filterStr, ctx.entityNameCache);
                    filterDet = summarizeFilterDetailedWithEntities(filterStr, ctx.entityNameCache);
                }

                dedup.put(viewId, new ViewOption(
                        viewId, vName, vType, vEmoji, datePropId, endDatePropId,
                        filterStr, filterSum, filterDet, layoutHint, vDsId));
            }
            out.addAll(dedup.values());
        } catch (Exception ignored) {
        }
        ctx.viewsByDb.put(normOwningDb, new ArrayList<>(out));
        return out;
    }

    private static String extractViewLayoutHint(
            JSONObject vObj, JSONObject cfg, Map<String, String> propIdToName) {
        List<String> hints = new ArrayList<>(3);
        if (cfg != null) {
            String viewRange = optCleanString(cfg, "view_range");
            if ("week".equalsIgnoreCase(viewRange)) {
                hints.add("週檢視");
            } else if ("month".equalsIgnoreCase(viewRange)) {
                hints.add("月檢視");
            }
            JSONObject groupBy = cfg.optJSONObject("group_by");
            if (groupBy != null) {
                String gProp = resolvePropNameFromLookup(optCleanString(groupBy, "property_id"), propIdToName);
                if ("created_time".equals(gProp)) gProp = "建立時間";
                else if ("last_edited_time".equals(gProp)) gProp = "最後編輯時間";
                if (!gProp.isEmpty()) {
                    hints.add("分組：" + gProp);
                }
            }
        }
        JSONArray sorts = vObj.optJSONArray("sorts");
        if (sorts != null && sorts.length() > 0) {
            JSONObject s0 = sorts.optJSONObject(0);
            if (s0 != null) {
                String sProp = resolvePropNameFromLookup(optCleanString(s0, "property"), propIdToName);
                if (sProp.isEmpty()) sProp = optCleanString(s0, "timestamp");
                if ("created_time".equals(sProp)) sProp = "建立時間";
                else if ("last_edited_time".equals(sProp)) sProp = "最後編輯時間";
                if (!sProp.isEmpty()) {
                    String arrow = "descending".equalsIgnoreCase(s0.optString("direction")) ? "↓" : "↑";
                    hints.add("排序：" + sProp + arrow);
                }
            }
        }
        return TextUtils.join(" · ", hints);
    }

    private static void resolveFilterEntityNames(
            String token, String filterJson, Map<String, String> entityNameCache) {
        if (TextUtils.isEmpty(filterJson) || entityNameCache == null) return;
        Matcher m = HEX32_PATTERN.matcher(filterJson);
        while (m.find()) {
            if (entityNameCache.size() >= 32) break;
            String rawMatch = m.group(1);
            String norm = normalizeUuid(rawMatch);
            if (norm.length() != 32 || entityNameCache.containsKey(norm)) continue;

            String formatted = formatUuid(rawMatch);
            String resolvedTitle = "";
            try {
                HttpResult pRes = requestNotion(token, "GET", "/pages/" + formatted, null, null);
                if (pRes.code == 200) {
                    resolvedTitle = extractPageTitleOnly(new JSONObject(pRes.body));
                }
                if (resolvedTitle.isEmpty()) {
                    HttpResult uRes = requestNotion(token, "GET", "/users/" + formatted, null, null);
                    if (uRes.code == 200) {
                        resolvedTitle = optCleanString(new JSONObject(uRes.body), "name").trim();
                    }
                }
            } catch (Exception ignored) {
            }
            entityNameCache.put(norm, resolvedTitle);
        }
    }

    private static String extractPageTitleOnly(JSONObject page) {
        if (page == null) return "";
        String emoji = extractEmoji(page.optJSONObject("icon"));
        String titleText = "";
        JSONObject props = page.optJSONObject("properties");
        if (props != null) {
            Iterator<String> keys = props.keys();
            while (keys.hasNext()) {
                JSONObject p = props.optJSONObject(keys.next());
                if (p != null && "title".equals(p.optString("type"))) {
                    titleText = extractPlainText(p.optJSONArray("title")).trim();
                    break;
                }
            }
        }
        if (!emoji.isEmpty() && !titleText.startsWith(emoji)) {
            return titleText.isEmpty() ? emoji : (emoji + " " + titleText);
        }
        return titleText;
    }

    private static String resolvePropNameFromLookup(String rawIdOrName, Map<String, String> propIdToName) {
        if (TextUtils.isEmpty(rawIdOrName)) return "";
        String resolved = rawIdOrName;
        if (propIdToName != null && !propIdToName.isEmpty()) {
            String direct = propIdToName.get(rawIdOrName);
            if (!TextUtils.isEmpty(direct)) {
                resolved = direct;
            } else {
                String decoded = propIdToName.get(decodePropId(rawIdOrName));
                if (!TextUtils.isEmpty(decoded)) resolved = decoded;
            }
        }
        return humanizeNotionSystemPropName(resolved);
    }

    /** Resolves a property id to its schema name WITHOUT humanizing (safe for query filter JSON). */
    private static String resolvePropNameRaw(String rawIdOrName, Map<String, String> propIdToName) {
        if (TextUtils.isEmpty(rawIdOrName)) return "";
        if (propIdToName == null || propIdToName.isEmpty()) return rawIdOrName;
        String direct = propIdToName.get(rawIdOrName);
        if (!TextUtils.isEmpty(direct)) return direct;
        String decoded = propIdToName.get(decodePropId(rawIdOrName));
        return !TextUtils.isEmpty(decoded) ? decoded : rawIdOrName;
    }

    /**
     * Notion Tasks databases expose system properties as internal URIs such as
     * `notion://tasks/task_to_project_relation`; never show those raw strings in the UI.
     */
    private static String humanizeNotionSystemPropName(String name) {
        if (name == null) return "";
        String decoded = decodePropId(name);
        if (!decoded.startsWith("notion://")) return name;
        String tail = decoded.substring(decoded.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        switch (tail) {
            case "task_to_project_relation":
            case "project_relation":
                return "Project";
            case "parent_task_relation":
                return "母任務";
            case "sub_task_relation":
            case "subtask_relation":
                return "子任務";
            case "auto_increment_id":
                return "ID";
            case "assignee":
            case "assignee_property":
                return "Assignee";
            case "status":
            case "status_property":
                return "Status";
            case "due_date":
            case "due_date_property":
                return "Due";
            default:
                String cleaned = tail.replace("_relation", "").replace("_property", "").replace('_', ' ').trim();
                if (cleaned.isEmpty()) return "系統欄位";
                return Character.toUpperCase(cleaned.charAt(0)) + cleaned.substring(1);
        }
    }

    private static JSONObject resolvePropertyIdsInFilter(JSONObject filter, Map<String, String> propIdToName) {
        if (filter == null || filter.length() == 0) return null;
        try {
            JSONObject copy = new JSONObject(filter.toString());
            if (copy.has("and")) {
                JSONArray arr = copy.optJSONArray("and");
                if (arr != null) {
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject sub = resolvePropertyIdsInFilter(arr.optJSONObject(i), propIdToName);
                        if (sub != null && sub.length() > 0) out.put(sub);
                    }
                    return out.length() == 0 ? null : new JSONObject().put("and", out);
                }
            }
            if (copy.has("or")) {
                JSONArray arr = copy.optJSONArray("or");
                if (arr != null) {
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject sub = resolvePropertyIdsInFilter(arr.optJSONObject(i), propIdToName);
                        if (sub != null && sub.length() > 0) out.put(sub);
                    }
                    return out.length() == 0 ? null : new JSONObject().put("or", out);
                }
            }
            if (copy.has("property")) {
                String rawProp = optCleanString(copy, "property");
                copy.put("property", resolvePropNameRaw(rawProp, propIdToName));
            }
            return copy;
        } catch (Exception e) {
            return filter;
        }
    }

    /**
     * Merges both Notion's advanced `filter` object AND filter-bar `quick_filters` map
     * (skipping empty `{}` quick-filter pills that have no active criteria).
     */
    private static String combineViewFilterAndQuickFilters(
            JSONObject filterObj, JSONObject quickFiltersObj, Map<String, String> propIdToName) {
        try {
            List<JSONObject> clauses = new ArrayList<>();
            if (filterObj != null && filterObj.length() > 0) {
                JSONObject resolved = resolvePropertyIdsInFilter(filterObj, propIdToName);
                if (resolved != null && resolved.length() > 0) {
                    if (resolved.has("and") && resolved.length() == 1) {
                        JSONArray arr = resolved.optJSONArray("and");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject sub = arr.optJSONObject(i);
                                if (sub != null && sub.length() > 0) clauses.add(sub);
                            }
                        }
                    } else {
                        clauses.add(resolved);
                    }
                }
            }

            if (quickFiltersObj != null && quickFiltersObj.length() > 0) {
                Iterator<String> qKeys = quickFiltersObj.keys();
                while (qKeys.hasNext()) {
                    String qPropKey = qKeys.next();
                    JSONObject qCond = quickFiltersObj.optJSONObject(qPropKey);
                    // Empty `{}` means a quick-filter pill in the bar with no criteria selected yet
                    if (qCond == null || qCond.length() == 0) continue;

                    String propName = resolvePropNameRaw(qPropKey, propIdToName);
                    if (propName.isEmpty()) continue;

                    JSONObject qClause = attachPropToQuickFilterCondition(propName, qCond);
                    if (qClause != null && qClause.length() > 0) {
                        clauses.add(qClause);
                    }
                }
            }

            if (clauses.isEmpty()) return "";
            if (clauses.size() == 1) return clauses.get(0).toString();
            JSONArray andArr = new JSONArray();
            for (JSONObject c : clauses) andArr.put(c);
            return new JSONObject().put("and", andArr).toString();
        } catch (Exception e) {
            return (filterObj != null && filterObj.length() > 0) ? filterObj.toString() : "";
        }
    }

    private static JSONObject attachPropToQuickFilterCondition(String propName, JSONObject qCond) throws Exception {
        JSONObject copy = new JSONObject(qCond.toString());
        if (copy.has("and") || copy.has("or")) {
            String key = copy.has("and") ? "and" : "or";
            JSONArray arr = copy.optJSONArray(key);
            if (arr == null || arr.length() == 0) return null;
            JSONArray out = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject sub = arr.optJSONObject(i);
                if (sub != null && sub.length() > 0) {
                    JSONObject attached = attachPropToQuickFilterCondition(propName, sub);
                    if (attached != null) out.put(attached);
                }
            }
            if (out.length() == 0) return null;
            return out.length() == 1 ? out.getJSONObject(0) : new JSONObject().put(key, out);
        }
        if ("created_time".equals(propName) || "last_edited_time".equals(propName)) {
            if (!copy.has("timestamp")) copy.put("timestamp", propName);
        } else if (!copy.has("property") && !copy.has("timestamp")) {
            copy.put("property", propName);
        }
        return copy;
    }

    private static final class QueryBatchResult {
        final List<NotionCachedEvent> events;
        final String diagnosticNote;

        QueryBatchResult(List<NotionCachedEvent> events, String diagnosticNote) {
            this.events = events;
            this.diagnosticNote = diagnosticNote;
        }
    }

    private static JSONObject eventJson(NotionCachedEvent e) throws Exception {
        JSONObject o = new JSONObject();
        o.put("sourceKey", e.sourceKey);
        o.put("pageId", e.pageId);
        o.put("title", e.title);
        o.put("statusLabel", e.statusLabel);
        o.put("notionUrl", e.notionUrl);
        o.put("allDay", e.allDay);
        o.put("startEpochDay", e.startEpochDay);
        o.put("endEpochDay", e.endEpochDay);
        o.put("beginMillis", e.beginMillis);
        o.put("endMillis", e.endMillis);
        o.put("hasExplicitEnd", e.hasExplicitEnd);
        if (e.note != null) o.put("note", e.note);
        if (e.address != null) o.put("address", e.address.toCache());
        if (e.travel > 0) o.put("travel", e.travel);
        if (e.links != null) o.put("links", e.links);
        if (!Double.isNaN(e.amount)) o.put("amount", e.amount);
        if (!e.edited.isEmpty()) o.put("edited", e.edited);
        return o;
    }

    /**
     * @param previousEvents events from the last sync. A source that cannot be read this time keeps them,
     *                       so a dropped connection never looks like an empty calendar.
     */
    /** Remembers which stage each status option of a database is in, and which column holds the amount. */
    /**
     * Also reads the names of the columns again.
     *
     * @param all false when {@code sources} are only some of the lists
     */
    private static void refreshStatusStages(
            Context context, String token, List<NotionSource> sources, boolean force, boolean all) {
        try {
            JSONObject saved = loadStatusStages(context);
            JSONObject amounts = loadAmountProps(context);
            long age = System.currentTimeMillis() - prefs(context).getLong(KEY_STATUS_STAGES_SYNC_MS, 0L);
            boolean stale = force || age < 0L || age >= VIEW_FILTER_SYNC_INTERVAL_MS;
            Set<String> seen = new HashSet<>();
            boolean anyRead = false;
            for (NotionSource src : sources) {
                String dsId = normalizeUuid(src.dataSourceId);
                if (dsId.isEmpty() || src.hasNoDateColumn() || !stale && saved.has(dsId) && amounts.has(dsId)
                        || CalendarWidgetProvider.isHiddenInAllProfiles(context, src.sourceKey)
                        || !seen.add(dsId)) {
                    continue;
                }
                HttpResult res = requestNotion(token, "GET", "/data_sources/" + src.dataSourceId, null, null);
                if (res.code < 0) break; // offline: keep what is known
                if (res.code != 200) continue;
                JSONObject props = new JSONObject(res.body).optJSONObject("properties");
                if (props == null) continue;
                rememberSchema(src.dataSourceId, props);
                saved.put(dsId, new JSONObject(StatusStage.parse(props)));
                NotionAmount amount = NotionAmount.find(props);
                amounts.put(dsId, amount == null ? "" : amount.prop);
                anyRead = true;
            }
            if (anyRead) {
                SharedPreferences.Editor editor = prefs(context).edit()
                        .putString(KEY_STATUS_STAGES, saved.toString())
                        .putString(KEY_AMOUNT_PROPS, amounts.toString());
                if (stale && all) editor.putLong(KEY_STATUS_STAGES_SYNC_MS, System.currentTimeMillis());
                editor.apply();
            }
        } catch (Exception ignored) {
        }
    }

    private static JSONObject loadStatusStages(Context context) {
        try {
            return new JSONObject(prefs(context).getString(KEY_STATUS_STAGES, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONObject loadAmountProps(Context context) {
        try {
            return new JSONObject(prefs(context).getString(KEY_AMOUNT_PROPS, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** The column of the database that holds the amount; "" when it has none or was not read yet. */
    private static String amountProp(Context context, NotionSource src) {
        return loadAmountProps(context).optString(normalizeUuid(src.dataSourceId));
    }

    private static int stageOf(JSONObject stages, NotionSource src, String statusLabel) {
        JSONObject byOption = TextUtils.isEmpty(statusLabel)
                ? null : stages.optJSONObject(normalizeUuid(src.dataSourceId));
        return byOption == null ? StatusStage.NONE : byOption.optInt(statusLabel, StatusStage.NONE);
    }

    private static QueryBatchResult queryEventsForSources(
            Context context, String token, String ownerUserId, List<NotionSource> sources,
            List<NotionCachedEvent> previousEvents) {
        List<NotionCachedEvent> allEvents = new ArrayList<>();
        String lastWarning = "";
        ZoneId zone = ZoneId.systemDefault();
        LocalDate minDay = LocalDate.now(zone).minusDays(180);
        LocalDate maxDay = LocalDate.now(zone).plusDays(270);
        String windowStart = minDay.toString();
        String windowEnd = maxDay.toString();

        // Memoize identical (dataSourceId + datePropId + datePropType + filterJson) queries so multiple
        // unfiltered/identically-filtered 瀏覽模式 on the same database share one network call!
        Map<String, SingleQueryOutcome> queryMemo = new HashMap<>();

        for (NotionSource src : sources) {
            if (CalendarWidgetProvider.isHiddenInAllProfiles(context, src.sourceKey)) {
                continue;
            }
            if (src.hasNoDateColumn()) {
                continue; // listed for 1:1 parity with Notion's view switcher, but nothing to place on a calendar
            }
            try {
                String fKey = src.filterJson == null ? "" : src.filterJson;
                String memoKey = normalizeUuid(src.dataSourceId) + "|" + src.datePropId
                        + "|" + src.datePropType + "|" + fKey;
                SingleQueryOutcome outcome = queryMemo.get(memoKey);
                if (outcome == null) {
                    outcome = querySingleSourcePages(token, ownerUserId, src, windowStart, windowEnd);
                    if (outcome.errorHint.isEmpty()) {
                        queryMemo.put(memoKey, outcome);
                    }
                }
                if (!outcome.errorHint.isEmpty()) {
                    if (lastWarning.isEmpty()) lastWarning = outcome.errorHint;
                    if (!outcome.accessLost) {
                        keepPreviousEvents(previousEvents, src.sourceKey, allEvents);
                    }
                    continue;
                }
                Set<String> seenPages = new HashSet<>();
                String amountProp = amountProp(context, src);
                for (JSONObject page : outcome.pages) {
                    if (page.optBoolean("in_trash", false)
                            || page.optBoolean("is_archived", false)
                            || page.optBoolean("archived", false)) {
                        continue;
                    }
                    String pageId = optCleanString(page, "id");
                    if (pageId.isEmpty() || !seenPages.add(pageId)) continue;

                    NotionCachedEvent parsed = parsePageToEvent(page, src, zone, amountProp);
                    if (parsed == null) continue;
                    // Client-side window guard (especially for Tier 1b / Tier 3 / Tier 4)
                    if (parsed.endEpochDay < minDay.toEpochDay() || parsed.startEpochDay > maxDay.toEpochDay()) {
                        continue;
                    }
                    allEvents.add(parsed);
                }
            } catch (Exception e) {
                if (lastWarning.isEmpty() && e.getMessage() != null) {
                    lastWarning = e.getMessage();
                }
                keepPreviousEvents(previousEvents, src.sourceKey, allEvents);
            }
        }
        return new QueryBatchResult(allEvents, lastWarning);
    }

    /** Replaces whatever was collected for this source with its events from the last sync. */
    private static void keepPreviousEvents(
            List<NotionCachedEvent> previousEvents, String sourceKey, List<NotionCachedEvent> out) {
        out.removeIf(e -> e.sourceKey.equals(sourceKey));
        for (NotionCachedEvent e : previousEvents) {
            if (e.sourceKey.equals(sourceKey)) out.add(e);
        }
    }

    private static final class SingleQueryOutcome {
        final List<JSONObject> pages;
        final String errorHint;
        /** Notion says this database is no longer available to the Integration, unlike a passing failure. */
        final boolean accessLost;

        SingleQueryOutcome(List<JSONObject> pages, String errorHint) {
            this(pages, errorHint, false);
        }

        SingleQueryOutcome(List<JSONObject> pages, String errorHint, boolean accessLost) {
            this.pages = pages;
            this.errorHint = errorHint;
            this.accessLost = accessLost;
        }

        static SingleQueryOutcome failure(String errorHint, int httpCode) {
            return new SingleQueryOutcome(Collections.emptyList(), errorHint,
                    httpCode == 401 || httpCode == 403 || httpCode == 404);
        }
    }

    private static SingleQueryOutcome querySingleSourcePages(
            String token, String ownerUserId, NotionSource src, String windowStart, String windowEnd)
            throws Exception {

        boolean canServerFilterDate = "date".equals(src.datePropType)
                || "formula".equals(src.datePropType)
                || "created_time".equals(src.datePropType)
                || "last_edited_time".equals(src.datePropType);

        JSONArray dateBounds = canServerFilterDate ? buildDateBoundArray(src, windowStart, windowEnd) : null;

        // Filtered View Path: NEVER leak unfiltered pages when a view has an active filter!
        if (!TextUtils.isEmpty(src.filterJson)) {
            JSONObject sanitizedVf = sanitizeViewFilter(new JSONObject(src.filterJson), ownerUserId);
            if (sanitizedVf != null && sanitizedVf.length() > 0) {
                // Tier 1a: Combined View Filter + Date Window Filter (single fast server query)
                JSONObject tier1aFilter = mergeFiltersFlat(sanitizedVf, dateBounds);
                QueryAttempt t1a = executeDataSourceQuery(token, src.dataSourceId, tier1aFilter, BETA_STATUS_GROUP);
                if (t1a.ok) {
                    return new SingleQueryOutcome(t1a.pages, "");
                }
                if (t1a.httpCode == 403) {
                    return SingleQueryOutcome.failure(
                            "權限不足 (HTTP 403)：請確認 Notion Integration 已勾選「Read content（讀取內容）」！", 403);
                }

                // Tier 1b: View Filter alone (avoids exceeding Notion's 2-level compound filter depth
                // when the user's View filter already contains 2-level nested AND/OR groups;
                // client-side date guard in queryEventsForSources enforces [minDay, maxDay]!)
                QueryAttempt t1b = executeDataSourceQuery(token, src.dataSourceId, sanitizedVf, BETA_STATUS_GROUP);
                if (t1b.ok) {
                    return new SingleQueryOutcome(t1b.pages, "");
                }

                // Tier 1c: Official Notion View Query (`POST /views/{view_id}/queries`) to let Notion's
                // server evaluate complex view filters natively, intersected with date-window pages!
                if (!TextUtils.isEmpty(src.viewId)) {
                    Set<String> matchedIds = executeViewQueryMatchingPageIds(token, src.viewId);
                    if (matchedIds != null) {
                        if (matchedIds.isEmpty()) {
                            return new SingleQueryOutcome(Collections.emptyList(), "");
                        }
                        List<JSONObject> pool = fetchDateWindowOrRecentPages(token, src, dateBounds);
                        if (pool == null) {
                            return SingleQueryOutcome.failure(
                                    "檢視篩選查詢失敗 (" + src.shortLabel + ")：" + t1b.errMsg, t1b.httpCode);
                        }
                        List<JSONObject> filtered = new ArrayList<>();
                        for (JSONObject p : pool) {
                            String pid = normalizeUuid(optCleanString(p, "id"));
                            if (!pid.isEmpty() && matchedIds.contains(pid)) {
                                filtered.add(p);
                            }
                        }
                        return new SingleQueryOutcome(filtered, "");
                    }
                }

                return SingleQueryOutcome.failure(
                        "檢視篩選查詢失敗 (" + src.shortLabel + ")：" + t1b.errMsg, t1b.httpCode);
            }
        }

        // Unfiltered Path — Tier 2: Date Window Filter
        if (dateBounds != null) {
            JSONObject tier2Filter = new JSONObject().put("and", dateBounds);
            QueryAttempt t2 = executeDataSourceQuery(token, src.dataSourceId, tier2Filter, null);
            if (t2.ok) {
                return new SingleQueryOutcome(t2.pages, "");
            }
            if (t2.httpCode == 403) {
                return SingleQueryOutcome.failure(
                        "權限不足 (HTTP 403)：請確認 Notion Integration 已勾選「Read content（讀取內容）」！", 403);
            }
        }

        // Tier 3: Unfiltered /data_sources/{id}/query sorted by last_edited_time descending
        QueryAttempt t3 = executeDataSourceQuery(token, src.dataSourceId, null, null);
        if (t3.ok) {
            return new SingleQueryOutcome(t3.pages, "");
        }

        // Tier 4: Legacy 2022-06-28 /databases/{databaseId}/query fallback
        if (!TextUtils.isEmpty(src.databaseId)) {
            QueryAttempt t4 = executeLegacyDatabaseQuery(token, src.databaseId);
            if (t4.ok) {
                return new SingleQueryOutcome(t4.pages, "");
            }
            return SingleQueryOutcome.failure(
                    "查詢「" + src.shortLabel + "」失敗 (HTTP " + t4.httpCode + ")：" + t4.errMsg, t3.httpCode);
        }

        return SingleQueryOutcome.failure(
                "查詢「" + src.shortLabel + "」失敗 (HTTP " + t3.httpCode + ")：" + t3.errMsg, t3.httpCode);
    }

    /** Returns null when the pages cannot be read. */
    private static List<JSONObject> fetchDateWindowOrRecentPages(
            String token, NotionSource src, JSONArray dateBounds) throws Exception {
        if (dateBounds != null) {
            QueryAttempt t2 = executeDataSourceQuery(
                    token, src.dataSourceId, new JSONObject().put("and", dateBounds), null);
            if (t2.ok) return t2.pages;
        }
        QueryAttempt t3 = executeDataSourceQuery(token, src.dataSourceId, null, null);
        return t3.ok ? t3.pages : null;
    }

    /** Executes Notion's native View Query (`POST /views/{viewId}/queries`) and returns matched page UUIDs. */
    private static Set<String> executeViewQueryMatchingPageIds(String token, String viewId) {
        try {
            JSONObject body = new JSONObject().put("page_size", 100);
            HttpResult res = requestNotion(
                    token, "POST", "/views/" + viewId + "/queries", body.toString(), BETA_STATUS_GROUP);
            if (res.code != 200) return null;
            JSONObject json = new JSONObject(res.body);
            if (json.optJSONArray("results") == null) return null;
            Set<String> ids = new HashSet<>();
            collectPageIdsFromResults(json.optJSONArray("results"), ids);

            String qId = optCleanString(json, "id");
            String nextCursor = optCleanString(json, "next_cursor");
            boolean hasMore = json.optBoolean("has_more", false);
            int extraPages = 0;
            while (hasMore && !qId.isEmpty() && !nextCursor.isEmpty() && extraPages < 2) {
                HttpResult pageRes = requestNotion(
                        token, "GET",
                        "/views/" + viewId + "/queries/" + qId + "?page_size=100&start_cursor=" + nextCursor,
                        null, BETA_STATUS_GROUP);
                if (pageRes.code != 200) return null;
                JSONObject pJson = new JSONObject(pageRes.body);
                collectPageIdsFromResults(pJson.optJSONArray("results"), ids);
                hasMore = pJson.optBoolean("has_more", false);
                nextCursor = optCleanString(pJson, "next_cursor");
                extraPages++;
            }
            return ids;
        } catch (Exception e) {
            return null;
        }
    }

    private static void collectPageIdsFromResults(JSONArray results, Set<String> outIds) {
        if (results == null) return;
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item != null) {
                String pid = normalizeUuid(optCleanString(item, "id"));
                if (!pid.isEmpty()) outIds.add(pid);
            }
        }
    }

    private static JSONArray buildDateBoundArray(NotionSource src, String windowStart, String windowEnd)
            throws Exception {
        JSONArray andArr = new JSONArray();
        if ("created_time".equals(src.datePropType) || "last_edited_time".equals(src.datePropType)) {
            andArr.put(new JSONObject()
                    .put("timestamp", src.datePropType)
                    .put(src.datePropType, new JSONObject().put("on_or_after", windowStart)));
            andArr.put(new JSONObject()
                    .put("timestamp", src.datePropType)
                    .put(src.datePropType, new JSONObject().put("on_or_before", windowEnd)));
        } else if ("formula".equals(src.datePropType)) {
            andArr.put(new JSONObject()
                    .put("property", src.datePropName)
                    .put("formula", new JSONObject().put("date", new JSONObject().put("on_or_after", windowStart))));
            andArr.put(new JSONObject()
                    .put("property", src.datePropName)
                    .put("formula", new JSONObject().put("date", new JSONObject().put("on_or_before", windowEnd))));
        } else {
            andArr.put(new JSONObject()
                    .put("property", src.datePropName)
                    .put("date", new JSONObject().put("on_or_after", windowStart)));
            andArr.put(new JSONObject()
                    .put("property", src.datePropName)
                    .put("date", new JSONObject().put("on_or_before", windowEnd)));
        }
        return andArr;
    }

    private static JSONObject mergeFiltersFlat(JSONObject sanitizedVf, JSONArray dateBounds) throws Exception {
        if (dateBounds == null || dateBounds.length() == 0) return sanitizedVf;
        JSONArray combined = new JSONArray();
        if (sanitizedVf.has("and") && sanitizedVf.length() == 1) {
            JSONArray vfAnd = sanitizedVf.optJSONArray("and");
            if (vfAnd != null) {
                for (int i = 0; i < vfAnd.length(); i++) {
                    combined.put(vfAnd.get(i));
                }
            }
        } else {
            combined.put(sanitizedVf);
        }
        for (int i = 0; i < dateBounds.length(); i++) {
            combined.put(dateBounds.get(i));
        }
        return new JSONObject().put("and", combined);
    }

    /**
     * Cleans Notion View filters for Internal Integrations:
     * - Replaces "me" in people filters with ownerUserId (or drops "contains: me" if unknown).
     * - Expands Views API multi-value array operators (`equals: ["A","B"]` -> `or`,
     *   `does_not_equal: ["A","B"]` -> `and`) for 100% Data Source Query compatibility.
     * - Strips empty {} filter nodes.
     */
    private static JSONObject sanitizeViewFilter(JSONObject filter, String ownerUserId) {
        if (filter == null || filter.length() == 0) return null;
        try {
            if (filter.has("and")) {
                JSONArray arr = filter.optJSONArray("and");
                if (arr == null) return null;
                JSONArray clean = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject sub = sanitizeViewFilter(arr.optJSONObject(i), ownerUserId);
                    if (sub != null && sub.length() > 0) clean.put(sub);
                }
                if (clean.length() == 0) return null;
                if (clean.length() == 1) return clean.getJSONObject(0);
                return new JSONObject().put("and", clean);
            }
            if (filter.has("or")) {
                JSONArray arr = filter.optJSONArray("or");
                if (arr == null) return null;
                JSONArray clean = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject sub = sanitizeViewFilter(arr.optJSONObject(i), ownerUserId);
                    if (sub != null && sub.length() > 0) clean.put(sub);
                }
                if (clean.length() == 0) return null;
                if (clean.length() == 1) return clean.getJSONObject(0);
                return new JSONObject().put("or", clean);
            }
            if (filter.has("people")) {
                JSONObject ppl = filter.optJSONObject("people");
                if (ppl != null) {
                    if ("me".equals(ppl.optString("contains"))) {
                        if (TextUtils.isEmpty(ownerUserId)) return null;
                        JSONObject copy = new JSONObject(filter.toString());
                        copy.getJSONObject("people").put("contains", ownerUserId);
                        return copy;
                    }
                    if ("me".equals(ppl.optString("does_not_contain"))) {
                        if (TextUtils.isEmpty(ownerUserId)) return null;
                        JSONObject copy = new JSONObject(filter.toString());
                        copy.getJSONObject("people").put("does_not_contain", ownerUserId);
                        return copy;
                    }
                }
            }

            // Expand Views API array operators (e.g. status/select/multi_select equals: ["A", "B"])
            String propName = optCleanString(filter, "property");
            if (!propName.isEmpty()) {
                String[] multiTypes = {"status", "select", "multi_select"};
                for (String tKey : multiTypes) {
                    JSONObject cond = filter.optJSONObject(tKey);
                    if (cond == null) continue;
                    String[] multiOps = {"equals", "does_not_equal", "contains", "does_not_contain",
                            "group_equals", "group_does_not_equal"};
                    for (String op : multiOps) {
                        JSONArray valArr = cond.optJSONArray(op);
                        if (valArr != null) {
                            if (valArr.length() == 0) return null;
                            boolean isNegated = op.contains("not");
                            JSONArray expanded = new JSONArray();
                            for (int i = 0; i < valArr.length(); i++) {
                                String singleVal = valArr.optString(i, "");
                                if (singleVal.isEmpty()) continue;
                                expanded.put(new JSONObject()
                                        .put("property", propName)
                                        .put(tKey, new JSONObject().put(op, singleVal)));
                            }
                            if (expanded.length() == 0) return null;
                            if (expanded.length() == 1) return expanded.getJSONObject(0);
                            return new JSONObject().put(isNegated ? "and" : "or", expanded);
                        }
                    }
                }
            }

            return filter;
        } catch (Exception e) {
            return null;
        }
    }

    private static final class QueryAttempt {
        final boolean ok;
        final int httpCode;
        final String errMsg;
        final List<JSONObject> pages;

        QueryAttempt(boolean ok, int httpCode, String errMsg, List<JSONObject> pages) {
            this.ok = ok;
            this.httpCode = httpCode;
            this.errMsg = errMsg;
            this.pages = pages;
        }
    }

    private static QueryAttempt executeDataSourceQuery(
            String token, String dataSourceId, JSONObject filter, String betaHeader) throws Exception {
        List<JSONObject> pages = new ArrayList<>();
        String cursor = null;
        for (int pageNum = 0; pageNum < 3; pageNum++) {
            JSONObject body = new JSONObject();
            if (filter != null) {
                body.put("filter", filter);
            } else {
                JSONArray sorts = new JSONArray();
                sorts.put(new JSONObject()
                        .put("timestamp", "last_edited_time")
                        .put("direction", "descending"));
                body.put("sorts", sorts);
            }
            body.put("page_size", 100);
            if (!TextUtils.isEmpty(cursor)) body.put("start_cursor", cursor);

            // IMPORTANT: Do NOT pass "result_type": "page" here — Notion rejects result_type
            // on regular (non-wiki) data sources with HTTP 400!
            HttpResult res = requestNotion(
                    token, "POST", "/data_sources/" + dataSourceId + "/query", body.toString(), betaHeader);
            if (res.code != 200) {
                return new QueryAttempt(false, res.code, res.errorMsg, pages);
            }

            JSONObject json = new JSONObject(res.body);
            JSONArray results = json.optJSONArray("results");
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item != null && "page".equals(item.optString("object", "page"))) {
                        pages.add(item);
                    }
                }
            }
            if (!json.optBoolean("has_more", false)) break;
            cursor = optCleanString(json, "next_cursor");
            if (cursor.isEmpty()) break;
        }
        return new QueryAttempt(true, 200, "", pages);
    }

    private static QueryAttempt executeLegacyDatabaseQuery(String token, String databaseId) throws Exception {
        List<JSONObject> pages = new ArrayList<>();
        JSONObject body = new JSONObject().put("page_size", 100);
        HttpResult res = executeNotionHttp(
                token, "POST", "/databases/" + databaseId + "/query", body.toString(), NOTION_VERSION_LEGACY, null);
        if (res.code != 200) {
            return new QueryAttempt(false, res.code, res.errorMsg, pages);
        }
        JSONArray results = new JSONObject(res.body).optJSONArray("results");
        if (results != null) {
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item != null) pages.add(item);
            }
        }
        return new QueryAttempt(true, 200, "", pages);
    }

    /** @param amountProp see {@link #amountProp} */
    private static NotionCachedEvent parsePageToEvent(
            JSONObject page, NotionSource src, ZoneId zone, String amountProp) {
        JSONObject props = page.optJSONObject("properties");
        if (props == null) return null;

        String[] startEnd = extractDateStartEndFromPage(page, props, src.datePropName, src.datePropId, src.datePropType);
        String startStr = startEnd[0];
        String endStr = startEnd[1];

        if (TextUtils.isEmpty(endStr) && !TextUtils.isEmpty(src.endDatePropName)) {
            String[] extraEnd = extractDateStartEndFromPage(
                    page, props, src.endDatePropName, endColumnId(src), "date");
            if (!TextUtils.isEmpty(extraEnd[0])) {
                endStr = extraEnd[0];
            }
        }

        if (TextUtils.isEmpty(startStr)) return null;

        String pageEmoji = extractEmoji(page.optJSONObject("icon"));
        String titleText = "";
        String statusText = "";

        Iterator<String> keys = props.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject p = props.optJSONObject(k);
            if (p == null) continue;
            String t = p.optString("type", "");
            if ("title".equals(t) && titleText.isEmpty()) {
                titleText = extractPlainText(p.optJSONArray("title")).trim();
            } else if ("status".equals(t) && statusText.isEmpty()) {
                JSONObject st = p.optJSONObject("status");
                if (st != null) statusText = optCleanString(st, "name");
            }
        }
        if (!pageEmoji.isEmpty() && !titleText.startsWith(pageEmoji)) {
            titleText = titleText.isEmpty() ? pageEmoji : (pageEmoji + " " + titleText);
        }

        String noteProp = findNoteProp(props);
        String noteText = noteProp.isEmpty() ? null
                : extractPlainText(props.optJSONObject(noteProp).optJSONArray("rich_text")).trim();
        NotionAddress address = NotionAddress.find(props);
        int travel = NotionLinks.travelMinutes(props);
        JSONObject links = linksOf(props);
        double amount = NotionAmount.of(props, amountProp);
        String edited = optCleanString(page, "last_edited_time");

        String url = optCleanString(page, "url");
        boolean isAllDay = !startStr.contains("T") && startStr.length() >= 10;
        try {
            if (isAllDay) {
                LocalDate startDay = LocalDate.parse(startStr.substring(0, 10));
                LocalDate endDay = startDay;
                if (!TextUtils.isEmpty(endStr) && endStr.length() >= 10) {
                    LocalDate parsedEnd = LocalDate.parse(endStr.substring(0, 10));
                    if (!parsedEnd.isBefore(startDay)) endDay = parsedEnd;
                }
                NotionCachedEvent ev = new NotionCachedEvent(
                        src.sourceKey, page.optString("id"), titleText, statusText, url,
                        true, startDay.toEpochDay(), endDay.toEpochDay(), 0L, 0L, false);
                ev.note = noteText;
                ev.address = address;
                ev.travel = travel;
                ev.links = links;
                ev.amount = amount;
                ev.edited = edited;
                return ev;
            } else {
                long beginMillis = parseIsoToMillis(startStr, zone);
                boolean hasExplicitEnd = !TextUtils.isEmpty(endStr);
                long endMillis;
                if (hasExplicitEnd) {
                    if (!endStr.contains("T") && endStr.length() >= 10) {
                        endMillis = LocalDate.parse(endStr.substring(0, 10))
                                .plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
                    } else {
                        endMillis = parseIsoToMillis(endStr, zone);
                    }
                    if (endMillis <= beginMillis) {
                        endMillis = beginMillis + 3_600_000L;
                    }
                } else {
                    endMillis = beginMillis + 3_600_000L;
                }
                LocalDate startDay = Instant.ofEpochMilli(beginMillis).atZone(zone).toLocalDate();
                // An event that ends at midnight belongs to the day before, as it does for Google.
                LocalDate endDay = Instant.ofEpochMilli(Math.max(beginMillis, endMillis - 1L))
                        .atZone(zone).toLocalDate();
                NotionCachedEvent ev = new NotionCachedEvent(
                        src.sourceKey, page.optString("id"), titleText, statusText, url,
                        false, startDay.toEpochDay(), Math.max(startDay.toEpochDay(), endDay.toEpochDay()),
                        beginMillis, endMillis, hasExplicitEnd);
                ev.note = noteText;
                ev.address = address;
                ev.travel = travel;
                ev.links = links;
                ev.amount = amount;
                ev.edited = edited;
                return ev;
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** The linked page ids of every relation column that is not empty, or null. */
    private static JSONObject linksOf(JSONObject props) {
        JSONObject out = null;
        for (Iterator<String> it = props.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject p = props.optJSONObject(k);
            JSONArray pages = p == null || !"relation".equals(p.optString("type")) ? null : p.optJSONArray("relation");
            if (pages == null || pages.length() == 0) continue;
            JSONArray ids = new JSONArray();
            for (int i = 0; i < pages.length(); i++) {
                ids.put(normalizeUuid(optCleanString(pages.optJSONObject(i), "id")));
            }
            try {
                if (out == null) out = new JSONObject();
                out.put(k, ids);
            } catch (JSONException ignored) {
            }
        }
        return out;
    }

    private static String[] extractDateStartEndFromPage(
            JSONObject page, JSONObject props, String propName, String propId, String propType) {
        if ("created_time".equals(propType)) {
            return new String[]{optCleanString(page, "created_time"), ""};
        }
        if ("last_edited_time".equals(propType)) {
            return new String[]{optCleanString(page, "last_edited_time"), ""};
        }
        JSONObject prop = findPropertyObject(props, propName, propId);
        if (prop == null) return new String[]{"", ""};

        String actualType = prop.optString("type", propType);
        JSONObject dateObj = null;
        if ("date".equals(actualType)) {
            dateObj = prop.optJSONObject("date");
        } else if ("formula".equals(actualType)) {
            JSONObject f = prop.optJSONObject("formula");
            if (f != null && "date".equals(f.optString("type"))) {
                dateObj = f.optJSONObject("date");
            }
        } else if ("rollup".equals(actualType)) {
            JSONObject r = prop.optJSONObject("rollup");
            if (r != null && "date".equals(r.optString("type"))) {
                dateObj = r.optJSONObject("date");
            }
        } else if ("created_time".equals(actualType)) {
            return new String[]{optCleanString(prop, "created_time"), ""};
        } else if ("last_edited_time".equals(actualType)) {
            return new String[]{optCleanString(prop, "last_edited_time"), ""};
        }

        if (dateObj == null) return new String[]{"", ""};
        return new String[]{optCleanString(dateObj, "start"), optCleanString(dateObj, "end")};
    }

    private static String discoverFirstPersonUserId(String token) {
        try {
            HttpResult uRes = requestNotion(token, "GET", "/users?page_size=50", null, null);
            if (uRes.code == 200) {
                JSONArray arr = new JSONObject(uRes.body).optJSONArray("results");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject u = arr.optJSONObject(i);
                        if (u != null && "person".equals(u.optString("type"))) {
                            return optCleanString(u, "id");
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String extractNotionUuid(String rawInput) {
        if (rawInput == null) return "";
        String trimmed = rawInput.trim();
        // Strip query string (?v=...) first so we grab the database ID rather than the view ID!
        int qIdx = trimmed.indexOf('?');
        String mainPart = qIdx >= 0 ? trimmed.substring(0, qIdx) : trimmed;
        Matcher m = HEX32_PATTERN.matcher(mainPart);
        String lastMatch = "";
        while (m.find()) {
            lastMatch = m.group(1);
        }
        if (!lastMatch.isEmpty()) return formatUuid(lastMatch);
        Matcher m2 = HEX32_PATTERN.matcher(trimmed);
        if (m2.find()) return formatUuid(m2.group(1));
        return "";
    }

    static String formatUuid(String raw) {
        String hex = raw.replace("-", "").toLowerCase();
        if (hex.length() != 32) return raw;
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-"
                + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20);
    }

    private static long parseIsoToMillis(String iso, ZoneId fallbackZone) {
        try {
            return OffsetDateTime.parse(iso).toInstant().toEpochMilli();
        } catch (Exception e1) {
            try {
                return Instant.parse(iso).toEpochMilli();
            } catch (Exception e2) {
                return LocalDateTime.parse(iso).atZone(fallbackZone).toInstant().toEpochMilli();
            }
        }
    }

    private static JSONObject findPropertyObject(JSONObject props, String propName, String propId) {
        if (!TextUtils.isEmpty(propName) && props.has(propName)) {
            return props.optJSONObject(propName);
        }
        String decodedTarget = decodePropId(propId);
        Iterator<String> keys = props.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject p = props.optJSONObject(k);
            if (p == null) continue;
            String id = p.optString("id", "");
            if (!propId.isEmpty() && (id.equals(propId) || decodePropId(id).equals(decodedTarget))) {
                return p;
            }
        }
        return null;
    }

    private static DatePropOption resolveDateProp(
            String propId,
            Map<String, DatePropOption> lookup,
            List<DatePropOption> primaryDateProps,
            List<DatePropOption> formulaOrRollupProps,
            List<DatePropOption> allDateCapableProps) {
        if (!TextUtils.isEmpty(propId)) {
            DatePropOption found = lookup.get(propId);
            if (found != null) return found;
            found = lookup.get(decodePropId(propId));
            if (found != null) return found;
        }
        if (!primaryDateProps.isEmpty()) return primaryDateProps.get(0);
        if (!formulaOrRollupProps.isEmpty()) return formulaOrRollupProps.get(0);
        if (!allDateCapableProps.isEmpty()) return allDateCapableProps.get(0);
        return null;
    }

    private static boolean isGenericViewName(String viewName, String dbTitle) {
        if (TextUtils.isEmpty(viewName)) return true;
        String lower = viewName.toLowerCase();
        return lower.equals("calendar")
                || lower.equals("calendar view")
                || lower.equals("timeline")
                || lower.equals("default view")
                || viewName.equals("日曆")
                || viewName.equals("行事曆")
                || viewName.equals("時間軸")
                || viewName.equals(dbTitle);
    }

    static String extractPlainText(JSONArray richTextArr) {
        if (richTextArr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < richTextArr.length(); i++) {
            JSONObject rt = richTextArr.optJSONObject(i);
            if (rt != null) {
                sb.append(rt.optString("plain_text", ""));
            }
        }
        return sb.toString();
    }

    private static String extractEmoji(JSONObject iconObj) {
        if (iconObj == null) return "";
        String type = iconObj.optString("type");
        if ("emoji".equals(type)) {
            return optCleanString(iconObj, "emoji");
        }
        if ("icon".equals(type)) {
            JSONObject inner = iconObj.optJSONObject("icon");
            String name = inner != null ? optCleanString(inner, "name") : optCleanString(iconObj, "name");
            return notionNativeIconGlyph(name);
        }
        return "";
    }

    /**
     * Maps Notion's built-in icon names (`{"type":"icon","icon":{"name":"bullseye"}}`) to clean,
     * monochrome-friendly glyphs so 瀏覽模式 icons match what the user sees in Notion's view switcher.
     */
    static String notionNativeIconGlyph(String rawName) {
        if (TextUtils.isEmpty(rawName)) return "";
        String n = rawName.toLowerCase(Locale.ROOT).trim();
        if (n.contains("bullseye") || n.contains("target")) return "◎";
        if (n.contains("calendar")) return "📅";
        if (n.contains("table") || n.contains("grid")) return "⊞";
        if (n.contains("board") || n.contains("kanban") || n.contains("columns")) return "▤";
        if (n.contains("gallery") || n.contains("image") || n.contains("photo")) return "▦";
        if (n.contains("timeline") || n.contains("chart") || n.contains("gantt")) return "📊";
        if (n.contains("list") || n.contains("bullet")) return "☰";
        if (n.contains("check") || n.contains("inbox") || n.contains("todo")) return "☑";
        if (n.contains("star")) return "☆";
        if (n.contains("heart")) return "♡";
        if (n.contains("flag")) return "⚑";
        if (n.contains("home") || n.contains("house")) return "⌂";
        if (n.contains("clock") || n.contains("time")) return "◷";
        if (n.contains("bookmark")) return "🔖";
        return "◆";
    }

    static String optCleanString(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key)) return "";
        String v = obj.optString(key, "");
        return "null".equals(v) ? "" : v;
    }

    private static String decodePropId(String id) {
        if (id == null) return "";
        try {
            return URLDecoder.decode(id, "UTF-8");
        } catch (Exception e) {
            return id;
        }
    }

    static String normalizeUuid(String id) {
        return id == null ? "" : id.replace("-", "").toLowerCase();
    }

    private static int countResults(String body) {
        try {
            JSONArray a = new JSONObject(body).optJSONArray("results");
            return a != null ? a.length() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static void postErr(SyncCallback cb, String msg) {
        if (cb != null) {
            MAIN_HANDLER.post(() -> cb.onError(msg));
        }
    }

    static final class HttpResult {
        final int code;
        final String body;
        final String errorMsg;

        HttpResult(int code, String body, String errorMsg) {
            this.code = code;
            this.body = body;
            this.errorMsg = errorMsg;
        }
    }

    // ==================== TWO-WAY NOTION CREATE / EDIT / TRASH ====================

    public static final class NotionEditableSchema {
        public final String titlePropName;
        public final boolean dateEditable;
        public final String datePropName;
        public final String endDatePropName;
        public final String statusPropName;
        public final String statusPropType; // "status" or "select" or ""
        public final List<String> statusOptions;
        public final String notePropName;
        public final String livePlainTitle;
        public final String liveStatus;
        public final String liveNoteText;
        /** False when the page itself could not be read, so the live* values are unknown, not empty. */
        public final boolean pageLoaded;
        /** The address column, with this page's text when the page was read; null when there is none. */
        NotionAddress address;
        /** The amount column, with this page's value when the page was read; null when there is none. */
        NotionAmount amount;
        /** The page as it was read, or null. */
        JSONObject page;
        /** Status option name -> {@link StatusStage} constant. */
        Map<String, Integer> statusStages = Collections.emptyMap();

        NotionEditableSchema(String titlePropName, boolean dateEditable, String datePropName,
                             String endDatePropName, String statusPropName, String statusPropType,
                             List<String> statusOptions, String notePropName,
                             String livePlainTitle, String liveStatus, String liveNoteText,
                             boolean pageLoaded) {
            this.titlePropName = titlePropName;
            this.dateEditable = dateEditable;
            this.datePropName = datePropName;
            this.endDatePropName = endDatePropName;
            this.statusPropName = statusPropName;
            this.statusPropType = statusPropType;
            this.statusOptions = statusOptions;
            this.notePropName = notePropName;
            this.livePlainTitle = livePlainTitle;
            this.liveStatus = liveStatus;
            this.liveNoteText = liveNoteText;
            this.pageLoaded = pageLoaded;
        }
    }

    public interface SchemaCallback {
        void onReady(NotionEditableSchema schema);
        void onError(String message);
    }

    public interface MutationCallback {
        void onSuccess();
        default void onCreatedPage(String pageId) {
            onSuccess();
        }
        void onError(String message);
    }

    private static final Map<String, JSONObject> DS_SCHEMA_MEM_CACHE = new ConcurrentHashMap<>();
    /** By database: every column name seen so far, also former ones, with the id behind it. */
    private static final Map<String, Map<String, String>> COLUMN_IDS = new ConcurrentHashMap<>();

    private static final String COLUMN_GONE = "這個資料庫裡已經沒有";

    private static Map<String, String> columnIds(String dataSourceId) {
        return COLUMN_IDS.computeIfAbsent(normalizeUuid(dataSourceId), k -> new ConcurrentHashMap<>());
    }

    private static void rememberSchema(String dataSourceId, JSONObject columns) {
        DS_SCHEMA_MEM_CACHE.put(dataSourceId, columns);
        for (Iterator<String> it = columns.keys(); it.hasNext(); ) {
            String name = it.next();
            JSONObject column = columns.optJSONObject(name);
            String id = column == null ? "" : decodePropId(column.optString("id"));
            if (!id.isEmpty()) columnIds(dataSourceId).put(name, id);
        }
    }

    /** What a column is called now. Notion keeps its id when it is renamed; one that is gone keeps its name. */
    static String columnNow(JSONObject columns, String id, String name) {
        String wanted = decodePropId(id);
        if (columns == null || wanted.isEmpty()) return name;
        JSONObject same = TextUtils.isEmpty(name) ? null : columns.optJSONObject(name);
        if (same != null && decodePropId(same.optString("id")).equals(wanted)) return name;
        for (Iterator<String> it = columns.keys(); it.hasNext(); ) {
            String other = it.next();
            JSONObject column = columns.optJSONObject(other);
            if (column != null && decodePropId(column.optString("id")).equals(wanted)) return other;
        }
        return name;
    }

    private static String endColumnId(NotionSource s) {
        if (!s.endDatePropId.isEmpty() || TextUtils.isEmpty(s.endDatePropName)) return s.endDatePropId;
        String seen = columnIds(s.dataSourceId).get(s.endDatePropName);
        return seen == null ? "" : seen;
    }

    private static List<NotionSource> withCurrentColumns(List<NotionSource> sources) {
        List<NotionSource> out = new ArrayList<>(sources.size());
        for (NotionSource s : sources) {
            out.add(TextUtils.isEmpty(s.dataSourceId) ? s
                    : withCurrentColumns(s, DS_SCHEMA_MEM_CACHE.get(s.dataSourceId)));
        }
        return out;
    }

    /** The list with the names that its date columns have now. */
    private static NotionSource withCurrentColumns(NotionSource s, JSONObject columns) {
        String date = columnNow(columns, s.datePropId, s.datePropName);
        String end = columnNow(columns, endColumnId(s), s.endDatePropName);
        if (TextUtils.equals(date, s.datePropName) && TextUtils.equals(end, s.endDatePropName)) return s;
        // Something that is open right now may still write under the former name.
        if (!TextUtils.isEmpty(s.datePropName)) {
            columnIds(s.dataSourceId).putIfAbsent(s.datePropName, decodePropId(s.datePropId));
        }
        String title = s.displayName;
        String label = s.shortLabel;
        String oldTitle = "[日期欄位] " + s.datePropName;
        String oldLabel = "(" + s.datePropName + ")";
        if (s.isDateColumnSource() && title.endsWith(oldTitle)) {
            title = title.substring(0, title.length() - oldTitle.length()) + "[日期欄位] " + date;
        }
        if (s.isDateColumnSource() && label.endsWith(oldLabel)) {
            label = label.substring(0, label.length() - oldLabel.length()) + "(" + date + ")";
        }
        return s.changed(title, label, date, end, s.filterJson, s.filterSummary, s.filterDetail, s.customAdded);
    }

    /**
     * Sends columns of a page. When Notion refuses them, one may have been renamed since this app last looked:
     * the names are read again, put right in {@code body}, and the change is sent once more.
     */
    private static HttpResult writeColumns(Context context, String token, NotionSource src, String method,
                                           String path, JSONObject body) throws Exception {
        HttpResult res = requestNotion(token, method, path, body.toString(), null);
        if (res.code != 400) return res;
        HttpResult schema = requestNotion(token, "GET", "/data_sources/" + src.dataSourceId, null, null);
        JSONObject now = schema.code == 200 ? new JSONObject(schema.body).optJSONObject("properties") : null;
        if (now == null) return res;
        Map<String, String> ids = columnIds(src.dataSourceId);
        if (!TextUtils.isEmpty(src.datePropName)) ids.putIfAbsent(src.datePropName, decodePropId(src.datePropId));
        if (!endColumnId(src).isEmpty()) ids.putIfAbsent(src.endDatePropName, decodePropId(endColumnId(src)));
        Map<String, String> former = new HashMap<>(ids);
        rememberSchema(src.dataSourceId, now);

        JSONObject given = body.getJSONObject("properties");
        JSONObject props = new JSONObject();
        boolean renamed = false;
        for (Iterator<String> it = given.keys(); it.hasNext(); ) {
            String name = it.next(); // or an id, which Notion takes as well
            String current = columnNow(now, former.getOrDefault(name, name), name);
            if (!now.has(current)) {
                return new HttpResult(res.code, res.body, COLUMN_GONE + "「" + name + "」欄位了。"
                        + "\n\n請到 設定中心 → Notion，按「同步 Notion」重新讀取欄位，再試一次。");
            }
            renamed |= !current.equals(name);
            props.put(current, given.get(name));
        }
        if (!renamed) return res;
        body.put("properties", props);
        saveCurrentColumns(context);
        return requestNotion(token, method, path, body.toString(), null);
    }

    private static synchronized void saveCurrentColumns(Context context) {
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return;
        List<NotionSource> now = withCurrentColumns(ws.sources);
        if (now.equals(ws.sources)) return; // the same objects: nothing was renamed
        saveCache(context, new CachedWorkspace(ws.workspaceName, now, ws.databases, ws.events, ws.diagnosticNote));
    }

    public static List<NotionSource> getWritableNotionSources(Context context) {
        if (!hasToken(context)) return Collections.emptyList();
        CachedWorkspace ws = loadCache(context);
        if (ws == null || ws.sources.isEmpty()) return Collections.emptyList();
        List<NotionSource> out = new ArrayList<>();
        Set<String> seenDbProp = new HashSet<>();
        for (NotionSource src : ws.sources) {
            if (!"date".equals(src.datePropType)) continue;
            // Deduplicate identical (dataSourceId + datePropId) so the target selector stays crisp
            String dedupKey = src.dataSourceId + "|" + src.datePropName;
            if (seenDbProp.add(dedupKey)) {
                out.add(src);
            }
        }
        return out;
    }

    public static void fetchEditableSchemaAsync(
            Context context, String sourceKey, String optionalPageId, SchemaCallback callback) {
        final Context appContext = context.getApplicationContext();
        String token = getToken(appContext);
        if (token.isEmpty()) {
            if (callback != null) MAIN_HANDLER.post(() -> callback.onError("尚未設定 Notion Token"));
            return;
        }
        READ_IO.execute(() -> {
            try {
                NotionSource src = findSourceByKey(appContext, sourceKey);
                if (src == null) {
                    if (callback != null) MAIN_HANDLER.post(() -> callback.onError("找不到對應的 Notion 資料庫設定"));
                    return;
                }
                final long readAt = SystemClock.elapsedRealtime();
                NotionEditableSchema schema = resolveSchemaBlocking(token, src, optionalPageId);
                if (callback != null) {
                    MAIN_HANDLER.post(() -> callback.onReady(schema));
                }
                // What the editor shows is newer than the calendar behind it.
                if (schema.page != null && applyRead(appContext, schema.page, readAt)) {
                    CalendarSyncEngine.notifyExternalCloudPullApplied();
                    PAGE_IO.execute(() -> CalendarWidgetProvider.updateAll(appContext));
                }
            } catch (Exception e) {
                if (callback != null) {
                    final String m = e.getMessage() != null ? e.getMessage() : "讀取欄位失敗";
                    MAIN_HANDLER.post(() -> callback.onError(m));
                }
            }
        });
    }

    /** The columns of an event's database, or null when they cannot be read. */
    static JSONObject schemaProps(String token, NotionSource src) throws Exception {
        resolveSchemaBlocking(token, src, null);
        return DS_SCHEMA_MEM_CACHE.get(src.dataSourceId);
    }

    /** Notion answered, but did not do what was asked. */
    static final class Refused extends Exception {
        final int code;

        Refused(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static JSONObject answer(HttpResult res) throws Exception {
        if (res.code >= 200 && res.code < 300) return new JSONObject(res.body);
        throw new Refused(res.code, res.code == 403 ? "Notion 權限不足 (HTTP 403)：請到 Notion 整合（Integration）設定頁，"
                + "確認「讀取、更新、新增內容」都有勾選。"
                : res.code == 404 ? "Notion 說找不到這個頁面 (HTTP 404)：請到那個資料庫的 ⋯ → 連線，加入你的整合（Integration）。"
                : res.code < 0 ? "連不上 Notion：" + res.errorMsg
                : "Notion 回覆錯誤 (HTTP " + res.code + ")：" + res.errorMsg);
    }

    static JSONObject getObject(String token, String path) throws Exception {
        return answer(requestNotion(token, "GET", path, null, null));
    }

    static JSONObject postObject(String token, String path, JSONObject body) throws Exception {
        return answer(requestNotion(token, "POST", path, body.toString(), null));
    }

    static JSONObject patchObject(String token, String path, JSONObject body) throws Exception {
        return answer(requestNotion(token, "PATCH", path, body.toString(), null));
    }

    static void deleteObject(String token, String path) throws Exception {
        answer(requestNotion(token, "DELETE", path, null, null));
    }

    /** Writes only the given columns of an event's page. */
    static void patchProps(Context appContext, String sourceKey, String pageId, JSONObject props) throws Exception {
        NotionSource src = exactSource(appContext, sourceKey);
        if (src == null || TextUtils.isEmpty(pageId)) throw new Exception("找不到這個行程的 Notion 頁面，請先同步一次");
        JSONObject page = answer(writeColumns(appContext, getToken(appContext), src, "PATCH",
                "/pages/" + formatUuid(pageId), new JSONObject().put("properties", props)));
        applyWrite(appContext, pageId, src.dataSourceId, page);
    }

    /** Puts a file at the end of a page's content. */
    static void addFileToPage(Context appContext, String pageId, File file, String name, String mime) throws Exception {
        String token = getToken(appContext);
        String id = uploadFile(token, file, name, mime);
        String type = mime.startsWith("image/") ? "image" : mime.startsWith("audio/") ? "audio"
                : mime.startsWith("video/") ? "video" : "application/pdf".equals(mime) ? "pdf" : "file";
        JSONObject block = new JSONObject().put("object", "block").put("type", type).put(type, new JSONObject()
                .put("type", "file_upload").put("file_upload", new JSONObject().put("id", id)));
        answer(requestNotion(token, "PATCH", "/blocks/" + formatUuid(pageId) + "/children",
                new JSONObject().put("children", new JSONArray().put(block)).toString(), null));
    }

    /** @return the id under which the file can be put into a page */
    static String uploadFile(String token, File file, String name, String mime) throws Exception {
        String id = postObject(token, "/file_uploads", new JSONObject().put("mode", "single_part")
                .put("filename", name).put("content_type", mime)).getString("id");
        HttpResult sent = sendFile(token, id, file, name, mime);
        for (int wait = 2; wait <= 6 && (sent.code == 429 || sent.code == 503 || sent.code == 529); wait += 2) {
            SystemClock.sleep(wait * 1000L);
            sent = sendFile(token, id, file, name, mime);
        }
        answer(sent);
        return id;
    }

    private static HttpResult sendFile(String token, String uploadId, File file, String name, String mime)
            throws Exception {
        String boundary = "km" + java.util.UUID.randomUUID().toString().replace("-", "");
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + name.replaceAll("[\"\\\\\\r\\n]", "_") + "\"\r\nContent-Type: " + mime + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(
                API_BASE + "/file_uploads/" + uploadId + "/send").openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(60_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(head.length + file.length() + tail.length);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Notion-Version", NOTION_VERSION_PRIMARY);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            try (OutputStream out = conn.getOutputStream(); InputStream in = new FileInputStream(file)) {
                out.write(head);
                byte[] buf = new byte[16_384];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                out.write(tail);
            }
            int code = conn.getResponseCode();
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            try (InputStream in = code < 300 ? conn.getInputStream() : conn.getErrorStream()) {
                byte[] buf = new byte[4096];
                for (int n; in != null && (n = in.read(buf)) > 0; ) text.write(buf, 0, n);
            }
            String body = new String(text.toByteArray(), StandardCharsets.UTF_8);
            return new HttpResult(code, body, code < 300 ? "" : new JSONObject(body).optString("message", body));
        } catch (IOException e) {
            return new HttpResult(-1, "", networkError(e));
        } finally {
            conn.disconnect();
        }
    }

    /** The status column of one event's database, with everything the status menu shows. */
    static final class StatusField {
        String propName = "";
        String propType = ""; // "status" or "select"
        final List<StatusOption> options = new ArrayList<>();
    }

    static final class StatusOption {
        final String name;
        final String color; // Notion's color name, such as "blue"
        final int stage;    // a StatusStage constant

        StatusOption(String name, String color, int stage) {
            this.name = name;
            this.color = color;
            this.stage = stage;
        }
    }

    interface StatusFieldCallback {
        void onReady(StatusField field);
        void onError(String message);
    }

    // What the user is waiting for never queues behind a sync, which can take minutes with many views.
    static final ExecutorService READ_IO = Executors.newSingleThreadExecutor();
    static final ExecutorService WRITE_IO = Executors.newSingleThreadExecutor();

    /** For pages that are read again only to bring the calendar up to date. */
    private static final ExecutorService PAGE_IO = Executors.newSingleThreadExecutor();

    /** A page written or read outside a sync; {@code page} is null when it was moved to the trash. */
    private static final class PageCopy {
        final long at = SystemClock.elapsedRealtime();
        final String dataSourceId;
        final JSONObject page;
        final boolean written;

        PageCopy(String dataSourceId, JSONObject page, boolean written) {
            this.dataSourceId = dataSourceId;
            this.page = page;
            this.written = written;
        }

        /**
         * Whether this copy is newer than what a sync brought. A query can lag a little behind a change, and
         * Notion gives the time of an edit only to the minute.
         *
         * @param syncedEdit when the page that came with the sync was edited; null when none came
         */
        boolean isNewerThanSync(String syncedEdit, long startedAt) {
            if (page == null || syncedEdit == null) return written && at >= startedAt;
            int c = optCleanString(page, "last_edited_time").compareTo(syncedEdit);
            return c > 0 || c == 0 && at >= startedAt - QUERY_LAG_MS;
        }
    }

    private static final long QUERY_LAG_MS = 30_000L;
    private static final long KEEP_COPY_MS = 10L * 60_000L;
    private static final int MAX_COPIES = 200;
    private static final Map<String, PageCopy> RECENT_PAGES = new LinkedHashMap<>();

    private static synchronized void applyWrite(
            Context context, String pageId, String dataSourceId, JSONObject pageOrNull) {
        RECENT_PAGES.put(normalizeUuid(pageId), new PageCopy(dataSourceId, pageOrNull, true));
        if (pageOrNull == null) {
            removePageFromLocalCache(context, pageId);
        } else {
            upsertPageIntoLocalCache(context, dataSourceId, pageOrNull);
        }
    }

    /**
     * Puts a page that was just read into the calendar, if the calendar has it.
     *
     * @param readAt when the page was asked for, in {@link SystemClock#elapsedRealtime}
     * @return whether anything on the calendar changed
     */
    private static synchronized boolean applyRead(Context context, JSONObject page, long readAt) {
        String id = normalizeUuid(optCleanString(page, "id"));
        PageCopy known = RECENT_PAGES.get(id);
        if (known != null && known.written && known.at >= readAt) return false; // changed here in the meantime
        CachedWorkspace ws = loadCache(context);
        if (ws == null || id.isEmpty()) return false;
        String dataSourceId = dataSourceOf(ws, id);
        if (dataSourceId.isEmpty()) return false;
        if (page.optBoolean("in_trash") || page.optBoolean("is_archived") || page.optBoolean("archived")) {
            removePageFromLocalCache(context, id);
            return true;
        }
        if (known == null && RECENT_PAGES.size() >= MAX_COPIES) {
            RECENT_PAGES.remove(RECENT_PAGES.keySet().iterator().next());
        }
        // A page created here a moment ago may still be missing from the sync that is running.
        RECENT_PAGES.put(id, new PageCopy(dataSourceId, page, known != null && known.written));
        boolean changed = differs(context, ws, id, page);
        if (changed) upsertPageIntoLocalCache(context, dataSourceId, page);
        return changed;
    }

    /** The database of a page that is on the calendar, or "". */
    private static String dataSourceOf(CachedWorkspace ws, String pageUuid) {
        for (NotionCachedEvent ev : ws.events) {
            if (!normalizeUuid(ev.pageId).equals(pageUuid)) continue;
            for (NotionSource src : ws.sources) {
                if (src.sourceKey.equals(ev.sourceKey)) return src.dataSourceId;
            }
        }
        return "";
    }

    /** Whether the page would look different on the calendar than it does now. */
    private static boolean differs(Context context, CachedWorkspace ws, String pageUuid, JSONObject page) {
        for (NotionCachedEvent ev : ws.events) {
            if (!normalizeUuid(ev.pageId).equals(pageUuid)) continue;
            for (NotionSource src : ws.sources) {
                if (!src.sourceKey.equals(ev.sourceKey)) continue;
                NotionCachedEvent now = parsePageToEvent(
                        page, src, ZoneId.systemDefault(), amountProp(context, src));
                if (now == null || !shown(now).equals(shown(ev))) return true;
            }
        }
        return false;
    }

    /** Everything the calendar uses of an event; Notion does not promise an order for the columns. */
    private static String shown(NotionCachedEvent ev) {
        try {
            JSONObject o = eventJson(ev);
            o.remove("edited");
            o.remove("links");
            Map<String, String> links = new TreeMap<>();
            for (Iterator<String> it = ev.links == null ? Collections.<String>emptyIterator() : ev.links.keys();
                    it.hasNext(); ) {
                String k = it.next();
                links.put(k, String.valueOf(ev.links.opt(k)));
            }
            return o + " " + links;
        } catch (Exception e) {
            return "";
        }
    }

    /** A list that was read by itself, with its events. */
    private static final class ListCopy {
        final long at = SystemClock.elapsedRealtime();
        final NotionSource source;
        final List<NotionCachedEvent> events;

        ListCopy(NotionSource source, List<NotionCachedEvent> events) {
            this.source = source;
            this.events = events;
        }
    }

    private static final Map<String, ListCopy> RECENT_LISTS = new LinkedHashMap<>();

    interface ListsCallback {
        /**
         * @param events  how many events were read
         * @param problem why some of them could not be read, or ""
         */
        void onDone(int events, String problem);
    }

    /** For lists that were just switched on: they do not wait for a full sync, which can take minutes. */
    private static final ExecutorService LIST_IO = Executors.newSingleThreadExecutor();

    /**
     * Brings only the given lists up to date. A list that is hidden everywhere is left out of every sync, so
     * right after it is switched on it has no events yet. Does nothing for lists that are not from Notion.
     */
    static void syncListsAsync(Context context, Collection<String> sourceKeys, ListsCallback callback) {
        final Context appContext = context.getApplicationContext();
        final String token = getToken(appContext);
        final Set<String> keys = new HashSet<>(sourceKeys);
        if (token.isEmpty() || keys.isEmpty()) return;
        LIST_IO.execute(() -> {
            final long startedAt = SystemClock.elapsedRealtime();
            List<NotionSource> lists = new ArrayList<>();
            int count = 0;
            String problem = "";
            try {
                CachedWorkspace ws = loadCache(appContext);
                if (ws == null) return;
                for (NotionSource s : ws.sources) {
                    if (keys.contains(s.sourceKey) && !s.hasNoDateColumn()
                            && !CalendarWidgetProvider.isHiddenInAllProfiles(appContext, s.sourceKey)) {
                        lists.add(s);
                    }
                }
                if (lists.isEmpty()) return;
                lists = refreshViewFilters(appContext, token, lists, false);
                refreshStatusStages(appContext, token, lists, true, false);
                lists = withCurrentColumns(lists);
                String ownerUserId = prefs(appContext).getString(KEY_OWNER_USER_ID, "");
                List<ListCopy> copies = new ArrayList<>();
                for (NotionSource s : lists) {
                    QueryBatchResult read = queryEventsForSources(
                            appContext, token, ownerUserId, Collections.singletonList(s), ws.events);
                    if (read.diagnosticNote.isEmpty()) {
                        copies.add(new ListCopy(s, read.events));
                        count += read.events.size();
                    } else {
                        problem = read.diagnosticNote;
                    }
                }
                if (!copies.isEmpty()) {
                    saveLists(appContext, copies, startedAt);
                    calendarChanged(appContext);
                }
            } catch (Exception e) {
                problem = e.getMessage() == null ? "讀取失敗" : e.getMessage();
            }
            final int events = count;
            final String why = problem;
            if (callback != null) MAIN_HANDLER.post(() -> callback.onDone(events, why));
        });
    }

    private static synchronized void saveLists(Context context, List<ListCopy> copies, long startedAt) {
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return;
        for (ListCopy copy : copies) RECENT_LISTS.put(copy.source.sourceKey, copy);
        saveSyncedCache(context, ws, startedAt);
    }

    /** A sync that began before a list was read by itself knows less about it, or left it out altogether. */
    private static CachedWorkspace withRecentLists(CachedWorkspace ws, long startedAt) {
        RECENT_LISTS.values().removeIf(c -> c.at < startedAt - KEEP_COPY_MS);
        Map<String, Integer> place = new HashMap<>();
        Set<String> newer = new HashSet<>();
        List<NotionSource> sources = new ArrayList<>(ws.sources.size());
        List<NotionCachedEvent> events = new ArrayList<>();
        for (NotionSource s : withCurrentColumns(ws.sources)) {
            place.put(s.sourceKey, place.size());
            ListCopy copy = RECENT_LISTS.get(s.sourceKey);
            if (copy != null && copy.at >= startedAt) {
                newer.add(s.sourceKey);
                sources.add(copy.source);
                events.addAll(copy.events);
            } else {
                sources.add(s);
            }
        }
        for (NotionCachedEvent ev : ws.events) {
            if (!newer.contains(ev.sourceKey)) events.add(ev);
        }
        events.sort(Comparator.comparingInt(ev -> place.getOrDefault(ev.sourceKey, Integer.MAX_VALUE)));
        return new CachedWorkspace(ws.workspaceName, sources, ws.databases, events, ws.diagnosticNote);
    }

    /** Saves a finished sync, then puts back the pages of which this app has a newer copy. */
    private static synchronized void saveSyncedCache(Context context, CachedWorkspace read, long startedAt) {
        CachedWorkspace ws = withRecentLists(read, startedAt);
        saveCache(context, ws);
        Map<String, String> synced = new HashMap<>();
        for (NotionCachedEvent ev : ws.events) synced.put(normalizeUuid(ev.pageId), ev.edited);
        RECENT_PAGES.values().removeIf(c -> c.at < startedAt - KEEP_COPY_MS);
        for (Map.Entry<String, PageCopy> e : RECENT_PAGES.entrySet()) {
            PageCopy copy = e.getValue();
            String syncedEdit = synced.get(e.getKey());
            if (!copy.isNewerThanSync(syncedEdit, startedAt)) continue;
            if (copy.page == null) {
                removePageFromLocalCache(context, e.getKey());
            } else if (syncedEdit == null || differs(context, ws, e.getKey(), copy.page)) {
                upsertPageIntoLocalCache(context, copy.dataSourceId, copy.page);
            }
        }
    }

    private static final long PAGE_FRESH_MS = 5_000L;
    private static final int MAX_DAY_PAGES = 30;
    private static final Map<String, Long> PAGE_READ_AT = new ConcurrentHashMap<>();
    private static final AtomicInteger PAGE_TURN = new AtomicInteger();

    /**
     * Reads the Notion pages of the days on screen again. A full sync goes through every database first, which
     * can take minutes. A later call takes over from one that is still running.
     */
    static void refreshDaysAsync(Context context, List<CalendarEvent> events, LocalDate first, int days) {
        final Context appContext = context.getApplicationContext();
        final String token = getToken(appContext);
        final Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < days; i++) {
            for (CalendarEvent ev : events) {
                if (!TextUtils.isEmpty(ev.notionPageId) && ev.occursOn(first.toEpochDay() + i)
                        && ids.size() < MAX_DAY_PAGES) {
                    ids.add(ev.notionPageId);
                }
            }
        }
        final int turn = PAGE_TURN.incrementAndGet();
        if (token.isEmpty() || ids.isEmpty()) return;
        PAGE_IO.execute(() -> {
            boolean changed = false;
            for (String id : ids) {
                if (turn != PAGE_TURN.get()) break;
                long readAt = SystemClock.elapsedRealtime();
                Long before = PAGE_READ_AT.get(id);
                if (before != null && readAt - before < PAGE_FRESH_MS) continue;
                PAGE_READ_AT.put(id, readAt);
                HttpResult res = requestNotion(token, "GET", "/pages/" + formatUuid(id), null, null);
                if (res.code < 0) break; // no network
                if (res.code != 200) continue; // not shared any more: the next sync finds out
                try {
                    changed |= applyRead(appContext, new JSONObject(res.body), readAt);
                } catch (JSONException ignored) {
                }
            }
            if (changed) calendarChanged(appContext);
        });
    }

    /** Redraws the app, a day window that is open, and the widgets. */
    private static void calendarChanged(Context appContext) {
        CalendarSyncEngine.notifyExternalCloudPullApplied();
        CalendarWidgetProvider.updateAll(appContext);
    }

    /** Server-side view filters may now hide or show the page. The filters themselves need no re-read. */
    static void refreshAfterWrite(Context appContext) {
        CalendarWidgetProvider.updateAll(appContext);
        MAIN_HANDLER.postDelayed(() -> refreshEventsOnlyAsync(appContext, 1L, null), 1200L);
    }

    /** The request went out but no answer came back, so Notion may or may not have done it. */
    private static final int NO_ANSWER = -2;

    private static String writeFailure(HttpResult res) {
        if (res.code == NO_ANSWER) {
            return "Notion 沒有回覆，不確定這次的修改有沒有存進去。請先到 Notion 看一下，沒有的話再試一次。"
                    + "\n\n原因：" + res.errorMsg;
        }
        return res.code < 0
                ? "連不上 Notion，這次的修改沒有存進去，請稍後再試一次。\n\n原因：" + res.errorMsg
                : "儲存至 Notion 失敗 (HTTP " + res.code + ")：" + res.errorMsg;
    }

    static NotionSource exactSource(Context context, String sourceKey) {
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return null;
        for (NotionSource s : ws.sources) {
            if (s.sourceKey.equals(sourceKey)) return s;
        }
        return null;
    }

    /**
     * The "select" column that serves as the status; "" when there is none. A column called just "status" comes
     * before one that only has the word in its name, such as "review status", and before a category.
     */
    private static String statusLikeSelect(JSONObject propsSchema) {
        String best = "";
        int bestScore = 0;
        for (Iterator<String> it = propsSchema.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject p = propsSchema.optJSONObject(k);
            if (p == null || !"select".equals(p.optString("type"))) continue;
            String name = k.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""); // without an emoji
            int score = name.equals("狀態") || name.equals("status") ? 3
                    : name.contains("狀態") || name.contains("status") ? 2
                    : name.contains("分類") || name.contains("類別")
                            || name.contains("type") || name.contains("category") ? 1 : 0;
            if (score > bestScore) {
                best = k;
                bestScore = score;
            }
        }
        return best;
    }

    static void fetchStatusFieldAsync(
            Context context, String sourceKey, String pageId, StatusFieldCallback callback) {
        final Context appContext = context.getApplicationContext();
        READ_IO.execute(() -> {
            StatusField field = null;
            String error = "";
            try {
                String token = getToken(appContext);
                NotionSource src = exactSource(appContext, sourceKey);
                if (token.isEmpty()) {
                    error = "尚未設定 Notion Token";
                } else if (src == null) {
                    error = "找不到這個行程的 Notion 資料庫，請先同步一次";
                } else {
                    NotionEditableSchema schema = resolveSchemaBlocking(token, src, null);
                    JSONObject props = DS_SCHEMA_MEM_CACHE.get(src.dataSourceId);
                    if (props == null) {
                        error = "讀不到 Notion 的狀態選項，請確認網路後再試一次";
                    } else if (TextUtils.isEmpty(schema.statusPropName) || schema.statusOptions.isEmpty()) {
                        error = "這個 Notion 資料庫沒有狀態欄位";
                    } else {
                        field = readStatusField(props, statusPropOfPage(token, props, schema, pageId));
                    }
                }
            } catch (Exception e) {
                error = "讀取 Notion 狀態選項失敗：" + e.getMessage();
            }
            final StatusField result = field;
            final String message = error;
            MAIN_HANDLER.post(() -> {
                if (result != null) {
                    callback.onReady(result);
                } else {
                    callback.onError(message);
                }
            });
        });
    }

    /** With several status columns, the one shown on the calendar is the page's first with a value. */
    private static String statusPropOfPage(
            String token, JSONObject props, NotionEditableSchema schema, String pageId) throws Exception {
        int columns = 0;
        Iterator<String> keys = props.keys();
        while (keys.hasNext()) {
            JSONObject p = props.optJSONObject(keys.next());
            if (p != null && "status".equals(p.optString("type"))) columns++;
        }
        if (columns < 2) return schema.statusPropName;
        HttpResult res = requestNotion(token, "GET", "/pages/" + formatUuid(pageId), null, null);
        JSONObject pageProps = res.code == 200 ? new JSONObject(res.body).optJSONObject("properties") : null;
        if (pageProps == null) throw new Exception("讀不到這個頁面 (HTTP " + res.code + ")");
        keys = pageProps.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject p = pageProps.optJSONObject(k);
            if (p != null && "status".equals(p.optString("type")) && p.optJSONObject("status") != null
                    && props.has(k)) {
                return k;
            }
        }
        return schema.statusPropName;
    }

    private static StatusField readStatusField(JSONObject props, String propName) throws Exception {
        JSONObject prop = props.getJSONObject(propName);
        StatusField field = new StatusField();
        field.propName = propName;
        field.propType = prop.optString("type");
        Map<String, Integer> stages = StatusStage.parse(new JSONObject().put(propName, prop));
        JSONArray options = prop.getJSONObject(field.propType).optJSONArray("options");
        for (int i = 0; options != null && i < options.length(); i++) {
            JSONObject o = options.optJSONObject(i);
            String name = optCleanString(o, "name");
            if (!name.isEmpty()) {
                field.options.add(new StatusOption(name, optCleanString(o, "color"),
                        stages.getOrDefault(name, StatusStage.NONE)));
            }
        }
        return field;
    }

    /** Writes only the status column; every other property of the page is left alone. */
    static void updateStatusAsync(Context context, String sourceKey, String pageId,
                                  StatusField field, String option, MutationCallback callback) {
        final Context appContext = context.getApplicationContext();
        WRITE_IO.execute(() -> {
            try {
                NotionSource src = exactSource(appContext, sourceKey);
                if (src == null || TextUtils.isEmpty(pageId)) {
                    postMutErr(callback, "找不到這個行程的 Notion 頁面，請先同步一次");
                    return;
                }
                JSONObject props = new JSONObject().put(field.propName, new JSONObject()
                        .put(field.propType, new JSONObject().put("name", option)));
                HttpResult res = writeColumns(appContext, getToken(appContext), src, "PATCH",
                        "/pages/" + formatUuid(pageId), new JSONObject().put("properties", props));
                if (res.code == 403) {
                    postMutErr(callback, "Notion 權限不足 (HTTP 403)：\n請到 Notion Integration 設定頁勾選「Update content（更新內容）」並按 Save！");
                    return;
                }
                if (res.code < 200 || res.code >= 300) {
                    // The option may have been renamed or removed in Notion: read the list again next time.
                    if (res.code == 400) DS_SCHEMA_MEM_CACHE.remove(src.dataSourceId);
                    postMutErr(callback, writeFailure(res));
                    return;
                }
                applyWrite(appContext, pageId, src.dataSourceId, new JSONObject(res.body));
                MAIN_HANDLER.post(callback::onSuccess);
                refreshAfterWrite(appContext);
            } catch (Exception e) {
                postMutErr(callback, "更新 Notion 失敗：" + e.getMessage());
            }
        });
    }

    private static final String[] NOTE_PROP_KEYWORDS = {
            "備註", "說明", "描述", "內容", "note", "desc"};

    private static final String[] ADDRESS_PROP_KEYWORDS = {"地址", "地點", "位置", "address", "location"};

    /** The column that says where an event is: text, a web address, a single choice or Notion's own place type. */
    static final class NotionAddress {
        final String prop;
        final String type;
        final String text;
        /** What to look up in Google Maps when it is more exact than the text, otherwise "". */
        final String map;
        /** What a single choice can be; null for the other types and while the options are not known. */
        final List<StatusOption> options;

        private NotionAddress(String prop, String type, String text, String map, List<StatusOption> options) {
            this.prop = prop;
            this.type = type;
            this.text = text;
            this.map = map;
            this.options = options;
        }

        boolean isChoice() {
            return "select".equals(type);
        }

        /** Notion needs coordinates for its own place type. */
        boolean isWritable() {
            return "rich_text".equals(type) || "url".equals(type) || options != null;
        }

        /** Whether this text can be written as it is. A choice only takes its options, so none is added unasked. */
        boolean takes(String newText) {
            return isWritable() && (!isChoice() || newText.trim().isEmpty() || !optionFor(newText).isEmpty());
        }

        /** The option with this name (Notion ignores upper and lower case), or "". */
        String optionFor(String name) {
            for (int i = 0; options != null && i < options.size(); i++) {
                if (options.get(i).name.equalsIgnoreCase(name.trim())) return options.get(i).name;
            }
            return "";
        }

        NotionAddress withText(String newText) {
            String option = optionFor(newText);
            return new NotionAddress(prop, type, option.isEmpty() ? newText.trim() : option, "", options);
        }

        /** Notion adds an option it does not have yet when a page is saved with it. */
        NotionAddress withNewOption(String name) {
            List<StatusOption> more = new ArrayList<>(options);
            more.add(new StatusOption(name.trim(), "", StatusStage.NONE));
            return new NotionAddress(prop, type, name.trim(), "", more);
        }

        /** A page only says which option it has; the database has the others. */
        private NotionAddress withOptionsOf(JSONObject schemaProps) {
            NotionAddress column = !isChoice() || schemaProps == null ? null
                    : read(prop, schemaProps.optJSONObject(prop));
            return column == null || column.options == null ? this
                    : new NotionAddress(prop, type, text, map, column.options);
        }

        private JSONObject toProperty() throws Exception {
            if (isChoice()) {
                return new JSONObject().put("select",
                        text.isEmpty() ? JSONObject.NULL : new JSONObject().put("name", text));
            }
            return "url".equals(type)
                    ? new JSONObject().put("url", text.isEmpty() ? JSONObject.NULL : text)
                    : new JSONObject().put("rich_text", buildRichTextJson(text));
        }

        private JSONObject toCache() throws Exception {
            return new JSONObject().put("prop", prop).put("type", type).put("text", text).put("map", map);
        }

        private static NotionAddress fromCache(JSONObject o) {
            return o == null ? null : new NotionAddress(
                    o.optString("prop"), o.optString("type"), o.optString("text"), o.optString("map"), null);
        }

        /**
         * Reads page properties or a database schema (whose columns have no text). With several address
         * columns, one that is filled in comes first, then one that takes any text, then a choice.
         */
        static NotionAddress find(JSONObject props) {
            if (props == null) return null;
            Map<String, NotionAddress> found = new LinkedHashMap<>();
            for (String keyword : ADDRESS_PROP_KEYWORDS) {
                for (Iterator<String> it = props.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (k.toLowerCase(Locale.ROOT).contains(keyword) && !isNoteName(k)) {
                        NotionAddress a = read(k, props.optJSONObject(k));
                        if (a != null) found.putIfAbsent(k, a);
                    }
                }
            }
            for (Iterator<String> it = props.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject p = props.optJSONObject(k);
                if (p != null && "place".equals(p.optString("type"))) found.putIfAbsent(k, read(k, p));
            }
            NotionAddress best = null;
            for (NotionAddress a : found.values()) {
                if (!a.text.isEmpty()) return a;
                if (best == null || a.freedom() > best.freedom()) best = a;
            }
            return best;
        }

        private int freedom() {
            return "place".equals(type) ? 0 : isChoice() ? 1 : 2;
        }

        private static boolean isNoteName(String name) {
            for (String keyword : NOTE_PROP_KEYWORDS) {
                if (name.toLowerCase(Locale.ROOT).contains(keyword)) return true;
            }
            return false;
        }

        private static NotionAddress read(String name, JSONObject p) {
            String type = p == null ? "" : p.optString("type");
            switch (type) {
                case "rich_text": {
                    JSONArray parts = p.optJSONArray("rich_text");
                    String link = "";
                    for (int i = 0; parts != null && i < parts.length() && link.isEmpty(); i++) {
                        link = optCleanString(parts.optJSONObject(i), "href");
                    }
                    return new NotionAddress(name, type, extractPlainText(parts).trim(),
                            link.startsWith("http") ? link : "", null);
                }
                case "url":
                    return new NotionAddress(name, type,
                            p.opt("url") instanceof String ? p.optString("url").trim() : "", "", null);
                case "select": {
                    JSONObject option = p.optJSONObject("select");
                    JSONArray choices = option == null ? null : option.optJSONArray("options");
                    List<StatusOption> options = choices == null ? null : new ArrayList<>();
                    for (int i = 0; choices != null && i < choices.length(); i++) {
                        JSONObject o = choices.optJSONObject(i);
                        String choice = optCleanString(o, "name");
                        if (!choice.isEmpty()) {
                            options.add(new StatusOption(choice, optCleanString(o, "color"), StatusStage.NONE));
                        }
                    }
                    return new NotionAddress(name, type,
                            option == null ? "" : optCleanString(option, "name"), "", options);
                }
                case "place": {
                    JSONObject place = p.optJSONObject("place");
                    if (place == null) return new NotionAddress(name, type, "", "", null);
                    String title = optCleanString(place, "name");
                    String street = optCleanString(place, "address");
                    String text = street.contains(title) ? street
                            : street.isEmpty() ? title : title + "\n" + street;
                    String point = place.has("lat") && place.has("lon")
                            ? place.optDouble("lat") + "," + place.optDouble("lon") : "";
                    return new NotionAddress(name, type, text.isEmpty() ? point : text,
                            point.isEmpty() || title.isEmpty() ? point : point + "(" + title + ")", null);
                }
                default:
                    return null;
            }
        }
    }

    /** Name of the text column that holds an event's note, or "" when the database has none. */
    static String findNoteProp(JSONObject props) {
        if (props == null) return "";
        for (String keyword : NOTE_PROP_KEYWORDS) {
            Iterator<String> it = props.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject p = props.optJSONObject(k);
                if (p != null && "rich_text".equals(p.optString("type"))
                        && k.toLowerCase(Locale.ROOT).contains(keyword)) {
                    return k;
                }
            }
        }
        return "";
    }

    /** The address saved by the last sync, or null when it is not known. */
    static NotionAddress cachedAddress(Context context, String pageId) {
        CachedWorkspace ws = loadCache(context);
        String target = pageId == null ? "" : normalizeUuid(pageId);
        if (ws == null || target.isEmpty()) return null;
        for (NotionCachedEvent ev : ws.events) {
            if (ev.address != null && normalizeUuid(ev.pageId).equals(target)) return ev.address;
        }
        return null;
    }

    /** The note saved by the last sync, or null when it is not known. */
    static String cachedNote(Context context, String pageId) {
        CachedWorkspace ws = loadCache(context);
        String target = pageId == null ? "" : normalizeUuid(pageId);
        if (ws == null || target.isEmpty()) return null;
        for (NotionCachedEvent ev : ws.events) {
            if (ev.note != null && normalizeUuid(ev.pageId).equals(target)) return ev.note;
        }
        return null;
    }

    private static NotionEditableSchema resolveSchemaBlocking(
            String token, NotionSource src, String optionalPageId) throws Exception {
        JSONObject propsSchema = DS_SCHEMA_MEM_CACHE.get(src.dataSourceId);
        if (propsSchema == null) {
            HttpResult dsRes = requestNotion(token, "GET", "/data_sources/" + src.dataSourceId, null, null);
            if (dsRes.code == 200) {
                JSONObject p = new JSONObject(dsRes.body).optJSONObject("properties");
                if (p != null) {
                    propsSchema = p;
                    rememberSchema(src.dataSourceId, p);
                }
            } else if (!TextUtils.isEmpty(src.databaseId)) {
                HttpResult dbRes = executeNotionHttp(
                        token, "GET", "/databases/" + src.databaseId, null, NOTION_VERSION_LEGACY, null);
                if (dbRes.code == 200) {
                    JSONObject p = new JSONObject(dbRes.body).optJSONObject("properties");
                    if (p != null) {
                        propsSchema = p;
                        rememberSchema(src.dataSourceId, p);
                    }
                }
            }
        }

        String titleProp = "";
        String statusProp = "";
        String statusType = "";
        List<String> statusOpts = new ArrayList<>();
        String noteProp = findNoteProp(propsSchema);

        if (propsSchema != null) {
            // Pass 1: find title and status
            Iterator<String> it = propsSchema.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject p = propsSchema.optJSONObject(k);
                if (p == null) continue;
                String t = p.optString("type", "");
                if ("title".equals(t) && titleProp.isEmpty()) {
                    titleProp = k;
                } else if ("status".equals(t) && statusProp.isEmpty()) {
                    statusProp = k;
                    statusType = "status";
                    JSONObject stCfg = p.optJSONObject("status");
                    if (stCfg != null) {
                        JSONArray opts = stCfg.optJSONArray("options");
                        if (opts != null) {
                            for (int i = 0; i < opts.length(); i++) {
                                String n = optCleanString(opts.optJSONObject(i), "name");
                                if (!n.isEmpty()) statusOpts.add(n);
                            }
                        }
                    }
                }
            }
            // Pass 2: if no "status" column exists, check for a status-like "select" column
            if (statusProp.isEmpty()) {
                statusProp = statusLikeSelect(propsSchema);
                if (!statusProp.isEmpty()) {
                    statusType = "select";
                    JSONObject selCfg = propsSchema.optJSONObject(statusProp).optJSONObject("select");
                    JSONArray opts = selCfg == null ? null : selCfg.optJSONArray("options");
                    for (int i = 0; opts != null && i < opts.length(); i++) {
                        String n = optCleanString(opts.optJSONObject(i), "name");
                        if (!n.isEmpty()) statusOpts.add(n);
                    }
                }
            }
        }

        String liveTitle = "";
        String liveStatus = "";
        String liveNote = "";
        NotionAddress address = NotionAddress.find(propsSchema);
        NotionAmount amount = NotionAmount.find(propsSchema);
        JSONObject page = null;
        boolean pageLoaded = false;

        if (!TextUtils.isEmpty(optionalPageId)) {
            HttpResult pageRes = requestNotion(
                    token, "GET", "/pages/" + formatUuid(optionalPageId), null, null);
            if (pageRes.code == 200) {
                JSONObject pageJson = new JSONObject(pageRes.body);
                JSONObject pageProps = pageJson.optJSONObject("properties");
                if (pageProps != null) {
                    pageLoaded = true;
                    page = pageJson;
                    address = NotionAddress.find(pageProps);
                    if (address != null) address = address.withOptionsOf(propsSchema);
                    if (amount != null) amount = amount.on(pageProps);
                    Iterator<String> pk = pageProps.keys();
                    while (pk.hasNext()) {
                        String k = pk.next();
                        JSONObject p = pageProps.optJSONObject(k);
                        if (p == null) continue;
                        String t = p.optString("type", "");
                        if ("title".equals(t)) {
                            if (titleProp.isEmpty()) titleProp = k;
                            liveTitle = extractPlainText(p.optJSONArray("title")).trim();
                        } else if (!statusProp.isEmpty() && k.equals(statusProp)) {
                            JSONObject obj = p.optJSONObject(statusType);
                            if (obj != null) liveStatus = optCleanString(obj, "name");
                        } else if (!noteProp.isEmpty() && k.equals(noteProp)) {
                            liveNote = extractPlainText(p.optJSONArray("rich_text")).trim();
                        }
                    }
                }
            }
        }

        if (titleProp.isEmpty()) titleProp = "title";
        boolean dateEditable = "date".equals(src.datePropType);

        NotionEditableSchema schema = new NotionEditableSchema(
                titleProp,
                dateEditable,
                columnNow(propsSchema, src.datePropId, src.datePropName),
                columnNow(propsSchema, endColumnId(src), src.endDatePropName),
                statusProp,
                statusType,
                statusOpts,
                noteProp,
                liveTitle,
                liveStatus,
                liveNote,
                pageLoaded
        );
        schema.statusStages = StatusStage.parse(propsSchema);
        schema.address = address;
        schema.amount = amount;
        schema.page = page;
        return schema;
    }

    public static void createNotionEventAsync(
            Context context,
            String sourceKey,
            NotionEditableSchema schemaOrNull,
            String title,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            ZonedDateTime beginZdt,
            ZonedDateTime endZdt,
            String statusOption,
            String noteText,
            String location,
            MutationCallback callback) {
        createNotionEventAsync(context, sourceKey, schemaOrNull, title, allDay, startDate, endDate, beginZdt, endZdt,
                statusOption, noteText, location, null, null, callback);
    }

    /**
     * @param moreProps further columns to fill in, such as linked customers; may be null
     * @param copyOf    the event this one is a copy of; may be null. Everything its page has is copied too, and
     *                  a status, note or location that is null stays as it is there.
     */
    static void createNotionEventAsync(
            Context context,
            String sourceKey,
            NotionEditableSchema schemaOrNull,
            String title,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            ZonedDateTime beginZdt,
            ZonedDateTime endZdt,
            String statusOption,
            String noteText,
            String location,
            JSONObject moreProps,
            EventCopy copyOf,
            MutationCallback callback) {

        final Context appContext = context.getApplicationContext();
        String token = getToken(appContext);
        if (token.isEmpty()) {
            postMutErr(callback, "尚未設定 Notion Token");
            return;
        }

        WRITE_IO.execute(() -> {
            try {
                NotionSource src = findSourceByKey(appContext, sourceKey);
                if (src == null) {
                    postMutErr(callback, "找不到指定的 Notion 資料庫");
                    return;
                }
                NotionEditableSchema schema = schemaOrNull != null
                        ? schemaOrNull
                        : resolveSchemaBlocking(token, src, null);
                final NotionPageCopy copy = copyOf == null || copyOf.pageId.isEmpty() ? null
                        : NotionPageCopy.read(appContext, token, copyOf.pageId);
                final boolean sameColumns = copy != null && copy.isIn(src);
                String typedNote = noteText;
                String place = location;
                if (copy != null && !sameColumns) {
                    if (typedNote == null) typedNote = copy.note();
                    if (place == null) place = copy.place();
                }

                // A location that has no column, or is not one of its options, is still kept, in the note.
                final boolean hasLocation = !TextUtils.isEmpty(place);
                final boolean ownColumn = schema.address != null && schema.address.takes(place == null ? "" : place);
                if (hasLocation && !ownColumn) {
                    if (typedNote == null) typedNote = sameColumns ? copy.note() : "";
                    typedNote = ("地點：" + place + "\n" + typedNote).trim();
                }
                final String note = typedNote;
                // A copied address that was changed or emptied must not stay in its column.
                final NotionAddress address = hasLocation && ownColumn ? schema.address.withText(place)
                        : sameColumns && place != null && schema.address != null && schema.address.isWritable()
                        ? schema.address.withText("") : null;
                // The editor shows an hour for a page that has no end.
                final ZonedDateTime end = sameColumns && !allDay && copy.hasNoEnd(schema.datePropName,
                        schema.endDatePropName) && beginZdt.plusHours(1).isEqual(endZdt) ? null : endZdt;
                final JSONObject typed = buildMutationPropertiesJson(
                        schema, title, allDay, startDate, endDate, beginZdt, end, statusOption, note, address);
                putAll(typed, moreProps);

                final JSONObject parent = new JSONObject()
                        .put("type", "data_source_id")
                        .put("data_source_id", formatUuid(src.dataSourceId));
                final JSONObject body = new JSONObject().put("parent", parent).put("properties", typed);

                // If database has no dedicated note column and user wrote notes, attach as page body blocks
                if (TextUtils.isEmpty(schema.notePropName) && !TextUtils.isEmpty(note)) {
                    body.put("children", buildParagraphBlocksJson(note));
                }

                final JSONObject full = new JSONObject(body.toString());
                if (copy != null) {
                    copy.readContent();
                    if (sameColumns) {
                        JSONObject props = copy.merge(copy.properties(), typed);
                        if (statusOption != null && statusOption.isEmpty()) props.remove(schema.statusPropName);
                        if (typed.has(schema.datePropName) && !TextUtils.isEmpty(schema.endDatePropName)
                                && !typed.has(schema.endDatePropName)
                                && !copy.isOn(schema.endDatePropName, startDate)) {
                            props.remove(schema.endDatePropName);
                        }
                        full.put("properties", props);
                    }
                    copy.putIconAndCover(full);
                }

                HttpResult res = createPage(appContext, token, src, full);
                boolean bitByBit = copy != null && (res.code == 400 || res.code == 404);
                if (bitByBit) res = createPage(appContext, token, src, body);

                if (res.code == 403) {
                    postMutErr(callback, "Notion 權限不足 (HTTP 403)：\n請到 Notion Integration 設定頁勾選「Insert content（新增內容）」並按 Save！");
                    return;
                }
                if (res.code < 200 || res.code >= 300) {
                    postMutErr(callback, writeFailure(res));
                    return;
                }

                JSONObject createdPage = new JSONObject(res.body);
                final String createdId = createdPage.optString("id", "");
                if (bitByBit) createdPage = copy.addOneByOne(createdPage, body, full);
                if (ownColumn && hasLocation) forgetSchemaWithout(src, schema.address.withText(place));
                applyWrite(appContext, createdId, src.dataSourceId, createdPage);
                if (copy != null) {
                    copy.writeContent(createdId);
                    copyOf.left.addAll(copy.left);
                }
                if (callback != null) MAIN_HANDLER.post(() -> callback.onCreatedPage(createdId));
                refreshAfterWrite(appContext);
            } catch (Exception e) {
                postMutErr(callback, "新增至 Notion 失敗：" + e.getMessage());
            }
        });
    }

    private static HttpResult createPage(Context context, String token, NotionSource src, JSONObject body)
            throws Exception {
        HttpResult res = writeColumns(context, token, src, "POST", "/pages", body);
        if (res.code == 400 && !res.errorMsg.startsWith(COLUMN_GONE) && !TextUtils.isEmpty(src.databaseId)) {
            // Fallback to database_id parent if workspace requires it
            JSONObject other = new JSONObject(body.toString())
                    .put("parent", new JSONObject().put("database_id", formatUuid(src.databaseId)));
            res = requestNotion(token, "POST", "/pages", other.toString(), null);
        }
        return res;
    }

    /** Changes only what is given: a null title, start date, note or address, or an empty status, stays as it is. */
    /** {@code moreProps}: further columns to change, such as the amount; may be null. */
    static void updateNotionEventAsync(
            Context context,
            String sourceKey,
            String pageId,
            NotionEditableSchema schemaOrNull,
            String title,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            ZonedDateTime beginZdt,
            ZonedDateTime endZdt,
            String statusOption,
            String noteText,
            NotionAddress address,
            JSONObject moreProps,
            MutationCallback callback) {

        final Context appContext = context.getApplicationContext();
        String token = getToken(appContext);
        if (token.isEmpty()) {
            postMutErr(callback, "尚未設定 Notion Token");
            return;
        }
        if (TextUtils.isEmpty(pageId)) {
            postMutErr(callback, "缺少 Notion 頁面 ID，請先重新整理同步一次");
            return;
        }

        WRITE_IO.execute(() -> {
            try {
                NotionSource src = findSourceByKey(appContext, sourceKey);
                if (src == null) {
                    postMutErr(callback, "找不到對應的 Notion 資料庫");
                    return;
                }
                NotionEditableSchema schema = schemaOrNull != null
                        ? schemaOrNull
                        : resolveSchemaBlocking(token, src, null);
                // Without a schema of this very page, the title is the one that the calendar shows.
                String plainTitle = schemaOrNull != null || title == null ? title
                        : withoutPageIcon(token, pageId, title);

                JSONObject props = buildMutationPropertiesJson(
                        schema, plainTitle, allDay, startDate, endDate, beginZdt, endZdt, statusOption, noteText,
                        address);
                putAll(props, moreProps);
                if (props.length() == 0) {
                    postMutErr(callback, "這個 Notion 資料庫沒有可以寫入的對應欄位（例如備註），沒有東西存進去。");
                    return;
                }
                JSONObject body = new JSONObject().put("properties", props);

                HttpResult res = writeColumns(
                        appContext, token, src, "PATCH", "/pages/" + formatUuid(pageId), body);
                if (res.code == 403) {
                    postMutErr(callback, "Notion 權限不足 (HTTP 403)：\n請到 Notion Integration 設定頁勾選「Update content（更新內容）」並按 Save！");
                    return;
                }
                if (res.code < 200 || res.code >= 300) {
                    postMutErr(callback, writeFailure(res));
                    return;
                }

                forgetSchemaWithout(src, address);
                applyWrite(appContext, pageId, src.dataSourceId, new JSONObject(res.body));
                if (callback != null) MAIN_HANDLER.post(callback::onSuccess);
                refreshAfterWrite(appContext);
            } catch (Exception e) {
                postMutErr(callback, "更新 Notion 失敗：" + e.getMessage());
            }
        });
    }

    /** The calendar shows the icon of a page in front of its title; it must not end up in the title itself. */
    private static String withoutPageIcon(String token, String pageId, String shown) throws Exception {
        HttpResult res = requestNotion(token, "GET", "/pages/" + formatUuid(pageId), null, null);
        if (res.code < 200 || res.code >= 300) throw new java.io.IOException(writeFailure(res));
        JSONObject page = new JSONObject(res.body);
        String icon = extractEmoji(page.optJSONObject("icon"));
        if (icon.isEmpty() || !shown.startsWith(icon)) return shown;
        JSONObject props = page.optJSONObject("properties");
        for (Iterator<String> it = props == null ? null : props.keys(); it != null && it.hasNext(); ) {
            JSONObject p = props.optJSONObject(it.next());
            if (p != null && "title".equals(p.optString("type"))
                    && extractPlainText(p.optJSONArray("title")).trim().startsWith(icon)) return shown;
        }
        return shown.substring(icon.length()).trim();
    }

    public static void trashNotionEventAsync(
            Context context, String pageId, MutationCallback callback) {
        final Context appContext = context.getApplicationContext();
        String token = getToken(appContext);
        if (token.isEmpty() || TextUtils.isEmpty(pageId)) {
            postMutErr(callback, "缺少 Notion Token 或頁面 ID");
            return;
        }
        WRITE_IO.execute(() -> {
            try {
                String body = new JSONObject().put("in_trash", true).toString();
                HttpResult res = requestNotion(
                        token, "PATCH", "/pages/" + formatUuid(pageId), body, null);
                if (res.code == 403) {
                    postMutErr(callback, "Notion 權限不足 (HTTP 403)：請確認 Integration 已勾選「Update content」！");
                    return;
                }
                if (res.code < 200 || res.code >= 300) {
                    postMutErr(callback, writeFailure(res));
                    return;
                }
                applyWrite(appContext, pageId, "", null);
                if (callback != null) MAIN_HANDLER.post(callback::onSuccess);
                CalendarWidgetProvider.updateAll(appContext);
            } catch (Exception e) {
                postMutErr(callback, "刪除 Notion 行程失敗：" + e.getMessage());
            }
        });
    }

    /** Saving a page may have added an option to the database, so its columns are read again next time. */
    private static void forgetSchemaWithout(NotionSource src, NotionAddress written) {
        if (written == null || !written.isChoice() || written.text.isEmpty()) return;
        JSONObject known = DS_SCHEMA_MEM_CACHE.get(src.dataSourceId);
        NotionAddress column = known == null ? null
                : NotionAddress.read(written.prop, known.optJSONObject(written.prop));
        if (column != null && column.optionFor(written.text).isEmpty()) DS_SCHEMA_MEM_CACHE.remove(src.dataSourceId);
    }

    static void putAll(JSONObject props, JSONObject moreOrNull) throws JSONException {
        if (moreOrNull == null) return;
        for (Iterator<String> it = moreOrNull.keys(); it.hasNext(); ) {
            String k = it.next();
            props.put(k, moreOrNull.get(k));
        }
    }

    private static JSONObject buildMutationPropertiesJson(
            NotionEditableSchema schema,
            String title,
            boolean allDay,
            LocalDate startDate,
            LocalDate endDate,
            ZonedDateTime beginZdt,
            ZonedDateTime endZdt,
            String statusOption,
            String noteText,
            NotionAddress address) throws Exception {

        JSONObject props = new JSONObject();

        // 1. Title property
        if (title != null) {
            JSONArray titleArr = new JSONArray().put(new JSONObject()
                    .put("type", "text")
                    .put("text", new JSONObject().put("content", title)));
            props.put(schema.titlePropName, new JSONObject().put("title", titleArr));
        }

        // 2. Date property (when backed by an editable Notion `date` property)
        if (startDate != null && schema.dateEditable && !TextUtils.isEmpty(schema.datePropName)) {
            String startIso;
            String endIso = null;
            if (allDay) {
                startIso = startDate.toString();
                if (endDate != null && endDate.isAfter(startDate)) {
                    endIso = endDate.toString();
                }
            } else {
                startIso = beginZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                if (endZdt != null && endZdt.isAfter(beginZdt)) {
                    endIso = endZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                }
            }

            if (!TextUtils.isEmpty(schema.endDatePropName)
                    && !schema.endDatePropName.equals(schema.datePropName)) {
                JSONObject startDateObj = new JSONObject().put("start", startIso);
                props.put(schema.datePropName, new JSONObject().put("date", startDateObj));
                if (endIso != null) {
                    JSONObject endDateObj = new JSONObject().put("start", endIso);
                    props.put(schema.endDatePropName, new JSONObject().put("date", endDateObj));
                }
            } else {
                JSONObject dateObj = new JSONObject().put("start", startIso);
                dateObj.put("end", endIso != null ? endIso : JSONObject.NULL);
                props.put(schema.datePropName, new JSONObject().put("date", dateObj));
            }
        }

        // 3. Optional Status / Select property
        if (!TextUtils.isEmpty(schema.statusPropName)
                && !TextUtils.isEmpty(schema.statusPropType)
                && !TextUtils.isEmpty(statusOption)) {
            props.put(schema.statusPropName, new JSONObject()
                    .put(schema.statusPropType, new JSONObject().put("name", statusOption)));
        }

        // 4. Optional Rich-Text Note property
        if (!TextUtils.isEmpty(schema.notePropName) && noteText != null) {
            props.put(schema.notePropName, new JSONObject().put("rich_text", buildRichTextJson(noteText.trim())));
        }

        // 5. Optional address property
        if (address != null) {
            props.put(address.prop, address.toProperty());
        }

        return props;
    }

    /** Notion accepts at most 2000 characters per text object, so longer text is split. */
    private static JSONArray buildRichTextJson(String text) throws Exception {
        JSONArray rt = new JSONArray();
        for (int from = 0; from < text.length(); ) {
            int to = Math.min(text.length(), from + 2000);
            if (to < text.length() && Character.isHighSurrogate(text.charAt(to - 1))) to--;
            rt.put(new JSONObject()
                    .put("type", "text")
                    .put("text", new JSONObject().put("content", text.substring(from, to))));
            from = to;
        }
        return rt;
    }

    private static JSONArray buildParagraphBlocksJson(String text) throws Exception {
        JSONArray children = new JSONArray();
        for (String line : text.split("\n")) {
            JSONArray rt = buildRichTextJson(line);
            children.put(new JSONObject()
                    .put("object", "block")
                    .put("type", "paragraph")
                    .put("paragraph", new JSONObject().put("rich_text", rt)));
        }
        return children;
    }

    private static NotionSource findSourceByKey(Context context, String sourceKey) {
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return null;
        for (NotionSource s : ws.sources) {
            if (s.sourceKey.equals(sourceKey)) return s;
        }
        return ws.sources.isEmpty() ? null : ws.sources.get(0);
    }

    private static void upsertPageIntoLocalCache(Context context, String dataSourceId, JSONObject pageJson) {
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return;
        String targetPageUuid = normalizeUuid(pageJson.optString("id"));
        if (targetPageUuid.isEmpty()) return;

        ZoneId zone = ZoneId.systemDefault();
        String normDs = normalizeUuid(dataSourceId);
        List<NotionCachedEvent> updatedEvents = new ArrayList<>();
        Set<String> matchedSourceKeys = new HashSet<>();

        for (NotionCachedEvent ev : ws.events) {
            if (normalizeUuid(ev.pageId).equals(targetPageUuid)) {
                matchedSourceKeys.add(ev.sourceKey);
                continue;
            }
            updatedEvents.add(ev);
        }

        for (NotionSource src : ws.sources) {
            if (!normalizeUuid(src.dataSourceId).equals(normDs)) continue;
            // Re-insert into sources that previously held it, or non-filtered views of the same DB
            if (matchedSourceKeys.contains(src.sourceKey)
                    || matchedSourceKeys.isEmpty()
                    || TextUtils.isEmpty(src.filterJson)) {
                NotionCachedEvent parsed = parsePageToEvent(pageJson, src, zone, amountProp(context, src));
                if (parsed != null) {
                    updatedEvents.add(parsed);
                }
            }
        }

        saveCache(context, new CachedWorkspace(
                ws.workspaceName, ws.sources, ws.databases, updatedEvents, ws.diagnosticNote));
    }

    private static void removePageFromLocalCache(Context context, String pageId) {
        CachedWorkspace ws = loadCache(context);
        if (ws == null) return;
        String normId = normalizeUuid(pageId);
        List<NotionCachedEvent> kept = new ArrayList<>();
        for (NotionCachedEvent ev : ws.events) {
            if (!normalizeUuid(ev.pageId).equals(normId)) {
                kept.add(ev);
            }
        }
        saveCache(context, new CachedWorkspace(
                ws.workspaceName, ws.sources, ws.databases, kept, ws.diagnosticNote));
    }

    static void postMutErr(MutationCallback cb, String msg) {
        if (cb != null) {
            MAIN_HANDLER.post(() -> cb.onError(msg));
        }
    }

    private static HttpResult requestNotion(
            String token, String method, String path, String jsonBody, String betaHeader) {
        HttpResult primary = executeNotionHttp(token, method, path, jsonBody, NOTION_VERSION_PRIMARY, betaHeader);
        if (primary.code == 400 && primary.errorMsg.contains("Notion-Version")) {
            return executeNotionHttp(token, method, path, jsonBody, NOTION_VERSION_FALLBACK, betaHeader);
        }
        return primary;
    }

    private static HttpResult executeNotionHttp(
            String token, String method, String path, String jsonBody, String version, String betaHeader) {
        if (testServer != null) {
            try {
                return testServer.answer(method, path, jsonBody);
            } catch (Exception e) {
                return new HttpResult(-1, "", networkError(e));
            }
        }
        final boolean patch = "PATCH".equals(method);
        final boolean write = patch || "/pages".equals(path); // someone is waiting for these
        // Sent twice, these would add the same page or content twice.
        final boolean adds = "/pages".equals(path) || patch && path.endsWith("/children");
        final long startedAt = SystemClock.elapsedRealtime();
        // Notion rate-limits bursts (~3 req/s). A workspace scan issues 50+ sequential view/schema
        // requests, so retry 429/503/529 generously instead of silently dropping a 瀏覽模式.
        final int maxAttempts = 6;
        final int[] backoffSec = {1, 2, 3, 4, 6};
        boolean sent = false;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(API_BASE + path).openConnection();
                conn.setRequestMethod(method);
                conn.setConnectTimeout(write ? 10_000 : 15_000);
                conn.setReadTimeout(20_000);
                conn.setUseCaches(false);
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setRequestProperty("Notion-Version", version);
                conn.setRequestProperty("Accept", "application/json");
                if (!TextUtils.isEmpty(betaHeader)) {
                    conn.setRequestProperty("Notion-Beta", betaHeader);
                }

                if (jsonBody != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                    OutputStream out = conn.getOutputStream(); // connects: a failure here never reached Notion
                    sent = true;
                    out.write(payload);
                }

                int code = conn.getResponseCode();
                if ((code == 429 || code == 503 || code == 529) && attempt < maxAttempts - 1) {
                    sent = false;
                    int retrySec = backoffSec[Math.min(attempt, backoffSec.length - 1)];
                    try {
                        String hdr = conn.getHeaderField("Retry-After");
                        if (hdr != null) retrySec = Math.min(10, Math.max(retrySec, Integer.parseInt(hdr.trim())));
                    } catch (Exception ignored) {
                    }
                    conn.disconnect();
                    Thread.sleep(retrySec * 1000L);
                    continue;
                }

                InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                String respText = "";
                if (stream != null) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) {
                            sb.append(line).append('\n');
                        }
                    }
                    respText = sb.toString();
                }

                String errMsg = "";
                if (code >= 400 && !respText.isEmpty()) {
                    try {
                        errMsg = new JSONObject(respText).optString("message", respText);
                    } catch (Exception ignored) {
                        errMsg = respText;
                    }
                }
                return new HttpResult(code, respText, errMsg);
            } catch (Exception e) {
                if (patch && e instanceof ProtocolException) {
                    return executeNotionTlsPatch(token, path, jsonBody, version, betaHeader);
                }
                final boolean couldCreateTwice = adds && sent;
                if (attempt >= 2 || couldCreateTwice
                        || write && SystemClock.elapsedRealtime() - startedAt > 20_000L) {
                    return new HttpResult(sent ? NO_ANSWER : -1, "", networkError(e));
                }
                if (write && e instanceof UnknownHostException) {
                    SystemClock.sleep(2_100L); // Android repeats a failed lookup from memory for 2 seconds
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return new HttpResult(-1, "", "網路連線逾時");
    }

    private static String networkError(Exception e) {
        if (e instanceof UnknownHostException) return "手機目前找不到 Notion 的主機（網路或 DNS 暫時不通）";
        if (e instanceof SocketTimeoutException) return "連線逾時";
        return e.getMessage() != null ? e.getMessage() : "網路連線異常";
    }

    /**
     * Only for a device whose HttpURLConnection refuses "PATCH"; Android's own accepts it.
     * Sends RFC-compliant HTTPS HTTP/1.1 PATCH over verified TLS socket directly to api.notion.com.
     */
    private static HttpResult executeNotionTlsPatch(
            String token, String path, String jsonBody, String version, String betaHeader) {
        final String host = "api.notion.com";
        byte[] payload = (jsonBody != null ? jsonBody : "{}").getBytes(StandardCharsets.UTF_8);

        for (int attempt = 0; attempt < 3; attempt++) {
            SSLSocket socket = null;
            try {
                SSLSocketFactory factory = HttpsURLConnection.getDefaultSSLSocketFactory();
                socket = (SSLSocket) factory.createSocket();
                socket.connect(new InetSocketAddress(host, 443), 15_000);
                socket.setSoTimeout(20_000);

                SSLParameters sslParams = socket.getSSLParameters();
                sslParams.setServerNames(Collections.singletonList(new SNIHostName(host)));
                sslParams.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(sslParams);
                socket.startHandshake();

                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.getSession())) {
                    throw new IOException("TLS 主機憑證驗證失敗");
                }

                StringBuilder req = new StringBuilder();
                req.append("PATCH /v1").append(path).append(" HTTP/1.1\r\n");
                req.append("Host: ").append(host).append("\r\n");
                req.append("Authorization: Bearer ").append(token).append("\r\n");
                req.append("Notion-Version: ").append(version).append("\r\n");
                if (!TextUtils.isEmpty(betaHeader)) {
                    req.append("Notion-Beta: ").append(betaHeader).append("\r\n");
                }
                req.append("Accept: application/json\r\n");
                req.append("Accept-Encoding: identity\r\n");
                req.append("Content-Type: application/json; charset=utf-8\r\n");
                req.append("Content-Length: ").append(payload.length).append("\r\n");
                req.append("Connection: close\r\n\r\n");

                OutputStream out = socket.getOutputStream();
                out.write(req.toString().getBytes(StandardCharsets.UTF_8));
                out.write(payload);
                out.flush();

                InputStream in = socket.getInputStream();
                String statusLine = readAsciiHeaderLine(in);
                if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                    throw new IOException("無效的伺服器回應");
                }
                int code = 500;
                String[] statusParts = statusLine.split(" ");
                if (statusParts.length >= 2) {
                    code = Integer.parseInt(statusParts[1].trim());
                }

                boolean chunked = false;
                int contentLength = -1;
                String hdrLine;
                while ((hdrLine = readAsciiHeaderLine(in)) != null && !hdrLine.isEmpty()) {
                    int colon = hdrLine.indexOf(':');
                    if (colon > 0) {
                        String k = hdrLine.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                        String v = hdrLine.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
                        if ("transfer-encoding".equals(k) && v.contains("chunked")) {
                            chunked = true;
                        } else if ("content-length".equals(k)) {
                            try {
                                contentLength = Integer.parseInt(v);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }

                if ((code == 429 || code == 503 || code == 529) && attempt < 2) {
                    socket.close();
                    Thread.sleep((1 + attempt) * 1000L);
                    continue;
                }

                ByteArrayOutputStream bodyBytes = new ByteArrayOutputStream();
                if (chunked) {
                    while (true) {
                        String sizeLine = readAsciiHeaderLine(in);
                        if (sizeLine == null) break;
                        int semi = sizeLine.indexOf(';');
                        if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                        sizeLine = sizeLine.trim();
                        if (sizeLine.isEmpty()) continue;
                        int chunkLen = Integer.parseInt(sizeLine, 16);
                        if (chunkLen <= 0) break;
                        readExactBytes(in, bodyBytes, chunkLen);
                        readAsciiHeaderLine(in); // consume trailing CRLF
                    }
                } else if (contentLength >= 0) {
                    readExactBytes(in, bodyBytes, contentLength);
                } else {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        bodyBytes.write(buf, 0, n);
                    }
                }

                String respText = new String(bodyBytes.toByteArray(), StandardCharsets.UTF_8);
                String errMsg = "";
                if (code >= 400 && !respText.isEmpty()) {
                    try {
                        errMsg = new JSONObject(respText).optString("message", respText);
                    } catch (Exception ignored) {
                        errMsg = respText;
                    }
                }
                return new HttpResult(code, respText, errMsg);
            } catch (Exception e) {
                if (attempt == 2) {
                    return new HttpResult(NO_ANSWER, "", networkError(e));
                }
            } finally {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        return new HttpResult(-1, "", "網路連線逾時");
    }

    private static String readAsciiHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        int b;
        boolean readAny = false;
        while ((b = in.read()) != -1) {
            readAny = true;
            if (b == '\n') break;
            if (b != '\r') line.write(b);
        }
        if (!readAny && line.size() == 0) return null;
        return new String(line.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static void readExactBytes(InputStream in, ByteArrayOutputStream out, int count) throws IOException {
        byte[] buf = new byte[Math.min(4096, Math.max(1, count))];
        int remaining = count;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n == -1) break;
            out.write(buf, 0, n);
            remaining -= n;
        }
    }
}
