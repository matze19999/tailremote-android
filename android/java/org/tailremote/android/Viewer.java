package org.tailremote.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.PersistableBundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

final class Viewer {
    private static final int CLIPBOARD_LIMIT = 256 * 1024;
    private static final int MAX_VIEWER_SCRIPT = 1024 * 1024;
    private static final int MAX_LOCALE_PACK = 128 * 1024;
    private static final Pattern LOCALE = Pattern.compile(
            "https://dl\\.tailremote\\.com/i18n/(de|es|fr|ja|ko|pt|zh-Hans|zh-Hant)\\.json(?:\\?v=[a-zA-Z0-9._%+-]+)?");
    private static final String TOUCH_CONTROLS_SCRIPT = """
        (() => {
          let style = document.getElementById('trAndroidTouchControls');
          if (!style) {
            style = document.createElement('style');
            style.id = 'trAndroidTouchControls';
            document.head.append(style);
          }
          style.textContent = %s;
        })()
        """;
    private static final String KEYBOARD_SCRIPT = """
        (() => {
          const button = document.getElementById('dockKeyboard');
          const field = document.getElementById('softKeyboard');
          if (!button?.onclick || !field || !document.getElementById('connection')?.hidden) return null;
          button.click();
          return document.activeElement === field && field.inputMode !== 'none';
        })()
        """;
    private static final String UPLOAD_SCRIPT = """
        (() => {
          if (!document.getElementById('stage') || !document.getElementById('screen') ||
              !document.querySelector('.dropZone[data-dest="downloads"]')) return false;
          document.getElementById('trAndroidUpload')?.remove();
          const sheet = document.createElement('dialog');
          sheet.id = 'trAndroidUpload';
          sheet.style.cssText = 'background:#141417;color:#f4f4f5;border:1px solid #3f3f46;border-radius:12px;padding:20px;max-width:85vw';
          const title = document.createElement('p');
          title.textContent = %s;
          title.style.margin = '0 0 12px';
          const input = document.createElement('input');
          input.type = 'file';
          input.multiple = true;
          input.hidden = true;
          const choose = document.createElement('button');
          choose.textContent = %s;
          choose.onclick = () => input.click();
          input.addEventListener('change', () => {
            if (!input.files.length) return;
            const dataTransfer = new DataTransfer();
            for (const file of input.files) dataTransfer.items.add(file);
            document.querySelector('.dropZone[data-dest="downloads"]').dispatchEvent(
              new DragEvent('drop', {bubbles:true,cancelable:true,dataTransfer}));
            sheet.close();
          });
          const cancel = document.createElement('button');
          cancel.textContent = %s;
          cancel.style.cssText = 'margin-inline-start:8px';
          cancel.onclick = () => sheet.close();
          sheet.addEventListener('close', () => sheet.remove(), {once:true});
          sheet.append(title, input, choose, cancel);
          document.body.append(sheet);
          sheet.showModal();
          return true;
        })()
        """;

    private record Download(String url, String disposition, String mime) {}

    private final MainActivity activity;
    private final String origin;
    private final String title;
    private final boolean direct;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Download> downloads = new ArrayDeque<>();
    private final Object connectionGuard = new Object();
    private volatile HttpURLConnection connection;
    private volatile boolean closed;
    private String bootstrap;
    private String lastPage;
    private WebView web;
    private WebView retiring;
    private LinearLayout toolbar;
    private ImageButton mouseButton;
    private FrameLayout stage;
    private ProgressBar progress;
    private View errorView;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private ValueCallback<Uri[]> upload;
    private Download download;
    private boolean picking;
    private boolean uploadArmed;
    private boolean full;
    private boolean failed;
    private boolean pageReady;
    private String codec;
    private int loadGeneration;

    Viewer(MainActivity activity, JSONObject endpoint, String title) {
        this.activity = activity;
        this.origin = endpoint.optString("origin");
        this.bootstrap = endpoint.optString("url");
        this.direct = endpoint.optBoolean("direct");
        this.title = title;
        lastPage = origin + "/";
        String linkCodec = Uri.parse(bootstrap).getQueryParameter("codec");
        boolean emulator = Build.HARDWARE.equals("ranchu") || Build.HARDWARE.equals("goldfish");
        codec = linkCodec != null ? linkCodec : emulator ? "h264" : null;
    }

    void show() {
        LinearLayout shell = activity.column();
        toolbar = activity.row();
        toolbar.setBackgroundColor(MainActivity.SURFACE);
        toolbar.setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3));
        var close = activity.icon("‹", R.string.disconnect);
        close.setOnClickListener(v -> activity.home());
        toolbar.addView(close, activity.dp(48), activity.dp(48));
        activity.gap(toolbar, 10);
        LinearLayout identity = activity.column();
        TextView header = activity.label(title, 15, MainActivity.INK, true);
        header.setSingleLine(true);
        header.setEllipsize(android.text.TextUtils.TruncateAt.END);
        activity.add(identity, header, 0);
        String address = origin.substring(origin.indexOf("://") + 3);
        TextView subtitle = activity.label((direct ? "HTTP · " : "HTTPS · ") + address, 11,
                direct ? 0xfffbbf77 : MainActivity.BLUE_LIGHT, false);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        subtitle.setTextDirection(View.TEXT_DIRECTION_LTR);
        activity.add(identity, subtitle, 0);
        toolbar.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        mouseButton = activity.toolbarIcon(R.drawable.ic_mouse, R.string.mouse_hide);
        refreshMouseButton();
        mouseButton.setOnClickListener(v -> {
            activity.setMouseDockVisible(!activity.mouseDockVisible());
            refreshMouseButton();
            applyTouchControls();
        });
        toolbar.addView(mouseButton, activity.dp(48), activity.dp(48));
        activity.gap(toolbar, 4);
        ImageButton keyboard = activity.toolbarIcon(R.drawable.ic_keyboard, R.string.keyboard_toggle);
        keyboard.setOnClickListener(v -> toggleKeyboard());
        toolbar.addView(keyboard, activity.dp(48), activity.dp(48));
        activity.gap(toolbar, 4);
        var tools = activity.icon("⋯", R.string.session_menu);
        tools.setOnClickListener(v -> menu(tools));
        toolbar.addView(tools, activity.dp(48), activity.dp(48));
        activity.add(shell, toolbar, 0);

        stage = new FrameLayout(activity);
        stage.setBackgroundColor(MainActivity.BG);
        shell.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(MainActivity.BLUE_LIGHT));
        stage.addView(progress, new FrameLayout.LayoutParams(-1, activity.dp(3), Gravity.TOP));
        activity.mount(shell);
        load();
    }

    @SuppressWarnings("deprecation")
    private void createWebView() {
        web = new WebView(activity);
        web.setBackgroundColor(MainActivity.BG);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        web.setSaveEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setGeolocationEnabled(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSafeBrowsingEnabled(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setWebViewClient(new Site());
        web.setWebChromeClient(new Chrome());
        web.setDownloadListener((url, agent, disposition, mime, length) -> queueDownload(url, disposition, mime));
        stage.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
    }

    private void load() {
        if (closed) return;
        if (errorView != null) stage.removeView(errorView);
        errorView = null;
        failed = false;
        pageReady = false;
        uploadArmed = false;
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        if (web == null) {
            try { createWebView(); }
            catch (RuntimeException e) {
                if (web != null) { remove(web); web.destroy(); web = null; }
                error(R.string.renderer_error);
                return;
            }
        }
        web.setVisibility(View.VISIBLE);
        String path = withCodec(bootstrap != null ? bootstrap : lastPage);
        WebView active = web;
        int generation = ++loadGeneration;
        web.loadUrl(path);
        progress.postDelayed(() -> {
            if (web == active && loadGeneration == generation && !pageReady && !failed) error(R.string.network_error);
        }, 20_000);
    }

    private String withCodec(String url) {
        if (codec == null || !Core.allows(origin, url, "page")) return url;
        Uri target = Uri.parse(url);
        if (target.getQueryParameter("codec") != null) return url;
        return target.buildUpon().appendQueryParameter("codec", codec).build().toString();
    }

    private boolean canUseViewer() {
        return !closed && web != null && pageReady && !failed && web.getUrl() != null
                && Core.allows(origin, web.getUrl(), "page");
    }

    private void refreshMouseButton() {
        boolean visible = activity.mouseDockVisible();
        mouseButton.setSelected(visible);
        mouseButton.setImageTintList(ColorStateList.valueOf(visible ? MainActivity.BLUE_LIGHT : MainActivity.FAINT));
        String label = activity.getString(visible ? R.string.mouse_hide : R.string.mouse_show);
        mouseButton.setContentDescription(label);
        mouseButton.setTooltipText(label);
    }

    private void applyTouchControls() {
        if (!canUseViewer()) return;
        String css = full ? "" : "#dockKeyboard { display: none !important; }";
        if (!activity.mouseDockVisible()) {
            css += "#mouseDock { display: none !important; }";
            if (full) css += "#viewer #dockKeyboard { left: 50%; transform: translateX(-50%); }";
        }
        web.evaluateJavascript(String.format(java.util.Locale.ROOT, TOUCH_CONTROLS_SCRIPT, JSONObject.quote(css)), null);
    }

    private void toggleKeyboard() {
        if (!canUseViewer()) { activity.toast(R.string.session_unavailable); return; }
        WebView active = web;
        active.requestFocus();
        active.evaluateJavascript(KEYBOARD_SCRIPT, shown -> {
            if (web != active || !canUseViewer()) return;
            if ("true".equals(shown)) {
                if (Build.VERSION.SDK_INT >= 30 && active.getWindowInsetsController() != null) {
                    active.getWindowInsetsController().show(WindowInsets.Type.ime());
                } else {
                    activity.getSystemService(InputMethodManager.class).showSoftInput(active, InputMethodManager.SHOW_IMPLICIT);
                }
            } else if ("false".equals(shown)) {
                activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(active.getWindowToken(), 0);
            } else {
                activity.toast(R.string.session_unavailable);
            }
        });
    }

    private void error(int reason) {
        if (closed || failed || stage == null) return;
        failed = true;
        pageReady = false;
        setFull(false);
        progress.setVisibility(View.GONE);
        if (web != null) { web.stopLoading(); web.setVisibility(View.GONE); }
        LinearLayout panel = activity.column();
        panel.setBackground(activity.box(MainActivity.SURFACE, MainActivity.LINE, 14));
        panel.setPadding(activity.dp(17), activity.dp(17), activity.dp(17), activity.dp(17));
        activity.add(panel, activity.label(activity.getString(R.string.connection_error), 20, MainActivity.INK, true), 0);
        activity.add(panel, activity.label(activity.getString(reason), 14, MainActivity.FAINT, false), 8);
        var retry = activity.button(activity.getString(R.string.retry), true);
        retry.setOnClickListener(v -> load());
        activity.add(panel, retry, 13);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        lp.setMargins(activity.dp(20), 0, activity.dp(20), 0);
        stage.addView(panel, lp);
        errorView = panel;
    }

    private WebResourceResponse loadTouchScrollScript(String url, String agent) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(4500);
            conn.setUseCaches(false);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null && !cookies.isEmpty()) conn.setRequestProperty("Cookie", cookies);
            if (agent != null) conn.setRequestProperty("User-Agent", agent);
            if (conn.getResponseCode() != 200) return null;
            String type = conn.getContentType();
            if (type == null) return null;
            String mime = type.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
            if (!mime.equals("text/javascript") && !mime.equals("application/javascript")) return null;
            byte[] source = readViewerResource(conn, MAX_VIEWER_SCRIPT);
            if (source == null) return null;
            byte[] patched = Core.fasterTouchScroll(source);
            var headers = new HashMap<String, String>();
            headers.put("Cache-Control", "no-store");
            headers.put("X-Content-Type-Options", "nosniff");
            return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers,
                    new ByteArrayInputStream(patched == null ? source : patched));
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private byte[] readViewerResource(HttpURLConnection conn, int limit) throws IOException {
        int length = conn.getContentLength();
        if (length > limit) return null;
        try (InputStream input = conn.getInputStream();
             ByteArrayOutputStream data = new ByteArrayOutputStream(Math.max(length, 8192))) {
            byte[] chunk = new byte[16384];
            int count;
            while ((count = input.read(chunk)) != -1) {
                if (closed || data.size() + count > limit) return null;
                data.write(chunk, 0, count);
            }
            return data.toByteArray();
        }
    }

    private WebResourceResponse loadViewerLocale(String url) {
        // The caller matches the exact upstream HTTPS locale endpoint. Host credentials are scoped to the viewer origin.
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3500);
            if (conn.getResponseCode() != 200) return null;
            byte[] data = readViewerResource(conn, MAX_LOCALE_PACK);
            if (data == null) return null;
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", origin);
            headers.put("X-Content-Type-Options", "nosniff");
            return new WebResourceResponse("application/json", "UTF-8", 200, "OK", headers,
                    new ByteArrayInputStream(data));
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private final class Site extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            boolean page = request.isForMainFrame();
            if (Core.allows(origin, url, page ? "page" : "resource")) {
                if (page && request.getMethod().equals("GET")) {
                    String adjusted = withCodec(url);
                    if (!adjusted.equals(url)) {
                        view.loadUrl(adjusted);
                        return true;
                    }
                }
                return false;
            }
            if (page && Core.allows(origin, url, "download")) {
                queueDownload(url, null, null);
            } else if (page) {
                if (!pageReady) error(R.string.blocked);
                else activity.toast(R.string.blocked);
            }
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (Core.allows(origin, url, "resource")) {
                String path = request.getUrl().getEncodedPath();
                if (!closed && !request.isForMainFrame() && "GET".equals(request.getMethod())
                        && ("/app.js".equals(path) || "/input-touch.js".equals(path))) {
                    return loadTouchScrollScript(url, request.getRequestHeaders().get("User-Agent"));
                }
                return null;
            }
            var locale = LOCALE.matcher(url);
            if (!request.isForMainFrame() && "GET".equals(request.getMethod()) && locale.matches()) {
                WebResourceResponse pack = loadViewerLocale(url);
                if (pack != null) return pack;
            }
            return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", Collections.emptyMap(),
                    new ByteArrayInputStream(new byte[0]));
        }

        @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
            if (closed || view != web) return;
            if (!url.equals(bootstrap) && !Core.allows(origin, url, "page")) {
                error(R.string.blocked);
                return;
            }
            pageReady = false;
            uploadArmed = false;
            progress.setVisibility(View.VISIBLE);
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (closed || failed || view != web) return;
            if (url.equals(bootstrap) || Core.allows(origin, url, "page")) {
                // Retry a clean endpoint once the first document has consumed the pairing link.
                bootstrap = null;
                pageReady = true;
                applyTouchControls();
                progress.setVisibility(View.GONE);
                view.clearHistory();
                CookieManager.getInstance().flush();
            }
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
            if (Core.allows(origin, url, "page")) {
                Uri clean = Uri.parse(url).buildUpon().clearQuery().fragment(null).build();
                lastPage = clean.toString();
            }
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) error(R.string.network_error);
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
            // Host-generated 401/403 pages may contain a TailRemote passcode prompt.
            int status = response.getStatusCode();
            if (request.isForMainFrame() && status >= 400 && status != 401 && status != 403) error(R.string.network_error);
        }

        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            handler.cancel();
            if (Core.allows(origin, error.getUrl(), "resource")) error(R.string.certificate_error);
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == retiring) {
                retiring = null;
                remove(view);
                view.destroy();
                return true;
            }
            if (view == web) {
                web = null;
                remove(view);
                view.destroy();
                error(R.string.renderer_error);
                return true;
            }
            return false;
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override public void onProgressChanged(WebView view, int value) { progress.setProgress(value); }

        @Override public void onPermissionRequest(PermissionRequest request) { request.deny(); }

        @Override public void onShowCustomView(View view, CustomViewCallback callback) {
            if (closed || customView != null) { callback.onCustomViewHidden(); return; }
            customView = view;
            customCallback = callback;
            stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
            setFull(true);
        }

        @Override public void onHideCustomView() { hideCustomView(); }

        @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (!uploadArmed || !canUseViewer() || picking) {
                callback.onReceiveValue(null);
                return true;
            }
            upload = callback;
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            picking = true;
            try { activity.startActivityForResult(picker, MainActivity.UPLOAD); }
            catch (RuntimeException e) {
                picking = false;
                upload = null;
                callback.onReceiveValue(null);
            }
            return true;
        }
    }

    private void setFull(boolean enabled) {
        full = enabled;
        toolbar.setVisibility(enabled ? View.GONE : View.VISIBLE);
        activity.immersive(enabled);
        applyTouchControls();
    }

    private void hideCustomView() {
        if (customView == null) return;
        remove(customView);
        customView = null;
        WebChromeClient.CustomViewCallback callback = customCallback;
        customCallback = null;
        if (callback != null) callback.onCustomViewHidden();
        setFull(false);
    }

    boolean handleBack() {
        if (customView != null) { hideCustomView(); return true; }
        if (full) { setFull(false); return true; }
        return false;
    }

    private void menu(View anchor) {
        PopupMenu options = new PopupMenu(activity, anchor);
        options.getMenu().add(0, R.string.fullscreen, 0, R.string.fullscreen);
        options.getMenu().add(0, R.string.send_file, 1, R.string.send_file);
        options.getMenu().add(0, R.string.send_clipboard, 2, R.string.send_clipboard);
        options.getMenu().add(0, R.string.get_clipboard, 3, R.string.get_clipboard);
        int codecOption = "h264".equals(codec) ? R.string.codec_automatic : R.string.codec_compatibility;
        options.getMenu().add(0, codecOption, 4, codecOption);
        options.getMenu().add(0, R.string.reload, 5, R.string.reload);
        options.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.string.fullscreen) setFull(true);
            else if (id == R.string.reload) load();
            else if (id == codecOption) {
                codec = id == R.string.codec_compatibility ? "h264" : null;
                load();
            }
            else if (!canUseViewer()) activity.toast(R.string.session_unavailable);
            else if (id == R.string.send_file) showUpload();
            else exchangeClipboard(id == R.string.send_clipboard);
            return true;
        });
        options.show();
    }

    private void showUpload() {
        uploadArmed = true;
        String script = String.format(java.util.Locale.ROOT, UPLOAD_SCRIPT,
                JSONObject.quote(activity.getString(R.string.send_file)), JSONObject.quote(activity.getString(R.string.choose_files)),
                JSONObject.quote(activity.getString(R.string.cancel)));
        web.evaluateJavascript(script, result -> {
            if (!closed && !"true".equals(result)) {
                uploadArmed = false;
                activity.toast(R.string.session_unavailable);
            }
        });
    }

    private void queueDownload(String url, String disposition, String mime) {
        if (!canUseViewer() || !Core.allows(origin, url, "download")) {
            if (!closed) activity.toast(R.string.download_blocked);
            return;
        }
        if (downloads.size() >= 16) return;
        downloads.add(new Download(url, disposition, mime));
        offerNextDownload();
    }

    private void offerNextDownload() {
        if (closed || picking || download != null || downloads.isEmpty()) return;
        download = downloads.removeFirst();
        Download job = download;
        if (job.disposition() != null && job.disposition().toLowerCase(java.util.Locale.ROOT).contains("filename")) {
            showSavePicker(job);
            return;
        }
        String cookies = CookieManager.getInstance().getCookie(job.url());
        io.execute(() -> {
            HttpURLConnection conn = null;
            Download metadata = job;
            try {
                conn = request(job.url(), cookies, "HEAD");
                if (conn.getResponseCode() == 200) {
                    metadata = new Download(job.url(), conn.getHeaderField("Content-Disposition"), conn.getContentType());
                }
            } catch (IOException | RuntimeException ignored) {
            } finally {
                finishRequest(conn);
            }
            Download named = metadata;
            activity.runOnUiThread(() -> { if (!closed) showSavePicker(named); });
        });
    }

    private void showSavePicker(Download job) {
        String fallback = URLUtil.guessFileName(job.url(), job.disposition(), job.mime());
        String filename = Core.downloadName(job.disposition(), fallback);
        String mime = java.net.URLConnection.guessContentTypeFromName(filename);
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime == null ? "application/octet-stream" : mime)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, filename);
        picking = true;
        try { activity.startActivityForResult(create, MainActivity.DOWNLOAD); }
        catch (RuntimeException e) {
            picking = false;
            download = null;
            downloads.clear();
            activity.toast(R.string.download_error);
        }
    }

    void activityResult(int request, int result, Intent data) {
        if (request != MainActivity.UPLOAD && request != MainActivity.DOWNLOAD) return;
        picking = false;
        if (request == MainActivity.UPLOAD && upload != null) {
            ValueCallback<Uri[]> callback = upload;
            upload = null;
            Uri[] files = result == Activity.RESULT_OK ? contentUris(data) : null;
            if (files != null) uploadArmed = false;
            callback.onReceiveValue(files);
        } else if (request == MainActivity.DOWNLOAD && download != null) {
            Download job = download;
            Uri uri = result == Activity.RESULT_OK && data != null ? data.getData() : null;
            if (uri != null && "content".equals(uri.getScheme())) {
                String cookies = CookieManager.getInstance().getCookie(job.url());
                io.execute(() -> saveDownload(job, uri, cookies));
                return;
            }
            download = null;
        }
        offerNextDownload();
    }

    private static Uri[] contentUris(Intent data) {
        if (data == null) return null;
        ArrayList<Uri> uris = new ArrayList<>();
        ClipData multiple = data.getClipData();
        if (multiple != null) {
            for (int i = 0; i < multiple.getItemCount(); i++) {
                Uri uri = multiple.getItemAt(i).getUri();
                if (uri != null && "content".equals(uri.getScheme())) uris.add(uri);
            }
        } else if (data.getData() != null && "content".equals(data.getData().getScheme())) uris.add(data.getData());
        return uris.isEmpty() ? null : uris.toArray(new Uri[0]);
    }

    private HttpURLConnection request(String url, String cookies, String method) throws IOException {
        if (!Core.allows(origin, url, "resource")) throw new IOException();
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(15_000);
        conn.setRequestMethod(method);
        conn.setUseCaches(false);
        if (cookies != null && !cookies.isEmpty()) conn.setRequestProperty("Cookie", cookies);
        if (method.equals("POST")) conn.setRequestProperty("Origin", origin);
        synchronized (connectionGuard) {
            if (closed) { conn.disconnect(); throw new IOException(); }
            connection = conn;
        }
        return conn;
    }

    private void finishRequest(HttpURLConnection conn) {
        synchronized (connectionGuard) {
            if (connection == conn) connection = null;
        }
        if (conn != null) conn.disconnect();
    }

    private void saveDownload(Download job, Uri destination, String cookies) {
        boolean saved = false;
        HttpURLConnection conn = null;
        try {
            conn = request(job.url(), cookies, "GET");
            if (conn.getResponseCode() != 200) throw new IOException();
            try (InputStream input = conn.getInputStream();
                 OutputStream output = activity.getContentResolver().openOutputStream(destination, "w")) {
                if (output == null) throw new IOException();
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (closed) throw new IOException();
                    output.write(buffer, 0, count);
                }
            }
            saved = true;
        } catch (IOException | RuntimeException ignored) {
            try { DocumentsContract.deleteDocument(activity.getContentResolver(), destination); }
            catch (Exception ignoredDelete) {}
        } finally {
            finishRequest(conn);
        }
        int message = saved ? R.string.download_saved : R.string.download_error;
        activity.runOnUiThread(() -> {
            if (closed) return;
            download = null;
            activity.toast(message);
            offerNextDownload();
        });
    }

    private void exchangeClipboard(boolean send) {
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        String url = origin + "/api/clipboard";
        String cookies = CookieManager.getInstance().getCookie(url);
        String text = "";
        if (send) {
            ClipData clip = clipboard.getPrimaryClip();
            CharSequence item = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
            if (item == null || item.length() == 0) { activity.toast(R.string.clipboard_empty); return; }
            if (item.length() > CLIPBOARD_LIMIT) { activity.toast(R.string.clipboard_size); return; }
            text = item.toString();
        }
        String payload = text;
        io.execute(() -> {
            HttpURLConnection conn = null;
            try {
                if (payload.getBytes(StandardCharsets.UTF_8).length > CLIPBOARD_LIMIT) {
                    report(R.string.clipboard_size);
                    return;
                }
                conn = request(url, cookies, send ? "POST" : "GET");
                if (send) {
                    byte[] json = Core.object("text", payload).toString().getBytes(StandardCharsets.UTF_8);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setFixedLengthStreamingMode(json.length);
                    try (OutputStream output = conn.getOutputStream()) { output.write(json); }
                }
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) throw new IOException();
                if (send) report(R.string.clipboard_sent);
                else copyHostText(clipboard, readText(conn.getInputStream()));
            } catch (Exception ignored) { report(R.string.clipboard_error); }
            finally { finishRequest(conn); }
        });
    }

    private static String readText(InputStream source) throws Exception {
        try (InputStream input = source; ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int limit = CLIPBOARD_LIMIT * 6 + 512;
            int count;
            while ((count = input.read(chunk)) != -1) {
                if (buffer.size() + count > limit) throw new IOException();
                buffer.write(chunk, 0, count);
            }
            return new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8)).optString("text");
        }
    }

    private void copyHostText(ClipboardManager clipboard, String text) {
        if (text.isEmpty()) { report(R.string.clipboard_empty); return; }
        if (text.getBytes(StandardCharsets.UTF_8).length > CLIPBOARD_LIMIT) { report(R.string.clipboard_size); return; }
        activity.runOnUiThread(() -> {
            if (closed) return;
            ClipData clip = ClipData.newPlainText("TailRemote", text);
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(extras);
            }
            clipboard.setPrimaryClip(clip);
            activity.toast(R.string.clipboard_received);
        });
    }

    private void report(int message) {
        activity.runOnUiThread(() -> { if (!closed) activity.toast(message); });
    }

    boolean waitingForPicker() { return picking; }
    void pause() { if (web != null) web.onPause(); }
    void resume() { if (web != null) web.onResume(); }

    void close() {
        if (closed) return;
        closed = true;
        synchronized (connectionGuard) {
            if (connection != null) connection.disconnect();
        }
        io.shutdownNow();
        downloads.clear();
        bootstrap = null;
        hideCustomView();
        if (upload != null) { upload.onReceiveValue(null); upload = null; }
        WebView old = web;
        web = null;
        if (old == null) return;
        retiring = old;
        // Retire the existing stream while its document can still finish pending signaling.
        String oldUrl = old.getUrl();
        if (oldUrl != null && Core.allows(origin, oldUrl, "page")) {
            old.evaluateJavascript("window.dispatchEvent(new PageTransitionEvent('pagehide'))", null);
        }
        var ui = new android.os.Handler(android.os.Looper.getMainLooper());
        ui.postDelayed(() -> {
            if (retiring != old) return;
            old.stopLoading();
            old.loadUrl("about:blank");
            ui.postDelayed(() -> {
                if (retiring != old) return;
                retiring = null;
                remove(old);
                old.destroy();
                CookieManager.getInstance().flush();
            }, 350);
        }, 1500);
    }

    private static void remove(View view) {
        if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
    }
}
