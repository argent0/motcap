package com.motcap.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Pull-ups count only while hanging from the bar: not the walk-in, the jump, or the drop. */
class BarHangTest {
    private val names = PoseFile.BLAZEPOSE_33

    /**
     * Made-up set, back view, torso 660 px, bar at y = 650: walk in with the arms moving, jump at
     * 6 s (the shoulders rise 500 px), hang 4 s, [rises] as pulls of 3 s each, drop, walk off.
     */
    private fun pullUps(rises: List<Double>, fps: Double = 15.0): PoseFile {
        val grab = 6.5; val first = 10.5; val drop = first + 3 * rises.size + 0.5
        val frames = List(((drop + 5) * fps).toInt()) { i ->
            val t = i / fps
            val k = ((t - first) / 3).toInt()
            val shoulder = when {
                t < 6 -> 1650 + 60 * sin(2 * PI * t / 1.7)
                t < grab -> 1650 - 500 * (t - 6) / (grab - 6)
                t < first || t >= first + 3 * rises.size && t < drop -> 1150.0
                t < drop -> 1150 - rises[k] * sin(PI * (t - first - 3 * k) / 3).let { it * it }
                else -> 1650 + 40 * sin(2 * PI * t / 1.5)
            }
            val holding = t >= grab && t < drop
            val handY = if (holding) 650.0 else shoulder + 450 * sin(2 * PI * t / 2.3)
            val xy = MutableList(names.size * 3) { if (it % 3 == 2) 0.9f else 0f }
            fun put(name: String, x: Double, y: Double) {
                val j = names.indexOf(name); xy[3 * j] = x.toFloat(); xy[3 * j + 1] = y.toFloat()
            }
            for ((side, x) in listOf("left" to 350.0, "right" to 650.0)) {
                val handX = if (holding) (if (side == "left") 150.0 else 800.0) else x + 200 * sin(2 * PI * t / 3.1)
                put("${side}_shoulder", x, shoulder); put("${side}_hip", x, shoulder + 660)
                put("${side}_wrist", handX, handY); put("${side}_elbow", (x + handX) / 2 - 60, (shoulder + handY) / 2)
            }
            PoseFrame(t, xy)
        }
        return PoseFile(model = "m", delegate = "cpu", width = 1080, height = 1920, rotationDegrees = 0,
            sampleFps = fps, landmarkNames = names, frames = frames)
    }

    @Test fun onlyPullsFromTheBarCount() {
        // 415 px is under 65% of the torso (429 px) but 83% of the way to the bar: a full pull.
        val res = ClipAnalysis.analyze(pullUps(List(4) { 415.0 }), "pull_up")
        assertNull(res.note)
        assertEquals(4, res.nWorking)
        assertEquals(0, res.nIgnored)
        assertTrue("set starts after the jump: ${res.setT0}", res.setT0!! > 10)
        assertTrue("every card is inside the hang", res.reps.all { it.t0 >= 6.4 && it.t1 <= 23.1 })
    }

    @Test fun playbackKeepsToTheSet() {
        val res = ClipAnalysis.analyze(pullUps(List(4) { 415.0 }), "pull_up")
        val w = res.playWindow!!
        assertEquals(res.setT0!!, w.start, 0.0)
        assertEquals("ends once lowered, before the drop at 23 s", 22.6, w.end, 0.5)
        assertEquals(res.reps.last().t1, w.end, 0.0)
        assertEquals(w, ClipResult.fromJson(res.toJson()).playWindow)

        assertTrue(w.reachedEnd(w.end - 0.02, w.end + 0.01))
        assertTrue("inside the set plays on", !w.reachedEnd(w.start, w.start + 0.02))
        assertTrue("after a jump past the set plays on", !w.reachedEnd(Double.NaN, w.end + 1))
        assertTrue("past the set plays on", !w.reachedEnd(w.end + 1, w.end + 1.02))
    }

    @Test fun elbowChartScaleIgnoresMountAndDismount() {
        val t = List(21) { it.toDouble() }
        // 0° and 180° while walking in and dropping off; 60–170° in the set (5–15 s).
        val deg = t.map { if (it < 5) 0.0 else if (it > 15) 180.0 else if (it.toInt() % 2 == 0) 60.0 else 170.0 }
        val set = ClipResult(drill = "pull_up", setT0 = 5.0, setT1 = 15.0, playSet = true, elbow = AngleSeries("elbow", "left", t, deg))
        assertEquals(54.5, set.elbowScale().start, 1e-9)
        assertEquals(175.5, set.elbowScale().endInclusive, 1e-9)
        assertEquals("no set: as before", 0.0..180.0, set.copy(playSet = false).elbowScale())
    }

    @Test fun chartRisesWithTheBody() {
        assertTrue(ClipAnalysis.analyze(pullUps(List(3) { 415.0 }), "pull_up").elbowBentUp)
        assertTrue(!ClipAnalysis.analyze(FormFixtures.clip("20261221_183506").pose, "push_up").elbowBentUp)
    }

    @Test fun withoutASetTheWholeClipPlays() {
        assertNull(ClipAnalysis.analyze(FormFixtures.clip("20261221_181812").pose, "pull_up").playWindow)
        assertNull("push-ups play as before", ClipAnalysis.analyze(FormFixtures.clip("20261221_183506").pose, "push_up").playWindow)
        assertNull("older results", ClipResult(drill = "pull_up", recipe = "pull_up", setT0 = 1.0, setT1 = 9.0).playWindow)
    }

    @Test fun halfPullsDoNotCountAsWorking() {
        val res = ClipAnalysis.analyze(pullUps(listOf(415.0, 200.0, 415.0)), "pull_up")
        assertEquals(2, res.nWorking)
        assertEquals(1, res.nIgnored)
    }

    @Test fun ringWorkLabelledPullUpCountsNothing() {
        for (stem in listOf("20261221_181812", "20261221_181933")) {
            val res = ClipAnalysis.analyze(FormFixtures.clip(stem).pose, "pull_up")
            assertEquals(stem, 0, res.nWorking)
            assertTrue(stem, res.reps.isEmpty())
            assertTrue(stem, res.note!!.contains("No hang"))
        }
    }

    @Test fun otherRepRecipesDoNotAskForAHang() {
        assertNotNull(Recipe.builtin("pull_up").hangParams())
        assertNull(Recipe.builtin("push_up").hangParams())
    }
}
