package aeeL.MDFR;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.Locale;

/**
 * Layanan latar depan yang mengunduh file ke folder Download.
 *
 * <p>{@code DownloadManager} sengaja tidak dipakai. Di sebagian perangkat
 * (ColorOS, MIUI, dan sejenisnya) unduhan sistem bisa berhenti di status
 * "Dijeda" tanpa alasan yang bisa dibaca aplikasi. Dengan layanan sendiri,
 * progres, kegagalan, dan validasi ukuran file sepenuhnya dikendalikan di sini.
 */
public final class DownloadService extends Service {

    private static final String TAG = "MDFR";
    private static final String CHANNEL_ID = "downloads";
    private static final int NOTIFICATION_ID = 42;
    private static final int MAX_REDIRECTS = 5;
    private static final long PROGRESS_INTERVAL_MS = 400L;
    private static final long STOP_GRACE_MS = 1_200L;

    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 11; wv) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Version/4.0 Chrome/81.0.4044.138 "
                    + "Mobile Safari/537.36";

    static final String ACTION_START = "aeeL.MDFR.action.START";
    static final String ACTION_CANCEL = "aeeL.MDFR.action.CANCEL";
    static final String EXTRA_URL = "url";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_MIME = "mime";
    static final String EXTRA_COOKIE = "cookie";
    static final String EXTRA_REFERER = "referer";
    static final String EXTRA_UA = "ua";

    private final Object lock = new Object();
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean working;
    private volatile boolean cancelled;
    private volatile HttpURLConnection activeConnection;

    private final Runnable stopRunnable = () -> {
        synchronized (lock) {
            if (working || !queue.isEmpty()) {
                return;
            }
        }
        stopForegroundDetach();
        stopSelf();
    };

    static void start(
            Context context,
            ModsfireResolver.Result result,
            String cookie,
            String referer,
            String userAgent) {
        Intent intent = new Intent(context, DownloadService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_URL, result.url);
        intent.putExtra(EXTRA_NAME, result.fileName);
        intent.putExtra(EXTRA_MIME, result.mimeType);
        intent.putExtra(EXTRA_COOKIE, cookie);
        intent.putExtra(EXTRA_REFERER, referer);
        intent.putExtra(EXTRA_UA, userAgent);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_CANCEL.equals(intent.getAction())) {
            cancelled = true;
            return START_NOT_STICKY;
        }

        Job job = Job.from(intent);
        if (job == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        startForegroundCompat(progressNotification(job, job.name, 0, 0, true));
        main.removeCallbacks(stopRunnable);
        synchronized (lock) {
            queue.add(job);
            if (!working) {
                working = true;
                new Thread(this::work, "mdfr-download").start();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        cancelled = true;
        HttpURLConnection connection = activeConnection;
        if (connection != null) {
            connection.disconnect();
        }
        super.onDestroy();
    }

    private void work() {
        while (true) {
            Job job;
            synchronized (lock) {
                job = queue.poll();
                if (job == null) {
                    working = false;
                    break;
                }
            }
            runJob(job);
        }
        main.postDelayed(stopRunnable, STOP_GRACE_MS);
    }

    private void runJob(Job job) {
        if (cancelled) {
            cancelled = false;
            notifyResult(job, job.name, job.mime, null, false, null);
            return;
        }

        HttpURLConnection connection = null;
        Dest dest = null;
        boolean success = false;
        String error = null;
        String name = job.name;
        String mime = job.mime;
        long written = 0;
        long total = -1;

        try {
            connection = openWithRedirects(job);
            activeConnection = connection;
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK && code != 206) {
                throw new IOException("HTTP " + code);
            }
            String encoding = connection.getHeaderField("Content-Encoding");
            if (encoding != null && !"identity".equalsIgnoreCase(encoding)) {
                throw new IOException("Encoding tidak didukung");
            }
            total = connection.getContentLengthLong();
            String contentType = cleanMime(connection.getContentType());
            if (contentType != null && !"application/octet-stream".equals(contentType)) {
                mime = contentType;
            }
            if (name == null || name.isEmpty()) {
                name = parseContentDisposition(
                        connection.getHeaderField("Content-Disposition"));
            }
            if (name == null || name.isEmpty()) {
                name = DownloadNames.fromUrl(connection.getURL().toString());
            }
            if (name == null || name.isEmpty()) {
                name = "modsfire-file";
            }
            name = DownloadNames.uniqueName(this, name);
            if (mime == null || mime.isEmpty()) {
                mime = DownloadNames.mimeFromName(name);
            }

            updateProgress(job, name, 0, total, true);
            dest = createDest(name, mime);

            if (cancelled) {
                throw new CancelledException();
            }

            try (InputStream in = new BufferedInputStream(
                    connection.getInputStream(), 64 * 1024)) {
                byte[] buffer = new byte[64 * 1024];
                int read = in.read(buffer);
                if (read > 0) {
                    if (looksLikeChallenge(buffer, read, name)) {
                        throw new IOException("Cloudflare menolak unduhan");
                    }
                    dest.out.write(buffer, 0, read);
                    written = read;
                    updateProgress(job, name, written, total, false);
                }
                long lastUpdate = SystemClock.elapsedRealtime();
                while ((read = in.read(buffer)) != -1) {
                    if (cancelled) {
                        throw new CancelledException();
                    }
                    dest.out.write(buffer, 0, read);
                    written += read;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastUpdate >= PROGRESS_INTERVAL_MS) {
                        updateProgress(job, name, written, total, false);
                        lastUpdate = now;
                    }
                }
            }

            dest.out.flush();
            dest.out.close();
            if (written == 0) {
                throw new IOException("File kosong");
            }
            if (total > 0 && written != total) {
                throw new IOException("Ukuran tidak cocok");
            }
            success = true;
        } catch (CancelledException e) {
            cancelled = false;
            error = null;
        } catch (Exception e) {
            error = e.getMessage();
            if (error == null || error.isEmpty()) {
                error = e.getClass().getSimpleName();
            }
            Log.w(TAG, "Unduhan gagal: " + job.url, e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            activeConnection = null;
            if (dest != null) {
                try {
                    dest.out.close();
                } catch (Exception ignored) {
                    // Already closed above, or the stream failed.
                }
                if (!success) {
                    deleteDest(dest);
                }
            }
        }

        try {
            if (success) {
                publishDest(dest, name, mime);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Gagal mempublikasikan file", e);
        }
        try {
            notifyResult(job, name, mime, dest, success, error);
        } catch (RuntimeException e) {
            Log.w(TAG, "Gagal menampilkan notifikasi", e);
        }
    }

    private HttpURLConnection openWithRedirects(Job job) throws IOException {
        String url = job.url;
        URL current = new URL(url);
        boolean modsfire = "modsfire.com".equals(baseDomain(current.getHost()));
        String cookie = modsfire ? job.cookie : null;
        String referer = modsfire ? job.referer : null;

        HttpURLConnection connection = null;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (cancelled) {
                throw new CancelledException();
            }
            connection = open(current.toString(), cookie, referer, job.userAgent);
            int code = connection.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("Pengalihan tanpa tujuan");
                }
                URL next = new URL(current, location);
                if (!baseDomain(next.getHost()).equals(baseDomain(current.getHost()))) {
                    cookie = null;
                    referer = null;
                }
                current = next;
                continue;
            }
            return connection;
        }
        if (connection != null) {
            connection.disconnect();
        }
        throw new IOException("Terlalu banyak pengalihan");
    }

    private HttpURLConnection open(
            String url, String cookie, String referer, String userAgent) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(30_000);
        connection.setReadTimeout(60_000);
        connection.setRequestProperty(
                "User-Agent",
                userAgent == null || userAgent.isEmpty() ? DEFAULT_UA : userAgent);
        connection.setRequestProperty("Accept", "*/*");
        connection.setRequestProperty("Accept-Encoding", "identity");
        if (cookie != null && !cookie.isEmpty()) {
            connection.setRequestProperty("Cookie", cookie);
        }
        if (referer != null && !referer.isEmpty()) {
            connection.setRequestProperty("Referer", referer);
        }
        return connection;
    }

    private Dest createDest(String name, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            return MediaStoreDest.create(this, name, mime);
        }
        return LegacyDest.create(this, name, mime);
    }

    private void publishDest(Dest dest, String name, String mime) {
        if (dest.uri != null) {
            MediaStoreDest.publish(this, dest.uri);
            dest.openUri = dest.uri;
        } else if (dest.file != null) {
            dest.openUri = LegacyDest.publish(this, dest.file, name, mime);
        }
    }

    private void deleteDest(Dest dest) {
        if (dest.uri != null) {
            MediaStoreDest.delete(this, dest.uri);
        } else if (dest.file != null) {
            //noinspection ResultOfMethodCallIgnored
            dest.file.delete();
        }
    }

    private Notification progressNotification(
            Job job, String name, long written, long total, boolean preparing) {
        int percent = total > 0
                ? (int) Math.min(100L, written * 100L / total)
                : 0;
        String title = name == null || name.isEmpty() ? job.name : name;
        if (title == null || title.isEmpty()) {
            title = getString(R.string.app_name);
        }
        Notification.Builder builder = builder()
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(preparing
                        ? getString(R.string.notif_preparing)
                        : progressText(written, total))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent, preparing || total <= 0)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        builder.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_cancel),
                cancelIntent()).build());
        return builder.build();
    }

    private void updateProgress(
            Job job, String name, long written, long total, boolean preparing) {
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        manager.notify(
                NOTIFICATION_ID,
                progressNotification(job, name, written, total, preparing));
    }

    private void notifyResult(
            Job job,
            String name,
            String mime,
            Dest dest,
            boolean success,
            String error) {
        String title = name == null || name.isEmpty() ? job.name : name;
        if (title == null || title.isEmpty()) {
            title = getString(R.string.app_name);
        }
        String text;
        if (success) {
            text = getString(R.string.notif_done);
        } else if (error == null) {
            text = getString(R.string.notif_cancelled);
        } else {
            text = getString(R.string.notif_failed, error);
        }

        Notification.Builder builder = builder()
                .setSmallIcon(success
                        ? android.R.drawable.stat_sys_download_done
                        : android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(false)
                .setAutoCancel(true);

        if (success && dest != null && dest.openUri != null) {
            PendingIntent open = openIntent(dest.openUri, mime);
            if (open != null) {
                builder.setContentIntent(open);
                builder.addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_view,
                        getString(R.string.notif_open),
                        open).build());
            }
        }

        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, builder.build());
        }
    }

    private Notification.Builder builder() {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(this, CHANNEL_ID);
        }
        return new Notification.Builder(this);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notif_channel_desc));
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private PendingIntent cancelIntent() {
        Intent intent = new Intent(this, DownloadService.class).setAction(ACTION_CANCEL);
        return PendingIntent.getService(
                this,
                1,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent openIntent(Uri uri, String mime) {
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime == null ? "application/octet-stream" : mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(
                this,
                2,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void stopForegroundDetach() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_DETACH);
        } else {
            stopForeground(false);
        }
    }

    private String progressText(long written, long total) {
        if (total > 0) {
            return getString(R.string.notif_progress, formatBytes(written), formatBytes(total));
        }
        return getString(R.string.notif_bytes, formatBytes(written));
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.US, "%.1f MB", mb);
        }
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private static String cleanMime(String contentType) {
        if (contentType == null) {
            return null;
        }
        int semicolon = contentType.indexOf(';');
        String mime = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
        return mime.isEmpty() ? null : mime;
    }

    private static String parseContentDisposition(String header) {
        if (header == null) {
            return null;
        }
        String lower = header.toLowerCase(Locale.US);
        int star = lower.indexOf("filename*=");
        if (star >= 0) {
            String value = header.substring(star + "filename*=".length()).trim();
            int semicolon = value.indexOf(';');
            if (semicolon >= 0) {
                value = value.substring(0, semicolon);
            }
            int quote = value.indexOf("''");
            if (quote >= 0) {
                value = value.substring(quote + 2);
            }
            try {
                return DownloadNames.sanitize(
                        java.net.URLDecoder.decode(value.trim(), "UTF-8"));
            } catch (Exception ignored) {
                // Fall through to the plain filename below.
            }
        }
        int plain = lower.indexOf("filename=");
        if (plain >= 0) {
            String value = header.substring(plain + "filename=".length()).trim();
            int semicolon = value.indexOf(';');
            if (semicolon >= 0) {
                value = value.substring(0, semicolon);
            }
            value = value.trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            return DownloadNames.sanitize(value);
        }
        return null;
    }

    private static boolean looksLikeChallenge(byte[] buffer, int length, String name) {
        String lowerName = name == null ? "" : name.toLowerCase(Locale.US);
        if (lowerName.endsWith(".html") || lowerName.endsWith(".htm")) {
            return false;
        }
        String head = new String(
                buffer, 0, Math.min(length, 1024), java.nio.charset.StandardCharsets.UTF_8)
                .toLowerCase(Locale.US);
        return head.contains("just a moment")
                || head.contains("attention required")
                || head.contains("cf-challenge")
                || head.contains("challenges.cloudflare.com");
    }

    private static String baseDomain(String host) {
        if (host == null) {
            return "";
        }
        String lower = host.toLowerCase(Locale.US);
        String[] parts = lower.split("\\.");
        if (parts.length < 2) {
            return lower;
        }
        return parts[parts.length - 2] + "." + parts[parts.length - 1];
    }

    static final class Dest {
        final Uri uri;
        final File file;
        final OutputStream out;
        Uri openUri;

        Dest(Uri uri, File file, OutputStream out) {
            this.uri = uri;
            this.file = file;
            this.out = out;
        }
    }

    private static final class Job {
        final String url;
        final String name;
        final String mime;
        final String cookie;
        final String referer;
        final String userAgent;

        private Job(
                String url,
                String name,
                String mime,
                String cookie,
                String referer,
                String userAgent) {
            this.url = url;
            this.name = name;
            this.mime = mime;
            this.cookie = cookie;
            this.referer = referer;
            this.userAgent = userAgent;
        }

        static Job from(Intent intent) {
            String url = intent.getStringExtra(EXTRA_URL);
            if (url == null || url.isEmpty()) {
                return null;
            }
            return new Job(
                    url,
                    intent.getStringExtra(EXTRA_NAME),
                    intent.getStringExtra(EXTRA_MIME),
                    intent.getStringExtra(EXTRA_COOKIE),
                    intent.getStringExtra(EXTRA_REFERER),
                    intent.getStringExtra(EXTRA_UA));
        }
    }

    private static final class CancelledException extends IOException {
    }
}
