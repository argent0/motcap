package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

/** Knobs of a `ring_period` recipe (desktop `recipes/ring_circles.yaml`). */
data class RingParams(
    /** Landmarks whose separation is the signal (wrists). */
    val pair: Pair<String, String> = "left_wrist" to "right_wrist",
    /** Landmarks whose x separation is the unit (shoulders). */
    val scalePair: Pair<String, String> = "left_shoulder" to "right_shoulder",
    /** Image axis the pair separation is measured on: `x`, or `y` / `y_up` for vertical. */
    val axis: String = "x",
    /** Low-pass for every landmark path. */
    val lpfHz: Double = 1.5,
    /** Second low-pass on the separation (in shoulder widths) before periods are found. */
    val separationLpfHz: Double = 1.2,
    /** Peak prominence, in shoulder widths (the recipe keeps the desktop key `min_prominence_px`). */
    val minProminenceSw: Double = 0.35,
    val minRepS: Double = 1.2,
    val minAscentS: Double = 0.35,
    val minDescentS: Double = 0.35,
    val motionStartEnabled: Boolean = true,
    val motionVelFrac: Double = 0.18,
    val motionHoldS: Double = 0.10,
    /** A period counts as a circle when the separation opens by at least this many shoulder widths. */
    val minSw: Double = 0.8,
)

/** One counted ring circle (together → wide → together). */
@Serializable
data class RingCircle(
    val rep: Int,
    val i0: Int,
    @SerialName("i_peak") val iPeak: Int,
    val i1: Int,
    val t0: Double,
    /** Widest point of the circle. */
    @SerialName("t_peak") val tPeak: Double,
    val t1: Double,
    /** How far the wrists opened, in shoulder widths. */
    @SerialName("delta_separation_sw") val deltaSeparationSw: Double,
    /**
     * Mean absolute jerk of each wrist along the chord from the start of the circle to its
     * far point (torso lengths/s³), averaged over the two wrists. Lower is smoother.
     */
    @SerialName("wrist_maj") val wristMaj: Double? = null,
    @SerialName("wrist_maj_l") val wristMajL: Double? = null,
    @SerialName("wrist_maj_r") val wristMajR: Double? = null,
    /** Area of this circle's shoulder-jerk convex hull. */
    @SerialName("hull_area") val hullArea: Double,
    /** Area of the hull of every circle's shoulder jerk together. */
    @SerialName("set_hull_area") val setHullArea: Double,
    /** [hullArea] / [setHullArea]: this circle's share of the clip's shoulder-jerk envelope. */
    @SerialName("hull_area_ratio") val hullAreaRatio: Double? = null,
)

/** Ring circles results for one clip (the desktop ring-circles `summary.json` fields). */
@Serializable
data class RingMetrics(
    val fps: Double,
    /** Median shoulder–hip distance; null when the hips were not tracked throughout. */
    @SerialName("torso_px") val torsoPx: Double?,
    @SerialName("shoulder_px") val shoulderPx: Double,
    @SerialName("set_hull_area") val setHullArea: Double,
    @SerialName("n_circles") val nCircles: Int,
    /** The counting gate, in shoulder widths. */
    @SerialName("min_sw") val minSw: Double,
    @SerialName("set_t0") val setT0: Double? = null,
    @SerialName("set_t1") val setT1: Double? = null,
    val circles: List<RingCircle>,
    /** Sample times and the low-passed wrist separation (shoulder widths), for the chart. */
    val t: List<Double>,
    @SerialName("separation_sw") val separationSw: List<Double?>,
)

/**
 * Ring circles, ported from the desktop `motion.ring_circles` (commit 2cb2cd1).
 *
 * The signal is wrist separation along one image axis divided by the median shoulder width.
 * One period (together → wide → together) is one circle; periods are found with the same
 * extrema-cycle detector as pull-ups, and a period counts when the wrists open by at least
 * [RingParams.minSw] shoulder widths. There is no concentric/eccentric split. Each circle
 * gets a wrist MAJ (chord jerk) and the share of the clip's shoulder-jerk hull it covers.
 */
object RingCircles {
    /** Intermediate result, with the full separation series (shoulder widths) the periods were found on. */
    class Result(
        val fps: Double,
        val torsoPx: Double,
        val shoulderPx: Double,
        val setHullArea: Double,
        val circles: List<RingCircle>,
        val separation: DoubleArray,
        val minSw: Double,
    )

    /** Runs [recipe] (a `ring_period` recipe) on a clip's pose. */
    fun analyze(pose: PoseFile, recipe: Recipe): RingMetrics {
        val tracks = pose.toTracks()
        val t = tracks.t
        if (t.size < 2) throw AnalysisError("pose track too short")
        // As the desktop: the rate is the median frame step, not the nominal sampling rate.
        val fps = 1.0 / Num.median(DoubleArray(t.size - 1) { t[it + 1] - t[it] })
        val res = analyzeTracks(t, tracks.landmarks, recipe.ringParams(), fps)
        return metrics(t, res)
    }

    fun metrics(t: DoubleArray, res: Result) = RingMetrics(
        fps = Num.pyRound(res.fps, 3),
        torsoPx = res.torsoPx.takeIf { it.isFinite() },
        shoulderPx = res.shoulderPx,
        setHullArea = res.setHullArea,
        nCircles = res.circles.size,
        minSw = res.minSw,
        setT0 = res.circles.firstOrNull()?.t0,
        setT1 = res.circles.lastOrNull()?.t1,
        circles = res.circles,
        t = t.map { Num.pyRound(it, 3) },
        separationSw = res.separation.map { if (it.isFinite()) Num.pyRound(it, 3) else null },
    )

    /** Desktop `analyze_tracks`: periods, wrist MAJ and shoulder-jerk hull ratios. */
    fun analyzeTracks(t: DoubleArray, xyBy: Map<String, Track>, p: RingParams, fps: Double): Result {
        val names = listOf(p.pair.first, p.pair.second, p.scalePair.first, p.scalePair.second, "left_hip", "right_hip")
        for (name in names) if (name !in xyBy) throw AnalysisError("missing landmark track: $name")
        fun smooth(tr: Track) = Track(Butterworth.lpf(tr.x, p.lpfHz, fps), Butterworth.lpf(tr.y, p.lpfHz, fps))
        val wristL = smooth(xyBy.getValue(p.pair.first))
        val wristR = smooth(xyBy.getValue(p.pair.second))
        val shL = smooth(xyBy.getValue(p.scalePair.first))
        val shR = smooth(xyBy.getValue(p.scalePair.second))
        val hipL = smooth(xyBy.getValue("left_hip"))
        val hipR = smooth(xyBy.getValue("right_hip"))
        val n = t.size

        val sepPx = separation(wristL, wristR, p.axis)
        val shPx = separation(shL, shR, "x")
        val shFinite = shPx.filter { it.isFinite() }.toDoubleArray()
        val shMed = if (shFinite.isNotEmpty()) Num.median(shFinite) else 0.0
        if (!(shMed > 1)) throw AnalysisError("shoulder width is not usable")
        val sep = DoubleArray(n) { sepPx[it] / shMed }
        val sepS = Butterworth.lpf(sep, p.separationLpfHz, fps)

        // np.median over every frame: a NaN anywhere makes the torso NaN, as on the desktop.
        val torsoD = DoubleArray(n) {
            hypot(0.5 * (shL.x[it] + shR.x[it]) - 0.5 * (hipL.x[it] + hipR.x[it]),
                0.5 * (shL.y[it] + shR.y[it]) - 0.5 * (hipL.y[it] + hipR.y[it]))
        }
        val torso = if (torsoD.any { it.isNaN() }) Double.NaN else Num.median(torsoD)

        val params = ExtremaParams(
            minProminence = p.minProminenceSw,
            minRepS = p.minRepS,
            minAscentS = p.minAscentS,
            minDescentS = p.minDescentS,
            lpfHz = p.lpfHz,
            smoothPrimary = false,
            motionStartEnabled = p.motionStartEnabled,
            motionVelFrac = p.motionVelFrac,
            motionHoldS = p.motionHoldS,
            // Desktop keeps cycles whose concentric Δprimary (peak − start) reaches min_sw.
            workingMinDeg = p.minSw,
            workingGateMetric = "concentric.delta_primary",
        )
        val periods = ExtremaCycle.periods(sepS, t, fps, params, landmarkY = DoubleArray(n) { -sepS[it] })
        val kept = periods.reps.filter { it.role == RepRole.WORKING }

        val jL = planarJerk(shL, torso, fps)
        val jR = planarJerk(shR, torso, fps)
        val clouds = kept.map { c ->
            val pts = ArrayList<DoubleArray>()
            for ((jx, jy) in listOf(jL, jR)) for (i in c.i0..c.i1) {
                if (jx[i].isFinite() && jy[i].isFinite()) pts += doubleArrayOf(jx[i], jy[i])
            }
            pts
        }
        val (setArea, ratios) = hullAreaRatios(clouds)

        val circles = kept.mapIndexed { k, c ->
            val majL = wristPeriodMaj(wristL, t, c.i0, c.i1, torso, fps)
            val majR = wristPeriodMaj(wristR, t, c.i0, c.i1, torso, fps)
            val majs = listOfNotNull(majL, majR)
            RingCircle(
                rep = k + 1,
                i0 = c.i0, iPeak = c.iPeak, i1 = c.i1,
                t0 = Num.pyRound(c.t0, 4), tPeak = Num.pyRound(c.tPeak, 4), t1 = Num.pyRound(c.t1, 4),
                deltaSeparationSw = Num.pyRound(c.concentric.deltaPrimary, 4),
                wristMaj = if (majs.isEmpty()) null else Num.pyRound(majs.average(), 4),
                wristMajL = majL?.let { Num.pyRound(it, 4) },
                wristMajR = majR?.let { Num.pyRound(it, 4) },
                hullArea = Num.pyRound(hullArea(clouds[k]), 6),
                setHullArea = Num.pyRound(setArea, 6),
                hullAreaRatio = ratios[k]?.let { Num.pyRound(it, 6) },
            )
        }
        return Result(
            fps = fps,
            torsoPx = Num.pyRound(torso, 3),
            shoulderPx = Num.pyRound(shMed, 3),
            setHullArea = Num.pyRound(setArea, 6),
            circles = circles,
            separation = sepS,
            minSw = p.minSw,
        )
    }

    /** Absolute separation of a pair on one image axis (`x`, else y). */
    fun separation(a: Track, b: Track, axis: String): DoubleArray =
        if (axis == "x") DoubleArray(a.size) { abs(a.x[it] - b.x[it]) }
        else DoubleArray(a.size) { abs(a.y[it] - b.y[it]) }

    /**
     * Desktop `hip_fe.jerk_of`: third derivative by Savitzky–Golay (window ≤ 9, order 3),
     * or three gradients when the series is shorter than 5 samples.
     */
    fun jerkOf(x: DoubleArray, dt: Double): DoubleArray {
        val w = minOf(9, if (x.size % 2 == 1) x.size else x.size - 1)
        if (w >= 5) return SavitzkyGolay.filter(x, w, 3, deriv = 3, delta = dt)
        if (x.size < 2) return DoubleArray(x.size) { Double.NaN }
        fun grad(f: DoubleArray) = Num.gradient(f).also { for (i in it.indices) it[i] /= dt }
        return grad(grad(grad(x)))
    }

    /** Desktop `planar_jx_jy_up`: per-axis jerk of a path in torso units; y is flipped to world-up. */
    fun planarJerk(tr: Track, torsoPx: Double, fps: Double): Pair<DoubleArray, DoubleArray> {
        val s = if (torsoPx > 1) torsoPx else 1.0
        val jx = jerkOf(DoubleArray(tr.size) { tr.x[it] / s }, 1.0 / fps)
        val jy = jerkOf(DoubleArray(tr.size) { tr.y[it] / s }, 1.0 / fps)
        return jx to DoubleArray(jy.size) { -jy[it] }
    }

    /** MAJ of chord-u jerk over one full circle (start → far point → return); null when it can't be measured. */
    fun wristPeriodMaj(xy: Track, t: DoubleArray, i0: Int, i1: Int, torsoPx: Double, fps: Double): Double? {
        if (i1 - i0 < 4 || torsoPx <= 1) return null
        val m = i1 - i0 + 1
        val px = DoubleArray(m) { xy.x[i0 + it] / torsoPx }
        val py = DoubleArray(m) { xy.y[i0 + it] / torsoPx }
        if (px.any { !it.isFinite() } || py.any { !it.isFinite() }) return null
        var apex = 0
        var far = -1.0
        for (k in 0 until m) {
            val d = hypot(px[k] - px[0], py[k] - py[0])
            if (d > far) { far = d; apex = k }
        }
        if (apex < 2 || apex > m - 3) return null
        val dx = px[apex] - px[0]
        val dy = py[apex] - py[0]
        val len = hypot(dx, dy)
        val (ux, uy) = if (len < 1e-12) 0.0 to -1.0 else dx / len to dy / len
        val u = DoubleArray(m) { (px[it] - px[0]) * ux + (py[it] - py[0]) * uy }
        val jerk = jerkOf(u, 1.0 / fps)
        if (jerk.any { !it.isFinite() }) return null
        val dur = t[i1] - t[i0]
        if (dur <= 1e-6) return null
        var area = 0.0
        for (k in 0 until m - 1) area += 0.5 * (abs(jerk[k]) + abs(jerk[k + 1])) * (t[i0 + k + 1] - t[i0 + k])
        return area / dur
    }

    /**
     * Desktop `_envelope_hull`: Andrew monotone-chain convex hull of the finite points,
     * vertices rounded to 6 places. Fewer than 3 distinct points come back as they are.
     */
    fun convexHull(points: List<DoubleArray>): List<DoubleArray> {
        val pts = points.filter { it[0].isFinite() && it[1].isFinite() }
            .map { it[0] to it[1] }
            .distinct()
            .sortedWith(compareBy({ it.first }, { it.second }))
        if (pts.size <= 2) return pts.map { doubleArrayOf(it.first, it.second) }
        fun cross(o: Pair<Double, Double>, a: Pair<Double, Double>, b: Pair<Double, Double>) =
            (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)
        val lower = ArrayList<Pair<Double, Double>>()
        for (q in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), q) <= 0) lower.removeAt(lower.size - 1)
            lower += q
        }
        val upper = ArrayList<Pair<Double, Double>>()
        for (q in pts.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), q) <= 0) upper.removeAt(upper.size - 1)
            upper += q
        }
        return (lower.dropLast(1) + upper.dropLast(1)).map { doubleArrayOf(Num.pyRound(it.first, 6), Num.pyRound(it.second, 6)) }
    }

    /** Desktop `hull_area`: area of the convex hull; zero when the points are not a polygon. */
    fun hullArea(points: List<DoubleArray>): Double {
        val pts = points.filter { it[0].isFinite() && it[1].isFinite() }
        if (pts.size < 3) return 0.0
        val hull = convexHull(pts)
        if (hull.size < 3) return 0.0
        var s1 = 0.0
        var s2 = 0.0
        for (i in hull.indices) {
            val a = hull[i]; val b = hull[(i + 1) % hull.size]
            s1 += a[0] * b[1]
            s2 += a[1] * b[0]
        }
        return 0.5 * abs(s1 - s2)
    }

    /** Desktop `hull_area_ratios`: (set area, each cloud's area / set area). The set hull pools every cloud. */
    fun hullAreaRatios(clouds: List<List<DoubleArray>>): Pair<Double, List<Double?>> {
        val usable = clouds.filter { it.isNotEmpty() }
        if (usable.isEmpty()) return 0.0 to clouds.map { null }
        val setArea = hullArea(usable.flatten())
        return setArea to clouds.map { c -> if (setArea <= 1e-12) null else hullArea(c) / setArea }
    }
}
