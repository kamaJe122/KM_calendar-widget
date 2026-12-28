package io.github.kamaje122.calwidget;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLDecoder;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Everything a Notion page has, in the form Notion takes for a new page: all columns that can be written, the
 * icon, the cover and the content. Files that Notion keeps are uploaded again, because the address it gives
 * out for them stops working after an hour.
 */
final class NotionPageCopy {

    private static final long MAX_FILE = 20L * 1024 * 1024; // Notion's limit for an upload in one part
    private static final int MAX_CHILDREN = 100;
    private static final int MAX_TEXT = 2000;

    /** Columns that hold a value of their own; the others are worked out by Notion. */
    private static final Set<String> WRITABLE = new HashSet<>(Arrays.asList(
            "title", "rich_text", "number", "select", "multi_select", "status", "date", "people", "files",
            "checkbox", "url", "email", "phone_number", "relation", "place"));

    /** The page that is copied, as Notion has it now. */
    final JSONObject page;
    final JSONObject pageProps;
    /** What could not be copied, in words for the user. */
    final Set<String> left = new LinkedHashSet<>();

    private final Context app;
    private final String token;

    private NotionPageCopy(Context app, String token, JSONObject page) {
        this.app = app;
        this.token = token;
        this.page = page;
        JSONObject props = page.optJSONObject("properties");
        this.pageProps = props == null ? new JSONObject() : props;
    }

    /** Must not run on the main thread. */
    static NotionPageCopy read(Context app, String token, String pageId) throws Exception {
        return new NotionPageCopy(app, token,
                NotionManager.getObject(token, "/pages/" + NotionManager.formatUuid(pageId)));
    }

    boolean isIn(NotionManager.NotionSource src) {
        JSONObject parent = page.optJSONObject("parent");
        String ds = NotionManager.normalizeUuid(NotionManager.optCleanString(parent, "data_source_id"));
        if (!ds.isEmpty()) return ds.equals(NotionManager.normalizeUuid(src.dataSourceId));
        String db = NotionManager.normalizeUuid(NotionManager.optCleanString(parent, "database_id"));
        return !db.isEmpty() && db.equals(NotionManager.normalizeUuid(src.databaseId));
    }

    /** The text of the page's note column. */
    String note() {
        JSONObject p = pageProps.optJSONObject(NotionManager.findNoteProp(pageProps));
        return p == null ? "" : NotionManager.extractPlainText(p.optJSONArray("rich_text")).trim();
    }

    String place() {
        NotionManager.NotionAddress a = NotionManager.NotionAddress.find(pageProps);
        return a == null ? "" : a.text;
    }

    /** Whether the page has a time, but not until when. */
    boolean hasNoEnd(String dateProp, String endProp) {
        JSONObject d = date(dateProp);
        return d != null && d.isNull("end") && (endProp == null || endProp.isEmpty() || endProp.equals(dateProp)
                || date(endProp) == null);
    }

    boolean isOn(String dateProp, LocalDate day) {
        JSONObject d = date(dateProp);
        return d != null && d.optString("start").startsWith(day.toString());
    }

    private JSONObject date(String prop) {
        JSONObject p = pageProps.optJSONObject(prop);
        return p == null ? null : p.optJSONObject("date");
    }

    // ===================== Columns =====================

    /** Every filled-in column that can be written. */
    JSONObject properties() throws Exception {
        JSONObject out = new JSONObject();
        for (Iterator<String> it = pageProps.keys(); it.hasNext(); ) {
            String name = it.next();
            JSONObject p = pageProps.optJSONObject(name);
            if (p == null || !isFilled(p)) continue;
            JSONObject value = property(name, p);
            if (value != null) out.put(name, value);
        }
        return out;
    }

    private static boolean isFilled(JSONObject p) {
        String type = p.optString("type");
        if (!WRITABLE.contains(type) || p.isNull(type)) return false;
        Object v = p.opt(type);
        return v instanceof JSONArray ? ((JSONArray) v).length() > 0 || p.optBoolean("has_more")
                : v instanceof Boolean ? (Boolean) v : !(v instanceof String) || !((String) v).isEmpty();
    }

    private JSONObject property(String name, JSONObject p) throws Exception {
        String type = p.optString("type");
        switch (type) {
            case "title":
            case "rich_text":
                return new JSONObject().put(type, richText(list(p, type)));
            case "select":
            case "status":
                return new JSONObject().put(type, option(p.getJSONObject(type)));
            case "multi_select": {
                JSONArray a = p.getJSONArray(type);
                JSONArray options = new JSONArray();
                for (int i = 0; i < a.length(); i++) options.put(option(a.getJSONObject(i)));
                return new JSONObject().put(type, options);
            }
            case "date": {
                return new JSONObject().put(type, dates(p.getJSONObject(type)));
            }
            case "people":
            case "relation": {
                JSONArray a = list(p, type);
                JSONArray ids = new JSONArray();
                for (int i = 0; i < a.length() && ids.length() < MAX_CHILDREN; i++) {
                    String id = NotionManager.optCleanString(a.optJSONObject(i), "id");
                    if (!id.isEmpty()) ids.put(new JSONObject().put("id", id));
                }
                if (a.length() > ids.length()) left.add("「" + name + "」只複製了前 " + ids.length() + " 筆");
                return ids.length() == 0 ? null : new JSONObject().put(type, ids);
            }
            case "files": {
                JSONArray a = p.getJSONArray(type);
                JSONArray files = new JSONArray();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject f = a.getJSONObject(i);
                    JSONObject copy = file(f, "「" + name + "」的檔案");
                    if (copy != null) files.put(copy.put("name", nameOf(f)));
                }
                return files.length() == 0 ? null : new JSONObject().put(type, files);
            }
            case "place": {
                JSONObject from = p.getJSONObject(type);
                JSONObject place = new JSONObject();
                for (String k : new String[]{"lat", "lon", "name", "address", "google_place_id"}) {
                    if (!from.isNull(k)) place.put(k, from.get(k));
                }
                return new JSONObject().put(type, place);
            }
            default:
                return new JSONObject().put(type, p.get(type));
        }
    }

    /** Notion takes either a time with its offset or the name of a time zone, not both. */
    private static JSONObject dates(JSONObject d) throws JSONException {
        JSONObject out = new JSONObject().put("start", d.get("start"))
                .put("end", d.isNull("end") ? JSONObject.NULL : d.get("end"));
        if (!d.isNull("time_zone") && !d.optString("start").matches(".*T.*(Z|[+-]\\d\\d:?\\d\\d)")) {
            out.put("time_zone", d.get("time_zone"));
        }
        return out;
    }

    /** Options are named; only a name with a comma, which Notion does not take, goes by its id. */
    private static JSONObject option(JSONObject o) throws JSONException {
        String name = o.optString("name");
        return name.contains(",") && !o.isNull("id") ? new JSONObject().put("id", o.get("id"))
                : new JSONObject().put("name", name);
    }

    /** The whole list of a column. A page itself only comes with the first 25 people, links or mentions. */
    private JSONArray list(JSONObject p, String type) throws Exception {
        JSONArray first = p.optJSONArray(type);
        String propId = p.optString("id");
        if (propId.isEmpty() || !p.optBoolean("has_more") && (first == null || first.length() < 25)) {
            return first == null ? new JSONArray() : first;
        }
        JSONArray all = new JSONArray();
        String cursor = "";
        do {
            JSONObject answer = NotionManager.getObject(token, "/pages/"
                    + NotionManager.formatUuid(page.getString("id")) + "/properties/" + propId + "?page_size=100"
                    + (cursor.isEmpty() ? "" : "&start_cursor=" + cursor));
            JSONArray results = answer.optJSONArray("results");
            for (int i = 0; results != null && i < results.length(); i++) {
                Object item = results.getJSONObject(i).opt(type);
                if (item instanceof JSONObject) all.put(item);
            }
            cursor = answer.optBoolean("has_more") ? NotionManager.optCleanString(answer, "next_cursor") : "";
        } while (!cursor.isEmpty());
        return all;
    }

    /**
     * The copied columns with what the editor shows on top. Text that reads the same keeps the links and
     * colors it has in Notion, and a time that is the same stays exactly as it was, also without an end.
     */
    JSONObject merge(JSONObject copied, JSONObject typed) throws JSONException {
        for (Iterator<String> it = typed.keys(); it.hasNext(); ) {
            String name = it.next();
            JSONObject now = typed.getJSONObject(name);
            JSONObject before = pageProps.optJSONObject(name);
            if (before != null && copied.has(name) && reads(before, now)) continue;
            copied.put(name, now);
        }
        return copied;
    }

    private static boolean reads(JSONObject before, JSONObject now) {
        String type = before.optString("type");
        switch (type) {
            case "title":
            case "rich_text":
                return now.has(type) && NotionManager.extractPlainText(before.optJSONArray(type)).trim()
                        .equals(plain(now.optJSONArray(type)).trim());
            case "date":
                JSONObject a = before.optJSONObject("date");
                JSONObject b = now.optJSONObject("date");
                if (a == null || b == null || !sameTime(a.optString("start"), b.optString("start"))) return false;
                return a.isNull("end") ? b.isNull("end")
                        : !b.isNull("end") && sameTime(a.optString("end"), b.optString("end"));
            default:
                return false;
        }
    }

    private static String plain(JSONArray texts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; texts != null && i < texts.length(); i++) {
            JSONObject text = texts.optJSONObject(i).optJSONObject("text");
            if (text != null) sb.append(text.optString("content"));
        }
        return sb.toString();
    }

    private static boolean sameTime(String a, String b) {
        if (a.equals(b)) return true;
        try {
            return OffsetDateTime.parse(a).toInstant().equals(OffsetDateTime.parse(b).toInstant());
        } catch (RuntimeException e) {
            return false; // one of them is a day without a time
        }
    }

    /**
     * When Notion refuses the page as a whole, because of one value it does not take back: the rest is still
     * added, column by column.
     *
     * @param had  what the created page was given
     * @param full what it should have
     * @return the page as it is now
     */
    JSONObject addOneByOne(JSONObject created, JSONObject had, JSONObject full) throws JSONException {
        String path = "/pages/" + NotionManager.formatUuid(created.getString("id"));
        JSONObject props = full.getJSONObject("properties");
        for (Iterator<String> it = props.keys(); it.hasNext(); ) {
            String name = it.next();
            String value = props.get(name).toString();
            if (value.equals(String.valueOf(had.getJSONObject("properties").opt(name)))) continue;
            created = add(created, path, new JSONObject().put("properties",
                    new JSONObject().put(name, props.get(name))), "「" + name + "」欄位");
        }
        for (String[] extra : new String[][]{{"icon", "圖示"}, {"cover", "封面"}}) {
            if (full.has(extra[0])) {
                created = add(created, path, new JSONObject().put(extra[0], full.get(extra[0])), extra[1]);
            }
        }
        return created;
    }

    private JSONObject add(JSONObject page, String path, JSONObject change, String what) {
        try {
            return NotionManager.patchObject(token, path, change);
        } catch (Exception e) {
            left.add(what);
            return page;
        }
    }

    // ===================== Icon and cover =====================

    void putIconAndCover(JSONObject body) throws Exception {
        JSONObject icon = icon(page.optJSONObject("icon"));
        if (icon != null) body.put("icon", icon);
        JSONObject cover = page.optJSONObject("cover");
        cover = cover == null ? null : file(cover, "封面");
        if (cover != null) body.put("cover", cover);
    }

    private JSONObject icon(JSONObject icon) throws Exception {
        String type = NotionManager.optCleanString(icon, "type");
        switch (type) {
            case "":
                return null;
            case "emoji":
            case "icon":
                return new JSONObject().put("type", type).put(type, icon.get(type));
            case "custom_emoji":
                return new JSONObject().put("type", type).put(type,
                        new JSONObject().put("id", icon.getJSONObject(type).getString("id")));
            default:
                return file(icon, "圖示");
        }
    }

    // ===================== Files =====================

    /** A file as it can be written; null, and a note in {@link #left}, when it cannot be copied. */
    private JSONObject file(JSONObject f, String what) throws Exception {
        String type = f.optString("type");
        JSONObject at = f.optJSONObject(type);
        String url = NotionManager.optCleanString(at, "url");
        if ("external".equals(type) && !url.isEmpty()) {
            return new JSONObject().put("type", type).put(type, new JSONObject().put("url", url));
        }
        String name = nameOf(f);
        if (!"file".equals(type) || url.isEmpty()) {
            left.add(what);
            return null;
        }
        File temp = File.createTempFile("notion", ".copy", app.getCacheDir());
        try {
            String mime = download(url, temp, name);
            return new JSONObject().put("type", "file_upload").put("file_upload",
                    new JSONObject().put("id", NotionManager.uploadFile(token, temp, name, mime)));
        } catch (Exception e) {
            left.add(what + "「" + name + "」（" + (e.getMessage() == null ? "下載失敗" : e.getMessage()) + "）");
            return null;
        } finally {
            temp.delete();
        }
    }

    private static String nameOf(JSONObject f) {
        String name = NotionManager.optCleanString(f, "name");
        if (!name.isEmpty()) return name;
        JSONObject at = f.optJSONObject(f.optString("type"));
        String path = NotionManager.optCleanString(at, "url").split("[?#]")[0];
        try {
            name = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), "UTF-8");
        } catch (IOException | RuntimeException ignored) {
        }
        return name.isEmpty() ? "檔案" : name;
    }

    /** @return the file's type */
    private static String download(String url, File target, String name) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(30_000);
            if (conn.getResponseCode() != 200) throw new IOException("下載失敗 HTTP " + conn.getResponseCode());
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[64 * 1024];
                long total = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    total += n;
                    if (total > MAX_FILE) throw new IOException("超過 20 MB");
                    out.write(buf, 0, n);
                }
            }
            String byName = URLConnection.guessContentTypeFromName(name); // Notion compares it with the name
            String sent = conn.getContentType() == null ? "" : conn.getContentType().split(";")[0].trim();
            return byName != null ? byName : sent.isEmpty() ? "application/octet-stream" : sent;
        } finally {
            conn.disconnect();
        }
    }

    // ===================== Text =====================

    /** Text with its links, colors and mentions. */
    private static JSONArray richText(JSONArray from) throws JSONException {
        JSONArray out = new JSONArray();
        StringBuilder all = new StringBuilder();
        for (int i = 0; from != null && i < from.length(); i++) {
            JSONObject t = from.getJSONObject(i);
            String type = t.optString("type");
            String shown = t.optString("plain_text");
            all.append(shown);
            JSONObject style = t.optJSONObject("annotations");
            JSONObject mention = "mention".equals(type) ? mention(t.optJSONObject("mention")) : null;
            if (mention != null || "equation".equals(type)) {
                out.put(styled(new JSONObject().put("type", type).put(type, mention != null ? mention
                        : new JSONObject().put("expression", t.getJSONObject(type).optString("expression"))), style));
                continue;
            }
            JSONObject text = t.optJSONObject("text");
            String content = text == null ? shown : text.optString("content");
            JSONObject link = text == null ? null : text.optJSONObject("link");
            String url = link != null ? link.optString("url") : NotionManager.optCleanString(t, "href");
            if (url.startsWith("/")) url = "https://www.notion.so" + url;
            for (String part : parts(content)) {
                JSONObject piece = new JSONObject().put("content", part);
                if (url.startsWith("http") || url.startsWith("mailto:")) {
                    piece.put("link", new JSONObject().put("url", url));
                }
                out.put(styled(new JSONObject().put("type", "text").put("text", piece), style));
            }
        }
        if (out.length() <= MAX_CHILDREN) return out;
        JSONArray unstyled = new JSONArray();
        for (String part : parts(all.toString())) {
            unstyled.put(new JSONObject().put("type", "text").put("text", new JSONObject().put("content", part)));
        }
        return unstyled;
    }

    private static JSONObject styled(JSONObject text, JSONObject style) throws JSONException {
        return style == null ? text : text.put("annotations", style);
    }

    /** Notion takes at most 2000 characters in one piece. */
    private static List<String> parts(String text) {
        List<String> out = new ArrayList<>();
        for (int from = 0; from < text.length(); ) {
            int to = Math.min(text.length(), from + MAX_TEXT);
            if (to < text.length() && Character.isHighSurrogate(text.charAt(to - 1))) to--;
            out.add(text.substring(from, to));
            from = to;
        }
        return out;
    }

    /** Null for a mention that can only be written as text. */
    private static JSONObject mention(JSONObject m) throws JSONException {
        String type = NotionManager.optCleanString(m, "type");
        JSONObject v = m == null ? null : m.optJSONObject(type);
        if (v == null) return null;
        switch (type) {
            case "user":
            case "page":
            case "database":
            case "data_source":
            case "custom_emoji":
                return new JSONObject().put("type", type).put(type, new JSONObject().put("id", v.getString("id")));
            case "date":
                return new JSONObject().put("type", type).put(type, dates(v));
            case "template_mention":
                return new JSONObject().put("type", type).put(type, v);
            default:
                return null;
        }
    }

    // ===================== Content =====================

    /** A block of the page and what is inside it. */
    private static final class Node {
        JSONObject block;
        final List<Node> inside = new ArrayList<>();
    }

    private List<Node> content;

    /** Reads the whole content before anything is created, so that a page that cannot be read leaves nothing half done. */
    void readContent() throws Exception {
        content = children(page.getString("id"));
    }

    private List<Node> children(String id) throws Exception {
        List<Node> out = new ArrayList<>();
        for (JSONObject block : list(id)) {
            Node node = new Node();
            node.block = block;
            String type = block.optString("type");
            boolean own = !"child_page".equals(type) && !"child_database".equals(type);
            JSONObject synced = "synced_block".equals(type) ? block.optJSONObject(type) : null;
            if (synced != null && !synced.isNull("synced_from")) own = false; // shows another block
            if (own && block.optBoolean("has_children")) node.inside.addAll(children(block.getString("id")));
            if (synced != null && own) {
                out.addAll(node.inside); // as blocks of its own: a change in the copy must not reach the original
            } else {
                out.add(node);
            }
        }
        return out;
    }

    private List<JSONObject> list(String id) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        String cursor = "";
        do {
            JSONObject answer = NotionManager.getObject(token, "/blocks/" + NotionManager.formatUuid(id)
                    + "/children?page_size=100" + (cursor.isEmpty() ? "" : "&start_cursor=" + cursor));
            JSONArray results = answer.optJSONArray("results");
            for (int i = 0; results != null && i < results.length(); i++) out.add(results.getJSONObject(i));
            cursor = answer.optBoolean("has_more") ? NotionManager.optCleanString(answer, "next_cursor") : "";
        } while (!cursor.isEmpty());
        return out;
    }

    /** The page itself exists by now, so whatever goes wrong here is only reported. */
    void writeContent(String newPageId) {
        try {
            append(newPageId, content);
        } catch (Exception e) {
            left.add("一部分內文（" + (e.getMessage() == null ? "連線中斷" : e.getMessage()) + "）");
        }
    }

    private void append(String parent, List<Node> nodes) throws Exception {
        List<Node> batch = new ArrayList<>();
        JSONArray blocks = new JSONArray();
        for (Node node : nodes) {
            JSONObject block = block(node);
            if (block == null) continue;
            batch.add(node);
            blocks.put(block);
            if (batch.size() == MAX_CHILDREN) {
                send(parent, batch, blocks);
                batch = new ArrayList<>();
                blocks = new JSONArray();
            }
        }
        if (!batch.isEmpty()) send(parent, batch, blocks);
    }

    private void send(String parent, List<Node> batch, JSONArray blocks) throws Exception {
        JSONArray made;
        try {
            made = NotionManager.patchObject(token, "/blocks/" + NotionManager.formatUuid(parent) + "/children",
                    new JSONObject().put("children", blocks)).optJSONArray("results");
        } catch (NotionManager.Refused e) {
            if (e.code != 400 && e.code != 404 && e.code != 413) throw e;
            if (batch.size() == 1) {
                left.add("內文的" + nameOfType(batch.get(0).block.optString("type")));
                return;
            }
            // One block that Notion does not take must not keep out the others.
            for (int i = 0; i < batch.size(); i++) {
                send(parent, batch.subList(i, i + 1), new JSONArray().put(blocks.get(i)));
            }
            return;
        }
        for (int i = 0; i < batch.size(); i++) {
            Node node = batch.get(i);
            JSONObject block = made == null ? null : made.optJSONObject(i);
            if (node.inside.isEmpty()) continue;
            if (block == null) throw new Exception("Notion 沒有回傳新的內文");
            String id = block.getString("id");
            switch (node.block.optString("type")) {
                case "table":
                    if (node.inside.size() > MAX_CHILDREN) {
                        append(id, node.inside.subList(MAX_CHILDREN, node.inside.size()));
                    }
                    break;
                case "column_list":
                    fillColumns(id, node.inside);
                    break;
                default:
                    append(id, node.inside);
            }
        }
    }

    /** Notion only makes columns that already hold something, so each begins with an empty line that is then removed. */
    private void fillColumns(String listId, List<Node> columns) throws Exception {
        List<JSONObject> made = list(listId);
        for (int i = 0; i < Math.min(made.size(), columns.size()); i++) {
            if (columns.get(i).inside.isEmpty()) continue;
            String column = made.get(i).getString("id");
            List<JSONObject> first = list(column);
            append(column, columns.get(i).inside);
            if (!first.isEmpty() && list(column).size() > 1) {
                NotionManager.deleteObject(token, "/blocks/" + first.get(0).getString("id"));
            }
        }
    }

    /** The block as it can be written, without what is inside it; null when Notion has no way to copy it. */
    private JSONObject block(Node node) throws Exception {
        String type = node.block.optString("type");
        JSONObject from = node.block.optJSONObject(type);
        if (from == null) from = new JSONObject();
        JSONObject to = new JSONObject();
        switch (type) {
            case "paragraph":
            case "heading_1":
            case "heading_2":
            case "heading_3":
            case "heading_4":
            case "bulleted_list_item":
            case "numbered_list_item":
            case "quote":
            case "toggle":
            case "to_do":
            case "callout":
            case "code": {
                to.put("rich_text", richText(from.optJSONArray("rich_text")));
                keep(from, to, "color", "checked", "is_toggleable", "language");
                if (from.optJSONArray("caption") != null) to.put("caption", richText(from.optJSONArray("caption")));
                JSONObject icon = icon(from.optJSONObject("icon"));
                if (icon != null) to.put("icon", icon);
                break;
            }
            case "divider":
            case "breadcrumb":
                break;
            case "table_of_contents":
                keep(from, to, "color");
                break;
            case "equation":
                keep(from, to, "expression");
                break;
            case "bookmark":
            case "embed":
            case "link_preview":
                keep(from, to, "url");
                if (from.optJSONArray("caption") != null) to.put("caption", richText(from.optJSONArray("caption")));
                if ("link_preview".equals(type)) type = "bookmark"; // Notion makes previews itself
                break;
            case "image":
            case "video":
            case "audio":
            case "pdf":
            case "file": {
                JSONObject file = file(from, "內文的" + nameOfType(type));
                if (file == null) return null;
                to = file;
                if (from.optJSONArray("caption") != null) to.put("caption", richText(from.optJSONArray("caption")));
                if ("file".equals(type)) to.put("name", nameOf(from));
                break;
            }
            case "link_to_page": {
                String target = from.optString("type");
                to.put("type", target).put(target, from.get(target));
                break;
            }
            case "synced_block":
                to.put("synced_from", new JSONObject().put("type", "block_id")
                        .put("block_id", from.getJSONObject("synced_from").getString("block_id")));
                break;
            case "table": {
                keep(from, to, "table_width", "has_column_header", "has_row_header");
                JSONArray rows = new JSONArray();
                for (Node row : node.inside.subList(0, Math.min(MAX_CHILDREN, node.inside.size()))) rows.put(block(row));
                to.put("children", rows);
                break;
            }
            case "table_row": {
                JSONArray cells = new JSONArray();
                JSONArray old = from.optJSONArray("cells");
                for (int i = 0; old != null && i < old.length(); i++) cells.put(richText(old.optJSONArray(i)));
                to.put("cells", cells);
                break;
            }
            case "column_list": {
                JSONArray columns = new JSONArray();
                for (Node column : node.inside) {
                    JSONObject c = new JSONObject().put("children", new JSONArray().put(new JSONObject()
                            .put("object", "block").put("type", "paragraph")
                            .put("paragraph", new JSONObject().put("rich_text", new JSONArray()))));
                    JSONObject old = column.block.optJSONObject("column");
                    if (old != null) keep(old, c, "width_ratio");
                    columns.put(new JSONObject().put("object", "block").put("type", "column").put("column", c));
                }
                to.put("children", columns);
                break;
            }
            default:
                left.add("內文的" + nameOfType(type));
                return null;
        }
        return new JSONObject().put("object", "block").put("type", type).put(type, to);
    }

    private static void keep(JSONObject from, JSONObject to, String... names) throws JSONException {
        for (String name : names) {
            if (!from.isNull(name)) to.put(name, from.get(name));
        }
    }

    private static String nameOfType(String type) {
        switch (type) {
            case "child_page":
                return "子頁面";
            case "child_database":
                return "資料庫";
            case "image":
                return "圖片";
            case "video":
                return "影片";
            case "audio":
                return "錄音";
            case "pdf":
            case "file":
                return "檔案";
            default:
                return "特殊區塊（" + type + "）";
        }
    }

    // ===================== For the editor =====================

    /** The filled-in columns that the editor has no field for, one per line, such as 「角色：老師」. */
    static String describe(JSONObject pageProps, Set<String> shownElsewhere, boolean linksShown) {
        StringBuilder sb = new StringBuilder();
        for (Iterator<String> it = pageProps.keys(); it.hasNext(); ) {
            String name = it.next();
            JSONObject p = pageProps.optJSONObject(name);
            if (p == null || shownElsewhere.contains(name) || !isFilled(p)
                    || linksShown && "relation".equals(p.optString("type"))) continue;
            String value = words(p);
            if (!value.isEmpty()) sb.append(sb.length() == 0 ? "" : "\n").append(name).append("：").append(value);
        }
        return sb.toString();
    }

    private static String words(JSONObject p) {
        String type = p.optString("type");
        switch (type) {
            case "title":
                return "";
            case "rich_text":
                return NotionManager.extractPlainText(p.optJSONArray(type)).trim();
            case "checkbox":
                return "✓";
            case "date":
                JSONObject d = p.optJSONObject(type);
                return NotionManager.optCleanString(d, "start").replace('T', ' ').split("\\.")[0];
            case "relation":
                return p.optJSONArray(type).length() + (p.optBoolean("has_more") ? "＋" : "") + " 筆關聯";
            case "select":
            case "status":
            case "place":
                return NotionManager.optCleanString(p.optJSONObject(type), "name");
            case "multi_select":
            case "people":
            case "files": {
                List<String> names = new ArrayList<>();
                JSONArray a = p.optJSONArray(type);
                for (int i = 0; a != null && i < a.length(); i++) {
                    String n = NotionManager.optCleanString(a.optJSONObject(i), "name");
                    names.add(n.isEmpty() ? "（沒有名稱）" : n);
                }
                return String.join("、", names);
            }
            case "number":
                return NotionLinks.number(p);
            default:
                return p.optString(type);
        }
    }
}
