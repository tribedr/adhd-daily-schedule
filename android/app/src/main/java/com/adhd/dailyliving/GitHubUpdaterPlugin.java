package com.adhd.dailyliving;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.plugin.WebView;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

@CapacitorPlugin(name = "GitHubUpdater")
public class GitHubUpdaterPlugin extends Plugin {

    private static final String TAG = "GitHubUpdater";
    private static final int NATIVE_VERSION = 3;
    private static final String PREFS_NAME = "GitHubUpdaterPrefs";
    private static final String KEY_ACTIVE_COMMIT = "activeCommit";
    private static final String KEY_ACTIVE_PATH = "activePath";
    private static final String KEY_LAST_CHECK = "lastCheck";
    private static final String BASE_URL = "https://tribedr.github.io/adhd-daily-schedule/";
    private static final String DEFAULT_APK_URL = "https://github.com/tribedr/adhd-daily-schedule/releases/download/app-latest/DailyLiving-Android.apk";
    private static final int TIMEOUT_MS = 12000;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean isUpdating = new AtomicBoolean(false);

    private String readBundledCommit() {
        try (InputStream is = getContext().getAssets().open("public/version.json")) {
            String raw = readStreamToString(is);
            JSONObject obj = new JSONObject(raw);
            return obj.optString("commit", "bundled");
        } catch (Exception e) {
            return "bundled";
        }
    }

    private String getCurrentCommit() {
        SharedPreferences capPrefs = getContext().getSharedPreferences(WebView.WEBVIEW_PREFS_NAME, Activity.MODE_PRIVATE);
        String capPath = capPrefs.getString(WebView.CAP_SERVER_PATH, null);

        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
        String activePath = prefs.getString(KEY_ACTIVE_PATH, null);
        String activeCommit = prefs.getString(KEY_ACTIVE_COMMIT, null);

        if (capPath != null && activePath != null && capPath.equals(activePath) && new File(capPath, "index.html").exists() && activeCommit != null) {
            return activeCommit;
        }
        return readBundledCommit();
    }

    private boolean isOtaCurrentlyActive() {
        SharedPreferences capPrefs = getContext().getSharedPreferences(WebView.WEBVIEW_PREFS_NAME, Activity.MODE_PRIVATE);
        String capPath = capPrefs.getString(WebView.CAP_SERVER_PATH, null);
        return capPath != null && !capPath.isEmpty() && new File(capPath, "index.html").exists();
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
        JSObject ret = new JSObject();
        String commit = getCurrentCommit();
        ret.put("commit", commit);
        ret.put("shortCommit", commit.length() > 7 ? commit.substring(0, 7) : commit);
        ret.put("nativeVersion", NATIVE_VERSION);
        ret.put("isOtaActive", isOtaCurrentlyActive());
        ret.put("lastCheck", prefs.getLong(KEY_LAST_CHECK, 0));
        call.resolve(ret);
    }

    @PluginMethod
    public void checkOnly(PluginCall call) {
        executor.execute(() -> {
            try {
                String currentCommit = getCurrentCommit();
                byte[] versionBytes = downloadBytes(BASE_URL + "version.json?t=" + System.currentTimeMillis());
                if (versionBytes == null) {
                    resolveStatus(call, false, "offline", currentCommit, "Could not reach GitHub", false, DEFAULT_APK_URL);
                    return;
                }
                JSONObject remote = new JSONObject(new String(versionBytes, StandardCharsets.UTF_8));
                String remoteCommit = remote.optString("commit", "").trim();
                String remoteMsg = remote.optString("message", "Latest update");
                int remoteNative = remote.optInt("nativeVersion", 1);
                String apkUrl = remote.optString("apkUrl", DEFAULT_APK_URL);

                SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
                prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();

                boolean apkUpdateNeeded = remoteNative > NATIVE_VERSION;
                boolean webUpdateAvailable = !remoteCommit.isEmpty() && !remoteCommit.equals(currentCommit);

                JSObject ret = new JSObject();
                ret.put("updated", false);
                ret.put("webUpdateAvailable", webUpdateAvailable);
                ret.put("apkUpdateAvailable", apkUpdateNeeded);
                ret.put("status", (webUpdateAvailable || apkUpdateNeeded) ? "update-available" : "up-to-date");
                ret.put("currentCommit", currentCommit);
                ret.put("commit", remoteCommit.isEmpty() ? currentCommit : remoteCommit);
                String sc = remoteCommit.isEmpty() ? currentCommit : remoteCommit;
                ret.put("shortCommit", sc.length() > 7 ? sc.substring(0, 7) : sc);
                ret.put("message", remoteMsg);
                ret.put("nativeVersion", NATIVE_VERSION);
                ret.put("remoteNativeVersion", remoteNative);
                ret.put("apkUrl", apkUrl);
                call.resolve(ret);
            } catch (Exception e) {
                resolveStatus(call, false, "error", getCurrentCommit(), e.getMessage(), false, DEFAULT_APK_URL);
            }
        });
    }

    @PluginMethod
    public void checkAndApplyUpdate(PluginCall call) {
        if (!isUpdating.compareAndSet(false, true)) {
            resolveStatus(call, false, "busy", getCurrentCommit(), "Update already in progress", false, DEFAULT_APK_URL);
            return;
        }

        executor.execute(() -> {
            try {
                String currentCommit = getCurrentCommit();
                String versionUrl = BASE_URL + "version.json?t=" + System.currentTimeMillis();
                byte[] versionBytes = downloadBytes(versionUrl);
                if (versionBytes == null) {
                    resolveStatus(call, false, "offline", currentCommit, "Could not reach GitHub", false, DEFAULT_APK_URL);
                    return;
                }

                JSONObject remote = new JSONObject(new String(versionBytes, StandardCharsets.UTF_8));
                String remoteCommit = remote.optString("commit", "").trim();
                String remoteMsg = remote.optString("message", "Latest update");
                int remoteNative = remote.optInt("nativeVersion", 1);
                String apkUrl = remote.optString("apkUrl", DEFAULT_APK_URL);
                String remoteBase = remote.optString("baseUrl", BASE_URL);
                if (!remoteBase.endsWith("/")) remoteBase += "/";

                boolean apkUpdateNeeded = remoteNative > NATIVE_VERSION;

                SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
                prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();

                if (remoteCommit.isEmpty() || remoteCommit.equals(currentCommit)) {
                    resolveStatus(call, false, apkUpdateNeeded ? "apk-update-available" : "up-to-date",
                        currentCommit, apkUpdateNeeded ? "New Android app build available" : "Already on latest version",
                        apkUpdateNeeded, apkUrl);
                    return;
                }

                String shortSha = remoteCommit.length() > 7 ? remoteCommit.substring(0, 7) : remoteCommit;
                File stagingDir = new File(getContext().getFilesDir(), "ota_staging_" + System.currentTimeMillis());
                if (!stagingDir.mkdirs()) {
                    resolveStatus(call, false, "error", currentCommit, "Could not create staging directory", apkUpdateNeeded, apkUrl);
                    return;
                }

                JSONArray files = remote.optJSONArray("files");
                if (files == null || files.length() == 0) {
                    files = new JSONArray();
                    files.put("index.html");
                    files.put("manifest.json");
                    files.put("icon.svg");
                    files.put("sw.js");
                }

                boolean indexValid = false;
                for (int i = 0; i < files.length(); i++) {
                    String name = files.getString(i);
                    if (name.contains("..") || name.startsWith("/")) continue;
                    byte[] data = downloadBytes(remoteBase + name + "?v=" + shortSha);
                    if (data == null || data.length == 0) {
                        if ("index.html".equals(name)) {
                            deleteRecursive(stagingDir);
                            resolveStatus(call, false, "error", currentCommit, "Failed to download index.html", apkUpdateNeeded, apkUrl);
                            return;
                        }
                        continue;
                    }
                    if ("index.html".equals(name)) {
                        String html = new String(data, StandardCharsets.UTF_8);
                        if (!html.contains("<!DOCTYPE html>") || !html.contains("</html>")) {
                            deleteRecursive(stagingDir);
                            resolveStatus(call, false, "error", currentCommit, "Downloaded HTML was incomplete", apkUpdateNeeded, apkUrl);
                            return;
                        }
                        indexValid = true;
                    }
                    File outFile = new File(stagingDir, name);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(data);
                    }
                }

                if (!indexValid) {
                    deleteRecursive(stagingDir);
                    resolveStatus(call, false, "error", currentCommit, "Missing index.html in update", apkUpdateNeeded, apkUrl);
                    return;
                }

                try (FileOutputStream fos = new FileOutputStream(new File(stagingDir, "version.json"))) {
                    fos.write(versionBytes);
                }

                File finalDir = new File(getContext().getFilesDir(), "ota_" + shortSha);
                if (finalDir.exists()) deleteRecursive(finalDir);
                if (!stagingDir.renameTo(finalDir)) {
                    deleteRecursive(stagingDir);
                    resolveStatus(call, false, "error", currentCommit, "Could not finalize update folder", apkUpdateNeeded, apkUrl);
                    return;
                }

                String finalPath = finalDir.getAbsolutePath();

                SharedPreferences capPrefs = getContext().getSharedPreferences(WebView.WEBVIEW_PREFS_NAME, Activity.MODE_PRIVATE);
                capPrefs.edit().putString(WebView.CAP_SERVER_PATH, finalPath).apply();

                prefs.edit()
                    .putString(KEY_ACTIVE_COMMIT, remoteCommit)
                    .putString(KEY_ACTIVE_PATH, finalPath)
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .apply();

                File[] children = getContext().getFilesDir().listFiles();
                if (children != null) {
                    for (File child : children) {
                        if (child.isDirectory() && child.getName().startsWith("ota_") && !child.getAbsolutePath().equals(finalPath)) {
                            deleteRecursive(child);
                        }
                    }
                }

                resolveStatus(call, true, "updated", remoteCommit, remoteMsg, apkUpdateNeeded, apkUrl);

                getActivity().runOnUiThread(() -> {
                    try {
                        bridge.setServerBasePath(finalPath);
                    } catch (Exception ex) {
                        Log.e(TAG, "Failed to switch server base path", ex);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Update check failed", e);
                resolveStatus(call, false, "error", getCurrentCommit(), e.getMessage(), false, DEFAULT_APK_URL);
            } finally {
                isUpdating.set(false);
            }
        });
    }

    @PluginMethod
    public void installLatestApk(PluginCall call) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getContext().getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getContext().getPackageName()));
                permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(permIntent);
            } catch (Exception e) {
                Log.w(TAG, "Could not open unknown app sources settings", e);
            }
            JSObject ret = new JSObject();
            ret.put("started", false);
            ret.put("status", "permission-needed");
            ret.put("message", "Allow 'Install unknown apps' for Daily Living, then tap Install APK again.");
            call.resolve(ret);
            return;
        }

        if (!isUpdating.compareAndSet(false, true)) {
            JSObject ret = new JSObject();
            ret.put("started", false);
            ret.put("status", "busy");
            ret.put("message", "Download already in progress...");
            call.resolve(ret);
            return;
        }

        String requestedUrl = call.getString("apkUrl", DEFAULT_APK_URL);
        if (requestedUrl == null || requestedUrl.trim().isEmpty()) {
            requestedUrl = DEFAULT_APK_URL;
        }
        final String apkUrl = requestedUrl;

        executor.execute(() -> {
            try {
                File outApk = new File(getContext().getCacheDir(), "DailyLiving-Update.apk");
                if (outApk.exists()) outApk.delete();

                boolean ok = downloadToFile(apkUrl, outApk);
                if (!ok || !outApk.exists() || outApk.length() < 100_000) {
                    if (outApk.exists()) outApk.delete();
                    JSObject ret = new JSObject();
                    ret.put("started", false);
                    ret.put("status", "error");
                    ret.put("message", "Could not download the latest APK from GitHub.");
                    call.resolve(ret);
                    return;
                }

                Uri apkUri = FileProvider.getUriForFile(
                    getContext(),
                    getContext().getPackageName() + ".fileprovider",
                    outApk
                );

                Intent installIntent = new Intent(Intent.ACTION_VIEW);
                installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
                installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);

                getActivity().runOnUiThread(() -> {
                    try {
                        getContext().startActivity(installIntent);
                    } catch (Exception ex) {
                        Log.e(TAG, "Failed to launch APK installer", ex);
                    }
                });

                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("status", "installing");
                ret.put("message", "APK downloaded! Tap Update in the Android prompt.");
                call.resolve(ret);
            } catch (Exception e) {
                Log.e(TAG, "APK download failed", e);
                JSObject ret = new JSObject();
                ret.put("started", false);
                ret.put("status", "error");
                ret.put("message", "APK update error: " + e.getMessage());
                call.resolve(ret);
            } finally {
                isUpdating.set(false);
            }
        });
    }

    @PluginMethod
    public void resetToBundled(PluginCall call) {
        SharedPreferences capPrefs = getContext().getSharedPreferences(WebView.WEBVIEW_PREFS_NAME, Activity.MODE_PRIVATE);
        capPrefs.edit().remove(WebView.CAP_SERVER_PATH).apply();
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
        prefs.edit().remove(KEY_ACTIVE_COMMIT).remove(KEY_ACTIVE_PATH).apply();
        call.resolve();
        getActivity().runOnUiThread(() -> bridge.setServerAssetPath("public"));
    }

    private void resolveStatus(PluginCall call, boolean updated, String status, String commit, String message, boolean apkUpdateAvailable, String apkUrl) {
        JSObject ret = new JSObject();
        ret.put("updated", updated);
        ret.put("status", status);
        ret.put("commit", commit);
        ret.put("shortCommit", commit != null && commit.length() > 7 ? commit.substring(0, 7) : commit);
        ret.put("message", message);
        ret.put("nativeVersion", NATIVE_VERSION);
        ret.put("apkUpdateAvailable", apkUpdateAvailable);
        ret.put("apkUrl", apkUrl);
        call.resolve(ret);
    }

    private boolean downloadToFile(String urlStr, File dest) {
        HttpURLConnection conn = null;
        try {
            String currentUrl = urlStr;
            for (int hops = 0; hops < 6; hops++) {
                URL url = new URL(currentUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "DailyLiving-Android-Updater");
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP || code == 307 || code == 308) {
                    String next = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (next == null || next.isEmpty()) return false;
                    currentUrl = next;
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) return false;
                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                }
                return true;
            }
            return false;
        } catch (Exception e) {
            Log.e(TAG, "downloadToFile failed", e);
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private byte[] downloadBytes(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("User-Agent", "DailyLiving-Android-OTA");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String readStreamToString(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        file.delete();
    }
}
