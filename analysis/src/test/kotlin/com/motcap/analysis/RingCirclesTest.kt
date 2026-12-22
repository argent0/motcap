package com.motcap.analysis

import com.motcap.analysis.Fixtures.d
import com.motcap.analysis.Fixtures.i
import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Ring circles: the desktop `test_ring_circles.py` cases, parity on real clips, and app wiring. */
class RingCirclesTest {
    private fun square(s: Double) = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(s, 0.0), doubleArrayOf(s, s), doubleArrayOf(0.0, s))

    @Test fun hullAreaRatioAgainstTheSetEnvelope() {
        val small = square(1.0)
        val large = square(2.0)
        assertEquals(1.0, RingCircles.hullArea(small), 0.0)
        assertEquals(4.0, RingCircles.hullArea(large), 0.0)
        val (setArea, ratios) = RingCircles.hullAreaRatios(listOf(small, large))
        assertEquals(4.0, setArea, 0.0)
        assertEquals(0.25, ratios[0]!!, 0.0)
        assertEquals(1.0, ratios[1]!!, 0.0)
    }

    @Test fun degenerateCloudsHaveNoArea() {
        assertEquals(0.0, RingCircles.hullArea(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 1.0))), 0.0)
        assertEquals(0.0, RingCircles.hullArea(List(5) { doubleArrayOf(it.toDouble(), it.toDouble()) }), 0.0)
        val (setArea, ratios) = RingCircles.hullAreaRatios(listOf(emptyList(), emptyList()))
        assertEquals(0.0, setArea, 0.0)
        assertEquals(listOf(null, null), ratios)
    }

    @Test fun ringCirclesRecipeIsOnePeriod() {
        val r = Recipe.builtin("ring_circles")
        assertTrue(r.isRingPeriod)
        assertEquals("pair_separation", r.signal.primary.kind)
        assertEquals(30.0, r.pose!!.sampleFps!!, 0.0)
        val p = r.ringParams()
        assertEquals("x", p.axis)
        assertEquals("left_wrist" to "right_wrist", p.pair)
        assertEquals("left_shoulder" to "right_shoulder", p.scalePair)
        assertEquals(0.35, p.minProminenceSw, 0.0)
        assertEquals(1.2, p.separationLpfHz, 0.0)
        assertEquals(0.8, p.minSw, 0.0)
        assertEquals(0.10, p.motionHoldS, 0.0)
    }

    @Test fun ringRecipeNeedsBothPairs() {
        val bad = """{"id":"x","signal":{"landmarks":{"mode":"pair_separation","pair":["left_wrist","right_wrist"]},
                      "primary":{"kind":"pair_separation","axis":"x"}},
                      "events":{"strategy":"ring_period","params":{}}}"""
        val e = assertThrows(AnalysisError::class.java) { Recipe.parse(bad) }
        assertTrue(e.message!!, "scale_pair" in e.message!!)
    }

    /** The desktop synthetic clip: separation swings about one shoulder width every 2.2 s. */
    private fun synthetic(): Triple<DoubleArray, Map<String, Track>, Double> {
        val fps = 30.0
        val n = (8.0 * fps).toInt()
        val t = DoubleArray(n) { it / fps }
        fun const(x: Double, y: Double) = Track(DoubleArray(n) { x }, DoubleArray(n) { y })
        val shL = const(400.0, 700.0)
        val half = DoubleArray(n) { 50.0 + 90.0 * (0.5 + 0.5 * sin(2 * PI * t[it] / 2.2)) }
        // A 2D shoulder wiggle so the jerk cloud has area, larger on one circle.
        val iA = (4.5 * fps).toInt(); val iB = (5.2 * fps).toInt()
        for (k in iA until iB) {
            val b = 6 * PI * (k - iA) / (iB - iA - 1)
            shL.x[k] += 50.0 * sin(b); shL.y[k] += 35.0 * cos(b)
        }
        val tracks = mapOf(
            "left_wrist" to Track(DoubleArray(n) { 500.0 - half[it] }, DoubleArray(n) { 900.0 }),
            "right_wrist" to Track(DoubleArray(n) { 500.0 + half[it] }, DoubleArray(n) { 900.0 }),
            "left_shoulder" to shL,
            "right_shoulder" to const(600.0, 700.0),
            "left_hip" to const(430.0, 1100.0),
            "right_hip" to const(570.0, 1100.0),
        )
        return Triple(t, tracks, fps)
    }

    @Test fun analyzeTracksCountsWholeCirclesAndRanksHulls() {
        val (t, tracks, fps) = synthetic()
        val p = RingParams(lpfHz = 8.0, separationLpfHz = 1.2, minProminenceSw = 0.35, minRepS = 1.2,
            minAscentS = 0.3, minDescentS = 0.3, motionHoldS = 0.1, minSw = 0.5)
        val out = RingCircles.analyzeTracks(t, tracks, p, fps)
        assertTrue("circles: ${out.circles.size}", out.circles.size >= 2)
        assertTrue(out.circles.all { it.wristMaj != null && it.wristMaj!! > 0 })
        val ratios = out.circles.map { it.hullAreaRatio }
        assertTrue(ratios.all { it != null && it in 0.0..1.0 })
        assertTrue(ratios.maxOf { it!! } > 0.0)
        assertEquals(out.setHullArea, out.circles[0].setHullArea, 1e-6)
        assertEquals(200.0, out.shoulderPx, 1e-9)
    }

    @Test fun missingShouldersAreReported() {
        val (t, tracks, fps) = synthetic()
        val e = assertThrows(AnalysisError::class.java) {
            RingCircles.analyzeTracks(t, tracks - "right_shoulder", RingParams(), fps)
        }
        assertTrue(e.message!!, "right_shoulder" in e.message!!)
    }

    /**
     * Same RTMPose tracks in as the desktop analysed for the 2026-12-21 ring clips; the same
     * circles must come out (frames exact, metrics to rounding).
     */
    @Test fun matchesTheDesktopOnRealClips() {
        val recipe = Recipe.builtin("ring_circles")
        val stems = Fixtures.list("ring")
        assertEquals(3, stems.size)
        for (file in stems) {
            val fx = Fixtures.load("ring/$file")
            val t = Fixtures.doubles(fx("t"))
            val xy = fx("xy").obj().mapValues { (_, v) -> Track(Fixtures.doubles(v.obj()("x")), Fixtures.doubles(v.obj()("y"))) }
            val out = RingCircles.analyzeTracks(t, xy, recipe.ringParams(), fx("fps").d()!!)

            Fixtures.assertClose("$file separation", Fixtures.doubles(fx("separation")), out.separation, rel = 1e-7)
            assertEquals("$file torso", fx("torso_px").d()!!, out.torsoPx, 1e-3)
            assertEquals("$file shoulder", fx("shoulder_px").d()!!, out.shoulderPx, 1e-3)
            assertEquals("$file set hull", fx("set_hull_area").d()!!, out.setHullArea, 1e-5 * fx("set_hull_area").d()!!)
            val want = fx("reps").jsonArray
            assertEquals("$file circles", want.size, out.circles.size)
            for ((k, w) in want.withIndex()) {
                val o = w.obj(); val c = out.circles[k]
                val tag = "$file circle ${k + 1}"
                assertEquals("$tag i0", o("i0").i(), c.i0)
                assertEquals("$tag i_peak", o("i_peak").i(), c.iPeak)
                assertEquals("$tag i1", o("i1").i(), c.i1)
                assertEquals("$tag t0", o("t0").d()!!, c.t0, 1e-9)
                assertEquals("$tag t1", o("t1").d()!!, c.t1, 1e-9)
                assertEquals("$tag Δsep", o("delta_separation_sw").d()!!, c.deltaSeparationSw, 1e-9)
                close("$tag wrist MAJ", o("wrist_maj").d(), c.wristMaj, 1e-3)
                close("$tag wrist MAJ L", o("wrist_maj_l").d(), c.wristMajL, 1e-3)
                close("$tag wrist MAJ R", o("wrist_maj_r").d(), c.wristMajR, 1e-3)
                close("$tag hull", o("hull_area").d(), c.hullArea, 1e-5)
                close("$tag hull ratio", o("hull_area_ratio").d(), c.hullAreaRatio, 1e-5)
            }
        }
    }

    /** Relative tolerance [rel] (absolute below 1); both null passes. */
    private fun close(what: String, want: Double?, got: Double?, rel: Double) {
        if (want == null || got == null) { assertEquals(what, want, got); return }
        assertTrue("$what: want $want, got $got", abs(want - got) <= rel * maxOf(1.0, abs(want)))
    }

    /** A ring circles clip on BlazePose names, through ClipAnalysis like the app runs it. */
    @Test fun ringDrillGetsCirclesNotReps() {
        val names = PoseFile.BLAZEPOSE_33
        val fps = 30.0
        val n = (12 * fps).toInt()
        val frames = List(n) { i ->
            val t = i / fps
            val open = if (t in 1.0..11.0) sin(PI * (t - 1) / 2.5).let { it * it } else 0.0
            val xy = MutableList(names.size * 3) { if (it % 3 == 2) 0.9f else 0f }
            fun put(name: String, x: Double, y: Double) {
                val j = names.indexOf(name); xy[3 * j] = x.toFloat(); xy[3 * j + 1] = y.toFloat()
            }
            put("left_shoulder", 640.0, 700.0); put("right_shoulder", 440.0, 700.0)
            put("left_hip", 610.0, 1100.0); put("right_hip", 470.0, 1100.0)
            // Wrists together at the midline, then out to two shoulder widths apart.
            put("left_wrist", 560.0 + 200 * open, 900.0 - 80 * open); put("right_wrist", 520.0 - 200 * open, 900.0 - 80 * open)
            put("left_elbow", 620.0, 820.0); put("right_elbow", 460.0, 820.0)
            PoseFrame(t, xy)
        }
        val pose = PoseFile(model = "m", delegate = "cpu", width = 1080, height = 1920, rotationDegrees = 0,
            sampleFps = fps, landmarkNames = names, frames = frames)
        val res = ClipAnalysis.analyze(pose, "ring_circles")
        assertNull(res.note)
        assertEquals("ring_circles", res.recipe)
        assertNotNull(res.ring)
        val ring = res.ring!!
        assertEquals(4, ring.nCircles)
        assertEquals(ring.nCircles, res.nWorking)
        assertTrue(res.reps.isEmpty())
        assertEquals(ring.t.size, ring.separationSw.size)
        for (c in ring.circles) assertEquals(2.0, c.deltaSeparationSw, 0.2)
        assertEquals(res, ClipResult.fromJson(res.toJson()))
    }
}
