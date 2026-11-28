package aeeL.MDFR;

import android.app.DownloadManager;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.IOException;

/**
 * Resolves a collision-free destination name and hands the signed URL to the
 * platform DownloadManager. The download survives the app being closed and is
 * written to the public Download folder.
 */
final class DownloadStore {

    private DownloadStore() {
    }

    static long enqueue(Context context, ModsfireResolver.Result result) throws IOException {
        return enqueue(context, result, null, null, null);
    }

    static long enqueue(
            Context context,
            ModsfireResolver.Result result,
            String referer,
            String cookie,
            String userAgent) throws IOException {
        DownloadManager manager =
                (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            throw new IOException("DownloadManager unavailable");
        }

        String fileName = uniqueName(context, result.fileName);

        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(result.url));
        request.setTitle(fileName);
        request.setDescription("MDFR");
        request.setMimeType(result.mimeType);
        request.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        request.setAllowedOverRoaming(true);
        if (Build.VERSION.SDK_INT >= 24) {
            request.setAllowedOverMetered(true);
        }

        try {
            if (referer != null && !referer.isEmpty()) {
                request.addRequestHeader("Referer", referer);
            }
            if (cookie != null && !cookie.isEmpty()) {
                request.addRequestHeader("Cookie", cookie);
            }
            if (userAgent != null && !userAgent.isEmpty()) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            return manager.enqueue(request);
        } catch (IllegalStateException | SecurityException | IllegalArgumentException e) {
            throw new IOException("Could not enqueue download", e);
        }
    }

    static String uniqueName(Context context, String original) {
        String name = original == null ? "" : original.trim();
        if (name.isEmpty()) {
            name = "modsfire-file";
        }

        int dot = name.lastIndexOf('.');
        String base = name;
        String extension = "";
        if (dot > 0 && name.length() - dot <= 12) {
            base = name.substring(0, dot);
            extension = name.substring(dot);
        }

        for (int index = 0; index < 1000; index++) {
            String candidate = index == 0
                    ? name
                    : base + " (" + index + ")" + extension;
            if (!exists(context, candidate)) {
                return candidate;
            }
        }
        return base + " (" + System.currentTimeMillis() + ")" + extension;
    }

    @SuppressWarnings("deprecation")
    private static boolean exists(Context context, String name) {
        if (Build.VERSION.SDK_INT >= 29) {
            if (MediaStoreNames.exists(context, name)) {
                return true;
            }
        } else {
            File downloads = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            if (new File(downloads, name).exists()) {
                return true;
            }
        }
        return existsInDownloadManager(context, name);
    }

    private static boolean existsInDownloadManager(Context context, String name) {
        DownloadManager manager =
                (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            return false;
        }
        try (Cursor cursor = manager.query(new DownloadManager.Query())) {
            if (cursor == null) {
                return false;
            }
            int titleIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE);
            int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            if (titleIndex < 0) {
                return false;
            }
            while (cursor.moveToNext()) {
                String title = cursor.getString(titleIndex);
                if (!name.equals(title)) {
                    continue;
                }
                if (statusIndex >= 0
                        && cursor.getInt(statusIndex) == DownloadManager.STATUS_FAILED) {
                    continue;
                }
                return true;
            }
        } catch (Exception ignored) {
            // Querying DownloadManager is best-effort; MediaStore/File already ran.
        }
        return false;
    }
}
