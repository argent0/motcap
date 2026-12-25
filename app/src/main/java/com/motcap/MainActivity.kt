package com.motcap

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.motcap.capture.ClipImport
import com.motcap.capture.RemoteShutter
import com.motcap.diag.FieldLog
import com.motcap.ui.CameraScreen
import com.motcap.ui.ClipsScreen
import com.motcap.ui.ResultScreen
import java.io.File
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val remote = RemoteShutter()

    /** The remote only acts as a shutter on the camera screen; elsewhere volume keys work normally. */
    private var onCamera = true

    private val root: File get() = getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: filesDir

    /** What the import dialog says; null when nothing is being copied. */
    private var importing by mutableStateOf<String?>(null)
    /** Where to go once an import is done: the clip, or the list after several. */
    private var openNext by mutableStateOf<String?>(null)
    private var clipsVersion by mutableIntStateOf(0)

    // Android's photo picker: Google Photos included, and no access to the rest of the gallery.
    private val picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { importAll(it) }

    private fun importAll(uris: List<android.net.Uri>) {
        if (uris.isEmpty() || importing != null) return
        importing = ""
        lifecycleScope.launch {
            val done = ArrayList<File>()
            val failed = ArrayList<String>()
            for ((i, uri) in uris.withIndex()) {
                val which = if (uris.size > 1) "${i + 1} of ${uris.size}" else ""
                importing = which
                withContext(Dispatchers.IO) {
                    runCatching { ClipImport.copy(applicationContext, uri, root) { p -> importing = "$which ${(p * 100).toInt()}%".trim() } }
                }.onSuccess { done += it }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    FieldLog.e("import", "import failed", it)
                    failed += it.message ?: it.javaClass.simpleName
                }
            }
            importing = null
            clipsVersion++
            if (done.isNotEmpty()) openNext = done.singleOrNull()?.absolutePath ?: "clips"
            if (failed.isNotEmpty()) android.widget.Toast.makeText(
                this@MainActivity, "${failed.size} not imported: ${failed.first()}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Videos handed over by another app's Share. */
    private fun sharedVideos(intent: android.content.Intent?): List<android.net.Uri> = when (intent?.action) {
        android.content.Intent.ACTION_SEND -> listOfNotNull(
            androidx.core.content.IntentCompat.getParcelableExtra(intent, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java))
        android.content.Intent.ACTION_SEND_MULTIPLE ->
            androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
        else -> emptyList()
    }.filter { it.scheme == "content" } // never a path another app names

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        importAll(sharedVideos(intent))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The phone sits on the ground through a whole set; keep the screen on.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = root
        val shared = sharedVideos(intent)
        if (savedInstanceState == null) importAll(shared)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                // "camera", "clips", or the path of the video whose results are open.
                var screen by rememberSaveable { mutableStateOf(if (shared.isEmpty()) "camera" else "clips") }
                androidx.compose.runtime.LaunchedEffect(openNext) { openNext?.let { screen = it; openNext = null } }
                onCamera = screen == "camera"
                androidx.compose.runtime.LaunchedEffect(screen) {
                    FieldLog.i("ui", "screen ${if (screen.startsWith("/")) "open " + File(screen).name else screen}")
                }
                BackHandler(enabled = screen != "camera") {
                    screen = if (screen == "clips") "camera" else "clips"
                }
                when (screen) {
                    "camera" -> CameraScreen(
                        remotePresses = remote.presses,
                        onOpenClips = { screen = "clips" },
                        onOpenResult = { screen = it.absolutePath },
                    )
                    "clips" -> ClipsScreen(root, onOpen = { screen = it.absolutePath }, onBack = { screen = "camera" }, version = clipsVersion,
                        onImport = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) })
                    // A photo from Capture mode opens full screen; a video opens its player and results.
                    else -> if (File(screen).extension.lowercase() in setOf("jpg", "jpeg")) com.motcap.ui.PhotoScreen(File(screen), onBack = { screen = "clips" })
                    else ResultScreen(File(screen), onBack = { screen = "clips" })
                }
                importing?.let { progress ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {}, confirmButton = {},
                        title = { androidx.compose.material3.Text("Importing…") },
                        text = { androidx.compose.material3.Text("$progress\nA video that is only online is downloaded first.".trim()) },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        FieldLog.i("app", "foreground; ${FieldLog.status(this)}")
    }

    override fun onStop() {
        FieldLog.i("app", "background")
        FieldLog.captureLogcat("app to background")
        super.onStop()
    }

    // Activity.dispatchKeyEvent is public; lint trips on ComponentActivity's restricted override.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            Log.i(TAG, "key ${KeyEvent.keyCodeToString(event.keyCode)} from ${event.device?.name}")
        }
        if (onCamera && remote.onKey(event.keyCode, event.action, event.repeatCount, event.eventTime)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                FieldLog.i("remote", "shutter key ${KeyEvent.keyCodeToString(event.keyCode)} from ${event.device?.name}")
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val TAG = "RemoteShutter"
    }
}
