package io.github.kamaje122.calwidget;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Says, before a copy is saved, what goes along besides the fields of the editor and what cannot. */
final class CopySummary {

    private CopySummary() {
    }

    /**
     * @param sameDatabase the copy goes into the Notion database it comes from
     * @param schema       with the page of the original, once that was read; may be null
     * @param linksShown   the editor has a row for relation columns
     */
    static String of(EventCopy copyOf, boolean toNotion, boolean sameDatabase,
                     NotionManager.NotionEditableSchema schema, boolean linksShown, String travelProp) {
        String own = copyOf.describe();
        List<String> out = new ArrayList<>();
        if (copyOf.pageId.isEmpty()) {
            if (!toNotion) return own;
            if (copyOf.files > 0) out.add("照片與檔案 " + copyOf.files + " 個");
            if (!copyOf.guests.isEmpty() || !copyOf.meetingLink.isEmpty()) {
                out.add("（Notion 沒有地方放來賓與會議連結，這些帶不過去）");
            }
            return String.join("\n", out);
        }
        if (!toNotion) {
            if (!own.isEmpty()) out.add(own);
            out.add("（日曆沒有地方放 Notion 的其他欄位與內文，這些帶不過去）");
            return String.join("\n", out);
        }
        JSONObject props = !sameDatabase || schema == null || schema.page == null ? null
                : schema.page.optJSONObject("properties");
        if (props != null) {
            Set<String> shown = new HashSet<>(Arrays.asList(schema.titlePropName, schema.datePropName,
                    schema.endDatePropName, schema.statusPropName, schema.notePropName, travelProp));
            if (schema.address != null && schema.address.isWritable()) shown.add(schema.address.prop);
            if (schema.amount != null && schema.amount.isWritable()) shown.add(schema.amount.prop);
            String more = NotionPageCopy.describe(props, shown, linksShown);
            if (!more.isEmpty()) out.add(more);
        }
        out.add("頁面內文、圖示與封面");
        if (!own.isEmpty()) out.add(own);
        if (!sameDatabase) out.add("（另一個資料庫沒有同樣的欄位，其他欄位帶不過去）");
        return String.join("\n", out);
    }
}
