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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.FilterChip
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

private enum class Mode { VIDEO, PHOTO }

/** Default camera position per drill, from how the existing footage was filmed. */
private fun defaultView(drill: Drill) = when (drill) {
    Drill.PULL_UP -> CameraView.BACK
    Drill.PUSH_UP -> CameraView.SIDE
    Drill.TANGO_WALK -> CameraView.SIDE
    // The ring circles analysis measures wrist separation across the image: face the camera.
    Drill.RING_CIRCLES -> CameraView.TOWARD
    // Elbow, hip and forearm angles of a pike push-up are read side-on.
    Drill.PIKE_PUSH_UP -> CameraView.SIDE
    // Thigh height reads the same from the front; arms and shoulders are both in view.
    Drill.RING_LEG_RAISE -> CameraView.TOWARD
    Drill.NEW_EXERCISE -> CameraView.SIDE
    Drill.RECIPE -> CameraView.SIDE
}

/** One chip of the drill picker: a built-in drill, or a form recipe from the receiver. */
private data class DrillChoice(val drill: Drill, val recipe: FormRecipe? = null) {
    val label: String get() = recipe?.name ?: drill.label
    val view: CameraView get() = when (recipe?.view) {
        "side" -> CameraView.SIDE
        "toward" -> CameraView.TOWARD
        "back" -> CameraView.BACK
        else -> defaultView(drill)
    }
}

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
            Text("motcap needs the camera to record.", color = Color.White)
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

    DisposableEffect(Unit) {
        gravity.start()
        onDispose {
            controller.stopRecording()
            gravity.stop()
        }
    }

    var drill by rememberSaveable { mutableStateOf(Drill.PULL_UP) }
    var recipeId by rememberSaveable { mutableStateOf<String?>(null) }
    // Form recipes fetched from the receiver (Clips › Receiver), read each time the camera opens.
    var recipes by remember { mutableStateOf<List<FormRecipe>>(emptyList()) }
    LaunchedEffect(Unit) { recipes = withContext(Dispatchers.IO) { RecipeStore.all() } }
    var view by rememberSaveable { mutableStateOf(defaultView(Drill.PULL_UP)) }
    var grid by rememberSaveable { mutableStateOf(GridMode.THIRDS) }
    var mode by rememberSaveable { mutableStateOf(Mode.VIDEO) }
    var lens by rememberSaveable { mutableStateOf(Lens.BACK) }
    LaunchedEffect(lens) { controller.switchLens(lens) }
    var recording by remember { mutableStateOf(false) }
    var recordStart by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf<String?>(null) }
    val orientation by gravity.orientation.collectAsStateWithLifecycle()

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
                if (r.media.extension == "mp4") PoseScheduler.enqueue(context.applicationContext, r.media, r.sidecar)
                "Saved ${r.media.name} + ${r.sidecar.name}"
            }
            is CaptureResult.Failed -> r.message
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        // Preview box has the recorded aspect ratio, so the guide covers exactly what is saved.
        // The preview takes the space the controls leave, so every control row stays on screen.
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(9f / 16f, matchHeightConstraintsFirst = true)) {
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
            Column(Modifier.align(Alignment.TopCenter)) {
                StatusBar(orientation, recording, elapsed, Modifier)
                // Tap the analysis line to open that clip's results.
                PoseStatus(onOpen = { onOpenResult(it) })
            }
            message?.let {
                Text(
                    it,
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(6.dp)).padding(8.dp),
                )
            }
        }

        }

        val shutter: () -> Unit = {
            val recipe = if (drill == Drill.RECIPE) recipes.firstOrNull { it.id == recipeId } else null
            val settings = CaptureSettings(drill, view, grid, controller.lens, recipe?.id, recipe?.rev)
            when {
                mode == Mode.PHOTO -> controller.takePhoto(settings, onResult)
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

        Controls(
            choices = Drill.entries.filter { it != Drill.RECIPE }.map { DrillChoice(it) } + recipes.map { DrillChoice(Drill.RECIPE, it) },
            choice = DrillChoice(drill, if (drill == Drill.RECIPE) recipes.firstOrNull { it.id == recipeId } else null),
            view = view, grid = grid, mode = mode, locked = recording,
            onDrill = { c ->
                drill = c.drill; recipeId = c.recipe?.id; view = c.view
                if (c.drill == Drill.NEW_EXERCISE) message = when {
                    !SendFeature.AVAILABLE -> "New exercise: this build has no Send, so clips stay on the phone"
                    !SendFeature.isConfigured(context) -> "New exercise: set the receiver under Clips › Receiver first"
                    else -> "New exercise: each clip goes to the receiver after its skeleton is done"
                }
            },
            onView = { view = it },
            onGrid = { grid = it },
            onMode = { mode = it },
            lens = lens,
            onLens = { lens = it },
            onClips = onOpenClips,
            recording = recording,
            onShutter = shutter,
        )
    }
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

@Composable
private fun StatusBar(orientation: FrameOrientation?, recording: Boolean, elapsedMs: Long, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().background(Color(0x66000000)).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val levelText = orientation?.let {
            "roll %+.1f°  tilt %+.0f°".format(it.rollDeg, it.cameraElevationDeg)
        } ?: "no gravity sensor"
        val level = orientation != null && abs(orientation.rollDeg) < 1.0
        Text(levelText, color = if (level) Color(0xFF7CFC9A) else Color.White, fontSize = 13.sp)
        if (recording) {
            val s = elapsedMs / 1000
            Text("● %d:%02d".format(s / 60, s % 60), color = Color(0xFFFF5252), fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

@Composable
private fun Controls(
    choices: List<DrillChoice>, choice: DrillChoice, view: CameraView, grid: GridMode, mode: Mode, locked: Boolean, recording: Boolean,
    onDrill: (DrillChoice) -> Unit, onView: (CameraView) -> Unit, onGrid: (GridMode) -> Unit, onMode: (Mode) -> Unit,
    onShutter: () -> Unit,
    lens: Lens, onLens: (Lens) -> Unit,
    onClips: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        ChipRow("Drill", choices, choice, { it.label }, onDrill, enabled = !locked)
        ChipRow("View", CameraView.entries, view, { it.label }, onView, enabled = !locked)
        ChipRow("Grid", GridMode.entries, grid, { it.label }, onGrid, enabled = true)
        ChipRow("Camera", Lens.entries, lens, { it.label }, onLens, enabled = !locked)
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeLabel("Video", mode == Mode.VIDEO, enabled = !locked) { onMode(Mode.VIDEO) }
            Shutter(mode, recording, onShutter)
            ModeLabel("Photo", mode == Mode.PHOTO, enabled = !locked) { onMode(Mode.PHOTO) }
            ModeLabel("Clips", false, enabled = !locked) { onClips() }
        }
    }
}

@Composable
private fun <T> ChipRow(
    title: String, items: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit, enabled: Boolean,
) {
    // Scrolls sideways when the chips don't fit (four drills on a narrow phone).
    Row(
        Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(end = 2.dp))
        for (item in items) {
            FilterChip(
                selected = item == selected,
                onClick = { onPick(item) },
                enabled = enabled,
                label = { Text(label(item), fontSize = 12.sp) },
            )
        }
    }
}

@Composable
private fun ModeLabel(text: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (active) Color(0xFFFFD54F) else Color.LightGray,
        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = enabled, onClick = onClick).padding(12.dp),
    )
}

@Composable
private fun Shutter(mode: Mode, recording: Boolean, onClick: () -> Unit) {
    val inner = when {
        mode == Mode.PHOTO -> Color.White
        recording -> Color(0xFFFF5252)
        else -> Color(0xFFE53935)
    }
    Box(
        Modifier.size(72.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
            .clip(if (recording) RoundedCornerShape(8.dp) else CircleShape)
            .background(inner).clickable(onClick = onClick),
    )
}
