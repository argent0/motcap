package com.motcap.upload

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.motcap.results.Clip
import kotlinx.coroutines.CoroutineScope

/** Results from the receiver: left out of the user build (user flavor). */
object ResultsFeature {
    const val AVAILABLE = false

    class State {
        val visible: Boolean get() = false
        val start: Double? get() = null
        fun fetch(context: Context, scope: CoroutineScope) {}
    }

    private val none = State()
    @Composable fun rememberState(clip: Clip): State = none
    @Composable fun Overlay(state: State, tNow: Double, modifier: Modifier) {}
    @Composable fun Panel(state: State, clip: Clip, tNow: Double, seek: (Double) -> Unit) {}
}
