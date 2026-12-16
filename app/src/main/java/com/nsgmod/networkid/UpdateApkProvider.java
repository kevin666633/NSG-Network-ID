package com.nsgmod.networkid;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Read-only ContentProvider serving the verified downloaded update APK to the system installer. */
public final class UpdateApkProvider extends ContentProvider {
    static final String AUTHORITY = "com.nsgmod.networkid.updateprovider";
    static final String FILE_NAME = "NSG-Network-ID-update.apk";
    static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME);
    private static final String MIME_APK = "application/vnd.android.package-archive";

    static File apkFile(Context context) {
        return new File(new File(context.getCacheDir(), "updates"), FILE_NAME);
    }

    private static boolean isTargetUri(Uri uri) {
        return uri != null && AUTHORITY.equals(uri.getAuthority())
                && ("/" + FILE_NAME).equals(uri.getPath());
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return isTargetUri(uri) ? MIME_APK : null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        if (!isTargetUri(uri) || getContext() == null) return null;
        File file = apkFile(getContext());
        if (!file.isFile()) return null;

        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = FILE_NAME;
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = file.length();
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!isTargetUri(uri) || getContext() == null) {
            throw new FileNotFoundException("Unknown URI: " + uri);
        }
        if (!"r".equals(mode)) {
            throw new SecurityException("Read-only provider");
        }
        File file = apkFile(getContext());
        if (!file.isFile()) {
            throw new FileNotFoundException("Update APK not ready");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
