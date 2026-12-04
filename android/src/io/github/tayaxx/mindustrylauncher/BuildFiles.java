package io.github.tayaxx.mindustrylauncher;

import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

public final class BuildFiles extends ContentProvider {
    static final String AUTHORITY = "io.github.tayaxx.mindustrylauncher.files";

    static Uri uri(String kind, String id) {
        return Uri.parse("content://" + AUTHORITY + "/" + kind + "/" + id);
    }

    static File apk(Context context, String id) {
        if (!id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid build job");
        return new File(new File(context.getFilesDir(), "builds"), id + ".apk");
    }

    static Uri updateUri() { return Uri.parse("content://" + AUTHORITY + "/update"); }

    static File updateApk(Context context) { return new File(context.getCacheDir(), "Mindustry-Launcher-update.apk"); }

    private static boolean isUpdate(Uri uri) { return uri.getPathSegments().equals(List.of("update")); }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (isUpdate(uri) && mode.equals("r"))
            return ParcelFileDescriptor.open(updateApk(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
        List<String> path = uri.getPathSegments();
        if (path.size() != 2 || !path.get(1).matches("[0-9a-f]{32}")) throw new FileNotFoundException();
        String id = path.get(1);
        if (path.get(0).equals("apk") && mode.equals("r"))
            return ParcelFileDescriptor.open(apk(getContext(), id), ParcelFileDescriptor.MODE_READ_ONLY);
        throw new FileNotFoundException();
    }

    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String[] fields = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor result = new MatrixCursor(fields);
        File file = isUpdate(uri) ? updateApk(getContext()) : apk(getContext(), uri.getLastPathSegment());
        Object[] values = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) {
            if (fields[i].equals(OpenableColumns.DISPLAY_NAME)) values[i] = isUpdate(uri) ? file.getName() : "Mindustry.apk";
            if (fields[i].equals(OpenableColumns.SIZE)) values[i] = file.length();
        }
        result.addRow(values);
        return result;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String query, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String query, String[] args) { throw new UnsupportedOperationException(); }
}
