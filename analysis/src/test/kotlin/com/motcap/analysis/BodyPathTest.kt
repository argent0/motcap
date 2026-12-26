package com.motcap.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Checked against ~/motcap-analysis numbers.json, where a person picked each rep's start and end. */
class BodyPathTest {
    /** Area, average and furthest off the line, for shoulders then hips. */
    private class Want(val label: String, val seconds: Double, vararg val v: Double)

    private fun check(stem: String, drill: String, want: List<Want>, tolArea: Double, tolPct: Double) {
        val path = ClipAnalysis.analyze(FormFixtures.clip(stem).pose, drill, view = "side").path!!
        assertEquals(want.map { it.label }, path.legs.map { it.label })
        for ((w, l) in want.zip(path.legs)) {
            val got = listOf(l.shoulders, l.hips).flatMap { listOf(it.area, it.meanOff, it.maxOff) }
            println("$stem ${l.label}: %.2f–%.2f s, want %.2f s; got $got, want ${w.v.toList()}".format(l.t0, l.t1, w.seconds))
            for (i in got.indices) assertEquals("${l.label} [$i]", w.v[i], got[i], if (i % 3 == 0) tolArea else tolPct)
        }
    }

    @Test fun pullUpMatchesTheHandMadeAnalysis() = check("20261216_173742", "pull_up", listOf(
        Want("Rep 1 up", 2.27, 3.29, 4.0, 7.3, 1.61, 1.9, 3.5),
        Want("Rep 1 down", 2.67, 0.68, 0.8, 2.2, 1.76, 2.0, -5.4),
        Want("Rep 2 up", 1.40, 0.37, 0.6, -1.7, 1.51, 2.2, -3.9),
    ), tolArea = 0.1, tolPct = 0.3)

    @Test fun dipsMatchTheHandMadeAnalysis() {
        val path = ClipAnalysis.analyze(FormFixtures.clip("20261226_111657").pose, "new_exercise", view = "side").path!!
        assertEquals((1..4).flatMap { listOf("Rep $it down", "Rep $it up") }, path.legs.map { it.label })
        val want = listOf(4.42 to 0.63, 1.43 to 0.62, 1.21 to 0.83, 0.77 to 0.79, 1.66 to 0.68, 0.57 to 1.12, 0.79 to 1.24, 0.53 to 0.45)
        for ((w, l) in want.zip(path.legs)) {
            println("dips ${l.label}: %.2f–%.2f s, area ${l.shoulders.area}, ${l.hips.area}; want $w".format(l.t0, l.t1))
            assertEquals("${l.label} shoulders", w.first, l.shoulders.area, 0.3)
            assertEquals("${l.label} hips", w.second, l.hips.area, 0.3)
        }
    }

    @Test fun aHiddenHandDoesNotStopTheCount() {
        val res = ClipAnalysis.analyze(FormFixtures.clip("20261216_173742").pose, "pull_up", view = "side")
        println("pull-up count: ${res.nWorking} working, ${res.reps.map { "${it.role} ${it.t0}-${it.tPeak}-${it.t1}" }}, set ${res.setT0}–${res.setT1}")
        assertNull(res.note)
        assertEquals(2, res.nWorking)
        assertTrue(abs(res.reps.first().tPeak - 32.46) < 0.3)
    }

    @Test fun otherMovementsGiveNoPath() {
        // Ring leg raises and pike push-ups: the shoulders or the hips stay where they are.
        for (stem in listOf("20261221_181812", "20261221_181933", "20261221_183506", "20261221_183643"))
            assertNull(stem, BodyPath.analyze(FormFixtures.clip(stem).pose))
        assertNull("not asked for push-ups", ClipAnalysis.analyze(FormFixtures.clip("20261216_173742").pose, "push_up").path)
    }

    @Test fun resultsKeepThePath() {
        val res = ClipAnalysis.analyze(FormFixtures.clip("20261216_173742").pose, "pull_up")
        assertEquals(res, ClipResult.fromJson(res.toJson()))
        val none = res.toJson().let { ClipResult.fromJson(it.replace(Regex(",\"path\":\\{.*"), "}")) }
        assertNull(none.path)
    }
}
