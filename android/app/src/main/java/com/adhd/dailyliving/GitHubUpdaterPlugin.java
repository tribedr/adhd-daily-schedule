package com.adhd.dailyliving;

import android.app.Activity;
import android.content.SharedPreferences;
import android.util.Log;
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
    private static final String PREFS_NAME = "GitHubUpdaterPrefs";
    private static final String KEY_ACTIVE_COMMIT = "activeCommit";
    private static final String KEY_ACTIVE_PATH = "activePath";
    private static final String KEY_LAST_CHECK = "lastCheck";
    private static final String BASE_URL = "https://tribedr.github.io/adhd-daily-schedule/";
    private static final int TIMEOUT_MS = 10000;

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
        ret.put("isOtaActive", isOtaCurrentlyActive());
        ret.put("lastCheck", prefs.getLong(KEY_LAST_CHECK, 0));
        call.resolve(ret);
    }

    @PluginMethod
    public void checkAndApplyUpdate(PluginCall call) {
        if (!isUpdating.compareAndSet(false, true)) {
            JSObject ret = new JSObject();
            ret.put("updated", false);
            ret.put("status", "busy");
            call.resolve(ret);
            return;
        }

        executor.execute(() -> {
            try {
                String currentCommit = getCurrentCommit();
                String versionUrl = BASE_URL + "version.json?t=" + System.currentTimeMillis();
                byte[] versionBytes = downloadBytes(versionUrl);
                if (versionBytes == null) {
                    resolveStatus(call, false, "offline", currentCommit, "Could not reach GitHub");
                    return;
                }

                JSONObject remote = new JSONObject(new String(versionBytes, StandardCharsets.UTF_8));
                String remoteCommit = remote.optString("commit", "").trim();
                String remoteMsg = remote.optString("message", "Latest update");
                String remoteBase = remote.optString("baseUrl", BASE_URL);
                if (!remoteBase.endsWith("/")) remoteBase += "/";

                SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE);
                prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();

                if (remoteCommit.isEmpty() || remoteCommit.equals(currentCommit)) {
                    resolveStatus(call, false, "up-to-date", currentCommit, "Already on latest version");
                    return;
                }

                String shortSha = remoteCommit.length() > 7 ? remoteCommit.substring(0, 7) : remoteCommit;
                File stagingDir = new File(getContext().getFilesDir(), "ota_staging_" + System.currentTimeMillis());
                if (!stagingDir.mkdirs()) {
                    resolveStatus(call, false, "error", currentCommit, "Could not create staging directory");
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
                            resolveStatus(call, false, "error", currentCommit, "Failed to download index.html");
                            return;
                        }
                        continue;
                    }
                    if ("index.html".equals(name)) {
                        String html = new String(data, StandardCharsets.UTF_8);
                        if (!html.contains("<!DOCTYPE html>") || !html.contains("</html>")) {
                            deleteRecursive(stagingDir);
                            resolveStatus(call, false, "error", currentCommit, "Downloaded HTML was incomplete");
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
                    resolveStatus(call, false, "error", currentCommit, "Missing index.html in update");
                    return;
                }

                // Write version.json into staging dir
                try (FileOutputStream fos = new FileOutputStream(new File(stagingDir, "version.json"))) {
                    fos.write(versionBytes);
                }

                File finalDir = new File(getContext().getFilesDir(), "ota_" + shortSha);
                if (finalDir.exists()) {
                    deleteRecursive(finalDir);
                }
                if (!stagingDir.renameTo(finalDir)) {
                    deleteRecursive(stagingDir);
                    resolveStatus(call, false, "error", currentCommit, "Could not finalize update folder");
                    return;
                }

                String finalPath = finalDir.getAbsolutePath();

                // Persist in Capacitor's WebView settings AND our updater prefs
                SharedPreferences capPrefs = getContext().getSharedPreferences(WebView.WEBVIEW_PREFS_NAME, Activity.MODE_PRIVATE);
                capPrefs.edit().putString(WebView.CAP_SERVER_PATH, finalPath).apply();

                prefs.edit()
                    .putString(KEY_ACTIVE_COMMIT, remoteCommit)
                    .putString(KEY_ACTIVE_PATH, finalPath)
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .apply();

                // Clean up older ota_* directories
                File[] children = getContext().getFilesDir().listFiles();
                if (children != null) {
                    for (File child : children) {
                        if (child.isDirectory() && child.getName().startsWith("ota_") && !child.getAbsolutePath().equals(finalPath)) {
                            deleteRecursive(child);
                        }
                    }
                }

                JSObject ret = new JSObject();
                ret.put("updated", true);
                ret.put("status", "updated");
                ret.put("commit", remoteCommit);
                ret.put("shortCommit", shortSha);
                ret.put("message", remoteMsg);
                call.resolve(ret);

                // Reload WebView from new local OTA directory on UI thread
                getActivity().runOnUiThread(() -> {
                    try {
                        bridge.setServerBasePath(finalPath);
                    } catch (Exception ex) {
                        Log.e(TAG, "Failed to switch server base path", ex);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Update check failed", e);
                resolveStatus(call, false, "error", getCurrentCommit(), e.getMessage());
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

    private void resolveStatus(PluginCall call, boolean updated, String status, String commit, String message) {
        JSObject ret = new JSObject();
        ret.put("updated", updated);
        ret.put("status", status);
        ret.put("commit", commit);
        ret.put("shortCommit", commit != null && commit.length() > 7 ? commit.substring(0, 7) : commit);
        ret.put("message", message);
        call.resolve(ret);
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
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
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
        while ((n = is.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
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
