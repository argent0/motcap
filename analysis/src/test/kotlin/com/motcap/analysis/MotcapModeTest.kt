package com.motcap.analysis

import com.motcap.analysis.Fixtures.arr
import com.motcap.analysis.Fixtures.b
import com.motcap.analysis.Fixtures.d
import com.motcap.analysis.Fixtures.i
import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The app's mode (smoothed primary, torso-relative pull-up gate) on the same real clips:
 * the decisions it changes must leave the desktop's working reps intact.
 */
class MotcapModeTest {
    /** Desktop working reps as (bottom before, top, bottom after) frame indices. */
    private fun workingReps(stem: String): List<Triple<Int, Int, Int>> =
        Fixtures.load("extrema/$stem.json")("expected").obj()("cycles").arr().map { it.obj() }
            .filter { it("working").b() }.map { Triple(it("i_hang").i(), it("i_peak").i(), it("i1").i()) }

    /**
     * Same working reps: the count matches and each top lies within the matching desktop rep
     * (between its bottoms). The top may move inside a lockout hold: smoothing can prefer a
     * different one of two near-equal maxima in the hold (push-up 1000083183, rep 1).
     */
    private fun assertSameWorkingReps(what: String, want: List<Triple<Int, Int, Int>>, periods: Periods) {
        val got = periods.reps.filter { it.working }.map { it.iPeak }
        assertEquals("$what working reps (want tops ${want.map { it.second }}, got $got)", want.size, got.size)
        for ((w, g) in want.zip(got)) assertTrue("$what top $g outside desktop rep ${w.first}..${w.third}", g > w.first && g < w.third)
    }

    @Test fun pullUpsUseSixtyFivePercentOfTorsoAndKeepTheWorkingReps() {
        for (file in Fixtures.list("pose")) {
            val stem = file.removeSuffix(".json")
            val fx = Fixtures.load("pose/$file")
            val tracks = Fixtures.tracks(fx)
            val r = RecipeRunner.run(Recipe.builtin("pull_up"), tracks)
            val torso = fx("expected").obj()("torso_px").d()!!
            assertEquals("$stem torso", torso, r.torsoPx!!, 1e-9)
            assertEquals("$stem gate", 0.65 * torso, r.periods.trim.threshold, 1e-9)
            assertSameWorkingReps(stem, workingReps(stem), r.periods)
        }
    }

    @Test fun smoothingKeepsTheWorkingRepsOnEveryClip() {
        for (file in Fixtures.list("extrema")) {
            val stem = file.removeSuffix(".json")
            val fx = Fixtures.load("extrema/$file")
            val params = Fixtures.paramsFrom(fx("params").obj()).copy(smoothPrimary = true)
            val fps = fx("fps").d()!!
            val p = ExtremaCycle.periods(Fixtures.doubles(fx("primary")), Fixtures.doubles(fx("t")), fps, params)
            assertSameWorkingReps(stem, workingReps(stem), p)
        }
    }

    @Test fun smoothingRemovesJitterPeaksThatRawDetectionCounts() {
        // Three clean 40 px reps at 0.25 Hz plus a 30 px, 4 Hz flicker in the rest between reps 1 and 2.
        val fps = 30.0
        val n = (14 * fps).toInt()
        val t = DoubleArray(n) { it / fps }
        val y = DoubleArray(n) { i ->
            val s = t[i]
            val reps = if (s < 12) 40 * sin(PI * s / 4).let { it * it } else 0.0
            val flicker = if (s in 4.2..5.8) 30 * sin(2 * PI * 4 * s) else 0.0
            reps + flicker
        }
        val params = ExtremaParams(minProminence = 25.0, minRepS = 0.15, minAscentS = 0.05, minDescentS = 0.05, workingFallbackPx = 30.0)
        val raw = ExtremaCycle.periods(y, t, fps, params)
        val smooth = ExtremaCycle.periods(y, t, fps, params.copy(smoothPrimary = true))
        assertTrue("raw detection should be fooled by the flicker (${raw.reps.size} reps)", raw.reps.size > smooth.reps.size)
    }

    @Test fun withoutHipsThePullUpGateFallsBackToFixedPx() {
        val fx = Fixtures.load("pose/1000083176.json")
        val all = Fixtures.tracks(fx)
        val shouldersOnly = PoseTracks(all.t, all.fps, all.landmarks.filterKeys { it.endsWith("shoulder") })
        val r = RecipeRunner.run(Recipe.builtin("pull_up"), shouldersOnly)
        assertNull(r.torsoPx)
        assertEquals(220.0, r.periods.trim.threshold, 0.0)
    }
}
