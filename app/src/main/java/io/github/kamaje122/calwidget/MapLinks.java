package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Opens an event's address in Google Maps, whether it is a place name, a street address or a map link. */
final class MapLinks {

    private static final String MAPS_APP = "com.google.android.apps.maps";

    private static final Pattern PLACE_PATH =
            Pattern.compile("^/maps/(?:search/|place/)?(?!(?:search|place|dir|d|embed)(?:/|$))([^/@]+)");

    private MapLinks() {
    }

    static void open(Activity activity, String address) {
        open(activity, address, 0);
    }

    /** `flags` are added to the intent that starts Google Maps or the browser. */
    static void open(Activity activity, String address, int flags) {
        String text = clean(address);
        if (text.isEmpty()) return;
        String url = linkIn(text);
        // A link to one particular place is more exact than searching for its name.
        String query = url.isEmpty() ? text : url.contains("/maps/place/") ? "" : placeIn(url);
        if (!query.isEmpty()) {
            String q = Uri.encode(query.replaceAll("\\s+", " "), ",");
            Intent geo = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + q)).addFlags(flags);
            if (start(activity, new Intent(geo).setPackage(MAPS_APP)) || start(activity, geo)) return;
            url = "https://www.google.com/maps/search/?api=1&query=" + q;
        }
        Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(flags);
        if (isGoogleMaps(Uri.parse(url)) && start(activity, new Intent(web).setPackage(MAPS_APP))) return;
        if (!start(activity, web)) {
            Toast.makeText(activity, "找不到可以開啟地圖的 App", Toast.LENGTH_SHORT).show();
        }
    }

    private static boolean start(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    /** False for an address that is a link to something other than a map, such as a video call. */
    static boolean opensMap(String address) {
        String url = linkIn(clean(address));
        return url.isEmpty() || isGoogleMaps(Uri.parse(url));
    }

    /** What a list row shows for this address: the place, never a bare web address. */
    static String label(String address) {
        String text = clean(address);
        String url = linkIn(text);
        return url.isEmpty() ? text : url.equals(text) ? placeIn(url) : EventLinks.withoutUrls(text);
    }

    /** Also repairs a link pasted with a space after "https://". */
    private static String clean(String address) {
        return address == null ? "" : address.trim().replaceFirst("(?i)^(https?://)\\s+", "$1");
    }

    /** The link in the text, or "". A link that is the whole text may hold unescaped Chinese. */
    private static String linkIn(String text) {
        if (text.matches("(?i)https?://\\S+")) return text;
        return EventLinks.firstUrl(text);
    }

    /** The place named in a Google Maps link, or "" when it names none or is another kind of link. */
    private static String placeIn(String url) {
        Uri uri = Uri.parse(url);
        if (!isGoogleMaps(uri)) return "";
        for (String key : new String[]{"query", "q"}) {
            String value = uri.getQueryParameter(key);
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        Matcher m = PLACE_PATH.matcher(uri.getPath() == null ? "" : uri.getPath());
        return m.find() ? m.group(1).replace('+', ' ').trim() : "";
    }

    private static boolean isGoogleMaps(Uri uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();
        return host.equals("maps.app.goo.gl") || host.startsWith("maps.google.")
                || (host.equals("goo.gl") || host.matches("(www\\.)?google\\.[a-z.]+")) && path.startsWith("/maps");
    }
}
