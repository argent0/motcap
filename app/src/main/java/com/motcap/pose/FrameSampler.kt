package com.motcap.pose

/**
 * Picks frames at about [sampleFps] from a variable-frame-rate stream by presentation time:
 * a frame is taken when it reaches the next target time (minus a quarter period of slack, so
 * timestamp jitter does not skip frames). With [sampleFps] at or above the source rate every
 * frame is taken.
 */
class FrameSampler(sampleFps: Double) {
    private val period = 1.0 / sampleFps
    private val slack = 0.25 * period
    private var next = 0.0

    init { require(sampleFps > 0) }

    fun take(tSeconds: Double): Boolean {
        if (tSeconds < next - slack) return false
        next += period
        while (next <= tSeconds) next += period
        return true
    }
}
