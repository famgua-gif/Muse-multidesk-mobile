package id.muse.multidesk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

// Serves the downloaded update APK to the system package installer. A plain
// ContentProvider is used instead of FileProvider so the app needs no AndroidX
// dependency; the provider is not exported and only grants read access through
// the install intent's FLAG_GRANT_READ_URI_PERMISSION.
public class ApkProvider extends ContentProvider {
  public static final String AUTHORITY = "id.muse.multidesk.apk";
  public static final String FILE_NAME = "update.apk";
  public static final String MIME = "application/vnd.android.package-archive";

  public static Uri uri() {
    return Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME);
  }

  public static File file(android.content.Context ctx) {
    return new File(ctx.getCacheDir(), FILE_NAME);
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public String getType(Uri uri) {
    return MIME;
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    File f = file(getContext());
    if (!f.exists()) throw new FileNotFoundException(f.getAbsolutePath());
    return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
    return null;
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    return null;
  }

  @Override
  public int delete(Uri uri, String selection, String[] selectionArgs) {
    return 0;
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
    return 0;
  }
}
