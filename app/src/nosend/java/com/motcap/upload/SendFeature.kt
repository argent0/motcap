package com.motcap.upload

import android.content.Context
import androidx.compose.runtime.Composable
import com.motcap.diag.FieldLog
import com.motcap.results.Clip

/** Send to the desktop receiver: left out of this build (`-Pmotcap.send=false`). */
object SendFeature {
    const val AVAILABLE = false
    fun isSent(clip: Clip): Boolean = false
    @Composable fun Dialog(clip: Clip, onClose: () -> Unit) {}
    @Composable fun ManyDialog(day: String, clips: List<Clip>, onClose: () -> Unit) {}
    @Composable fun SettingsDialog(onClose: () -> Unit) {}
    fun isConfigured(context: Context): Boolean = false
    fun autoSend(context: Context, clip: Clip) {
        FieldLog.i("upload", "new exercise ${clip.video.name} kept on the phone: this build has no Send")
    }
}
