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

import java.io.IOException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tidak punya layar. Aktivitas transparan ini menerima link ModsFire dari
 * intent VIEW, share text, atau clipboard, lalu menyerahkan URL CDN ke
 * DownloadManager. Progres dan hasil muncul di notifikasi sistem.
 */
public final class MainActivity extends Activity {

    private static final String TAG = "MDFR";
    private static final int REQUEST_STORAGE = 1001;
    private static final long POLL_MS = 500L;
    private static final int MAX_POLLS = 180;
    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)(?:https?://)?(?:www\\.)?modsfire\\.com/[^\\s<>\"']+");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable pollRunnable = this::pollPage;

    private String pendingUrl;
    private FrameLayout webContainer;
    private WebView webView;
    private boolean clickedDownload;
    private boolean waitingClipboard;
    private boolean webVisible;
    private int polls;
    private boolean active;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!active) {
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
        if (id == null || id.isEmpty()) {
            toast(R.string.toast_invalid_link);
            finish();
            return;
        }

        active = true;
        toast(R.string.toast_preparing);

        try {
            webContainer = new FrameLayout(this);
            webContainer.setBackgroundColor(Color.TRANSPARENT);

            webView = new WebView(this);
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setUserAgentString(ModsfireResolver.MOBILE_USER_AGENT);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setSupportMultipleWindows(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            webView.setBackgroundColor(Color.TRANSPARENT);
            webView.setAlpha(0.01f);
            webContainer.addView(webView, new FrameLayout.LayoutParams(1, 1));
            setContentView(webContainer);

            CookieManager cookies = CookieManager.getInstance();
            cookies.setAcceptCookie(true);
            cookies.setAcceptThirdPartyCookies(webView, true);

            webView.setWebViewClient(new Client());
            webView.setDownloadListener(this::onDownloadStart);
            webView.loadUrl(url);
            schedulePoll();
        } catch (Exception e) {
            Log.w(TAG, "WebView tidak tersedia", e);
            cleanup();
            toast(R.string.toast_failed);
            finish();
        }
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
                view.stopLoading();
                enqueue(url);
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!active) {
                return;
            }
            if (isCdn(url)) {
                enqueue(url);
                return;
            }
            schedulePoll();
        }

        @Override
        public void onReceivedError(
                WebView view, WebResourceRequest request, WebResourceError error) {
            if (request != null && request.isForMainFrame()) {
                failWeb();
            }
        }
    }

    private boolean handleUrl(String url) {
        if (url == null) {
            return false;
        }
        if (isCdn(url)) {
            enqueue(url);
            return true;
        }
        String scheme = Uri.parse(url).getScheme();
        if (scheme != null
                && !"http".equalsIgnoreCase(scheme)
                && !"https".equalsIgnoreCase(scheme)) {
            return true;
        }
        return false;
    }

    private boolean isCdn(String url) {
        if (url == null) {
            return false;
        }
        if (url.contains("X-Amz-Signature=")) {
            return true;
        }
        String host = Uri.parse(url).getHost();
        return host != null
                && host.toLowerCase(Locale.US).endsWith("cloudflarestorage.com");
    }

    private void schedulePoll() {
        if (!active) {
            return;
        }
        main.removeCallbacks(pollRunnable);
        main.postDelayed(pollRunnable, POLL_MS);
    }

    private void pollPage() {
        if (!active || webView == null) {
            return;
        }
        if (polls++ >= MAX_POLLS) {
            failWeb();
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
                        + "return 'challenge';}"
                        + "var d=document.getElementById('downloadnow');"
                        + "if(d&&d.getAttribute('href')){"
                        + "if(!window.__mdfrAt){window.__mdfrAt=Date.now();}"
                        + "if(Date.now()-window.__mdfrAt<7000){return 'wait';}"
                        + "d.click();return 'now';}"
                        + "var g=document.querySelector('a.download-button');"
                        + "if(g){"
                        + "var h=g.getAttribute('href')||'';"
                        + "if(h.indexOf('/download/')===0||h.indexOf('/d/')===0){"
                        + "g.click();return 'link';}"
                        + "var b=(g.textContent||'').toLowerCase();"
                        + "if(b.indexOf('generate link')>=0){g.click();return 'gen';}"
                        + "}"
                        + "return '';"
                        + "})()",
                value -> {
                    if (!active || webView == null) {
                        return;
                    }
                    if (value != null && value.contains("challenge")) {
                        showWeb();
                    } else if (value != null
                            && value.contains("now")
                            && !clickedDownload) {
                        clickedDownload = true;
                        polls = 0;
                    } else if (value != null
                            && (value.contains("link") || value.contains("gen"))) {
                        polls = 0;
                    }
                    schedulePoll();
                });
    }

    private void showWeb() {
        if (webVisible || webView == null) {
            return;
        }
        webVisible = true;
        polls = 0;
        webView.setAlpha(1f);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        webView.requestFocus();
        toast(R.string.toast_verify_manual);
    }

    private void onDownloadStart(
            String url,
            String userAgent,
            String contentDisposition,
            String mimeType,
            long contentLength) {
        enqueue(url, contentDisposition, mimeType);
    }

    private void enqueue(String url) {
        enqueue(url, null, null);
    }

    private void enqueue(String url, String contentDisposition, String mimeType) {
        if (!active) {
            return;
        }
        active = false;
        try {
            ModsfireResolver.Result result =
                    ModsfireResolver.fromDirectUrl(url, contentDisposition, mimeType);
            DownloadStore.enqueue(getApplicationContext(), result);
            cleanup();
            toast(getString(R.string.toast_started, result.fileName));
        } catch (IOException e) {
            cleanup();
            toast(R.string.toast_storage_error);
        } catch (RuntimeException e) {
            cleanup();
            toast(R.string.toast_failed);
        } finally {
            finish();
        }
    }

    private void failWeb() {
        if (!active) {
            return;
        }
        active = false;
        cleanup();
        toast(R.string.toast_verification);
        finish();
    }

    private void cleanup() {
        main.removeCallbacks(pollRunnable);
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

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_STORAGE) {
            return;
        }
        if (grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            String url = pendingUrl;
            pendingUrl = null;
            if (url != null) {
                start(url);
            } else {
                finish();
            }
        } else {
            toast(R.string.toast_permission);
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
