package com.motcap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import com.motcap.capture.CaptureNaming
import com.motcap.capture.Sidecar
import com.motcap.results.Capture
import com.motcap.results.Day
import com.motcap.results.Recordings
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

private class Entry(
    val capture: Capture, val time: String, val title: String, val detail: String, val status: String, val statusColor: Color,
)

private class DayRows(val day: Day, val label: String, val count: String, val rows: List<Entry>)

/** Videos and photos by day, newest first, each with a thumbnail. Tap a video to play it, a photo to see it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipsScreen(
    root: File, onOpen: (File) -> Unit, onBack: () -> Unit,
    /** Bumped when clips were added while the list is showing. */
    version: Int = 0,
    onImport: () -> Unit = {},
) {
    var days by remember { mutableStateOf<List<DayRows>?>(null) }
    var sendDay by remember { mutableStateOf(false) }
    var receiver by remember { mutableStateOf(false) }
    LaunchedEffect(root, version) {
        days = withContext(Dispatchers.IO) {
            Recordings.byDay(Recordings.list(root)).map { d ->
                DayRows(d, Recordings.dayLabel(d.date), Recordings.countLabel(d.captures), d.captures.map(::row))
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Camera") }
            Text("Recordings", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            val context = androidx.compose.ui.platform.LocalContext.current
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More", tint = Color.White) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Import videos…") }, onClick = { menu = false; onImport() })
                    if (com.motcap.upload.SendFeature.AVAILABLE) {
                        DropdownMenuItem(text = { Text("Send today's clips…") }, onClick = { menu = false; sendDay = true })
                        DropdownMenuItem(text = { Text("Receiver…") }, onClick = { menu = false; receiver = true })
                    }
                    DropdownMenuItem(text = { Text("Share logs") }, onClick = { menu = false; shareLogs(context) })
                }
            }
        }
        if (receiver) com.motcap.upload.SendFeature.SettingsDialog { receiver = false }
        if (sendDay) {
            // Today's videos (session folder = today's date).
            val today = java.time.LocalDate.now().toString()
            val todays = days.orEmpty().flatMap { it.rows }.mapNotNull { (it.capture as? Capture.Video)?.clip }
                .filter { it.video.parentFile?.name == today }
            com.motcap.upload.SendFeature.ManyDialog(today, todays) { sendDay = false }
        }
        val list = days
        when {
            list == null -> Text("Loading…", color = Color.LightGray, modifier = Modifier.padding(16.dp))
            list.isEmpty() -> Text("No recordings yet.", color = Color.LightGray, modifier = Modifier.padding(16.dp))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                for (d in list) {
                    stickyHeader(key = "day-${d.day.date}") { DayHeader(d.label, d.count) }
                    items(d.rows, key = { it.capture.media.absolutePath }) { r ->
                        CaptureRow(r) { onOpen(r.capture.media) }
                        HorizontalDivider(color = Color(0xFF1C1C1C), modifier = Modifier.padding(start = 92.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(label: String, count: String) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF101010)).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(count, color = Color.Gray, fontSize = 12.sp)
    }
}

@Composable
private fun CaptureRow(r: Entry, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(r.capture)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.time, color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                Text(r.status, color = r.statusColor, fontSize = 13.sp)
            }
            Text(r.title, color = Color(0xFFDDDDDD), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.detail.isNotEmpty()) Text(r.detail, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 64 dp tall, portrait; videos get a play mark, photos a "photo" tag. */
@Composable
private fun Thumbnail(c: Capture) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var bmp by remember(c.media) { mutableStateOf(Thumbnails.cached(c.media)) }
    LaunchedEffect(c.media) { if (bmp == null) bmp = Thumbnails.load(context.applicationContext, c.media) }
    Box(
        Modifier.size(width = 68.dp, height = 90.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF222222)),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        when (c) {
            is Capture.Video -> Box(
                Modifier.size(26.dp).clip(CircleShape).background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.PlayArrow, contentDescription = "Video", tint = Color.White, modifier = Modifier.size(18.dp)) }
            is Capture.Photo -> Text(
                "PHOTO", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                    .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
            )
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
        context.startActivity(android.content.Intent.createChooser(send, "Share Form Check logs"))
    } catch (e: Exception) {
        FieldLog.e("share", "share logs failed", e)
        android.widget.Toast.makeText(context, "Share failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
    }
}

private fun row(c: Capture): Entry {
    val t = c.takenAt
    val time = "%02d:%02d:%02d".format(t.hour, t.minute, t.second)
    return when (c) {
        is Capture.Photo -> {
            val sc = runCatching { Sidecar.fromJson(CaptureNaming.sidecarFor(c.media).readText()) }.getOrNull()
            Entry(c, time, "Photo", listOfNotNull(sc?.cameraView?.label, sc?.lens?.let { "${it.label.lowercase()} camera" }).joinToString(" · "),
                "", Color.Gray)
        }
        is Capture.Video -> videoRow(c, time)
    }
}

private fun videoRow(c: Capture.Video, time: String): Entry {
    val clip = c.clip
    val sc = clip.sidecar
    val title = if (sc?.drill == com.motcap.capture.Drill.NONE) "Video" else ClipStore.drillLabel(sc) ?: "Video"
    val detail = listOfNotNull(
        sc?.cameraView?.label, if (sc?.imported == true) "imported" else sc?.lens?.let { "${it.label.lowercase()} camera" },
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
            (if (res.form!!.cues.isEmpty()) "${res.form!!.reps.size} reps · form ok" else "${res.form!!.reps.size} reps · ${res.form!!.cues.size} to fix") to
                (if (res.form!!.cues.isEmpty()) Color(0xFF7CFC9A) else Color(0xFFFFB74D))
        res != null && res.recipe != null && res.note == null -> "${res.nWorking} reps" to Color(0xFF7CFC9A)
        res != null -> "Pose" to Color(0xFF90CAF9)
        clip.poseFile.exists() -> "Pose" to Color(0xFF90CAF9)
        else -> "Not analysed" to Color.Gray
    }
    return Entry(c, time, title, detail, status, color)
}
