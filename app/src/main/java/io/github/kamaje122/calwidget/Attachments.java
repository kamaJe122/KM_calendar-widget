package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Photos and files kept with an event. They are stored on this phone; those of a Notion event are also
 * added to the end of its page.
 */
final class Attachments {

    static final int LOCAL = 0;
    static final int UPLOADING = 1;
    static final int IN_NOTION = 2;
    static final int FAILED = 3;

    private static final String PREFS = "km_attachments";
    private static final int MAX_SIDE = 2560;
    static final long MAX_BYTES = 50L * 1024 * 1024;
    private static final long NOTION_BYTES = 20L * 1024 * 1024;

    static final class Item {
        String file = "";
        String name = "";
        String mime = "";
        int state;

        boolean isImage() {
            return mime.startsWith("image/");
        }
    }

    /** Runs on the main thread whenever a file was added, removed or uploaded. */
    static Runnable onChange;
    /** Why the last upload failed. */
    static String lastError = "";

    private Attachments() {
    }

    /** Every day of a repeating event has files of its own, also after that day was changed. */
    static String keyOf(CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta) {
        if (ev.isNotion() || meta == null) return RecentEdits.keyOf(ev);
        if (meta.originalId > 0L) {
            long day = meta.originalInstanceTime <= 0L ? ev.startEpochDay
                    : java.time.Instant.ofEpochMilli(meta.originalInstanceTime).atZone(meta.originalAllDay
                    ? java.time.ZoneOffset.UTC : java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay();
            return "G:" + meta.originalId + "@" + day;
        }
        return "G:" + ev.eventId + (meta.recurring ? "@" + ev.startEpochDay : "");
    }

    /** Keeps the files with their event after it was saved, possibly as another row and on other days. */
    static synchronized void follow(Context context, CalendarEvent ev, CalendarDataRepository.SystemEventMeta meta,
                                    int scope, long newId, long movedDays) {
        if (meta == null) return;
        if (!meta.recurring) {
            move(context, RecentEdits.keyOf(ev), EventAlarmManager.systemKey(newId));
            return;
        }
        if (scope == CalendarDataRepository.EDIT_SCOPE_SINGLE || meta.originalId > 0L
                || newId == ev.eventId && movedDays == 0) return;
        String old = "G:" + ev.eventId + "@";
        java.util.Map<String, String> moved = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, ?> e : sp(context).getAll().entrySet()) {
            if (!e.getKey().startsWith(old)) continue;
            long day = Long.parseLong(e.getKey().substring(old.length()));
            if (scope == CalendarDataRepository.EDIT_SCOPE_THIS_AND_FOLLOWING && day < ev.startEpochDay) continue;
            moved.put(e.getKey(), "G:" + newId + "@" + (day + movedDays));
        }
        SharedPreferences.Editor edit = sp(context).edit();
        for (String k : moved.keySet()) edit.remove(k);
        for (java.util.Map.Entry<String, String> m : moved.entrySet()) {
            edit.putString(m.getValue(), sp(context).getString(m.getKey(), "[]"));
        }
        edit.apply();
    }

    private static SharedPreferences sp(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "attach");
        dir.mkdirs();
        return dir;
    }

    static File file(Context context, Item item) {
        return new File(dir(context), item.file);
    }

    static synchronized List<Item> load(Context context, String key) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(context).getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item item = new Item();
                item.file = o.getString("file");
                item.name = o.optString("name");
                item.mime = o.optString("mime");
                item.state = o.optInt("state");
                if (file(context, item).exists()) out.add(item);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static void save(Context context, String key, List<Item> items) {
        SharedPreferences.Editor e = sp(context).edit();
        try {
            JSONArray a = new JSONArray();
            for (Item i : items) {
                a.put(new JSONObject().put("file", i.file).put("name", i.name).put("mime", i.mime).put("state", i.state));
            }
            if (items.isEmpty()) e.remove(key);
            else e.putString(key, a.toString());
        } catch (JSONException ignored) {
        }
        e.apply();
        NotionManager.MAIN_HANDLER.post(() -> {
            if (onChange != null) onChange.run();
        });
    }

    private static synchronized void setState(Context context, String key, String file, int state) {
        List<Item> items = load(context, key);
        for (Item i : items) {
            if (i.file.equals(file)) i.state = state;
        }
        save(context, key, items);
    }

    static synchronized void remove(Context context, String key, Item item) {
        List<Item> items = load(context, key);
        items.removeIf(i -> i.file.equals(item.file));
        file(context, item).delete();
        save(context, key, items);
    }

    static synchronized void removeAll(Context context, String key) {
        for (String k : new ArrayList<>(sp(context).getAll().keySet())) {
            if (!k.equals(key) && !k.startsWith(key + "@")) continue;
            for (Item i : load(context, k)) file(context, i).delete();
            sp(context).edit().remove(k).apply();
        }
    }

    /** The event got another id, for example because it moved to another calendar. */
    static synchronized void move(Context context, String from, String to) {
        String items = sp(context).getString(from, null);
        if (items == null || from.equals(to)) return;
        sp(context).edit().remove(from).putString(to, items).apply();
    }

    /** Files of an event that is about to go and that the other one does not have yet. */
    static synchronized void rescue(Context context, String from, String to) {
        List<Item> items = load(context, to);
        int before = items.size();
        for (Item old : load(context, from)) {
            boolean there = false;
            for (Item i : items) {
                there |= i.name.equals(old.name) && file(context, i).length() == file(context, old).length();
            }
            if (there) continue;
            Item item = new Item();
            item.name = old.name;
            item.mime = old.mime;
            item.file = Long.toString(System.nanoTime(), 36) + "_" + old.file;
            try {
                Files.copy(file(context, old).toPath(), file(context, item).toPath());
                items.add(item);
            } catch (IOException e) {
                file(context, item).delete();
            }
        }
        if (items.size() > before) save(context, to, items);
    }

    /**
     * Gives another event its own copy of the files, so that removing one there leaves it here.
     *
     * @param inNotion files that are in the page of the first event are also in the page of the other one
     * @return how many could not be copied
     */
    static synchronized int copy(Context context, String from, String to, boolean inNotion) {
        List<Item> items = load(context, to);
        int missing = 0;
        for (Item old : load(context, from)) {
            Item item = new Item();
            item.name = old.name;
            item.mime = old.mime;
            item.state = inNotion && old.state == IN_NOTION ? IN_NOTION : LOCAL;
            item.file = Long.toString(System.nanoTime(), 36) + "_" + old.file;
            try {
                Files.copy(file(context, old).toPath(), file(context, item).toPath());
                items.add(item);
            } catch (IOException e) {
                file(context, item).delete();
                missing++;
            }
        }
        if (!items.isEmpty()) save(context, to, items);
        return missing;
    }

    /** Copies what the user picked into the app, photos in a size that is quick to open and upload. */
    static synchronized Item add(Context context, String key, Uri source, boolean photo) throws IOException {
        Item item = new Item();
        String type = context.getContentResolver().getType(source);
        item.mime = photo ? "image/jpeg" : type == null ? "application/octet-stream" : type;
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US))
                + "_" + Long.toString(System.nanoTime() & 0xFFFFFFL, 36);
        item.name = photo ? stamp + ".jpg" : nameOf(context, source);
        String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(item.mime);
        item.file = stamp + "." + (ext == null ? "bin" : ext);
        File target = file(context, item);
        try {
            if (item.isImage() && !"image/gif".equals(item.mime)) {
                item.file = stamp + ".jpg";
                target = file(context, item);
                shrink(context, source, target);
                item.mime = "image/jpeg";
                if (!item.name.toLowerCase(Locale.ROOT).matches(".*\\.jpe?g")) item.name += ".jpg";
            } else {
                copy(context, source, target);
            }
        } catch (IOException | RuntimeException e) {
            target.delete();
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
        }
        List<Item> items = load(context, key);
        items.add(item);
        save(context, key, items);
        return item;
    }

    private static void copy(Context context, Uri source, File target) throws IOException {
        try (InputStream in = context.getContentResolver().openInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) throw new IOException("打不開這個檔案");
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_BYTES) throw new IOException("檔案超過 50 MB");
                out.write(buf, 0, n);
            }
        }
    }

    private static void shrink(Context context, Uri source, File target) throws IOException {
        Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), source),
                (decoder, info, src) -> {
                    int side = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    if (side > MAX_SIDE) {
                        float k = MAX_SIDE / (float) side;
                        decoder.setTargetSize(Math.max(1, Math.round(info.getSize().getWidth() * k)),
                                Math.max(1, Math.round(info.getSize().getHeight() * k)));
                    }
                });
        try (OutputStream out = new FileOutputStream(target)) {
            if (!b.compress(Bitmap.CompressFormat.JPEG, 88, out)) throw new IOException("照片存不進去");
        }
        b.recycle();
    }

    private static String nameOf(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) {
        }
        return "檔案";
    }

    /** Adds the file to the end of the event's Notion page, in the background. */
    static void upload(Context context, String key, Item item, String pageId) {
        final Context app = context.getApplicationContext();
        setState(app, key, item.file, UPLOADING);
        NotionManager.WRITE_IO.execute(() -> {
            try {
                File f = file(app, item);
                if (Files.size(f.toPath()) > NOTION_BYTES) throw new Exception("超過 20 MB，只存在手機裡");
                NotionManager.addFileToPage(app, pageId, f, item.name, item.mime);
                setState(app, key, item.file, IN_NOTION);
            } catch (Exception e) {
                lastError = e.getMessage() == null ? "上傳失敗" : e.getMessage();
                setState(app, key, item.file, FAILED);
            }
        });
    }

    static Uri uri(Context context, Item item) {
        return AttachProvider.uri(context, "attach", item.file);
    }

    static Intent viewIntent(Context context, Item item) {
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri(context, item), item.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    static Intent shareIntent(Context context, Item item) {
        Uri uri = uri(context, item);
        Intent send = new Intent(Intent.ACTION_SEND).setType(item.mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(android.content.ClipData.newRawUri("", uri));
        return Intent.createChooser(send, "分享檔案");
    }
}
