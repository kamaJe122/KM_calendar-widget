package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Phone numbers written anywhere in an event, and the ways to use them. */
final class Phones {

    private static final String SEP = "[-\\s.]?";
    private static final Pattern NUMBER = Pattern.compile("(?<![\\d+#])(?<!\\d[-.])(?:"
            + "(?:\\+?886" + SEP + "\\(?0?\\)?|0)9\\d{2}" + SEP + "\\d{3}" + SEP + "\\d{3}"          // mobile
            + "|0800" + SEP + "\\d{3}" + SEP + "\\d{3}"                                              // free call
            + "|(?:\\+?886" + SEP + "|\\(?0)(?:37|49|82[6]?|836|89|[2-8])\\)?" + SEP
            + "\\d{3,4}" + SEP + "\\d{3,4}"                                                         // landline
            + "|\\+(?!886)\\d{1,3}(?:[-\\s.]?\\d{2,4}){2,4}"                                         // abroad
            + ")(?![\\d])(?!-\\d)(?:\\s?(?:#|轉|分機|ext\\.?)\\s?(\\d{1,6}))?");

    private Phones() {
    }

    /** Every number in the text, as it is written there, each only once. */
    static List<String> find(CharSequence text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        List<String> seen = new ArrayList<>();
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            String number = m.group().trim();
            String digits = digits(number);
            int count = digits.replaceAll("[^0-9]", "").length();
            if (count < 9 || seen.contains(digits)) continue;
            seen.add(digits);
            out.add(number);
        }
        return out;
    }

    /** What to dial: digits and a leading +; an extension follows after a pause. */
    static String digits(String number) {
        Matcher m = NUMBER.matcher(number);
        String ext = m.matches() && m.group(1) != null ? m.group(1) : "";
        String main = ext.isEmpty() ? number : number.substring(0, m.start(1));
        String d = main.replaceAll("[^0-9+]", "");
        if (d.startsWith("+8860")) d = "+886" + d.substring(5);
        return ext.isEmpty() ? d : d + "," + ext;
    }

    static boolean canText(String number) {
        String d = digits(number);
        return d.startsWith("09") || d.startsWith("+8869") || d.startsWith("8869")
                || d.startsWith("+") && !d.startsWith("+886");
    }

    /** Opens the phone app with the number filled in; the call itself starts only when the user taps there. */
    static void dial(Activity activity, String number) {
        start(activity, new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", digits(number), null)),
                "找不到可以撥號的 App");
    }

    /** Opens the messages app with the text filled in; nothing is sent by itself. */
    static void text(Activity activity, String number, String message) {
        start(activity, new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", digits(number), null))
                .putExtra("sms_body", message), "找不到可以傳簡訊的 App");
    }

    static void start(Activity activity, Intent intent, String missing) {
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, missing, Toast.LENGTH_SHORT).show();
        }
    }
}
