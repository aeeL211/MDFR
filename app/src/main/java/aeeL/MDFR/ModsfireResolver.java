package aeeL.MDFR;

import android.net.Uri;
import android.util.Base64;
import android.webkit.MimeTypeMap;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Helper kecil untuk aplikasi tanpa layar. Tautan ModsFire dinormalisasi
 * sebelum dibuka di WebView, lalu URL CDN bertanda tangan yang ditangkap
 * WebView diubah menjadi data yang dibutuhkan DownloadManager.
 */
public final class ModsfireResolver {

    private static final int MAX_FILE_NAME = 120;
    private static final Pattern CONTENT_DISPOSITION_PATTERN = Pattern.compile(
            "filename\\*=UTF-8''([^;]+)|filename=\"?([^\";]+)\"?",
            Pattern.CASE_INSENSITIVE);

    private ModsfireResolver() {
    }

    public static final class Result {
        public final String url;
        public final String fileName;
        public final String mimeType;

        Result(String url, String fileName, String mimeType) {
            this.url = url;
            this.fileName = fileName;
            this.mimeType = mimeType;
        }
    }

    /**
     * Mengubah tautan apa pun dari modsfire.com menjadi halaman awal yang
     * ringkas, misalnya {@code https://modsfire.com/qtRMJ0PmV40t0C1}.
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (!text.contains("://")) {
            text = "https://" + text;
        }
        Uri uri = Uri.parse(text);
        String scheme = uri.getScheme();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) {
            return null;
        }
        host = host.toLowerCase(Locale.US);
        if (host.startsWith("www.")) {
            host = host.substring(4);
        }
        if (!"modsfire.com".equals(host)) {
            return null;
        }
        List<String> segments = uri.getPathSegments();
        if (segments.isEmpty()) {
            return null;
        }
        String id = segments.get(segments.size() - 1);
        if (id == null || !id.matches("[A-Za-z0-9]+")) {
            return null;
        }
        return "https://modsfire.com/" + id;
    }

    public static Result fromDirectUrl(
            String url, String contentDisposition, String mimeType) {
        if (url == null || !url.startsWith("https://")) {
            throw new IllegalArgumentException("Bukan tautan HTTPS");
        }

        String fileName = parseContentDisposition(contentDisposition);
        if (fileName == null) {
            fileName = parseNameFromUrl(url);
        }
        if (fileName == null) {
            fileName = "modsfire-file";
        }

        String mime = cleanMime(mimeType);
        if (mime == null || "application/octet-stream".equals(mime)) {
            String byName = mimeFromName(fileName);
            if (byName != null) {
                mime = byName;
            }
        }
        if (mime == null) {
            mime = "application/octet-stream";
        }

        if (!hasExtension(fileName)) {
            String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (extension != null && !extension.isEmpty()) {
                fileName = fileName + "." + extension;
            }
        }

        String safeName = sanitizeFileName(fileName);
        if (safeName == null) {
            safeName = "modsfire-file";
        }
        return new Result(url, safeName, mime);
    }

    private static String parseContentDisposition(String header) {
        if (header == null) {
            return null;
        }
        Matcher matcher = CONTENT_DISPOSITION_PATTERN.matcher(header);
        if (!matcher.find()) {
            return null;
        }
        String raw = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return sanitizeFileName(Uri.decode(raw.trim()));
    }

    private static String parseNameFromUrl(String url) {
        Uri uri = Uri.parse(url);
        String last = uri.getLastPathSegment();
        if ("d.php".equals(last)) {
            String encoded = uri.getQueryParameter("p");
            if (encoded != null) {
                String decoded = decodeStoragePath(encoded);
                if (decoded != null) {
                    return sanitizeFileName(decoded);
                }
            }
        }
        if (last == null || last.isEmpty() || "d.php".equals(last)) {
            return null;
        }
        return sanitizeFileName(Uri.decode(last));
    }

    /**
     * Parameter {@code p} pada r1.modsfire.com berisi base64 dari path storage,
     * misalnya {@code storage/36168/560519/Nama File.zip}. Dipakai sebagai
     * cadangan kalau yang tertangkap adalah URL perantara, bukan URL R2.
     */
    private static String decodeStoragePath(String encoded) {
        try {
            // Uri.getQueryParameter menafsirkan '+' sebagai spasi.
            byte[] bytes = Base64.decode(encoded.replace(' ', '+'), Base64.DEFAULT);
            String decoded = new String(bytes, StandardCharsets.UTF_8);
            int slash = decoded.lastIndexOf('/');
            String name = slash >= 0 ? decoded.substring(slash + 1) : decoded;
            return name.isEmpty() ? null : name;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String sanitizeFileName(String input) {
        if (input == null) {
            return null;
        }
        String name = input.trim();
        if (name.isEmpty()) {
            return null;
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        name = name.replaceAll("\\s+", " ").trim();
        while (name.endsWith(".") || name.endsWith(" ")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        if (name.length() > MAX_FILE_NAME) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 && name.length() - dot <= 12
                    ? name.substring(dot) : "";
            String base = extension.isEmpty() ? name : name.substring(0, dot);
            int maxBase = Math.max(1, MAX_FILE_NAME - extension.length());
            name = base.substring(0, Math.min(base.length(), maxBase)) + extension;
        }
        return name;
    }

    private static boolean hasExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 && name.length() - dot <= 12;
    }

    private static String mimeFromName(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        String extension = name.substring(dot + 1).toLowerCase(Locale.US);
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
    }

    private static String cleanMime(String contentType) {
        if (contentType == null) {
            return null;
        }
        int semicolon = contentType.indexOf(';');
        String mime = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
        return mime.isEmpty() ? null : mime;
    }
}
