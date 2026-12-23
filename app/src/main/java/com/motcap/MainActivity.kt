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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.motcap.capture.RemoteShutter
import com.motcap.diag.FieldLog
import com.motcap.ui.CameraScreen
import com.motcap.ui.ClipsScreen
import com.motcap.ui.ResultScreen
import java.io.File

class MainActivity : ComponentActivity() {
    private val remote = RemoteShutter()

    /** The remote only acts as a shutter on the camera screen; elsewhere volume keys work normally. */
    private var onCamera = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The phone sits on the ground through a whole set; keep the screen on.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: filesDir
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                // "camera", "clips", or the path of the video whose results are open.
                var screen by rememberSaveable { mutableStateOf("camera") }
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
                    "clips" -> ClipsScreen(root, onOpen = { screen = it.absolutePath }, onBack = { screen = "camera" })
                    // A photo from Capture mode opens full screen; a video opens its player and results.
                    else -> if (File(screen).extension.lowercase() in setOf("jpg", "jpeg")) com.motcap.ui.PhotoScreen(File(screen), onBack = { screen = "clips" })
                    else ResultScreen(File(screen), onBack = { screen = "clips" })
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
