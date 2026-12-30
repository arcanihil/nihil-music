package com.nihil.music.feature.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.nihil.music.core.database.TrackEntity
import java.io.ByteArrayOutputStream
import java.io.File

internal object MediaArtworkHelper {
    private const val MAX_ARTWORK_DIM_PX = 280
    private const val ARTWORK_JPEG_QUALITY = 80
    private const val MAX_RAW_INPUT_BYTES = 15_000_000L

    private val artworkBytesCache = object : LruCache<String, ByteArray>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    fun buildTrackMediaItem(
        context: Context,
        track: TrackEntity,
        includeArtworkData: Boolean = true,
    ): MediaItem {
        val artworkBytes = if (includeArtworkData) {
            loadCompressedArtworkBytes(context, track.coverUri)
        } else {
            null
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist.ifBlank { "Неизвестный исполнитель" })
            .setAlbumTitle(track.album.ifBlank { "Nihil Music" })
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .apply {
                if (artworkBytes != null) {
                    setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                } else {
                    track.coverUri?.takeIf { it.isNotBlank() }?.let {
                        setArtworkUri(Uri.parse(it))
                    }
                }
            }
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id.toString())
            .setUri(Uri.parse(track.uri))
            .setMediaMetadata(metadata)
            .build()
    }

    fun loadCompressedArtworkBytes(context: Context, coverUri: String?): ByteArray? {
        if (coverUri.isNullOrBlank()) return null
        if (!coverUri.startsWith("file://") && !coverUri.startsWith("content://")) return null

        val cacheKey = if (coverUri.startsWith("file://")) {
            val f = runCatching { Uri.parse(coverUri).path?.let(::File) }.getOrNull()
            if (f == null || !f.exists() || f.length() !in 1L..MAX_RAW_INPUT_BYTES) return null
            "${f.absolutePath}:${f.lastModified()}"
        } else {
            coverUri
        }

        artworkBytesCache.get(cacheKey)?.let { return it }

        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream(context, coverUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / (sampleSize * 2) >= MAX_ARTWORK_DIM_PX) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = openStream(context, coverUri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            var scaled: Bitmap? = null
            try {
                val curMax = maxOf(decoded.width, decoded.height)
                val targetBmp = if (curMax > MAX_ARTWORK_DIM_PX) {
                    val scale = MAX_ARTWORK_DIM_PX.toFloat() / curMax.toFloat()
                    val w = (decoded.width * scale).toInt().coerceAtLeast(1)
                    val h = (decoded.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, w, h, true).also { scaled = it }
                } else {
                    decoded
                }
                val out = ByteArrayOutputStream(24 * 1024)
                targetBmp.compress(Bitmap.CompressFormat.JPEG, ARTWORK_JPEG_QUALITY, out)
                val bytes = out.toByteArray()
                if (bytes.isNotEmpty()) {
                    artworkBytesCache.put(cacheKey, bytes)
                    bytes
                } else {
                    null
                }
            } finally {
                if (scaled != null && scaled !== decoded) {
                    scaled?.recycle()
                }
                decoded.recycle()
            }
        }.getOrNull()
    }

    private fun openStream(context: Context, coverUri: String) =
        if (coverUri.startsWith("file://")) {
            Uri.parse(coverUri).path?.let(::File)?.takeIf { it.exists() }?.inputStream()
        } else {
            context.contentResolver.openInputStream(Uri.parse(coverUri))
        }
}
