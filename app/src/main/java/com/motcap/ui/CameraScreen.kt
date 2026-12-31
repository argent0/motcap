package com.motcap.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.motcap.capture.CameraView
import com.motcap.capture.CaptureController
import com.motcap.capture.CaptureResult
import com.motcap.capture.CaptureSettings
import com.motcap.capture.Drill
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.motcap.analysis.FormRecipe
import com.motcap.results.RecipeStore
import com.motcap.upload.SendFeature
import com.motcap.capture.FrameOrientation
import com.motcap.capture.GravitySampler
import com.motcap.capture.Grid
import com.motcap.capture.GridMode
import com.motcap.capture.Lens
import com.motcap.pose.PoseScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Analyze: video judged by the chosen exercise. Capture: photos and videos, no analysis at all. */
private enum class Mode(val label: String) { ANALYZE("Analyze"), CAPTURE("Capture") }

private enum class CaptureKind(val label: String) { VIDEO("Video"), PHOTO("Photo") }

/** The camera's last choices, kept across launches. */
private class CameraPrefs(context: android.content.Context) {
    private val p = context.getSharedPreferences("camera", android.content.Context.MODE_PRIVATE)
    private inline fun <reified E : Enum<E>> get(key: String, def: E): E =
        p.getString(key, null)?.let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: def
    var mode: Mode get() = get("mode", Mode.ANALYZE); set(v) = p.edit().putString("mode", v.name).apply()
    var kind: CaptureKind get() = get("kind", CaptureKind.VIDEO); set(v) = p.edit().putString("kind", v.name).apply()
    var drill: Drill
        get() = get("drill", Drill.PIKE_PUSH_UP)
            .takeIf { it != Drill.NONE && (it != Drill.NEW_EXERCISE || SendFeature.AVAILABLE) } ?: Drill.PIKE_PUSH_UP
        set(v) = p.edit().putString("drill", v.name).apply()
    var recipeId: String? get() = p.getString("recipe", null); set(v) = p.edit().putString("recipe", v).apply()
    var view: CameraView get() = get("view", CameraView.SIDE); set(v) = p.edit().putString("view", v.name).apply()
    var grid: GridMode get() = get("grid", GridMode.THIRDS); set(v) = p.edit().putString("grid", v.name).apply()
    var lens: Lens get() = get("lens", Lens.BACK); set(v) = p.edit().putString("lens", v.name).apply()
}

private val ACCENT = Color(0xFFFFD54F)
private val SCRIM = Color(0x99000000)

@Composable
fun CameraScreen(
    remotePresses: Flow<Unit> = emptyFlow(),
    onOpenClips: () -> Unit = {},
    onOpenResult: (java.io.File) -> Unit = {},
) {
    val context = LocalContext.current
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    var cameraOk by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    var audioOk by remember { mutableStateOf(granted(Manifest.permission.RECORD_AUDIO)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        cameraOk = res[Manifest.permission.CAMERA] ?: cameraOk
        audioOk = res[Manifest.permission.RECORD_AUDIO] ?: audioOk
    }
    LaunchedEffect(Unit) {
        val wanted = buildList {
            if (!cameraOk) add(Manifest.permission.CAMERA)
            if (!audioOk) add(Manifest.permission.RECORD_AUDIO)
            // The pose job shows its progress as a notification.
            if (android.os.Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (wanted.isNotEmpty()) launcher.launch(wanted.toTypedArray())
    }

    if (!cameraOk) {
        Column(
            Modifier.fillMaxSize().background(Color.Black).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Form Check needs the camera to record.", color = Color.White)
            Spacer(Modifier.height(16.dp))
            Button(onClick = { launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }) {
                Text("Allow camera")
            }
        }
        return
    }

    CameraContent(withAudio = audioOk, remotePresses = remotePresses, onOpenClips = onOpenClips, onOpenResult = onOpenResult)
}

@Composable
private fun CameraContent(
    withAudio: Boolean,
    remotePresses: Flow<Unit>,
    onOpenClips: () -> Unit,
    onOpenResult: (java.io.File) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val gravity = remember { GravitySampler(context.applicationContext) }
    val controller = remember { CaptureController(context.applicationContext, gravity) }
    val prefs = remember { CameraPrefs(context.applicationContext) }

    DisposableEffect(Unit) {
        gravity.start()
        onDispose {
            controller.stopRecording()
            gravity.stop()
        }
    }

    var mode by remember { mutableStateOf(prefs.mode) }
    var kind by remember { mutableStateOf(prefs.kind) }
    var drill by remember { mutableStateOf(prefs.drill) }
    var recipeId by remember { mutableStateOf(prefs.recipeId) }
    // Form recipes fetched from the receiver (Clips › Receiver), read each time the camera opens.
    var recipes by remember { mutableStateOf<List<FormRecipe>>(emptyList()) }
    LaunchedEffect(Unit) { recipes = withContext(Dispatchers.IO) { RecipeStore.all() } }
    var view by remember { mutableStateOf(prefs.view) }
    var grid by remember { mutableStateOf(prefs.grid) }
    var lens by remember { mutableStateOf(prefs.lens) }
    LaunchedEffect(lens) { controller.switchLens(lens) }
    var recording by remember { mutableStateOf(false) }
    var recordStart by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val orientation by gravity.orientation.collectAsStateWithLifecycle()
    val choice = ExerciseChoice.of(drill, recipeId, recipes)

    LaunchedEffect(recording) {
        while (recording) {
            elapsed = System.currentTimeMillis() - recordStart
            delay(250)
        }
    }
    LaunchedEffect(message) {
        if (message != null) { delay(4000); message = null }
    }

    val onResult: (CaptureResult) -> Unit = { r ->
        recording = false
        message = when (r) {
            is CaptureResult.Saved -> {
                val sc = runCatching { com.motcap.capture.Sidecar.fromJson(r.sidecar.readText()) }.getOrNull()
                val analyse = r.media.extension == "mp4" && sc?.drill != Drill.NONE
                if (analyse) PoseScheduler.enqueue(context.applicationContext, r.media, r.sidecar)
                when {
                    !analyse -> "Saved ${r.media.name}"
                    sc?.drill == Drill.NEW_EXERCISE && SendFeature.AVAILABLE ->
                        "Saved. When its skeleton is done, open it in Clips and tap Send for a first look"
                    else -> "Saved ${r.media.name}; analysing"
                }
            }
            is CaptureResult.Failed -> r.message
        }
    }

    val shutter: () -> Unit = {
        val analyze = mode == Mode.ANALYZE
        val recipe = if (analyze) choice.recipe else null
        val settings = CaptureSettings(if (analyze) drill else Drill.NONE, view, grid, controller.lens, recipe?.id, recipe?.rev)
        when {
            // Photos are capture-only: there is nothing to analyse in one frame.
            !analyze && kind == CaptureKind.PHOTO -> controller.takePhoto(settings, onResult)
            recording || controller.isRecording -> controller.stopRecording()
            else -> controller.startRecording(
                settings, withAudio,
                onStarted = { recordStart = System.currentTimeMillis(); elapsed = 0; recording = true },
                onResult = onResult,
            )
        }
    }
    // A Bluetooth/USB shutter remote presses the same button.
    val currentShutter by rememberUpdatedState(shutter)
    LaunchedEffect(remotePresses) { remotePresses.collect { currentShutter() } }

    if (picking) ExerciseSheet(
        choices = ExerciseChoice.all(recipes),
        selected = choice,
        view = view,
        onPick = { c ->
            drill = c.drill; recipeId = c.recipe?.id; view = c.suggestedView
            prefs.drill = c.drill; prefs.recipeId = c.recipe?.id; prefs.view = view
        },
        onView = { view = it; prefs.view = it },
        onDismiss = {
            picking = false
            if (drill == Drill.NEW_EXERCISE) message = when {
                !SendFeature.AVAILABLE -> "New exercise: this build has no Send, so clips stay on the phone"
                !SendFeature.isConfigured(context) -> "New exercise: set the receiver in Clips › ⋮ › Receiver before sending"
                else -> "New exercise: nothing is sent until you tap Send on the clip"
            }
        },
    )

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Full-width preview with the recorded aspect ratio, so the guide covers exactly what is saved.
        Box(
            Modifier.statusBarsPadding().fillMaxWidth().aspectRatio(9f / 16f).align(Alignment.TopCenter),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        controller.bind(lifecycleOwner, this) { err -> message = err }
                    }
                },
            )
            GridOverlay(grid, orientation, Modifier.fillMaxSize())
            TopOverlay(
                orientation, grid, recording, elapsed,
                onGrid = { grid = GridMode.entries[(grid.ordinal + 1) % GridMode.entries.size]; prefs.grid = grid },
                onOpenResult = onOpenResult,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000), Color.Black)))
                .navigationBarsPadding().padding(top = 24.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            message?.let {
                Text(
                    it, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                        .background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            if (!recording) {
                // The second line: which exercise (Analyze), or video or photo (Capture).
                when (mode) {
                    Mode.ANALYZE -> ExerciseButton(choice, view) { picking = true }
                    Mode.CAPTURE -> PillToggle(CaptureKind.entries, kind, { it.label }) { kind = it; prefs.kind = it }
                }
                Spacer(Modifier.height(10.dp))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(Icons.Default.List, "Clips", enabled = !recording, onClick = onOpenClips)
                Shutter(photo = mode == Mode.CAPTURE && kind == CaptureKind.PHOTO, recording = recording, onClick = shutter)
                RoundAction(Icons.Default.Refresh, if (lens == Lens.BACK) "Rear" else "Front", enabled = !recording) {
                    lens = if (lens == Lens.BACK) Lens.FRONT else Lens.BACK; prefs.lens = lens
                }
            }
            Spacer(Modifier.height(10.dp))
            if (!recording) PillToggle(Mode.entries, mode, { it.label }) { mode = it; prefs.mode = it }
            else Spacer(Modifier.height(36.dp))
        }
    }
}

/** Level, grid and recording time over the top of the preview, with the pose job's status line. */
@Composable
private fun TopOverlay(
    orientation: FrameOrientation?, grid: GridMode, recording: Boolean, elapsedMs: Long,
    onGrid: () -> Unit, onOpenResult: (java.io.File) -> Unit, modifier: Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val level = orientation != null && abs(orientation.rollDeg) < 1.0
            val levelText = orientation?.let { "roll %+.1f°  tilt %+.0f°".format(it.rollDeg, it.cameraElevationDeg) } ?: "no level"
            OverlayLabel(levelText, if (level) Color(0xFF7CFC9A) else Color.White)
            if (recording) {
                val s = elapsedMs / 1000
                OverlayLabel("● %d:%02d".format(s / 60, s % 60), Color(0xFFFF5252), bold = true)
            }
            OverlayLabel("Grid: ${grid.label}", Color.White, onClick = onGrid)
        }
        // Tap the analysis line to open that clip's results.
        PoseStatus(onOpen = { onOpenResult(it) })
    }
}

@Composable
private fun OverlayLabel(text: String, color: Color, bold: Boolean = false, onClick: (() -> Unit)? = null) {
    Text(
        text, color = color, fontSize = 13.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(SCRIM)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** The chosen exercise and camera position; opens the picker. */
@Composable
private fun ExerciseButton(choice: ExerciseChoice, view: CameraView, onClick: () -> Unit) {
    Row(
        Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(50)).background(SCRIM)
            .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(start = 18.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            Text(choice.label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${view.label.lowercase()} · ${choice.group.title.lowercase()}", color = Color(0xFFBDBDBD), fontSize = 12.sp, maxLines = 1,
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Change exercise", tint = Color.White)
    }
}

@Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(Color(0x33FFFFFF))
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = label, tint = if (enabled) Color.White else Color.Gray) }
        Text(label, color = if (enabled) Color.LightGray else Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun Shutter(photo: Boolean, recording: Boolean, onClick: () -> Unit) {
    val inner = when {
        photo -> Color.White
        recording -> Color(0xFFFF5252)
        else -> Color(0xFFE53935)
    }
    Box(
        Modifier.size(76.dp).clip(CircleShape).clickable(onClick = onClick)
            .border(4.dp, Color.White, CircleShape).padding(if (recording) 20.dp else 7.dp)
            .clip(if (recording) RoundedCornerShape(6.dp) else CircleShape)
            .background(inner),
    )
}

@Composable
private fun GridOverlay(mode: GridMode, orientation: FrameOrientation?, modifier: Modifier) {
    Canvas(modifier) {
        clipRect {
            for (s in Grid.segments(size.width, size.height, mode, orientation)) {
                drawLine(
                    color = if (s.emphasis) Color(0xFF7CFC9A) else Color(0x99FFFFFF),
                    start = Offset(s.x0, s.y0),
                    end = Offset(s.x1, s.y1),
                    strokeWidth = if (s.emphasis) 3f else 1.5f,
                )
            }
        }
    }
}

