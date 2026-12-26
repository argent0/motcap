package com.motcap.upload

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motcap.analysis.ClipPath
import com.motcap.diag.FieldLog
import com.motcap.results.Clip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Results made elsewhere, fetched from the receiver when asked: in the developer build only. */
object ResultsFeature {
    const val AVAILABLE = true

    class State(private val clip: Clip) {
        var overlay by mutableStateOf<ClipPath?>(null)
        /** Goes up with every successful fetch. */
        var fetches by mutableStateOf(0)
        var busy by mutableStateOf(false)
        var problem by mutableStateOf<String?>(null)

        fun fetch(context: Context, scope: CoroutineScope) {
            if (busy) return
            val base = ClipUpload.baseUrl(ClipUpload.server(context))
            if (base == null) { problem = "Set the receiver first: Clips › menu › Receiver"; return }
            busy = true; problem = null
            scope.launch {
                try {
                    overlay = withContext(Dispatchers.IO) { ClipOverlay.fetch(base, clip.video) { ClipUpload.authorize(it, context) } }
                    fetches++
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

    /** "Get results" on a sent clip that has none yet, and how the fetch goes. */
    @Composable fun Panel(state: State, clip: Clip) {
        if (!state.busy && state.problem == null && (state.overlay != null || !SendFeature.isSent(clip))) return
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state.busy) "Getting the results…" else state.problem ?: "Sent. Get the results when they are ready.",
                color = if (state.problem != null && !state.busy) Color(0xFFFF8A80) else Color.LightGray, fontSize = 13.sp, modifier = Modifier.weight(1f),
            )
            OutlinedButton(enabled = !state.busy, onClick = { state.fetch(context, scope) }) { Text("Get results") }
        }
    }
}
