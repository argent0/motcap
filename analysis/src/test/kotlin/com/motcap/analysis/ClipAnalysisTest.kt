package com.motcap.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class ClipAnalysisTest {
    private val names = PoseFile.BLAZEPOSE_33

    /** Side-on push-up on BlazePose names: the right elbow bends 170° → 80° three times. */
    private fun pushUps(fps: Double = 15.0, seconds: Double = 16.0): PoseFile {
        val n = (seconds * fps).toInt()
        val frames = List(n) { i ->
            val t = i / fps
            val bend = if (t in 2.0..14.0) sin(PI * (t - 2) / 4).let { it * it } else 0.0
            val elbowDeg = 170.0 - 90.0 * bend
            val xy = MutableList(names.size * 3) { if (it % 3 == 2) 0.9f else 0f }
            fun put(name: String, x: Double, y: Double) {
                val j = names.indexOf(name); xy[3 * j] = x.toFloat(); xy[3 * j + 1] = y.toFloat()
            }
            for (side in listOf("left", "right")) {
                val sh = 500.0 to 900.0 + 120 * bend
                val el = sh.first to sh.second + 250
                // Wrist placed so the shoulder–elbow–wrist angle is elbowDeg.
                val a = Math.toRadians(elbowDeg)
                val wr = el.first + 250 * sin(a) to el.second - 250 * cos(a)
                put("${side}_shoulder", sh.first, sh.second); put("${side}_elbow", el.first, el.second)
                put("${side}_wrist", wr.first, wr.second)
                put("${side}_hip", 900.0, 1000.0); put("${side}_knee", 1200.0, 1050.0); put("${side}_ankle", 1500.0, 1100.0)
            }
            PoseFrame(t, xy)
        }
        return PoseFile(model = "m", delegate = "cpu", width = 1080, height = 1920, rotationDegrees = 0,
            sampleFps = fps, landmarkNames = names, frames = frames)
    }

    @Test fun pushUpGivesRepsWithElbowRanges() {
        val res = ClipAnalysis.analyze(pushUps(), "push_up")
        assertNull(res.note)
        assertEquals("push_up", res.recipe)
        val working = res.reps.filter { it.role == "working" }
        assertEquals(res.nWorking, working.size)
        assertTrue("working reps: ${res.nWorking}", res.nWorking >= 2)
        for (rep in working) {
            assertEquals(80.0, rep.elbowMinDeg!!, 3.0)
            assertTrue(rep.elbowMaxDeg!! > 150)
            assertTrue(rep.concentricS > 0 && rep.eccentricS > 0)
        }
        val e = res.elbow!!
        assertEquals(e.t.size, e.deg.size)
        assertEquals(170.0, e.deg.first()!!, 0.5)
        assertEquals(res, ClipResult.fromJson(res.toJson()))
    }

    @Test fun tangoGetsWalkMetricsNotReps() {
        val res = ClipAnalysis.analyze(TangoWalkTest.sideWalk(), "tango_walk", view = "side")
        assertNull(res.recipe)
        assertTrue(res.reps.isEmpty())
        assertNull(res.note)
        assertNotNull(res.walk)
        assertEquals(res, ClipResult.fromJson(res.toJson()))
    }

    @Test fun noPoseGivesANoteNotACrash() {
        val empty = pushUps().let { it.copy(frames = it.frames.map { f -> f.copy(xy = null) }) }
        val res = ClipAnalysis.analyze(empty, "pull_up")
        assertTrue(res.note!!.contains("0 frames"))
        assertEquals(0, res.nWorking)
    }
}
