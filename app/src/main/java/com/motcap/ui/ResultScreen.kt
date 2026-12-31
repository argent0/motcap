package com.motcap.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.motcap.analysis.ClipResult
import com.motcap.capture.Drill
import com.motcap.analysis.FormCheck
import com.motcap.analysis.FormMetrics
import com.motcap.analysis.PoseFile
import com.motcap.analysis.PullUpForm
import com.motcap.analysis.PullUpMarks
import com.motcap.analysis.RepCard
import com.motcap.analysis.RingMetrics
import com.motcap.analysis.WalkMetrics
import com.motcap.diag.FieldLog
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
private val JERK = Color(0xFFFF5252)
private val TRUNK = Color(0xFFFFD54F)
private val MISS = Color(0xFFFF8A80)
private val HEAD = Color(0xFFB39DDB)

/** Playback with the skeleton on top, the elbow-angle chart with rep stripes, and rep cards. */
@OptIn(UnstableApi::class)
@Composable
fun ResultScreen(video: File, onBack: () -> Unit) {
    val context = LocalContext.current
    // Bumped after "Analyze as…" rewrites the sidecar, to read the clip again.
    var reload by remember { mutableStateOf(0) }
    val clip = remember(video, reload) { Clip(video) }
    var pose by remember { mutableStateOf<PoseFile?>(null) }
    var result by remember { mutableStateOf<ClipResult?>(null) }
    var loaded by remember { mutableStateOf(false) }
    // A changed exercise whose pose job is still to run.
    var analysing by remember { mutableStateOf(false) }
    // Re-read the clip when its new pose job finishes.
    LaunchedEffect(analysing) {
        if (!analysing) return@LaunchedEffect
        androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("pose-${clip.stem}")
            .collect { infos -> if (infos.isNotEmpty() && infos.all { it.state.isFinished }) { analysing = false; reload++ } }
    }
    LaunchedEffect(video, reload) {
        withContext(Dispatchers.IO) {
            val p = ClipStore.loadPose(clip)
            pose = p
            result = runCatching { ClipStore.results(clip, p) }
                .onFailure { FieldLog.e("results", "results for ${video.name} failed", it) }
                .getOrNull()
            FieldLog.i("results", "open ${video.name}: pose ${if (p == null) "missing" else "${p.frames.size} frames"}, " +
                "results ${result?.let { it.walk?.let { w -> "walk ${w.view}, ${w.steps.size} steps" } ?: "${it.nWorking} reps" } ?: "none"}" +
                (result?.note?.let { "; note: $it" } ?: ""))
        }
        loaded = true
    }

    // Set by every jump in playback, so running past the end of the set is told from a seek.
    val lastPos = remember(video) { doubleArrayOf(Double.NaN) }
    val window by androidx.compose.runtime.rememberUpdatedState(result?.playWindow)
    val player = remember(video) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(video.toURI().toString()))
            repeatMode = ExoPlayer.REPEAT_MODE_ALL
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    FieldLog.e("results", "playback of ${video.name} failed: ${error.errorCodeName}", error)
                }

                override fun onPositionDiscontinuity(
                    oldPosition: androidx.media3.common.Player.PositionInfo,
                    newPosition: androidx.media3.common.Player.PositionInfo, reason: Int,
                ) {
                    lastPos[0] = Double.NaN
                    // The clip ran out after a jump past the set: repeat the set, not the walk-in.
                    if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                        window?.let { seekTo((it.start * 1000).toLong()) }
                    }
                }
            })
            prepare()
            // Tapping a video in the list plays it. Pull-ups wait for the results: they start at the set.
            playWhenReady = clip.sidecar?.drill != Drill.PULL_UP
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    var tNow by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(player) {
        while (true) withFrameNanos {
            val t = player.currentPosition / 1000.0
            val w = window
            if (w != null && player.isPlaying && w.reachedEnd(lastPos[0], t)) {
                player.seekTo((w.start * 1000).toLong())
            } else {
                lastPos[0] = t
            }
            tNow = t
        }
    }
    // Start at the set once it is known; the rest of the clip stays there to scrub to.
    LaunchedEffect(player, loaded, result?.playWindow) {
        if (!loaded || clip.sidecar?.drill != Drill.PULL_UP) return@LaunchedEffect
        result?.playWindow?.let { player.seekTo((it.start * 1000).toLong()) }
        player.playWhenReady = true
    }
    val seek: (Double) -> Unit = { t -> player.seekTo((t * 1000).toLong().coerceAtLeast(0)) }

    // Results made elsewhere, fetched from the receiver when asked (developer build).
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val fetched = com.motcap.upload.ResultsFeature.rememberState(clip)
    val measured = result?.path
    val side = clip.sidecar?.cameraView == com.motcap.capture.CameraView.SIDE
    // Until one is picked: fetched results, then the phone's own path, which says most from the side
    // for drills without form checks.
    var picked by remember(video) { mutableStateOf<Layer?>(null) }
    LaunchedEffect(fetched.fetches) { if (fetched.fetches > 0) picked = Layer.RECEIVER }
    val layers = listOfNotNull(Layer.SKELETON, Layer.PHONE.takeIf { measured != null }, Layer.RECEIVER.takeIf { fetched.overlay != null })
    val layer = picked?.takeIf { it in layers } ?: when {
        fetched.overlay != null -> Layer.RECEIVER
        // Pull-ups open on their form checks.
        measured != null && side && result?.recipe != "pull_up" -> Layer.PHONE
        else -> Layer.SKELETON
    }
    val shownPath = when (layer) { Layer.SKELETON -> null; Layer.PHONE -> measured; Layer.RECEIVER -> fetched.overlay }
    // A set found on the phone already says where to start; without one, start at the path's first rep, once.
    val pathStart = (fetched.overlay ?: measured)?.legs?.first()?.t0
    var started by remember(video) { mutableStateOf(false) }
    LaunchedEffect(player, loaded, pathStart) {
        if (!loaded || started || pathStart == null) return@LaunchedEffect
        started = true
        if (result?.playWindow == null) player.seekTo(((pathStart - 0.5) * 1000).toLong().coerceAtLeast(0))
    }

    // Share: video only, or re-encoded with the skeleton burned in.
    var askShare by remember { mutableStateOf(false) }
    var askSend by remember { mutableStateOf(false) }
    if (askSend) com.motcap.upload.SendFeature.Dialog(clip) { askSend = false; reload++ }
    var menu by remember { mutableStateOf(false) }

    // Analyze as…: pick (or change) the exercise, then analyse with the pose already there or a new pose job.
    var askAnalyze by remember { mutableStateOf(false) }
    if (askAnalyze) {
        val recipes = remember { com.motcap.results.RecipeStore.all() }
        val sc = clip.sidecar
        var pick by remember {
            mutableStateOf(sc?.drill?.takeIf { it != Drill.NONE }?.let { ExerciseChoice.of(it, sc.recipe, recipes) }
                ?: ExerciseChoice(Drill.PIKE_PUSH_UP))
        }
        var view by remember { mutableStateOf(sc?.cameraView ?: pick.suggestedView) }
        ExerciseSheet(
            choices = ExerciseChoice.all(recipes), selected = pick, view = view,
            onPick = { pick = it; view = it.suggestedView }, onView = { view = it },
            onDismiss = { askAnalyze = false },
            header = "Analyze as", confirmLabel = "Analyze",
            onConfirm = {
                askAnalyze = false
                runCatching { ClipStore.changeExercise(clip, pick.drill, view, pick.recipe) }
                    .onSuccess { havePose ->
                        if (!havePose) {
                            com.motcap.pose.PoseScheduler.enqueue(context.applicationContext, clip.video, clip.sidecarFile)
                            analysing = true
                        }
                        reload++
                    }
                    .onFailure { android.widget.Toast.makeText(context, "Could not change it: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
            },
        )
    }
    var export by remember { mutableStateOf<com.motcap.results.OverlayExport?>(null) }
    var exportPct by remember { mutableStateOf(0) }
    DisposableEffect(video) { onDispose { export?.cancel() } }
    if (askShare) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askShare = false },
            title = { Text("Share clip") },
            text = {
                Text(if (pose != null) "Send the video as recorded, or with the skeleton drawn in? " +
                    "The skeleton version is rendered on the phone first (about as long as the clip)."
                else "No pose for this clip yet, so only the video as recorded can be sent.")
            },
            confirmButton = {
                if (pose != null) TextButton(onClick = {
                    askShare = false
                    exportPct = 0
                    val ex = com.motcap.results.OverlayExport(context, video, pose!!)
                    export = ex
                    ex.start(onProgress = { exportPct = it }) { file, err ->
                        export = null
                        if (file != null) shareFile(context, file, "Share clip with skeleton")
                        else android.widget.Toast.makeText(context, "Skeleton video failed: $err", android.widget.Toast.LENGTH_LONG).show()
                    }
                }) { Text("With skeleton") }
            },
            dismissButton = {
                TextButton(onClick = { askShare = false; shareFile(context, video, "Share clip") }) { Text("Video only") }
            },
        )
    }
    if (export != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text("Drawing the skeleton…") },
            text = { Text("$exportPct%") },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { export?.cancel(); export = null }) { Text("Cancel") } },
        )
    }

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val sc = clip.sidecar
        val captureOnly = sc?.drill == Drill.NONE
        val isNew = sc?.drill == Drill.NEW_EXERCISE
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.IconButton(onClick = onBack) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Recordings", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(if (captureOnly) "Video" else ClipStore.drillLabel(sc) ?: "Clip", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(clipTime(clip.stem) + (sc?.cameraView?.let { " · ${it.label.lowercase()}" } ?: ""), color = Color.Gray, fontSize = 12.sp)
            }
            androidx.compose.material3.IconButton(onClick = { askShare = true }) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.Share, "Share", tint = Color.White)
            }
            Box {
                androidx.compose.material3.IconButton(onClick = { menu = true }) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.MoreVert, "More", tint = Color.White)
                }
                androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (captureOnly) "Analyze…" else "Analyze as…") },
                        onClick = { menu = false; askAnalyze = true },
                    )
                    if (com.motcap.upload.SendFeature.AVAILABLE) androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Send to receiver…") }, onClick = { menu = false; askSend = true },
                    )
                    if (com.motcap.upload.ResultsFeature.AVAILABLE) androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Get results from receiver") }, onClick = { menu = false; fetched.fetch(context, scope) },
                    )
                }
            }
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
                if (shownPath != null) PathOverlay(shownPath, tNow, Modifier.fillMaxSize().clipToBounds())
                else if (p != null) SkeletonOverlay(
                    p, tNow, trail = result?.walk != null, Modifier.fillMaxSize().clipToBounds(),
                    circles = result?.ring?.circles?.map { it.t0 to it.t1 }.orEmpty(),
                    form = result?.form,
                )
            }
        }

        val res = result
        Column(Modifier.fillMaxWidth().weight(0.8f).padding(horizontal = 12.dp)) {
            // New exercise: nothing leaves the phone until Send is tapped here.
            if (isNew && com.motcap.upload.SendFeature.AVAILABLE && loaded) {
                val sent = com.motcap.upload.SendFeature.isSent(clip)
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (sent) "Sent for a first look." else if (p == null) "Not sent. Send it now, or wait for the skeleton to send that too."
                        else "Not sent yet. Nothing goes out until you tap Send.",
                        color = Color.LightGray, fontSize = 13.sp, modifier = Modifier.weight(1f),
                    )
                    if (sent) androidx.compose.material3.OutlinedButton(onClick = { askSend = true }) { Text("Send again") }
                    else androidx.compose.material3.Button(
                        onClick = { askSend = true },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD54F), contentColor = Color.Black),
                    ) { Text("Send") }
                }
            }
            com.motcap.upload.ResultsFeature.Panel(fetched, clip)
            LayerPicker(layers, layer) { picked = it }
            when {
                shownPath != null -> PathNumbers(shownPath, side, tNow, seek)
                !loaded -> Text("Loading…", color = Color.LightGray)
                captureOnly && p == null && !analysing -> {
                    Text("Captured without analysis.", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 10.dp))
                    Text("Pick an exercise to analyse it now; the skeleton is computed on the phone.", color = Color.Gray, fontSize = 13.sp)
                    androidx.compose.material3.Button(
                        onClick = { askAnalyze = true }, modifier = Modifier.padding(top = 10.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD54F), contentColor = Color.Black),
                    ) { Text("Analyze…") }
                }
                p == null && analysing -> PoseStatus(onOpen = { reload++ })
                p == null -> Text("Not analysed yet. The analysis runs after recording; check back in a minute.", color = Color.LightGray)
                res == null -> Text("Pose found, but the results could not be computed.", color = Color(0xFFFF8A80))
                res.walk != null -> WalkResults(res.walk!!, tNow, seek)
                res.ring != null -> RingResults(res.ring!!, tNow, seek)
                // Pull-ups: the elbow chart keeps to the set and rises with the body.
                res.form != null && res.recipe == "pull_up" -> FormResults(res.form!!, tNow, seek) {
                    AngleChart(res, tNow, seek, Modifier.fillMaxWidth().height(90.dp).padding(vertical = 4.dp), target = res.form!!.series.ref)
                }
                res.form != null -> FormResults(res.form!!, tNow, seek)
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

/** The highest rep and the height limit as lines across the video, and the verdict at the top of a rep. */
private fun DrawScope.drawHeightCheck(m: PullUpMarks, now: PullUpMarks.Now, pose: PoseFile, measurer: TextMeasurer) {
    val sy = size.height / pose.height
    val top = (m.topY * sy).toFloat(); val limit = (m.limitY * sy).toFloat()
    val pad = 8.dp.toPx()
    val small = TextStyle(
        fontSize = maxOf(size.width * 0.036f, 9.sp.toPx()).toSp(), fontWeight = FontWeight.Bold,
        shadow = Shadow(Color.Black, blurRadius = 6f),
    )
    if (now.lines) {
        val col = if (now.height?.ok == true) WORKING else Color.White
        drawLine(col, Offset(0f, top), Offset(size.width, top), strokeWidth = 2.dp.toPx())
        drawLine(TRUNK, Offset(0f, limit), Offset(size.width, limit), strokeWidth = 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 6.dp.toPx())))
        val name = measurer.measure("Highest rep: shoulders", small)
        drawText(name, col, Offset(pad, top - name.size.height))
        drawText(measurer.measure("${PullUpForm.HEIGHT_MIN_PCT.toInt()}% limit", small), TRUNK, Offset(pad, limit + 1.dp.toPx()))
    }
    now.height?.let { drawVerdict(it, measurer, pad, limit + small.fontSize.toPx() * 2f) }
}

/** A verdict on a dark plate, kept inside the video. */
private fun DrawScope.drawVerdict(v: PullUpMarks.Verdict, measurer: TextMeasurer, x: Float, y: Float, toLeft: Boolean = false) {
    val text = measurer.measure(v.text, TextStyle(fontSize = maxOf(size.width * 0.046f, 11.sp.toPx()).toSp(), fontWeight = FontWeight.Bold))
    val pad = 6.dp.toPx()
    val plate = Size(text.size.width + 2 * pad, text.size.height + pad)
    val at = Offset(
        (if (toLeft) x - plate.width else x).coerceIn(0f, maxOf(0f, size.width - plate.width)),
        y.coerceIn(0f, maxOf(0f, size.height - plate.height)),
    )
    drawRoundRect(Color.Black.copy(alpha = 0.75f), at, plate, CornerRadius(6.dp.toPx()))
    drawText(text, if (v.ok) WORKING else MISS, at + Offset(pad, pad / 2))
}

/** 20261221_100837 → "21 Dec 2026, 10:08:37". */
private fun clipTime(stem: String): String = runCatching {
    java.time.LocalDateTime.parse(stem.take(15), java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", java.util.Locale.ENGLISH))
}.getOrDefault(stem)

@Composable
private fun SkeletonOverlay(
    pose: PoseFile, tNow: Double, trail: Boolean, modifier: Modifier,
    /** Ring circles (t0, t1): inside one, each wrist's path since the circle began is drawn. */
    circles: List<Pair<Double, Double>> = emptyList(),
    /** Pull-up checks are drawn from this; other drills have no marks. */
    form: FormMetrics? = null,
) {
    val measurer = rememberTextMeasurer()
    val maxGap = 1.5 / pose.sampleFps
    val hipPath = remember(pose, trail) { if (trail) Skeleton.hipPath(pose) else emptyList() }
    val wristPaths = remember(pose, circles.isNotEmpty()) {
        if (circles.isEmpty()) emptyList() else listOf(Skeleton.wristPath(pose, "left") to LEFT, Skeleton.wristPath(pose, "right") to RIGHT)
    }
    Canvas(modifier) {
        // Wrist follow (desktop ring circles download): the trail is the current circle only.
        val circle = circles.firstOrNull { tNow >= it.first && tNow <= it.second }
        if (circle != null) {
            val sx = size.width / pose.width; val sy = size.height / pose.height
            for ((path, col) in wristPaths) {
                var prev: Offset? = null
                for ((t, x, y) in path) {
                    if (t < circle.first || t > tNow) { prev = null; continue }
                    val o = Offset(x * sx, y * sy)
                    prev?.let { drawLine(col, it, o, strokeWidth = 3.dp.toPx()) }
                    prev = o
                }
            }
        }
        if (hipPath.isNotEmpty()) {
            // Hip-centre path over the last 3 s, fading out.
            val sx = size.width / pose.width; val sy = size.height / pose.height
            var prev: Offset? = null
            for ((t, x, y) in hipPath) {
                if (t > tNow || t < tNow - 3.0) { prev = null; continue }
                val o = Offset(x * sx, y * sy)
                prev?.let { a ->
                    val alpha = (1 - (tNow - t) / 3.0).toFloat().coerceIn(0.1f, 1f)
                    drawLine(TRUNK.copy(alpha = alpha), a, o, strokeWidth = 2.5.dp.toPx())
                }
                prev = o
            }
        }
        val checks = form?.let { PullUpMarks.at(it, tNow) }
        if (checks != null) drawHeightCheck(form.marks!!, checks, pose, measurer)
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
        val arm = checks?.arm
        val first = if (form?.side == "right") 12 else 11 // shoulder; the elbow and wrist follow in steps of 2
        if (arm != null) for (j in listOf(first, first + 2)) {
            val a = pt(j); val b = pt(j + 2)
            if (a != null && b != null) drawLine(if (arm.ok) WORKING else MISS, a, b, strokeWidth = w * 1.8f)
        }
        for (j in Skeleton.JOINTS) pt(j)?.let { drawCircle(Color.White, radius = w * 1.2f, center = it) }
        if (arm != null) pt(first + 2)?.let { e ->
            // On the outside of the arm, away from the body.
            val shoulders = listOfNotNull(pt(11), pt(12)).map { it.x }
            val left = shoulders.isNotEmpty() && e.x < shoulders.average()
            drawVerdict(arm, measurer, e.x + if (left) -size.width * 0.04f else size.width * 0.04f, e.y + size.height * 0.036f, toLeft = left)
        }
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
            "Elbow angle, ${it.side} arm${if (res.elbowBentUp) ", bent at the top" else ""} (tracked in $tracked of ${it.deg.size} frames). Tap the chart or a rep to jump there.",
            color = Color.Gray, fontSize = 12.sp,
        )
    }
}

@Composable
private fun AngleChart(
    res: ClipResult, tNow: Double, seek: (Double) -> Unit, modifier: Modifier,
    /** Drawn dashed. */
    target: Double? = null,
) {
    val e = res.elbow ?: return
    val tEnd = e.t.lastOrNull()?.takeIf { it > 0 } ?: return
    val scale = remember(res) { res.elbowScale() }
    // Only the set when there is one: no mount, no dismount. The rest stays on the player's own bar.
    val from = res.playWindow?.start ?: 0.0
    val to = res.playWindow?.end ?: tEnd
    Canvas(
        modifier
            .clipToBounds() // cuts off what lies outside the set
            .background(Color(0xFF111111), RoundedCornerShape(6.dp))
            .pointerInput(from, to) { detectTapGestures { o -> seek(from + o.x / size.width * (to - from)) } },
    ) {
        fun x(t: Double) = ((t - from) / (to - from) * size.width).toFloat()
        fun y(deg: Double): Float {
            val bent = (scale.endInclusive - deg) / (scale.endInclusive - scale.start) // 0 straight, 1 bent
            return ((if (res.elbowBentUp) 1 - bent else bent) * size.height).toFloat()
        }
        for (r in res.reps) {
            val col = if (r.role == "working") WORKING else PREP
            drawRect(col.copy(alpha = 0.18f), Offset(x(r.t0), 0f), Size(x(r.t1) - x(r.t0), size.height))
        }
        for (deg in listOf(90.0, 180.0)) {
            if (deg in scale) drawLine(Color(0xFF333333), Offset(0f, y(deg)), Offset(size.width, y(deg)), strokeWidth = 1f)
        }
        if (target != null && target in scale) drawLine(
            Color.Gray, Offset(0f, y(target)), Offset(size.width, y(target)), strokeWidth = 1.dp.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(12f, 10f)),
        )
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

/** Opens Android's share sheet (WhatsApp, Gmail, Drive…) with the clip's video. */
internal fun shareFile(context: android.content.Context, video: File, title: String) {
    try {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", video)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = if (video.extension.lowercase() in setOf("jpg", "jpeg")) "image/jpeg" else "video/mp4"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newRawUri(video.name, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(send, title))
        FieldLog.i("share", "share sheet opened for ${video.name} (%.1f MB)".format(video.length() / 1e6))
    } catch (e: Exception) {
        FieldLog.e("share", "share ${video.name} failed", e)
        android.widget.Toast.makeText(context, "Share failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
    }
}

private fun roleLabel(role: String) = when (role) { "prep" -> "warm-up"; else -> role }

// ---- ring circles ----------------------------------------------------------------------

/**
 * Ring circles: wrist separation (shoulder widths) with each counted circle shaded, and a
 * card per circle with how wide it opened, wrist smoothness (MAJ) and its shoulder-jerk share.
 */
@Composable
private fun RingResults(ring: RingMetrics, tNow: Double, seek: (Double) -> Unit) {
    val n = ring.nCircles
    Text(if (n == 1) "1 circle" else "$n circles", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Text(
        "Wrist separation in shoulder widths. Green: counted circles (wrists open ≥ %.1f, dashed). Tap to jump.".format(ring.minSw),
        color = Color.Gray, fontSize = 12.sp,
    )
    SeriesChart(
        ring.t, listOf(ring.separationSw to TRUNK), ring.circles.map { listOf(it.t0, it.t1) }, emptyList(), tNow, seek,
        Modifier.fillMaxWidth().height(90.dp).padding(vertical = 4.dp),
        pad = 0.0, spanColor = WORKING, refs = listOf(ring.minSw),
    )
    if (n == 0) {
        Text(
            "No circle opened the wrists ${"%.1f".format(ring.minSw)} shoulder widths apart. Film facing the camera, " +
                "both wrists and shoulders in shot.",
            color = Color(0xFFFFB74D), fontSize = 13.sp,
        )
        return
    }
    Text(
        "Wrist MAJ: jerk along each circle, lower is smoother. Shoulders: share of the clip's shoulder-jerk " +
            "envelope, lower is steadier.",
        color = Color.Gray, fontSize = 12.sp,
    )
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
        items(ring.circles) { c ->
            val active = tNow >= c.t0 && tNow <= c.t1
            Row(
                Modifier.fillMaxWidth()
                    .background(if (active) Color(0xFF263238) else Color(0xFF151515), RoundedCornerShape(6.dp))
                    .clickable { seek(c.t0) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Circle ${c.rep}", color = WORKING, fontSize = 14.sp)
                Text(
                    buildString {
                        append("%.1f s · open %.1f".format(c.t1 - c.t0, c.deltaSeparationSw))
                        c.wristMaj?.let { append(" · MAJ %.1f".format(it)) }
                        c.hullAreaRatio?.let { append(" · shoulders %.0f%%".format(it * 100)) }
                    },
                    color = Color.LightGray, fontSize = 13.sp,
                )
            }
        }
    }
}

// ---- form drills (pull-up, pike push-up, ring leg raises) -------------------------------------------

private val FORM_BAD = Color(0xFFFFB74D)

/**
 * Form first: what to fix (checks most reps missed), then the measured signal with each rep
 * shaded and the target dashed, then every rep's checks. Tap a rep to jump to it.
 */
@Composable
private fun FormResults(
    f: FormMetrics, tNow: Double, seek: (Double) -> Unit,
    /** In place of the plain chart of the measured signal. */
    chart: (@Composable () -> Unit)? = null,
) {
    val n = f.reps.size
    Text(
        if (n == 0) "No reps found" else if (f.cues.isEmpty()) "Form looks good · $n reps" else "${f.cues.size} to fix · $n reps",
        color = if (n > 0 && f.cues.isEmpty()) WORKING else Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
    )
    for (c in f.cues) Text("• $c", color = FORM_BAD, fontSize = 13.sp)
    for (note in f.notes) Text(note, color = Color.Gray, fontSize = 12.sp)
    if (chart != null) chart() else SeriesChart(
        f.series.t, listOf(f.series.v to TRUNK), f.reps.map { listOf(it.t0, it.t1) }, emptyList(), tNow, seek,
        Modifier.fillMaxWidth().height(90.dp).padding(vertical = 4.dp),
        pad = 0.0, spanColor = WORKING, refs = listOfNotNull(f.series.ref),
    )
    Text("${f.series.label}; target dashed", color = Color.Gray, fontSize = 12.sp)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
        items(f.reps, key = { it.rep }) { r ->
            val active = tNow >= r.t0 && tNow <= r.t1
            Column(
                Modifier.fillMaxWidth()
                    .background(if (active) Color(0xFF263238) else Color(0xFF151515), RoundedCornerShape(6.dp))
                    .clickable { seek(r.t0) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("Rep ${r.rep} · %.1f s".format(r.tKey), color = Color.White, fontSize = 14.sp)
                for (c in r.checks) CheckRow(c)
            }
        }
    }
}

@Composable
private fun CheckRow(c: FormCheck) {
    val color = when (c.ok) { true -> WORKING; false -> FORM_BAD; null -> Color.LightGray }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(c.label, color = Color.LightGray, fontSize = 13.sp)
        Text(
            buildString {
                append(c.value?.let { v -> (if (v == Math.rint(v)) v.toLong().toString() else v.toString()) + c.unit } ?: "not visible")
                if (c.target.isNotEmpty()) append("  (${c.target})")
            },
            color = color, fontSize = 13.sp,
        )
    }
}

// ---- tango walk ------------------------------------------------------------------------

/** Hip FE and posture charts plus a list of walk measures. */
@Composable
private fun WalkResults(w: WalkMetrics, tNow: Double, seek: (Double) -> Unit) {
    val steps = w.steps.size
    Text(
        buildString {
            append(if (steps == 1) "1 step" else "$steps steps")
            w.stepPeriodS?.let { append(" · one every %.2f s".format(it)) }
        },
        color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
    )
    val feL = w.feL; val feR = w.feR
    if (feL != null && feR != null) {
        Text(
            "Hip flexion (+) / extension (−), left and right. Red: jerkiest 10% of the hip path. Tap to jump.",
            color = Color.Gray, fontSize = 12.sp,
        )
        SeriesChart(
            w.t, listOf(feL to LEFT, feR to RIGHT), w.highJerk, w.steps.map { it.t }, tNow, seek,
            Modifier.fillMaxWidth().height(100.dp).padding(vertical = 4.dp),
        )
    }
    val sideOn = feL != null
    val trunk = w.lean[if (sideOn) "trunk" else "trunk_side"]; val head = w.lean[if (sideOn) "head" else "head_side"]
    if (trunk != null) {
        Text(
            (if (sideOn) "Lean from vertical (+ forward)" else "Side tilt from vertical (+ to image right)") +
                ": trunk (yellow), head (purple)" +
                if (feL == null) ". Red: jerkiest 10% of the hip path. Tap to jump." else "",
            color = Color.Gray, fontSize = 12.sp,
        )
        SeriesChart(
            w.t, listOfNotNull(trunk to TRUNK, head?.let { it to HEAD }),
            if (feL == null) w.highJerk else emptyList(), if (feL == null) w.steps.map { it.t } else emptyList(), tNow, seek,
            Modifier.fillMaxWidth().height(70.dp).padding(vertical = 4.dp),
        )
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(walkRows(w)) { (label, value, warn) ->
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF151515), RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(label, color = if (warn) Color(0xFFFFB74D) else Color.LightGray, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (value.isNotEmpty()) Text(value, color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

private fun walkRows(w: WalkMetrics): List<Triple<String, String, Boolean>> {
    val rows = ArrayList<Triple<String, String, Boolean>>()
    w.note?.let { rows += Triple(it, "", true) }
    if (w.feL == null) rows += Triple(
        "Filmed toward or away from the camera: hip flexion/extension and forward lean need a side-on " +
            "view, so this clip shows side tilt, steps and hip path only.", "", true)
    if (w.gravity != "sidecar") rows += Triple("No phone tilt recorded: assumed the phone stood level.", "", true)
    val l = w.left; val r = w.right
    if (l != null && r != null) {
        rows += Triple("Hip flexion, peak (L · R)", "%.0f° · %.0f°".format(l.flexP95Deg, r.flexP95Deg), false)
        rows += Triple("Hip extension, peak (L · R)", "%.0f° · %.0f°".format(l.extP95Deg, r.extP95Deg), false)
        rows += Triple("Left/right difference (flex · ext)", "%.0f° · %.0f°".format(w.asymFlexDeg ?: 0.0, w.asymExtDeg ?: 0.0), false)
        rows += Triple("Hip FE jerk, p95 (L · R, °/s³)", "%.0f · %.0f".format(l.jerkP95, r.jerkP95), false)
    }
    fun lean(key: String, label: String) = w.leanSummary[key]?.let {
        rows += Triple(label, "%+.0f° (%+.0f to %+.0f)".format(it.medianDeg, it.p5Deg, it.p95Deg), false)
    }
    lean("trunk", "Trunk lean, shoulders over hips")
    lean("head", "Head over shoulders")
    lean("legs", "Hips over ankles")
    lean("trunk_side", "Trunk side tilt (+ to image right)")
    lean("head_side", "Head side tilt, over shoulders")
    w.stepCv?.let { rows += Triple("Step timing spread", "%.0f%%".format(it * 100), false) }
    w.stepLengthLegs?.let { rows += Triple("Step length", "%.2f leg lengths".format(it), false) }
    w.lateralDriftRms?.let { rows += Triple("Sideways wander of the hips", "%.2f torso lengths".format(it), false) }
    rows += Triple("Hip jerk, RMS · p95 (torso lengths/s³)", "%.1f · %.1f".format(w.hipJerkRms, w.hipJerkP95), false)
    return rows
}

/** Time series with a zero line, optional shaded spans and tick marks, and the playhead. */
@Composable
private fun SeriesChart(
    t: List<Double>, lines: List<Pair<List<Double?>, Color>>, spans: List<List<Double>>, ticks: List<Double>,
    tNow: Double, seek: (Double) -> Unit, modifier: Modifier,
    /** The y range always covers ±[pad] (degrees by default). */
    pad: Double = 5.0,
    spanColor: Color = JERK,
    /** Dashed horizontal reference lines (e.g. a gate). */
    refs: List<Double> = emptyList(),
) {
    val tEnd = t.lastOrNull()?.takeIf { it > 0 } ?: return
    val values = lines.flatMap { it.first }.filterNotNull()
    if (values.isEmpty()) return
    val lo = minOf(values.min(), -pad); val hi = maxOf(values.max(), pad, refs.maxOrNull() ?: pad)
    Canvas(
        modifier
            .background(Color(0xFF111111), RoundedCornerShape(6.dp))
            .pointerInput(tEnd) { detectTapGestures { o -> seek(o.x / size.width * tEnd) } },
    ) {
        fun x(v: Double) = (v / tEnd * size.width).toFloat()
        fun y(v: Double) = ((hi - v) / (hi - lo) * size.height).toFloat()
        for (s in spans) if (s.size == 2) drawRect(spanColor.copy(alpha = 0.22f), Offset(x(s[0]), 0f), Size(x(s[1]) - x(s[0]), size.height))
        drawLine(Color(0xFF444444), Offset(0f, y(0.0)), Offset(size.width, y(0.0)), strokeWidth = 1f)
        for (r in refs) drawLine(
            Color(0xFF888888), Offset(0f, y(r)), Offset(size.width, y(r)), strokeWidth = 1f,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
        )
        for (tk in ticks) drawLine(Color(0xFF666666), Offset(x(tk), size.height - 6.dp.toPx()), Offset(x(tk), size.height), strokeWidth = 2f)
        for ((series, col) in lines) {
            val path = Path()
            var pen = false
            for (i in t.indices) {
                val v = series.getOrNull(i)
                if (v == null) { pen = false; continue }
                if (pen) path.lineTo(x(t[i]), y(v)) else path.moveTo(x(t[i]), y(v))
                pen = true
            }
            drawPath(path, col, style = Stroke(width = 2.dp.toPx()))
        }
        drawLine(Color.White, Offset(x(tNow), 0f), Offset(x(tNow), size.height), strokeWidth = 1.5.dp.toPx())
    }
}
