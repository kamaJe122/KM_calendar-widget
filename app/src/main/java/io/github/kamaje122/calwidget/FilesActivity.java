package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Transparent screen for calendar files: opens one from another app or a file picker and shows what is in it,
 * or saves an export where the user wants it.
 */
public class FilesActivity extends Activity {

    static final String ICS = "ics";
    static final String CSV = "csv";
    private static final String EXTRA_SAVE = "save";
    private static final int PICK = 1;
    private static final int SAVE = 2;
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    /** The file on screen; Android may restart this screen while the user looks at the list. */
    private Uri opened;

    static void pick(Activity from) {
        from.startActivity(new Intent(from, FilesActivity.class));
    }

    private static String mime(String name) {
        return name.endsWith(ICS) ? "text/calendar" : "text/csv";
    }

    /** Writes the file, then asks whether to keep it on the phone or to send it. */
    static void export(Activity from, String name, String kind, List<CalendarEvent> events, boolean withNotes) {
        final Context app = from.getApplicationContext();
        final String fileName = name + "." + kind;
        new Thread(() -> {
            String text = ICS.equals(kind) ? IcsFile.write(events, withNotes, ev -> note(app, ev))
                    : SheetFile.write(events, withNotes, ev -> note(app, ev), ZoneId.systemDefault());
            boolean ok;
            try (OutputStream out = new FileOutputStream(AttachProvider.export(app, fileName))) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                ok = true;
            } catch (IOException e) {
                ok = false;
            }
            final boolean written = ok;
            from.runOnUiThread(() -> {
                if (Screens.isGone(from)) return;
                if (!written) {
                    Toast.makeText(from, "檔案寫不出來，手機空間可能不夠", Toast.LENGTH_LONG).show();
                    return;
                }
                new AlertDialog.Builder(from, AppTheme.dialogTheme(from))
                        .setTitle(events.size() + " 筆，檔名 " + fileName)
                        .setItems(new String[]{"存到手機", "傳出去（LINE、Email、雲端硬碟…）"}, (d, w) -> {
                            if (w == 0) {
                                from.startActivity(new Intent(from, FilesActivity.class).putExtra(EXTRA_SAVE, fileName));
                                return;
                            }
                            Uri uri = AttachProvider.uri(from, "export", fileName);
                            Intent send = new Intent(Intent.ACTION_SEND).setType(mime(fileName))
                                    .putExtra(Intent.EXTRA_STREAM, uri)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            send.setClipData(ClipData.newRawUri("", uri));
                            Phones.start(from, Intent.createChooser(send, "傳出檔案"), "找不到可以傳檔案的 App");
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        }, "km-export").start();
    }

    private static String note(Context app, CalendarEvent ev) {
        String n = ev.isNotion() ? NotionManager.cachedNote(app, ev.notionPageId)
                : EventShareHelper.toPlainText(ev.description);
        return n == null ? "" : n;
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        opened = given(getIntent());
        if (opened == null && state != null) opened = state.getParcelable("opened");
        if (opened != null) {
            read(opened);
            return;
        }
        if (state != null) return; // the picker is still open and answers by itself
        String save = getIntent().getStringExtra(EXTRA_SAVE);
        Intent ask = save != null
                ? new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime(save)).putExtra(Intent.EXTRA_TITLE, save)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
        try {
            startActivityForResult(ask.addCategory(Intent.CATEGORY_OPENABLE), save != null ? SAVE : PICK);
        } catch (RuntimeException e) {
            Toast.makeText(this, "找不到可以選檔案的 App", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("opened", opened);
    }

    @SuppressWarnings("deprecation")
    private static Uri given(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction())) return intent.getData();
        if (Intent.ACTION_SEND.equals(intent.getAction())) return intent.getParcelableExtra(Intent.EXTRA_STREAM);
        return null;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        final Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (uri == null) {
            finish();
        } else if (request == PICK) {
            opened = uri;
            read(uri);
        } else {
            save(uri, AttachProvider.export(this, getIntent().getStringExtra(EXTRA_SAVE)));
        }
    }

    private void save(Uri to, File from) {
        new Thread(() -> {
            String said = "✅ 已存到手機";
            try (InputStream in = new FileInputStream(from);
                 OutputStream out = getContentResolver().openOutputStream(to, "wt")) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            } catch (IOException | RuntimeException e) {
                said = "存不進去：" + e.getMessage();
            }
            final String shown = said;
            runOnUiThread(() -> {
                Toast.makeText(this, shown, Toast.LENGTH_LONG).show();
                finish();
            });
        }, "km-save").start();
    }

    private void read(Uri uri) {
        new Thread(() -> {
            String text = "";
            String error = "";
            // Only what another app or the picker hands over; never one of this app's own files by its path.
            if (!"content".equals(uri.getScheme())) {
                error = "這個檔案打不開";
            } else {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    text = decode(bytes(in));
                } catch (IOException | RuntimeException e) {
                    error = e.getMessage() == null ? "這個檔案打不開" : e.getMessage();
                }
            }
            final List<EventWriter.Draft> drafts = error.isEmpty()
                    ? ImportDialog.parse(this, text) : new ArrayList<>();
            final Set<Integer> have = ImportDialog.already(this, drafts);
            final String why = !error.isEmpty() ? error : "檔案裡找不到行程。\n\n可以匯入：\n• .ics 行事曆檔\n"
                    + "• .csv 試算表，要有「日期」和「標題」（或班別、航班）欄\n\nPDF、照片和 .xlsx 讀不了；"
                    + "Excel 請先「另存新檔 → CSV」。";
            runOnUiThread(() -> {
                if (Screens.isGone(this)) return;
                if (drafts.isEmpty()) {
                    AlertDialog d = new AlertDialog.Builder(this, AppTheme.dialogTheme(this))
                            .setTitle("沒有匯入").setMessage(why).setPositiveButton("好", null).create();
                    d.setOnDismissListener(x -> finish());
                    d.show();
                } else {
                    ImportDialog.show(this, AppTheme.of(this), drafts, have, this::finish);
                }
            });
        }, "km-import").start();
    }

    private static byte[] bytes(InputStream in) throws IOException {
        if (in == null) throw new IOException("這個檔案打不開");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("檔案太大（上限 8 MB）");
        }
        return out.toByteArray();
    }

    /** UTF-8, or else Big5, which Excel in Taiwan writes. */
    static String decode(byte[] bytes) {
        int mark = bytes.length < 2 ? 0 : (bytes[0] & 0xFF) << 8 | bytes[1] & 0xFF;
        if (mark == 0xFFFE || mark == 0xFEFF) {
            return new String(bytes, StandardCharsets.UTF_16);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("Big5"));
        }
    }
}
