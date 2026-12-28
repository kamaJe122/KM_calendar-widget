package io.github.kamaje122.calwidget;

import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Says what tells apart the Notion lists of one database that have the same name. */
final class SameNameLists {

    private static final int SHOWN = 2;
    private static final Pattern CONDITION = Pattern.compile("^「(.+?)」\\s*(.*)$");
    private static final Pattern ANY_OF = Pattern.compile("^符合任一：（(.*)）$");

    private SameNameLists() {
    }

    /** By the key of the list; lists whose name is the only one of its kind are left out. */
    static Map<String, String> differences(List<NotionManager.NotionSource> sources) {
        Map<String, List<NotionManager.NotionSource>> byName = new LinkedHashMap<>();
        for (NotionManager.NotionSource s : sources) {
            if (s.isDateColumnSource() || s.hasNoDateColumn() || TextUtils.isEmpty(s.displayName)) continue;
            byName.computeIfAbsent(s.databaseGroupKey() + "\n" + s.displayName.trim(), k -> new ArrayList<>()).add(s);
        }
        Map<String, String> out = new HashMap<>();
        for (List<NotionManager.NotionSource> twins : byName.values()) {
            if (twins.size() > 1) describe(twins, out);
        }
        return out;
    }

    private static void describe(List<NotionManager.NotionSource> twins, Map<String, String> out) {
        List<Set<String>> all = new ArrayList<>();
        for (NotionManager.NotionSource s : twins) all.add(conditions(s));
        Set<String> common = new LinkedHashSet<>(all.get(0));
        for (Set<String> c : all) common.retainAll(c);

        for (int i = 0; i < twins.size(); i++) {
            NotionManager.NotionSource s = twins.get(i);
            Set<String> others = new LinkedHashSet<>();
            for (int j = 0; j < twins.size(); j++) {
                if (j != i) others.addAll(all.get(j));
            }
            others.removeAll(common);
            List<String> own = new ArrayList<>(all.get(i));
            own.removeAll(common);
            String text;
            if (!own.isEmpty()) {
                // First what the other list says something else about, such as the same checkbox.
                Set<String> contested = columns(others);
                own.sort((a, b) -> Boolean.compare(contested.contains(column(b)), contested.contains(column(a))));
                text = "只收" + join(own) + "的行程";
            } else if (all.get(i).isEmpty() && !others.isEmpty()) {
                text = "沒有篩選，全部都收";
            } else if (!others.isEmpty()) {
                List<String> free = new ArrayList<>(columns(others));
                text = free.isEmpty() ? "收得比同名的清單多"
                        : "不管「" + TextUtils.join("」「", free.subList(0, Math.min(SHOWN, free.size()))) + "」，都會收";
            } else {
                text = withoutFilterDifference(twins, s);
            }
            out.put(s.sourceKey, text);
        }
    }

    private static String withoutFilterDifference(
            List<NotionManager.NotionSource> twins, NotionManager.NotionSource s) {
        for (NotionManager.NotionSource other : twins) {
            if (!TextUtils.equals(other.datePropId, s.datePropId)) return "日期看「" + s.datePropName + "」";
        }
        for (NotionManager.NotionSource other : twins) {
            if (!TextUtils.equals(other.viewType, s.viewType)) {
                return "條件和同名的清單一樣，這是" + NotionManager.viewTypeLabelTw(s.viewType);
            }
        }
        return "條件和同名的清單一樣，留一個就好";
    }

    private static Set<String> conditions(NotionManager.NotionSource s) {
        Set<String> out = new LinkedHashSet<>();
        if (TextUtils.isEmpty(s.filterJson)) return out;
        for (String line : s.resolvedFilterDetail().split("\n")) {
            String c = line.startsWith("• ") ? line.substring(2).trim() : line.trim();
            if (!c.isEmpty()) out.add(c);
        }
        return out;
    }

    private static String column(String condition) {
        Matcher any = ANY_OF.matcher(condition);
        Matcher m = CONDITION.matcher(any.matches() ? any.group(1) : condition);
        return m.matches() ? m.group(1) : "";
    }

    private static Set<String> columns(Set<String> conditions) {
        Set<String> out = new LinkedHashSet<>();
        for (String c : conditions) out.add(column(c));
        out.removeAll(Collections.singleton(""));
        return out;
    }

    private static String join(List<String> conditions) {
        List<String> parts = new ArrayList<>();
        for (String c : conditions.subList(0, Math.min(SHOWN, conditions.size()))) parts.add(inWords(c));
        return TextUtils.join("、", parts)
                + (conditions.size() > SHOWN ? "等 " + conditions.size() + " 個條件" : "");
    }

    private static String inWords(String condition) {
        Matcher any = ANY_OF.matcher(condition);
        if (any.matches()) {
            List<String> parts = new ArrayList<>();
            for (String c : any.group(1).split(" 或 ")) parts.add(inWords(c));
            return TextUtils.join("或", parts);
        }
        Matcher m = CONDITION.matcher(condition);
        if (!m.matches()) return "符合 Notion 篩選";
        String column = "「" + m.group(1) + "」";
        switch (m.group(2)) {
            case "等於 已勾選":
            case "不等於 未勾選":
                return "有勾" + column;
            case "等於 未勾選":
            case "不等於 已勾選":
                return "沒勾" + column;
            default:
                return column + m.group(2).replaceFirst("^等於 ", "是").replaceFirst("^不等於 ", "不是");
        }
    }
}
