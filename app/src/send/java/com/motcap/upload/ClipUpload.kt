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
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Sends a clip (video, sidecar, pose and results) to the motcap receiver on the desktop
 * (`tools/motcap_receiver.py`) for further analysis. One WorkManager job per clip; it waits
 * for Wi-Fi and retries with backoff. A `<stem>.sent.json` marker records a finished send.
 */
object ClipUpload {
    private const val PREFS = "upload"
    private const val KEY_SERVER = "server"
    private const val DEFAULT_PORT = 8765

    fun server(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SERVER, "") ?: ""

    fun setServer(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SERVER, value.trim()).apply()
    }

    /** `192.168.1.20`, `192.168.1.20:8765` or `http://…` → base URL; null if it doesn't parse. */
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

    /** Queue one clip; clips queued with the same [batchTag] share one progress notification. */
    fun enqueue(context: Context, clip: Clip, server: String, batchTag: String = UploadNotifier.newBatchTag()) {
        val base = baseUrl(server) ?: throw IllegalArgumentException("not a server address: $server")
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.KEY_VIDEO to clip.video.absolutePath, UploadWorker.KEY_BASE to base))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(UploadWorker.TAG)
            .addTag(batchTag)
            .build()
        FieldLog.i("upload", "queued ${clip.video.name} → $base")
        WorkManager.getInstance(context).enqueueUniqueWork(workName(clip), ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context, clip: Clip) {
        FieldLog.i("upload", "cancelled ${clip.video.name}")
        WorkManager.getInstance(context).cancelUniqueWork(workName(clip))
    }

    /** The clip's current send job, or null when none was queued in this install. */
    fun work(context: Context, clip: Clip): Flow<WorkInfo?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workName(clip)).map { it.lastOrNull() }

    /** `GET /ping`: null if the receiver answered, else what went wrong. Blocking. */
    fun ping(base: String): String? = try {
        val c = URL("$base/ping").openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 4000
        try {
            val body = c.inputStream.bufferedReader().readText()
            if (c.responseCode == 200 && "motcap-receiver" in body) null else "unexpected answer (HTTP ${c.responseCode})"
        } finally { c.disconnect() }
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    }

    internal val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Serializable
    data class Sent(val server: String, val at: String, val files: List<String>, val bytes: Long)
}

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val video = File(inputData.getString(KEY_VIDEO) ?: return@withContext Result.failure())
        val base = inputData.getString(KEY_BASE) ?: return@withContext Result.failure()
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
                put(base, date, f) { sent ->
                    val p = (done + sent).toFloat() / total
                    setProgressAsync(workDataOf(KEY_PROGRESS to p))
                    notify(p)
                }
                done += f.length()
            }
        } catch (e: HttpError) {
            FieldLog.e("upload", "${video.name}: ${e.message}")
            // Server errors may pass; a refused request (bad path, checksum) won't.
            return@withContext if (e.code >= 500 && runAttemptCount < MAX_ATTEMPTS) Result.retry()
            else failed(e.message)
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

    private fun put(base: String, date: String, file: File, onBytes: (Long) -> Unit) {
        val sha = sha256(file)
        val c = URL("$base/clips/$date/${file.name}").openConnection() as HttpURLConnection
        try {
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
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"
        private const val MAX_ATTEMPTS = 5
        private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    }
}
