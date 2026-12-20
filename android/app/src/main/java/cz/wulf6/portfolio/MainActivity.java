package cz.wulf6.portfolio;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.OutputStream;

/** Obálka nad webem portfolia. Stránku offline drží její service worker. */
public class MainActivity extends Activity {
    private static final String HOST = "wulf6.github.io", PATH = "/portfolio-live/";
    private static final String HOME = "https://" + HOST + PATH;
    private static final int PICK = 1, SAVE = 2, CAMERA = 3, ALLOW_INSTALL = 4;

    private WebView web;
    private Updater updater;
    private ValueCallback<Uri[]> picker;
    private byte[] pending;
    private PermissionRequest cameraAsk;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0B1220);
        // Stránka se vejde mezi stavový řádek a systémová tlačítka i tam, kde systém kreslí aplikaci přes celou obrazovku.
        // Když okno odsadí sám systém, dorazí sem nuly a nic se nepřičte dvakrát.
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B1220);
        root.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            }
            v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            return in.consumeSystemWindowInsets();
        });
        setContentView(root);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Files(), "AndroidFiles");

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (isHome(u)) return false;
                if (r.isForMainFrame() && ("https".equals(u.getScheme()) || "http".equals(u.getScheme()))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException ignored) { }
                }
                return true;
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                v.loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width'>"
                    + "<body style='background:#0b1220;color:#e8eef8;font:18px sans-serif;text-align:center;padding:35vh 24px'>"
                    + "<p>Portfolio se nepodařilo načíst. Poprvé je potřeba internet.</p>"
                    + "<p><a style='color:#e8eef8;font-weight:bold' href='" + HOME + "'>Zkusit znovu</a></p>", "text/html", "utf-8", null);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            // Kamera jen pro skenování QR a jen pro vlastní web
            @Override public void onPermissionRequest(PermissionRequest r) {
                boolean video = java.util.Arrays.asList(r.getResources()).contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE);
                Uri o = r.getOrigin();
                if (!video || !"https".equals(o.getScheme()) || !HOST.equals(o.getHost())) { r.deny(); return; }
                if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { grantCamera(r); return; }
                if (cameraAsk != null) cameraAsk.deny();
                cameraAsk = r;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA);
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest r) { if (cameraAsk == r) cameraAsk = null; }

            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                // */*: správci souborů často neznají typ .json a soubor by nešel vybrat
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try { startActivityForResult(i, PICK); }
                catch (ActivityNotFoundException e) { picker = null; return false; }
                return true;
            }
        });

        // Záloha se v prohlížeči stahuje jako blob:, který WebView neumí uložit sám
        web.setDownloadListener((url, ua, cd, mime, len) -> {
            if (url.startsWith("blob:" + "https://" + HOST + "/") && url.indexOf('\'') < 0) {
                web.evaluateJavascript("fetch('" + url + "').then(r=>r.blob()).then(b=>{const f=new FileReader();"
                    + "f.onload=()=>AndroidFiles.save(f.result.split(',')[1]);f.readAsDataURL(b)})", null);
            }
        });

        updater = new Updater(this, ALLOW_INSTALL);
        if (state == null || web.restoreState(state) == null) web.loadUrl(HOME);
    }

    private static void grantCamera(PermissionRequest r) { r.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE}); }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (code != CAMERA || cameraAsk == null) return;
        PermissionRequest r = cameraAsk;
        cameraAsk = null;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) grantCamera(r); else r.deny();
    }

    private static boolean isHome(Uri u) {
        return "https".equals(u.getScheme()) && HOST.equals(u.getHost()) && u.getPath() != null && u.getPath().startsWith(PATH);
    }

    private class Files {
        @JavascriptInterface public void save(String b64) {
            final byte[] data = Base64.decode(b64, Base64.DEFAULT);
            runOnUiThread(() -> {
                pending = data;
                String name = "dluhopisy-" + java.time.LocalDate.now() + ".json";
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, name);
                try { startActivityForResult(i, SAVE); }
                catch (ActivityNotFoundException e) { toast("Soubor nelze uložit"); }
            });
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == ALLOW_INSTALL) { updater.onPermissionResult(); return; }
        Uri u = result == RESULT_OK && data != null ? data.getData() : null;
        if (code == PICK && picker != null) {
            picker.onReceiveValue(u == null ? null : new Uri[]{u});
            picker = null;
        } else if (code == SAVE) {
            if (u != null && pending != null) {
                try (OutputStream o = getContentResolver().openOutputStream(u, "wt")) { o.write(pending); toast("Záloha uložena"); }
                catch (Exception e) { toast("Zálohu se nepodařilo uložit"); }
            }
            pending = null;
        }
    }

    private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }

    // Zpět nejdřív zavře otevřené okno ve stránce, potom aplikaci odsune na pozadí
    @Override public void onBackPressed() {
        web.evaluateJavascript("(()=>{const o=[...document.querySelectorAll('.modal-overlay')].filter(e=>getComputedStyle(e).display!=='none').pop();"
            + "if(!o)return false;o.click();return true})()", r -> { if (!"true".equals(r)) moveTaskToBack(true); });
    }

    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }
    @Override protected void onResume() { super.onResume(); web.onResume(); updater.check(); }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
