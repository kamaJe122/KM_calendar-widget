package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Colors and icons shown for titles that contain a certain word, such as a class, a subject or a family member.
 * They only change how this app draws an event; nothing is written to Google or Notion.
 */
final class TitleRules {

    static final class Rule {
        String word = "";
        /** 0 = leave the color alone. */
        int color;
        String icon = "";

        Rule() {
        }

        Rule(String word, int color, String icon) {
            this.word = word;
            this.color = color;
            this.icon = icon;
        }

        boolean fits(String lowerTitle) {
            return !word.isEmpty() && lowerTitle.contains(word.toLowerCase(Locale.ROOT));
        }
    }

    private static final String PREFS = "km_title_rules";
    private static final String KEY = "list";
    static final int MAX_AUTO = 11;

    private TitleRules() {
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static List<Rule> load(Context context) {
        List<Rule> out = new ArrayList<>();
        String saved = sp(context).getString(KEY, null);
        if (saved == null) {
            out.add(new Rule("大夜", 0xFF3F51B5, ""));
            return out;
        }
        try {
            JSONArray a = new JSONArray(saved);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Rule(o.optString("word"), o.optInt("color"), o.optString("icon")));
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    static void save(Context context, List<Rule> rules) {
        JSONArray a = new JSONArray();
        try {
            for (Rule r : rules) {
                a.put(new JSONObject().put("word", r.word).put("color", r.color).put("icon", r.icon));
            }
        } catch (JSONException ignored) {
        }
        sp(context).edit().putString(KEY, a.toString()).apply();
    }

    private static List<Rule> active(Context context) {
        return Features.on(context, Features.TITLE_RULES) ? load(context) : Collections.<Rule>emptyList();
    }

    static void apply(Context context, List<CalendarEvent> events) {
        List<Rule> rules = active(context);
        if (rules.isEmpty()) return;
        for (CalendarEvent ev : events) {
            Rule look = look(rules, ev.title);
            ev.badge = look.icon;
            // A color the user gave to the event itself always wins.
            if (look.color != 0 && !ev.hasOwnColor()) {
                if (ev.calendarColor == 0) ev.calendarColor = ev.color;
                ev.color = look.color;
                ev.ruledColor = true;
            }
        }
    }

    static void applyToWidget(Context context, List<CalendarWidgetProvider.Event> events) {
        List<Rule> rules = active(context);
        if (rules.isEmpty()) return;
        for (CalendarWidgetProvider.Event ev : events) {
            Rule look = look(rules, ev.title);
            ev.badge = look.icon;
            boolean own = ev.calendarColor != 0 && (ev.calendarColor | 0xFF000000) != (ev.color | 0xFF000000);
            if (look.color != 0 && !own) {
                if (ev.calendarColor == 0) ev.calendarColor = ev.color;
                ev.color = look.color;
                ev.ruledColor = true;
            }
        }
    }

    /** The first color and the first icon among the rules that fit; the two may come from different rules. */
    static Rule look(List<Rule> rules, String title) {
        Rule out = new Rule();
        String lower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        for (Rule r : rules) {
            if (!r.fits(lower)) continue;
            if (out.color == 0) out.color = r.color;
            if (out.icon.isEmpty()) out.icon = r.icon;
        }
        if (!out.icon.isEmpty() && lower.startsWith(out.icon)) out.icon = "";
        return out;
    }

    static String iconFor(Context context, String title) {
        return look(active(context), title).icon;
    }

    static String shown(String badge, String title) {
        return badge == null || badge.isEmpty() ? title : badge + " " + title;
    }

    /** One new rule for every title that comes back at least three times and has no color yet. */
    static List<Rule> suggest(List<CalendarEvent> events, List<Rule> have, List<Integer> colors) {
        Map<String, Integer> count = new HashMap<>();
        for (CalendarEvent ev : events) {
            String t = ev.title.trim();
            if (t.isEmpty() || ev.hasOwnColor() && !ev.ruledColor || look(have, t).color != 0) continue;
            count.merge(t, 1, Integer::sum);
        }
        List<String> titles = new ArrayList<>(count.keySet());
        titles.removeIf(t -> count.get(t) < 3);
        titles.sort((a, b) -> count.get(a).equals(count.get(b)) ? a.compareTo(b) : count.get(b) - count.get(a));
        List<Integer> free = new ArrayList<>(colors);
        for (Rule r : have) free.remove(Integer.valueOf(r.color));
        List<Rule> out = new ArrayList<>();
        for (String t : titles) {
            if (free.isEmpty() || out.size() >= MAX_AUTO) break;
            out.add(new Rule(t, free.remove(0), ""));
        }
        return out;
    }
}
