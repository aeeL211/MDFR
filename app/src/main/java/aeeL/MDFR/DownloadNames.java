package aeeL.MDFR;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.util.Locale;

/**
 * Nama file unik untuk folder Download. File kedua dan seterusnya menjadi
 * {@code nama (1).ext}, {@code nama (2).ext}, dan seterusnya.
 */
final class DownloadNames {

    private DownloadNames() {
    }

    static String uniqueName(Context context, String original) {
        String name = sanitize(original);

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

    private static boolean exists(Context context, String name) {
        if (Build.VERSION.SDK_INT >= 29) {
            return MediaStoreNames.exists(context, name);
        }
        File downloads = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        return new File(downloads, name).exists();
    }

    static String sanitize(String input) {
        if (input == null) {
            return "modsfire-file";
        }
        String name = input.trim();
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        name = name.replaceAll("\\s+", " ").trim();
        while (name.endsWith(".") || name.endsWith(" ")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return "modsfire-file";
        }
        return name;
    }

    static String mimeFromName(String name) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String extension = name.substring(dot + 1).toLowerCase(Locale.US);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            if (mime != null) {
                return mime;
            }
        }
        return "application/octet-stream";
    }

    static String fromUrl(String url) {
        try {
            String path = new java.net.URL(url).getPath();
            int slash = path.lastIndexOf('/');
            String last = slash >= 0 ? path.substring(slash + 1) : path;
            return sanitize(Uri.decode(last));
        } catch (Exception e) {
            return null;
        }
    }
}
