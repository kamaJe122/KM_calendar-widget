package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shifts and other events that are entered again and again. Kept on this phone only. */
final class EventTemplates {

    static final class Template {
        /** On the button, and the title of the event unless {@link #title} is set. */
        String name = "";
        String title = "";
        String location = "";
        boolean allDay;
        /** Minutes after midnight; an end at or before the start is on the next day. */
        int start = 9 * 60;
        int end = 18 * 60;
        /** More than 0: one event for every this many minutes, numbered 1, 2, 3 … */
        int slot;
        /** 0 = the calendar's own color. */
        int color;
        List<Integer> reminders = new ArrayList<>();
        /** Minutes before the start; negative = no alarm. */
        int alarmLead = -1;

        String eventTitle() {
            return title.isEmpty() ? name : title;
        }

        int length() {
            int d = end - start;
            return d > 0 ? d : d + 1440;
        }

        String times() {
            if (allDay) return "全天";
            String s = hm(start) + "–" + (end % 1440 == 0 ? "24:00" : hm(end));
            return slot > 0 ? s + " · 每 " + slot + " 分一筆，共 " + length() / slot + " 筆" : s;
        }

        /** What a tap on one day creates. */
        List<EventWriter.Draft> on(LocalDate day) {
            List<EventWriter.Draft> out = new ArrayList<>();
            int pieces = allDay || slot <= 0 ? 1 : Math.max(1, length() / slot);
            for (int i = 0; i < pieces; i++) {
                EventWriter.Draft d = new EventWriter.Draft();
                d.title = pieces == 1 ? eventTitle() : eventTitle() + " " + (i + 1) + " 號";
                d.location = location;
                d.allDay = allDay;
                d.start = day.atStartOfDay().plusMinutes(allDay ? 0 : start + (long) i * slot);
                d.end = allDay ? d.start : d.start.plusMinutes(pieces == 1 ? length() : slot);
                d.color = color;
                d.reminders.addAll(reminders);
                // One alarm before the whole session, not one per piece.
                d.alarmLead = i == 0 && !allDay ? alarmLead : -1;
                out.add(d);
            }
            return out;
        }
    }

    private static final String PREFS = "km_templates";
    private static final String KEY = "list";

    private EventTemplates() {
    }

    static String hm(int minutes) {
        int m = Math.floorMod(minutes, 1440);
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static List<Template> load(Context context) {
        List<Template> out = new ArrayList<>();
        String saved = sp(context).getString(KEY, null);
        if (saved == null) return defaults();
        try {
            JSONArray a = new JSONArray(saved);
            for (int i = 0; i < a.length(); i++) out.add(fromJson(a.getJSONObject(i)));
        } catch (JSONException e) {
            return defaults();
        }
        return out;
    }

    static void save(Context context, List<Template> list) {
        JSONArray a = new JSONArray();
        try {
            for (Template t : list) a.put(toJson(t));
        } catch (JSONException e) {
            return;
        }
        sp(context).edit().putString(KEY, a.toString()).apply();
    }

    static void reset(Context context) {
        sp(context).edit().clear().apply();
    }

    private static List<Template> defaults() {
        List<Template> out = new ArrayList<>();
        out.add(make("白班", 8 * 60, 16 * 60, 0xFFF6BF26));
        out.add(make("小夜", 16 * 60, 24 * 60, 0xFFF4511E));
        out.add(make("大夜", 0, 8 * 60, 0xFF3F51B5));
        Template off = make("OFF", 0, 0, 0xFF33B679);
        off.allDay = true;
        out.add(off);
        out.add(make("早班", 7 * 60, 15 * 60, 0xFF039BE5));
        out.add(make("晚班", 14 * 60, 22 * 60, 0xFF8E24AA));
        Template clinic = make("門診", 9 * 60, 12 * 60, 0);
        clinic.slot = 10;
        out.add(clinic);
        return out;
    }

    private static Template make(String name, int start, int end, int color) {
        Template t = new Template();
        t.name = name;
        t.start = start;
        t.end = end;
        t.color = color;
        return t;
    }

    private static JSONObject toJson(Template t) throws JSONException {
        return new JSONObject().put("name", t.name).put("title", t.title).put("location", t.location)
                .put("allDay", t.allDay).put("start", t.start).put("end", t.end).put("slot", t.slot)
                .put("color", t.color).put("reminders", new JSONArray(t.reminders)).put("alarmLead", t.alarmLead);
    }

    private static Template fromJson(JSONObject o) throws JSONException {
        Template t = make(o.optString("name"), o.optInt("start"), o.optInt("end"), o.optInt("color"));
        t.title = o.optString("title");
        t.location = o.optString("location");
        t.allDay = o.optBoolean("allDay");
        t.slot = o.optInt("slot");
        t.alarmLead = o.optInt("alarmLead", -1);
        JSONArray r = o.optJSONArray("reminders");
        for (int i = 0; r != null && i < r.length(); i++) t.reminders.add(r.getInt(i));
        return t;
    }
}
