package com.motcap.results

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One capture in the Clips list: a video (with its analysis files) or a photo. */
sealed class Capture {
    abstract val media: File
    val stem: String get() = media.nameWithoutExtension

    /** When it was taken: from the `yyyyMMdd_HHmmss` stem, else the session folder, else the file time. */
    val takenAt: LocalDateTime get() = Recordings.takenAt(media)

    class Video(val clip: Clip) : Capture() { override val media: File get() = clip.video }
    class Photo(override val media: File) : Capture()
}

/** One date header of the Clips list and the captures under it, newest first. */
data class Day(val date: LocalDate, val captures: List<Capture>)

/** Finds captures under `<root>/sessions` and groups them by day. Plain JVM: no Android calls. */
object Recordings {
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private val folder = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** Every video (`.mp4`) and photo (`.jpg`) under `<root>/sessions`, newest first. */
    fun list(root: File): List<Capture> =
        File(root, "sessions").walkTopDown()
            .filter { it.isFile }
            .mapNotNull { f ->
                when (f.extension.lowercase()) {
                    "mp4" -> Capture.Video(Clip(f))
                    "jpg", "jpeg" -> Capture.Photo(f)
                    else -> null
                }
            }
            .sortedWith(compareByDescending<Capture> { it.takenAt }.thenByDescending { it.stem })
            .toList()

    fun byDay(captures: List<Capture>): List<Day> =
        captures.groupBy { it.takenAt.toLocalDate() }
            .toSortedMap(compareByDescending { it })
            .map { (date, list) -> Day(date, list.sortedWith(compareByDescending<Capture> { it.takenAt }.thenByDescending { it.stem })) }

    fun takenAt(media: File): LocalDateTime {
        // 20261221_183643 or 20261221_183643_2 (two captures in the same second).
        runCatching { return LocalDateTime.parse(media.nameWithoutExtension.take(15), stamp) }
        runCatching { return LocalDate.parse(media.parentFile?.name ?: "", folder).atStartOfDay() }
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(media.lastModified()), java.time.ZoneId.systemDefault())
    }

    /** "Today", "Yesterday", else e.g. "Mon 21 Dec 2026". */
    fun dayLabel(date: LocalDate, today: LocalDate = LocalDate.now()): String = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH))
    }

    /** "3 videos · 1 photo" for a day header. */
    fun countLabel(captures: List<Capture>): String {
        val v = captures.count { it is Capture.Video }
        val p = captures.size - v
        return listOfNotNull(
            v.takeIf { it > 0 }?.let { "$it video${if (it == 1) "" else "s"}" },
            p.takeIf { it > 0 }?.let { "$it photo${if (it == 1) "" else "s"}" },
        ).joinToString(" · ")
    }
}
