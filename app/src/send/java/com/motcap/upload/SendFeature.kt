package com.motcap.upload

import androidx.compose.runtime.Composable
import com.motcap.results.Clip
import com.motcap.ui.SendDialog

/** Send to the desktop receiver: built in (see `motcap.send` in app/build.gradle.kts). */
object SendFeature {
    const val AVAILABLE = true
    fun isSent(clip: Clip): Boolean = ClipUpload.sentFile(clip).exists()
    @Composable fun Dialog(clip: Clip, onClose: () -> Unit) = SendDialog(clip, onClose)
}
