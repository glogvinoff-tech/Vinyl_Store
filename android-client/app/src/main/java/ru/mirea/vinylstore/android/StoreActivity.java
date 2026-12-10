package ru.mirea.vinylstore.android;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

public final class StoreActivity extends AppCompatActivity {
    private static final String OPEN_ADMIN = "ru.mirea.vinylstore.android.OPEN_ADMIN";
    private FrameLayout content;
    private WebView web;
    private StoreWebAssets assets;
    private StoreCsvExport csv;
    private String origin;
    private ValueCallback<Uri[]> pendingFile;

    private final ActivityResultLauncher<Intent> filePicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                Uri[] files = WebChromeClient.FileChooserParams.parseResult(result.getResultCode(), result.getData());
                if (files == null && result.getResultCode() == RESULT_OK && result.getData() != null
                        && result.getData().getClipData() != null) {
                    var selection = result.getData().getClipData();
                    files = new Uri[selection.getItemCount()];
                    for (int i = 0; i < files.length; i++) files[i] = selection.getItemAt(i).getUri();
                }
                finishPicking(files == null ? null : Arrays.stream(files)
                        .filter(uri -> uri != null && "content".equals(uri.getScheme())).toArray(Uri[]::new));
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri api = Uri.parse(BuildConfig.API_BASE_URL);
        origin = api.buildUpon().path(null).build().toString();
        assets = new StoreWebAssets(getAssets(), Uri.parse(origin));
        csv = new StoreCsvExport(this, state);
        content = new FrameLayout(this);
        setContentView(content);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> {
            var safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (web != null && web.canGoBack()) web.goBack();
                else finish();
            }
        });
        openStore(state);
        var shortcutManager = getSystemService(ShortcutManager.class);
        if (shortcutManager != null && shortcutManager.getDynamicShortcuts().stream().noneMatch(s -> s.getId().equals("admin"))) {
            shortcutManager.addDynamicShortcuts(List.of(new ShortcutInfo.Builder(this, "admin")
                    .setShortLabel("Управление")
                    .setIntent(new Intent(this, StoreActivity.class).setAction(OPEN_ADMIN)).build()));
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openStore(Bundle state) {
        web = new WebView(this);
        content.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        var settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportMultipleWindows(false);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, "SpinAndroid", Set.of(origin),
                    (view, message, source, mainFrame, reply) -> {
                        if (mainFrame && assets.isStoreOrigin(source)) handleMessage(view.getUrl(), message.getData());
                    });
        }
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assets.intercept(request);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (assets.isStoreOrigin(url)) return false;
                if (request.isForMainFrame() && request.hasGesture()
                        && ("https".equals(url.getScheme()) || "http".equals(url.getScheme()))) {
                    launch(new Intent(Intent.ACTION_VIEW, url));
                }
                return true;
            }

            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                csv.cancelTransfer();
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (web != view) return false;
                finishPicking(null);
                destroyWebView();
                new AlertDialog.Builder(StoreActivity.this).setMessage("Страница магазина закрылась")
                        .setPositiveButton("Открыть снова", (dialog, button) -> openStore(null))
                        .setOnCancelListener(dialog -> finish()).show();
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                finishPicking(null);
                try {
                    pendingFile = callback;
                    filePicker.launch(params.createIntent());
                } catch (ActivityNotFoundException failure) {
                    finishPicking(null);
                    message("На устройстве нет приложения для выбора файлов");
                }
                return true;
            }
        });
        Bundle history = state == null ? null : state.getBundle("storeHistory");
        if (history == null || web.restoreState(history) == null) {
            web.loadUrl(origin + (OPEN_ADMIN.equals(getIntent().getAction()) ? "/admin.html" : "/"));
        }
    }

    private void handleMessage(String currentPage, String message) {
        if (currentPage == null || message == null) return;
        Uri url = Uri.parse(currentPage);
        if (!assets.isStoreOrigin(url)) return;
        try {
            JSONObject action = new JSONObject(message);
            String path = url.getPath();
            String type = action.getString("action");
            if ("shareAlbum".equals(type) && path != null && path.matches("/albums/[^/]+/?")) {
                Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, url.buildUpon().clearQuery().fragment(null).build().toString());
                launch(Intent.createChooser(share, "Поделиться альбомом"));
            } else if ("/admin.html".equals(path)) {
                if ("openNativeAdmin".equals(type)) startActivity(new Intent(this, MainActivity.class));
                else csv.receive(type, action);
            }
        } catch (IOException | JSONException | IllegalArgumentException failure) {
            csv.cancelTransfer();
            message("Не удалось подготовить CSV-файл");
        }
    }

    private void launch(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException failure) {
            message("На устройстве нет приложения для этого действия");
        }
    }

    private void finishPicking(Uri[] files) {
        ValueCallback<Uri[]> callback = pendingFile;
        pendingFile = null;
        if (callback != null) callback.onReceiveValue(files);
    }

    void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (web != null) {
            Bundle history = new Bundle();
            web.saveState(history);
            state.putBundle("storeHistory", history);
        }
        csv.saveState(state);
    }

    @Override protected void onPause() {
        super.onPause();
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override protected void onDestroy() {
        finishPicking(null);
        csv.close(isFinishing());
        destroyWebView();
        super.onDestroy();
    }

    private void destroyWebView() {
        if (web == null) return;
        content.removeView(web);
        web.destroy();
        web = null;
    }
}
