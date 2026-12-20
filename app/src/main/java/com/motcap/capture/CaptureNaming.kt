package com.motcap.capture

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Where captures go: `<root>/sessions/<yyyy-MM-dd>/<yyyyMMdd_HHmmss>.<ext>` with the sidecar
 * beside it. The stem matches the phone-camera names in the desktop pipeline folder (e.g. 20261125_164152).
 */
object CaptureNaming {
    private val day = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    fun sessionDir(root: File, now: LocalDateTime): File = File(File(root, "sessions"), day.format(now))

    /** First free stem for [now]; adds `_2`, `_3`… if two captures land in the same second. */
    fun stem(dir: File, now: LocalDateTime): String {
        val base = stamp.format(now)
        var candidate = base
        var n = 2
        while (dir.listFiles()?.any { it.nameWithoutExtension == candidate } == true) {
            candidate = "${base}_$n"; n++
        }
        return candidate
    }

    fun sidecarFor(media: File): File = File(media.parentFile, media.nameWithoutExtension + ".json")
}
