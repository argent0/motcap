package com.motcap.upload

import android.content.Context
import androidx.compose.runtime.Composable
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import com.motcap.ui.ReceiverDialog
import com.motcap.ui.SendDialog
import com.motcap.ui.SendManyDialog

/** Send to the desktop receiver: built in (see `motcap.send` in app/build.gradle.kts). */
object SendFeature {
    const val AVAILABLE = true
    fun isSent(clip: Clip): Boolean = ClipUpload.sentFile(clip).exists()
    @Composable fun Dialog(clip: Clip, onClose: () -> Unit) = SendDialog(clip, onClose)
    @Composable fun ManyDialog(day: String, clips: List<Clip>, onClose: () -> Unit) = SendManyDialog(day, clips, onClose)
    /** Receiver address, pairing check, mobile data for New clips, recipe updates. */
    @Composable fun SettingsDialog(onClose: () -> Unit) = ReceiverDialog(onClose)

    /** A receiver address is set, so New exercise clips can go out on their own. */
    fun isConfigured(context: Context): Boolean = ClipUpload.baseUrl(ClipUpload.server(context)) != null

    /** Queue a New exercise clip for the receiver's inbox (after its pose job). */
    fun autoSend(context: Context, clip: Clip) {
        val server = ClipUpload.server(context)
        if (ClipUpload.baseUrl(server) == null) {
            FieldLog.w("upload", "new exercise ${clip.video.name} not sent: no receiver address set")
            return
        }
        ClipUpload.enqueue(context, clip, server)
    }
}
