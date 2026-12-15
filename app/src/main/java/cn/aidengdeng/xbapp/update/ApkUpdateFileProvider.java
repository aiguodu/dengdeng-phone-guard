package cn.aidengdeng.xbapp.update;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.TextUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Lightweight zero-dependency ContentProvider exposing downloaded APK files strictly inside
 * <cacheDir>/updates/*.apk for Android 8.0+ PackageInstaller via content:// URI.
 */
public class ApkUpdateFileProvider extends ContentProvider {
    private static final String UPDATES_SUBDIR = "updates";
    private static final String MIME_APK = "application/vnd.android.package-archive";
    private static final String[] DEFAULT_COLUMNS = new String[]{
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE
    };

    public static String getAuthority(Context context) {
        return context.getPackageName() + ".apkupdateprovider";
    }

    public static File getUpdatesDir(Context context) {
        File dir = new File(context.getCacheDir(), UPDATES_SUBDIR);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static Uri getUriForApk(Context context, File apkFile) {
        return new Uri.Builder()
                .scheme("content")
                .authority(getAuthority(context))
                .appendPath(apkFile.getName())
                .build();
    }

    private File resolveApkFile(Uri uri) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null || uri == null) {
            throw new FileNotFoundException("Missing provider context or URI");
        }
        String fileName = uri.getLastPathSegment();
        if (TextUtils.isEmpty(fileName)
                || fileName.contains("/")
                || fileName.contains("\\")
                || fileName.contains("..")
                || !fileName.toLowerCase().endsWith(".apk")) {
            throw new FileNotFoundException("Invalid APK file segment");
        }
        File rootDir = getUpdatesDir(ctx);
        File target = new File(rootDir, fileName);
        try {
            String rootCanonical = rootDir.getCanonicalPath();
            String targetCanonical = target.getCanonicalPath();
            if (!targetCanonical.startsWith(rootCanonical + File.separator)) {
                throw new FileNotFoundException("Path traversal rejected");
            }
        } catch (IOException e) {
            throw new FileNotFoundException("Failed to resolve canonical APK path");
        }
        if (!target.exists() || !target.isFile()) {
            throw new FileNotFoundException("APK not found: " + fileName);
        }
        return target;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolveApkFile(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] cols = (projection != null && projection.length > 0) ? projection : DEFAULT_COLUMNS;
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = file.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return MIME_APK;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new SecurityException("Read-only APK provider");
        }
        File file = resolveApkFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
