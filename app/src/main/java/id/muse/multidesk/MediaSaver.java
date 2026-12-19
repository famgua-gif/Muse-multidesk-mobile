package id.muse.multidesk;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.OutputStream;

// Every download lands in the shared gallery: Pictures/Muse, Movies/Muse or
// Downloads/Muse. MediaStore needs no storage permission on API 29+, which is
// the app's minSdk, so there is no runtime prompt in the download path.
final class MediaSaver {
  private MediaSaver() {
  }

  static final class Sink {
    final Uri uri;
    final OutputStream out;
    final String displayName;

    Sink(Uri uri, OutputStream out, String displayName) {
      this.uri = uri;
      this.out = out;
      this.displayName = displayName;
    }
  }

  static Sink open(Context ctx, String displayName, String mime) throws IOException {
    String type = mime == null ? "" : mime.toLowerCase();
    Uri collection;
    String relative;
    if (type.startsWith("image/")) {
      collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
      relative = Environment.DIRECTORY_PICTURES + "/Muse";
    } else if (type.startsWith("video/")) {
      collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
      relative = Environment.DIRECTORY_MOVIES + "/Muse";
    } else {
      collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
      relative = Environment.DIRECTORY_DOWNLOADS + "/Muse";
    }
    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
    values.put(MediaStore.MediaColumns.MIME_TYPE, type.isEmpty() ? "application/octet-stream" : type);
    values.put(MediaStore.MediaColumns.RELATIVE_PATH, relative);
    // The entry stays hidden from the gallery until finish() clears the flag,
    // so a half-written video never shows up as a broken item.
    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
    ContentResolver cr = ctx.getContentResolver();
    Uri uri = cr.insert(collection, values);
    if (uri == null) throw new IOException("MediaStore menolak entri");
    OutputStream out = cr.openOutputStream(uri, "w");
    if (out == null) {
      cr.delete(uri, null, null);
      throw new IOException("tidak bisa membuka file");
    }
    return new Sink(uri, out, displayName);
  }

  static void finish(Context ctx, Sink sink) throws IOException {
    sink.out.flush();
    sink.out.close();
    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.IS_PENDING, 0);
    ctx.getContentResolver().update(sink.uri, values, null, null);
  }

  static void abort(Context ctx, Sink sink) {
    try {
      sink.out.close();
    } catch (Exception ignored) {
    }
    try {
      ctx.getContentResolver().delete(sink.uri, null, null);
    } catch (Exception ignored) {
    }
  }
}
