package com.motcap.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The user build works on the phone alone: no Send, no upload code, no network permission. */
class UserBuildTest {
    @Test fun sendIsLeftOut() {
        assertFalse(SendFeature.AVAILABLE)
        assertFalse(ResultsFeature.AVAILABLE)
        for (cls in listOf("com.motcap.upload.ClipUpload", "com.motcap.upload.UploadWorker", "com.motcap.upload.ClipOverlay", "com.motcap.ui.ReceiverDialogKt")) {
            assertTrue("$cls is in the user build", runCatching { Class.forName(cls) }.isFailure)
        }
    }

    @Test fun manifestRemovesInternet() {
        // Unit tests run in the app module's folder.
        val m = File("src/user/AndroidManifest.xml").readText()
        assertTrue(m, m.contains("android.permission.INTERNET\" tools:node=\"remove\""))
        assertEquals(-1, m.indexOf("networkSecurityConfig"))
    }
}
