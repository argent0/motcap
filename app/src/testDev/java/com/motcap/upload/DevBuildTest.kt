package com.motcap.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The developer build has everything the user build has, plus Send and the receiver. */
class DevBuildTest {
    @Test fun sendIsBuiltIn() {
        assertTrue(SendFeature.AVAILABLE)
        Class.forName("com.motcap.upload.UploadWorker")
        Class.forName("com.motcap.ui.ReceiverDialogKt")
    }

    @Test fun sendsToHomeserverUnlessToldOtherwise() {
        assertEquals("homeserver", ClipUpload.DEFAULT_SERVER)
        assertEquals("http://homeserver:8765", ClipUpload.baseUrl(ClipUpload.DEFAULT_SERVER))
    }

    @Test fun manifestAsksForTheNetwork() {
        val m = File("src/dev/AndroidManifest.xml").readText()
        assertTrue(m, m.contains("android.permission.INTERNET\" />"))
    }
}
