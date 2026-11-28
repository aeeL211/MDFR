package aeeL.MDFR;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Tujuan unduhan untuk Android 9 ke bawah, yang masih menulis langsung ke
 * folder Download publik. Setelah selesai, file didaftarkan ke MediaStore
 * supaya bisa dibuka dari notifikasi.
 */
final class LegacyDest {

    private LegacyDest() {
    }

    @SuppressWarnings("deprecation")
    static DownloadService.Dest create(Context context, String name, String mime)
            throws IOException {
        File dir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Folder Download tidak tersedia");
        }
        File file = new File(dir, name);
        if (file.exists()) {
            throw new IOException("Nama file sudah dipakai");
        }
        return new DownloadService.Dest(null, file, new FileOutputStream(file));
    }

    @SuppressWarnings("deprecation")
    static Uri publish(Context context, File file, String name, String mime) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Files.FileColumns.DATA, file.getAbsolutePath());
        values.put(MediaStore.Files.FileColumns.DISPLAY_NAME, name);
        values.put(MediaStore.Files.FileColumns.MIME_TYPE, mime);
        try {
            return context.getContentResolver().insert(
                    MediaStore.Files.getContentUri("external"), values);
        } catch (Exception e) {
            return null;
        }
    }
}
