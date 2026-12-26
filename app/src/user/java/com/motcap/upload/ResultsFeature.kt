package com.motcap.upload

import android.content.Context
import androidx.compose.runtime.Composable
import com.motcap.analysis.ClipPath
import com.motcap.results.Clip
import kotlinx.coroutines.CoroutineScope

/** Results from the receiver: left out of the user build (user flavor). */
object ResultsFeature {
    const val AVAILABLE = false

    class State {
        val overlay: ClipPath? get() = null
        val fetches: Int get() = 0
        fun fetch(context: Context, scope: CoroutineScope) {}
    }

    private val none = State()
    @Composable fun rememberState(clip: Clip): State = none
    @Composable fun Panel(state: State, clip: Clip) {}
}
