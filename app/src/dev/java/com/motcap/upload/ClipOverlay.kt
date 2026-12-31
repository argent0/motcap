package com.motcap.upload

import com.motcap.analysis.ClipPath
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A clip's path measured elsewhere ([ClipPath], made by tools/clip_overlay.py), fetched from the
 * receiver and kept beside the clip as `<stem>.overlay.json`.
 */
object ClipOverlay {
    const val MAX_BYTES = 2_000_000
    const val NONE_YET = "No results for this clip yet"

    fun file(video: File): File = File(video.parentFile, "${video.nameWithoutExtension}.overlay.json")

    /** Parse and check it; throws IOException when it is not a usable overlay of clip [stem]. */
    fun parse(text: String, stem: String): ClipPath {
        val o = try {
            ClipUpload.json.decodeFromString(ClipPath.serializer(), text)
        } catch (e: IllegalArgumentException) {
            throw IOException("The results can't be read", e)
        }
        if (o.schema != ClipPath.SCHEMA) throw IOException("The results need a newer Form Check (${o.schema})")
        if (o.clip != stem) throw IOException("The results are for another clip (${o.clip})")
        val ok = o.width > 0 && o.height > 0 && o.legs.isNotEmpty() && o.legs.zipWithNext().all { (a, b) -> a.t0 <= b.t0 } &&
            o.legs.all { l -> l.t1 > l.t0 && listOf(l.shoulders, l.hips).all { p -> p.path.size >= 2 && p.path.all { it.size == 3 } } }
        if (!ok) throw IOException("The results are incomplete")
        return o
    }

    /** The copy kept beside the clip, or null. */
    fun load(video: File): ClipPath? = file(video).takeIf { it.exists() }
        ?.let { runCatching { parse(it.readText(), video.nameWithoutExtension) }.getOrNull() }

    /**
     * `GET /results/<stem>/overlay.json`, checked before it replaces the copy beside the clip.
     * [authorize] puts this phone's key on the request. Blocking; IOException says what is wrong.
     */
    fun fetch(base: String, video: File, authorize: (HttpURLConnection) -> Unit): ClipPath {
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
