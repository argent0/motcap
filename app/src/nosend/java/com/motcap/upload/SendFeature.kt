package com.motcap.upload

import androidx.compose.runtime.Composable
import com.motcap.results.Clip

/** Send to the desktop receiver: left out of this build (`-Pmotcap.send=false`). */
object SendFeature {
    const val AVAILABLE = false
    fun isSent(clip: Clip): Boolean = false
    @Composable fun Dialog(clip: Clip, onClose: () -> Unit) {}
    @Composable fun ManyDialog(day: String, clips: List<Clip>, onClose: () -> Unit) {}
}
