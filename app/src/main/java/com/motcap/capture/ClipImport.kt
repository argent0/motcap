package com.motcap.capture

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.motcap.diag.FieldLog
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Copies a video from the photo picker or the share sheet into the app's own clips. It lands as a
 * video without analysis, under the day it was filmed; the exercise and the view are picked from
 * the clip, so nothing is labelled by guess. The original is only read.
 */
object ClipImport {
    /** Room to leave on the phone after a copy. */
    private const val SPARE_BYTES = 300_000_000L

    /** @param onProgress share copied, 0–1; not called when the size is unknown. */
    fun copy(context: Context, uri: Uri, root: File, onProgress: (Float) -> Unit = {}): File {
        val size = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()?.takeIf { it > 0 }
        root.mkdirs()
        if (root.usableSpace < (size ?: 0) + SPARE_BYTES) throw IOException("not enough free space on the phone")
        val part = File.createTempFile("import", ".part", root)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("the video could not be opened")
            input.use { from ->
                part.outputStream().use { to ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        val n = from.read(buf)
                        if (n < 0) break
                        to.write(buf, 0, n)
                        done += n
                        if (size != null) onProgress((done.toFloat() / size).coerceAtMost(1f))
                    }
                }
            }
            return store(part, root)
        } finally {
            part.delete()
        }
    }

    private fun store(part: File, root: File): File {
        val meta = MediaMetadataRetriever()
        val at: LocalDateTime; val media: MediaInfo; val seconds: Double?
        try {
            meta.setDataSource(part.absolutePath)
            fun int(key: Int) = meta.extractMetadata(key)?.toIntOrNull()
            media = MediaInfo(
                width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: throw IOException("this file has no video"),
                height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: throw IOException("this file has no video"),
                rotationDegrees = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0,
            )
            seconds = int(MediaMetadataRetriever.METADATA_KEY_DURATION)?.let { it / 1000.0 }
            at = filmedAt(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), ZoneId.systemDefault()) ?: LocalDateTime.now()
        } finally {
            meta.release()
        }
        val dir = CaptureNaming.sessionDir(root, at).apply { mkdirs() }
        // The same video again: open the copy already here.
        val base = at.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        dir.listFiles()?.firstOrNull { it.extension == "mp4" && it.name.startsWith(base) && it.length() == part.length() }?.let { return it }

        val stem = CaptureNaming.stem(dir, at)
        val video = File(dir, "$stem.mp4")
        val sidecar = Sidecar(
            appVersion = com.motcap.BuildConfig.VERSION_NAME, kind = CaptureKind.VIDEO, mediaFile = video.name,
            drill = Drill.NONE, cameraView = CameraView.SIDE, gridMode = GridMode.OFF,
            startedAt = at.atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), durationS = seconds,
            device = DeviceInfo(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT),
            media = media, gravity = GravityBlock.of("none", emptyList()), imported = true,
        )
        CaptureNaming.sidecarFor(video).writeText(sidecar.toJson())
        if (!part.renameTo(video)) {
            CaptureNaming.sidecarFor(video).delete()
            throw IOException("the copy could not be saved")
        }
        FieldLog.i("import", "imported ${video.name}: %.1f MB, ${media.width}x${media.height}, $seconds s".format(video.length() / 1e6))
        return video
    }

    /** Local time from a video's own date (`20261221T212656.000Z`, UTC); null when missing or not a real one (1904, 1970). */
    fun filmedAt(date: String?, zone: ZoneId): LocalDateTime? = runCatching {
        LocalDateTime.parse(date!!.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
    }.getOrNull()?.takeIf { it.year >= 2000 }
        ?.let { OffsetDateTime.of(it, ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime() }
}
