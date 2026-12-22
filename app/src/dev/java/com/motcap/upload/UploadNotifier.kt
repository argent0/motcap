package com.motcap.upload

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.UUID

/**
 * One progress notification per send batch (the clips queued together by one Send press):
 * "Sending 5 of 18 · 18:35:06 45%", with a bar over the whole batch, then "Sent 18 clips".
 * Built from WorkManager's own state, so it stays right if the app restarts mid-batch.
 */
internal object UploadNotifier {
    private const val CHANNEL = "upload"
    const val BATCH_PREFIX = "upload-batch-"
    private val lastPost = HashMap<String, Long>()
    /** Outcomes jobs report as they return, before WorkManager records them; so the last of
     *  two jobs finishing together still sees the other as done. */
    private val outcomes = java.util.concurrent.ConcurrentHashMap<UUID, WorkInfo.State>()

    fun newBatchTag(): String = BATCH_PREFIX + System.currentTimeMillis()

    /**
     * Post or update the batch's notification. [self] is the calling job; [selfFinal] is its
     * outcome once it has one (WorkManager still reports it as running until it returns).
     */
    fun update(context: Context, batchTag: String, self: UUID, selfStem: String, selfProgress: Float, selfFinal: WorkInfo.State? = null) {
        val force = selfFinal != null
        if (selfFinal != null) outcomes[self] = selfFinal
        val now = SystemClock.elapsedRealtime()
        synchronized(lastPost) {
            if (!force && now - (lastPost[batchTag] ?: 0L) < 1000) return
            lastPost[batchTag] = now
        }
        val infos = runCatching { WorkManager.getInstance(context).getWorkInfosByTag(batchTag).get() }.getOrNull() ?: return
        var sent = 0; var failed = 0; var running = 0f; var cancelled = 0
        for (w in infos) {
            val state = if (w.state.isFinished) w.state else outcomes[w.id] ?: w.state
            when (state) {
                WorkInfo.State.SUCCEEDED -> sent++
                WorkInfo.State.FAILED -> failed++
                WorkInfo.State.CANCELLED -> cancelled++
                WorkInfo.State.RUNNING -> running += if (w.id == self) selfProgress else w.progress.getFloat(UploadWorker.KEY_PROGRESS, 0f)
                else -> {}
            }
        }
        val total = infos.size - cancelled
        if (total <= 0) return
        val finished = sent + failed >= total
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sending clips", NotificationManager.IMPORTANCE_LOW))
        }
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(if (finished) android.R.drawable.stat_sys_upload_done else android.R.drawable.stat_sys_upload)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (finished) {
            b.setContentTitle(if (failed == 0) "Sent ${plural(sent)} to the desktop" else "Sent $sent of ${plural(total)}; $failed failed")
                .setContentText(if (failed == 0) "Ready for analysis" else "Open the clip's Send dialog to see why")
                .setOngoing(false).setAutoCancel(true)
        } else {
            val pct = ((sent + running) / total * 100).toInt().coerceIn(0, 100)
            b.setContentTitle("Sending ${plural(total)} to the desktop")
                .setContentText("$sent of $total sent · ${clipTime(selfStem)} ${(selfProgress * 100).toInt()}%" +
                    if (failed > 0) " · $failed failed" else "")
                .setProgress(100, pct, false)
                .setOngoing(true)
        }
        runCatching { nm.notify(batchTag.hashCode(), b.build()) }  // no-op without notification permission
    }

    private fun plural(n: Int) = if (n == 1) "1 clip" else "$n clips"
    private fun clipTime(stem: String) =
        if (stem.length >= 15) "${stem.substring(9, 11)}:${stem.substring(11, 13)}:${stem.substring(13, 15)}" else stem
}
