package com.motcap.upload

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipUploadTest {
    @Test fun addressGetsSchemeAndDefaultPort() {
        assertEquals("http://192.168.1.20:8765", ClipUpload.baseUrl("192.168.1.20"))
        assertEquals("http://192.168.1.20:8765", ClipUpload.baseUrl(" 192.168.1.20/ "))
        assertEquals("http://192.168.1.20:9000", ClipUpload.baseUrl("192.168.1.20:9000"))
        assertEquals("http://desk.local:8765", ClipUpload.baseUrl("http://desk.local"))
        assertEquals("https://example.org", ClipUpload.baseUrl("https://example.org"))
    }

    @Test fun badAddressesAreRefused() {
        assertNull(ClipUpload.baseUrl(""))
        assertNull(ClipUpload.baseUrl("192.168. 0.6"))
        assertNull(ClipUpload.baseUrl("ftp://x"))
    }

    @Test fun tailscaleHostNamesAreAddresses() {
        assertEquals("http://homeserver:8765", ClipUpload.baseUrl("homeserver"))
        assertEquals("http://100.64.0.1:8765", ClipUpload.baseUrl("100.64.0.1"))
    }

    @Test fun mobileDataSwitchPicksTheNetwork() {
        assertEquals(NetworkType.CONNECTED, ClipUpload.networkFor(onMobile = true))
        assertEquals(NetworkType.UNMETERED, ClipUpload.networkFor(onMobile = false))
    }

    @Test fun pingTellsWhetherThePhoneIsPaired() {
        assertEquals(true, ClipUpload.pairedIn("""{"app": "motcap-receiver", "version": 2, "paired": true}"""))
        assertEquals(false, ClipUpload.pairedIn("""{"app": "motcap-receiver", "version": 2, "paired": false}"""))
        assertNull(ClipUpload.pairedIn("""{"app": "motcap-receiver", "version": 2, "paired": null}"""))
        // Version 1 receivers have no keys.
        assertNull(ClipUpload.pairedIn("""{"app": "motcap-receiver", "version": 1}"""))
    }
}
