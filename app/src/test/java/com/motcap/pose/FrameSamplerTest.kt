package com.motcap.pose

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class FrameSamplerTest {
    private fun count(sampleFps: Double, sourceFps: Double, seconds: Double, jitter: Double = 0.0): Int {
        val s = FrameSampler(sampleFps)
        val rnd = Random(7)
        val n = (seconds * sourceFps).toInt()
        return (0 until n).count { s.take(it / sourceFps + (rnd.nextDouble() - 0.5) * jitter) }
    }

    @Test fun halvesThirtyFpsToFifteen() {
        assertEquals(150, count(15.0, 30.0, 10.0))
    }

    @Test fun keepsEveryFrameWhenSamplingAtSourceRate() {
        assertEquals(300, count(30.0, 30.0, 10.0))
        assertEquals(300, count(30.0, 29.97, 10.02))
    }

    @Test fun variableFrameRateJitterDoesNotDropFrames() {
        // ±4 ms jitter on a 30 fps stream, as in the Samsung VFR files.
        assertEquals(150, count(15.0, 30.0, 10.0, jitter = 0.008), 1)
        assertEquals(300, count(30.0, 30.0, 10.0, jitter = 0.008), 2)
    }

    private fun assertEquals(want: Int, got: Int, tol: Int) =
        org.junit.Assert.assertTrue("want $want ± $tol, got $got", kotlin.math.abs(want - got) <= tol)
}
