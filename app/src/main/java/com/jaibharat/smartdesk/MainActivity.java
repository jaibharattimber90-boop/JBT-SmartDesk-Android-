package com.jaibharat.smartdesk;

import android.app.Activity;
import android.Manifest;
import android.content.pm.PackageManager;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.RecognitionListener;
import android.speech.tts.TextToSpeech;
import android.os.Build;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.Locale;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private FrameLayout root;
    private WebView webView;
    private WebView printWebView;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER_REQUEST = 4102;
    private static final String APP_BASE_URL = "https://jai-bharat-timbers.web.app/";
    private static final String UPDATE_URL = APP_BASE_URL + "?jbt_app_update=1";
    private final ExecutorService updateExecutor = Executors.newSingleThreadExecutor();
    private static final int AUDIO_PERMISSION_REQUEST = 4103;
    private SpeechRecognizer speechRecognizer;
    private TextToSpeech textToSpeech;
    private String pendingSpeechLanguage = "en-IN";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        webView = new WebView(this);
        configureWebView(webView);
        webView.addJavascriptInterface(new AndroidBridge(), "jbtAndroid");
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try { startActivityForResult(params.createIntent(), FILE_CHOOSER_REQUEST); }
                catch (Exception e) { fileCallback = null; return false; }
                return true;
            }
        });
        root.addView(webView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        textToSpeech = new TextToSpeech(this, status -> { if (status == TextToSpeech.SUCCESS && textToSpeech != null) textToSpeech.setLanguage(new Locale("en", "IN")); });
        hideSystemStatusBar();
        // Fetch the newest hosted SmartDesk HTML before showing the login screen.
        // If the network is unavailable, start from the last known-good cached/bundled copy.
        // Both versions use APP_BASE_URL, preserving the existing WebView localStorage.
        loadLatestHtmlBeforeStartup();
    }

    private void loadLatestHtmlBeforeStartup() {
        // Always start from the HTML packaged in this APK. The old startup path
        // downloaded Firebase Hosting HTML first, so a stale/broken website build
        // could silently replace the known-good tablet app on every launch.
        // Keep localStorage untouched; only the HTML source selection changes.
        updateExecutor.execute(() -> {
            String startupHtml;
            try (InputStream in = getAssets().open("index.html")) {
                startupHtml = readFully(in);
            } catch (Exception assetError) {
                startupHtml = readStartupHtml();
            }
            final String htmlToLoad = startupHtml;
            runOnUiThread(() -> {
                if (webView != null && !isFinishing()) {
                    webView.loadDataWithBaseURL(APP_BASE_URL,
                        applyAndroidHtmlFixes(htmlToLoad), "text/html", "UTF-8", null);
                }
            });
        });
    }

    // Hide the Android status bar (clock, notifications and battery) while SmartDesk is open.
    // Android may temporarily reveal system bars on an edge swipe; IMMERSIVE_STICKY hides them again.
    private void hideSystemStatusBar() {
        getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN, android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        final int flags = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemStatusBar();
    }

    private String readStartupHtml() {
        File cached = new File(getFilesDir(), "smartdesk_latest.html");
        if (cached.isFile() && cached.length() > 10000) {
            try (FileInputStream in = new FileInputStream(cached)) { return readFully(in); }
            catch (Exception ignored) { }
        }
        try (InputStream in = getAssets().open("index.html")) { return readFully(in); }
        catch (Exception e) { return "<html><body>SmartDesk could not load. Please restart.</body></html>"; }
    }

    private String readFully(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
            if (out.size() > 4 * 1024 * 1024) throw new IllegalStateException("HTML too large");
        }
        return out.toString("UTF-8");
    }

    private void checkForAppUpdate() {
        updateExecutor.execute(() -> {
            HttpURLConnection c = null;
            File temp = new File(getFilesDir(), "smartdesk_latest.tmp");
            File target = new File(getFilesDir(), "smartdesk_latest.html");
            File backup = new File(getFilesDir(), "smartdesk_previous.html");
            try {
                c = (HttpURLConnection) new URL(UPDATE_URL).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(20000);
                c.setUseCaches(false);
                c.setRequestProperty("Cache-Control", "no-cache, no-store");
                c.setRequestProperty("Pragma", "no-cache");
                if (c.getResponseCode() != HttpURLConnection.HTTP_OK) return;
                String html;
                try (InputStream in = c.getInputStream()) { html = readFully(in); }
                String lower = html.toLowerCase(java.util.Locale.ROOT);
                if (html.length() < 10000 || !lower.contains("<html") ||
                    !lower.contains("jai bharat") || !lower.contains("jai-bharat-timbers")) return;
                if (target.isFile()) {
                    try (FileInputStream in = new FileInputStream(target)) {
                        if (html.equals(readFully(in))) return;
                    }
                }
                try (FileOutputStream out = new FileOutputStream(temp, false)) {
                    out.write(html.getBytes(StandardCharsets.UTF_8));
                    out.getFD().sync();
                }
                if (backup.exists()) backup.delete();
                boolean hadOld = target.exists();
                if (hadOld && !target.renameTo(backup)) return;
                if (!temp.renameTo(target)) {
                    if (hadOld && backup.exists()) backup.renameTo(target);
                    return;
                }
                if (backup.exists()) backup.delete();
            } catch (Exception ignored) {
                // Keep the last known-good app available when offline or the server is unavailable.
            } finally {
                if (c != null) c.disconnect();
                if (temp.exists()) temp.delete();
            }
        });
    }

    // Make Android login errors visible inside the mandatory login dialog.
    // The hosted HTML is loaded at startup, so apply this compatibility patch to
    // both the fresh hosted copy and the offline cached/bundled copy.
    private String applyAndroidHtmlFixes(String html) {
        if (html == null) return "";
        // Android WebView can report navigator.onLine=false while Wi-Fi is available.
        // Always try Firebase first; cached offline auth is attempted only after a real network error.
        html = html.replace("if(navigator.onLine&&auth.setPersistence)await auth.setPersistence(firebase.auth.Auth.Persistence.LOCAL);",
            "try{if(auth.setPersistence)await auth.setPersistence(firebase.auth.Auth.Persistence.LOCAL);}catch(persistenceError){console.warn('Auth persistence unavailable:',persistenceError);}");
        html = html.replace("if(!navigator.onLine){", "if(false){");
        // Local offline cache is optional and must not cancel successful Firebase authentication.
        html = html.replace("await cacheOfflineLogin(username,password,fullName);",
            "cacheOfflineLogin(username,password,fullName).catch(cacheError=>console.warn('Offline cache skipped:',cacheError));");
        html = html.replace("await cacheOfflineLogin(username,password,credential.user.displayName||username);",
            "cacheOfflineLogin(username,password,credential.user.displayName||username).catch(cacheError=>console.warn('Offline cache skipped:',cacheError));");
        // Display status and Firebase errors in the visible login dialog.
        String oldStatus = "function status(s){if(statusEl)statusEl.textContent=s;const box=document.getElementById('jbtLoginFeedback');if(box&&loginModal&&loginModal.style.display!=='none'){box.textContent=s||'';box.style.display=s?'block':'none';}}";
        String newStatus = "function status(s){if(statusEl)statusEl.textContent=s;const box=document.getElementById('jbtLoginFeedback');if(box){box.textContent=s||'';box.style.display=s?'block':'none';box.style.color='#7a4100';box.style.background='#fff4df';box.style.padding='9px 10px';box.style.marginTop='12px';box.style.borderRadius='7px';box.style.whiteSpace='normal';box.style.overflowWrap='anywhere';}}";
        html = html.replace(oldStatus, newStatus);

        String dock = "<div id='jbtCloudQuickDock' class='no-print' style='position:fixed;right:12px;top:12px;z-index:99990;display:flex;align-items:center;gap:8px;max-width:calc(100vw - 24px);padding:8px 10px;background:#17283d;color:#fff;border:1px solid #c69a52;border-radius:10px;box-shadow:0 3px 12px #0003;font:12px Arial,sans-serif'><span id='jbtCloudQuickStatus' style='max-width:150px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap'>Cloud sync status</span><button type='button' id='jbtCloudQuickRefresh' style='border:0;border-radius:7px;padding:8px 10px;background:#c69a52;color:#17283d;font-weight:700'>↻ Sync / Refresh</button></div>";
        if (!html.contains("jbtCloudQuickDock")) {
            int bodyOpen = html.indexOf("<body>");
            if (bodyOpen >= 0) {
                int insertAt = bodyOpen + "<body>".length();
                html = html.substring(0, insertAt) + dock + html.substring(insertAt);
            } else {
                bodyOpen = html.indexOf("<body ");
                if (bodyOpen >= 0) {
                    int insertAt = html.indexOf(">", bodyOpen);
                    if (insertAt >= 0) html = html.substring(0, insertAt + 1) + dock + html.substring(insertAt + 1);
                }
            }
        }
        String css = "<style id='jbtAndroidControlsFix'>#jbtRefreshTotal{display:inline-flex!important;visibility:visible!important;opacity:1!important;position:relative!important;z-index:5!important}#jbtCloudQuickDock button{font-size:12px!important;cursor:pointer!important}@media(max-width:600px){#jbtCloudQuickDock{top:6px!important;right:6px!important;padding:6px!important;gap:5px!important}#jbtCloudQuickStatus{max-width:90px!important}#jbtCloudQuickDock button{padding:7px!important}}</style>";
        if (!html.contains("jbtAndroidControlsFix")) {
            int headClose = html.indexOf("</head>");
            if (headClose >= 0) html = html.substring(0, headClose) + css + html.substring(headClose);
        }
        String bind = "<script id='jbtAndroidControlsBind'>(function(){function bind(){var q=document.getElementById('jbtCloudQuickRefresh');if(q&&!q.dataset.bound){q.dataset.bound='1';q.addEventListener('click',function(){var b=document.getElementById('jbtCloudRefresh');if(b)b.click();var t=document.getElementById('jbtRefreshTotal');if(t){t.click();}});}var t=document.getElementById('jbtRefreshTotal');if(t){t.style.display='inline-flex';t.style.visibility='visible';}}if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',bind);else bind();})();</script>";
        if (!html.contains("jbtAndroidControlsBind")) {
            int bodyClose = html.lastIndexOf("</body>");
            if (bodyClose >= 0) html = html.substring(0, bodyClose) + bind + html.substring(bodyClose);
        }
        // Give Android WebView a real device-width viewport and restore the tablet-fit
        // rules that were present in the previously working tablet APK.
        html = html.replace(
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">",
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\">"
        );
        String tabletFit = "<style id='jbt-android-tablet-fit'>html,body{width:100%!important;max-width:100%!important;overflow-x:hidden!important}body{box-sizing:border-box!important}.container,#dashboardScreen,.jbt-app-shell{max-width:100%!important;box-sizing:border-box!important}@media(max-width:1024px){.container{width:100%!important;margin-left:auto!important;margin-right:auto!important;padding-left:12px!important;padding-right:12px!important}.jbt-app-nav{max-width:82vw!important}.bill-items-scroll,.table-responsive,[style*=\\\"overflow-x:auto\\\"]{max-width:100%!important}}</style>";
        if (!html.contains("jbt-android-tablet-fit")) {
            int headClose = html.indexOf("</head>");
            if (headClose >= 0) html = html.substring(0, headClose) + tabletFit + html.substring(headClose);
        }
        return html;
    }

    private void startNativeSpeechRecognition() {
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                sendVoiceStatus("Speech recognition service is unavailable on this tablet. Install or enable a speech recognition service.");
                return;
            }
            if (speechRecognizer != null) {
                try { speechRecognizer.destroy(); } catch (Exception ignored) {}
                speechRecognizer = null;
            }
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) { sendVoiceStatus("Listening… speak now."); }
                @Override public void onBeginningOfSpeech() { sendVoiceStatus("Speech detected…"); }
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() { sendVoiceStatus("Processing your voice…"); }
                @Override public void onError(int error) {
                    String message;
                    switch (error) {
                        case SpeechRecognizer.ERROR_AUDIO: message = "Microphone audio error. Check the tablet microphone."; break;
                        case SpeechRecognizer.ERROR_CLIENT: message = "Voice capture was interrupted. Tap Speak once and try again."; break;
                        case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: message = "Microphone permission is required. Allow it in Android app settings."; break;
                        case SpeechRecognizer.ERROR_NETWORK:
                        case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: message = "Speech service network error. Check internet connection."; break;
                        case SpeechRecognizer.ERROR_NO_MATCH:
                        case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: message = "No words recognised. Speak after tapping Speak."; break;
                        default: message = "Speech recognition failed (code " + error + ").";
                    }
                    sendVoiceStatus(message);
                }
                @Override public void onResults(Bundle results) {
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        // Prefer a candidate containing known shop vocabulary when Android returns alternatives.
                        String spoken = matches.get(0);
                        int bestScore = -1;
                        for (String candidate : matches) {
                            String lower = candidate.toLowerCase(Locale.ROOT);
                            int score = 0;
                            for (String word : new String[]{"ply", "wood", "aaiwood", "ai wood", "lam", "sunmica", "mm", "by", "rate", "piece"})
                                if (lower.contains(word)) score += 3;
                            if (score > bestScore) { bestScore = score; spoken = candidate; }
                        }
                        if (webView != null) webView.evaluateJavascript(
                            "if(window.jbtAiReceiveSpeech)window.jbtAiReceiveSpeech(" + JSONObject.quote(spoken) + ");", null);
                    } else sendVoiceStatus("No words recognised. Please try again.");
                }
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}
            });
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, pendingSpeechLanguage);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, pendingSpeechLanguage);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            // Bias Android's speech engine toward the words actually used in this timber shop.
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS,
                    new ArrayList<>(java.util.Arrays.asList(
                        "plywood", "ply wood", "ply", "aaiwood", "ai wood", "eye wood",
                        "laminate", "sunmica", "8 by 4", "19 mm", "12 mm", "18 mm",
                        "quantity", "pieces", "rate", "wood", "teak", "door", "hardware"
                    )));
            }
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            sendVoiceStatus("Could not start microphone: " + (e.getMessage() == null ? "unknown error" : e.getMessage()));
        }
    }

    private void sendVoiceStatus(String message) {
        if (webView == null) return;
        webView.post(() -> webView.evaluateJavascript(
            "if(window.jbtAiVoiceError)window.jbtAiVoiceError(" + JSONObject.quote(message) + ");" +
            "else {var s=document.getElementById('jbtAiStatus');if(s)s.textContent=" + JSONObject.quote(message) + ";}", null));
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AUDIO_PERMISSION_REQUEST) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) startNativeSpeechRecognition();
            else sendVoiceStatus("Microphone permission denied. Allow Microphone for JBT SmartDesk in Android Settings.");
        }
    }

    private void configureWebView(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        // Match the responsive HTML app at its intended viewport size.
        // Disable accidental pinch/double-tap zoom inside the APK.
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setTextZoom(100);
        // Let WebView honor the HTML device-width viewport; a forced 100% scale
        // can shrink a desktop-width layout into a tiny strip on Android tablets.
        view.setBackgroundColor(Color.WHITE);
    }

    private class AndroidBridge {
        @JavascriptInterface public void openWhatsApp(String url) {
            runOnUiThread(() -> {
                try {
                    Uri uri = Uri.parse(url);
                    if (!"https".equalsIgnoreCase(uri.getScheme()) || !"wa.me".equalsIgnoreCase(uri.getHost()))
                        throw new IllegalArgumentException("Invalid WhatsApp URL");
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Could not open WhatsApp", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void startSpeechRecognition(String language) {
            runOnUiThread(() -> {
                pendingSpeechLanguage = (language == null || language.trim().isEmpty()) ? "en-IN" : language.trim();
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_PERMISSION_REQUEST);
                    else startNativeSpeechRecognition();
                    return;
                }
                startNativeSpeechRecognition();
            });
        }

        @JavascriptInterface public void speakText(String text, String language) {
            runOnUiThread(() -> {
                if (textToSpeech == null) {
                    Toast.makeText(MainActivity.this, "Text-to-speech is not ready yet", Toast.LENGTH_SHORT).show();
                    return;
                }
                String voiceLanguage = (language == null || language.trim().isEmpty())
                    ? pendingSpeechLanguage : language.trim();
                int languageStatus = textToSpeech.setLanguage(Locale.forLanguageTag(voiceLanguage));
                if (languageStatus == TextToSpeech.LANG_MISSING_DATA ||
                    languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Toast.makeText(MainActivity.this, "Hindi voice is not installed. Install Hindi Text-to-Speech voice in Android settings.", Toast.LENGTH_LONG).show();
                    return;
                }
                textToSpeech.speak(text == null ? "" : text, TextToSpeech.QUEUE_FLUSH, null, "jbt-read-items");
            });
        }

        @JavascriptInterface public void savePdfHtml(String html) {
            // Use Android's supported PrintManager UI. The user selects
            // "Save as PDF" and chooses the destination in the system Files picker.
            printHtml(html);
        }

        @JavascriptInterface public void printHtml(String html) {
            if (html == null || html.trim().isEmpty()) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Invoice is empty; please reopen preview", Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(() -> {
                try {
                    if (printWebView == null) {
                        printWebView = new WebView(MainActivity.this);
                        configureWebView(printWebView);
                        // Attach the print WebView to the window so Android can lay it out
                        // before creating the print document adapter. Keep it behind the
                        // main app WebView; do not make it transparent because Android's
                        // print renderer can capture a blank page from a transparent view.
                        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
                        root.addView(printWebView, lp);
                        printWebView.setAlpha(1f);
                        printWebView.setVisibility(View.VISIBLE);
                        // Keep the invoice WebView in the foreground while Android
                        // captures it. A WebView underneath the app WebView can be
                        // laid out but not actually drawn, producing a blank print.
                        printWebView.bringToFront();
                    }
                    printWebView.setWebViewClient(new WebViewClient() {
                        private boolean printStarted = false;

                        @Override public void onPageFinished(WebView view, String url) {
                            if (printStarted) return;
                            printStarted = true;

                            // Wait until WebView has completed a visual draw, not
                            // merely finished loading the HTML, before Android captures it.
                            view.postVisualStateCallback(
                                SystemClock.uptimeMillis(),
                                new WebView.VisualStateCallback() {
                                    @Override public void onComplete(long requestId) {
                                        new Handler(Looper.getMainLooper()).postDelayed(() -> {
                                            try {
                                                PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                                                if (pm == null) throw new IllegalStateException("Android print service unavailable");
                                                // The web invoice preview contains the selected CSS @page size.
                                                // Match Android's physical print media to that choice so A4 stays A4
                                                // and A5 is a true portrait A5 sheet (not a landscape A4 reduction).
                                                String normalizedHtml = html.toLowerCase().replaceAll("\\s+", "");
                                                boolean useA5 = normalizedHtml.contains("size:148mm210mm");
                                                PrintAttributes.MediaSize selectedMedia =
                                                    useA5 ? PrintAttributes.MediaSize.ISO_A5 : PrintAttributes.MediaSize.ISO_A4;
                                                pm.print("JBT Invoice", view.createPrintDocumentAdapter("JBT-Invoice"),
                                                    new PrintAttributes.Builder()
                                                        .setMediaSize(selectedMedia)
                                                        .setResolution(new PrintAttributes.Resolution("jbt", "JBT", 300, 300))
                                                        .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build());
                                            } catch (Exception e) {
                                                Toast.makeText(MainActivity.this, "Could not prepare invoice for printing", Toast.LENGTH_LONG).show();
                                                webView.bringToFront();
                                            }
                                        }, 700);
                                    }
                                }
                            );
                        }
                    });
                    printWebView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Print setup failed", Toast.LENGTH_LONG).show();
                }
            });
        }
    }


    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
        }
    }
    @Override public void onBackPressed() {
        // First close an in-app print preview. Do not let Android Back exit SmartDesk
        // while a Quick Product List or invoice preview is open.
        if (webView != null) {
            webView.evaluateJavascript(
                "(function(){var ids=['jbtSeparateBillingResults','jbtSeparateBillingModal','jbtQplPrintPreviewOverlay','jbtInvoicePreviewOverlay'];for(var i=0;i<ids.length;i++){var el=document.getElementById(ids[i]);if(el){el.remove();return 'closed';}}return 'none';})()",
                value -> {
                    if ("\"closed\"".equals(value)) return;
                    continueBackNavigation();
                }
            );
            return;
        }
        continueBackNavigation();
    }

    private void continueBackNavigation() {
        if (printWebView != null && printWebView.getVisibility() == View.VISIBLE) {
            printWebView.setVisibility(View.GONE);
            if (webView != null) webView.bringToFront();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        // Keep the main billing app open on a root-level Back press.
        Toast.makeText(this, "Use the menu to navigate; SmartDesk is still open.", Toast.LENGTH_SHORT).show();
    }
    @Override protected void onDestroy() {
        if (speechRecognizer != null) { try { speechRecognizer.destroy(); } catch (Exception ignored) {} speechRecognizer = null; }
        if (textToSpeech != null) { try { textToSpeech.stop(); textToSpeech.shutdown(); } catch (Exception ignored) {} textToSpeech = null; }
        if (webView != null) { webView.removeJavascriptInterface("jbtAndroid"); webView.destroy(); }
        if (printWebView != null) printWebView.destroy();
        updateExecutor.shutdownNow();
        super.onDestroy();
    }
}
