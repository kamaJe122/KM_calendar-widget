package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.text.Editable;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.Toast;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Makes web addresses inside the event editor's text fields open with a single tap. */
final class EventLinks {

    // ASCII only, so Chinese text or punctuation typed right after an address is not swallowed.
    private static final Pattern URL = Pattern.compile(
            "(?i)(?<![a-z0-9@._/-])(?:https?://|www\\.)[a-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+");

    private static final class LinkStyle extends CharacterStyle implements UpdateAppearance {
        final String url;
        private final int color;

        LinkStyle(String url, int color) {
            this.url = url;
            this.color = color;
        }

        @Override
        public void updateDrawState(TextPaint tp) {
            tp.setColor(color);
            tp.setUnderlineText(true);
        }
    }

    private EventLinks() {
    }

    /** Length of the address that starts at {@code start}, without trailing sentence punctuation. */
    private static int trimmedEnd(CharSequence s, int start, int end) {
        while (end > start) {
            char c = s.charAt(end - 1);
            boolean unmatchedParen = c == ')' && s.toString().substring(start, end).indexOf('(') < 0;
            if (".,;:!?'".indexOf(c) < 0 && !unmatchedParen) break;
            end--;
        }
        return end;
    }

    private static String toOpenableUrl(String raw) {
        String url = raw.replace("&amp;", "&"); // Google stores rich descriptions as HTML
        return url.regionMatches(true, 0, "www.", 0, 4) ? "https://" + url : url;
    }

    /** First web address in the text, or "" when there is none. */
    static String firstUrl(CharSequence text) {
        if (text == null) return "";
        Matcher m = URL.matcher(text);
        return m.find()
                ? toOpenableUrl(text.subSequence(m.start(), trimmedEnd(text, m.start(), m.end())).toString()) : "";
    }

    static java.util.List<String> urls(CharSequence text) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null) return out;
        Matcher m = URL.matcher(text);
        while (m.find()) {
            out.add(toOpenableUrl(text.subSequence(m.start(), trimmedEnd(text, m.start(), m.end())).toString()));
        }
        return out;
    }

    static String withoutUrls(String text) {
        return URL.matcher(text).replaceAll("").replaceAll("\\s+", " ").trim();
    }

    static void open(Activity activity, String url) {
        // Normalised so "HTTPS://…" typed by hand still matches the browser.
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, "找不到可以開啟這個連結的 App", Toast.LENGTH_SHORT).show();
        }
    }

    /** Tap an address to open it; tapping anywhere else keeps editing the text as usual. */
    static void attach(Activity activity, EditText field, int linkColor) {
        style(field.getText(), linkColor);
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                style(s, linkColor);
            }
        });
        final float slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        final float[] down = new float[2];
        final String[] pressed = {""};
        field.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = e.getX();
                    down[1] = e.getY();
                    pressed[0] = urlAt(field, e.getX(), e.getY());
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(e.getX() - down[0], e.getY() - down[1]) > slop) pressed[0] = "";
                    return false;
                case MotionEvent.ACTION_UP:
                    String url = pressed[0];
                    pressed[0] = "";
                    boolean longPress = e.getEventTime() - e.getDownTime() >= ViewConfiguration.getLongPressTimeout();
                    if (url.isEmpty() || longPress) return false;
                    // End the field's own gesture without moving the cursor or raising the keyboard.
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    field.onTouchEvent(cancel);
                    cancel.recycle();
                    open(activity, url);
                    return true;
                default:
                    pressed[0] = "";
                    return false;
            }
        });
    }

    private static void style(Editable s, int color) {
        for (LinkStyle old : s.getSpans(0, s.length(), LinkStyle.class)) s.removeSpan(old);
        Matcher m = URL.matcher(s);
        while (m.find()) {
            int end = trimmedEnd(s, m.start(), m.end());
            s.setSpan(new LinkStyle(toOpenableUrl(s.subSequence(m.start(), end).toString()), color),
                    m.start(), end, Editable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static String urlAt(EditText field, float x, float y) {
        Layout layout = field.getLayout();
        if (layout == null) return "";
        float lx = x - field.getTotalPaddingLeft() + field.getScrollX();
        float ly = y - field.getTotalPaddingTop() + field.getScrollY();
        if (ly < 0 || ly > layout.getHeight()) return "";
        int line = layout.getLineForVertical((int) ly);
        if (lx < layout.getLineLeft(line) || lx > layout.getLineRight(line)) return "";
        int offset = layout.getOffsetForHorizontal(line, lx);
        LinkStyle[] hit = field.getText().getSpans(offset, offset, LinkStyle.class);
        return hit.length > 0 ? hit[0].url : "";
    }
}
