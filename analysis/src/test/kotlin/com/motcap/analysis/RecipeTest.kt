package com.motcap.analysis

import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeTest {
    @Test fun builtinRecipesLoad() {
        for (id in Recipe.BUILTIN_IDS) assertEquals(id, Recipe.builtin(id).id)
    }

    /** motcap's bundled recipes must carry the same event knobs the desktop used. */
    @Test fun builtinKnobsMatchTheDesktopRuns() {
        for ((id, stem) in listOf("pull_up" to "1000083176", "push_up" to "1000083183")) {
            val desktop = Fixtures.paramsFrom(Fixtures.load("extrema/$stem.json")("params").obj())
            assertEquals(id, desktop, Recipe.builtin(id).extremaParams())
        }
    }

    @Test fun pullUpIsShoulderHeightWithPxGate() {
        val r = Recipe.builtin("pull_up")
        assertEquals("landmark_axis", r.signal.primary.kind)
        assertEquals(Signals.Axis.Y_UP, r.axis())
        val p = r.extremaParams()
        assertEquals(null, p.workingMinDeg)
        assertEquals(220.0, p.workingFallbackPx, 0.0)
    }

    @Test fun pushUpIsElbowAngleWith55DegreeGate() {
        val r = Recipe.builtin("push_up")
        assertEquals("angle", r.signal.primary.kind)
        assertEquals(55.0, r.extremaParams().workingMinDeg!!, 0.0)
    }

    @Test fun unsupportedRecipesAreRejectedWithAReason() {
        val bad = """{"id":"x","signal":{"landmarks":{"mode":"hip_fe"},"primary":{"kind":"hip_fe"}},
                      "events":{"strategy":"extrema_cycle","params":{}}}"""
        val e = assertThrows(AnalysisError::class.java) { Recipe.parse(bad) }
        assertTrue(e.message!!.contains("hip_fe"))
        val strategy = """{"id":"x","signal":{"landmarks":{"mode":"single_pair","pair":["left_shoulder","right_shoulder"]},
                      "primary":{"kind":"landmark_axis","axis":"y_up"}},"events":{"strategy":"turn_windows","params":{}}}"""
        assertThrows(AnalysisError::class.java) { Recipe.parse(strategy) }
    }

    @Test fun missingLandmarkIsAnAnalysisError() {
        val tracks = PoseTracks(DoubleArray(40) { it / 15.0 }, 15.0, mapOf("left_shoulder" to Track.empty(40)))
        assertThrows(AnalysisError::class.java) { RecipeRunner.run(Recipe.builtin("pull_up"), tracks) }
    }
}
