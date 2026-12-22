package com.jaidigallery.app

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Full-resolution tile-based deep zoom viewer powered by SubsamplingScaleImageView 3.10.0.
 * Anti-crash & anti-black-screen hardened:
 * - Lifecycle-checked coroutine callbacks (!isFinishing && !isDestroyed)
 * - Automatic SafeMediaDecoder fallback on uri decode errors (HEIF/AVIF/RAW/corrupt EXIF)
 * - Bitmap size clamped safely below OpenGL 4096x4096 max texture limit
 */
class NativeZoomActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var zoomView: SubsamplingScaleImageView? = null
    private var fallbackView: ImageView? = null
    private var currentPath: String? = null
    private var triedFallbackDecode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            window.statusBarColor = Color.BLACK
            window.navigationBarColor = Color.BLACK
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        } catch (_: Throwable) {
        }

        setContentView(R.layout.activity_native_zoom)
        zoomView = findViewById(R.id.zoomImageView)
        fallbackView = findViewById(R.id.fallbackImageView)
        findViewById<ImageButton?>(R.id.btnCloseZoom)?.setOnClickListener { finish() }

        zoomView?.apply {
            setMaxScale(8.0f)
            setDoubleTapZoomScale(2.5f)
            setDoubleTapZoomStyle(SubsamplingScaleImageView.ZOOM_FOCUS_CENTER)
            setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_INSIDE)
            setMinimumScaleType(SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE)
            setOrientation(SubsamplingScaleImageView.ORIENTATION_USE_EXIF)
            setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onImageLoadError(e: Exception?) {
                    val p = currentPath
                    if (!triedFallbackDecode && !p.isNullOrBlank()) {
                        triedFallbackDecode = true
                        decodeWithFallbackBitmap(p)
                    } else {
                        showFallback()
                    }
                }
            })
        }

        val filePath = intent?.getStringExtra(EXTRA_FILE_PATH)
        if (filePath.isNullOrBlank()) {
            showFallback()
            return
        }
        currentPath = filePath
        loadMediaSafely(filePath)
    }

    private fun isAlive(): Boolean = !isFinishing && !isDestroyed

    private fun decodeWithFallbackBitmap(path: String) {
        scope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) {
                    SafeMediaDecoder.decodeBitmapForFullView(path, 2048)
                }
                if (!isAlive()) {
                    try { bmp?.recycle() } catch (_: Throwable) {}
                    return@launch
                }
                if (bmp != null && !bmp.isRecycled && zoomView != null) {
                    zoomView?.setImage(ImageSource.bitmap(bmp))
                } else {
                    showFallback()
                }
            } catch (_: Throwable) {
                if (isAlive()) showFallback()
            }
        }
    }

    private fun loadMediaSafely(path: String) {
        scope.launch {
            try {
                val file = File(path)
                if (!file.exists() || !file.canRead()) {
                    showFallback()
                    return@launch
                }
                val ext = file.extension.lowercase(Locale.ROOT)
                if (SafeMediaDecoder.needsNativePreviewBridge(ext) || SafeMediaDecoder.isSvgExtension(ext)) {
                    triedFallbackDecode = true
                    decodeWithFallbackBitmap(path)
                } else {
                    if (!isAlive()) return@launch
                    zoomView?.setImage(ImageSource.uri(Uri.fromFile(file)))
                }
            } catch (_: Throwable) {
                if (isAlive()) showFallback()
            }
        }
    }

    private fun showFallback() {
        if (!isAlive()) return
        try {
            zoomView?.visibility = View.GONE
            fallbackView?.visibility = View.VISIBLE
            fallbackView?.setImageResource(R.drawable.ic_media_fallback)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        scope.cancel()
        try {
            zoomView?.recycle()
        } catch (_: Throwable) {
        }
        zoomView = null
        fallbackView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
    }
}
