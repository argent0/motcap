package com.motcap.capture

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteShutterTest {
    private val down = KeyEvent.ACTION_DOWN
    private val up = KeyEvent.ACTION_UP

    @Test fun volumeAndEnterAreShutterKeysOthersPassThrough() {
        val r = RemoteShutter()
        assertTrue(r.onKey(KeyEvent.KEYCODE_VOLUME_UP, down, 0, 1000))
        assertTrue(r.onKey(KeyEvent.KEYCODE_ENTER, up, 0, 1001))
        assertFalse(r.onKey(KeyEvent.KEYCODE_BACK, down, 0, 5000))
    }

    @Test fun debounceMergesRemotesThatSendTwoKeys() {
        val r = RemoteShutter(debounceMs = 700)
        assertTrue(r.accept(10_000))   // volume-up
        assertFalse(r.accept(10_020))  // Enter from the same press
        assertTrue(r.accept(12_000))   // next press: stop
    }

    @Test fun firstPressIsAcceptedAtAnyClock() {
        assertTrue(RemoteShutter().accept(0))
        assertEquals(700L, RemoteShutter.DEFAULT_DEBOUNCE_MS)
    }
}
