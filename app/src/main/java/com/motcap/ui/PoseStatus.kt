package com.motcap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.motcap.pose.PoseWorker

/** One line about the pose job: progress while running, frames and speed when done. */
@Composable
fun PoseStatus(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val flow = remember { WorkManager.getInstance(context).getWorkInfosByTagFlow(PoseWorker.TAG) }
    val infos by flow.collectAsState(initial = emptyList())
    val info = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        ?: infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
        ?: infos.filter { it.state.isFinished }.maxByOrNull { it.outputData.getString(PoseWorker.KEY_STEM) ?: "" }
        ?: return
    val stem = info.progress.getString(PoseWorker.KEY_STEM) ?: info.outputData.getString(PoseWorker.KEY_STEM) ?: ""
    val (text, color) = when (info.state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Pose: waiting" to Color.LightGray
        WorkInfo.State.RUNNING -> {
            val p = info.progress.getFloat(PoseWorker.KEY_PROGRESS, 0f)
            "Pose $stem: %d%%".format((p * 100).toInt().coerceIn(0, 99)) to Color(0xFFFFD54F)
        }
        WorkInfo.State.SUCCEEDED -> {
            val d = info.outputData
            "Pose $stem: %d/%d frames with a pose, %.2f× real time".format(
                d.getInt(PoseWorker.KEY_WITH_POSE, 0), d.getInt(PoseWorker.KEY_FRAMES, 0),
                d.getDouble(PoseWorker.KEY_REALTIME, Double.NaN),
            ) to Color(0xFF7CFC9A)
        }
        WorkInfo.State.FAILED -> "Pose $stem failed: ${info.outputData.getString(PoseWorker.KEY_ERROR)}" to Color(0xFFFF8A80)
        WorkInfo.State.CANCELLED -> "Pose $stem cancelled" to Color.LightGray
    }
    Text(
        text, color = color, fontSize = 12.sp,
        modifier = modifier.fillMaxWidth().background(Color(0x66000000)).padding(horizontal = 12.dp, vertical = 4.dp),
    )
}
