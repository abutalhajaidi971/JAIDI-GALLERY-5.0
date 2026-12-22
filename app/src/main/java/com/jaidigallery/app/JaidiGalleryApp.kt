package com.jaidigallery.app

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.decode.VideoFrameDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache

/**
 * Global Application configuring Coil 2.7.0 for 60fps/120fps butter-smooth scrolling:
 * - 25% RAM memory cache
 * - 200 MB disk cache
 * - Native ImageDecoderDecoder on API 28+, GifDecoder on API 24-27
 * - SvgDecoder for vector artwork
 * - VideoFrameDecoder for mp4/mkv/webm/mov/3gp/m4v/ts video frames
 */
class JaidiGalleryApp : Application(), ImageLoaderFactory {

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("jaidi_image_cache"))
                    .maxSizeBytes(200L * 1024L * 1024L)
                    .build()
            }
            .components {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(SvgDecoder.Factory())
                add(VideoFrameDecoder.Factory())
            }
            .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            .crossfade(true)
            .error(R.drawable.ic_media_fallback)
            .fallback(R.drawable.ic_media_fallback)
            .build()
    }
}
