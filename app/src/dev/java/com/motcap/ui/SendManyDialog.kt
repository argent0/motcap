package com.motcap.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkInfo
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import com.motcap.upload.ClipUpload
import com.motcap.upload.UploadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Send several clips at once (the Recordings screen's Send button): one day's clips with
 * tick boxes, unsent ones ticked. Each ticked clip gets its own background send job.
 */
@Composable
fun SendManyDialog(day: String, clips: List<Clip>, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(ClipUpload.server(context)) }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var queued by remember { mutableStateOf(0) }
    // Oldest first, like a session's timeline.
    val ordered = remember(clips) { clips.sortedBy { it.stem } }
    val sentAtOpen = remember(clips) { ordered.filter { ClipUpload.sentFile(it).exists() }.map { it.stem }.toSet() }
    val picked = remember(clips) { mutableStateListOf<String>().apply { addAll(ordered.map { it.stem } - sentAtOpen) } }
    val pickedClips = ordered.filter { it.stem in picked }
    val mb = pickedClips.sumOf { c -> ClipUpload.filesFor(c).sumOf { it.length() } } / 1e6

    fun queueAll() {
        ClipUpload.setServer(context, server)
        val batch = com.motcap.upload.UploadNotifier.newBatchTag()
        pickedClips.forEach { ClipUpload.enqueue(context, it, server, batch) }
        FieldLog.i("upload", "send many: queued ${pickedClips.size} clips of $day (%.0f MB)".format(mb))
        queued = pickedClips.size
        problem = null
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Send $day") },
        text = {
            Column {
                OutlinedTextField(
                    value = server,
                    onValueChange = { server = it; problem = null },
                    label = { Text("Receiver address, e.g. 192.168.1.20:8765") },
                    singleLine = true,
                    enabled = !checking,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${picked.size} of ${ordered.size} · %.0f MB".format(mb), modifier = Modifier.weight(1f))
                    TextButton(onClick = { picked.clear(); picked.addAll(ordered.map { it.stem }) }) { Text("All") }
                    TextButton(onClick = { picked.clear() }) { Text("None") }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(ordered, key = { it.stem }) { clip ->
                        val on = clip.stem in picked
                        Row(
                            Modifier.fillMaxWidth().clickable { if (on) picked.remove(clip.stem) else picked.add(clip.stem) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = on, onCheckedChange = { if (it) picked.add(clip.stem) else picked.remove(clip.stem) })
                            Column(Modifier.weight(1f)) {
                                Text(clipTime(clip.stem) + (clip.sidecar?.drill?.label?.let { " · $it" } ?: ""), fontSize = 14.sp)
                                RowStatus(clip, clip.stem in sentAtOpen)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                when {
                    checking -> Text("Checking the receiver…", color = Color.Gray)
                    problem != null -> Text(problem!!, color = Color(0xFFD32F2F))
                    queued > 0 -> Text("Queued $queued clips. They send in the background${if (ClipUpload.sendOnMobile(context)) ", also on mobile data" else " on Wi-Fi"}; you can close this.", color = Color(0xFF2E7D32))
                }
            }
        },
        confirmButton = {
            val ok = pickedClips.isNotEmpty() && ClipUpload.baseUrl(server) != null && !checking && queued == 0
            if (problem != null) TextButton(enabled = ok, onClick = { queueAll() }) { Text("Queue anyway") }
            else TextButton(
                enabled = ok,
                onClick = {
                    val base = ClipUpload.baseUrl(server) ?: return@TextButton
                    checking = true
                    scope.launch {
                        val err = withContext(Dispatchers.IO) { ClipUpload.ping(context, base) }
                        checking = false
                        if (err == null) queueAll() else {
                            FieldLog.w("upload", "receiver $base not reachable: $err")
                            problem = "Receiver not reachable: $err"
                        }
                    }
                },
            ) { Text("Send ${pickedClips.size}") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun RowStatus(clip: Clip, sentBefore: Boolean) {
    val context = LocalContext.current
    val work by remember(clip) { ClipUpload.work(context, clip) }.collectAsState(initial = null)
    val w = work
    val (line, color) = when (w?.state) {
        WorkInfo.State.RUNNING -> "sending ${(w.progress.getFloat(UploadWorker.KEY_PROGRESS, 0f) * 100).toInt()}%" to Color.Gray
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> (if (w.runAttemptCount > 0) "retrying" else "queued") to Color.Gray
        WorkInfo.State.FAILED -> "failed: ${w.outputData.getString(UploadWorker.KEY_ERROR) ?: "unknown"}" to Color(0xFFD32F2F)
        WorkInfo.State.SUCCEEDED -> "sent" to Color(0xFF2E7D32)
        else -> (if (sentBefore) "sent before" else "not sent") to Color.Gray
    }
    Text(line, color = color, fontSize = 12.sp)
}

/** 20261221_183643 → 18:36:43 */
private fun clipTime(stem: String) =
    if (stem.length >= 15) "${stem.substring(9, 11)}:${stem.substring(11, 13)}:${stem.substring(13, 15)}" else stem
