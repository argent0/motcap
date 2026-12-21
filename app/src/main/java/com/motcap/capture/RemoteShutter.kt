package com.motcap.capture

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Bluetooth (or USB) camera remotes act as a keyboard. Cheap ones send volume-up, some
 * volume-down or Enter, and a few send both at once. Any of these keys presses the shutter;
 * presses closer together than [debounceMs] count once.
 */
class RemoteShutter(private val debounceMs: Long = DEFAULT_DEBOUNCE_MS) {
    private var lastFire = Long.MIN_VALUE / 2
    private val _presses = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val presses: SharedFlow<Unit> = _presses.asSharedFlow()

    /**
     * Feed every key event here. Returns true when the key is a shutter key, so the caller
     * swallows it (otherwise volume keys would change the volume).
     */
    fun onKey(keyCode: Int, action: Int, repeatCount: Int, eventTimeMs: Long): Boolean {
        if (keyCode !in KEYS) return false
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0 && accept(eventTimeMs)) {
            _presses.tryEmit(Unit)
        }
        return true
    }

    /** True when a press at [timeMs] is far enough from the previous accepted one. */
    fun accept(timeMs: Long): Boolean {
        if (timeMs - lastFire < debounceMs) return false
        lastFire = timeMs
        return true
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 700L
        val KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_CAMERA,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_HEADSETHOOK,
        )
    }
}
