package io.github.kamaje122.calwidget;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** Stands in for Notion: one database whose columns can be renamed, and which refuses names it does not know. */
final class FakeNotion implements AutoCloseable, NotionManager.Server {

    static final String DATABASE = "11111111-1111-1111-1111-111111111111";
    /** The first page that gets added. */
    static final String NEW_PAGE = "99999999-9999-9999-9999-000000000001";
    static final String TITLE = "title";
    static final String DATE = "aaaa";
    static final String END = "bbbb";
    static final String DONE = "cccc";

    /** Name and type by id. */
    final Map<String, String[]> columns = Collections.synchronizedMap(new LinkedHashMap<>());
    /** Values by column id, by page id. */
    final Map<String, Map<String, JSONObject>> pages = Collections.synchronizedMap(new LinkedHashMap<>());
    /** Emoji by page id. */
    final Map<String, String> icons = Collections.synchronizedMap(new LinkedHashMap<>());
    final Map<String, JSONObject> views = Collections.synchronizedMap(new LinkedHashMap<>());
    final List<String> asked = Collections.synchronizedList(new ArrayList<>());
    volatile boolean offline;
    /** Pages are only added once this is open. */
    volatile CountDownLatch adding = new CountDownLatch(0);
    /** Changes to pages are only answered once this is open. */
    volatile CountDownLatch changing = new CountDownLatch(0);
    private int added;
    /** Runs while a query is on its way, before its answer. */
    volatile Runnable duringQuery;

    FakeNotion() {
        columns.put(TITLE, new String[]{"名稱", "title"});
        columns.put(DATE, new String[]{"拍攝日", "date"});
        columns.put(DONE, new String[]{"完成", "checkbox"});
        NotionManager.testServer = this;
    }

    void rename(String id, String name) {
        columns.get(id)[0] = name;
    }

    void addPage(String id, String title, String start, boolean done) throws JSONException {
        Map<String, JSONObject> page = new LinkedHashMap<>();
        page.put(TITLE, new JSONObject("{\"title\":[{\"plain_text\":\"" + title + "\"}]}"));
        page.put(DATE, new JSONObject().put("date", new JSONObject().put("start", start)));
        page.put(DONE, new JSONObject().put("checkbox", done));
        pages.put(id, page);
    }

    static JSONObject onlyDone(boolean done) throws JSONException {
        return new JSONObject().put("property", DONE).put("checkbox", new JSONObject().put("equals", done));
    }

    int count(String request) {
        return Collections.frequency(new ArrayList<>(asked), request);
    }

    @Override
    public NotionManager.HttpResult answer(String method, String path, String body) throws Exception {
        asked.add(method + " " + path);
        if (method.equals("PATCH")) changing.await();
        if (offline) throw new java.net.UnknownHostException("api.notion.com");
        JSONObject given = body == null ? new JSONObject() : new JSONObject(body);
        if (path.equals("/data_sources/" + DATABASE)) return ok(new JSONObject().put("properties", schema()));
        if (path.startsWith("/views/") && views.containsKey(path.substring(7))) {
            return ok(new JSONObject().put("filter", views.get(path.substring(7))));
        }
        if (path.equals("/data_sources/" + DATABASE + "/query")) {
            JSONArray found = new JSONArray();
            for (String id : new ArrayList<>(pages.keySet())) {
                String wrong = unknownIn(given.opt("filter"));
                if (wrong != null) return no("Could not find property with name or id: " + wrong);
                if (matches(given.optJSONObject("filter"), pages.get(id))) found.put(page(id));
            }
            Runnable meanwhile = duringQuery;
            duringQuery = null;
            if (meanwhile != null) meanwhile.run();
            return ok(new JSONObject().put("results", found).put("has_more", false));
        }
        if (path.startsWith("/blocks/")) return ok(new JSONObject().put("results", new JSONArray()).put("has_more", false));
        if (method.equals("GET") && path.startsWith("/pages/") && pages.containsKey(path.substring(7))) {
            return ok(page(path.substring(7)));
        }
        if (given.optBoolean("in_trash")) {
            pages.remove(path.substring(7));
            return ok(new JSONObject().put("object", "page").put("id", path.substring(7)));
        }
        boolean create = method.equals("POST") && path.equals("/pages");
        if (create || method.equals("PATCH") && path.startsWith("/pages/")) {
            JSONObject props = given.getJSONObject("properties");
            for (Iterator<String> it = props.keys(); it.hasNext(); ) {
                String name = it.next();
                if (idOf(name) == null) return no(name + " is not a property that exists.");
            }
            if (create) adding.await();
            String id = create ? NEW_PAGE.substring(0, NEW_PAGE.length() - 1) + ++added : path.substring(7);
            Map<String, JSONObject> page = pages.computeIfAbsent(id, k -> new LinkedHashMap<>());
            for (Iterator<String> it = props.keys(); it.hasNext(); ) {
                String name = it.next();
                page.put(idOf(name), withPlainText(props.getJSONObject(name)));
            }
            return ok(page(id));
        }
        return new NotionManager.HttpResult(404, "{}", "Could not find " + path);
    }

    /** Notion adds it to every text by itself. */
    private static JSONObject withPlainText(JSONObject value) throws JSONException {
        for (String type : new String[]{"title", "rich_text"}) {
            JSONArray texts = value.optJSONArray(type);
            for (int i = 0; texts != null && i < texts.length(); i++) {
                JSONObject t = texts.getJSONObject(i);
                if (t.has("text")) t.put("plain_text", t.getJSONObject("text").getString("content"));
            }
        }
        return value;
    }

    String title(String pageId) throws JSONException {
        return pages.get(pageId).get(TITLE).getJSONArray("title").getJSONObject(0).getString("plain_text");
    }

    String start(String pageId) throws JSONException {
        return pages.get(pageId).get(DATE).getJSONObject("date").getString("start");
    }

    private JSONObject page(String id) throws JSONException {
        JSONObject props = new JSONObject();
        for (Map.Entry<String, JSONObject> e : pages.get(id).entrySet()) {
            String[] column = columns.get(e.getKey());
            if (column == null) continue;
            props.put(column[0], new JSONObject(e.getValue().toString()).put("id", e.getKey()).put("type", column[1]));
        }
        return new JSONObject().put("object", "page").put("id", id).put("properties", props)
                .put("icon", !icons.containsKey(id) ? JSONObject.NULL
                        : new JSONObject().put("type", "emoji").put("emoji", icons.get(id)))
                .put("parent", new JSONObject().put("type", "data_source_id").put("data_source_id", DATABASE));
    }

    private JSONObject schema() throws JSONException {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, String[]> e : columns.entrySet()) {
            out.put(e.getValue()[0], new JSONObject().put("id", e.getKey()).put("name", e.getValue()[0])
                    .put("type", e.getValue()[1]).put(e.getValue()[1], new JSONObject()));
        }
        return out;
    }

    private String idOf(String nameOrId) {
        if (columns.containsKey(nameOrId)) return nameOrId;
        for (Map.Entry<String, String[]> e : columns.entrySet()) {
            if (e.getValue()[0].equals(nameOrId)) return e.getKey();
        }
        return null;
    }

    private String unknownIn(Object filter) throws JSONException {
        if (filter instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) filter).length(); i++) {
                String wrong = unknownIn(((JSONArray) filter).get(i));
                if (wrong != null) return wrong;
            }
        }
        if (!(filter instanceof JSONObject)) return null;
        JSONObject f = (JSONObject) filter;
        if (f.has("property")) return idOf(f.getString("property")) == null ? f.getString("property") : null;
        return unknownIn(f.opt("and"));
    }

    private boolean matches(JSONObject filter, Map<String, JSONObject> page) throws JSONException {
        if (filter == null) return true;
        JSONArray and = filter.optJSONArray("and");
        for (int i = 0; and != null && i < and.length(); i++) {
            if (!matches(and.getJSONObject(i), page)) return false;
        }
        JSONObject box = filter.optJSONObject("checkbox");
        return box == null || page.get(idOf(filter.getString("property"))).optBoolean("checkbox")
                == box.getBoolean("equals");
    }

    private static NotionManager.HttpResult ok(JSONObject answer) {
        return new NotionManager.HttpResult(200, answer.toString(), "");
    }

    private static NotionManager.HttpResult no(String message) {
        return new NotionManager.HttpResult(400, "{}", message);
    }

    @Override
    public void close() {
        NotionManager.testServer = null;
    }
}
