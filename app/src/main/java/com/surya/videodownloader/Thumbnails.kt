package com.surya.videodownloader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.util.Size
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Small in-memory thumbnail loader (sends Referer/User-Agent like the site expects). */
object Thumbnails {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cached(url: String?): Bitmap? = url?.let { cache.get(it) }

    suspend fun load(url: String, referer: String?): Bitmap? = withContext(Dispatchers.IO) {
        cache.get(url) ?: runCatching { fetch(url, referer) }.getOrNull()?.also { cache.put(url, it) }
    }

    /** Thumbnail dari file video yang sudah diunduh (frame dari video itu sendiri). */
    suspend fun loadLocal(file: File): Bitmap? = withContext(Dispatchers.IO) {
        val key = "file:" + file.absolutePath
        cache.get(key) ?: runCatching { frameOf(file) }.getOrNull()?.also { cache.put(key, it) }
    }

    fun cachedLocal(file: File): Bitmap? = cache.get("file:" + file.absolutePath)

    private fun frameOf(file: File): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return ThumbnailUtils.createVideoThumbnail(file, Size(480, 270), null)
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val frame = r.getFrameAtTime(1_000_000) ?: return null
            val w = 480
            val h = (frame.height * w / frame.width.coerceAtLeast(1)).coerceAtLeast(1)
            return Bitmap.createScaledBitmap(frame, w, h, true)
        } finally {
            runCatching { r.release() }
        }
    }

    private fun fetch(url: String, referer: String?): Bitmap? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", Resolver.USER_AGENT)
            setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
            if (referer != null) setRequestProperty("Referer", referer)
        }
        try {
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 480) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } finally {
            conn.disconnect()
        }
    }
}

@Composable
fun Thumbnail(url: String?, referer: String?, modifier: Modifier = Modifier) {
    val bitmap by produceState(initialValue = Thumbnails.cached(url), url) {
        if (url != null && value == null) value = Thumbnails.load(url, referer)
    }
    ThumbnailBox(bitmap, modifier)
}

@Composable
fun LocalThumbnail(file: File, modifier: Modifier = Modifier) {
    val bitmap by produceState(initialValue = Thumbnails.cachedLocal(file), file.absolutePath) {
        if (value == null) value = Thumbnails.loadLocal(file)
    }
    ThumbnailBox(bitmap, modifier)
}

@Composable
private fun ThumbnailBox(bitmap: Bitmap?, modifier: Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Outlined.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
