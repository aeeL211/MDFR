package aeeL.MDFR;

import android.annotation.TargetApi;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

/**
 * MediaStore-backed duplicate check for Android 10+. Kept in its own class so
 * older platforms never load the API 29-only Download collection.
 */
@TargetApi(Build.VERSION_CODES.Q)
final class MediaStoreNames {

    private MediaStoreNames() {
    }

    static boolean exists(Context context, String displayName) {
        ContentResolver resolver = context.getContentResolver();
        String withSlash = Environment.DIRECTORY_DOWNLOADS + "/";
        String withoutSlash = Environment.DIRECTORY_DOWNLOADS;
        String selection = MediaStore.Downloads.DISPLAY_NAME + "=? AND ("
                + MediaStore.Downloads.RELATIVE_PATH + "=? OR "
                + MediaStore.Downloads.RELATIVE_PATH + "=?)";
        String[] args = {displayName, withSlash, withoutSlash};
        try (Cursor cursor = resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                selection,
                args,
                null)) {
            return cursor != null && cursor.getCount() > 0;
        } catch (Exception ignored) {
            // If the provider refuses the query, the download service will
            // fall back to the name it already picked.
            return false;
        }
    }
}
