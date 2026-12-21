package com.motcap

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import com.motcap.capture.RemoteShutter
import com.motcap.ui.CameraScreen

class MainActivity : ComponentActivity() {
    private val remote = RemoteShutter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The phone sits on the ground through a whole set; keep the screen on.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CameraScreen(remote.presses)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            Log.i(TAG, "key ${KeyEvent.keyCodeToString(event.keyCode)} from ${event.device?.name}")
        }
        if (remote.onKey(event.keyCode, event.action, event.repeatCount, event.eventTime)) return true
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val TAG = "RemoteShutter"
    }
}
