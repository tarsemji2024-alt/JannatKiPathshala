package com.tarsem.jannatkipathshala;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.FileInputStream;
import android.widget.TextView;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.view.Gravity;
import android.app.AlertDialog;

import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.SpeechService;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** जन्नत की पाठशाला: WebView में पाठ चलते हैं, आवाज़ फोन की Text-to-Speech से आती है,
 *  और बच्चे की आवाज़ Vosk ऑफ़लाइन इंजन से बिना बीप लगातार बैकएंड में तुरंत पहचानी जाती है। */
public class MainActivity extends Activity {

    private static final String TAG = "JannatPathshala";
    private static final int REQ_MIC = 77;
    private static final float SAMPLE_RATE = 16000.0f;

    private static final String URL_MODEL_HI = "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip";
    private static final String URL_MODEL_EN = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip";

    private WebView web;
    private UpdateManager updateManager;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private int uid = 0;

    // --- Vosk लगातार सुनने वाला बैकएंड ---
    private final ExecutorService voskExec = Executors.newSingleThreadExecutor();
    private final Object voskLock = new Object();
    private Model voskModel = null;
    private String voskModelKey = null;
    private Recognizer voskRecognizer = null;
    private SpeechService speechService = null;
    private String activeGrammar = null;
    private volatile boolean wantListening = false;
    private volatile boolean voskPaused = true;
    private volatile String targetLang = "hi-IN";
    private volatile String targetGrammar = null;
    private volatile String lastPartialSent = "";

    // --- Fallback Android SpeechRecognizer (केवल तब जब Vosk मॉडल उपलब्ध न हो) ---
    private SpeechRecognizer fallbackRec;
    private boolean usingFallback = false;
    private boolean fallbackStarting = false;
    private AudioManager am;
    private boolean mutedMusic = false, mutedNotif = false, mutedSystem = false;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable fallbackRestart = () -> {
        if (wantListening && usingFallback) startFallbackInternal();
    };

    private final org.vosk.android.RecognitionListener voskListener = new org.vosk.android.RecognitionListener() {
        @Override
        public void onPartialResult(String hypothesis) {
            if (!wantListening || voskPaused) return;
            String txt = extractVoskText(hypothesis, "partial");
            if (txt.isEmpty() || txt.equals(lastPartialSent)) return;
            lastPartialSent = txt;
            js("window.__micText&&window.__micText(" + JSONObject.quote(txt) + ",false)");
        }

        @Override
        public void onResult(String hypothesis) {
            if (!wantListening || voskPaused) return;
            lastPartialSent = "";
            String txt = extractVoskText(hypothesis, "text");
            if (txt.isEmpty()) return;
            js("window.__micText&&window.__micText(" + JSONObject.quote(txt) + ",true)");
        }

        @Override
        public void onFinalResult(String hypothesis) {
            if (!wantListening || voskPaused) return;
            lastPartialSent = "";
            String txt = extractVoskText(hypothesis, "text");
            if (txt.isEmpty()) return;
            js("window.__micText&&window.__micText(" + JSONObject.quote(txt) + ",true)");
        }

        @Override
        public void onError(Exception exception) {
            Log.e(TAG, "Vosk error", exception);
            if (wantListening) {
                runOnUiThread(() -> startFallbackListening());
            }
        }

        @Override
        public void onTimeout() {
            // लगातार सुनते रहें
            if (wantListening && !voskPaused) {
                synchronized (voskLock) {
                    if (speechService != null) {
                        try {
                            speechService.reset();
                            speechService.setPause(false);
                        } catch (Exception ignored) { }
                    }
                }
            }
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int barBg = Color.parseColor(isDark ? "#17132B" : "#FFF6E5");
        getWindow().setStatusBarColor(barBg);
        getWindow().setNavigationBarColor(barBg);
        if (!isDark) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }

        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        try { LibVosk.setLogLevel(LogLevel.WARNINGS); } catch (Throwable ignored) { }

        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        web.setBackgroundColor(barBg);
        web.setWebViewClient(new WebViewClient());
        Bridge bridge = new Bridge();
        web.addJavascriptInterface(bridge, "AndroidTTS");
        web.addJavascriptInterface(bridge, "AndroidMic");
        web.addJavascriptInterface(bridge, "AndroidUpdate");
        setContentView(web);

        updateManager = new UpdateManager(this, new UpdateManager.Callback() {
            @Override
            public void onReloadWeb(String newUrl) {
                runOnUiThread(() -> { if (web != null) web.loadUrl(newUrl); });
            }
            @Override
            public void onUpdateBanner(String versionName, String notes, boolean force) {
                js("window.__showUpdateBanner&&window.__showUpdateBanner("
                        + JSONObject.quote(versionName) + ","
                        + JSONObject.quote(notes) + ","
                        + force + ")");
            }
            }

            @Override
            public void onDownloadComplete(String filePath, String versionName) {
                js("window.__onUpdateDownloaded&&window.__onUpdateDownloaded("
                        + JSONObject.quote(filePath) + "," + JSONObject.quote(versionName) + ")");
        });
        updateManager.cleanupOldApk();

        tts = new TextToSpeech(this, status -> {
            ttsReady = (status == TextToSpeech.SUCCESS);
            if (!ttsReady) toast("आवाज़ (Text-to-speech) चालू नहीं हो पाई");
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { js("window.__ttsDone&&window.__ttsDone()"); }
            @Override public void onError(String id) { js("window.__ttsDone&&window.__ttsDone()"); }
            @Override public void onRangeStart(String id, int start, int end, int frame) {
                js("window.__ttsRange&&window.__ttsRange(" + start + ")");
            }
        });

        web.loadUrl(updateManager.getStartUrl());
        mainHandler.postDelayed(() -> {
            if (updateManager != null) updateManager.checkForUpdates(false);
        }, 2500);

        // पहली बार खुलने पर यदि हिंदी या English आवाज़ फ़ाइलें नहीं हैं तो प्रोग्रेस बार के साथ डाउनलोड करें
        ensureBothModelsOnFirstLaunch();
    }

    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void toast(String m) {
        runOnUiThread(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
    }

    private boolean hasMicPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private static String modelKeyFor(String lang) {
        return (lang != null && lang.toLowerCase(Locale.US).startsWith("hi")) ? "hi" : "en";
    }

    private static boolean sameStr(String a, String b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.equals(b);
    }

    private static String extractVoskText(String json, String field) {
        if (json == null || json.isEmpty()) return "";
        try {
            String s = new JSONObject(json).optString(field, "");
            if (s == null) return "";
            s = s.replace("[unk]", " ").replaceAll("\\s+", " ").trim();
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    private boolean isModelReady(String key) {
        File modelDir = new File(new File(getFilesDir(), "vosk-models"), key);
        return new File(modelDir, ".ready").exists() && new File(modelDir, "conf").exists();
    }

    /** पहली बार ऐप खुलने पर हिंदी व English दोनों आवाज़ फ़ाइलें इंटरनेट से डाउनलोड करके सेव करें। */
    private void ensureBothModelsOnFirstLaunch() {
        boolean hiReady = isModelReady("hi");
        boolean enReady = isModelReady("en");
        if (hiReady && enReady) {
            preloadHindiModelAsync();
            return;
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);

        TextView statusTv = new TextView(this);
        statusTv.setText("पहली बार आवाज़ की फ़ाइलें डाउनलोड हो रही हैं…\nकृपया इंटरनेट चालू रखें (केवल एक बार)");
        statusTv.setTextSize(15f);
        statusTv.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(statusTv);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad / 2;
        box.addView(pb, lp);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("⬇️ ऐप सेटअप (पहली बार)")
                .setView(box)
                .setCancelable(false)
                .create();
        dlg.show();

        voskExec.execute(() -> {
            String[] keys = new String[]{"hi", "en"};
            String[] labels = new String[]{"हिंदी आवाज़ (1/2)", "English आवाज़ (2/2)"};
            boolean allOk = true;

            for (int i = 0; i < keys.length; i++) {
                String k = keys[i];
                String label = labels[i];
                if (isModelReady(k)) continue;

                File modelDir = new File(new File(getFilesDir(), "vosk-models"), k);
                String urlStr = "hi".equals(k) ? URL_MODEL_HI : URL_MODEL_EN;
                try {
                    deleteRecursive(modelDir);
                    modelDir.mkdirs();
                    boolean ok = downloadAndUnzipModelWithProgress(urlStr, modelDir, label, statusTv, pb);
                    if (ok && new File(modelDir, "conf").exists()) {
                        new File(modelDir, ".ready").createNewFile();
                    } else {
                        allOk = false;
                        break;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "First-launch model download failed for " + k, e);
                    allOk = false;
                    break;
                }
            }

            final boolean success = allOk;
            runOnUiThread(() -> {
                try { dlg.dismiss(); } catch (Exception ignored) { }
                if (success) {
                    toast("✅ आवाज़ की सभी फ़ाइलें तैयार हैं! अब ऐप ऑफ़लाइन चलेगा।");
                    preloadHindiModelAsync();
                } else if (!isFinishing()) {
                    new AlertDialog.Builder(this)
                            .setTitle("⚠️ इंटरनेट कनेक्शन चाहिए")
                            .setMessage("आवाज़ की फ़ाइलें डाउनलोड नहीं हो पाईं। कृपया इंटरनेट चालू करके दोबारा कोशिश करें।")
                            .setCancelable(false)
                            .setPositiveButton("दोबारा कोशिश करें", (d, w) -> ensureBothModelsOnFirstLaunch())
                            .setNegativeButton("बाद में", null)
                            .show();
                }
            });
        });
    }

    private void preloadHindiModelAsync() {
        voskExec.execute(() -> {
            try {
                File dir = ensureModelFiles("hi");
                if (dir != null) {
                    synchronized (voskLock) {
                        if (voskModel == null) {
                            voskModel = new Model(dir.getAbsolutePath());
                            voskModelKey = "hi";
                            Log.i(TAG, "Hindi Vosk model preloaded.");
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Preload Hindi Vosk failed: " + t.getMessage());
            }
        });
    }

    private boolean downloadAndUnzipModelWithProgress(String urlStr, File destDir, String label,
                                                      TextView statusTv, ProgressBar pb) throws IOException {
        File tmpDir = new File(getCacheDir(), "vosk_tmp");
        if (!tmpDir.exists()) tmpDir.mkdirs();
        File zipFile = new File(tmpDir, "model.zip");
        if (zipFile.exists()) zipFile.delete();

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(true);
        try {
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return false;
            }
            long total = conn.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream fos = new FileOutputStream(zipFile)) {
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
                            final long mbDone = downloaded / (1024L * 1024L);
                            final long mbTotal = Math.max(1L, total / (1024L * 1024L));
                            runOnUiThread(() -> {
                                pb.setIndeterminate(false);
                                pb.setProgress(pShow);
                                statusTv.setText(label + " डाउनलोड हो रही है… " + pShow + "% (" + mbDone + "/" + mbTotal + " MB)");
                            });
                        }
                    }
                }
                fos.flush();
            }
        } finally {
            conn.disconnect();
        }

        runOnUiThread(() -> {
            pb.setIndeterminate(true);
            statusTv.setText(label + " सेट की जा रही है… कृपया प्रतीक्षा करें");
        });

        String destCanonical = destDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            byte[] buf = new byte[16384];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                int slash = name.indexOf('/');
                if (slash < 0 || slash == name.length() - 1) continue;
                String rel = name.substring(slash + 1);
                File outFile = new File(destDir, rel);
                if (!outFile.getCanonicalPath().startsWith(destCanonical)) {
                    throw new IOException("Unsafe zip entry: " + rel);
                }
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                }
                zis.closeEntry();
            }
        } finally {
            zipFile.delete();
        }
        return true;
    }

    /** मॉडल फाइलें filesDir में तैयार करें: पहले कैश, फिर APK assets, फिर ऑनलाइन ऑटो-डाउनलोड। */
    private File ensureModelFiles(String key) {
        File baseDir = new File(getFilesDir(), "vosk-models");
        File modelDir = new File(baseDir, key);
        File ready = new File(modelDir, ".ready");
        if (ready.exists() && new File(modelDir, "conf").exists()) {
            return modelDir;
        }

        // 1) APK assets से अनपैक करें (100% ऑफ़लाइन)
        try {
            String assetRoot = "vosk-models/" + key;
            String[] entries = getAssets().list(assetRoot);
            if (entries != null && entries.length > 0) {
                deleteRecursive(modelDir);
                modelDir.mkdirs();
                copyAssetDir(getAssets(), assetRoot, modelDir);
                if (new File(modelDir, "conf").exists()) {
                    ready.createNewFile();
                    return modelDir;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Asset unpack failed for " + key, e);
        }

        // 2) अगर assets में नहीं है तो इंटरनेट से एक बार डाउनलोड करके सेव करें
        String urlStr = "hi".equals(key) ? URL_MODEL_HI : URL_MODEL_EN;
        try {
            deleteRecursive(modelDir);
            modelDir.mkdirs();
            if (downloadAndUnzipModel(urlStr, modelDir) && new File(modelDir, "conf").exists()) {
                ready.createNewFile();
                return modelDir;
            }
        } catch (Exception e) {
            Log.w(TAG, "Online model download failed for " + key, e);
        }
        return null;
    }

    private static void copyAssetDir(AssetManager am, String assetPath, File outDir) throws IOException {
        String[] list = am.list(assetPath);
        if (list != null && list.length > 0) {
            outDir.mkdirs();
            for (String child : list) {
                copyAssetDir(am, assetPath + "/" + child, new File(outDir, child));
            }
        } else {
            try (InputStream in = am.open(assetPath);
                 FileOutputStream out = new FileOutputStream(outDir)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (IOException ignored) {
                // खाली फ़ोल्डर
            }
        }
    }

    private static boolean downloadAndUnzipModel(String urlStr, File destDir) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(45000);
        conn.setInstanceFollowRedirects(true);
        if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            return false;
        }
        String destCanonical = destDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(conn.getInputStream()))) {
            ZipEntry entry;
            byte[] buf = new byte[16384];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                int slash = name.indexOf('/');
                if (slash < 0 || slash == name.length() - 1) continue;
                String rel = name.substring(slash + 1);
                File outFile = new File(destDir, rel);
                if (!outFile.getCanonicalPath().startsWith(destCanonical)) {
                    throw new IOException("Unsafe zip entry: " + rel);
                }
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                }
                zis.closeEntry();
            }
        } finally {
            conn.disconnect();
        }
        return true;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }

    /** तुरंत Vosk बैकएंड से सुनना शुरू करें (यदि भाषा व grammar वही हैं तो 0ms में unpause)। */
    private void requestStartListening(String lang, String grammarJson) {
        if (!hasMicPermission()) {
            wantListening = false;
            runOnUiThread(() -> {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                js("window.__micErr&&window.__micErr('perm')");
            });
            return;
        }

        targetLang = (lang == null || lang.isEmpty()) ? "hi-IN" : lang;
        targetGrammar = (grammarJson == null || grammarJson.trim().isEmpty()) ? null : grammarJson.trim();
        wantListening = true;
        lastPartialSent = "";

        final String reqKey = modelKeyFor(targetLang);
        final String reqGrammar = targetGrammar;

        // FAST PATH: वही मॉडल और वही grammar पहले से चालू है -> सीधे unpause (0ms देरी, कोई बीप नहीं)
        synchronized (voskLock) {
            if (!usingFallback && speechService != null && voskModel != null
                    && reqKey.equals(voskModelKey) && sameStr(activeGrammar, reqGrammar)) {
                try {
                    voskPaused = false;
                    speechService.reset();
                    speechService.setPause(false);
                    return;
                } catch (Exception e) {
                    Log.w(TAG, "Fast resume failed, recreating service", e);
                }
            }
        }

        // मॉडल बदलना या पहली बार SpeechService बनाना (बैकग्राउंड थ्रेड पर)
        voskExec.execute(() -> {
            if (!wantListening) return;
            try {
                // पुराना fallback बंद रखें
                runOnUiThread(this::stopFallbackOnly);
                usingFallback = false;

                File modelDir = ensureModelFiles(reqKey);
                if (modelDir == null) {
                    Log.w(TAG, "Vosk model unavailable for " + reqKey + ", switching to Android fallback.");
                    runOnUiThread(this::startFallbackListening);
                    return;
                }

                synchronized (voskLock) {
                    stopVoskServiceLocked();

                    if (voskModel == null || !reqKey.equals(voskModelKey)) {
                        if (voskModel != null) {
                            try { voskModel.close(); } catch (Exception ignored) { }
                            voskModel = null;
                            voskModelKey = null;
                        }
                        voskModel = new Model(modelDir.getAbsolutePath());
                        voskModelKey = reqKey;
                    }

                    if (reqGrammar != null) {
                        try {
                            voskRecognizer = new Recognizer(voskModel, SAMPLE_RATE, reqGrammar);
                        } catch (Exception e) {
                            Log.w(TAG, "Grammar init failed, falling back to open vocab", e);
                            voskRecognizer = new Recognizer(voskModel, SAMPLE_RATE);
                        }
                    } else {
                        voskRecognizer = new Recognizer(voskModel, SAMPLE_RATE);
                    }
                    activeGrammar = reqGrammar;

                    speechService = new SpeechService(voskRecognizer, SAMPLE_RATE);
                    speechService.startListening(voskListener);
                    if (wantListening && reqKey.equals(modelKeyFor(targetLang)) && sameStr(reqGrammar, targetGrammar)) {
                        voskPaused = false;
                        speechService.setPause(false);
                    } else {
                        voskPaused = true;
                        speechService.setPause(true);
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "Vosk start failed, using fallback", t);
                runOnUiThread(this::startFallbackListening);
            }
        });
    }

    /** TTS बोलते समय केवल pause करें — माइक तोड़ना नहीं है ताकि अगले ही पल तुरंत सुन सके। */
    private void pauseListening() {
        wantListening = false;
        voskPaused = true;
        lastPartialSent = "";
        synchronized (voskLock) {
            if (speechService != null) {
                try {
                    speechService.setPause(true);
                    speechService.reset();
                } catch (Exception ignored) { }
            }
        }
        if (usingFallback) {
            runOnUiThread(this::stopFallbackOnly);
        }
    }

    private void stopVoskServiceLocked() {
        voskPaused = true;
        if (speechService != null) {
            try { speechService.stop(); } catch (Exception ignored) { }
            try { speechService.shutdown(); } catch (Exception ignored) { }
            speechService = null;
        }
        if (voskRecognizer != null) {
            try { voskRecognizer.close(); } catch (Exception ignored) { }
            voskRecognizer = null;
        }
        activeGrammar = null;
    }

    // ---------- Fallback: Android SpeechRecognizer (यदि Vosk मॉडल न मिले) ----------
    private void muteBeep() {
        if (am == null) return;
        try { if (!mutedMusic && !am.isStreamMute(AudioManager.STREAM_MUSIC)) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0); mutedMusic = true; } } catch (Exception ignored) { }
        try { if (!mutedNotif && !am.isStreamMute(AudioManager.STREAM_NOTIFICATION)) { am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0); mutedNotif = true; } } catch (Exception ignored) { }
        try { if (!mutedSystem && !am.isStreamMute(AudioManager.STREAM_SYSTEM)) { am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0); mutedSystem = true; } } catch (Exception ignored) { }
    }

    private void unmuteBeep() {
        if (am == null) return;
        try { if (mutedMusic) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); mutedMusic = false; } } catch (Exception ignored) { }
        try { if (mutedNotif) { am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0); mutedNotif = false; } } catch (Exception ignored) { }
        try { if (mutedSystem) { am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0); mutedSystem = false; } } catch (Exception ignored) { }
    }

    private void startFallbackListening() {
        if (!wantListening) return;
        usingFallback = true;
        mainHandler.removeCallbacks(fallbackRestart);
        startFallbackInternal();
    }

    private void startFallbackInternal() {
        if (!wantListening || !usingFallback || fallbackStarting) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return;
        fallbackStarting = true;
        muteBeep();
        if (fallbackRec == null) {
            fallbackRec = SpeechRecognizer.createSpeechRecognizer(this);
            fallbackRec.setRecognitionListener(new android.speech.RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) { fallbackStarting = false; }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float rms) { }
                @Override public void onBufferReceived(byte[] b) { }
                @Override public void onEndOfSpeech() { }
                @Override public void onEvent(int t, Bundle p) { }
                @Override public void onPartialResults(Bundle p) { if (wantListening) sendFallback(p, false); }
                @Override public void onResults(Bundle p) {
                    fallbackStarting = false;
                    if (!wantListening) return;
                    if (!sendFallback(p, true)) mainHandler.postDelayed(fallbackRestart, 120);
                }
                @Override public void onError(int code) {
                    fallbackStarting = false;
                    if (!wantListening || !usingFallback) return;
                    mainHandler.postDelayed(fallbackRestart, 250);
                }
            });
        }
        try { fallbackRec.cancel(); } catch (Exception ignored) { }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, targetLang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        try {
            fallbackRec.startListening(i);
        } catch (Exception e) {
            fallbackStarting = false;
            mainHandler.postDelayed(fallbackRestart, 350);
        }
    }

    private boolean sendFallback(Bundle p, boolean fin) {
        ArrayList<String> r = p == null ? null : p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (r == null || r.isEmpty()) return false;
        StringBuilder sb = new StringBuilder();
        for (String s : r) {
            if (s == null) continue;
            s = s.trim();
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\u001f');
            sb.append(s);
        }
        if (sb.length() == 0) return false;
        js("window.__micText&&window.__micText(" + JSONObject.quote(sb.toString()) + "," + fin + ")");
        return true;
    }

    private void stopFallbackOnly() {
        fallbackStarting = false;
        mainHandler.removeCallbacks(fallbackRestart);
        if (fallbackRec != null) {
            try { fallbackRec.cancel(); } catch (Exception ignored) { }
        }
        unmuteBeep();
    }

    private void destroyFallback() {
        stopFallbackOnly();
        if (fallbackRec != null) {
            try { fallbackRec.destroy(); } catch (Exception ignored) { }
            fallbackRec = null;
        }
        usingFallback = false;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_MIC) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
                js("window.__micGranted&&window.__micGranted()");
            } else {
                toast("माइक की अनुमति के बिना बच्चे की आवाज़ नहीं सुन पाएँगे। Settings में जाकर अनुमति दें।");
            }
        }
    }

    /** JavaScript से बुलाई जाने वाली सुविधाएँ। */
    private class Bridge {
        @JavascriptInterface
        public void speak(String text, String lang, float rate) {
            if (!ttsReady) return;
            pauseListening();
            runOnUiThread(() -> {
                unmuteBeep();
                Locale loc = Locale.forLanguageTag(lang);
                int r = tts.setLanguage(loc);
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    toast("इस भाषा की आवाज़ इंस्टॉल नहीं है। फोन की Settings > Text-to-speech में जाकर "
                            + (lang.startsWith("hi") ? "हिंदी" : "English") + " आवाज़ डाउनलोड करें।");
                }
                tts.setSpeechRate(rate);
                uid++;
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + uid);
            });
        }

        @JavascriptInterface
        public void stop() {
            runOnUiThread(() -> {
                if (tts != null) tts.stop();
            });
        }

        @JavascriptInterface
        public void startMic(String lang) {
            requestStartListening(lang, "");
        }

        @JavascriptInterface
        public void startMicWithGrammar(String lang, String grammarJson) {
            requestStartListening(lang, grammarJson);
        }

        @JavascriptInterface
        public void stopMic() {
            pauseListening();
        }

        @JavascriptInterface
        public void checkUpdate() {
            if (updateManager != null) updateManager.checkForUpdates(true);
        }

        @JavascriptInterface
        public void startUpdate() {
            if (updateManager != null) {
                runOnUiThread(() -> updateManager.startPendingUpdateFromBanner());
            }

        @JavascriptInterface
        public void downloadUpdate() {
            if (updateManager != null) {
                runOnUiThread(() -> updateManager.downloadApkToDownloads());
            }
        }

        @JavascriptInterface
        public void installNow() {
            if (updateManager != null) {
                runOnUiThread(() -> updateManager.uninstallOldAndInstallNew());
            }
        }
        }

        @JavascriptInterface
        public String getAppVersion() {
            return updateManager != null ? updateManager.getCurrentVersionName() : "1.0";
        }
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.__backPressed?window.__backPressed():false", value -> {
            if (!"true".equals(value)) {
                unmuteBeep();
                finish();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (updateManager != null) updateManager.resumePendingInstall();
    }

    @Override
    protected void onPause() {
        super.onPause();
        wantListening = false;
        if (tts != null) tts.stop();
        stopFallbackOnly();
        voskExec.execute(() -> {
            synchronized (voskLock) {
                stopVoskServiceLocked();
            }
        });
    }

    @Override
    protected void onDestroy() {
        wantListening = false;
        destroyFallback();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        voskExec.execute(() -> {
            synchronized (voskLock) {
                stopVoskServiceLocked();
                if (voskModel != null) {
                    try { voskModel.close(); } catch (Exception ignored) { }
                    voskModel = null;
                    voskModelKey = null;
                }
            }
        });
        voskExec.shutdown();
        if (updateManager != null) updateManager.shutdown();
        super.onDestroy();
    }
}
