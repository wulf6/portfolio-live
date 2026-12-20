package cz.wulf6.portfolio;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/** Nabídne novější APK z vydání na GitHubu. Že je od stejného autora, hlídá Android podle podpisu. */
class Updater {
    private static final String REPO = "wulf6/portfolio-live", TAG = "apk-1.";
    private static final long EVERY_MS = 6 * 3600_000L;

    private final Activity app;
    private final int permissionCode;
    private long lastCheck = -EVERY_MS;
    private boolean busy;
    private String waitingUrl;

    Updater(Activity app, int permissionCode) { this.app = app; this.permissionCode = permissionCode; }

    /** Po startu a pak nejvýš jednou za 6 hodin. Bez internetu nebo vydání tiše skončí. */
    void check() {
        long now = SystemClock.elapsedRealtime();
        if (busy || now - lastCheck < EVERY_MS) return;
        lastCheck = now;
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(latest());
                String tag = rel.getString("tag_name");
                if (!tag.startsWith(TAG)) return;
                long build = Long.parseLong(tag.substring(TAG.length()));
                if (build <= app.getPackageManager().getPackageInfo(app.getPackageName(), 0).getLongVersionCode()) return;
                JSONArray assets = rel.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    String url = assets.getJSONObject(i).getString("browser_download_url");
                    if (url.startsWith("https://github.com/" + REPO + "/releases/download/") && url.endsWith(".apk")) {
                        app.runOnUiThread(() -> offer("1." + build, url));
                        return;
                    }
                }
            } catch (Exception ignored) { }
        }).start();
    }

    private void offer(String version, String url) {
        if (app.isFinishing() || app.isDestroyed() || busy) return;
        busy = true;
        new AlertDialog.Builder(app).setTitle("Nová verze " + version)
            .setMessage("Stáhnout a nainstalovat? Data zůstanou zachovaná.")
            .setPositiveButton("Aktualizovat", (d, w) -> start(url))
            .setNegativeButton("Později", (d, w) -> busy = false)
            .setOnCancelListener(d -> busy = false).show();
    }

    private void start(String url) {
        if (app.getPackageManager().canRequestPackageInstalls()) { download(url); return; }
        waitingUrl = url;
        toast("Povol aplikaci Portfolio instalaci a vrať se zpět");
        try {
            app.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.getPackageName())), permissionCode);
        } catch (Exception e) { busy = false; toast("Povol instalaci z neznámých zdrojů v nastavení telefonu"); }
    }

    void onPermissionResult() {
        String url = waitingUrl;
        waitingUrl = null;
        if (url != null && app.getPackageManager().canRequestPackageInstalls()) download(url); else busy = false;
    }

    private void download(String url) {
        toast("Stahuji aktualizaci…");
        new Thread(() -> {
            PackageInstaller pi = app.getPackageManager().getPackageInstaller();
            int id = -1;
            try {
                PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                p.setAppPackageName(app.getPackageName());
                id = pi.createSession(p);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    HttpURLConnection c = open(url);
                    try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("Portfolio.apk", 0, -1)) {
                        long n = copy(in, out), len = c.getContentLengthLong();
                        if (len >= 0 && n != len) throw new IOException("neúplné stažení");
                        s.fsync(out);
                    } finally { c.disconnect(); }
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    s.commit(PendingIntent.getBroadcast(app, id, new Intent(app, InstallReceiver.class), flags).getIntentSender());
                }
            } catch (Exception e) {
                if (id >= 0) try { pi.abandonSession(id); } catch (Exception ignored) { }
                app.runOnUiThread(() -> toast("Aktualizaci se nepodařilo stáhnout"));
            }
            app.runOnUiThread(() -> busy = false);
        }).start();
    }

    private static String latest() throws IOException {
        HttpURLConnection c = open("https://api.github.com/repos/" + REPO + "/releases/latest");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            copy(in, b);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "Portfolio-Android");
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[16384];
        long n = 0;
        for (int r; (r = in.read(b)) > 0; n += r) out.write(b, 0, r);
        return n;
    }

    private void toast(String t) { Toast.makeText(app, t, Toast.LENGTH_LONG).show(); }
}
