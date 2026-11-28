package aeeL.MDFR;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tanpa layar. Aktivitas transparan ini menerima tautan ModsFire dari intent
 * VIEW, share text, atau clipboard, lalu menyerahkan URL CDN bertanda tangan
 * ke {@link DownloadService}.
 *
 * <p>Alurnya sengaja tidak menekan tombol apa pun. WebView hanya dipakai untuk
 * mendapatkan cookie sesi dari halaman file, lalu langsung membuka
 * {@code /d/{id}}. Halaman itu mengalihkan ke CDN dan URL akhirnya ditangkap
 * oleh {@link Client}. Dengan begitu tidak ada lagi ketergantungan pada tombol
 * "Generate Link" yang bisa berubah kapan saja.
 */
public final class MainActivity extends Activity {

    private static final String TAG = "MDFR";
    private static final int REQUEST_STORAGE = 1001;
    private static final int REQUEST_NOTIFICATIONS = 1002;

    /** Setelah waktu ini, halaman ditampilkan supaya pengguna bisa membantu. */
    private static final long SHOW_WEB_DELAY_MS = 10_000L;

    /** Jeda sebelum mencoba /d/{id} lagi kalau server mengembalikan ke halaman file. */
    private static final long DIRECT_RETRY_MS = 2_000L;

    private static final int MAX_DIRECT_ATTEMPTS = 3;
    private static final int MAX_LOAD_RETRIES = 2;

    private static final int STATE_PRE = 0;
    private static final int STATE_DIRECT = 1;

    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)(?:https?://)?(?:www\\.)?modsfire\\.com/[^\\s<>\"']+");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable showWebRunnable = () -> showWeb(false);
    private final Runnable retryRunnable = this::loadDirect;

    private String pendingUrl;
    private String fileId;
    private String userAgent;
    private FrameLayout webContainer;
    private WebView webView;
    private boolean active;
    private boolean webVisible;
    private boolean waitingClipboard;
    private int state = STATE_PRE;
    private int directAttempts;
    private int loadRetries;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = extractUrl(intent);
        if (url != null) {
            if (active) {
                active = false;
                cleanup();
            }
            begin(url);
        } else if (!active) {
            handleIntent(intent);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && waitingClipboard && !active) {
            waitingClipboard = false;
            startFromClipboard();
        }
    }

    private void handleIntent(Intent intent) {
        String url = extractUrl(intent);
        if (url != null) {
            begin(url);
            return;
        }
        if (hasWindowFocus()) {
            startFromClipboard();
        } else {
            waitingClipboard = true;
        }
    }

    private void startFromClipboard() {
        String url = readClipboard();
        if (url == null) {
            toast(R.string.toast_copy_link);
            finish();
            return;
        }
        begin(url);
    }

    private void begin(String url) {
        if (needsStoragePermission()) {
            pendingUrl = url;
            requestPermissions(
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_STORAGE);
            return;
        }
        if (needsNotificationPermission()) {
            pendingUrl = url;
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
            return;
        }
        start(url);
    }

    @Override
    protected void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void start(String url) {
        if (active) {
            return;
        }
        String id = Uri.parse(url).getLastPathSegment();
        if (id == null || !id.matches("[A-Za-z0-9]+")) {
            toast(R.string.toast_invalid_link);
            finish();
            return;
        }

        fileId = id;
        state = STATE_PRE;
        directAttempts = 0;
        loadRetries = 0;
        webVisible = false;
        active = true;
        toast(R.string.toast_preparing);

        try {
            webContainer = new FrameLayout(this);
            webContainer.setBackgroundColor(Color.TRANSPARENT);

            webView = new WebView(this);
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setSupportMultipleWindows(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setLoadWithOverviewMode(true);
            settings.setUseWideViewPort(true);

            // Jangan mengganti User-Agent. UA WebView asli mengandung penanda
            // "; wv" dan "Version/4.0" yang diterima Cloudflare. UA Chrome
            // biasa membuat Cloudflare menampilkan tantangan "Just a moment".
            userAgent = settings.getUserAgentString();

            webView.setBackgroundColor(Color.TRANSPARENT);
            webView.setAlpha(0.01f);
            webContainer.addView(webView, new FrameLayout.LayoutParams(1, 1));
            setContentView(webContainer);

            CookieManager cookies = CookieManager.getInstance();
            cookies.setAcceptCookie(true);
            cookies.setAcceptThirdPartyCookies(webView, true);

            webView.setWebViewClient(new Client());
            webView.setDownloadListener(this::onDownloadStart);
            webView.loadUrl(preUrl());
            main.postDelayed(showWebRunnable, SHOW_WEB_DELAY_MS);
        } catch (Exception e) {
            Log.w(TAG, "WebView tidak tersedia", e);
            cleanup();
            toast(R.string.toast_failed);
            finish();
        }
    }

    private String preUrl() {
        return "https://modsfire.com/" + fileId;
    }

    private String directUrl() {
        return "https://modsfire.com/d/" + fileId;
    }

    private final class Client extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (request == null || !request.isForMainFrame()) {
                return false;
            }
            return handleUrl(request.getUrl().toString());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleUrl(url);
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (isCdn(url)) {
                enqueueLater(url, null, null);
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!active) {
                return;
            }
            if (isCdn(url)) {
                enqueueLater(url, null, null);
                return;
            }
            if (isPrePage(url)) {
                if (state == STATE_PRE) {
                    loadDirect();
                } else {
                    retryDirect();
                }
                return;
            }
            if (isDirectPage(url)) {
                checkChallenge(challenge -> {
                    if (active && challenge) {
                        showWeb(true);
                    }
                });
            }
        }

        @Override
        public void onReceivedError(
                WebView view, WebResourceRequest request, WebResourceError error) {
            if (request == null || !request.isForMainFrame() || !active) {
                return;
            }
            String failed = request.getUrl().toString();
            if (isCdn(failed)) {
                return;
            }
            if (loadRetries < MAX_LOAD_RETRIES) {
                loadRetries++;
                main.postDelayed(() -> {
                    if (active && webView != null) {
                        webView.loadUrl(failed);
                    }
                }, 1_500L);
            } else {
                showWeb(false);
            }
        }
    }

    /**
     * Halaman file sudah selesai dimuat. Cookie sesi sudah tersimpan, jadi
     * langsung minta tautan unduhannya.
     */
    private void loadDirect() {
        if (!active || webView == null) {
            return;
        }
        if (directAttempts >= MAX_DIRECT_ATTEMPTS) {
            showWeb(false);
            return;
        }
        directAttempts++;
        state = STATE_DIRECT;
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", preUrl());
        webView.loadUrl(directUrl(), headers);
    }

    private void retryDirect() {
        if (!active) {
            return;
        }
        main.removeCallbacks(retryRunnable);
        main.postDelayed(retryRunnable, DIRECT_RETRY_MS);
    }

    private void checkChallenge(ChallengeResult result) {
        if (webView == null) {
            return;
        }
        webView.evaluateJavascript(
                "(function(){"
                        + "var t=(document.title||'').toLowerCase();"
                        + "if(t.indexOf('just a moment')>=0"
                        + "||t.indexOf('attention required')>=0"
                        + "||t.indexOf('verify you are human')>=0"
                        + "||document.querySelector('#challenge-form')"
                        + "||document.querySelector('iframe[src*=\"challenges.cloudflare.com\"]')){"
                        + "return '1';}"
                        + "return '';"
                        + "})()",
                value -> {
                    if (active) {
                        result.onResult(value != null && value.contains("1"));
                    }
                });
    }

    private interface ChallengeResult {
        void onResult(boolean challenge);
    }

    private boolean handleUrl(String url) {
        if (url == null) {
            return false;
        }
        if (isCdn(url)) {
            enqueueLater(url, null, null);
            return true;
        }
        String scheme = Uri.parse(url).getScheme();
        return scheme != null
                && !"http".equalsIgnoreCase(scheme)
                && !"https".equalsIgnoreCase(scheme);
    }

    private void onDownloadStart(
            String url,
            String userAgent,
            String contentDisposition,
            String mimeType,
            long contentLength) {
        if (url != null && !url.isEmpty()) {
            enqueueLater(url, contentDisposition, mimeType);
        }
    }

    private void enqueueLater(String url, String contentDisposition, String mimeType) {
        main.post(() -> enqueue(url, contentDisposition, mimeType));
    }

    private void enqueue(String url, String contentDisposition, String mimeType) {
        if (!active) {
            return;
        }

        // Cookie harus dibaca sebelum WebView dihancurkan.
        String cookie = CookieManager.getInstance().getCookie("https://modsfire.com");
        String ua = userAgent;
        boolean signed = isCdn(url);

        active = false;
        try {
            ModsfireResolver.Result result =
                    ModsfireResolver.fromDirectUrl(url, contentDisposition, mimeType);
            String referer = signed ? null : directUrl();
            DownloadService.start(
                    getApplicationContext(), result, cookie, referer, ua);
            toast(getString(R.string.toast_started, result.fileName));
        } catch (RuntimeException e) {
            Log.w(TAG, "Gagal memulai unduhan", e);
            toast(R.string.toast_failed);
        } finally {
            cleanup();
            finish();
        }
    }

    private static boolean isCdn(String url) {
        if (url == null) {
            return false;
        }
        if (url.contains("X-Amz-Signature=")) {
            return true;
        }
        String host = host(Uri.parse(url));
        return host != null && host.endsWith("cloudflarestorage.com");
    }

    private boolean isPrePage(String url) {
        Uri uri = Uri.parse(url);
        if (!"modsfire.com".equals(host(uri))) {
            return false;
        }
        List<String> segments = uri.getPathSegments();
        return segments.size() == 1 && fileId.equals(segments.get(0));
    }

    private boolean isDirectPage(String url) {
        Uri uri = Uri.parse(url);
        if (!"modsfire.com".equals(host(uri))) {
            return false;
        }
        List<String> segments = uri.getPathSegments();
        return segments.size() == 2
                && "d".equals(segments.get(0))
                && fileId.equals(segments.get(1));
    }

    private static String host(Uri uri) {
        String host = uri.getHost();
        if (host == null) {
            return null;
        }
        host = host.toLowerCase(Locale.US);
        return host.startsWith("www.") ? host.substring(4) : host;
    }

    private void showWeb(boolean challenge) {
        if (!active || webView == null) {
            return;
        }
        boolean first = !webVisible;
        if (first) {
            webVisible = true;
            main.removeCallbacks(showWebRunnable);
            webView.setAlpha(1f);
            webView.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            webView.requestFocus();
            webView.bringToFront();
        }
        if (challenge) {
            toast(R.string.toast_verify_manual);
        } else if (first) {
            toast(R.string.toast_wait_manual);
        }
    }

    private void cleanup() {
        main.removeCallbacks(showWebRunnable);
        main.removeCallbacks(retryRunnable);
        if (webView != null) {
            webView.stopLoading();
            if (webContainer != null) {
                webContainer.removeView(webView);
            }
            webView.destroy();
            webView = null;
        }
        webContainer = null;
    }

    private boolean needsStoragePermission() {
        return Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    private boolean needsNotificationPermission() {
        return Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STORAGE) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                continuePending();
            } else {
                toast(R.string.toast_permission);
                finish();
            }
            return;
        }
        if (requestCode == REQUEST_NOTIFICATIONS) {
            // Notifikasi hanya untuk progres; unduhan tetap boleh jalan.
            continuePending();
        }
    }

    private void continuePending() {
        String url = pendingUrl;
        pendingUrl = null;
        if (url != null) {
            start(url);
        } else {
            finish();
        }
    }

    private String extractUrl(Intent intent) {
        if (intent == null) {
            return null;
        }
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action)) {
            Uri data = intent.getData();
            return data == null ? null : ModsfireResolver.normalize(data.toString());
        }
        if (Intent.ACTION_SEND.equals(action)) {
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            return findUrl(text == null ? null : text.toString());
        }
        if (Intent.ACTION_PROCESS_TEXT.equals(action)) {
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            return findUrl(text == null ? null : text.toString());
        }
        return null;
    }

    private String readClipboard() {
        ClipboardManager manager =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null || !manager.hasPrimaryClip()) {
            return null;
        }
        ClipData clip = manager.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return null;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        return findUrl(text == null ? null : text.toString());
    }

    private String findUrl(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = URL_PATTERN.matcher(text);
        while (matcher.find()) {
            String raw = matcher.group();
            while (!raw.isEmpty()
                    && ".,;:!?)]}>'\"".indexOf(raw.charAt(raw.length() - 1)) >= 0) {
                raw = raw.substring(0, raw.length() - 1);
            }
            String normalized = ModsfireResolver.normalize(raw);
            if (normalized != null) {
                return normalized;
            }
        }
        return null;
    }

    private void toast(int resId) {
        Toast.makeText(getApplicationContext(), resId, Toast.LENGTH_SHORT).show();
    }

    private void toast(String text) {
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_SHORT).show();
    }
}
