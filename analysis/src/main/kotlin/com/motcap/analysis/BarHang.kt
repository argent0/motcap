package com.motcap.analysis

import kotlin.math.hypot

/** Knobs for [BarHang.find]; lengths are fractions of the torso. */
data class HangParams(
    val leftHand: String = "left_wrist",
    val rightHand: String = "right_wrist",
    /** How far the hands may be from the bar and still count as holding it. */
    val tolFracTorso: Double = 0.25,
    /** Shortest hold that counts as a hang. */
    val minHangS: Double = 1.5,
    /** Tracking dropouts up to this long do not end a hang. */
    val maxGapS: Double = 0.4,
    /** At the bottom the shoulders must be at least this far below the hands. */
    val minReachFracTorso: Double = 0.4,
    /** A working rep raises the shoulders by at least this share of the way to the bar. */
    val minFracReach: Double = 0.6,
)

/** One stretch of holding the bar, as inclusive frame indices. */
data class Hang(
    val i0: Int,
    val i1: Int,
    /** Image distance from the hands down to the shoulders at the bottom, px. */
    val reachPx: Double,
)

/**
 * Finds when someone hangs from a bar: the hands stay in one place, above the shoulders. Walking
 * in, jumping up and dropping off all move the hands, and on rings or the floor the hands are
 * below the shoulders, so none of those count. Assumes the camera does not move.
 */
object BarHang {
    private const val LET_GO_FRAC_REACH = 1.1

    /** Null when it cannot be judged (no hand, shoulder or torso tracks); empty when nobody hangs. */
    fun find(tracks: PoseTracks, torsoPx: Double?, p: HangParams): List<Hang>? {
        val names = listOf(p.leftHand, p.rightHand, "left_shoulder", "right_shoulder")
        if (torsoPx == null || torsoPx <= 1 || names.any { it !in tracks.landmarks }) return null
        val (lh, rh, ls, rs) = names.map { tracks[it] }
        val n = tracks.t.size
        val hx = DoubleArray(n) { 0.5 * (lh.x[it] + rh.x[it]) }
        val hy = DoubleArray(n) { 0.5 * (lh.y[it] + rh.y[it]) }
        val drop = DoubleArray(n) { 0.5 * (ls.y[it] + rs.y[it]) - hy[it] } // shoulders below hands: positive

        // The bar is where the raised hands spend the most time.
        val tol = p.tolFracTorso * torsoPx
        val raised = (0 until n).filter { hx[it].isFinite() && drop[it].isFinite() && drop[it] > 0 }
        val near = { a: Int, b: Int -> hypot(hx[a] - hx[b], hy[a] - hy[b]) <= tol }
        val seed = raised.maxByOrNull { a -> raised.count { near(a, it) } } ?: return emptyList()
        val at = raised.filter { near(seed, it) }
        val barX = Num.median(DoubleArray(at.size) { hx[at[it]] })
        val barY = Num.median(DoubleArray(at.size) { hy[at[it]] })

        // At the top the shoulders may pass the hands, so only the hands' place matters here.
        val holding = (0 until n).filter { hx[it].isFinite() && hypot(hx[it] - barX, hy[it] - barY) <= tol }
        val runs = ArrayList<IntArray>()
        for (i in holding) {
            val last = runs.lastOrNull()
            if (last != null && tracks.t[i] - tracks.t[last[1]] <= p.maxGapS) last[1] = i else runs += intArrayOf(i, i)
        }
        return runs.mapNotNull { (a, b) ->
            val below = (a..b).map { drop[it] }.filter { it.isFinite() }.sorted()
            if (tracks.t[b] - tracks.t[a] < p.minHangS || below.isEmpty()) return@mapNotNull null
            val reach = below[((below.size - 1) * 0.9).toInt()]
            if (reach < p.minReachFracTorso * torsoPx) return@mapNotNull null
            // Letting go drops the shoulders below the hang before the hands have left the bar.
            var end = b
            while (end > a && !(drop[end] <= LET_GO_FRAC_REACH * reach)) end--
            Hang(a, end, reach)
        }
    }
}
