package com.motcap.analysis

import kotlin.math.hypot

/** Body-size estimates used to make thresholds independent of camera distance. */
object Body {
    /**
     * Median image distance from mid-shoulders to mid-hips (desktop `estimate_torso_px`).
     * Each landmark is gap-filled first. Null when shoulders or hips are missing or fewer
     * than 5 frames give a finite length.
     */
    fun torsoPx(tracks: PoseTracks): Double? {
        val names = listOf("left_shoulder", "right_shoulder", "left_hip", "right_hip")
        if (names.any { it !in tracks.landmarks }) return null
        val (ls, rs, lh, rh) = names.map { tracks[it] }
        fun mid(a: Track, b: Track): Pair<DoubleArray, DoubleArray> {
            val ax = Num.fillNan(a.x); val ay = Num.fillNan(a.y)
            val bx = Num.fillNan(b.x); val by = Num.fillNan(b.y)
            return DoubleArray(a.size) { 0.5 * (ax[it] + bx[it]) } to DoubleArray(a.size) { 0.5 * (ay[it] + by[it]) }
        }
        val (sx, sy) = mid(ls, rs)
        val (hx, hy) = mid(lh, rh)
        val d = DoubleArray(sx.size) { hypot(sx[it] - hx[it], sy[it] - hy[it]) }.filter { it.isFinite() }
        if (d.size < 5) return null
        return Num.median(d.toDoubleArray())
    }
}
