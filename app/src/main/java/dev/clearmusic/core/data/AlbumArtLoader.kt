package dev.clearmusic.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import dev.clearmusic.core.theme.VibrantColorExtractor
import dev.clearmusic.core.theme.VibrantPaletteSeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * 120Hz-friendly async album cover loader:
 * - Bounded decode concurrency (`limitedParallelism(3)`) so fast flings never saturate Binder/IO.
 * - Album-level cache key + in-flight deduplication so multiple tracks on the same album decode once.
 * - Negative cache (`missingKeys`) so art-less audio files never repeat expensive IPC retries on scroll.
 */
class AlbumArtLoader(context: Context) {

    private val appContext = context.applicationContext

    @OptIn(ExperimentalCoroutinesApi::class)
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(3)
    private val loaderScope = CoroutineScope(SupervisorJob() + decodeDispatcher)

    private val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 10L)
        .toInt()
        .coerceIn(10 * 1024, 36 * 1024)

    private data class CachedArt(
        val bitmap: Bitmap,
        val imageBitmap: ImageBitmap,
    )

    // Unified memory-bounded LRU cache so ImageBitmap wrappers never bypass the Bitmap byte budget
    // and every cached Bitmap always has its ImageBitmap ready with zero skeleton flicker.
    private val artCache = object : LruCache<String, CachedArt>(maxKb) {
        override fun sizeOf(key: String, value: CachedArt): Int = (value.bitmap.byteCount / 1024).coerceAtLeast(1)
    }

    private val missingKeys = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val inFlight = ConcurrentHashMap<String, Deferred<CachedArt?>>()

    fun cacheKeyFor(contentUri: String, albumArtUri: String, targetSizePx: Int): String {
        val base = albumArtUri.ifBlank { contentUri }
        return "$base@$targetSizePx"
    }

    fun cachedImage(cacheKey: String): ImageBitmap? =
        artCache.get(cacheKey)?.takeIf { !it.bitmap.isRecycled }?.imageBitmap

    fun isKnownMissing(cacheKey: String): Boolean = cacheKey in missingKeys

    fun isKnownMissing(contentUri: String, albumArtUri: String, targetSizePx: Int): Boolean {
        val trackMissingKey = if (contentUri.isNotBlank()) "$contentUri@$targetSizePx" else cacheKeyFor(contentUri, albumArtUri, targetSizePx)
        return trackMissingKey in missingKeys
    }

    fun clearMissingCache() {
        missingKeys.clear()
    }

    private suspend fun loadCachedArt(
        contentUri: String,
        albumArtUri: String,
        targetSizePx: Int,
        allowSlowFallback: Boolean,
    ): CachedArt? {
        val key = cacheKeyFor(contentUri, albumArtUri, targetSizePx)
        val trackMissingKey = if (contentUri.isNotBlank()) "$contentUri@$targetSizePx" else key
        artCache.get(key)?.takeIf { !it.bitmap.isRecycled }?.let { return it }
        if (trackMissingKey in missingKeys) return null

        val flightKey = if (allowSlowFallback) "$trackMissingKey#slow" else "$key#fast"
        val deferred = inFlight.computeIfAbsent(flightKey) {
            loaderScope.async {
                try {
                    val decoded = decodeArt(contentUri, albumArtUri, targetSizePx, allowSlowFallback)
                        ?.let { raw ->
                            val smoothed = if (targetSizePx <= 400) {
                                runCatching { downsampleSmoothly(raw, targetSizePx) }.getOrDefault(raw)
                            } else {
                                raw
                            }
                            if (smoothed !== raw && !raw.isRecycled) raw.recycle()
                            runCatching { smoothed.setHasMipMap(true) }
                            smoothed
                        }
                    if (decoded != null) {
                        val entry = CachedArt(decoded, decoded.asImageBitmap())
                        artCache.put(key, entry)
                        missingKeys.remove(trackMissingKey)
                        entry
                    } else {
                        if (allowSlowFallback && artCache.get(key) == null) missingKeys.add(trackMissingKey)
                        null
                    }
                } finally {
                    inFlight.remove(flightKey)
                }
            }
        }
        return deferred.await()
    }

    suspend fun loadBitmap(
        contentUri: String,
        albumArtUri: String,
        targetSizePx: Int = 512,
        allowSlowFallback: Boolean = true,
    ): Bitmap? = loadCachedArt(contentUri, albumArtUri, targetSizePx, allowSlowFallback)?.bitmap

    suspend fun loadImage(
        contentUri: String,
        albumArtUri: String,
        targetSizePx: Int = 112,
        allowSlowFallback: Boolean = false,
    ): ImageBitmap? = loadCachedArt(contentUri, albumArtUri, targetSizePx, allowSlowFallback)?.imageBitmap

    suspend fun loadVibrantSeed(track: Track): VibrantPaletteSeed? {
        val seedKey = track.albumArtUri.ifBlank { track.contentUri }
        VibrantColorExtractor.cached(seedKey)?.let { return it }
        val bmp = loadBitmap(track.contentUri, track.albumArtUri, targetSizePx = 128, allowSlowFallback = true)
            ?: return null
        return withContext(Dispatchers.Default) {
            VibrantColorExtractor.extract(seedKey, bmp)
        }
    }

    private fun decodeArt(
        contentUri: String,
        albumArtUri: String,
        targetSizePx: Int,
        allowSlowFallback: Boolean,
    ): Bitmap? {
        // Request a higher-res working bitmap for small thumbnails so progressive area-averaging
        // preserves fine cover detail instead of showing MediaStore's blocky low-res subsampling.
        val decodeReqPx = if (targetSizePx <= 256) (targetSizePx * 3).coerceAtLeast(384) else targetSizePx

        // 1. Android Q+ native MediaStore thumbnail (fast cached path for FLAC/Opus/MP3)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && contentUri.isNotBlank()) {
            runCatching {
                appContext.contentResolver.loadThumbnail(
                    contentUri.toUri(),
                    Size(decodeReqPx, decodeReqPx),
                    null,
                )
            }.getOrNull()?.let { return it }
        }

        // 2. Classic albumart content URI (two-pass stream decode avoids buffering full image bytes)
        if (albumArtUri.isNotBlank()) {
            runCatching {
                decodeSampledUri(albumArtUri.toUri(), decodeReqPx)
            }.getOrNull()?.let { return it }
        }

        // 3. Direct embedded artwork fallback (skipped during fast list flings unless requested)
        if (allowSlowFallback && contentUri.isNotBlank()) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(appContext, contentUri.toUri())
                val pic = mmr.embeddedPicture
                if (pic != null && pic.isNotEmpty()) {
                    return decodeSampledBytes(pic, decodeReqPx)
                }
            } catch (_: Exception) {
                // Ignore tracks without embedded art
            } finally {
                runCatching { mmr.release() }
            }
        }
        return null
    }

    /**
     * Progressive mipmap-chain downsampler: halves the image step-by-step with anti-aliased
     * bilinear filtering until within 2x of [targetSizePx], then scales smoothly to the final
     * size. Prevents shimmering/blocky aliasing on fine stippled artwork (e.g. maps, halftone,
     * tiny line art).
     */
    private fun downsampleSmoothly(src: Bitmap, targetSizePx: Int): Bitmap {
        val maxDim = maxOf(src.width, src.height)
        if (maxDim <= targetSizePx) return src

        // Software Canvas cannot draw a HARDWARE bitmap directly; copy to ARGB_8888 first.
        val source = if (src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: return src
        } else {
            src
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        var current = source
        var curW = current.width
        var curH = current.height

        while (maxOf(curW, curH) > targetSizePx * 2) {
            val nextW = (curW / 2).coerceAtLeast(1)
            val nextH = (curH / 2).coerceAtLeast(1)
            val step = createBitmap(nextW, nextH)
            Canvas(step).drawBitmap(
                current,
                Rect(0, 0, curW, curH),
                Rect(0, 0, nextW, nextH),
                paint,
            )
            if (current !== src && !current.isRecycled) current.recycle()
            current = step
            curW = nextW
            curH = nextH
        }

        val scale = targetSizePx.toFloat() / maxOf(curW, curH).toFloat()
        val finalW = (curW * scale).toInt().coerceAtLeast(1)
        val finalH = (curH * scale).toInt().coerceAtLeast(1)
        if (finalW == curW && finalH == curH) return current

        val finalBmp = createBitmap(finalW, finalH)
        Canvas(finalBmp).drawBitmap(
            current,
            Rect(0, 0, curW, curH),
            Rect(0, 0, finalW, finalH),
            paint,
        )
        if (current !== src && !current.isRecycled) current.recycle()
        return finalBmp
    }

    private fun decodeSampledUri(uri: android.net.Uri, reqSize: Int): Bitmap? {
        val safeReq = reqSize.coerceAtLeast(1)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > safeReq * 2 || bounds.outHeight / sampleSize > safeReq * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }

    private fun decodeSampledBytes(bytes: ByteArray, reqSize: Int): Bitmap? {
        val safeReq = reqSize.coerceAtLeast(1)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > safeReq * 2 || bounds.outHeight / sampleSize > safeReq * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }
}
