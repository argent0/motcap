package com.motcap.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseFileTest {
    private val names = PoseFile.BLAZEPOSE_33
    private fun frame(t: Double, shoulderY: Float?, vis: Float = 0.9f) = PoseFrame(
        t = t,
        xy = shoulderY?.let { y -> List(names.size * 3) { i -> if (i % 3 == 2) vis else if (i % 3 == 1) y else 100f } },
    )

    @Test fun blazePoseNamesCoverTheRecipeLandmarks() {
        assertEquals(33, names.size)
        for (side in listOf("left", "right")) for (p in listOf("shoulder", "elbow", "wrist", "hip", "knee", "ankle", "heel")) {
            assertTrue("${side}_$p", "${side}_$p" in names)
        }
        assertEquals(11, names.indexOf("left_shoulder")) // MediaPipe model order
        assertEquals(32, names.indexOf("right_foot_index"))
    }

    @Test fun roundTripsAndBuildsTracksWithGaps() {
        val file = PoseFile(
            model = "mediapipe/pose_landmarker_heavy", delegate = "gpu", width = 1080, height = 1920,
            rotationDegrees = 90, sampleFps = 15.0, landmarkNames = names,
            frames = listOf(frame(0.0, 500f), frame(1 / 15.0, null), frame(2 / 15.0, 520f, vis = 0.1f)),
            timing = PoseTiming(10.0, 300, 150, 140, 4.0, 6.0, 12.0),
        )
        val back = PoseFile.fromJson(file.toJson())
        assertEquals(file, back)
        assertEquals(1.2, back.timing!!.realtimeFactor, 1e-12)

        val all = back.toTracks()
        val ls = all["left_shoulder"]
        assertEquals(500.0, ls.y[0], 0.0)
        assertTrue(ls.y[1].isNaN())
        assertEquals(520.0, ls.y[2], 0.0)
        assertEquals(15.0, all.fps, 1e-9)

        val confident = back.toTracks(minVisibility = 0.5f)
        assertTrue(confident["left_shoulder"].y[2].isNaN())
    }

    @Test fun builtInRecipesRunOnBlazePoseTracks() {
        // A synthetic pull-up on BlazePose names: 3 reps of 300 px, torso 330 px, hands on a bar 400 px above the shoulders.
        val fps = 15.0
        val n = (16 * fps).toInt()
        val frames = List(n) { i ->
            val t = i / fps
            val lift = if (t in 2.0..14.0) 300f * Math.pow(Math.sin(Math.PI * (t - 2) / 4), 2.0).toFloat() else 0f
            val xy = MutableList(names.size * 3) { if (it % 3 == 2) 0.9f else 0f }
            fun put(name: String, x: Float, y: Float) { val j = names.indexOf(name); xy[3 * j] = x; xy[3 * j + 1] = y }
            put("left_shoulder", 500f, 900f - lift); put("right_shoulder", 600f, 900f - lift)
            put("left_hip", 520f, 1230f - lift); put("right_hip", 580f, 1230f - lift)
            put("left_wrist", 450f, 500f); put("right_wrist", 650f, 500f)
            PoseFrame(t, xy)
        }
        val tracks = PoseFile(model = "m", delegate = "cpu", width = 1080, height = 1920, rotationDegrees = 0, sampleFps = fps, landmarkNames = names, frames = frames).toTracks()
        val r = RecipeRunner.run(Recipe.builtin("pull_up"), tracks)
        assertEquals(330.0, r.torsoPx!!, 1e-6)
        assertEquals(3, r.periods.nWorking)
    }
}
