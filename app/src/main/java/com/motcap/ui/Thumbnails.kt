package com.motcap.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.util.LruCache
import com.motcap.diag.FieldLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Small pictures for the Clips list: a frame from the middle of a video, or the photo scaled down.
 * Kept in memory and in the app's cache folder (`cache/thumbs`), never next to the captures.
 */
object Thumbnails {
    /** Long side of a thumbnail, in pixels. */
    private const val SIZE = 320
    private val memory = LruCache<String, Bitmap>(96)
    // Decoding 4K video frames is heavy: two at a time.
    private val gate = Semaphore(2)

    private fun key(f: File) = "${f.nameWithoutExtension}_${f.lastModified()}_${f.length()}"

    fun cached(f: File): Bitmap? = memory.get(key(f))

    suspend fun load(context: Context, f: File): Bitmap? = memory.get(key(f)) ?: withContext(Dispatchers.IO) {
        gate.withPermit {
            memory.get(key(f))?.let { return@withPermit it }
            val disk = File(File(context.cacheDir, "thumbs"), key(f) + ".jpg")
            val bmp = runCatching {
                if (disk.exists()) BitmapFactory.decodeFile(disk.path)
                else make(f)?.also { b ->
                    disk.parentFile?.mkdirs()
                    disk.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                }
            }.onFailure { FieldLog.w("thumbs", "no thumbnail for ${f.name}: ${it.message}") }.getOrNull()
            bmp?.also { memory.put(key(f), it) }
        }
    }

    private fun make(f: File): Bitmap? = when (f.extension.lowercase()) {
        "mp4" -> videoFrame(f)
        else -> photo(f, SIZE)
    }

    /** The middle of the clip: the start is usually walking into frame. */
    private fun videoFrame(f: File): Bitmap? {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(f.path)
            val durUs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: SIZE
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: SIZE
            val scale = SIZE.toFloat() / max(w, h)
            return mmr.getScaledFrameAtTime(
                durUs / 2, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                max(1, (w * scale).toInt()), max(1, (h * scale).toInt()),
            ) ?: mmr.frameAtTime
        } finally {
            mmr.release()
        }
    }

    /** A photo decoded at about [longSide] pixels, turned upright from its EXIF orientation. */
    fun photo(f: File, longSide: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { decoder, info, _ ->
        val s = max(1, max(info.size.width, info.size.height) / longSide)
        decoder.setTargetSampleSize(s)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}
