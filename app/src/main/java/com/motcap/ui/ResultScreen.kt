package com.motcap.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.motcap.analysis.ClipResult
import com.motcap.analysis.PoseFile
import com.motcap.analysis.RepCard
import com.motcap.results.Clip
import com.motcap.results.ClipStore
import com.motcap.results.Skeleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val LEFT = Color(0xFF4FC3F7)
private val RIGHT = Color(0xFFFF8A65)
private val CENTRE = Color(0xFFE0E0E0)
private val WORKING = Color(0xFF7CFC9A)
private val PREP = Color(0xFF9E9E9E)

/** Playback with the skeleton on top, the elbow-angle chart with rep stripes, and rep cards. */
@OptIn(UnstableApi::class)
@Composable
fun ResultScreen(video: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val clip = remember(video) { Clip(video) }
    var pose by remember { mutableStateOf<PoseFile?>(null) }
    var result by remember { mutableStateOf<ClipResult?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(video) {
        withContext(Dispatchers.IO) {
            val p = ClipStore.loadPose(clip)
            pose = p
            result = runCatching { ClipStore.results(clip, p) }.getOrNull()
        }
        loaded = true
    }

    val player = remember(video) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(video.toURI().toString()))
            repeatMode = ExoPlayer.REPEAT_MODE_ALL
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    var tNow by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(player) {
        while (true) withFrameNanos { tNow = player.currentPosition / 1000.0 }
    }
    val seek: (Double) -> Unit = { t -> player.seekTo((t * 1000).toLong().coerceAtLeast(0)) }

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Recordings") }
            Text(
                listOfNotNull(clip.sidecar?.drill?.label, clip.stem).joinToString(" · "),
                color = Color.White, fontSize = 15.sp,
            )
        }

        // Video keeps its upright aspect so pose pixels map straight onto it.
        val p = pose
        val aspect = if (p != null && p.height > 0) p.width.toFloat() / p.height else 9f / 16f
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(aspect, matchHeightConstraintsFirst = true)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShowNextButton(false); setShowPreviousButton(false)
                        }
                    },
                )
                if (p != null) SkeletonOverlay(p, tNow, Modifier.fillMaxSize().clipToBounds())
            }
        }

        val res = result
        Column(Modifier.fillMaxWidth().weight(0.8f).padding(horizontal = 12.dp)) {
            when {
                !loaded -> Text("Loading…", color = Color.LightGray)
                p == null -> Text("Not analysed yet. The analysis runs after recording; check back in a minute.", color = Color.LightGray)
                res == null -> Text("Pose found, but the results could not be computed.", color = Color(0xFFFF8A80))
                else -> {
                    Summary(res)
                    // Elbow angle only means something for the rep drills (arms swing toward the camera in tango).
                    if (res.recipe != null) res.elbow?.let { AngleChart(res, tNow, seek, Modifier.fillMaxWidth().height(110.dp).padding(vertical = 6.dp)) }
                    RepList(res.reps, tNow, seek)
                }
            }
        }
    }
}

@Composable
private fun SkeletonOverlay(pose: PoseFile, tNow: Double, modifier: Modifier) {
    val maxGap = 1.5 / pose.sampleFps
    Canvas(modifier) {
        val f = Skeleton.frameAt(pose.frames, tNow, maxGap) ?: return@Canvas
        val xy = f.xy ?: return@Canvas
        val sx = size.width / pose.width
        val sy = size.height / pose.height
        fun pt(i: Int): Offset? =
            if (xy[3 * i + 2] < Skeleton.MIN_VISIBILITY) null else Offset(xy[3 * i] * sx, xy[3 * i + 1] * sy)
        val w = 3.dp.toPx()
        for (b in Skeleton.BONES) {
            val a = pt(b.a) ?: continue
            val c = pt(b.b) ?: continue
            val col = when (b.part) { Skeleton.Part.LEFT -> LEFT; Skeleton.Part.RIGHT -> RIGHT; Skeleton.Part.CENTRE -> CENTRE }
            drawLine(col, a, c, strokeWidth = w)
        }
        for (j in Skeleton.JOINTS) pt(j)?.let { drawCircle(Color.White, radius = w * 1.2f, center = it) }
    }
}

@Composable
private fun Summary(res: ClipResult) {
    val title = when {
        res.note != null && res.recipe == null -> res.note
        res.note != null -> res.note
        else -> buildString {
            append("${res.nWorking} working reps")
            if (res.nPrep > 0) append(" · ${res.nPrep} warm-up")
            if (res.nIgnored > 0) append(" · ${res.nIgnored} ignored")
        }
    }
    Text(title ?: "", color = Color.White, fontSize = if (res.recipe != null) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold)
    if (res.recipe != null) res.elbow?.let {
        val tracked = it.deg.count { d -> d != null }
        Text(
            "Elbow angle, ${it.side} arm (tracked in $tracked of ${it.deg.size} frames). Tap the chart or a rep to jump there.",
            color = Color.Gray, fontSize = 12.sp,
        )
    }
}

@Composable
private fun AngleChart(res: ClipResult, tNow: Double, seek: (Double) -> Unit, modifier: Modifier) {
    val e = res.elbow ?: return
    val tEnd = e.t.lastOrNull()?.takeIf { it > 0 } ?: return
    Canvas(
        modifier
            .background(Color(0xFF111111), RoundedCornerShape(6.dp))
            .pointerInput(tEnd) { detectTapGestures { o -> seek(o.x / size.width * tEnd) } },
    ) {
        fun x(t: Double) = (t / tEnd * size.width).toFloat()
        fun y(deg: Double) = ((1 - deg / 180.0) * size.height).toFloat()
        for (r in res.reps) {
            val col = if (r.role == "working") WORKING else PREP
            drawRect(col.copy(alpha = 0.18f), Offset(x(r.t0), 0f), Size(x(r.t1) - x(r.t0), size.height))
        }
        for (deg in listOf(90.0, 180.0)) {
            drawLine(Color(0xFF333333), Offset(0f, y(deg)), Offset(size.width, y(deg)), strokeWidth = 1f)
        }
        val path = Path()
        var pen = false
        for (i in e.t.indices) {
            val d = e.deg[i]
            if (d == null) { pen = false; continue }
            if (pen) path.lineTo(x(e.t[i]), y(d)) else path.moveTo(x(e.t[i]), y(d))
            pen = true
        }
        drawPath(path, if (e.side == "left") LEFT else RIGHT, style = Stroke(width = 2.dp.toPx()))
        drawLine(Color.White, Offset(x(tNow), 0f), Offset(x(tNow), size.height), strokeWidth = 1.5.dp.toPx())
    }
}

@Composable
private fun RepList(reps: List<RepCard>, tNow: Double, seek: (Double) -> Unit) {
    if (reps.isEmpty()) return
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(reps, key = { it.rep }) { r ->
            val active = tNow in r.t0..r.t1
            val col = if (r.role == "working") WORKING else PREP
            Row(
                Modifier.fillMaxWidth()
                    .background(if (active) Color(0xFF263238) else Color(0xFF151515), RoundedCornerShape(6.dp))
                    .clickable { seek(r.t0) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Rep ${r.rep}" + if (r.role != "working") " (${roleLabel(r.role)})" else "", color = col, fontSize = 14.sp)
                Text(
                    buildString {
                        append("up %.1f s · down %.1f s".format(r.concentricS, r.eccentricS))
                        if (r.elbowMinDeg != null && r.elbowMaxDeg != null) {
                            append(" · elbow %.0f–%.0f°".format(r.elbowMinDeg, r.elbowMaxDeg))
                        }
                    },
                    color = Color.LightGray, fontSize = 13.sp,
                )
            }
        }
    }
}

private fun roleLabel(role: String) = when (role) { "prep" -> "warm-up"; else -> role }
