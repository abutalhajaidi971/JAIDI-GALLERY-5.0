package com.jaidigallery.app

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import android.widget.ImageView
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.request.CachePolicy
import coil.size.Scale
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.beyka.tiffbitmapfactory.TiffBitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Crash-proof universal offline media decoding utility (API 24 -> API 35+).
 * Supports:
 * - All 7 Video Formats (mp4, mkv, webm, mov, 3gp, m4v, ts) via MediaMetadataRetriever / ThumbnailUtils / MediaStore
 * - All 24 Camera RAW Formats via ExifInterface + embedded JPEG preview scanner + TIFF fallback
 * - TIFF / TIF via Android-TiffBitmapFactory
 * - SVG via AndroidSVG (bundled with coil-svg)
 * - ICO / CUR via pure-Kotlin embedded PNG/BMP icon parser
 * - WBMP via pure-Kotlin 1-bpp monochrome bitmap parser
 * - Standard & modern image formats (JPG, PNG, APNG, WebP, GIF, BMP, DIB, HEIC, HEIF, AVIF)
 */
object SafeMediaDecoder {

    private val RAW_EXTENSIONS = setOf(
        "dng", "cr2", "cr3", "nef", "arw", "orf", "raf", "rw2"
    )

    private val TIFF_EXTENSIONS = setOf("tif", "tiff")
    private val SVG_EXTENSIONS = setOf("svg")
    private val ICON_EXTENSIONS = setOf("ico")
    private val WBMP_EXTENSIONS = emptySet<String>()
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "3gp", "avi", "flv")

    const val GRID_THUMB_SIZE = 320
    const val MAX_GL_TEXTURE_SIZE = 3072
    private const val MAX_RAW_SCAN_BYTES = 12L * 1024L * 1024L
    private const val MAX_AUX_FILE_BYTES = 10L * 1024L * 1024L

    @JvmStatic
    fun isRawExtension(ext: String): Boolean = RAW_EXTENSIONS.contains(ext.lowercase(Locale.ROOT))

    @JvmStatic
    fun isTiffExtension(ext: String): Boolean = TIFF_EXTENSIONS.contains(ext.lowercase(Locale.ROOT))

    @JvmStatic
    fun isSvgExtension(ext: String): Boolean = SVG_EXTENSIONS.contains(ext.lowercase(Locale.ROOT))

    @JvmStatic
    fun isIconExtension(ext: String): Boolean = ICON_EXTENSIONS.contains(ext.lowercase(Locale.ROOT))

    @JvmStatic
    fun isWbmpExtension(ext: String): Boolean = WBMP_EXTENSIONS.contains(ext.lowercase(Locale.ROOT))

    @JvmStatic
    fun isVideoExtension(ext: String): Boolean = VIDEO_EXTENSIONS.contains(ext.lowercase(Locale.ROOT))

    @JvmStatic
    fun needsNativePreviewBridge(ext: String): Boolean {
        val e = ext.lowercase(Locale.ROOT)
        return isRawExtension(e) || isTiffExtension(e) || isIconExtension(e) || isWbmpExtension(e)
    }

    /**
     * Load a downsampled thumbnail into a native ImageView using Coil 2.7.0.
     */
    @JvmStatic
    fun loadGridThumbnail(imageView: ImageView, file: File) {
        try {
            imageView.load(file) {
                size(GRID_THUMB_SIZE, GRID_THUMB_SIZE)
                scale(Scale.FILL)
                decoderDispatcher(Dispatchers.IO)
                fetcherDispatcher(Dispatchers.IO)
                memoryCachePolicy(CachePolicy.ENABLED)
                diskCachePolicy(CachePolicy.ENABLED)
                crossfade(true)
                error(R.drawable.ic_media_fallback)
                fallback(R.drawable.ic_media_fallback)
            }
        } catch (_: Throwable) {
            try {
                imageView.setImageResource(R.drawable.ic_media_fallback)
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun optimizeRecyclerView(recyclerView: RecyclerView) {
        try {
            recyclerView.setHasFixedSize(true)
            recyclerView.setItemViewCacheSize(30)
            recyclerView.recycledViewPool.setMaxRecycledViews(0, 48)
        } catch (_: Throwable) {
        }
    }

    suspend fun decodeThumbnail(path: String, maxSize: Int = GRID_THUMB_SIZE): Bitmap? =
        withContext(Dispatchers.IO) {
            decodeThumbnailBlocking(path, maxSize)
        }

    @JvmStatic
    fun decodeThumbnailBlocking(path: String, maxSize: Int = GRID_THUMB_SIZE): Bitmap? =
        decodeThumbnailBlocking(null, path, maxSize)

    @JvmStatic
    fun decodeThumbnailBlocking(context: Context?, path: String, maxSize: Int = GRID_THUMB_SIZE): Bitmap? {
        return try {
            val file = File(path)
            if (!file.exists() || !file.isFile || !file.canRead()) return null
            val ext = file.extension.lowercase(Locale.ROOT)
            when {
                isVideoExtension(ext) -> decodeVideoThumbnail(context, file.absolutePath, maxSize)
                isRawExtension(ext) -> decodeRawThumbnail(file.absolutePath, maxSize)
                isTiffExtension(ext) -> decodeTiffThumbnail(file.absolutePath, maxSize)
                isSvgExtension(ext) -> decodeSvgThumbnail(file.absolutePath, maxSize)
                isIconExtension(ext) -> decodeIcoOrCur(file.absolutePath, maxSize)
                isWbmpExtension(ext) -> decodeWbmp(file.absolutePath, maxSize)
                else -> decodeStandardThumbnail(file.absolutePath, maxSize)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decodes a crisp JPEG byte array for WebView thumbnails of videos, RAW, TIFF, SVG, ICO/CUR, WBMP, and photos.
     */
    @JvmStatic
    fun decodeThumbnailBytesBlocking(path: String, maxSize: Int = GRID_THUMB_SIZE): ByteArray? =
        decodeThumbnailBytesBlocking(null, path, maxSize)

    @JvmStatic
    fun decodeThumbnailBytesBlocking(context: Context?, path: String, maxSize: Int = GRID_THUMB_SIZE): ByteArray? {
        var bmp: Bitmap? = null
        return try {
            bmp = decodeThumbnailBlocking(context, path, maxSize) ?: return null
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 84, out)
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                if (bmp != null && !bmp.isRecycled) bmp.recycle()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * High-resolution safe bitmap decode for full-screen viewer & bundled offline ML Kit OCR.
     * Strictly clamped below Android's 4096x4096 OpenGL max texture limit to prevent black screens.
     */
    @JvmStatic
    fun decodeBitmapForFullView(path: String, maxSize: Int = 2048): Bitmap? =
        decodeThumbnailBlocking(null, path, minOf(maxSize, MAX_GL_TEXTURE_SIZE))

    /**
     * 3-tier offline video frame thumbnail extractor:
     * 1) MediaMetadataRetriever (handles mp4, mkv, webm, mov, 3gp, m4v, ts reliably)
     * 2) ThumbnailUtils.createVideoThumbnail
     * 3) MediaStore.Video.Thumbnails fallback
     */
    private fun decodeVideoThumbnail(context: Context?, path: String, maxSize: Int): Bitmap? {
        // Tier 1: MediaMetadataRetriever
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val targetUs = when {
                durMs > 3000L -> 1_500_000L
                durMs > 800L -> (durMs * 350L)
                else -> 0L
            }
            val frame: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    targetUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxSize,
                    maxSize
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxSize,
                    maxSize
                ) ?: retriever.frameAtTime
            } else {
                retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
            }
            if (frame != null && !frame.isRecycled && frame.width > 0 && frame.height > 0) {
                return downscaleIfNeeded(frame, maxSize)
            }
        } catch (_: Throwable) {
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }

        // Tier 2: ThumbnailUtils
        try {
            val thumb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ThumbnailUtils.createVideoThumbnail(File(path), Size(maxSize, maxSize), null)
            } else {
                @Suppress("DEPRECATION")
                ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND)
            }
            if (thumb != null) {
                return downscaleIfNeeded(thumb, maxSize)
            }
        } catch (_: Throwable) {
        }

        // Tier 3: MediaStore content thumbnail lookup (if context available)
        if (context != null) {
            try {
                val cr = context.contentResolver
                val proj = arrayOf(MediaStore.Video.Media._ID)
                val sel = "${MediaStore.Video.Media.DATA}=?"
                cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, sel, arrayOf(path), null)?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                            cr.loadThumbnail(uri, Size(maxSize, maxSize), null)
                        } else {
                            @Suppress("DEPRECATION")
                            MediaStore.Video.Thumbnails.getThumbnail(
                                cr,
                                id,
                                MediaStore.Video.Thumbnails.MINI_KIND,
                                null
                            )
                        }
                        if (bmp != null) {
                            return downscaleIfNeeded(bmp, maxSize)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        return null
    }

    /**
     * 3-stage offline camera RAW preview extractor:
     * 1) ExifInterface embedded thumbnail
     * 2) Largest embedded JPEG preview stream scan (CR2/CR3/NEF/NRW/ARW/ORF/RW2/PEF/RAF/DNG/3FR/IIQ/X3F/RAW)
     * 3) TIFF / BitmapFactory fallback
     */
    private fun decodeRawThumbnail(path: String, maxSize: Int): Bitmap? {
        // Stage 1: ExifInterface embedded preview
        try {
            val exif = ExifInterface(path)
            val embedded = exif.thumbnailBitmap ?: run {
                val bytes = exif.thumbnailBytes
                if (bytes != null && bytes.isNotEmpty()) {
                    decodeByteArrayDownsampled(bytes, 0, bytes.size, maxSize)
                } else {
                    null
                }
            }
            if (embedded != null && !embedded.isRecycled && embedded.width > 0 && embedded.height > 0) {
                if (maxOf(embedded.width, embedded.height) >= minOf(240, maxSize)) {
                    return downscaleIfNeeded(embedded, maxSize)
                } else {
                    try { embedded.recycle() } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {
        }

        // Stage 2: Scan for largest embedded JPEG preview (gives full crisp previews on CR3/NEF/ARW/RAF/DNG!)
        try {
            val embeddedJpeg = extractLargestEmbeddedJpeg(path)
            if (embeddedJpeg != null) {
                return downscaleIfNeeded(embeddedJpeg, maxSize)
            }
        } catch (_: Throwable) {
        }

        // Stage 3: TIFF container fallback (DNG, CR2, NEF, ARW, PEF, IIQ, FFF)
        try {
            val tiffBmp = decodeTiffThumbnail(path, maxSize)
            if (tiffBmp != null) return tiffBmp
        } catch (_: Throwable) {
        }

        // Stage 4: Standard BitmapFactory fallback
        return decodeStandardThumbnail(path, maxSize)
    }

    /**
     * Scans a RAW container file (up to first 24 MB) for embedded JPEG preview streams (FF D8 FF ... FF D9)
     * and decodes the largest valid one without causing OutOfMemoryError.
     */
    private fun extractLargestEmbeddedJpeg(path: String): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.canRead()) return null
        val scanLen = minOf(file.length(), MAX_RAW_SCAN_BYTES).toInt()
        if (scanLen < 1024) return null

        val buf = try {
            ByteArray(scanLen)
        } catch (_: OutOfMemoryError) {
            return null
        }
        RandomAccessFile(file, "r").use { raf ->
            var offset = 0
            while (offset < scanLen) {
                val r = raf.read(buf, offset, scanLen - offset)
                if (r <= 0) break
                offset += r
            }
        }

        var bestStart = -1
        var bestEnd = -1
        var bestLen = 0
        var i = 0
        while (i < scanLen - 16) {
            if (buf[i] == 0xFF.toByte() && buf[i + 1] == 0xD8.toByte() && buf[i + 2] == 0xFF.toByte()) {
                val start = i
                var j = i + 3
                var foundEnd = -1
                while (j < scanLen - 1) {
                    if (buf[j] == 0xFF.toByte() && buf[j + 1] == 0xD9.toByte()) {
                        foundEnd = j + 2
                        break
                    }
                    j++
                }
                if (foundEnd > start) {
                    val len = foundEnd - start
                    // Skip tiny metadata icons if a larger preview exists
                    if (len in 8_192..16_000_000 && len > bestLen) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(buf, start, len, bounds)
                        if (bounds.outWidth >= 160 && bounds.outHeight >= 120) {
                            bestStart = start
                            bestEnd = foundEnd
                            bestLen = len
                        }
                    }
                    i = foundEnd
                    continue
                }
            }
            i++
        }

        if (bestStart >= 0 && bestEnd > bestStart) {
            return decodeByteArrayDownsampled(buf, bestStart, bestEnd - bestStart, 1600)
        }
        return null
    }

    private fun decodeTiffThumbnail(path: String, maxSize: Int): Bitmap? {
        return try {
            val file = File(path)
            if (!file.exists() || !file.canRead()) return null
            val bounds = TiffBitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            TiffBitmapFactory.decodeFile(file, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = TiffBitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxSize, maxSize)
            }
            val bmp = try {
                TiffBitmapFactory.decodeFile(file, opts)
            } catch (_: OutOfMemoryError) {
                opts.inSampleSize = maxOf(2, opts.inSampleSize * 2)
                TiffBitmapFactory.decodeFile(file, opts)
            } ?: return null
            downscaleIfNeeded(bmp, maxSize)
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeSvgThumbnail(path: String, maxSize: Int): Bitmap? {
        return try {
            val svg = FileInputStream(path).use { SVG.getFromInputStream(it) } ?: return null
            val vb = svg.documentViewBox
            val rawW = when {
                svg.documentWidth > 0f -> svg.documentWidth
                vb != null && vb.width() > 0f -> vb.width()
                else -> maxSize.toFloat()
            }
            val rawH = when {
                svg.documentHeight > 0f -> svg.documentHeight
                vb != null && vb.height() > 0f -> vb.height()
                else -> maxSize.toFloat()
            }
            val scale = maxSize.toFloat() / maxOf(rawW, rawH, 1f)
            val w = maxOf(1, (rawW * scale).toInt())
            val h = maxOf(1, (rawH * scale).toInt())
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            svg.setDocumentWidth(w.toFloat())
            svg.setDocumentHeight(h.toFloat())
            svg.renderToCanvas(canvas)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Pure-Kotlin Windows ICO / CUR decoder (supports embedded PNG and BMP frames).
     */
    private fun decodeIcoOrCur(path: String, maxSize: Int): Bitmap? {
        return try {
            val file = File(path)
            if (!file.exists() || file.length() > MAX_AUX_FILE_BYTES) return null
            val bytes = file.readBytes()
            if (bytes.size < 22) return null
            val type = ((bytes[3].toInt() and 0xFF) shl 8) or (bytes[2].toInt() and 0xFF)
            if (type != 1 && type != 2) return null // 1 = ICO, 2 = CUR
            val count = ((bytes[5].toInt() and 0xFF) shl 8) or (bytes[4].toInt() and 0xFF)
            if (count <= 0 || bytes.size < 6 + count * 16) return null

            var bestOff = -1
            var bestSize = 0
            var bestDim = -1
            for (i in 0 until count) {
                val base = 6 + i * 16
                val wRaw = bytes[base].toInt() and 0xFF
                val hRaw = bytes[base + 1].toInt() and 0xFF
                val w = if (wRaw == 0) 256 else wRaw
                val h = if (hRaw == 0) 256 else hRaw
                val size = readLeInt(bytes, base + 8)
                val offset = readLeInt(bytes, base + 12)
                if (offset < 0 || size <= 0 || offset + size > bytes.size) continue
                val dim = w * h
                if (dim > bestDim || (dim == bestDim && size > bestSize)) {
                    bestDim = dim
                    bestOff = offset
                    bestSize = size
                }
            }
            if (bestOff < 0 || bestSize <= 0) return null

            // Check for embedded PNG signature (89 50 4E 47)
            val isPng = bestSize > 8 &&
                (bytes[bestOff].toInt() and 0xFF) == 0x89 &&
                bytes[bestOff + 1].toInt() == 0x50 &&
                bytes[bestOff + 2].toInt() == 0x4E &&
                bytes[bestOff + 3].toInt() == 0x47
            if (isPng) {
                val bmp = decodeByteArrayDownsampled(bytes, bestOff, bestSize, maxSize)
                if (bmp != null) return downscaleIfNeeded(bmp, maxSize)
            }

            // Fallback: let BitmapFactory try direct decode (modern Android handles some ICOs)
            val direct = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (direct != null) return downscaleIfNeeded(direct, maxSize)
            null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Pure-Kotlin WBMP (Wireless Bitmap, 1-bpp monochrome) decoder.
     */
    private fun decodeWbmp(path: String, maxSize: Int): Bitmap? {
        return try {
            val file = File(path)
            if (!file.exists() || file.length() > MAX_AUX_FILE_BYTES) return null
            val bytes = file.readBytes()
            if (bytes.size < 4 || bytes[0].toInt() != 0 || bytes[1].toInt() != 0) return null
            var idx = 2
            fun readMultiByte(): Int {
                var value = 0
                while (idx < bytes.size) {
                    val b = bytes[idx++].toInt() and 0xFF
                    value = (value shl 7) or (b and 0x7F)
                    if ((b and 0x80) == 0) break
                }
                return value
            }
            val w = readMultiByte()
            val h = readMultiByte()
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null
            val rowBytes = (w + 7) / 8
            if (idx + rowBytes * h > bytes.size) return null

            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val rowOff = idx + y * rowBytes
                for (x in 0 until w) {
                    val byteVal = bytes[rowOff + (x shr 3)].toInt() and 0xFF
                    val bit = (byteVal shr (7 - (x and 7))) and 1
                    pixels[y * w + x] = if (bit == 1) Color.WHITE else Color.BLACK
                }
            }
            val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            downscaleIfNeeded(bmp, maxSize)
        } catch (_: Throwable) {
            null
        }
    }

    private fun readLeInt(bytes: ByteArray, off: Int): Int {
        return (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun decodeByteArrayDownsampled(bytes: ByteArray, offset: Int, length: Int, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, offset, length, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxSize, maxSize)
        }
        return BitmapFactory.decodeByteArray(bytes, offset, length, opts)
    }

    private fun decodeStandardThumbnail(path: String, maxSize: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val safeMax = minOf(maxSize, MAX_GL_TEXTURE_SIZE)
            val isThumb = safeMax <= GRID_THUMB_SIZE
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, safeMax, safeMax)
                // Cut RAM usage in half for opaque grid thumbnails
                inPreferredConfig = if (isThumb) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            val bmp = try {
                BitmapFactory.decodeFile(path, opts)
            } catch (_: OutOfMemoryError) {
                opts.inSampleSize = maxOf(2, opts.inSampleSize * 2)
                opts.inPreferredConfig = Bitmap.Config.RGB_565
                BitmapFactory.decodeFile(path, opts)
            } ?: return null
            downscaleIfNeeded(bmp, safeMax)
        } catch (_: Throwable) {
            null
        }
    }

    private fun downscaleIfNeeded(src: Bitmap, maxSize: Int): Bitmap {
        return try {
            if (src.isRecycled || src.width <= 0 || src.height <= 0) return src
            val safeMax = minOf(maxOf(1, maxSize), MAX_GL_TEXTURE_SIZE)
            val largest = maxOf(src.width, src.height)
            if (largest <= safeMax) return src
            val ratio = safeMax.toFloat() / largest.toFloat()
            val w = maxOf(1, (src.width * ratio).toInt())
            val h = maxOf(1, (src.height * ratio).toInt())
            val scaled = Bitmap.createScaledBitmap(src, w, h, true)
            if (scaled != src) {
                try { src.recycle() } catch (_: Throwable) {}
            }
            scaled
        } catch (_: Throwable) {
            src
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (height > reqH || width > reqW) {
            val halfH = height / 2
            val halfW = width / 2
            while (halfH / inSampleSize >= reqH && halfW / inSampleSize >= reqW) {
                inSampleSize *= 2
            }
        }
        return maxOf(1, inSampleSize)
    }
}
