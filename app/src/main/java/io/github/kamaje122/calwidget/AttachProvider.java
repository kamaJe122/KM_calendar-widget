package io.github.kamaje122.calwidget;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.regex.Pattern;

/** Hands one attachment to another app: to show it, or for the camera to put a new photo in. */
public final class AttachProvider extends ContentProvider {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]+\\.[A-Za-z0-9]+");

    static Uri uri(Context context, String kind, String name) {
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".attach")
                .appendPath(kind).appendPath(name).build();
    }

    static File shot(Context context, String name) {
        File dir = new File(context.getCacheDir(), "shot");
        dir.mkdirs();
        return new File(dir, name);
    }

    /** A file written for the user to save or send; the folder never holds more than the last one. */
    static File export(Context context, String name) {
        File dir = new File(context.getCacheDir(), "export");
        dir.mkdirs();
        return new File(dir, NAME.matcher(name).matches() ? name : "invalid");
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        List<String> path = uri.getPathSegments();
        if (path.size() != 2 || !NAME.matcher(path.get(1)).matches()) {
            throw new FileNotFoundException("Invalid path");
        }
        Context context = getContext();
        if ("shot".equals(path.get(0))) return shot(context, path.get(1));
        if ("export".equals(path.get(0))) return export(context, path.get(1));
        if ("attach".equals(path.get(0))) return new File(Attachments.dir(context), path.get(1));
        throw new FileNotFoundException("Invalid path");
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        boolean camera = "shot".equals(uri.getPathSegments().get(0));
        if (!camera && !"r".equals(mode)) throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        String ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString());
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return type == null ? "application/octet-stream" : type;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        File file;
        try {
            file = resolve(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor c = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = file.getName();
            else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = file.length();
        }
        c.addRow(row);
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
