package com.motcap.upload

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A clip's analysis from the receiver (`motcap.overlay.v1`, made by tools/clip_overlay.py): the path of
 * the shoulders and hips in each part of a rep, and how far it is from a straight line. Points are
 * [seconds, x, y] in upright video pixels. Kept beside the clip as `<stem>.overlay.json`.
 */
@Serializable
data class ClipOverlay(val schema: String, val clip: String, val width: Int, val height: Int, val legs: List<Leg>) {
    @Serializable
    data class Leg(val rep: Int, val dir: String, val t0: Double, val t1: Double, val shoulders: Track, val hips: Track) {
        val up: Boolean get() = dir == "up"
        val label: String get() = "Rep $rep $dir"
    }

    @Serializable
    data class Track(
        /** Between the path and the line, in hundredths of the torso length squared. */
        @SerialName("area_pct_torso2") val area: Double,
        @SerialName("mean_off_pct") val meanOff: Double,
        /** Furthest from the line, % of torso length; plus is to the right in the picture. */
        @SerialName("max_off_pct") val maxOff: Double,
        val path: List<List<Double>>,
    ) {
        /** The path's point nearest in time to [t], while the leg lasts. */
        fun at(t: Double): List<Double>? =
            if (path.isEmpty() || t < path.first()[0] || t > path.last()[0]) null else path.minBy { kotlin.math.abs(it[0] - t) }
    }

    /** The rep to draw at [t]: the last one begun, or the first before any has. */
    fun repAt(t: Double): Int = (legs.lastOrNull { it.t0 <= t } ?: legs.first()).rep

    companion object {
        const val SCHEMA = "motcap.overlay.v1"
        const val MAX_BYTES = 2_000_000
        const val NONE_YET = "No results for this clip yet"

        fun file(video: File): File = File(video.parentFile, "${video.nameWithoutExtension}.overlay.json")

        /** Parse and check it; throws IOException when it is not a usable overlay of clip [stem]. */
        fun parse(text: String, stem: String): ClipOverlay {
            val o = try {
                ClipUpload.json.decodeFromString(serializer(), text)
            } catch (e: IllegalArgumentException) {
                throw IOException("The results can't be read", e)
            }
            if (o.schema != SCHEMA) throw IOException("The results need a newer motcap (${o.schema})")
            if (o.clip != stem) throw IOException("The results are for another clip (${o.clip})")
            val ok = o.width > 0 && o.height > 0 && o.legs.isNotEmpty() && o.legs.zipWithNext().all { (a, b) -> a.t0 <= b.t0 } &&
                o.legs.all { l -> l.t1 > l.t0 && listOf(l.shoulders, l.hips).all { p -> p.path.size >= 2 && p.path.all { it.size == 3 } } }
            if (!ok) throw IOException("The results are incomplete")
            return o
        }

        /** The copy kept beside the clip, or null. */
        fun load(video: File): ClipOverlay? = file(video).takeIf { it.exists() }
            ?.let { runCatching { parse(it.readText(), video.nameWithoutExtension) }.getOrNull() }

        /**
         * `GET /results/<stem>/overlay.json`, checked before it replaces the copy beside the clip.
         * [authorize] puts this phone's key on the request. Blocking; IOException says what is wrong.
         */
        fun fetch(base: String, video: File, authorize: (HttpURLConnection) -> Unit): ClipOverlay {
            val stem = video.nameWithoutExtension
            val c = URL("$base/results/$stem/overlay.json").openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 15000
            authorize(c)
            val text = try {
                when (c.responseCode) {
                    200 -> {
                        val bytes = java.io.ByteArrayOutputStream()
                        c.inputStream.use { input ->
                            val buf = ByteArray(1 shl 14)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                bytes.write(buf, 0, n)
                                if (bytes.size() > MAX_BYTES) throw IOException("The results file is too large")
                            }
                        }
                        bytes.toString("UTF-8")
                    }
                    401 -> throw IOException(ClipUpload.NOT_PAIRED)
                    404 -> throw IOException(NONE_YET)
                    else -> throw IOException("The receiver answered HTTP ${c.responseCode}")
                }
            } finally { c.disconnect() }
            val o = parse(text, stem)
            val dest = file(video)
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(dest)) throw IOException("Could not save the results")
            return o
        }
    }
}
