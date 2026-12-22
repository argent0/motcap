package com.motcap.analysis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.GZIPInputStream

/**
 * Pike push-ups and ring leg raises on the 2026-12-21 field-trip clips (pose rounded to
 * 0.1 px; gravity from each sidecar). Rep times were checked against the video frames.
 */
class FormDrillsTest {
    private class Clip(val pose: PoseFile, val down: DoubleArray?)

    private fun clip(stem: String): Clip {
        val text = GZIPInputStream(javaClass.getResourceAsStream("/form/$stem.json.gz")!!).readBytes().decodeToString()
        val o = Json.parseToJsonElement(text).jsonObject
        val pose = PoseFile.fromJson(o["pose"].toString())
        val d = o["gravity_summary"]?.let { runCatching { it.jsonObject["image_down"]!!.jsonArray }.getOrNull() }
            ?.map { it.jsonPrimitive.doubleOrNull ?: 0.0 }
        return Clip(pose, d?.let { doubleArrayOf(it[0], it[1], 0.0) })
    }

    private fun FormRep.v(id: String) = checks.first { it.id == id }
    private fun near(want: Double, got: Double, tol: Double, what: String) =
        assertTrue("$what: want ≈$want, got $got", kotlin.math.abs(want - got) <= tol)

    @Test fun pikePushUpsFindTheThreeRepsAndMeasureFromTheNearArm() {
        for ((stem, bottoms) in listOf(
            "20261221_183643" to listOf(15.0, 22.0, 28.3),
            "20261221_183506" to listOf(22.7, 29.7, 37.2),
        )) {
            val c = clip(stem)
            val m = PikePushUp.analyze(c.pose, c.down)
            assertEquals("$stem side", "right", m.side)
            assertEquals("$stem reps ${m.reps.map { it.tKey }}", bottoms.size, m.reps.size)
            bottoms.zip(m.reps).forEach { (t, r) -> near(t, r.tKey, 1.0, "$stem bottom") }
            for (r in m.reps) {
                val depth = r.v("depth").value!!
                assertTrue("$stem depth $depth", depth in 80.0..130.0)
                assertTrue("$stem lockout", r.v("lockout").value!! >= 170.0)
                assertTrue("$stem hip ${r.v("hip_angle").value}", r.v("hip_angle").value!! in 75.0..110.0)
                assertTrue("$stem forearm", r.v("forearm").value!! <= 20.0)
            }
            // Feet rest on a box outside the frame: knees are judged at most once, when the
            // feet were briefly in shot.
            assertTrue("$stem knees", m.reps.count { it.v("knees").ok != null } <= 1)
            // Not one rep reached 90°: depth is the first cue.
            assertTrue("$stem cues ${m.cues}", m.cues.first().startsWith("Go deeper"))
        }
    }

    @Test fun ringLegRaisesFindEachRaiseAndCheckSupport() {
        for ((stem, tops) in listOf(
            "20261221_181933" to listOf(15.7, 18.6, 21.6, 24.2),
            // The last raise is held from about 27 s to 29.7 s.
            "20261221_181812" to listOf(19.5, 22.1, 24.8, 28.5),
        )) {
            val c = clip(stem)
            val m = RingLegRaise.analyze(c.pose, c.down)
            val got = m.reps.map { listOf(it.t0, it.t1) }
            assertEquals("$stem reps $got", tops.size, m.reps.size)
            tops.zip(m.reps).forEach { (t, r) -> assertTrue("$stem: raise at $t not in $got", t in r.t0..r.t1) }
            for (r in m.reps) {
                assertTrue("$stem height ${r.v("height").value}", r.v("height").value!! in 60.0..100.0)
                assertTrue("$stem elbows ${r.v("elbows").value}", r.v("elbows").value!! >= 150.0)
                assertTrue("$stem swing", r.v("swing").value!! <= 0.3)
            }
        }
    }

    @Test fun standingWithoutRaisesFindsNoLegRaise() {
        val c = clip("20261221_181812")
        // First 16 s: adjusting the straps, standing.
        val n = c.pose.frames.indexOfFirst { it.t > 16.0 }
        val m = RingLegRaise.analyze(c.pose.copy(frames = c.pose.frames.take(n)), c.down)
        assertEquals(m.reps.map { it.tKey }.toString(), 0, m.reps.size)
        assertTrue(m.notes.first().startsWith("No leg raise"))
    }

    @Test fun legRaisesAreNotPikePushUps() {
        val c = clip("20261221_181933")
        assertEquals(0, PikePushUp.analyze(c.pose, c.down).reps.size)
    }

    @Test fun clipAnalysisRoutesFormDrills() {
        val c = clip("20261221_183643")
        val res = ClipAnalysis.analyze(c.pose, PikePushUp.ID, "side", c.down)
        assertNotNull(res.note ?: "ok", res.form)
        assertEquals(res.form!!.reps.size, res.nWorking)
        val back = ClipResult.fromJson(res.toJson())
        assertEquals(res.form!!.summary, back.form!!.summary)
    }

    @Test fun cuesListOnlyChecksMostRepsMissed() {
        val reps = (1..4).map { k ->
            FormRep(k, 0.0, 1.0, 2.0, listOf(
                FormCheck("depth", "d", 100.0, "°", "≤ 90°", false),
                FormCheck("lockout", "l", 178.0, "°", "≥ 165°", true),
                FormCheck("knees", "k", if (k <= 2) 150.0 else 170.0, "°", "≥ 160°", k > 2),
            ))
        }
        val cues = FormGeom.cues(FormGeom.summarize(reps), mapOf("depth" to "Deeper", "lockout" to "Lock", "knees" to "Knees"))
        assertEquals(listOf("Deeper (4 of 4 reps; mean 100°, target ≤ 90°)", "Knees (2 of 4 reps; mean 160°, target ≥ 160°)"), cues)
    }
}
