package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The path of the shoulders and hips in each part of a rep, and how far it is from a straight line
 * (`motcap.overlay.v1`). Measured on the phone by [BodyPath], or elsewhere by tools/clip_overlay.py.
 * Points are [seconds, x, y] in upright video pixels.
 */
@Serializable
data class ClipPath(val schema: String = SCHEMA, val clip: String = "", val width: Int, val height: Int, val legs: List<Leg>) {
    @Serializable
    data class Leg(val rep: Int, val dir: String, val t0: Double, val t1: Double, val shoulders: Trace, val hips: Trace) {
        val up: Boolean get() = dir == "up"
        val label: String get() = "Rep $rep $dir"
    }

    @Serializable
    data class Trace(
        /** Between the path and the line, in hundredths of the torso length squared. */
        @SerialName("area_pct_torso2") val area: Double,
        @SerialName("mean_off_pct") val meanOff: Double,
        /** Furthest from the line, % of torso length; plus is to the right in the picture. */
        @SerialName("max_off_pct") val maxOff: Double,
        val path: List<List<Double>>,
    ) {
        /** The path's point nearest in time to [t], while the leg lasts. */
        fun at(t: Double): List<Double>? =
            if (path.isEmpty() || t < path.first()[0] || t > path.last()[0]) null else path.minBy { abs(it[0] - t) }
    }

    /** The rep to draw at [t]: the last one begun, or the first before any has. */
    fun repAt(t: Double): Int = (legs.lastOrNull { it.t0 <= t } ?: legs.first()).rep

    companion object { const val SCHEMA = "motcap.overlay.v1" }
}

/**
 * Finds reps where the whole body goes up and down over a hand that stays put (pull-ups, dips), and
 * measures the area between the body's path and the straight line joining each part's two ends.
 *
 * Only the hand the camera sees better is used: from the side the far hand is hidden, and its guessed
 * place jumps about. Moving that hand (mount, dismount) ends the hold. Assumes a still camera.
 */
object BodyPath {
    // Lengths are fractions of the torso.
    /** How far the hand may be from its place and still count as holding. */
    private const val HOLD_TOL = 0.25
    private const val MAX_GAP_S = 0.4
    private const val MIN_HOLD_S = 1.5
    /** Shoulder travel that makes a part of a rep; less is sway. */
    private const val MIN_TRAVEL = 0.3
    /** The hips must travel at least this share of what the shoulders do, or the body is not moving as one. */
    private const val MIN_HIP_SHARE = 0.5
    /** The hips must hang at least this far below the shoulders: upright, not piked or lying. */
    private const val MIN_UPRIGHT = 0.5
    /** Before the first rep the body is at rest: this still, for this long. */
    private const val REST_TOL = 0.03
    private const val REST_S = 0.7
    /** Part of the travel at each end that is waiting, not moving. */
    private const val END_TRIM = 0.005
    /** Smoothing reaches this far to each side: 5 frames at 15 fps. */
    private const val SMOOTH_S = 0.133
    /** Lowering this far past the lowest point so far is letting go. */
    private const val DROP = 0.15

    private class Line(val x: DoubleArray, val y: DoubleArray)

    /** Null when no such rep is found. */
    fun analyze(pose: PoseFile): ClipPath? {
        val names = pose.landmarkNames
        val need = listOf("shoulder", "hip", "wrist").flatMap { listOf("left_$it", "right_$it") }.map { names.indexOf(it) }
        if (need.any { it < 0 }) return null
        val (ls, rs, lh, rh) = need
        val frames = pose.frames.filter { it.xy != null }
        val n = frames.size
        if (n < 5) return null
        val t = DoubleArray(n) { frames[it].t }
        fun v(j: Int, k: Int) = DoubleArray(n) { frames[it].xy!![3 * j + k].toDouble() }
        val step = Num.median(DoubleArray(n - 1) { t[it + 1] - t[it] })
        if (step <= 0) return null
        val half = maxOf(1, Math.round(SMOOTH_S / step).toInt())
        fun mid(a: Int, b: Int, k: Int): DoubleArray {
            val p = v(a, k); val q = v(b, k)
            return smooth(DoubleArray(n) { (p[it] + q[it]) / 2 }, half)
        }
        val sh = Line(mid(ls, rs, 0), mid(ls, rs, 1))
        val hip = Line(mid(lh, rh, 0), mid(lh, rh, 1))
        val len = DoubleArray(n) { hypot(sh.x[it] - hip.x[it], sh.y[it] - hip.y[it]) }
        val rough = Num.median(len)
        if (rough <= 1) return null
        val hand = need.drop(4).maxBy { Num.median(v(it, 2)) }
        val wx = v(hand, 0); val wy = v(hand, 1)

        val legs = ArrayList<ClipPath.Leg>()
        var rep = 0
        for ((a, b) in holds(wx, wy, t, HOLD_TOL * rough)) {
            val turns = turns(sh.y, t, a, b, rough, wy)
            if (turns.size < 2) continue
            val parts = turns.zipWithNext { i, j -> trim(sh.y, i, j) }
            val travel = { y: DoubleArray -> Num.median(DoubleArray(parts.size) { abs(y[parts[it].second] - y[parts[it].first]) }) }
            if (travel(hip.y) < MIN_HIP_SHARE * travel(sh.y)) continue
            val moving = parts[0].first..parts.last().second
            if (Num.median(moving.map { hip.y[it] - sh.y[it] }.toDoubleArray()) < MIN_UPRIGHT * rough) continue
            // Torso length at rest before the first rep, where it is not foreshortened by leaning.
            val start = parts[0].first
            val torso = Num.median((a..start).filter { t[it] >= t[start] - 2 }.map { len[it] }.toDoubleArray())
            val firstUp = sh.y[turns[1]] < sh.y[turns[0]]
            for ((i, j) in parts) {
                val up = sh.y[j] < sh.y[i]
                if (up == firstUp) rep++
                legs += ClipPath.Leg(rep, if (up) "up" else "down", r(t[i], 3), r(t[j], 3),
                    measure(sh, t, i, j, torso), measure(hip, t, i, j, torso))
            }
        }
        return if (legs.isEmpty()) null else ClipPath(width = pose.width, height = pose.height, legs = legs)
    }

    /** Stretches where the hand is at the place it spends the most time. */
    private fun holds(x: DoubleArray, y: DoubleArray, t: DoubleArray, tol: Double): List<Pair<Int, Int>> {
        val near = { a: Int, b: Int -> val dx = x[a] - x[b]; val dy = y[a] - y[b]; dx * dx + dy * dy <= tol * tol }
        // A few hundred places to try are enough, and keep long clips quick.
        val seed = (x.indices step maxOf(1, x.size / 500)).maxBy { a -> x.indices.count { near(a, it) } }
        val at = x.indices.filter { near(seed, it) }
        val px = Num.median(DoubleArray(at.size) { x[at[it]] }); val py = Num.median(DoubleArray(at.size) { y[at[it]] })
        val runs = ArrayList<Pair<Int, Int>>()
        for (i in x.indices) {
            if (hypot(x[i] - px, y[i] - py) > tol) continue
            val last = runs.lastOrNull()
            if (last != null && t[i] - t[last.second] <= MAX_GAP_S) runs[runs.size - 1] = last.first to i else runs += i to i
        }
        return runs.filter { (a, b) -> t[b] - t[a] >= MIN_HOLD_S }
    }

    /** Tops and bottoms of the reps in one hold, in order; the first is the end of the rest before them. */
    private fun turns(y: DoubleArray, t: DoubleArray, a: Int, b: Int, torso: Double, wy: DoubleArray): List<Int> {
        val min = MIN_TRAVEL * torso
        val out = ArrayList<Int>()
        var low = a; var high = a // of the body: low is the largest y
        var dir = 0 // 1 going down the picture, -1 going up
        for (i in a..b) {
            if (dir >= 0 && y[i] > y[low]) low = i
            if (dir <= 0 && y[i] < y[high]) high = i
            if (dir >= 0 && y[low] - y[i] > min) { out += low; dir = -1; high = i }
            else if (dir <= 0 && y[i] - y[high] > min) { out += high; dir = 1; low = i }
        }
        if (dir != 0) out += if (dir == 1) low else high
        if (out.size < 2) return emptyList()
        // Still moving as the hand leaves: cut off, not finished.
        if (t[b] - t[out.last()] < 0.15) out.removeAt(out.size - 1)
        if (out.size < 2) return emptyList()

        val sign = if (y[out[0]] > y[out[1]]) 1 else -1
        for (k in out[1] downTo a) {
            if (t[k] - t[a] < REST_S) break
            if (sign * (y[k] - y[out[1]]) <= min) continue
            var j = k
            while (j > a && t[k] - t[j - 1] <= REST_S) j--
            if (Num.max(y, j, k) - (j..k).minOf { y[it] } < REST_TOL * torso) {
                out[0] = (j..k).maxBy { sign * y[it] }
                break
            }
        }

        val down = { k: Int -> y[out[k]] > y[out[k - 1]] }
        val bottoms = out.indices.filter { if (it == 0) !down(1) else down(it) }.map { out[it] }
        val hanging = Num.median(DoubleArray(bottoms.size) { wy[bottoms[it]] - y[bottoms[it]] }) < 0
        // On bars the body starts at the top: a rise first is getting on, a lowering last is getting off.
        if (!hanging && !down(1)) out.removeAt(0)
        if (out.size >= 2 && down(out.size - 1) &&
            (!hanging || y[out.last()] > out.dropLast(1).maxOf { y[it] } + DROP * torso)) out.removeAt(out.size - 1)
        return out
    }

    /** Leave out the waiting at each end. */
    private fun trim(y: DoubleArray, i: Int, j: Int): Pair<Int, Int> {
        val e = END_TRIM * abs(y[j] - y[i])
        val from = (i until j).last { abs(y[it] - y[i]) <= e }
        return from to (from + 1..j).first { abs(y[it] - y[j]) <= e }
    }

    private fun measure(l: Line, t: DoubleArray, i: Int, j: Int, torso: Double): ClipPath.Trace {
        val dy = l.y[j] - l.y[i]
        val slope = if (abs(dy) < 1e-6) 0.0 else (l.x[j] - l.x[i]) / dy
        val off = DoubleArray(j - i + 1) { l.x[i + it] - (l.x[i] + slope * (l.y[i + it] - l.y[i])) }
        var area = 0.0
        for (k in 0 until j - i) area += (abs(off[k]) + abs(off[k + 1])) / 2 * abs(l.y[i + k + 1] - l.y[i + k])
        return ClipPath.Trace(
            area = r(area / (torso * torso) * 100, 2),
            meanOff = r(if (abs(dy) < 1e-6) 0.0 else area / abs(dy) / torso * 100, 1),
            maxOff = r(off.maxBy { abs(it) } / torso * 100, 1),
            path = (i..j).map { listOf(r(t[it], 3), r(l.x[it], 1), r(l.y[it], 1)) },
        )
    }

    private fun smooth(v: DoubleArray, half: Int) = DoubleArray(v.size) { i ->
        val lo = maxOf(0, i - half); val hi = minOf(v.size - 1, i + half)
        (lo..hi).sumOf { v[it] } / (hi - lo + 1)
    }

    private fun r(v: Double, n: Int): Double = Math.pow(10.0, n.toDouble()).let { Math.round(v * it) / it }
}
