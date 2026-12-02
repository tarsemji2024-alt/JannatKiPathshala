package com.tarsem.jannatkipathshala;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.core.content.pm.PackageInfoCompat;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * जन्नत की पाठशाला — इन-ऐप अपडेट मैनेजर
 * 1) पूरा APK अपडेट (versionCode बढ़ने पर पॉपअप + होम बैनर + डाउनलोड + ऑटो इंस्टॉल)
 * 2) तुरंत पाठ अपडेट (htmlUrl व contentVersion बढ़ने पर 1 सेकंड में नया index.html लोड)
 */
public class UpdateManager {

    private static final String TAG = "JkpUpdate";
    private static final String PREFS = "jkp_update_prefs";
    private static final String KEY_CONTENT_VER = "content_ver";
    private static final String KEY_CONTENT_APP_CODE = "content_app_code";

    // =========================================================================
    // यहाँ अपनी version.json फ़ाइल का लाइव लिंक डालें (GitHub Raw या Firebase Hosting):
    // उदाहरण (GitHub):   https://raw.githubusercontent.com/tarsemji2024-alt/JannatKiPathshala/main/version.json
    // उदाहरण (Firebase): https://YOUR-PROJECT.web.app/version.json
    // =========================================================================
    public static final String UPDATE_JSON_URL =
            "https://raw.githubusercontent.com/tarsemji2024-alt/JannatKiPathshala/refs/heads/main/version.json";

    public interface Callback {
        void onReloadWeb(String newUrl);
        void onUpdateBanner(String versionName, String notes, boolean force);
    }

    private final Activity activity;
    private final Callback callback;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    private volatile boolean checking = false;
    private volatile boolean downloading = false;
    private File pendingInstallApk = null;

    // आखिरी बार मिली APK अपडेट की जानकारी (होम बैनर बटन दबाने के लिए)
    private String lastApkUrl = null;
    private String lastVersionName = null;
    private String lastNotes = null;
    private boolean lastForce = false;

    public UpdateManager(Activity activity, Callback callback) {
        this.activity = activity;
        this.callback = callback;
    }

    public long getCurrentVersionCode() {
        try {
            PackageInfo pi = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return PackageInfoCompat.getLongVersionCode(pi);
        } catch (Exception e) {
            return 1L;
        }
    }

    public String getCurrentVersionName() {
        try {
            PackageInfo pi = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "1.0";
        } catch (Exception e) {
            return "1.0";
        }
    }

    /**
     * WebView के लिए शुरुआती URL:
     * अगर इसी APK वर्ज़न के लिए नया लाइव index.html डाउनलोड हुआ है तो उसे खोलें,
     * वरना APK के अंदर का assets/index.html खोलें।
     */
    public String getStartUrl() {
        SharedPreferences sp = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long savedForAppCode = sp.getLong(KEY_CONTENT_APP_CODE, -1L);
        long curCode = getCurrentVersionCode();
        File liveDir = new File(activity.getFilesDir(), "live_web");
        File liveHtml = new File(liveDir, "index.html");

        if (savedForAppCode == curCode && liveHtml.exists() && liveHtml.length() > 1024) {
            return "file://" + liveHtml.getAbsolutePath();
        }
        // नया APK इंस्टॉल होने पर पुराना live_web साफ़ कर दें
        if (savedForAppCode != -1L && savedForAppCode != curCode) {
            deleteFileOrDir(liveDir);
            sp.edit().remove(KEY_CONTENT_VER).remove(KEY_CONTENT_APP_CODE).apply();
        }
        return "file:///android_asset/index.html";
    }

    /** पुरानी डाउनलोड हुई update.apk फ़ाइल को ऐप शुरू होते ही साफ़ करें। */
    public void cleanupOldApk() {
        exec.execute(() -> {
            File apk = new File(new File(activity.getCacheDir(), "updates"), "update.apk");
            if (apk.exists()) {
                apk.delete();
            }
        });
    }

    /**
     * सर्वर से version.json पढ़कर अपडेट जाँचें।
     * @param manual true होने पर "ऐप पहले से अपडेट है" या एरर संदेश Toast में दिखेगा।
     */
    public void checkForUpdates(boolean manual) {
        if (checking || downloading) {
            if (manual) toast("अपडेट की जाँच चल रही है…");
            return;
        }
        if (UPDATE_JSON_URL.contains("USERNAME") || UPDATE_JSON_URL.contains("YOUR-PROJECT")) {
            if (manual) {
                toast("पहले UpdateManager.java में अपनी version.json का लिंक डालें।");
            }
            return;
        }
        checking = true;
        exec.execute(() -> {
            try {
                String jsonStr = fetchString(UPDATE_JSON_URL + "?t=" + System.currentTimeMillis());
                JSONObject obj = new JSONObject(jsonStr);

                long remoteCode = obj.optLong("versionCode", 0L);
                String remoteName = obj.optString("versionName", String.valueOf(remoteCode));
                String apkUrl = obj.optString("apkUrl", "").trim();
                String notes = obj.optString("notes", "नया अपडेट उपलब्ध है। बेहतर अनुभव के लिए अभी अपडेट करें।");
                boolean force = obj.optBoolean("force", false);

                long localCode = getCurrentVersionCode();

                // 1) पहले पूरा APK अपडेट जाँचें
                if (remoteCode > localCode && !apkUrl.isEmpty()) {
                    lastApkUrl = apkUrl;
                    lastVersionName = remoteName;
                    lastNotes = notes;
                    lastForce = force;
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing()) return;
                        if (callback != null) {
                            callback.onUpdateBanner(remoteName, notes, force);
                        }
                        showApkUpdateDialog(remoteName, notes, apkUrl, force);
                    });
                    return;
                }

                // 2) फिर हल्का लाइव पाठ (index.html) अपडेट जाँचें
                int remoteContentVer = obj.optInt("contentVersion", 0);
                String htmlUrl = obj.optString("htmlUrl", "").trim();
                SharedPreferences sp = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                int localContentVer = sp.getInt(KEY_CONTENT_VER, 0);

                if (remoteContentVer > localContentVer && !htmlUrl.isEmpty()) {
                    boolean ok = downloadLiveHtml(htmlUrl, remoteContentVer, localCode);
                    if (ok) {
                        File liveHtml = new File(new File(activity.getFilesDir(), "live_web"), "index.html");
                        toast("✅ नए पाठ अपडेट हो गए हैं!");
                        if (callback != null) {
                            callback.onReloadWeb("file://" + liveHtml.getAbsolutePath());
                        }
                        return;
                    }
                }

                if (manual) {
                    toast("✅ आपका ऐप (v" + getCurrentVersionName() + ") पहले से नवीनतम है।");
                }
            } catch (Exception e) {
                Log.w(TAG, "Update check failed: " + e.getMessage());
                if (manual) {
                    toast("अपडेट जाँच नहीं हो सकी। इंटरनेट कनेक्शन जाँचें।");
                }
            } finally {
                checking = false;
            }
        });
    }

    /** होम स्क्रीन के बैनर पर "अभी अपडेट करें" दबाने पर चलेगा। */
    public void startPendingUpdateFromBanner() {
        if (lastApkUrl != null && !lastApkUrl.isEmpty()) {
            downloadAndInstallApk(lastApkUrl, lastVersionName != null ? lastVersionName : "");
        } else {
            checkForUpdates(true);
        }
    }

    /** Android Settings से "Install unknown apps" अनुमति देकर वापस आने पर इंस्टॉलर खुद खोलें। */
    public void resumePendingInstall() {
        if (pendingInstallApk != null && pendingInstallApk.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                    || activity.getPackageManager().canRequestPackageInstalls()) {
                File apk = pendingInstallApk;
                pendingInstallApk = null;
                launchInstaller(apk);
            }
        }
    }

    private void showApkUpdateDialog(String versionName, String notes, String apkUrl, boolean force) {
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle("🎉 नया अपडेट आ चुका है (v" + versionName + ")")
                .setMessage(notes)
                .setCancelable(!force)
                .setPositiveButton("अभी अपडेट करें", (d, w) -> downloadAndInstallApk(apkUrl, versionName));
        if (!force) {
            b.setNegativeButton("बाद में", null);
        }
        b.show();
    }

    private void downloadAndInstallApk(String apkUrl, String versionName) {
        if (downloading) return;
        downloading = true;

        // प्रोग्रेस डायलॉग बनाएं
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);

        TextView statusTv = new TextView(activity);
        statusTv.setText("अपडेट डाउनलोड हो रहा है… 0%");
        statusTv.setTextSize(16f);
        statusTv.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(statusTv);

        ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad / 2;
        box.addView(pb, lp);

        AlertDialog progDlg = new AlertDialog.Builder(activity)
                .setTitle("⬇️ अपडेट (v" + versionName + ")")
                .setView(box)
                .setCancelable(false)
                .create();
        progDlg.show();

        exec.execute(() -> {
            File outDir = new File(activity.getCacheDir(), "updates");
            if (!outDir.exists()) outDir.mkdirs();
            File apkFile = new File(outDir, "update.apk");
            if (apkFile.exists()) apkFile.delete();

            HttpURLConnection conn = null;
            try {
                conn = openWithRedirects(apkUrl);
                long total = conn.getContentLengthLong();
                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream fos = new FileOutputStream(apkFile)) {
                    byte[] buf = new byte[16384];
                    long downloaded = 0;
                    int lastPct = -1;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        downloaded += n;
                        if (total > 0) {
                            int pct = (int) Math.min(100, (downloaded * 100L) / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                final int pShow = pct;
                                activity.runOnUiThread(() -> {
                                    pb.setIndeterminate(false);
                                    pb.setProgress(pShow);
                                    statusTv.setText("अपडेट डाउनलोड हो रहा है… " + pShow + "%");
                                });
                            }
                        } else {
                            final long kb = downloaded / 1024L;
                            activity.runOnUiThread(() -> {
                                pb.setIndeterminate(true);
                                statusTv.setText("डाउनलोड हो रहा है… " + kb + " KB");
                            });
                        }
                    }
                    fos.flush();
                }
                if (!apkFile.exists() || apkFile.length() < 100000L) {
                    throw new IOException("डाउनलोड की गई APK फ़ाइल अधूरी या खाली है");
                }

                activity.runOnUiThread(() -> {
                    try { progDlg.dismiss(); } catch (Exception ignored) { }
                    installApk(apkFile);
                });
            } catch (Exception e) {
                Log.e(TAG, "APK download failed", e);
                if (apkFile.exists()) apkFile.delete();
                activity.runOnUiThread(() -> {
                    try { progDlg.dismiss(); } catch (Exception ignored) { }
                    toast("अपडेट डाउनलोड नहीं हो पाया। कृपया इंटरनेट जाँचकर फिर प्रयास करें।");
                });
            } finally {
                if (conn != null) conn.disconnect();
                downloading = false;
            }
        });
    }

    private void installApk(File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apkFile;
            toast("कृपया 'Allow from this source' चालू करें — वापस आते ही अपडेट इंस्टॉल हो जाएगा।");
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(perm);
            return;
        }
        launchInstaller(apkFile);
    }

    private void launchInstaller(File apkFile) {
        try {
            Uri uri = FileProvider.getUriForFile(
                    activity, activity.getPackageName() + ".fileprovider", apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Install launch failed", e);
            toast("इंस्टॉल स्क्रीन खुल नहीं पाई।");
        }
    }

    private boolean downloadLiveHtml(String htmlUrl, int newContentVer, long appCode) {
        try {
            String htmlData = fetchString(htmlUrl + "?t=" + System.currentTimeMillis());
            if (!htmlData.contains("<html") || !htmlData.contains("</html>")) {
                return false;
            }
            File liveDir = new File(activity.getFilesDir(), "live_web");
            if (!liveDir.exists()) liveDir.mkdirs();

            // होम स्क्रीन की फोटो (jannat.jpg) को भी साथ कॉपी करें ताकि <img src="jannat.jpg"> दिखती रहे
            File imgOut = new File(liveDir, "jannat.jpg");
            if (!imgOut.exists()) {
                try (InputStream in = activity.getAssets().open("jannat.jpg");
                     FileOutputStream fos = new FileOutputStream(imgOut)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                } catch (Exception ignored) { }
            }

            File tmp = new File(liveDir, "index.html.tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(htmlData.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            File target = new File(liveDir, "index.html");
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) return false;

            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_CONTENT_VER, newContentVer)
                    .putLong(KEY_CONTENT_APP_CODE, appCode)
                    .apply();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Live HTML download failed: " + e.getMessage());
            return false;
        }
    }

    private static HttpURLConnection openWithRedirects(String urlStr) throws IOException {
        String current = urlStr;
        for (int hops = 0; hops < 6; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "JannatKiPathshala-Updater");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("Empty redirect");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String fetchString(String urlStr) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr);
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            return baos.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private static void deleteFileOrDir(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) {
                for (File c : list) deleteFileOrDir(c);
            }
        }
        f.delete();
    }

    private void toast(String msg) {
        activity.runOnUiThread(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
    }

    public void shutdown() {
        exec.shutdownNow();
    }
}
