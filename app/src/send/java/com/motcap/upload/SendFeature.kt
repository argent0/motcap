package com.motcap.upload

import androidx.compose.runtime.Composable
import com.motcap.results.Clip
import com.motcap.ui.SendDialog
import com.motcap.ui.SendManyDialog

/** Send to the desktop receiver: built in (see `motcap.send` in app/build.gradle.kts). */
object SendFeature {
    const val AVAILABLE = true
    fun isSent(clip: Clip): Boolean = ClipUpload.sentFile(clip).exists()
    @Composable fun Dialog(clip: Clip, onClose: () -> Unit) = SendDialog(clip, onClose)
    @Composable fun ManyDialog(day: String, clips: List<Clip>, onClose: () -> Unit) = SendManyDialog(day, clips, onClose)
}
