package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.util.Locale;

/** Finds the video-call link of an event, for the 「加入會議」 button. */
final class MeetingLinks {

    private static final String PREFS = "km_meeting_links";

    private MeetingLinks() {
    }

    /** The first link in these texts that opens a video call, or "". */
    static String find(String... texts) {
        for (String text : texts) {
            for (String url : EventLinks.urls(text)) {
                if (!serviceOf(url).isEmpty()) return url;
            }
        }
        return "";
    }

    static String of(Context context, CalendarEvent ev) {
        String inText = find(ev.location, ev.mapTarget, ev.description);
        return inText.isEmpty() && ev.eventId >= 0L ? remembered(context, ev.eventId) : inText;
    }

    static String serviceOf(String url) {
        Uri uri = Uri.parse(url);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (host.equals("meet.google.com") && path.length() > 1) return "Google Meet";
        if (host.matches("(.+\\.)?zoom\\.(us|com)") && path.matches("/(j|my|w|s|wc)/.+")) return "Zoom";
        if (host.matches("teams\\.(microsoft|live)\\.com") && path.matches("/(l/meetup-join|meet)/.+")) return "Teams";
        if (host.matches(".+\\.webex\\.com") && path.length() > 1) return "Webex";
        if (host.equals("meeting.line.me")) return "LINE 視訊會議";
        if (host.equals("meet.jit.si") && path.length() > 1) return "Jitsi";
        if (host.equals("whereby.com") && path.length() > 1) return "Whereby";
        if (host.matches("meet\\.goto\\.com|(.+\\.)?gotomeet(ing)?\\.(com|me)")) return "GoTo";
        return "";
    }

    /** Google keeps the Meet link apart from the location and description, so it arrives separately. */
    static void remember(Context context, long eventId, String url) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = String.valueOf(eventId);
        if (sp.getString(key, "").equals(url)) return;
        if (url.isEmpty()) sp.edit().remove(key).apply();
        else sp.edit().putString(key, url).apply();
    }

    static String remembered(Context context, long eventId) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(String.valueOf(eventId), "");
    }
}
