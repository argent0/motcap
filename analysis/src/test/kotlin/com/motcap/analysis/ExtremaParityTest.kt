package com.motcap.analysis

import com.motcap.analysis.Fixtures.arr
import com.motcap.analysis.Fixtures.b
import com.motcap.analysis.Fixtures.d
import com.motcap.analysis.Fixtures.i
import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import com.motcap.analysis.Fixtures.s
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rep detection against what the desktop wrote to cycles.json for the same primary series
 * (2026-12-11 pull-ups, push-ups and pike push-ups).
 */
class ExtremaParityTest {
    @Test fun everyDesktopClipGivesTheSameRepsAndTrim() {
        val files = Fixtures.list("extrema")
        assertTrue("expected desktop extrema fixtures", files.size >= 5)
        for (file in files) check(file, Fixtures.load("extrema/$file"))
    }

    private fun check(file: String, fx: JsonObject) {
        val primary = Fixtures.doubles(fx("primary"))
        val t = Fixtures.doubles(fx("t"))
        val params = Fixtures.paramsFrom(fx("params").obj())
        val periods = ExtremaCycle.periods(primary, t, fx("fps").d()!!, params)
        val want = fx("expected").obj()
        val cycles = want("cycles").arr().map { it.obj() }
        val rerun = want("rerun_cycles").arr().map { it.obj() }

        assertEquals("$file: rep count", cycles.size, periods.reps.size)
        for ((k, c) in cycles.withIndex()) {
            val r = periods.reps[k]
            val at = "$file rep ${k + 1}"
            assertEquals("$at i0", c("i0").i(), r.i0)
            assertEquals("$at i_hang", c("i_hang").i(), r.iHang)
            assertEquals("$at i_peak", c("i_peak").i(), r.iPeak)
            assertEquals("$at i1", c("i1").i(), r.i1)
            assertEquals("$at role", c("role").s(), r.role.name.lowercase())
            assertEquals("$at working", c("working").b(), r.working)
            assertEquals("$at eccentric_dropped", c("eccentric_dropped").b(), r.eccentricDropped)
            // Exact against the desktop code on the same input …
            val e = rerun[k]
            assertEquals("$at conc Δprimary", e("concentric_delta_primary").d()!!, r.concentric.deltaPrimary, 1e-9)
            assertEquals("$at ecc Δprimary", e("eccentric_delta_primary").d()!!, r.eccentric.deltaPrimary, 1e-9)
            // … and within rounding of the historical file: series.json keeps 4 decimals and
            // the deltas are rounded to 3 (degrees/px) or 2 (px), so the last digit can flip.
            assertEquals("$at conc Δprimary (file)", c("concentric_delta_primary").d()!!, r.concentric.deltaPrimary, 0.0011)
            if (fx("xy_from_primary").b()) {
                assertEquals("$at conc Δy_up px", e("concentric_delta_y_up_px").d()!!, r.concentric.deltaYUpPx, 1e-9)
                assertEquals("$at conc Δy_up px (file)", c("concentric_delta_y_up_px").d()!!, r.concentric.deltaYUpPx, 0.011)
            }
        }
        val trim = want("trim").obj()
        assertEquals("$file n_working", trim("n_working").i(), periods.trim.nWorking)
        assertEquals("$file n_prep", trim("n_prep").i(), periods.trim.nPrep)
        assertEquals("$file set_t0", trim("set_t0").d()!!, periods.trim.setT0!!, 1e-4)
        assertEquals("$file set_t1", trim("set_t1").d()!!, periods.trim.setT1!!, 1e-4)
        trim["dy_min_px"]?.d()?.let { assertEquals("$file gate px", it, periods.trim.threshold, 1e-9) }
        trim["min_value"]?.d()?.let { assertEquals("$file gate deg", it, periods.trim.threshold, 1e-9) }
    }
}
