package io.github.kamaje122.calwidget;

import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.util.Iterator;
import java.util.Locale;

/** The column of a Notion database that holds how much money an event costs or brings in. */
final class NotionAmount {

    private static final String[] NAMES = {
            "金額", "價格", "價錢", "費用", "報價", "酬勞", "鐘點費", "台幣", "amount", "price"};

    final String prop;
    /** A formula or a rollup is worked out by Notion, so only "number" can be written. */
    final String type;
    /** NaN when the page has none, or was not read. */
    double value = Double.NaN;

    private NotionAmount(String prop, String type) {
        this.prop = prop;
        this.type = type;
    }

    boolean isWritable() {
        return "number".equals(type);
    }

    /**
     * Picks one column of a database schema; null when none looks like money. A column with exactly such a name
     * comes first, then one that Notion shows as a currency, then one that only has the word in its name:
     * next to the amount itself there are often columns such as "amount per term".
     */
    static NotionAmount find(JSONObject schema) {
        NotionAmount best = null;
        int bestScore = 0;
        for (Iterator<String> it = schema == null ? java.util.Collections.<String>emptyIterator() : schema.keys();
                it.hasNext(); ) {
            String k = it.next();
            JSONObject p = schema.optJSONObject(k);
            String type = p == null ? "" : p.optString("type");
            boolean number = "number".equals(type);
            if (!number && !"formula".equals(type) && !"rollup".equals(type)) continue;
            int word = word(k);
            int score = (word < 0 ? 0 : k.trim().equalsIgnoreCase(NAMES[word]) ? 4000 : 1000 - word)
                    + (number && isCurrency(p.optJSONObject("number")) ? 2000 : 0);
            // Among equals, one that can be edited.
            if (score > 0) score += number ? 100 : 0;
            if (score > bestScore || score == bestScore && best != null && k.compareTo(best.prop) < 0) {
                best = new NotionAmount(k, type);
                bestScore = score;
            }
        }
        return best;
    }

    /** The same column with the value it has on a page. */
    NotionAmount on(JSONObject pageProps) {
        NotionAmount a = new NotionAmount(prop, type);
        JSONObject p = pageProps.optJSONObject(prop);
        String v = p == null ? "" : NotionLinks.number(p);
        if (!v.isEmpty()) a.value = Double.parseDouble(v);
        return a;
    }

    /**
     * The amount of a page; NaN when there is none.
     *
     * @param prop the column picked from the schema, or "" while that is not known. When it is empty, any other
     *             number or formula column named like money counts.
     */
    static double of(JSONObject pageProps, String prop) {
        if (!prop.isEmpty()) {
            double v = new NotionAmount(prop, "").on(pageProps).value;
            if (!Double.isNaN(v)) return v;
        }
        for (String wanted : NAMES) {
            for (Iterator<String> it = pageProps.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject p = pageProps.optJSONObject(k);
                String type = p == null ? "" : p.optString("type");
                if (!"number".equals(type) && !"formula".equals(type)
                        || !k.toLowerCase(Locale.ROOT).contains(wanted)) continue;
                String v = NotionLinks.number(p);
                if (!v.isEmpty()) return Double.parseDouble(v);
            }
        }
        return Double.NaN;
    }

    private static int word(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (int i = 0; i < NAMES.length; i++) {
            if (lower.contains(NAMES[i])) return i;
        }
        return -1;
    }

    /** Notion names the format after the currency, such as "euro"; the others are "number…" and "percent". */
    private static boolean isCurrency(JSONObject number) {
        String format = number == null ? "" : number.optString("format");
        return !format.isEmpty() && !format.startsWith("number") && !format.startsWith("percent");
    }

    // ===================== Text field =====================

    static String text(double value) {
        return Double.isNaN(value) ? "" : new BigDecimal(String.valueOf(value)).stripTrailingZeros().toPlainString();
    }

    /** NaN for an empty text. */
    static double parse(String text) throws NumberFormatException {
        String t = text.replace(",", "").trim();
        return t.isEmpty() ? Double.NaN : new BigDecimal(t).doubleValue();
    }

    /** What to send to Notion for a new value; NaN empties the column. */
    JSONObject write(double newValue) throws JSONException {
        Object v = Double.isNaN(newValue) ? JSONObject.NULL
                : newValue == Math.rint(newValue) && Math.abs(newValue) < 1e15 ? (Object) (long) newValue : newValue;
        return new JSONObject().put(prop, new JSONObject().put("number", v));
    }
}
