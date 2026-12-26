package com.motcap.upload

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import com.motcap.ui.OverlayPanel
import com.motcap.ui.PathOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Results made elsewhere, fetched from the receiver when asked: in the developer build only. */
object ResultsFeature {
    const val AVAILABLE = true

    class State(private val clip: Clip) {
        var overlay by mutableStateOf<ClipOverlay?>(null)
        var show by mutableStateOf(true)
        var busy by mutableStateOf(false)
        var problem by mutableStateOf<String?>(null)

        /** The fetched path is on the video, in place of the skeleton. */
        val visible: Boolean get() = overlay != null && show
        /** Where the first rep starts, seconds. */
        val start: Double? get() = overlay?.legs?.first()?.t0

        fun fetch(context: Context, scope: CoroutineScope) {
            if (busy) return
            val base = ClipUpload.baseUrl(ClipUpload.server(context))
            if (base == null) { problem = "Set the receiver first: Clips › menu › Receiver"; return }
            busy = true; problem = null
            scope.launch {
                try {
                    overlay = withContext(Dispatchers.IO) { ClipOverlay.fetch(base, clip.video) { ClipUpload.authorize(it, context) } }
                    show = true
                    FieldLog.i("results", "fetched ${clip.stem} from $base: ${overlay?.legs?.size} legs")
                } catch (e: IOException) {
                    problem = e.message ?: e.javaClass.simpleName
                    FieldLog.w("results", "fetch ${clip.stem} from $base: ${e.javaClass.simpleName}: ${e.message}")
                } finally { busy = false }
            }
        }

        suspend fun load() { overlay = withContext(Dispatchers.IO) { ClipOverlay.load(clip.video) } }
    }

    @Composable fun rememberState(clip: Clip): State {
        val s = remember(clip.video) { State(clip) }
        LaunchedEffect(s) { s.load() }
        return s
    }

    /** The path over the video. */
    @Composable fun Overlay(state: State, tNow: Double, modifier: Modifier) {
        state.overlay?.let { PathOverlay(it, tNow, modifier) }
    }

    /** "Get results" on a sent clip, then the numbers. True in [State.visible] means it takes the results' place. */
    @Composable fun Panel(state: State, clip: Clip, tNow: Double, seek: (Double) -> Unit) = OverlayPanel(state, SendFeature.isSent(clip), tNow, seek)
}
