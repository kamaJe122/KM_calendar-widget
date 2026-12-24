package io.github.kamaje122.calwidget;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ReplacementSpan;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * The stage (To-do / In progress / Complete) that a Notion status option belongs to, and the icon
 * drawn in front of an event's title for it: dashed circle, clock, or check mark.
 */
final class StatusStage {
    static final int NONE = 0;
    static final int TODO = 1;
    static final int IN_PROGRESS = 2;
    static final int COMPLETE = 3;

    private static final int DASHES = 8;

    private StatusStage() {
    }

    // ---- Which stage does a status option belong to? ----

    /** Reads option name -> stage from a data source's {@code properties}. Empty when it has no status column. */
    static Map<String, Integer> parse(JSONObject properties) {
        Map<String, Integer> out = new HashMap<>();
        if (properties == null) return out;
        Iterator<String> keys = properties.keys();
        while (keys.hasNext()) {
            JSONObject prop = properties.optJSONObject(keys.next());
            JSONObject status = prop != null && "status".equals(prop.optString("type"))
                    ? prop.optJSONObject("status") : null;
            JSONArray options = status != null ? status.optJSONArray("options") : null;
            JSONArray groups = status != null ? status.optJSONArray("groups") : null;
            if (options == null || groups == null) continue;
            Map<String, String> nameById = new HashMap<>();
            for (int i = 0; i < options.length(); i++) {
                JSONObject o = options.optJSONObject(i);
                if (o != null) nameById.put(o.optString("id"), o.optString("name"));
            }
            for (int g = 0; g < groups.length(); g++) {
                JSONObject group = groups.optJSONObject(g);
                JSONArray ids = group != null ? group.optJSONArray("option_ids") : null;
                if (ids == null) continue;
                int stage = stageOfGroup(group.optString("name"), g);
                for (int i = 0; i < ids.length(); i++) {
                    String name = nameById.get(ids.optString(i));
                    if (!TextUtils.isEmpty(name)) out.putIfAbsent(name, stage);
                }
            }
        }
        return out;
    }

    /** Notion always has these three groups in this order; the position is only used for unknown names. */
    private static int stageOfGroup(String name, int index) {
        switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "to-do":
            case "to do":
                return TODO;
            case "in progress":
                return IN_PROGRESS;
            case "complete":
                return COMPLETE;
            default:
                return index < 3 ? index + 1 : NONE;
        }
    }

    // ---- Icon ----

    /** Width taken by the icon and the gap after it. */
    static float width(int stage, Paint textPaint) {
        return stage == NONE ? 0f : textPaint.getTextSize() * 1.22f;
    }

    /**
     * Draws the icon in the text's own color, vertically centered on {@code centerY}.
     *
     * @return how far the title has to move to the right (0 when there is no icon)
     */
    static float draw(Canvas canvas, int stage, float left, float centerY, Paint textPaint) {
        if (stage == NONE) return 0f;
        float size = textPaint.getTextSize();
        float cx = left + size * 0.5f;
        float r = size * 0.41f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(size * 0.11f);
        p.setColor(textPaint.getColor());
        if (stage == TODO) {
            float step = 360f / DASHES;
            for (int i = 0; i < DASHES; i++) {
                canvas.drawArc(cx - r, centerY - r, cx + r, centerY + r,
                        i * step - 90f - step * 0.29f, step * 0.58f, false, p);
            }
        } else {
            canvas.drawCircle(cx, centerY, r, p);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            Path path = new Path();
            if (stage == IN_PROGRESS) {
                path.moveTo(cx, centerY - r * 0.55f);
                path.lineTo(cx, centerY);
                path.lineTo(cx + r * 0.42f, centerY + r * 0.24f);
            } else {
                path.moveTo(cx - r * 0.44f, centerY + r * 0.04f);
                path.lineTo(cx - r * 0.1f, centerY + r * 0.38f);
                path.lineTo(cx + r * 0.48f, centerY - r * 0.3f);
            }
            canvas.drawPath(path, p);
        }
        return width(stage, textPaint);
    }

    /** The text with the icon in front, for text views and multi-line layouts. */
    static CharSequence prefix(CharSequence text, int stage) {
        if (stage == NONE) return text;
        SpannableString s = new SpannableString("\u00A0" + text);
        s.setSpan(new IconSpan(stage), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** Vector version for home screen widget rows; 0 when there is no icon. */
    static int drawableRes(int stage) {
        switch (stage) {
            case TODO:
                return R.drawable.ic_status_todo;
            case IN_PROGRESS:
                return R.drawable.ic_status_progress;
            case COMPLETE:
                return R.drawable.ic_status_complete;
            default:
                return 0;
        }
    }

    private static final class IconSpan extends ReplacementSpan {
        private final int stage;

        IconSpan(int stage) {
            this.stage = stage;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) paint.getFontMetricsInt(fm);
            return Math.round(width(stage, paint));
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            Paint.FontMetrics fm = paint.getFontMetrics();
            StatusStage.draw(canvas, stage, x, y + (fm.ascent + fm.descent) * 0.5f, paint);
        }
    }
}
