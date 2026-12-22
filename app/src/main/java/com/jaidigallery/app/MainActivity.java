package com.jaidigallery.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.WallpaperManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.AudioManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.exifinterface.media.ExifInterface;
import androidx.webkit.WebViewAssetLoader;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

public class MainActivity extends AppCompatActivity {

    private static final String ASSET_HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + ASSET_HOST + "/index.html";
    private static final String LOCAL_PREFIX = "/__local/";

    private static final Set<String> IMAGE_EXTS = new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif",
            "bmp", "ico", "svg",
            "dng", "cr2", "cr3", "nef", "arw", "orf", "raf", "rw2",
            "tiff", "tif"
    ));

    private static final Set<String> RAW_PRO_EXTS = new HashSet<>(Arrays.asList(
            "dng", "cr2", "cr3", "nef", "arw", "orf", "raf", "rw2",
            "tiff", "tif"
    ));

    private static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
            "mp4", "mkv", "webm", "mov", "3gp", "avi", "flv"
    ));

    private static final int THUMB_MEM_CACHE_BYTES = 24 * 1024 * 1024;
    private final LruCache<String, byte[]> thumbMemoryCache = new LruCache<String, byte[]>(THUMB_MEM_CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value != null ? value.length : 0;
        }
    };

    private static final String PREFS_NAME = "jaidi_gallery_prefs";
    private static final String PREFS_KEY_JSON = "settings_snapshot_json";
    private static final long SPLASH_DURATION_MS = 2000L;

    private WebView webView;
    private View splashOverlay;
    private WebViewAssetLoader assetLoader;
    private ValueCallback<Uri[]> fileUploadCallback;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ExecutorService ocrExecutor = Executors.newSingleThreadExecutor();
    private final Semaphore thumbDecodePermits = new Semaphore(2);
    private final Handler splashHandler = new Handler(Looper.getMainLooper());
    private Runnable splashHideRunnable;
    private boolean splashDismissed = false;
    private boolean lastStorageGranted = false;

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                boolean granted = false;
                for (Boolean ok : result.values()) {
                    if (Boolean.TRUE.equals(ok)) {
                        granted = true;
                        break;
                    }
                }
                if (granted) {
                    lastStorageGranted = true;
                    notifyPermissionChanged(true);
                    scanDeviceMediaAsync();
                } else {
                    boolean hasAny = hasStorageAccess();
                    lastStorageGranted = hasAny;
                    notifyPermissionChanged(hasAny);
                }
            });

    private final ActivityResultLauncher<Intent> filePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (fileUploadCallback == null) return;
                Uri[] uris = null;
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Intent data = result.getData();
                    if (data.getClipData() != null) {
                        int count = data.getClipData().getItemCount();
                        uris = new Uri[count];
                        for (int i = 0; i < count; i++) {
                            uris[i] = data.getClipData().getItemAt(i).getUri();
                        }
                    } else if (data.getData() != null) {
                        uris = new Uri[]{data.getData()};
                    }
                }
                fileUploadCallback.onReceiveValue(uris);
                fileUploadCallback = null;
            });

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        applySystemBarsTheme(readSavedIsLightTheme());

        setContentView(R.layout.activity_main);
        View rootContainer = findViewById(R.id.root_container);
        if (rootContainer != null) {
            ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, insets) -> {
                Insets safe = insets.getInsets(
                        WindowInsetsCompat.Type.systemBars()
                                | WindowInsetsCompat.Type.displayCutout()
                                | WindowInsetsCompat.Type.ime()
                );
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            ViewCompat.requestApplyInsets(rootContainer);
        }
        webView = findViewById(R.id.webview);
        if (webView == null) {
            finish();
            return;
        }
        webView.setBackgroundColor(Color.BLACK);

        // Start native pure-black 2-second splash screen (keeps center app logo/title untouched + JAIDI LABS bottom mark)
        setupNativeSplashOverlay(savedInstanceState == null);

        // Composition wrapper (AssetsPathHandler is final in androidx.webkit 1.11.0)
        final WebViewAssetLoader.AssetsPathHandler rawAssets =
                new WebViewAssetLoader.AssetsPathHandler(this);
        assetLoader = new WebViewAssetLoader.Builder()
                .setDomain(ASSET_HOST)
                .addPathHandler("/", path -> {
                    String clean = path.startsWith("/") ? path.substring(1) : path;
                    if (clean.isEmpty()) clean = "index.html";
                    return rawAssets.handle("www/" + clean);
                })
                .build();

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            settings.setOffscreenPreRaster(true);
        }
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        webView.addJavascriptInterface(new JaidiGalleryBridge(), "JaidiGallery");

        webView.setWebViewClient(new WebViewClient() {
            @Nullable
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (ASSET_HOST.equals(uri.getHost())) {
                    String uriPath = uri.getPath();
                    if (uriPath != null && uriPath.startsWith(LOCAL_PREFIX)) {
                        boolean wantThumb = "1".equals(uri.getQueryParameter("thumb"));
                        String rangeHeader = request.getRequestHeaders() != null
                                ? request.getRequestHeaders().get("Range")
                                : null;
                        if (rangeHeader == null && request.getRequestHeaders() != null) {
                            rangeHeader = request.getRequestHeaders().get("range");
                        }
                        return serveLocalMediaFile(uriPath.substring(LOCAL_PREFIX.length()), wantThumb, rangeHeader);
                    }
                    WebResourceResponse res = assetLoader.shouldInterceptRequest(uri);
                    if (res != null) return res;
                    // SPA fallback for unknown app routes
                    if (uriPath != null && !uriPath.contains(".")) {
                        return rawAssets.handle("www/index.html");
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (ASSET_HOST.equals(uri.getHost())) {
                    return false;
                }
                openExternalUri(uri);
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileUploadCallback != null) {
                    fileUploadCallback.onReceiveValue(null);
                }
                fileUploadCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    filePickerLauncher.launch(intent);
                    return true;
                } catch (Exception e) {
                    fileUploadCallback = null;
                    return false;
                }
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView != null) {
                    webView.evaluateJavascript(
                            "window.__jgOnBackPressed ? window.__jgOnBackPressed() : false;",
                            value -> {
                                if (!isAlive()) return;
                                if (!"true".equals(value)) {
                                    if (webView != null && webView.canGoBack()) {
                                        webView.goBack();
                                    } else {
                                        finish();
                                    }
                                }
                            }
                    );
                } else {
                    finish();
                }
            }
        });

        if (savedInstanceState == null) {
            webView.loadUrl(START_URL);
        } else {
            webView.restoreState(savedInstanceState);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        try {
            if (webView != null) webView.saveState(outState);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        try {
            if (splashHideRunnable != null) {
                splashHandler.removeCallbacks(splashHideRunnable);
                splashHideRunnable = null;
            }
            splashHandler.removeCallbacksAndMessages(null);
        } catch (Throwable ignored) {
        }
        try { executor.shutdownNow(); } catch (Throwable ignored) {}
        try { ocrExecutor.shutdownNow(); } catch (Throwable ignored) {}
        try {
            if (fileUploadCallback != null) {
                fileUploadCallback.onReceiveValue(null);
                fileUploadCallback = null;
            }
        } catch (Throwable ignored) {
        }
        if (webView != null) {
            try {
                View parent = (View) webView.getParent();
                if (parent instanceof ViewGroup) {
                    ((ViewGroup) parent).removeView(webView);
                }
                webView.stopLoading();
                webView.clearHistory();
                webView.removeAllViews();
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        if (splashOverlay != null) {
            try {
                View logoCard = findViewById(R.id.splash_logo_card);
                View shimmerView = findViewById(R.id.splash_shimmer_view);
                View companyLogo = findViewById(R.id.splash_company_logo);
                if (logoCard != null) logoCard.animate().cancel();
                if (shimmerView != null) shimmerView.animate().cancel();
                if (companyLogo != null) companyLogo.animate().cancel();
                splashOverlay.animate().cancel();
            } catch (Throwable ignored) {
            }
            splashOverlay = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean currentGranted = hasStorageAccess();
        if (currentGranted != lastStorageGranted) {
            lastStorageGranted = currentGranted;
            notifyPermissionChanged(currentGranted);
            if (currentGranted) {
                scanDeviceMediaAsync();
            }
        }
    }

    private boolean isAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private boolean readSavedIsLightTheme() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String raw = prefs.getString(PREFS_KEY_JSON, "");
            if (raw != null && !raw.isEmpty()) {
                JSONObject obj = new JSONObject(raw);
                return "light".equals(obj.optString("appTheme"));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void applySystemBarsTheme(boolean isLight) {
        try {
            int barColor = isLight ? Color.WHITE : Color.BLACK;
            getWindow().setStatusBarColor(barColor);
            getWindow().setNavigationBarColor(barColor);
            WindowInsetsControllerCompat controller =
                    new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
            controller.setAppearanceLightStatusBars(isLight);
            controller.setAppearanceLightNavigationBars(isLight);
            View root = findViewById(R.id.root_container);
            if (root != null) root.setBackgroundColor(barColor);
            if (webView != null) webView.setBackgroundColor(barColor);
        } catch (Throwable ignored) {
        }
    }

    private void setupNativeSplashOverlay(boolean shouldShow) {
        splashOverlay = findViewById(R.id.splash_overlay);
        if (splashOverlay == null) return;
        if (!shouldShow) {
            splashOverlay.setVisibility(View.GONE);
            splashDismissed = true;
            return;
        }
        splashDismissed = false;
        splashOverlay.setVisibility(View.VISIBLE);
        splashOverlay.setAlpha(1f);

        final View logoCard = findViewById(R.id.splash_logo_card);
        final View shimmerView = findViewById(R.id.splash_shimmer_view);
        final View companyLogo = findViewById(R.id.splash_company_logo);

        final float density = getResources().getDisplayMetrics().density;
        final float shimmerTravel = 115f * density;
        final OvershootInterpolator overshoot = new OvershootInterpolator(1.1f);
        final DecelerateInterpolator decel = new DecelerateInterpolator(1.6f);
        final AccelerateDecelerateInterpolator accelDecel = new AccelerateDecelerateInterpolator();

        // Phase 1 (0ms - 650ms): Smooth flagship scale-up (0.82f -> 1.0f) with gentle overshoot & fade-in
        if (logoCard != null) {
            logoCard.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            logoCard.setAlpha(0f);
            logoCard.setScaleX(0.82f);
            logoCard.setScaleY(0.82f);
            logoCard.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(650L)
                    .setInterpolator(overshoot)
                    .withEndAction(() -> {
                        if (!isAlive() || splashDismissed) return;
                        // Subtle alive micro-pulse (650ms - 1700ms)
                        logoCard.animate()
                                .scaleX(1.022f)
                                .scaleY(1.022f)
                                .setDuration(520L)
                                .setInterpolator(accelDecel)
                                .withEndAction(() -> {
                                    if (!isAlive() || splashDismissed) return;
                                    logoCard.animate()
                                            .scaleX(1f)
                                            .scaleY(1f)
                                            .setDuration(530L)
                                            .setInterpolator(accelDecel)
                                            .start();
                                })
                                .start();
                    })
                    .start();
        }

        // Phase 2 (650ms - 1450ms): Crisp internal diagonal light-sweep shine clipped inside the logo card
        if (shimmerView != null) {
            shimmerView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            shimmerView.setAlpha(0f);
            shimmerView.setTranslationX(-shimmerTravel);
            shimmerView.animate()
                    .alpha(0.85f)
                    .translationX(shimmerTravel)
                    .setStartDelay(650L)
                    .setDuration(760L)
                    .setInterpolator(accelDecel)
                    .withEndAction(() -> {
                        if (!isAlive() || splashDismissed) return;
                        shimmerView.animate()
                                .alpha(0f)
                                .setDuration(220L)
                                .start();
                    })
                    .start();
        }

        // Bottom JAIDI LABS company mark: clean untouched fade-in
        if (companyLogo != null) {
            companyLogo.setAlpha(0f);
            companyLogo.setTranslationY(14f);
            companyLogo.animate()
                    .alpha(0.92f)
                    .translationY(0f)
                    .setStartDelay(220L)
                    .setDuration(680L)
                    .setInterpolator(decel)
                    .start();
        }

        // Phase 3 (2000ms): Clean cross-fade transition (tap-to-skip also supported)
        splashOverlay.setOnClickListener(v -> dismissSplashOverlay());
        splashHideRunnable = this::dismissSplashOverlay;
        splashHandler.postDelayed(splashHideRunnable, SPLASH_DURATION_MS);
    }

    private void dismissSplashOverlay() {
        if (splashDismissed || !isAlive()) return;
        splashDismissed = true;
        if (splashHideRunnable != null) {
            splashHandler.removeCallbacks(splashHideRunnable);
            splashHideRunnable = null;
        }
        if (splashOverlay == null) return;
        final View logoCard = findViewById(R.id.splash_logo_card);
        final View shimmerView = findViewById(R.id.splash_shimmer_view);
        splashOverlay.animate()
                .alpha(0f)
                .setDuration(320L)
                .setInterpolator(new DecelerateInterpolator(1.4f))
                .withEndAction(() -> {
                    if (logoCard != null) logoCard.setLayerType(View.LAYER_TYPE_NONE, null);
                    if (shimmerView != null) shimmerView.setLayerType(View.LAYER_TYPE_NONE, null);
                    if (splashOverlay != null) {
                        splashOverlay.setVisibility(View.GONE);
                    }
                })
                .start();
    }

    private void notifyPermissionChanged(boolean granted) {
        runOnUiThread(() -> {
            if (!isAlive() || webView == null) return;
            try {
                webView.evaluateJavascript(
                        "window.__jgOnPermissionChanged && window.__jgOnPermissionChanged(" + (granted ? "true" : "false") + ");",
                        null
                );
            } catch (Throwable ignored) {
            }
        });
    }

    private String hashCacheKey(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < digest.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(input.hashCode() & 0x7fffffff);
        }
    }

    private byte[] getCachedThumbnail(String canonicalPath, long lastModified, int maxSize) {
        String cacheKey = canonicalPath + ":" + lastModified + ":" + maxSize;
        byte[] memHit = thumbMemoryCache.get(cacheKey);
        if (memHit != null && memHit.length > 0) {
            return memHit;
        }
        try {
            File diskDir = new File(getCacheDir(), "jaidi_thumbs");
            if (!diskDir.exists()) diskDir.mkdirs();
            File diskFile = new File(diskDir, hashCacheKey(cacheKey) + ".jpg");
            if (diskFile.exists() && diskFile.length() > 0 && diskFile.length() < 4 * 1024 * 1024) {
                try (FileInputStream fis = new FileInputStream(diskFile);
                     ByteArrayOutputStream baos = new ByteArrayOutputStream((int) diskFile.length())) {
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = fis.read(chunk)) > 0) {
                        baos.write(chunk, 0, n);
                    }
                    byte[] full = baos.toByteArray();
                    if (full.length > 0) {
                        thumbMemoryCache.put(cacheKey, full);
                        return full;
                    }
                }
            }

            // Cap concurrent heavy RAW/video decodes to 2 so scrolling fast never triggers OOM or ANR
            boolean acquired = false;
            try {
                thumbDecodePermits.acquire();
                acquired = true;
                byte[] decoded = SafeMediaDecoder.decodeThumbnailBytesBlocking(MainActivity.this, canonicalPath, maxSize);
                if (decoded != null && decoded.length > 0) {
                    thumbMemoryCache.put(cacheKey, decoded);
                    try (FileOutputStream fos = new FileOutputStream(diskFile)) {
                        fos.write(decoded);
                    } catch (Throwable ignored) {
                    }
                    return decoded;
                }
            } finally {
                if (acquired) thumbDecodePermits.release();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private WebResourceResponse serveLocalMediaFile(String encodedPath, boolean wantThumb, @Nullable String rangeHeader) {
        try {
            String decoded = Uri.decode(encodedPath);
            if (decoded == null || decoded.isEmpty()) return null;
            if (!decoded.startsWith("/")) decoded = "/" + decoded;

            File target = new File(decoded).getCanonicalFile();
            String canonical = target.getAbsolutePath();
            String primaryRoot = Environment.getExternalStorageDirectory().getCanonicalPath();
            if (!canonical.startsWith(primaryRoot) && !canonical.startsWith("/storage/")) {
                return null;
            }
            if (!target.exists() || !target.isFile() || !target.canRead()) {
                return null;
            }

            String ext = getExtension(target.getName());
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Cache-Control", "public, max-age=604800, immutable");

            // Crash-proof cached video frame thumbnails (?thumb=1 on mp4/mkv/webm/mov/3gp/m4v/ts)
            if (wantThumb && VIDEO_EXTS.contains(ext)) {
                byte[] vidThumb = getCachedThumbnail(canonical, target.lastModified(), SafeMediaDecoder.GRID_THUMB_SIZE);
                if (vidThumb != null && vidThumb.length > 0) {
                    return new WebResourceResponse("image/jpeg", null, 200, "OK", headers, new ByteArrayInputStream(vidThumb));
                }
                return null;
            }

            // Crash-proof cached previews for RAW, TIFF, ICO/CUR, WBMP, SVG thumbs, and grid (?thumb=1) image requests
            boolean needsNativeImagePreview = SafeMediaDecoder.needsNativePreviewBridge(ext);
            if (needsNativeImagePreview || (wantThumb && IMAGE_EXTS.contains(ext) && !"gif".equals(ext))) {
                int targetMax = wantThumb ? SafeMediaDecoder.GRID_THUMB_SIZE : 1920;
                byte[] thumbBytes = getCachedThumbnail(canonical, target.lastModified(), targetMax);
                if (thumbBytes != null && thumbBytes.length > 0) {
                    return new WebResourceResponse("image/jpeg", null, 200, "OK", headers, new ByteArrayInputStream(thumbBytes));
                }
                if (needsNativeImagePreview) {
                    return null;
                }
            }

            String mime = getMimeTypeForFile(target.getName());
            long totalLen = target.length();

            // Support HTTP Range (206 Partial Content) for smooth video seeking without buffering into RAM
            if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalLen > 0) {
                try {
                    String spec = rangeHeader.substring(6).split(",")[0].trim();
                    String[] parts = spec.split("-");
                    long start = parts[0].isEmpty() ? 0 : Long.parseLong(parts[0]);
                    long end = parts.length > 1 && !parts[1].isEmpty() ? Long.parseLong(parts[1]) : totalLen - 1;
                    start = Math.max(0, Math.min(start, totalLen - 1));
                    end = Math.max(start, Math.min(end, totalLen - 1));
                    final long length = (end - start) + 1;

                    FileInputStream fis = new FileInputStream(target);
                    long skipped = 0;
                    while (skipped < start) {
                        long s = fis.skip(start - skipped);
                        if (s <= 0) break;
                        skipped += s;
                    }
                    InputStream bounded = new InputStream() {
                        private long remaining = length;

                        @Override
                        public int read() throws IOException {
                            if (remaining <= 0) return -1;
                            int b = fis.read();
                            if (b != -1) remaining--;
                            return b;
                        }

                        @Override
                        public int read(@NonNull byte[] b, int off, int len) throws IOException {
                            if (remaining <= 0) return -1;
                            int toRead = (int) Math.min(len, remaining);
                            int n = fis.read(b, off, toRead);
                            if (n > 0) remaining -= n;
                            return n;
                        }

                        @Override
                        public void close() throws IOException {
                            fis.close();
                        }
                    };
                    headers.put("Accept-Ranges", "bytes");
                    headers.put("Content-Range", "bytes " + start + "-" + end + "/" + totalLen);
                    headers.put("Content-Length", String.valueOf(length));
                    return new WebResourceResponse(mime, null, 206, "Partial Content", headers, bounded);
                } catch (Throwable ignored) {
                }
            }

            if (VIDEO_EXTS.contains(ext) && totalLen > 0) {
                headers.put("Accept-Ranges", "bytes");
                headers.put("Content-Length", String.valueOf(totalLen));
            }
            return new WebResourceResponse(mime, null, 200, "OK", headers, new FileInputStream(target));
        } catch (Throwable t) {
            return null;
        }
    }

    private String getExtension(String filename) {
        int idx = filename.lastIndexOf('.');
        if (idx < 0 || idx == filename.length() - 1) return "";
        return filename.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private String getMimeTypeForFile(String filename) {
        String ext = getExtension(filename);
        if ("svg".equals(ext) || "svgz".equals(ext)) return "image/svg+xml";
        if ("webp".equals(ext)) return "image/webp";
        if ("heic".equals(ext)) return "image/heic";
        if ("heif".equals(ext)) return "image/heif";
        if ("avif".equals(ext)) return "image/avif";
        if ("tif".equals(ext) || "tiff".equals(ext)) return "image/tiff";
        if ("ico".equals(ext) || "cur".equals(ext)) return "image/x-icon";
        if ("wbmp".equals(ext)) return "image/vnd.wap.wbmp";
        if ("mkv".equals(ext)) return "video/x-matroska";
        if ("avi".equals(ext)) return "video/x-msvideo";
        if ("flv".equals(ext)) return "video/x-flv";
        if ("mov".equals(ext)) return "video/quicktime";
        if ("3gp".equals(ext)) return "video/3gpp";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null) return mime;
        if (VIDEO_EXTS.contains(ext)) return "video/*";
        if (IMAGE_EXTS.contains(ext)) return "image/*";
        return "application/octet-stream";
    }

    private boolean hasStorageAccess() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                boolean fullImages = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                        == PackageManager.PERMISSION_GRANTED;
                boolean selected = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                        == PackageManager.PERMISSION_GRANTED;
                return fullImages || selected;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                        == PackageManager.PERMISSION_GRANTED;
            }
            return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void openExternalUri(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this, "No app available to open link", Toast.LENGTH_SHORT).show());
        }
    }

    private void scanDeviceMediaAsync() {
        executor.execute(() -> {
            JSONArray results = new JSONArray();
            Set<String> seenPaths = new HashSet<>();

            try {
                // 1. Fast MediaStore scan for standard images & videos
                scanMediaStoreCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image", results, seenPaths);
                scanMediaStoreCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video", results, seenPaths);

                // 2. MediaStore.Files scan catches non-standard extensions (.raw, .cr3, .nef, .arw, .svg, .tiff, .ico, .mkv, .ts)
                scanMediaStoreFilesFallback(results, seenPaths);

                // 3. Direct storage deep-scan for RAW/Pro/unindexed media across internal + external SD card roots
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()) {
                    String[] scanDirs = {"DCIM", "Pictures", "Download", "Movies", "Documents", "Shorts", "Video", "Videos", "WhatsApp/Media", "Telegram"};
                    Set<String> storageRoots = new HashSet<>();
                    File primaryRoot = Environment.getExternalStorageDirectory();
                    if (primaryRoot != null) {
                        storageRoots.add(primaryRoot.getAbsolutePath());
                    }
                    File[] extAppDirs = getExternalFilesDirs(null);
                    if (extAppDirs != null) {
                        for (File appDir : extAppDirs) {
                            if (appDir == null) continue;
                            String p = appDir.getAbsolutePath();
                            int marker = p.indexOf("/Android/data/");
                            if (marker > 0) {
                                storageRoots.add(p.substring(0, marker));
                            }
                        }
                    }
                    for (String rootPath : storageRoots) {
                        File root = new File(rootPath);
                        if (!root.exists() || !root.isDirectory()) continue;
                        for (String dirName : scanDirs) {
                            File d = new File(root, dirName);
                            if (d.exists() && d.isDirectory()) {
                                walkDirectory(d, 0, results, seenPaths);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            final String payload = results.toString();
            runOnUiThread(() -> {
                if (!isAlive() || webView == null) return;
                try {
                    webView.evaluateJavascript(
                            "window.__jgOnMediaScanned && window.__jgOnMediaScanned(" + payload + ");",
                            null
                    );
                } catch (Throwable ignored) {
                }
            });
        });
    }

    private void scanMediaStoreCollection(Uri uri, String mediaType, JSONArray out, Set<String> seen) {
        ContentResolver cr = getContentResolver();
        String[] projection = new String[]{
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DATE_ADDED,
                "video".equals(mediaType) ? MediaStore.Video.Media.DURATION : MediaStore.MediaColumns.DATE_MODIFIED
        };
        String sortOrder = MediaStore.MediaColumns.DATE_ADDED + " DESC";
        try (Cursor cursor = cr.query(uri, projection, null, null, sortOrder)) {
            if (cursor == null) return;
            int nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA);
            int sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE);
            int widthCol = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH);
            int heightCol = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT);
            int dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED);
            int durCol = "video".equals(mediaType) ? cursor.getColumnIndex(MediaStore.Video.Media.DURATION) : -1;
            if (dataCol < 0) return;

            while (cursor.moveToNext()) {
                String path = cursor.getString(dataCol);
                if (path == null || path.isEmpty() || seen.contains(path)) continue;
                File file = new File(path);
                if (!file.exists() || !file.isFile()) continue;

                String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                if (name == null || name.isEmpty()) name = file.getName();
                String ext = getExtension(name);
                if (!IMAGE_EXTS.contains(ext) && !VIDEO_EXTS.contains(ext)) continue;

                long size = Math.max(sizeCol >= 0 ? cursor.getLong(sizeCol) : 0L, file.length());
                int width = widthCol >= 0 ? cursor.getInt(widthCol) : 0;
                int height = heightCol >= 0 ? cursor.getInt(heightCol) : 0;
                long dateAddedSec = dateCol >= 0 ? cursor.getLong(dateCol) : 0L;
                long dateMs = dateAddedSec > 0 ? dateAddedSec * 1000L : file.lastModified();
                long durationSec = (durCol >= 0) ? Math.max(0L, cursor.getLong(durCol) / 1000L) : 0L;

                seen.add(path);
                out.put(buildMediaJson(file, name, ext, mediaType, size, width, height, durationSec, dateMs));
                if (out.length() >= 1500) break;
            }
        } catch (Throwable ignored) {
        }
    }

    private void scanMediaStoreFilesFallback(JSONArray out, Set<String> seen) {
        ContentResolver cr = getContentResolver();
        Uri filesUri = MediaStore.Files.getContentUri("external");
        String[] projection = new String[]{
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_ADDED
        };
        String sortOrder = MediaStore.Files.FileColumns.DATE_ADDED + " DESC";
        try (Cursor cursor = cr.query(filesUri, projection, null, null, sortOrder)) {
            if (cursor == null) return;
            int nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME);
            int dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA);
            int sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE);
            int dateCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED);
            if (dataCol < 0) return;

            while (cursor.moveToNext()) {
                String path = cursor.getString(dataCol);
                if (path == null || path.isEmpty() || seen.contains(path)) continue;
                File file = new File(path);
                if (!file.exists() || !file.isFile()) continue;
                String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                if (name == null || name.isEmpty()) name = file.getName();
                if (name.startsWith(".")) continue;
                String ext = getExtension(name);
                boolean isImg = IMAGE_EXTS.contains(ext);
                boolean isVid = VIDEO_EXTS.contains(ext);
                if (!isImg && !isVid) continue;
                long size = Math.max(sizeCol >= 0 ? cursor.getLong(sizeCol) : 0L, file.length());
                long dateAddedSec = dateCol >= 0 ? cursor.getLong(dateCol) : 0L;
                long dateMs = dateAddedSec > 0 ? dateAddedSec * 1000L : file.lastModified();
                seen.add(path);
                out.put(buildMediaJson(file, name, ext, isVid ? "video" : "image", size, 0, 0, 0, dateMs));
                if (out.length() >= 2200) break;
            }
        } catch (Throwable ignored) {
        }
    }

    private void walkDirectory(File dir, int depth, JSONArray out, Set<String> seen) {
        if (depth > 3 || out.length() >= 1800) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                walkDirectory(f, depth + 1, out, seen);
            } else if (f.isFile()) {
                String path = f.getAbsolutePath();
                if (seen.contains(path)) continue;
                String ext = getExtension(n);
                boolean isImg = IMAGE_EXTS.contains(ext);
                boolean isVid = VIDEO_EXTS.contains(ext);
                if (!isImg && !isVid) continue;
                seen.add(path);
                out.put(buildMediaJson(f, n, ext, isVid ? "video" : "image", f.length(), 0, 0, 0, f.lastModified()));
            }
        }
    }

    private JSONObject buildMediaJson(File file, String name, String ext, String mediaType,
                                      long size, int width, int height, long durationSec, long dateMs) {
        JSONObject obj = new JSONObject();
        try {
            String absPath = file.getAbsolutePath();
            String folderName = file.getParentFile() != null ? file.getParentFile().getName() : "Storage";
            String encoded = Uri.encode(absPath.startsWith("/") ? absPath.substring(1) : absPath, "/");
            obj.put("id", "native_" + absPath.hashCode());
            obj.put("name", name);
            obj.put("path", absPath);
            obj.put("folder", folderName);
            obj.put("type", mediaType);
            obj.put("ext", ext);
            obj.put("isRawOrPro", RAW_PRO_EXTS.contains(ext));
            obj.put("sizeBytes", size);
            obj.put("width", width);
            obj.put("height", height);
            if ("video".equals(mediaType)) {
                obj.put("durationSec", durationSec);
            }
            obj.put("dateTakenMs", dateMs);
            obj.put("src", "https://" + ASSET_HOST + LOCAL_PREFIX + encoded);
        } catch (Exception ignored) {
        }
        return obj;
    }

    private void copyStream(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
        }
    }

    private File resolveTargetFolder(String folderName) {
        String safe = folderName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safe.isEmpty()) safe = "JAIDI GALLERY";
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), safe);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public class JaidiGalleryBridge {

        @JavascriptInterface
        public boolean isNativeApp() {
            return true;
        }

        @JavascriptInterface
        public boolean hasAllFilesAccess() {
            return hasStorageAccess();
        }

        @JavascriptInterface
        public void requestStoragePermissions() {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    // Step 1: Request standard Android 8-15 runtime media permissions first if not yet granted
                    boolean hasBaseMedia;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        hasBaseMedia = ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                                || ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        hasBaseMedia = ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
                    } else {
                        hasBaseMedia = ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
                    }

                    if (!hasBaseMedia) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            permissionLauncher.launch(new String[]{
                                    Manifest.permission.READ_MEDIA_IMAGES,
                                    Manifest.permission.READ_MEDIA_VIDEO,
                                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                            });
                            return;
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permissionLauncher.launch(new String[]{
                                    Manifest.permission.READ_MEDIA_IMAGES,
                                    Manifest.permission.READ_MEDIA_VIDEO
                            });
                            return;
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            permissionLauncher.launch(new String[]{
                                    Manifest.permission.READ_EXTERNAL_STORAGE
                            });
                            return;
                        } else {
                            permissionLauncher.launch(new String[]{
                                    Manifest.permission.READ_EXTERNAL_STORAGE,
                                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                            });
                            return;
                        }
                    }

                    // Step 2: Offer All-Files Access on Android 11+ for deep RAW/SD-card move/delete/scanning
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                        try {
                            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                            intent.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(intent);
                        } catch (Throwable t) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void openNativeZoom(String path) {
            runOnUiThread(() -> {
                if (!isAlive() || path == null || path.isEmpty()) return;
                try {
                    Intent intent = new Intent(MainActivity.this, NativeZoomActivity.class);
                    intent.putExtra(NativeZoomActivity.EXTRA_FILE_PATH, path);
                    startActivity(intent);
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void openNativeVideo(String path) {
            runOnUiThread(() -> {
                if (!isAlive() || path == null || path.isEmpty()) return;
                try {
                    Intent intent = new Intent(MainActivity.this, NativeVideoActivity.class);
                    intent.putExtra(NativeVideoActivity.EXTRA_FILE_PATH, path);
                    startActivity(intent);
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void extractTextOffline(String path, String requestId) {
            ocrExecutor.execute(() -> {
                JSONObject res = new JSONObject();
                try {
                    File file = new File(path);
                    if (!file.exists() || !file.canRead()) {
                        res.put("ok", false);
                        res.put("fullText", "");
                        res.put("blocks", new JSONArray());
                        res.put("error", "File unreadable");
                        dispatchOcrResult(requestId, res);
                        return;
                    }
                    String ext = getExtension(file.getName());
                    Bitmap fallbackBmp = null;
                    InputImage inputImage;
                    if (SafeMediaDecoder.needsNativePreviewBridge(ext) || SafeMediaDecoder.isSvgExtension(ext)) {
                        fallbackBmp = SafeMediaDecoder.decodeBitmapForFullView(file.getAbsolutePath(), 2048);
                        if (fallbackBmp == null) {
                            res.put("ok", false);
                            res.put("fullText", "");
                            res.put("blocks", new JSONArray());
                            res.put("error", "Could not decode image");
                            dispatchOcrResult(requestId, res);
                            return;
                        }
                        inputImage = InputImage.fromBitmap(fallbackBmp, 0);
                    } else {
                        try {
                            inputImage = InputImage.fromFilePath(MainActivity.this, Uri.fromFile(file));
                        } catch (Throwable t) {
                            fallbackBmp = SafeMediaDecoder.decodeBitmapForFullView(file.getAbsolutePath(), 2048);
                            if (fallbackBmp == null) throw t;
                            inputImage = InputImage.fromBitmap(fallbackBmp, 0);
                        }
                    }

                    final Bitmap bmpToRecycle = fallbackBmp;
                    final int imgW = Math.max(1, inputImage.getWidth());
                    final int imgH = Math.max(1, inputImage.getHeight());
                    TextRecognizer recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
                    recognizer.process(inputImage)
                            .addOnSuccessListener(visionText -> {
                                try {
                                    JSONObject out = new JSONObject();
                                    out.put("ok", true);
                                    out.put("fullText", visionText.getText() != null ? visionText.getText().trim() : "");
                                    JSONArray blocksArr = new JSONArray();
                                    for (Text.TextBlock block : visionText.getTextBlocks()) {
                                        Rect box = block.getBoundingBox();
                                        JSONObject bObj = new JSONObject();
                                        bObj.put("text", block.getText() != null ? block.getText().trim() : "");
                                        if (box != null) {
                                            bObj.put("x", Math.max(0.0, Math.min(1.0, (double) box.left / imgW)));
                                            bObj.put("y", Math.max(0.0, Math.min(1.0, (double) box.top / imgH)));
                                            bObj.put("w", Math.max(0.01, Math.min(1.0, (double) box.width() / imgW)));
                                            bObj.put("h", Math.max(0.01, Math.min(1.0, (double) box.height() / imgH)));
                                        } else {
                                            bObj.put("x", 0.0);
                                            bObj.put("y", 0.0);
                                            bObj.put("w", 0.0);
                                            bObj.put("h", 0.0);
                                        }
                                        JSONArray linesArr = new JSONArray();
                                        for (Text.Line line : block.getLines()) {
                                            linesArr.put(line.getText());
                                        }
                                        bObj.put("lines", linesArr);
                                        blocksArr.put(bObj);
                                    }
                                    out.put("blocks", blocksArr);
                                    dispatchOcrResult(requestId, out);
                                } catch (Throwable e) {
                                    dispatchOcrError(requestId, e.getMessage());
                                } finally {
                                    recognizer.close();
                                    if (bmpToRecycle != null && !bmpToRecycle.isRecycled()) {
                                        bmpToRecycle.recycle();
                                    }
                                }
                            })
                            .addOnFailureListener(e -> {
                                recognizer.close();
                                if (bmpToRecycle != null && !bmpToRecycle.isRecycled()) {
                                    bmpToRecycle.recycle();
                                }
                                dispatchOcrError(requestId, e.getMessage());
                            });
                } catch (Throwable t) {
                    dispatchOcrError(requestId, t.getMessage());
                }
            });
        }

        private void dispatchOcrError(String requestId, @Nullable String msg) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("fullText", "");
                err.put("blocks", new JSONArray());
                err.put("error", msg != null ? msg : "OCR failed");
                dispatchOcrResult(requestId, err);
            } catch (Throwable ignored) {
            }
        }

        private void dispatchOcrResult(String requestId, JSONObject result) {
            final String safeId = JSONObject.quote(requestId != null ? requestId : "");
            final String payload = result.toString();
            runOnUiThread(() -> {
                if (!isAlive() || webView == null) return;
                try {
                    webView.evaluateJavascript(
                            "window.__jgOnOcrResult && window.__jgOnOcrResult(" + safeId + "," + payload + ");",
                            null
                    );
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public String saveOcrTextFile(String filename, String content) {
            JSONObject out = new JSONObject();
            try {
                String safeName = (filename != null ? filename : "JAIDI_OCR_" + System.currentTimeMillis())
                        .replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                if (!safeName.toLowerCase(Locale.ROOT).endsWith(".txt")) {
                    safeName += ".txt";
                }
                byte[] bytes = (content != null ? content : "").getBytes("UTF-8");

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/JAIDI_OCR_Text");
                    Uri uri = getContentResolver().insert(MediaStore.Files.getContentUri("external"), values);
                    if (uri == null) {
                        throw new IOException("MediaStore insert returned null");
                    }
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) os.write(bytes);
                    }
                    out.put("ok", true);
                    out.put("path", "Documents/JAIDI_OCR_Text/" + safeName);
                    return out.toString();
                } else {
                    File docsDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "JAIDI_OCR_Text");
                    if (!docsDir.exists()) docsDir.mkdirs();
                    File target = new File(docsDir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        fos.write(bytes);
                    }
                    MediaScannerConnection.scanFile(MainActivity.this, new String[]{target.getAbsolutePath()}, new String[]{"text/plain"}, null);
                    out.put("ok", true);
                    out.put("path", target.getAbsolutePath());
                    return out.toString();
                }
            } catch (Throwable t) {
                try {
                    out.put("ok", false);
                    out.put("error", t.getMessage() != null ? t.getMessage() : "Save failed");
                } catch (Throwable ignored) {
                }
                return out.toString();
            }
        }

        @JavascriptInterface
        public String saveDataUrlToStorage(String dataUrl, String targetFolder, String filename, String overwritePath) {
            JSONObject out = new JSONObject();
            try {
                if (dataUrl == null || !dataUrl.contains(",")) {
                    out.put("ok", false);
                    return out.toString();
                }
                int commaIdx = dataUrl.indexOf(',');
                String b64 = dataUrl.substring(commaIdx + 1);
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);

                File target;
                if (overwritePath != null && !overwritePath.trim().isEmpty()) {
                    try {
                        target = new File(overwritePath.trim());
                        File parent = target.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        try (FileOutputStream fos = new FileOutputStream(target)) {
                            fos.write(bytes);
                        }
                        MediaScannerConnection.scanFile(MainActivity.this, new String[]{target.getAbsolutePath()}, null, null);
                        out.put("ok", true);
                        out.put("path", target.getAbsolutePath());
                        return out.toString();
                    } catch (Throwable ignored) {
                        // Scoped Storage fallback: save cleanly via MediaStore copy below
                    }
                }

                String safeName = (filename != null ? filename : "JAIDI_" + System.currentTimeMillis() + ".jpg")
                        .replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                String mime = getMimeTypeForFile(safeName);
                String safeFolder = (targetFolder != null ? targetFolder : "JAIDI GALLERY")
                        .replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                if (safeFolder.isEmpty()) safeFolder = "JAIDI GALLERY";

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + safeFolder);
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                            if (os != null) os.write(bytes);
                        }
                        out.put("ok", true);
                        out.put("path", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).getAbsolutePath() + "/" + safeFolder + "/" + safeName);
                        return out.toString();
                    }
                }

                File dir = resolveTargetFolder(safeFolder);
                target = new File(dir, safeName);
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(bytes);
                }
                MediaScannerConnection.scanFile(MainActivity.this, new String[]{target.getAbsolutePath()}, new String[]{mime}, null);
                out.put("ok", true);
                out.put("path", target.getAbsolutePath());
                return out.toString();
            } catch (Throwable t) {
                try {
                    out.put("ok", false);
                    out.put("error", t.getMessage() != null ? t.getMessage() : "Save failed");
                } catch (Throwable ignored) {
                }
                return out.toString();
            }
        }

        @JavascriptInterface
        public void syncPreferences(String json) {
            try {
                String safeJson = json != null ? json : "{}";
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putString(PREFS_KEY_JSON, safeJson).apply();
                JSONObject obj = new JSONObject(safeJson);
                if (obj.has("appTheme")) {
                    final boolean isLight = "light".equals(obj.optString("appTheme"));
                    runOnUiThread(() -> applySystemBarsTheme(isLight));
                }
            } catch (Throwable ignored) {
            }
        }

        @JavascriptInterface
        public void setSystemTheme(boolean isLight) {
            runOnUiThread(() -> applySystemBarsTheme(isLight));
        }

        @JavascriptInterface
        public String getSavedPreferences() {
            try {
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                return prefs.getString(PREFS_KEY_JSON, "");
            } catch (Throwable ignored) {
                return "";
            }
        }

        @JavascriptInterface
        public void scanMedia() {
            scanDeviceMediaAsync();
        }

        @JavascriptInterface
        public boolean moveFile(String path, String targetFolder) {
            try {
                File src = new File(path);
                if (!src.exists()) return false;
                File dir = resolveTargetFolder(targetFolder);
                File dst = new File(dir, src.getName());
                if (src.renameTo(dst)) {
                    MediaScannerConnection.scanFile(MainActivity.this,
                            new String[]{src.getAbsolutePath(), dst.getAbsolutePath()}, null, null);
                    return true;
                }
                copyStream(src, dst);
                boolean deleted = src.delete();
                MediaScannerConnection.scanFile(MainActivity.this,
                        new String[]{src.getAbsolutePath(), dst.getAbsolutePath()}, null, null);
                return deleted || dst.exists();
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean copyFile(String path, String targetFolder) {
            try {
                File src = new File(path);
                if (!src.exists()) return false;
                File dir = resolveTargetFolder(targetFolder);
                File dst = new File(dir, src.getName());
                if (dst.exists()) {
                    String name = src.getName();
                    int dot = name.lastIndexOf('.');
                    String base = dot > 0 ? name.substring(0, dot) : name;
                    String ext = dot > 0 ? name.substring(dot) : "";
                    dst = new File(dir, base + "_copy" + ext);
                }
                copyStream(src, dst);
                MediaScannerConnection.scanFile(MainActivity.this, new String[]{dst.getAbsolutePath()}, null, null);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean renameFile(String path, String newName) {
            try {
                File src = new File(path);
                if (!src.exists() || src.getParentFile() == null) return false;
                String safe = newName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                if (safe.isEmpty()) return false;
                File dst = new File(src.getParentFile(), safe);
                boolean ok = src.renameTo(dst);
                if (ok) {
                    MediaScannerConnection.scanFile(MainActivity.this,
                            new String[]{src.getAbsolutePath(), dst.getAbsolutePath()}, null, null);
                }
                return ok;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean deleteToTrash(String path) {
            try {
                File src = new File(path);
                if (!src.exists()) return false;
                File trashDir = new File(getExternalFilesDir(null), ".jaidi_trash");
                if (!trashDir.exists()) trashDir.mkdirs();
                File dst = new File(trashDir, System.currentTimeMillis() + "_" + src.getName());
                if (src.renameTo(dst)) {
                    MediaScannerConnection.scanFile(MainActivity.this, new String[]{src.getAbsolutePath()}, null, null);
                    return true;
                }
                copyStream(src, dst);
                boolean ok = src.delete();
                MediaScannerConnection.scanFile(MainActivity.this, new String[]{src.getAbsolutePath()}, null, null);
                return ok;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean createFolder(String folderName) {
            File dir = resolveTargetFolder(folderName);
            return dir.exists() && dir.isDirectory();
        }

        @JavascriptInterface
        public void shareFile(String path, String mimeType) {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    if (path == null || path.isEmpty()) {
                        Toast.makeText(MainActivity.this, "File not found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    File file = new File(path);
                    if (!file.exists()) {
                        Toast.makeText(MainActivity.this, "File not found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Uri contentUri = FileProvider.getUriForFile(
                            MainActivity.this,
                            getPackageName() + ".fileprovider",
                            file
                    );
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType(mimeType != null && !mimeType.isEmpty() ? mimeType : getMimeTypeForFile(file.getName()));
                    share.putExtra(Intent.EXTRA_STREAM, contentUri);
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "Share via"));
                } catch (Throwable e) {
                    if (isAlive()) {
                        Toast.makeText(MainActivity.this, "Could not share file", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public String getExifJson(String path) {
            JSONObject obj = new JSONObject();
            try {
                ExifInterface exif = new ExifInterface(path);
                putIfNotNull(obj, "cameraMake", exif.getAttribute(ExifInterface.TAG_MAKE));
                putIfNotNull(obj, "cameraModel", exif.getAttribute(ExifInterface.TAG_MODEL));
                putIfNotNull(obj, "lens", exif.getAttribute(ExifInterface.TAG_LENS_MODEL));
                putIfNotNull(obj, "iso", exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY));
                putIfNotNull(obj, "aperture", exif.getAttribute(ExifInterface.TAG_F_NUMBER));
                putIfNotNull(obj, "shutterSpeed", exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME));
                putIfNotNull(obj, "focalLength", exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH));
                putIfNotNull(obj, "colorSpace", exif.getAttribute(ExifInterface.TAG_COLOR_SPACE));
            } catch (Exception ignored) {
            }
            return obj.toString();
        }

        private void putIfNotNull(JSONObject obj, String key, String val) {
            if (val != null && !val.trim().isEmpty()) {
                try {
                    obj.put(key, val.trim());
                } catch (Exception ignored) {
                }
            }
        }

        @JavascriptInterface
        public void openExternalUrl(String url) {
            if (url == null || url.trim().isEmpty()) return;
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    openExternalUri(Uri.parse(url.trim()));
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void showToast(String msg) {
            if (msg == null) return;
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void authenticateBiometric() {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                            .setTitle("JAIDI GALLERY")
                            .setSubtitle("Unlock with fingerprint or device security")
                            .setNegativeButtonText("Use PIN")
                            .build();
                    BiometricPrompt prompt = new BiometricPrompt(
                            MainActivity.this,
                            ContextCompat.getMainExecutor(MainActivity.this),
                            new BiometricPrompt.AuthenticationCallback() {
                                @Override
                                public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                                    super.onAuthenticationSucceeded(result);
                                    if (isAlive() && webView != null) {
                                        webView.evaluateJavascript("window.__jgOnBiometricResult && window.__jgOnBiometricResult(true);", null);
                                    }
                                }

                                @Override
                                public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                                    super.onAuthenticationError(errorCode, errString);
                                    if (isAlive() && webView != null) {
                                        webView.evaluateJavascript("window.__jgOnBiometricResult && window.__jgOnBiometricResult(false);", null);
                                    }
                                }
                            }
                    );
                    prompt.authenticate(info);
                } catch (Throwable e) {
                    if (isAlive() && webView != null) {
                        webView.evaluateJavascript("window.__jgOnBiometricResult && window.__jgOnBiometricResult(false);", null);
                    }
                }
            });
        }

        @JavascriptInterface
        public void setOrientationLocked(boolean locked) {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    setRequestedOrientation(
                            locked ? ActivityInfo.SCREEN_ORIENTATION_LOCKED : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    );
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void setScreenBrightness(int percent) {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    if (percent < 0) {
                        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                    } else {
                        lp.screenBrightness = Math.max(0.05f, Math.min(1.0f, percent / 100.0f));
                    }
                    getWindow().setAttributes(lp);
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public boolean setWallpaper(String path, String target) {
            Bitmap bmp = null;
            try {
                if (path == null || path.isEmpty()) return false;
                File f = new File(path);
                if (!f.exists() || !f.canRead()) return false;
                // Safe downsampled decode (<= 2560px) prevents OOM on 12MP-200MP photos
                bmp = SafeMediaDecoder.decodeBitmapForFullView(f.getAbsolutePath(), 2560);
                if (bmp == null || bmp.isRecycled()) return false;
                WallpaperManager wm = WallpaperManager.getInstance(MainActivity.this);
                int flags = WallpaperManager.FLAG_SYSTEM | WallpaperManager.FLAG_LOCK;
                if ("home".equalsIgnoreCase(target)) {
                    flags = WallpaperManager.FLAG_SYSTEM;
                } else if ("lock".equalsIgnoreCase(target)) {
                    flags = WallpaperManager.FLAG_LOCK;
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    wm.setBitmap(bmp, null, true, flags);
                } else {
                    wm.setBitmap(bmp);
                }
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                try {
                    if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                } catch (Throwable ignored) {
                }
            }
        }

        @JavascriptInterface
        public void openContactPhoto(String path) {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    if (path == null || path.isEmpty()) return;
                    File file = new File(path);
                    if (!file.exists()) return;
                    Uri contentUri = FileProvider.getUriForFile(
                            MainActivity.this,
                            getPackageName() + ".fileprovider",
                            file
                    );
                    Intent intent = new Intent(Intent.ACTION_ATTACH_DATA);
                    intent.setDataAndType(contentUri, getMimeTypeForFile(file.getName()));
                    intent.putExtra("mimeType", getMimeTypeForFile(file.getName()));
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(intent, "Set as"));
                } catch (Throwable e) {
                    if (isAlive()) {
                        Toast.makeText(MainActivity.this, "No app available for contact photo", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(() -> {
                if (isAlive()) finish();
            });
        }

        @JavascriptInterface
        public void setSystemVolume(int percent) {
            runOnUiThread(() -> {
                if (!isAlive()) return;
                try {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int target = Math.max(0, Math.min(max, Math.round((percent / 100.0f) * max)));
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    }
                } catch (Throwable ignored) {
                }
            });
        }
    }
}
