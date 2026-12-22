package com.motcap.upload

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
}
