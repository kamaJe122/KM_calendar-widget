package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The relation columns of a Notion event: which pages of another database, such as a customer list, it is
 * linked to. Everything works from the column types, so any pair of linked databases can be used.
 */
final class NotionLinks {

    private static final String PREFS = "km_notion_links";
    private static final int MAX_PAGES = 100; // Notion accepts at most this many links in one write
    private static final long TARGET_FRESH_MS = 24L * 3_600_000L;

    private static final String[] TRAVEL_NAMES = {"路程", "車程", "交通時間", "通勤", "travel time"};
    private static final String[] AMOUNT_NAMES = {"金額", "價格", "價錢", "費用", "報價", "酬勞", "鐘點費", "amount", "price"};
    private static final String[] BIRTHDAY_NAMES = {"生日", "出生", "birthday", "birth"};
    private static final String[] COUNT_NAMES = {"剩餘", "堂數", "次數", "點數"};
    private static final String[] PHONE_NAMES = {"電話", "手機", "phone", "mobile"};

    static final int PHONE = 0;
    static final int EMAIL = 1;
    static final int WEB = 2;
    static final int PLACE = 3;
    static final int BIRTHDAY = 4;
    static final int COUNT = 5;

    /** One thing to do or know about a linked page. */
    static final class Line {
        final int kind;
        final String label;
        final String value;

        Line(int kind, String label, String value) {
            this.kind = kind;
            this.label = label;
            this.value = value;
        }
    }

    /** A linked page. Only the kinds of columns above are ever read from it: nothing private is kept or shown. */
    static final class Page {
        final String id;
        String title = "";
        String url = "";
        /** Null until the page itself was read. */
        List<Line> lines;

        Page(String id) {
            this.id = id;
        }

        String shownTitle() {
            return title.isEmpty() ? "（沒有標題）" : title;
        }

        List<String> values(int kind) {
            List<String> out = new ArrayList<>();
            for (Line l : lines == null ? Collections.<Line>emptyList() : lines) {
                if (l.kind == kind) out.add(l.value);
            }
            return out;
        }
    }

    /** One relation column of the event's database. */
    static final class Field {
        String prop = "";
        String propId = "";
        /** The data source the links point to. */
        String target = "";
        String targetTitleProp = "";
        /** The linked database has a phone or an e-mail column, so its pages are people or companies. */
        boolean people;
        final List<Page> linked = new ArrayList<>();
    }

    static final class Loaded {
        final List<Field> fields = new ArrayList<>();
        /** Number column with the travel time in minutes, or "". */
        String travelProp = "";
        int travelMinutes;
        /** Relation columns whose database the integration may not read. */
        final List<String> closed = new ArrayList<>();
        String error = "";
    }

    private NotionLinks() {
    }

    private static boolean named(String name, String[] keywords) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String k : keywords) {
            if (lower.contains(k)) return true;
        }
        return false;
    }

    static String travelProp(JSONObject props) {
        for (Iterator<String> it = props.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject p = props.optJSONObject(k);
            if (p != null && "number".equals(p.optString("type")) && named(k, TRAVEL_NAMES)) return k;
        }
        return "";
    }

    static int travelMinutes(JSONObject pageProps) {
        String prop = travelProp(pageProps);
        JSONObject p = prop.isEmpty() ? null : pageProps.optJSONObject(prop);
        double v = p == null || p.isNull("number") ? 0 : p.optDouble("number", 0);
        return v > 0 && v <= 24 * 60 ? (int) Math.round(v) : 0;
    }

    /** The first number or formula column named like an amount of money; NaN when it is empty or there is none. */
    static double amount(JSONObject pageProps) {
        for (String wanted : AMOUNT_NAMES) {
            for (Iterator<String> it = pageProps.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject p = pageProps.optJSONObject(k);
                String type = p == null ? "" : p.optString("type");
                if (!"number".equals(type) && !"formula".equals(type)
                        || !k.toLowerCase(Locale.ROOT).contains(wanted)) continue;
                String v = number(p);
                if (!v.isEmpty()) return Double.parseDouble(v);
            }
        }
        return Double.NaN;
    }

    /** Reads pages whose names the phone does not know yet, at most 40 at a time. Runs {@code done} if any was read. */
    static void readNames(Context context, List<String> ids, Runnable done) {
        final Context app = context.getApplicationContext();
        NotionManager.READ_IO.execute(() -> {
            String token = NotionManager.getToken(app);
            boolean any = false;
            for (String id : token.isEmpty() ? Collections.<String>emptyList() : ids.subList(0, Math.min(40, ids.size()))) {
                try {
                    readPage(app, NotionManager.getObject(token, "/pages/" + NotionManager.formatUuid(id)));
                    any = true;
                } catch (Exception ignored) {
                    // Not shared, or no network: the name stays unknown.
                }
            }
            if (any) done.run();
        });
    }

    /**
     * Reads the relation columns; {@code pageId} is empty for an event that does not exist yet.
     * The callback runs twice when names have to be fetched: first with what is known.
     */
    static void load(Context context, String sourceKey, String pageId, Consumer<Loaded> callback) {
        final Context app = context.getApplicationContext();
        NotionManager.READ_IO.execute(() -> {
            Loaded out = new Loaded();
            try {
                String token = NotionManager.getToken(app);
                NotionManager.NotionSource src = NotionManager.exactSource(app, sourceKey);
                if (token.isEmpty() || src == null) throw new Exception("找不到這個行程的 Notion 資料庫");
                JSONObject schema = NotionManager.schemaProps(token, src);
                if (schema == null) throw new Exception("讀不到這個 Notion 資料庫的欄位");
                JSONObject pageProps = null;
                if (!TextUtils.isEmpty(pageId)) {
                    pageProps = NotionManager.getObject(token, "/pages/" + NotionManager.formatUuid(pageId))
                            .optJSONObject("properties");
                }
                out.travelProp = travelProp(schema);
                if (pageProps != null) out.travelMinutes = travelMinutes(pageProps);
                for (Iterator<String> it = schema.keys(); it.hasNext(); ) {
                    String name = it.next();
                    JSONObject p = schema.optJSONObject(name);
                    JSONObject relation = p == null ? null : p.optJSONObject("relation");
                    if (relation == null || !"relation".equals(p.optString("type"))) continue;
                    Field f = new Field();
                    f.prop = name;
                    f.propId = p.optString("id");
                    f.target = relation.optString("data_source_id");
                    if (f.target.isEmpty() || !readTarget(app, token, f)) {
                        out.closed.add(name);
                        continue;
                    }
                    for (String id : pageProps == null ? Collections.<String>emptyList()
                            : linkedIds(token, pageId, f, pageProps.optJSONObject(name))) {
                        f.linked.add(remembered(app, id));
                    }
                    out.fields.add(f);
                }
                out.fields.sort((a, b) -> Boolean.compare(b.people, a.people));
                boolean missing = false;
                for (Field f : out.fields) {
                    for (Page page : f.linked) missing |= page.title.isEmpty() || f.people;
                }
                if (missing) {
                    Loaded first = out;
                    NotionManager.MAIN_HANDLER.post(() -> callback.accept(first));
                    out = withNames(app, token, out);
                }
            } catch (Exception e) {
                out.error = TextUtils.isEmpty(e.getMessage()) ? "讀不到 Notion 的關聯欄位" : e.getMessage();
            }
            final Loaded result = out;
            NotionManager.MAIN_HANDLER.post(() -> callback.accept(result));
        });
    }

    /** A copy with fresh names, and with the contact details of people. */
    private static Loaded withNames(Context app, String token, Loaded in) {
        Loaded out = new Loaded();
        out.travelProp = in.travelProp;
        out.travelMinutes = in.travelMinutes;
        out.closed.addAll(in.closed);
        int reads = 0;
        for (Field f : in.fields) {
            Field copy = new Field();
            copy.prop = f.prop;
            copy.propId = f.propId;
            copy.target = f.target;
            copy.targetTitleProp = f.targetTitleProp;
            copy.people = f.people;
            for (Page page : f.linked) {
                if ((page.title.isEmpty() || f.people) && reads < 12) {
                    reads++;
                    try {
                        page = readPage(app, NotionManager.getObject(token,
                                "/pages/" + NotionManager.formatUuid(page.id)));
                    } catch (Exception ignored) {
                        // Not shared, or no network: keep what is known.
                    }
                }
                copy.linked.add(page);
            }
            out.fields.add(copy);
        }
        return out;
    }

    /** Every linked page id. Notion leaves out all but the first 25 when a page itself is read. */
    private static List<String> linkedIds(String token, String pageId, Field f, JSONObject value) throws Exception {
        List<String> ids = new ArrayList<>();
        if (value == null) return ids;
        if (!value.optBoolean("has_more")) {
            JSONArray a = value.optJSONArray("relation");
            for (int i = 0; a != null && i < a.length(); i++) ids.add(a.getJSONObject(i).getString("id"));
            return ids;
        }
        String cursor = "";
        do {
            JSONObject list = NotionManager.getObject(token, "/pages/" + NotionManager.formatUuid(pageId)
                    + "/properties/" + f.propId + "?page_size=100"
                    + (cursor.isEmpty() ? "" : "&start_cursor=" + cursor));
            JSONArray a = list.optJSONArray("results");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject r = a.getJSONObject(i).optJSONObject("relation");
                if (r != null) ids.add(r.getString("id"));
            }
            cursor = list.optBoolean("has_more") ? list.optString("next_cursor") : "";
        } while (!cursor.isEmpty() && !"null".equals(cursor));
        return ids;
    }

    /** What the linked database is like. Kept for a day, because it seldom changes. */
    private static boolean readTarget(Context app, String token, Field f) {
        SharedPreferences sp = sp(app);
        String key = "db_" + NotionManager.normalizeUuid(f.target);
        try {
            JSONObject known = new JSONObject(sp.getString(key, "{}"));
            if (System.currentTimeMillis() - known.optLong("at") > TARGET_FRESH_MS) {
                JSONObject props = NotionManager.getObject(token, "/data_sources/" + NotionManager.formatUuid(f.target))
                        .getJSONObject("properties");
                known = new JSONObject().put("at", System.currentTimeMillis());
                boolean people = false;
                for (Iterator<String> it = props.keys(); it.hasNext(); ) {
                    String k = it.next();
                    String type = props.getJSONObject(k).optString("type");
                    if ("title".equals(type)) known.put("title", k);
                    people |= "phone_number".equals(type) || "email".equals(type)
                            || "rich_text".equals(type) && named(k, PHONE_NAMES);
                }
                known.put("people", people);
                sp.edit().putString(key, known.toString()).apply();
            }
            f.targetTitleProp = known.optString("title");
            f.people = known.optBoolean("people");
            return !f.targetTitleProp.isEmpty();
        } catch (Exception e) {
            return false; // the other database is not shared with the integration
        }
    }

    // ---- Pages

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String pageKey(String id) {
        return "p_" + NotionManager.normalizeUuid(id);
    }

    /** The page as it was when last read; its title is "" when it never was. */
    static Page remembered(Context context, String id) {
        Page page = new Page(id);
        try {
            JSONObject o = new JSONObject(sp(context).getString(pageKey(id), "{}"));
            page.title = o.optString("title");
            page.url = o.optString("url");
            JSONArray a = o.optJSONArray("lines");
            if (a != null) {
                page.lines = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject l = a.getJSONObject(i);
                    page.lines.add(new Line(l.getInt("kind"), l.getString("label"), l.getString("value")));
                }
            }
        } catch (JSONException ignored) {
        }
        return page;
    }

    private static Page readPage(Context context, JSONObject json) throws JSONException {
        Page page = new Page(json.getString("id"));
        page.url = json.optString("url");
        page.lines = new ArrayList<>();
        JSONObject props = json.getJSONObject("properties");
        for (Iterator<String> it = props.keys(); it.hasNext(); ) {
            String name = it.next();
            JSONObject p = props.optJSONObject(name);
            if (p == null) continue;
            String type = p.optString("type");
            switch (type) {
                case "title":
                    page.title = NotionManager.extractPlainText(p.optJSONArray("title")).trim();
                    break;
                case "phone_number":
                    addLine(page, PHONE, name, NotionManager.optCleanString(p, type));
                    break;
                case "email":
                    addLine(page, EMAIL, name, NotionManager.optCleanString(p, type));
                    break;
                case "url":
                    addLine(page, WEB, name, NotionManager.optCleanString(p, type));
                    break;
                case "rich_text":
                    if (named(name, PHONE_NAMES)) {
                        for (String phone : Phones.find(NotionManager.extractPlainText(p.optJSONArray(type)))) {
                            addLine(page, PHONE, name, phone);
                        }
                    }
                    break;
                case "date":
                    JSONObject date = p.optJSONObject("date");
                    if (date != null && named(name, BIRTHDAY_NAMES)) {
                        addLine(page, BIRTHDAY, name, NotionManager.optCleanString(date, "start"));
                    }
                    break;
                default:
                    if (named(name, COUNT_NAMES)) addLine(page, COUNT, name, number(p));
            }
        }
        NotionManager.NotionAddress address = NotionManager.NotionAddress.find(props);
        if (address != null && !"url".equals(address.type)) addLine(page, PLACE, address.prop, address.text);
        page.lines.sort((a, b) -> Integer.compare(a.kind, b.kind));
        remember(context, page);
        return page;
    }

    private static void addLine(Page page, int kind, String label, String value) {
        String v = value.trim();
        if (!v.isEmpty()) page.lines.add(new Line(kind, label, v));
    }

    /** The number in a number, formula or rollup column, or "". */
    private static String number(JSONObject p) {
        String type = p.optString("type");
        JSONObject holder = "number".equals(type) ? p : p.optJSONObject(type);
        if (holder == null || holder.isNull("number") || !holder.has("number")) return "";
        double v = holder.optDouble("number", 0);
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static void remember(Context context, Page page) throws JSONException {
        JSONArray lines = new JSONArray();
        for (Line l : page.lines) {
            lines.put(new JSONObject().put("kind", l.kind).put("label", l.label).put("value", l.value));
        }
        SharedPreferences sp = sp(context);
        SharedPreferences.Editor edit = sp.edit().putString(pageKey(page.id), new JSONObject()
                .put("title", page.title).put("url", page.url).put("lines", lines).toString());
        if (sp.getAll().size() > 800) edit.clear(); // everything here can be read again
        edit.apply();
    }

    static void forgetAll(Context context) {
        sp(context).edit().clear().apply();
    }

    static LocalDate birthday(Page page) {
        for (String v : page.values(BIRTHDAY)) {
            try {
                return LocalDate.parse(v.substring(0, 10));
            } catch (RuntimeException ignored) {
            }
        }
        return null;
    }

    // ---- Finding, adding and linking

    /** Pages of the linked database whose title holds the text; the latest changed ones without a text. */
    static void find(Context context, Field f, String text, Consumer<List<Page>> onFound, Consumer<String> onError) {
        final Context app = context.getApplicationContext();
        NotionManager.READ_IO.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("page_size", 30).put("sorts", new JSONArray().put(
                        new JSONObject().put("timestamp", "last_edited_time").put("direction", "descending")));
                if (!text.isEmpty()) {
                    body.put("filter", new JSONObject().put("property", f.targetTitleProp)
                            .put("title", new JSONObject().put("contains", text)));
                }
                List<Page> pages = new ArrayList<>();
                JSONArray results = NotionManager.postObject(NotionManager.getToken(app),
                        "/data_sources/" + NotionManager.formatUuid(f.target) + "/query", body)
                        .optJSONArray("results");
                for (int i = 0; results != null && i < results.length(); i++) {
                    pages.add(readPage(app, results.getJSONObject(i)));
                }
                NotionManager.MAIN_HANDLER.post(() -> onFound.accept(pages));
            } catch (Exception e) {
                NotionManager.MAIN_HANDLER.post(() -> onError.accept(e.getMessage()));
            }
        });
    }

    /** Adds a page with only a title to the linked database. */
    static void create(Context context, Field f, String title, Consumer<Page> onCreated, Consumer<String> onError) {
        final Context app = context.getApplicationContext();
        NotionManager.WRITE_IO.execute(() -> {
            try {
                JSONObject body = new JSONObject()
                        .put("parent", new JSONObject().put("type", "data_source_id")
                                .put("data_source_id", NotionManager.formatUuid(f.target)))
                        .put("properties", new JSONObject().put(f.targetTitleProp, new JSONObject()
                                .put("title", new JSONArray().put(new JSONObject().put("type", "text")
                                        .put("text", new JSONObject().put("content", title))))));
                Page page = readPage(app, NotionManager.postObject(NotionManager.getToken(app), "/pages", body));
                NotionManager.MAIN_HANDLER.post(() -> onCreated.accept(page));
            } catch (Exception e) {
                NotionManager.MAIN_HANDLER.post(() -> onError.accept(e.getMessage()));
            }
        });
    }

    static JSONObject value(Collection<String> ids) throws JSONException {
        JSONArray a = new JSONArray();
        for (String id : ids) a.put(new JSONObject().put("id", NotionManager.formatUuid(id)));
        return new JSONObject().put("relation", a);
    }

    /** Adds and removes links. The list in Notion is read first, so links made elsewhere stay. */
    static void change(Context context, String sourceKey, String pageId, Field f,
                       Set<String> add, Set<String> remove, NotionManager.MutationCallback callback) {
        final Context app = context.getApplicationContext();
        NotionManager.WRITE_IO.execute(() -> {
            try {
                String token = NotionManager.getToken(app);
                JSONObject page = NotionManager.getObject(token, "/pages/" + NotionManager.formatUuid(pageId));
                Set<String> ids = new LinkedHashSet<>();
                for (String id : linkedIds(token, pageId, f, page.getJSONObject("properties").optJSONObject(f.prop))) {
                    ids.add(NotionManager.normalizeUuid(id));
                }
                for (String id : remove) ids.remove(NotionManager.normalizeUuid(id));
                for (String id : add) ids.add(NotionManager.normalizeUuid(id));
                if (ids.size() > MAX_PAGES) {
                    throw new Exception("「" + f.prop + "」連結超過 " + MAX_PAGES + " 筆，請到 Notion 修改。");
                }
                NotionManager.patchProps(app, sourceKey, pageId, new JSONObject().put(f.prop, value(ids)));
                NotionManager.MAIN_HANDLER.post(callback::onSuccess);
                NotionManager.refreshAfterWrite(app);
            } catch (Exception e) {
                NotionManager.postMutErr(callback, e.getMessage());
            }
        });
    }

    /** Writes the travel time into the event's own number column. */
    static void saveTravel(Context context, String sourceKey, String pageId, String prop, int minutes,
                           Consumer<String> onError) {
        final Context app = context.getApplicationContext();
        NotionManager.WRITE_IO.execute(() -> {
            try {
                NotionManager.patchProps(app, sourceKey, pageId, new JSONObject().put(prop,
                        new JSONObject().put("number", minutes > 0 ? minutes : JSONObject.NULL)));
                NotionManager.refreshAfterWrite(app);
            } catch (Exception e) {
                NotionManager.MAIN_HANDLER.post(() -> onError.accept(e.getMessage()));
            }
        });
    }

    /** All events of the database that are linked to the page, newest first; at most 100. */
    static void history(Context context, String sourceKey, Field f, String linkedId,
                        Consumer<List<CalendarEvent>> onFound, Consumer<String> onError) {
        final Context app = context.getApplicationContext();
        NotionManager.READ_IO.execute(() -> {
            try {
                NotionManager.NotionSource src = NotionManager.exactSource(app, sourceKey);
                if (src == null) throw new Exception("找不到這個行程的 Notion 資料庫");
                JSONObject body = new JSONObject().put("page_size", 100).put("filter", new JSONObject()
                        .put("property", f.prop)
                        .put("relation", new JSONObject().put("contains", NotionManager.formatUuid(linkedId))));
                if ("date".equals(src.datePropType)) {
                    body.put("sorts", new JSONArray().put(new JSONObject()
                            .put("property", src.datePropName).put("direction", "descending")));
                }
                JSONArray results = NotionManager.postObject(NotionManager.getToken(app),
                        "/data_sources/" + NotionManager.formatUuid(src.dataSourceId) + "/query", body)
                        .optJSONArray("results");
                List<CalendarEvent> events = NotionManager.toEvents(app, src, results, ZoneId.systemDefault());
                NotionManager.MAIN_HANDLER.post(() -> onFound.accept(events));
            } catch (Exception e) {
                NotionManager.MAIN_HANDLER.post(() -> onError.accept(e.getMessage()));
            }
        });
    }
}
