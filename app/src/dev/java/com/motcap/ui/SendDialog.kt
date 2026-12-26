package com.motcap.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import com.motcap.upload.ClipUpload
import com.motcap.upload.UploadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Send a clip to the desktop receiver for further analysis: the receiver's address (kept
 * between uses), a reachability check, then a background job that waits for a network
 * (Wi-Fi only, when mobile data is switched off in Clips › Receiver).
 */
@Composable
fun SendDialog(clip: Clip, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(ClipUpload.server(context)) }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val work by remember(clip) { ClipUpload.work(context, clip) }.collectAsState(initial = null)
    val sent = remember(clip, work?.state) { ClipUpload.sentInfo(clip) }
    val onMobile = remember { ClipUpload.sendOnMobile(context) }
    val mb = remember(clip) { ClipUpload.filesFor(clip).sumOf { it.length() } / 1e6 }
    val running = work?.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)

    fun queue() {
        ClipUpload.setServer(context, server)
        ClipUpload.enqueue(context, clip, server)
        problem = null
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Send for analysis") },
        text = {
            Column {
                Text("Sends the video, its sidecar and the pose to the motcap receiver on your desktop " +
                    "(tools/motcap_receiver.py): %.0f MB. ".format(mb) +
                    if (onMobile) "May use mobile data." else "Waits for Wi-Fi.")
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = server,
                    onValueChange = { server = it; problem = null },
                    label = { Text("Receiver address, e.g. 192.168.1.20:8765") },
                    singleLine = true,
                    enabled = !running && !checking,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Spacer(Modifier.height(8.dp))
                val w = work
                val (line, color) = when {
                    checking -> "Checking the receiver…" to Color.Gray
                    problem != null -> problem!! to Color(0xFFD32F2F)
                    w?.state == WorkInfo.State.RUNNING ->
                        "Sending… ${(w.progress.getFloat(UploadWorker.KEY_PROGRESS, 0f) * 100).toInt()}%" to Color.Gray
                    w?.state == WorkInfo.State.ENQUEUED && w.runAttemptCount > 0 -> "Couldn't reach the receiver; will retry" to Color(0xFFF57C00)
                    w?.state == WorkInfo.State.ENQUEUED -> (if (onMobile) "Queued; waiting for a network" else "Queued; waiting for Wi-Fi") to Color.Gray
                    w?.state == WorkInfo.State.FAILED -> "Failed: ${w.outputData.getString(UploadWorker.KEY_ERROR) ?: "unknown"}" to Color(0xFFD32F2F)
                    sent != null -> "Sent ${sent.at.take(16).replace('T', ' ')} UTC to ${sent.server}" to Color(0xFF2E7D32)
                    else -> "Not sent yet" to Color.Gray
                }
                Text(line, color = color)
            }
        },
        confirmButton = {
            when {
                running -> TextButton(onClick = { ClipUpload.cancel(context, clip) }) { Text("Stop sending") }
                problem != null && ClipUpload.baseUrl(server) != null ->
                    TextButton(onClick = { queue() }) { Text("Queue anyway") }
                else -> TextButton(
                    enabled = !checking && ClipUpload.baseUrl(server) != null,
                    onClick = {
                        val base = ClipUpload.baseUrl(server) ?: return@TextButton
                        checking = true
                        scope.launch {
                            val err = withContext(Dispatchers.IO) { ClipUpload.ping(context, base) }
                            checking = false
                            if (err == null) queue() else {
                                FieldLog.w("upload", "receiver $base not reachable: $err")
                                problem = "Receiver not reachable: $err"
                            }
                        }
                    },
                ) { Text(if (sent != null) "Send again" else "Send") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
