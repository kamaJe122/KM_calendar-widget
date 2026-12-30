package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Everything the user can switch on or off in 設定中心 → 功能開關. */
final class Features {

    static final String GROUP_DISPLAY = "畫面顯示";
    static final String GROUP_ACTIONS = "操作與按鈕";
    static final String GROUP_REMIND = "提醒";
    static final String GROUP_NOTION = "Notion";

    static final class Item {
        final String key;
        final String group;
        final String title;
        final String note;
        final boolean on;

        Item(String key, String group, String title, String note, boolean on) {
            this.key = key;
            this.group = group;
            this.title = title;
            this.note = note;
            this.on = on;
        }
    }

    private static final String PREFS = "km_features";
    private static final String KEY_SLOT_MINUTES = "slotMinutes";
    private static final String KEY_FIRST_EVENT_MINUTES = "firstEventMinutes";
    private static final List<Item> ALL = new ArrayList<>();

    static final Item TIMED_ON_GRID = add("nightOnGrid", GROUP_DISPLAY, "跨天的行程照時間畫在時間格",
            "週五 20:00 到週日 17:00 會從週五 20:00 一路畫到週日 17:00。設定全天的才放在最上面的全天列。"
                    + "關閉後，跨天的行程都收在全天列。", true);
    static final Item DAY_COUNT = add("dayCount", GROUP_DISPLAY, "多天行程標出第幾天",
            "時間表和小工具在中間那天寫「第 2 天，共 3 天」。", true);
    static final Item STEADY_BARS = add("steadyBars", GROUP_DISPLAY, "月視圖的跨日長條排在同一列",
            "同一週內不上下跳。月曆小工具也一起套用。", true);
    static final Item CLEAR_BLOCKS = add("clearBlocks", GROUP_DISPLAY, "短行程、重疊行程排清楚",
            "前後相接的短行程各佔整欄寬；格子太窄時名稱改成直排。", true);
    static final Item BIG_HEADER = add("bigHeader", GROUP_DISPLAY, "日期標頭跟著手機字體放大",
            "關閉後，日期標頭固定用一般大小的字。", true);
    static final Item PLAIN_NOTES = add("plainNotes", GROUP_DISPLAY, "網頁格式的說明排成一般文字",
            "關閉後會看到 <b> 這類原始符號。", true);

    static final Item ENDS_ONLY = add("endsOnly", GROUP_DISPLAY, "「只看頭尾」選項",
            "行程裡多一個開關：時間表只畫開頭和結尾各一小時，中間不顯示，也當成空檔。"
                    + "關閉後，所有行程都畫完整的時間。", true);

    static final Item TENTATIVE = add("tentative", GROUP_DISPLAY, "「暫定」行程",
            "標題有 (暫定) 的行程畫成斜線，確定之前不提醒、不響鈴；編輯畫面可以一次排好幾個候選時間。"
                    + "關閉後，這些行程和一般行程一樣。", true);

    static final Item TITLE_RULES = add("titleRules", GROUP_DISPLAY, "標題規則",
            "標題裡有「大夜」「小明」這類字時，自動換顏色或加圖示。側邊欄 → 標題規則 可以修改。", true);

    static final Item UNDO_DELETE = add("undoDelete", GROUP_ACTIONS, "刪除後可以復原",
            "刪除後畫面下方會有幾秒鐘的「復原」按鈕，時間到才真的刪除。", true);
    static final Item JOIN_MEETING = add("joinMeeting", GROUP_ACTIONS, "「加入會議」按鈕",
            "地點或說明裡有 Google Meet、Zoom、Teams 等連結時出現。", true);
    static final Item DELAY_REST = add("delayRest", GROUP_ACTIONS, "「後面全部延後」按鈕",
            "編輯行程時，把這筆和當天後面的行程一起往後移。", true);

    static final Item VOICE = add("voice", GROUP_ACTIONS, "主畫面的麥克風按鈕",
            "用說的新增、修改、刪除、查詢行程。關閉後，長按 App 圖示和下拉快速設定的「語音行程」還是可以用。", true);
    static final Item REPEAT = add("repeat", GROUP_ACTIONS, "「重複」按鈕",
            "新增行程時可以設定每天、每週、每月或每年重複，也能順延假日。", true);
    static final Item TEMPLATE_CHIPS = add("templateChips", GROUP_ACTIONS, "新增行程時顯示範本",
            "白班、小夜、大夜、OFF 等按一下就填好。側邊欄 → 排班·範本 可以修改。", true);
    static final Item RECENT = add("recentEdits", GROUP_ACTIONS, "搜尋視窗先列最近改過的 10 筆",
            "還沒輸入關鍵字時，顯示你最近新增或修改的行程。", true);
    static final Item WARN_OVERLAP = add("warnOverlap", GROUP_ACTIONS, "撞期先警告",
            "儲存時，如果同一時間已經有行程，會先問你。", true);
    static final Item WARN_SAME_PLACE = add("warnSamePlace", GROUP_ACTIONS, "同一天用同一個地點也警告",
            "適合攝影棚、教室、場地；時間沒有重疊也會提醒。", false);

    static final Item NOTION_LINKS = add("notionLinks", GROUP_NOTION, "Notion 關聯欄位",
            "行程資料庫連到客戶、學生、案子等資料庫的欄位，可以直接在行程裡看和選。看不到的話，"
                    + "請到 Notion 打開那個資料庫 → ⋯ → 連線，加入你給這個 App 用的整合。", true);
    static final Item TRAVEL_NOTION = add("travelNotion", GROUP_NOTION, "用 Notion 的「路程」欄位當車程時間",
            "名稱有「路程」或「車程」的數字欄位，當成分鐘。在 App 改了也會寫回去。", true);
    static final Item FILES_TO_NOTION = add("filesToNotion", GROUP_NOTION, "照片檔案也放進 Notion 頁面",
            "加到 Notion 行程的附件會出現在頁面最下面。關閉後只存在手機裡。", true);

    static final Item PHONE = add("phoneButton", GROUP_ACTIONS, "電話按鈕",
            "標題、地點、說明或 Notion 客戶裡有電話時，點一下就撥號。", true);
    static final Item MESSAGE = add("messageButton", GROUP_ACTIONS, "「傳訊息」按鈕",
            "用範本寫好「明天見」「快到了」，再用簡訊或 LINE 傳。", true);
    static final Item HISTORY = add("historyButton", GROUP_ACTIONS, "「歷次紀錄」按鈕",
            "列出同一個地點、同一位客人或同樣標題的過去行程。", true);
    static final Item FILES = add("files", GROUP_ACTIONS, "照片和檔案",
            "行程裡可以拍照、加照片、PDF 和錄音檔。", true);
    static final Item ROUTE = add("route", GROUP_ACTIONS, "側邊欄的「今日路線」",
            "把當天的地址排成一條路線，一站一站導航。", true);

    static final Item FREE_TIME = add("freeTime", GROUP_ACTIONS, "側邊欄的「找空檔」",
            "列出這幾天可以約的時間，複製或傳給對方，也能和對方的空檔比對。", true);
    static final Item STATS = add("stats", GROUP_ACTIONS, "側邊欄的「統計」",
            "加總時數、次數和金額，可以填時薪和每月工時上限。關閉後，工時快滿的通知也會停。", true);
    static final Item IMPORT_EXPORT = add("importExport", GROUP_ACTIONS, "側邊欄的「匯入·匯出」",
            "讀寫 .ics 行事曆檔和 .csv 試算表。", true);

    static final Item TRAVEL = add("travel", GROUP_REMIND, "車程時間",
            "行程的地點下面可以選怎麼去。行事曆會在行程前面畫出車程（斜線塊），出發前提醒你。", true);
    static final Item TRAVEL_LIVE = add("travelLive", GROUP_REMIND, "出門前再看一次路況",
            "車程是自動查的行程，提醒前 45 分和 20 分各查一次，塞車就提早通知。要先在「同步更新」貼上 Google 地圖金鑰。", true);
    static final Item FIRST_EVENT = add("firstEvent", GROUP_REMIND, "每天第一個行程前固定提醒",
            "不用一筆一筆設定。提前多久可以在上面選。", false);
    static final Item IMPORTANT = add("important", GROUP_REMIND, "「重要行程」選項",
            "通知要按「知道了」才會消失，沒按的話每天早上 9 點再提醒。", true);
    static final Item REMIND_UNCHECKED = add("remindUnchecked", GROUP_REMIND, "取消勾選的日曆照樣提醒",
            "側邊欄取消勾選只是不顯示。關閉後，那些日曆的提醒也會停。", true);

    private Features() {
    }

    private static Item add(String key, String group, String title, String note, boolean on) {
        Item item = new Item(key, group, title, note, on);
        ALL.add(item);
        return item;
    }

    static List<Item> all() {
        return Collections.unmodifiableList(ALL);
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean on(Context context, Item item) {
        return sp(context).getBoolean(item.key, item.on);
    }

    static void set(Context context, Item item, boolean on) {
        sp(context).edit().putBoolean(item.key, on).apply();
    }

    static void resetAll(Context context) {
        sp(context).edit().clear().apply();
    }

    /** A tap on an empty slot starts the new event at a multiple of this many minutes. */
    static int slotMinutes(Context context) {
        return sp(context).getInt(KEY_SLOT_MINUTES, 30);
    }

    static void setSlotMinutes(Context context, int minutes) {
        sp(context).edit().putInt(KEY_SLOT_MINUTES, minutes).apply();
    }

    static int firstEventMinutes(Context context) {
        return sp(context).getInt(KEY_FIRST_EVENT_MINUTES, 60);
    }

    static void setFirstEventMinutes(Context context, int minutes) {
        sp(context).edit().putInt(KEY_FIRST_EVENT_MINUTES, minutes).apply();
    }
}
