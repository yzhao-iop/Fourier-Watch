package com.fourierwatch.clock.lyrics

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Turns a player's album art into a small mirrored JPEG. Players publish the
 * sleeve either as a bitmap in the metadata (Spotify, NetEase Cloud Music) or
 * as a content URI (QQ Music and others); both are read here, scaled to a
 * sleeve-sized square and base64-encoded, because the preferences bridge
 * carries only primitive values into the AOD process.
 */
internal object CoverArt {

    private const val MAX_SIDE = 320
    private const val QUALITY = 82

    fun encode(metadata: MediaMetadata, resolver: ContentResolver): String? {
        val source = bitmapOf(metadata, resolver) ?: return null
        val scaled = scale(source)
        val out = ByteArrayOutputStream()
        val ok = runCatching {
            scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        }.getOrDefault(false)
        // The metadata bitmap may be shared with the session; only our own
        // scaled copy is recycled.
        if (scaled !== source) scaled.recycle()
        if (!ok) return null
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun bitmapOf(metadata: MediaMetadata, resolver: ContentResolver): Bitmap? {
        metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)?.let { return it }
        metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)?.let { return it }
        val uri = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: return null
        return decodeUri(resolver, Uri.parse(uri))
    }

    private fun decodeUri(resolver: ContentResolver, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }

    private fun scale(source: Bitmap): Bitmap {
        val side = max(source.width, source.height)
        if (side <= MAX_SIDE) return source
        val ratio = MAX_SIDE.toFloat() / side
        val width = (source.width * ratio).roundToInt().coerceAtLeast(1)
        val height = (source.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, width, height, true)
    }
}
