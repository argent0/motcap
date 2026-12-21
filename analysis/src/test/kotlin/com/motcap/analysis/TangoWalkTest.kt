package com.motcap.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class TangoWalkTest {
    companion object {
        private val names = PoseFile.BLAZEPOSE_33
        const val FLEX = 25.0
        const val EXT = 15.0
        const val TRUNK_LEAN = 6.0
        const val STEP_HZ = 0.5 // each leg: one stride every 2 s

        /** Thigh angle of a leg at time t: + flexion, swinging between +FLEX and −EXT. */
        fun fe(t: Double, phase: Double): Double {
            val s = sin(2 * PI * STEP_HZ * t + phase)
            return if (s >= 0) FLEX * s else EXT * s
        }

        /**
         * Side-on walk moving to the image right, drawn in a frame rolled by [rollDeg]
         * (true vertical leans clockwise in the image by that much).
         */
        fun sideWalk(fps: Double = 30.0, seconds: Double = 12.0, rollDeg: Double = 0.0): PoseFile {
            val n = (seconds * fps).toInt()
            val roll = Math.toRadians(rollDeg)
            // World (x forward=right, y down) → image: rotate by roll about the frame centre.
            fun img(x: Double, y: Double): Pair<Double, Double> {
                val cx = 540.0; val cy = 960.0
                val dx = x - cx; val dy = y - cy
                return cx + dx * cos(roll) - dy * sin(roll) to cy + dx * sin(roll) + dy * cos(roll)
            }
            val frames = List(n) { i ->
                val t = i / fps
                val xy = MutableList(names.size * 3) { if (it % 3 == 2) 0.9f else 0f }
                fun put(name: String, p: Pair<Double, Double>) {
                    val (x, y) = img(p.first, p.second)
                    val j = names.indexOf(name); xy[3 * j] = x.toFloat(); xy[3 * j + 1] = y.toFloat()
                }
                val hip = 300.0 + 40.0 * t to 1000.0
                val lean = Math.toRadians(TRUNK_LEAN)
                val sh = hip.first + 300 * sin(lean) to hip.second - 300 * cos(lean)
                val ear = sh.first + 80 * sin(lean) to sh.second - 80 * cos(lean)
                for ((side, phase) in listOf("left" to 0.0, "right" to PI)) {
                    val a = Math.toRadians(fe(t, phase))
                    val knee = hip.first + 250 * sin(a) to hip.second + 250 * cos(a)
                    put("${side}_hip", hip); put("${side}_knee", knee)
                    put("${side}_ankle", knee.first to knee.second + 250)
                    put("${side}_shoulder", sh); put("${side}_ear", ear)
                }
                PoseFrame(t, xy)
            }
            return PoseFile(model = "m", delegate = "cpu", width = 1080, height = 1920, rotationDegrees = 0,
                sampleFps = fps, landmarkNames = names, frames = frames)
        }
    }

    private fun mid(x: List<Double?>) = x.subList(x.size / 6, x.size * 5 / 6)

    @Test fun sideOnRecoversHipFeLeanAndSteps() {
        val w = TangoWalk.analyze(sideWalk(), "side")
        assertTrue(w.feL != null && w.left != null)
        assertEquals("right", w.travel)
        val t = w.t
        // Filtered FE follows the true angle away from the ends (3 Hz low-pass blunts the kink at 0).
        for (i in t.indices.drop(t.size / 6).take(t.size * 2 / 3)) {
            assertEquals(fe(t[i], 0.0), w.feL!![i]!!, 2.0)
            assertEquals(fe(t[i], PI), w.feR!![i]!!, 2.0)
        }
        assertEquals(FLEX, w.left!!.flexP95Deg, 1.5)
        assertEquals(EXT, w.left!!.extP95Deg, 1.5)
        assertEquals(TRUNK_LEAN, w.leanSummary.getValue("trunk").medianDeg, 0.5)
        assertEquals(TRUNK_LEAN, w.leanSummary.getValue("head").medianDeg, 0.5)
        // 12 s at one stride per leg every 2 s: about 6 flexion peaks per leg.
        assertTrue("steps ${w.steps.size}", w.steps.size in 10..12)
        assertEquals(1.0, w.stepPeriodS!!, 0.05)
        assertTrue(w.left!!.jerkP95 > 0)
    }

    @Test fun sideOnUsesSidecarGravityWhenThePhoneIsRolled() {
        val roll = 12.0
        val pose = sideWalk(rollDeg = roll)
        // Down in the image leans the same way the frame was rolled.
        val down = doubleArrayOf(-sin(Math.toRadians(roll)), cos(Math.toRadians(roll)), 0.0)
        val withGravity = TangoWalk.analyze(pose, "side", down)
        assertEquals("sidecar", withGravity.gravity)
        assertEquals(TRUNK_LEAN, withGravity.leanSummary.getValue("trunk").medianDeg, 0.5)
        assertEquals(FLEX, withGravity.left!!.flexP95Deg, 1.5)
        // Assuming a level camera is off by the roll.
        val level = TangoWalk.analyze(pose, "side")
        assertEquals(TRUNK_LEAN + roll, level.leanSummary.getValue("trunk").medianDeg, 1.0)
    }

    @Test fun walkingLeftFlipsForward() {
        val p = sideWalk()
        val mirrored = p.copy(frames = p.frames.map { f ->
            f.copy(xy = f.xy!!.mapIndexed { k, v -> if (k % 3 == 0) 1080f - v else v })
        })
        val w = TangoWalk.analyze(mirrored, "side")
        assertEquals("left", w.travel)
        assertEquals(FLEX, w.left!!.flexP95Deg, 1.5)
        assertEquals(TRUNK_LEAN, w.leanSummary.getValue("trunk").medianDeg, 0.5)
    }

    @Test fun towardViewHasNoHipFeButLeanAndFootSteps() {
        // Dancer walks toward the camera (grows in the image); thighs swing in depth.
        val fps = 30.0; val n = 360
        val frames = List(n) { i ->
            val t = i / fps
            val scale = 1.0 + 0.04 * t
            val xy = MutableList(names.size * 3) { if (it % 3 == 2) 0.9f else 0f }
            val world = MutableList(names.size * 3) { 0f }
            fun put(name: String, x: Double, y: Double, z: Double) {
                val j = names.indexOf(name)
                world[3 * j] = x.toFloat(); world[3 * j + 1] = y.toFloat(); world[3 * j + 2] = z.toFloat()
                // Nearer points (−z) sit lower in the image, as seen from a camera on the floor.
                xy[3 * j] = (540 + 600 * x * scale).toFloat(); xy[3 * j + 1] = (1000 + 600 * (y - 0.5 * z) * scale).toFloat()
            }
            // Facing the camera: the dancer's left is image right (+x); forward is −z.
            for ((side, sx, phase) in listOf(Triple("left", 0.1, 0.0), Triple("right", -0.1, PI))) {
                val a = Math.toRadians(fe(t, phase))
                put("${side}_hip", sx, 0.0, 0.0)
                put("${side}_knee", sx, 0.45 * cos(a), -0.45 * sin(a))
                put("${side}_ankle", sx, 0.9, -0.45 * sin(a))
                put("${side}_shoulder", 1.5 * sx, -0.5, 0.0)
                put("${side}_ear", 0.7 * sx, -0.7, 0.0)
            }
            PoseFrame(t, xy, world)
        }
        val pose = PoseFile(model = "m", delegate = "cpu", width = 1080, height = 1920, rotationDegrees = 0,
            sampleFps = fps, landmarkNames = names, frames = frames)
        val w = TangoWalk.analyze(pose, "toward")
        assertEquals("toward_camera", w.travel)
        assertEquals(null, w.feL); assertEquals(null, w.jerkL); assertEquals(null, w.left)
        // 12 s, one stride per leg every 2 s: about 6 front-foot peaks per leg.
        assertTrue("steps ${w.steps.size}", w.steps.size in 10..12)
        assertEquals(1.0, w.stepPeriodS!!, 0.05)
        assertEquals(setOf("trunk_side", "head_side"), w.leanSummary.keys)
        assertEquals(0.0, w.leanSummary.getValue("trunk_side").medianDeg, 0.5)
        assertTrue(w.lateralDriftRms!! < 0.05)
        // A phone tilted back (looking up) changes nothing: only the roll is used.
        val e = Math.toRadians(20.0)
        val tilted = TangoWalk.analyze(pose, "toward", doubleArrayOf(0.0, cos(e), -sin(e)))
        assertEquals(w.leanSummary.getValue("trunk_side").medianDeg, tilted.leanSummary.getValue("trunk_side").medianDeg, 1e-9)
        assertEquals(1.0, w.legsInShot, 1e-9)
    }

    @Test fun legsOutOfShotAreLeftOutAndFlagged() {
        val p = sideWalk()
        val knees = listOf("left_knee", "right_knee").map { names.indexOf(it) }
        // Knees invisible in the second half of the clip.
        val cut = p.copy(frames = p.frames.mapIndexed { i, f ->
            if (i < p.frames.size / 2) f else f.copy(xy = f.xy!!.toMutableList().also { xy -> for (k in knees) xy[3 * k + 2] = 0.1f })
        })
        val w = TangoWalk.analyze(cut, "side")
        assertEquals(0.5, w.legsInShot, 0.01)
        assertTrue(w.note!!.contains("50%"))
        assertTrue(w.feL!!.drop(w.feL!!.size / 2 + 1).all { it == null })
        assertEquals(FLEX, w.left!!.flexP95Deg, 2.0)
    }

    @Test fun cameraDownFromGravity() {
        // Upright portrait phone, rear camera level: down is image-down.
        TangoWalk.cameraDownFromGravity(0.0, 9.81, 0.0, frontCamera = false).let {
            assertEquals(0.0, it[0], 1e-9); assertEquals(1.0, it[1], 1e-9); assertEquals(0.0, it[2], 1e-9)
        }
        // Rear camera tilted to look 10° up: the screen faces slightly up, so g has −z;
        // down then points back toward the camera (−z in camera axes).
        val e = Math.toRadians(10.0)
        TangoWalk.cameraDownFromGravity(0.0, 9.81 * cos(e), -9.81 * sin(e), frontCamera = false).let {
            assertEquals(-sin(e), it[2], 1e-9)
        }
        // Same phone pose with the front camera: it looks 10° down, so down leans forward (+z).
        TangoWalk.cameraDownFromGravity(0.0, 9.81 * cos(e), -9.81 * sin(e), frontCamera = true).let {
            assertEquals(sin(e), it[2], 1e-9)
        }
    }
}
