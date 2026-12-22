package com.motcap.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

class FormEngineTest {
    /** The example recipes reproduce the coded drills: same reps, same check values. */
    private fun sameAsCoded(stem: String, recipe: FormRecipe, coded: FormMetrics) {
        val c = FormFixtures.clip(stem)
        val got = FormEngine.analyze(c.pose, recipe, c.down)
        assertEquals("$stem reps ${got.reps.map { it.tKey }} vs ${coded.reps.map { it.tKey }}", coded.reps.size, got.reps.size)
        for ((a, b) in coded.reps.zip(got.reps)) {
            assertTrue("$stem key ${a.tKey} vs ${b.tKey}", abs(a.tKey - b.tKey) < 0.15)
            assertTrue("$stem start ${a.t0} vs ${b.t0}", abs(a.t0 - b.t0) < 0.15)
            assertTrue("$stem end ${a.t1} vs ${b.t1}", abs(a.t1 - b.t1) < 0.15)
            for (ca in a.checks) {
                val cb = b.checks.firstOrNull { it.id == ca.id } ?: continue
                val va = ca.value; val vb = cb.value
                if (va == null || vb == null) {
                    // In-frame and visibility gates differ slightly between the two; allow a missing value only.
                    continue
                }
                val tol = if (ca.unit == "°") 3.0 else 0.03
                assertTrue("$stem rep ${a.rep} ${ca.id}: coded $va, recipe $vb", abs(va - vb) <= tol)
                if (ca.ok != null && cb.ok != null && abs(va - vb) < 0.5) assertEquals("$stem ${ca.id} ok", ca.ok, cb.ok)
            }
        }
        assertEquals(coded.cues.map { it.substringBefore(" (") }, got.cues.map { it.substringBefore(" (") })
        assertEquals(recipe.id, got.recipe)
    }

    @Test fun pikeRecipeMatchesCodedDrill() {
        val r = FormFixtures.example("pike_push_up")
        for (stem in listOf("20261221_183643", "20261221_183506")) {
            val c = FormFixtures.clip(stem)
            sameAsCoded(stem, r, PikePushUp.analyze(c.pose, c.down))
        }
    }

    @Test fun legRaiseRecipeMatchesCodedDrill() {
        val r = FormFixtures.example("ring_leg_raise")
        for (stem in listOf("20261221_181933", "20261221_181812")) {
            val c = FormFixtures.clip(stem)
            sameAsCoded(stem, r, RingLegRaise.analyze(c.pose, c.down))
        }
    }

    @Test fun holdWithoutRepsIsJudgedAsOneSpan() {
        // Ring support hold: hands well below shoulders, arms straight.
        val r = FormRecipe(
            id = "ring_support_hold", name = "Ring support hold", side = "both",
            measures = mapOf(
                "elbow" to MeasureSpec("angle", listOf("shoulder", "elbow", "wrist"), combine = "min", lpfHz = 3.0),
                "support" to MeasureSpec("along_gravity", listOf("mid_shoulder", "mid_wrist"), lpfHz = 3.0),
            ),
            active = listOf(BoundSpec("support", min = 0.9), BoundSpec("elbow", min = 150.0)),
            checks = listOf(
                CheckSpec("elbows", "Elbows (typical)", "elbow", at = "key", stat = "median", min = 160.0),
                CheckSpec("time", "Held", "elbow", at = "rep", stat = "duration", unit = "s", places = 1),
            ),
        ).validate()
        val c = FormFixtures.clip("20261221_181812")
        // Before the leg raises: standing (not active), then support from ~17.3 s. For a hold
        // "key" is the whole span, so the median ignores the moment of getting up.
        val n = c.pose.frames.indexOfFirst { it.t > 19.0 }
        val m = FormEngine.analyze(c.pose.copy(frames = c.pose.frames.take(n)), r, c.down)
        assertEquals(1, m.reps.size)
        val rep = m.reps.single()
        assertTrue("starts ${rep.t0}", rep.t0 in 16.5..18.0)
        val held = rep.checks.first { it.id == "time" }.value!!
        assertTrue("held $held", held in 1.0..2.6)
        assertEquals(true, rep.checks.first { it.id == "elbows" }.ok)
    }

    @Test fun recipeRoundTripsThroughJson() {
        val r = FormFixtures.example("ring_leg_raise")
        assertEquals(r, FormRecipe.fromJson(r.toJson()))
    }

    @Test fun badRecipesAreRefusedWithAReason() {
        val good = FormFixtures.example("pike_push_up")
        fun refuses(r: FormRecipe, want: String) = try {
            r.validate(); fail("accepted: $want")
        } catch (e: AnalysisError) {
            assertTrue("${e.message} should mention $want", want in e.message!!)
        }
        refuses(good.copy(id = "Pike Push"), "id must be")
        refuses(good.copy(side = "front"), "side must be")
        refuses(good.copy(measures = good.measures + ("x" to MeasureSpec("angle", listOf("elbow", "wrist")))), "takes 3 points")
        refuses(good.copy(measures = good.measures + ("x" to MeasureSpec("angle", listOf("elbow", "wrist", "toe")))), "unknown point 'toe'")
        refuses(good.copy(checks = good.checks + CheckSpec("depth", "again", "elbow")), "repeats")
        refuses(good.copy(checks = listOf(CheckSpec("a", "a", "nope"))), "unknown measure nope")
        refuses(good.copy(reps = null), "needs reps")
        try { FormRecipe.fromJson("""{"id":"x","name":"x","measures":{},"checks":[],"surprise":1}"""); fail("unknown key accepted") }
        catch (e: Exception) { assertTrue(e.message!!, "surprise" in e.message!!) }
    }

    @Test fun clipAnalysisRunsRecipeDrillsAndLeavesNewExercisesToTheDesktop() {
        val c = FormFixtures.clip("20261221_183643")
        val r = FormFixtures.example("pike_push_up")
        val res = ClipAnalysis.analyze(c.pose, ClipAnalysis.RECIPE_DRILL, "side", c.down, r, r.id)
        assertEquals(3, res.nWorking)
        assertEquals("pike_push_up", res.form!!.recipe)
        assertEquals(1, res.form!!.recipeRev)
        val missing = ClipAnalysis.analyze(c.pose, ClipAnalysis.RECIPE_DRILL, "side", c.down, null, "ring_row")
        assertEquals("Form recipe ring_row is not on this phone", missing.note)
        val fresh = ClipAnalysis.analyze(c.pose, ClipAnalysis.NEW_EXERCISE, "side", c.down)
        assertTrue(fresh.note!!.startsWith("New exercise"))
        assertEquals(null, fresh.form)
    }

    @Test fun captureOnlyClipsGetNoAnalysis() {
        val c = FormFixtures.clip("20261221_183643")
        val res = ClipAnalysis.analyze(c.pose, ClipAnalysis.NO_ANALYSIS, "side", c.down)
        assertEquals("Captured without analysis", res.note)
        assertEquals(0, res.nWorking)
        assertEquals(null, res.form)
        assertEquals(null, res.ring)
    }
}
