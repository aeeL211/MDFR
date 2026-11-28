package aeeL.MDFR;

import android.annotation.TargetApi;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Tujuan unduhan di Android 10+. File ditulis ke koleksi Downloads lewat
 * MediaStore dengan status pending, lalu dipublikasikan setelah selesai.
 */
@TargetApi(Build.VERSION_CODES.Q)
final class MediaStoreDest {

    private MediaStoreDest() {
    }

    static DownloadService.Dest create(Context context, String name, String mime)
            throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri;
        try {
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        } catch (RuntimeException e) {
            throw new IOException("MediaStore menolak file", e);
        }
        if (uri == null) {
            throw new IOException("MediaStore menolak file");
        }

        OutputStream out;
        try {
            out = resolver.openOutputStream(uri, "w");
        } catch (Exception e) {
            resolver.delete(uri, null, null);
            throw new IOException("Tidak bisa membuka file", e);
        }
        if (out == null) {
            resolver.delete(uri, null, null);
            throw new IOException("Tidak bisa membuka file");
        }
        return new DownloadService.Dest(uri, null, out);
    }

    static void publish(Context context, Uri uri) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        try {
            context.getContentResolver().update(uri, values, null, null);
        } catch (Exception ignored) {
            // File tetap ada; hanya status pending yang gagal dibersihkan.
        }
    }

    static void delete(Context context, Uri uri) {
        try {
            context.getContentResolver().delete(uri, null, null);
        } catch (Exception ignored) {
            // Best effort.
        }
    }
}
