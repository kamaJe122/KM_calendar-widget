package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Transparent screen that asks the camera or a file picker for something to attach. It stores the result itself,
 * so nothing is lost when the calendar was closed to make room for the camera.
 */
public class AttachActivity extends Activity {

    static final String CAMERA = "camera";
    static final String PHOTOS = "photos";
    static final String FILES = "files";
    private static final String EXTRA_KIND = "kind";
    private static final String EXTRA_KEY = "key";
    private static final String EXTRA_PAGE = "page";
    private static final String STATE_SHOT = "shot";

    private String shot = "";

    /** @param notionPageId where to upload the files as well, or "" */
    static void start(Activity from, String kind, String key, String notionPageId) {
        from.startActivity(new Intent(from, AttachActivity.class)
                .putExtra(EXTRA_KIND, kind).putExtra(EXTRA_KEY, key).putExtra(EXTRA_PAGE, notionPageId));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            shot = state.getString(STATE_SHOT, "");
            return;
        }
        String kind = getIntent().getStringExtra(EXTRA_KIND);
        Intent ask;
        if (CAMERA.equals(kind)) {
            shot = "s" + System.currentTimeMillis() + ".jpg";
            Uri uri = AttachProvider.uri(this, "shot", shot);
            ask = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ask.setClipData(ClipData.newRawUri("", uri));
        } else {
            boolean photos = PHOTOS.equals(kind);
            ask = new Intent(photos ? Intent.ACTION_GET_CONTENT : Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType(photos ? "image/*" : "*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(ask, 1);
        } catch (RuntimeException e) {
            Toast.makeText(this, CAMERA.equals(kind) ? "找不到相機 App" : "找不到可以選檔案的 App", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(STATE_SHOT, shot);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        final File taken = shot.isEmpty() ? null : AttachProvider.shot(this, shot);
        final List<Uri> sources = new ArrayList<>();
        if (result == RESULT_OK && taken != null) {
            if (taken.length() > 0) sources.add(AttachProvider.uri(this, "shot", shot));
        } else if (result == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            for (int i = 0; clip != null && i < clip.getItemCount(); i++) sources.add(clip.getItemAt(i).getUri());
            if (clip == null && data.getData() != null) sources.add(data.getData());
        }
        final String key = getIntent().getStringExtra(EXTRA_KEY);
        final String page = getIntent().getStringExtra(EXTRA_PAGE);
        new Thread(() -> {
            String error = "";
            for (Uri uri : sources) {
                try {
                    Attachments.Item item = Attachments.add(this, key, uri, taken != null);
                    if (page != null && !page.isEmpty()) Attachments.upload(this, key, item, page);
                } catch (Exception e) {
                    error = e.getMessage() == null ? "檔案存不進去" : e.getMessage();
                }
            }
            if (taken != null) taken.delete();
            final String shown = error;
            runOnUiThread(() -> {
                if (!shown.isEmpty()) Toast.makeText(this, "沒有加入：" + shown, Toast.LENGTH_LONG).show();
                finish();
            });
        }, "km-attach").start();
    }
}
