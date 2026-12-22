package com.motcap.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class SidecarTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun video(samples: List<GravitySample>) = Sidecar(
        appVersion = "0.1.0",
        kind = CaptureKind.VIDEO,
        mediaFile = "20261220_201500.mp4",
        drill = Drill.TANGO_WALK,
        cameraView = CameraView.TOWARD,
        gridMode = GridMode.LEVEL,
        startedAt = "2026-12-20T20:15:00-03:00",
        durationS = 12.345,
        device = DeviceInfo("samsung", "SM-S000", 36),
        media = MediaInfo(1920, 1080, 90, 30),
        gravity = GravityBlock.of("gravity", samples),
    )

    @Test fun roundTripsAndUsesSnakeCaseNames() {
        val samples = listOf(GravitySample(0.0, 0f, 9.81f, 0f), GravitySample(0.1, 0f, 9.81f, 0f))
        val s = video(samples)
        val text = s.toJson()
        for (key in listOf("\"schema_version\": 1", "\"drill\": \"tango_walk\"", "\"camera_view\": \"toward\"",
            "\"grid_mode\": \"level\"", "\"kind\": \"video\"", "\"target_fps\": 30", "\"rotation_degrees\": 90",
            "\"image_down\"", "\"camera_elevation_deg\"", "\"t_s\"")) {
            assertTrue("missing $key in\n$text", text.contains(key))
        }
        assertEquals(s, Sidecar.fromJson(text))
    }

    @Test fun lensIsSavedAndOldFilesMeanBackCamera() {
        val front = video(emptyList()).copy(lens = Lens.FRONT)
        val text = front.toJson()
        assertTrue(text.contains("\"lens\": \"front\""))
        assertEquals(Lens.FRONT, Sidecar.fromJson(text).lens)
        val old = text.replace(",\n    \"lens\": \"front\"", "")
        assertTrue(!old.contains("lens"))
        assertEquals(Lens.BACK, Sidecar.fromJson(old).lens)
    }

    @Test fun recipeDrillsNameTheirRecipeAndOldFilesHaveNone() {
        val r = video(emptyList()).copy(drill = Drill.RECIPE, recipe = "ring_row", recipeRev = 2)
        val text = r.toJson()
        assertTrue(text, text.contains("\"drill\": \"recipe\"") && text.contains("\"recipe\": \"ring_row\"") && text.contains("\"recipe_rev\": 2"))
        assertEquals(r, Sidecar.fromJson(text))
        val old = video(emptyList()).toJson().replace(",\n    \"recipe\": null", "").replace(",\n    \"recipe_rev\": null", "")
        assertTrue(old, !old.contains("recipe"))
        assertNull(Sidecar.fromJson(old).recipe)
        assertTrue(video(emptyList()).copy(drill = Drill.NEW_EXERCISE).toJson().contains("\"drill\": \"new_exercise\""))
    }

    @Test fun captureOnlyClipsAndChangedExercisesRoundTrip() {
        val none = video(emptyList()).copy(drill = Drill.NONE)
        assertTrue(none.toJson().contains("\"drill\": \"none\""))
        assertEquals(none, Sidecar.fromJson(none.toJson()))
        // "Analyze as…" keeps what the clip was recorded as.
        val changed = none.copy(drill = Drill.PIKE_PUSH_UP, drillRecorded = Drill.NONE)
        val text = changed.toJson()
        assertTrue(text, text.contains("\"drill_recorded\": \"none\""))
        assertEquals(changed, Sidecar.fromJson(text))
        // Files from before have no drill_recorded.
        val old = video(emptyList()).toJson().replace(",\n    \"drill_recorded\": null", "")
        assertTrue(old, !old.contains("drill_recorded"))
        assertNull(Sidecar.fromJson(old).drillRecorded)
    }

        @Test fun summaryComesFromTheSamples() {
        val summary = video(listOf(GravitySample(0.0, 0f, 9.81f, 0f))).gravity.summary
        assertNotNull(summary)
        assertEquals(listOf(0.0, 1.0), summary!!.imageDown)
        assertEquals(0.0, summary.rollDeg, 1e-9)
        assertEquals(0.0, summary.spreadDeg, 1e-9)
    }

    @Test fun noSamplesMeansNoSummary() {
        val s = video(emptyList())
        assertNull(s.gravity.summary)
        assertEquals(s, Sidecar.fromJson(s.toJson()))
    }

    @Test fun namingMatchesDesktopStemsAndAvoidsClashes() {
        val now = LocalDateTime.of(2026, 12, 20, 20, 15, 0)
        val dir = CaptureNaming.sessionDir(tmp.root, now)
        assertEquals(File(tmp.root, "sessions/2026-12-20"), dir)
        dir.mkdirs()
        assertEquals("20261220_201500", CaptureNaming.stem(dir, now))
        File(dir, "20261220_201500.mp4").writeText("x")
        assertEquals("20261220_201500_2", CaptureNaming.stem(dir, now))
        assertEquals(File(dir, "20261220_201500.json"), CaptureNaming.sidecarFor(File(dir, "20261220_201500.mp4")))
    }
}
