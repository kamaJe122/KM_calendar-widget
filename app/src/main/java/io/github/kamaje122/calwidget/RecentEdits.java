package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** The last events added or changed in this app, newest first. Kept on this phone only. */
final class RecentEdits {

    static final int MAX = 10;
    private static final String PREFS = "km_recent_edits";
    private static final String KEY = "list";

    static final class Entry {
        String action = "";
        String title = "";
        LocalDate day;
        /** {@link #keyOf} of the event; empty when it is not known. */
        String key = "";
        long at;
    }

    private RecentEdits() {
    }

    static String keyOf(CalendarEvent ev) {
        return ev.isNotion() ? "N:" + ev.notionPageId : "G:" + ev.eventId;
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static synchronized void add(Context context, String action, String title, LocalDate day, String key) {
        try {
            JSONArray out = new JSONArray();
            out.put(new JSONObject().put("action", action).put("title", title == null ? "" : title)
                    .put("day", day.toEpochDay()).put("key", key).put("at", System.currentTimeMillis()));
            for (Entry e : load(context)) {
                boolean same = key.isEmpty() ? e.key.isEmpty() && e.title.equals(title) : e.key.equals(key);
                if (same || out.length() >= MAX) continue;
                out.put(new JSONObject().put("action", e.action).put("title", e.title)
                        .put("day", e.day.toEpochDay()).put("key", e.key).put("at", e.at));
            }
            sp(context).edit().putString(KEY, out.toString()).apply();
        } catch (JSONException ignored) {
        }
    }

    static List<Entry> load(Context context) {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(context).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.action = o.optString("action");
                e.title = o.optString("title");
                e.day = LocalDate.ofEpochDay(o.getLong("day"));
                e.key = o.optString("key");
                e.at = o.optLong("at");
                out.add(e);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }
}
