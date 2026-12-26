package com.motcap.upload

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Sends a clip (video, sidecar, pose and results) to the motcap receiver on the desktop
 * (`tools/motcap_receiver.py`), reached on the home Wi-Fi or over Tailscale. One WorkManager
 * job per clip; it waits for a network (Wi-Fi only, when mobile data is switched off) and
 * retries with backoff. A `<stem>.sent.json` marker records a finished send.
 *
 * Every request carries this phone's key (made once, kept in the app's preferences); the
 * receiver accepts only paired keys. New exercise clips go to the receiver's inbox.
 */
object ClipUpload {
    private const val PREFS = "upload"
    private const val KEY_SERVER = "server"
    private const val DEFAULT_PORT = 8765
    private const val KEY_PHONE_KEY = "phone_key"
    private const val KEY_ON_MOBILE = "new_on_mobile"  // once for New exercise clips only; name kept so the choice is too

    /** This phone's receiver key: 32 random bytes as hex, made on first use. */
    fun phoneKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_PHONE_KEY, null)?.let { return it }
        val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val key = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_PHONE_KEY, key).commit()
        return key
    }

    /** Label sent with the key, so the receiver log says which phone: the model, e.g. SM-A536E. */
    fun phoneLabel(): String = android.os.Build.MODEL.filter { it.isLetterOrDigit() || it in " ._-" }.take(40).ifEmpty { "phone" }

    /**
     * When Send is tapped on a clip, mobile data may carry it (Tailscale from the
     * park). On by default. Nothing is ever sent without a tap.
     */
    fun sendOnMobile(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON_MOBILE, true)

    fun setSendOnMobile(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON_MOBILE, value).apply()
    }

    /** The network a send waits for: any when mobile data is allowed, else an unmetered one (Wi-Fi). */
    internal fun networkFor(onMobile: Boolean): NetworkType =
        if (onMobile) NetworkType.CONNECTED else NetworkType.UNMETERED

    fun authorize(c: HttpURLConnection, context: Context) {
        c.setRequestProperty("X-Motcap-Key", phoneKey(context))
        c.setRequestProperty("X-Motcap-Phone", phoneLabel())
    }

    /** The address typed in Clips › Receiver; "" until one is set (none is built in). */
    fun server(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SERVER, null)?.trim().orEmpty()

    fun setServer(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SERVER, value.trim()).apply()
    }

    /** `192.168.1.20`, `homeserver`, `host:8765` or `http://…` → base URL; null if it doesn't parse. */
    fun baseUrl(server: String): String? {
        val s = server.trim().removeSuffix("/")
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        if ("://" in s && !s.startsWith("http://") && !s.startsWith("https://")) return null
        val withScheme = if ("://" in s) s else "http://$s"
        return runCatching {
            val u = URL(withScheme)
            if (u.host.isNullOrEmpty()) return null
            val port = if (u.port == -1 && u.protocol == "http") DEFAULT_PORT else u.port
            if (port == -1) "${u.protocol}://${u.host}" else "${u.protocol}://${u.host}:$port"
        }.getOrNull()
    }

    /** Files sent for [clip], in order; the sidecar goes last so a complete set ends with it. */
    fun filesFor(clip: Clip): List<File> =
        listOf(clip.poseFile, clip.resultsFile, clip.video, clip.sidecarFile).filter { it.exists() }

    fun sentFile(clip: Clip): File = File(clip.video.parentFile, "${clip.stem}.sent.json")

    fun sentInfo(clip: Clip): Sent? = sentFile(clip).takeIf { it.exists() }
        ?.let { runCatching { json.decodeFromString(Sent.serializer(), it.readText()) }.getOrNull() }

    private fun workName(clip: Clip) = "upload-${clip.stem}"

    /** New exercise clips go to the receiver's inbox for a first look. */
    fun isNewExercise(clip: Clip): Boolean = clip.sidecar?.drill == com.motcap.capture.Drill.NEW_EXERCISE

    /** Queue one clip; clips queued with the same [batchTag] share one progress notification. */
    fun enqueue(context: Context, clip: Clip, server: String, batchTag: String = UploadNotifier.newBatchTag()) {
        val base = baseUrl(server) ?: throw IllegalArgumentException("not a server address: $server")
        val inbox = isNewExercise(clip)
        val network = networkFor(sendOnMobile(context))
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.KEY_VIDEO to clip.video.absolutePath, UploadWorker.KEY_BASE to base,
                UploadWorker.KEY_INBOX to inbox))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(UploadWorker.TAG)
            .addTag(batchTag)
            .build()
        FieldLog.i("upload", "queued ${clip.video.name} → $base${if (inbox) " (inbox, $network)" else " ($network)"}")
        WorkManager.getInstance(context).enqueueUniqueWork(workName(clip), ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context, clip: Clip) {
        FieldLog.i("upload", "cancelled ${clip.video.name}")
        WorkManager.getInstance(context).cancelUniqueWork(workName(clip))
    }

    /** The clip's current send job, or null when none was queued in this install. */
    fun work(context: Context, clip: Clip): Flow<WorkInfo?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workName(clip)).map { it.lastOrNull() }

    /** `GET /ping` with this phone's key: null if the receiver answered and knows the phone, else what is wrong. Blocking. */
    fun ping(context: Context, base: String): String? = try {
        val c = URL("$base/ping").openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        authorize(c, context)
        try {
            val body = c.inputStream.bufferedReader().readText()
            when {
                c.responseCode != 200 || "motcap-receiver" !in body -> "unexpected answer (HTTP ${c.responseCode})"
                pairedIn(body) == false -> NOT_PAIRED
                else -> null
            }
        } finally { c.disconnect() }
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    }

    const val NOT_PAIRED = "this phone is not paired: start the receiver with --pair NAME, then Check again"

    /** The ping's `paired` field: true, false, or null (an older receiver without keys). */
    internal fun pairedIn(body: String): Boolean? = runCatching {
        val v = json.parseToJsonElement(body).jsonObject["paired"]
        if (v == null || v is kotlinx.serialization.json.JsonNull) null else v.jsonPrimitive.boolean
    }.getOrNull()

    @Serializable
    data class RecipeEntry(val id: String, val name: String = id, val rev: Int = 1, val sha256: String)

    @Serializable
    data class RecipeList(val recipes: List<RecipeEntry>)

    /**
     * Fetch the receiver's form recipes into [com.motcap.results.RecipeStore]: only new or
     * changed ones, each validated before it replaces the old. Returns a one-line summary. Blocking.
     */
    fun syncRecipes(context: Context, base: String): String {
        fun get(path: String): String {
            val c = URL("$base$path").openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 15000
            authorize(c, context)
            try {
                if (c.responseCode == 401) throw IOException(NOT_PAIRED)
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} for $path")
                return c.inputStream.bufferedReader().readText()
            } finally { c.disconnect() }
        }
        val list = json.decodeFromString(RecipeList.serializer(), get("/recipes")).recipes
        var added = 0; var updated = 0; val failed = ArrayList<String>()
        for (e in list) {
            val have = com.motcap.results.RecipeStore.sha256(e.id)
            if (have == e.sha256) continue
            try {
                com.motcap.results.RecipeStore.save(get("/recipes/${e.id}.form.json"))
                if (have == null) added++ else updated++
            } catch (ex: Exception) {
                FieldLog.w("recipes", "${e.id}: ${ex.message}")
                failed += e.id
            }
        }
        val msg = "${list.size} on the receiver: $added new, $updated updated" +
            if (failed.isEmpty()) "" else ", ${failed.size} refused (${failed.joinToString()})"
        FieldLog.i("recipes", "sync from $base: $msg")
        return msg
    }

    internal val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Serializable
    data class Sent(val server: String, val at: String, val files: List<String>, val bytes: Long)
}

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val video = File(inputData.getString(KEY_VIDEO) ?: return@withContext Result.failure())
        val base = inputData.getString(KEY_BASE) ?: return@withContext Result.failure()
        val inbox = inputData.getBoolean(KEY_INBOX, false)
        val clip = Clip(video)
        if (!video.exists()) {
            FieldLog.e("upload", "video missing: ${video.name}")
            return@withContext Result.failure(workDataOf(KEY_ERROR to "video missing"))  // before any notification
        }
        // Session folder name, e.g. sessions/2026-12-21/20261221_100909.mp4 → 2026-12-21.
        val date = video.parentFile?.name?.takeIf { DATE.matches(it) }
            ?: clip.stem.let { "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}" }
        val files = ClipUpload.filesFor(clip)
        val total = files.sumOf { it.length() }.coerceAtLeast(1)
        FieldLog.i("upload", "start ${video.name} → $base (attempt ${runAttemptCount + 1}, ${files.size} files, %.1f MB)".format(total / 1e6))
        val t0 = System.nanoTime()
        var done = 0L
        val batch = tags.firstOrNull { it.startsWith(UploadNotifier.BATCH_PREFIX) }
        fun notify(progress: Float, final: WorkInfo.State? = null) {
            if (batch != null) UploadNotifier.update(applicationContext, batch, id, clip.stem, progress, final)
        }
        fun failed(msg: String?): Result {
            notify(0f, WorkInfo.State.FAILED)
            return Result.failure(workDataOf(KEY_ERROR to msg))
        }
        notify(0f)
        try {
            for (f in files) {
                val path = if (inbox) "inbox/${clip.stem}" else "clips/$date"
                put(base, path, f) { sent ->
                    val p = (done + sent).toFloat() / total
                    setProgressAsync(workDataOf(KEY_PROGRESS to p))
                    notify(p)
                }
                done += f.length()
            }
        } catch (e: HttpError) {
            FieldLog.e("upload", "${video.name}: ${e.message}")
            // Server errors may pass; a refused request (bad path, checksum, unknown key) won't.
            return@withContext if (e.code >= 500 && runAttemptCount < MAX_ATTEMPTS) Result.retry()
            else failed(if (e.code == 401) ClipUpload.NOT_PAIRED else e.message)
        } catch (e: IOException) {
            FieldLog.w("upload", "${video.name}: ${e.javaClass.simpleName}: ${e.message} (attempt ${runAttemptCount + 1})")
            return@withContext if (runAttemptCount < MAX_ATTEMPTS) Result.retry()
            else failed("${e.javaClass.simpleName}: ${e.message}")
        }
        val secs = (System.nanoTime() - t0) / 1e9
        val sent = ClipUpload.Sent(base, Instant.now().toString(), files.map { it.name }, total)
        ClipUpload.sentFile(clip).writeText(ClipUpload.json.encodeToString(ClipUpload.Sent.serializer(), sent))
        FieldLog.i("upload", "done ${video.name}: %.1f MB in %.1f s".format(total / 1e6, secs))
        notify(1f, WorkInfo.State.SUCCEEDED)
        Result.success()
    }

    private class HttpError(val code: Int, message: String) : IOException(message)

    private fun put(base: String, path: String, file: File, onBytes: (Long) -> Unit) {
        val sha = sha256(file)
        val c = URL("$base/$path/${file.name}").openConnection() as HttpURLConnection
        try {
            ClipUpload.authorize(c, applicationContext)
            c.requestMethod = "PUT"
            c.doOutput = true
            c.connectTimeout = 10_000
            c.readTimeout = 120_000  // the receiver re-reads an existing file to compare
            c.setFixedLengthStreamingMode(file.length())
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setRequestProperty("X-Content-SHA256", sha)
            c.outputStream.use { out ->
                file.inputStream().use { input ->
                    val buf = ByteArray(1 shl 16)
                    var sent = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        if (sent - lastReport > 1 shl 20) { onBytes(sent); lastReport = sent }
                    }
                    onBytes(sent)
                }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val msg = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty().take(200)
                throw HttpError(code, "${file.name}: HTTP $code $msg".trim())
            }
            c.inputStream.close()
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val TAG = "upload"
        const val KEY_VIDEO = "video"
        const val KEY_BASE = "base"
        const val KEY_INBOX = "inbox"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"
        private const val MAX_ATTEMPTS = 5
        private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    }
}
