package com.motcap.analysis

import com.motcap.analysis.Fixtures.arr
import com.motcap.analysis.Fixtures.d
import com.motcap.analysis.Fixtures.i
import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import com.motcap.analysis.Fixtures.s
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pull-ups from SAM3D shoulder/hip tracks: torso length and the full recipe path. */
class PullUpPoseTest {
    private val stems = Fixtures.list("pose").map { it.removeSuffix(".json") }

    @Test fun torsoLengthMatchesDesktop() {
        for (stem in stems) {
            val fx = Fixtures.load("pose/$stem.json")
            val want = fx("expected").obj()("torso_px").d()!!
            assertEquals(stem, want, Body.torsoPx(Fixtures.tracks(fx))!!, 1e-9)
        }
    }

    @Test fun parityModeReproducesDesktopRepsFromShoulderTracks() {
        for (stem in stems) {
            val fx = Fixtures.load("pose/$stem.json")
            val r = RecipeRunner.run(Recipe.builtin("pull_up"), Fixtures.tracks(fx), RecipeRunner.Mode.DESKTOP_PARITY)
            assertEquals("$stem label", fx("expected").obj()("label").s(), r.label)
            val want = Fixtures.load("extrema/$stem.json")("expected").obj()("cycles").arr().map { it.obj() }
            assertEquals("$stem reps", want.size, r.periods.reps.size)
            for ((k, c) in want.withIndex()) {
                val rep = r.periods.reps[k]
                assertEquals("$stem rep ${k + 1} peak", c("i_peak").i(), rep.iPeak)
                assertEquals("$stem rep ${k + 1} start", c("i0").i(), rep.i0)
                assertEquals("$stem rep ${k + 1} role", c("role").s(), rep.role.name.lowercase())
            }
            assertEquals("$stem gate", 220.0, r.periods.trim.threshold, 0.0)
        }
    }
}
