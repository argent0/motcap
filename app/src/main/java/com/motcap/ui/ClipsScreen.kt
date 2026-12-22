package com.motcap.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motcap.analysis.ClipResult
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import com.motcap.results.ClipStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private class ClipRow(val clip: Clip, val title: String, val detail: String, val status: String, val statusColor: Color)

/** Recorded videos, newest first; tap one to open its results. */
@Composable
fun ClipsScreen(root: File, onOpen: (File) -> Unit, onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<ClipRow>?>(null) }
    var sendDay by remember { mutableStateOf(false) }
    var receiver by remember { mutableStateOf(false) }
    LaunchedEffect(root) {
        rows = withContext(Dispatchers.IO) { ClipStore.list(root).map(::row) }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Camera") }
            Text("Recordings", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            val context = androidx.compose.ui.platform.LocalContext.current
            var menu by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                androidx.compose.material3.IconButton(onClick = { menu = true }) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.MoreVert, "More", tint = Color.White)
                }
                androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (com.motcap.upload.SendFeature.AVAILABLE) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Send today's clips…") }, onClick = { menu = false; sendDay = true })
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Receiver…") }, onClick = { menu = false; receiver = true })
                    }
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Share logs") }, onClick = { menu = false; shareLogs(context) })
                }
            }
        }
        if (receiver) com.motcap.upload.SendFeature.SettingsDialog { receiver = false }
        if (sendDay) {
            // Today's clips (session folder = today's date).
            val today = java.time.LocalDate.now().toString()
            val todays = rows.orEmpty().map { it.clip }.filter { it.video.parentFile?.name == today }
            com.motcap.upload.SendFeature.ManyDialog(today, todays) { sendDay = false }
        }
        val list = rows
        when {
            list == null -> Text("Loading…", color = Color.LightGray, modifier = Modifier.padding(16.dp))
            list.isEmpty() -> Text("No recordings yet.", color = Color.LightGray, modifier = Modifier.padding(16.dp))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.clip.video.absolutePath }) { r ->
                    Column(Modifier.fillMaxWidth().clickable { onOpen(r.clip.video) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(r.title, color = Color.White, fontSize = 16.sp)
                            Text(r.status, color = r.statusColor, fontSize = 14.sp)
                        }
                        Text(r.detail, color = Color.Gray, fontSize = 13.sp)
                    }
                    HorizontalDivider(color = Color(0xFF222222))
                }
            }
        }
    }
}

/** Sends the diagnostic logs (newest 7 days) through the share sheet. */
private fun shareLogs(context: android.content.Context) {
    try {
        FieldLog.i("share", "sharing logs")
        val files = FieldLog.logDir?.listFiles()?.filter { it.name.endsWith(".log") }?.sortedDescending()?.take(7).orEmpty()
        if (files.isEmpty()) {
            android.widget.Toast.makeText(context, "No logs yet", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val uris = ArrayList(files.map { androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", it) })
        val send = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris)
            clipData = android.content.ClipData.newRawUri(files[0].name, uris[0]).also { cd ->
                uris.drop(1).forEach { cd.addItem(android.content.ClipData.Item(it)) }
            }
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(send, "Share motcap logs"))
    } catch (e: Exception) {
        FieldLog.e("share", "share logs failed", e)
        android.widget.Toast.makeText(context, "Share failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
    }
}

private fun row(clip: Clip): ClipRow {
    val sc = clip.sidecar
    val stem = clip.stem
    // 20261221_100837 → 2026-12-21 10:08:37
    val title = if (stem.length >= 15) "${stem.substring(0, 4)}-${stem.substring(4, 6)}-${stem.substring(6, 8)} " +
        "${stem.substring(9, 11)}:${stem.substring(11, 13)}:${stem.substring(13, 15)}" else stem
    val detail = listOfNotNull(
        ClipStore.drillLabel(sc), sc?.cameraView?.label, sc?.lens?.let { "${it.label.lowercase()} camera" },
        sc?.durationS?.let { "%.1f s".format(it) },
        if (com.motcap.upload.SendFeature.isSent(clip)) "sent" else null,
    ).joinToString(" · ")
    val res: ClipResult? = if (clip.resultsFile.exists()) runCatching { ClipResult.fromJson(clip.resultsFile.readText()) }.getOrNull() else null
    val (status, color) = when {
        sc?.drill == com.motcap.capture.Drill.NEW_EXERCISE ->
            (if (com.motcap.upload.SendFeature.isSent(clip)) "Sent for a first look" else "New · not sent") to Color(0xFF90CAF9)
        sc?.drill == com.motcap.capture.Drill.NONE -> "Video only" to Color.Gray
        res?.ring != null && res.note == null -> "${res.ring!!.nCircles} circles" to Color(0xFF7CFC9A)
        res?.form != null && res.note == null ->
            (if (res.form!!.cues.isEmpty()) "${res.nWorking} reps · form ok" else "${res.nWorking} reps · ${res.form!!.cues.size} to fix") to
                (if (res.form!!.cues.isEmpty()) Color(0xFF7CFC9A) else Color(0xFFFFB74D))
        res != null && res.recipe != null && res.note == null -> "${res.nWorking} reps" to Color(0xFF7CFC9A)
        res != null -> "Pose" to Color(0xFF90CAF9)
        clip.poseFile.exists() -> "Pose" to Color(0xFF90CAF9)
        else -> "Not analysed" to Color.Gray
    }
    return ClipRow(clip, title, detail, status, color)
}
