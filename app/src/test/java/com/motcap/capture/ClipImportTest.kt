package com.motcap.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ClipImportTest {
    private val zone = ZoneId.of("America/Argentina/Buenos_Aires")

    @Test fun filmingTimeIsLocal() {
        assertEquals(LocalDateTime.of(2026, 12, 21, 22, 30, 5), ClipImport.filmedAt("20261222T013005.000Z", zone))
    }

    @Test fun missingOrEmptyDatesAreNotUsed() {
        for (d in listOf(null, "", "nonsense", "19040101T000000.000Z", "19700101T000000.000Z")) assertNull(d, ClipImport.filmedAt(d, zone))
    }

    @Test fun olderSidecarsAreNotImported() {
        val sc = Sidecar(
            appVersion = "0", kind = CaptureKind.VIDEO, mediaFile = "a.mp4", drill = Drill.NONE, cameraView = CameraView.SIDE,
            gridMode = GridMode.OFF, startedAt = "2026-12-21T22:30:05-03:00", device = DeviceInfo("a", "b", 36),
            media = MediaInfo(1920, 1080, 90), gravity = GravityBlock.of("none", emptyList()), imported = true,
        )
        assertTrue(Sidecar.fromJson(sc.toJson()).imported)
        assertFalse(Sidecar.fromJson(sc.toJson().replace(Regex(",\\s*\"imported\": true"), "")).imported)
    }
}
