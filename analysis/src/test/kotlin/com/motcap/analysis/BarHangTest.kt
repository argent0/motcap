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
    private fun pullUps(
        rises: List<Double>, fps: Double = 15.0, hangS: Double = 4.0,
        /** How far the elbows are off the line from shoulder to hand, px: 0 is a straight arm. */
        elbowOff: Double = 60.0,
        /** Seconds in which the right hand's guessed place is far from the bar. */
        lostHand: ClosedFloatingPointRange<Double>? = null,
    ): PoseFile {
        val grab = 6.5; val first = grab + hangS; val drop = first + 3 * rises.size + 0.5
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
                val lost = side == "right" && lostHand != null && t in lostHand
                put("${side}_wrist", if (lost) handX - 500 else handX, if (lost) handY + 500 else handY)
                put("${side}_elbow", (x + handX) / 2 - elbowOff, (shoulder + handY) / 2)
                if (side == "right" && lostHand != null) xy[3 * names.indexOf("right_wrist") + 2] = 0.4f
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

    private fun ok(res: ClipResult, id: String) = res.form!!.reps.map { r -> r.checks.first { it.id == id }.ok }

    @Test fun hangingFirstIsNotPartOfTheRep() {
        for (hang in listOf(1.0, 4.0, 15.0)) {
            val res = ClipAnalysis.analyze(pullUps(List(3) { 415.0 }, hangS = hang), "pull_up")
            assertEquals("hang $hang", 3, res.nWorking)
            assertEquals("hang $hang starts at the pull", 6.5 + hang, res.reps[0].t0, 0.6)
            for (r in res.reps) {
                assertEquals("hang $hang rep ${r.rep} up", 1.2, r.concentricS, 0.4)
                assertEquals("hang $hang rep ${r.rep} down", 1.2, r.eccentricS, 0.4)
            }
        }
    }

    @Test fun halfRepsStayAndMissTheHeight() {
        // In the middle, first and last: always listed, always inside the set that plays.
        for (short in 0..2) {
            val res = ClipAnalysis.analyze(pullUps(List(3) { if (it == short) 200.0 else 415.0 }), "pull_up")
            assertEquals(2, res.nWorking)
            assertEquals("short rep $short", List(3) { it != short }, ok(res, "height"))
            assertEquals(1, res.form!!.cues.count { "rep ${short + 1} stopped short" in it })
            val w = res.playWindow!!
            assertTrue(res.form!!.reps.all { it.t0 >= w.start && it.t1 <= w.end })
        }
    }

    @Test fun evenRepsPass() {
        val res = ClipAnalysis.analyze(pullUps(List(4) { 415.0 }, elbowOff = 0.0), "pull_up")
        assertEquals(List(4) { true }, ok(res, "height"))
        assertEquals(List(4) { true }, ok(res, "arms"))
        assertTrue(res.form!!.cues.isEmpty())
        assertEquals(res, ClipResult.fromJson(res.toJson()))
    }

    @Test fun bentArmsAreNamed() {
        val res = ClipAnalysis.analyze(pullUps(List(2) { 415.0 }, elbowOff = 150.0), "pull_up")
        assertEquals(listOf(false, false), ok(res, "arms"))
        assertTrue(res.form!!.cues.single().endsWith("reps 1 and 2 started bent"))
    }

    @Test fun oneRepHasNoHeightCheck() {
        val form = ClipAnalysis.analyze(pullUps(listOf(415.0)), "pull_up").form!!
        assertTrue(form.reps.single().checks.none { it.id == "height" })
        assertTrue(form.notes.single().startsWith("Height not checked"))
    }

    @Test fun aHiddenHandLosesNoReps() {
        // The hidden hand seems to leave the bar in the second rep of four.
        val res = ClipAnalysis.analyze(pullUps(List(4) { 415.0 }, lostHand = 14.0..16.0), "pull_up")
        assertEquals(4, res.nWorking)
    }

    @Test fun realSetWithAShortSecondRep() {
        val res = ClipAnalysis.analyze(FormFixtures.clip("20261216_173742").pose, "pull_up")
        assertEquals(listOf(true, false), ok(res, "height"))
        assertEquals(listOf(true, true), ok(res, "arms"))
        assertEquals("28 s of hanging left out", 30.4, res.reps[0].t0, 0.2)
        assertTrue(res.reps[0].concentricS < 2.5)
    }

    @Test fun verdictsShowWhenTheRepEarnsThem() {
        val clip = FormFixtures.clip("20261216_173742").pose
        val form = ClipAnalysis.analyze(clip, "pull_up").form!!
        val m = form.marks!!
        // The lines are where the shoulder was: at the first rep's top, and short of the limit in the second.
        fun shoulder(t: Double) = clip.frames.filter { it.xy != null }.minBy { kotlin.math.abs(it.t - t) }.xy!![3 * 11 + 1].toDouble()
        assertEquals(shoulder(form.reps[0].tKey), m.topY, 15.0)
        assertTrue(shoulder(form.reps[1].tKey) > m.limitY)
        assertTrue(m.topY < m.limitY)

        assertEquals("hanging long before the set", PullUpMarks.Now(false, null, null), PullUpMarks.at(form, 10.0))
        assertEquals("170° OK", PullUpMarks.at(form, m.arms[0]!!.t0)!!.arm!!.text)
        // Green only while the arm is straight.
        for ((t, v) in form.series.t.zip(form.series.v)) if (PullUpMarks.at(form, t)!!.arm != null) assertTrue("$t: $v", v!! >= 159.5)
        assertTrue(m.arms.all { it!!.t1 - it.t0 > 0.2 })
        val mid = PullUpMarks.at(form, form.reps[0].tKey - 0.4)!!
        assertTrue("no verdict during the pull", mid.lines && mid.arm == null && mid.height == null)
        assertEquals(PullUpMarks.Verdict("Height 100% OK", true), PullUpMarks.at(form, form.reps[0].tKey)!!.height)
        assertEquals(PullUpMarks.Verdict("Height 80%: short", false), PullUpMarks.at(form, form.reps[1].tKey)!!.height)
    }

    @Test fun oneRepGetsNoLines() {
        val form = ClipAnalysis.analyze(pullUps(listOf(415.0)), "pull_up").form!!
        val top = PullUpMarks.at(form, form.reps.single().tKey)!!
        assertTrue(!top.lines && top.height == null)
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
