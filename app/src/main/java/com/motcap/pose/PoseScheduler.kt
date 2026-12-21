package com.motcap.pose

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.motcap.diag.FieldLog
import java.io.File

/** Queues pose analysis for a finished recording (one job per clip). */
object PoseScheduler {
    fun enqueue(context: Context, video: File, sidecar: File) {
        val request = OneTimeWorkRequestBuilder<PoseWorker>()
            .setInputData(workDataOf(
                PoseWorker.KEY_VIDEO to video.absolutePath,
                PoseWorker.KEY_SIDECAR to sidecar.absolutePath,
            ))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(PoseWorker.TAG)
            .build()
        FieldLog.i("pose", "queued ${video.name}")
        WorkManager.getInstance(context)
            .enqueueUniqueWork("pose-${video.nameWithoutExtension}", ExistingWorkPolicy.KEEP, request)
    }
}
