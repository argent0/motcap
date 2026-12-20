package com.motcap.analysis

import com.motcap.analysis.Fixtures.arr
import com.motcap.analysis.Fixtures.d
import com.motcap.analysis.Fixtures.i
import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import com.motcap.analysis.Fixtures.s
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * From RTMPose keypoints to the elbow angle, the chosen arm, and finally the reps: the whole
 * recipe path against the desktop output for the same clip.
 */
class AngleParityTest {
    /** The desktop recipe's signal block plus the event knobs recorded for the same stem. */
    private fun recipe(fx: JsonObject, stem: String): Recipe {
        val p = Fixtures.load("extrema/$stem.json")("params").obj()
        val gate = if (p("working_min_deg") is JsonNull) "" else """"min_deg": ${p("working_min_deg")},"""
        return Recipe.parse(
            """{"id": "${fx("recipe_id").s()}", "signal": ${fx("signal")},
               "events": {"strategy": "extrema_cycle",
                 "params": {"min_prominence_px": ${p("min_prominence")}, "min_rep_s": ${p("min_rep_s")},
                            "min_ascent_s": ${p("min_ascent_s")}, "min_descent_s": ${p("min_descent_s")}},
                 "motion_start": {"enabled": ${p("motion_start_enabled")}, "vel_frac": ${p("motion_vel_frac")},
                                  "hold_s": ${p("motion_hold_s")}},
                 "trim": {"working_gate": {$gate "metric": ${p("working_gate_metric")},
                          "min_frac_torso": ${p("working_min_frac_torso")}, "fallback_px": ${p("working_fallback_px")}}}}}""",
        )
    }

    @Test fun angleSideAndRepsMatchDesktopFromRawKeypoints() {
        for (file in Fixtures.list("angle")) {
            val stem = file.removeSuffix(".json")
            val fx = Fixtures.load("angle/$file")
            val result = RecipeRunner.run(recipe(fx, stem), Fixtures.tracks(fx), RecipeRunner.Mode.DESKTOP_PARITY)
            val want = fx("expected").obj()
            assertEquals("$stem label", want("label").s(), result.label)
            Fixtures.assertClose("$stem degrees", Fixtures.doubles(want("degrees")), result.primary, rel = 0.0, abs0 = 1e-3)

            val cycles = Fixtures.load("extrema/$file")("expected").obj()("cycles").arr().map { it.obj() }
            assertEquals("$stem rep count", cycles.size, result.periods.reps.size)
            for ((k, c) in cycles.withIndex()) {
                val r = result.periods.reps[k]
                assertEquals("$stem rep ${k + 1} peak", c("i_peak").i(), r.iPeak)
                assertEquals("$stem rep ${k + 1} start", c("i0").i(), r.i0)
                assertEquals("$stem rep ${k + 1} role", c("role").s(), r.role.name.lowercase())
            }
        }
    }
}
