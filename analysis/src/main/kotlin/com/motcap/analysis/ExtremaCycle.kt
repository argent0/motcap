package com.motcap.analysis

import kotlin.math.max
import kotlin.math.min

/** Event knobs of an `extrema_cycle` recipe (names follow the desktop recipe JSON). */
data class ExtremaParams(
    /** Minimum peak prominence, in primary units (px for axes, degrees for angles). */
    val minProminence: Double = 25.0,
    val minRepS: Double = 0.8,
    val minAscentS: Double = 0.5,
    val minDescentS: Double = 0.35,
    /** Low-pass cutoff for the landmark path (and the primary, when [smoothPrimary]). */
    val lpfHz: Double = 1.5,
    /**
     * Low-pass the primary at [lpfHz] before finding reps. motcap does (phone pose tracks are
     * noisier); the desktop does not, so parity runs leave it off.
     */
    val smoothPrimary: Boolean = false,
    val motionStartEnabled: Boolean = true,
    val motionVelFrac: Double = 0.18,
    val motionHoldS: Double = 0.12,
    /** Working gate: either a minimum concentric Δprimary (angles) … */
    val workingMinDeg: Double? = null,
    val workingGateMetric: String = "concentric.delta_primary",
    /** … or a concentric rise of the landmark in px (fraction of torso, else a fixed px floor). */
    val workingMinFracTorso: Double = 0.65,
    val workingFallbackPx: Double = 220.0,
)

/** One phase of a rep (concentric: start → peak; eccentric: peak → end). */
data class Phase(
    val i0: Int,
    val i1: Int,
    val t0: Double,
    val t1: Double,
    /** Change in the primary signal over the phase (peak − start, or peak − end). */
    val deltaPrimary: Double,
    /** Rise of the chosen landmark in image px over the phase (y0 − y1 on the smoothed path). */
    val deltaYUpPx: Double,
    val scored: Boolean,
)

enum class RepRole { PREP, WORKING, IGNORED }

data class Rep(
    val rep: Int,
    /** Motion start of the concentric phase (after the hang plateau). */
    val i0: Int,
    /** Lowest point before the peak (the hang / bottom). */
    val iHang: Int,
    val iPeak: Int,
    /** Lowest point after the peak. */
    val i1: Int,
    val t0: Double,
    val tHang: Double,
    val tPeak: Double,
    val t1: Double,
    val concentric: Phase,
    val eccentric: Phase,
    val role: RepRole,
    val eccentricDropped: Boolean,
) {
    val working: Boolean get() = role == RepRole.WORKING
}

data class Trim(
    val gateMetric: String,
    /** Gate threshold in primary units (degrees) or px. */
    val threshold: Double,
    val nWorking: Int,
    val nPrep: Int,
    val nIgnored: Int,
    /** Start of the first working rep; null without working reps. */
    val setT0: Double?,
    /** Peak of the last working rep (its lowering counts as dismount); with holds, the end of that lowering. */
    val setT1: Double?,
)

data class Segment(val role: String, val t0: Double, val t1: Double)

data class Periods(
    val reps: List<Rep>,
    val trim: Trim,
    val segments: List<Segment>,
    /** The series reps were found on: the primary, low-passed when smoothing was on. */
    val signal: DoubleArray,
) {
    val nWorking: Int get() = trim.nWorking
}

/**
 * The desktop `extrema_cycle` strategy: peaks of the primary are rep tops, the lowest
 * points between them are bottoms, motion start is found by walking back from the top,
 * then reps are split into prep / working / ignored by a working gate.
 */
object ExtremaCycle {
    /**
     * @param primary 1D series (y_up px or degrees). Low-passed first when
     *   [ExtremaParams.smoothPrimary] is set; otherwise used as given, like the desktop.
     * @param landmarkY image y of the chosen landmark (pull-ups: the shoulder; angles: the
     *   elbow). It is low-passed for the px phase geometry. When null, −primary stands in.
     * @param torsoPx torso length for the px gate (working = concentric rise ≥
     *   [ExtremaParams.workingMinFracTorso] × torso); null uses [ExtremaParams.workingFallbackPx],
     *   as the desktop recipe run always does.
     * @param hangs when given, reps are looked for only inside these holds, each on its own, so
     *   mounting and dismounting cannot make or distort one; working = concentric rise ≥
     *   [minFracReach] × the hold's reach. Null looks at the whole clip.
     */
    fun periods(
        primary: DoubleArray,
        t: DoubleArray,
        fps: Double,
        params: ExtremaParams,
        landmarkY: DoubleArray? = null,
        torsoPx: Double? = null,
        hangs: List<Hang>? = null,
        minFracReach: Double = 0.6,
    ): Periods {
        require(t.size == primary.size) { "t length must match primary" }
        val y = landmarkY ?: DoubleArray(primary.size) { -primary[it] }
        require(y.size == primary.size) { "landmarkY length must match primary" }
        val signal = if (params.smoothPrimary) Butterworth.lpf(primary, params.lpfHz, fps) else primary
        if (hangs != null) return inHangs(primary, y, t, fps, params, signal, hangs, minFracReach)
        val raw = detect(signal, y, t, fps, params)
        val (reps, trim) = if (params.workingMinDeg != null) {
            trimByMin(raw, params.workingMinDeg, params.workingGateMetric)
        } else {
            val dyMin = if (torsoPx != null && torsoPx > 1) params.workingMinFracTorso * torsoPx else params.workingFallbackPx
            trimByMin(raw, dyMin, "concentric.delta_y_up_px")
        }
        return Periods(reps, trim, segments(trim, t), signal)
    }

    private fun segments(trim: Trim, t: DoubleArray): List<Segment> {
        val tEnd = if (t.isNotEmpty()) t.last() else 0.0
        return if (trim.setT0 != null && trim.setT1 != null) listOf(
            Segment("prep", 0.0, trim.setT0),
            Segment("working", trim.setT0, trim.setT1),
            Segment("dismount", trim.setT1, tEnd),
        ) else listOf(Segment("prep", 0.0, tEnd))
    }

    /** Reps inside each hold only: the series is cut first, so filtering cannot blend in the jump or the drop. */
    private fun inHangs(
        primary: DoubleArray, y: DoubleArray, t: DoubleArray, fps: Double, params: ExtremaParams,
        whole: DoubleArray, hangs: List<Hang>, minFracReach: Double,
    ): Periods {
        val signal = whole.copyOf()
        val raw = ArrayList<RawRep>()
        val gates = ArrayList<Double>()
        for (h in hangs) {
            val cut = primary.copyOfRange(h.i0, h.i1 + 1)
            val s = if (params.smoothPrimary) Butterworth.lpf(cut, params.lpfHz, fps) else cut
            s.copyInto(signal, h.i0)
            val found = detect(s, y.copyOfRange(h.i0, h.i1 + 1), t.copyOfRange(h.i0, h.i1 + 1), fps, params, leaveOutRests = true)
                .filter { it.conc.deltaYUpPx >= SWAY_FRAC_REACH * h.reachPx }
            found.mapTo(raw) { it.shift(h.i0) }
            repeat(found.size) { gates += minFracReach * h.reachPx }
        }
        val (reps, trim) = trimByMin(raw, gates.minOrNull() ?: 0.0, "concentric.delta_y_up_px") { gates[it] }
        // The hold already leaves the drop out, so the set keeps its last lowering. Half reps at either
        // end belong to it too: they are shown and checked.
        val set = if (trim.nWorking == 0) trim else trim.copy(setT0 = reps.first().t0, setT1 = reps.last().t1)
        return Periods(reps, set, segments(set, t), signal)
    }

    /** Rises below this share of the way to the bar are the body settling or swaying, not a try. */
    private const val SWAY_FRAC_REACH = 0.2

    private class RawRep(val i0: Int, val iHang: Int, val iPeak: Int, val i1: Int, val tHang: Double, val conc: Phase, val ecc: Phase) {
        fun shift(k: Int) = RawRep(
            i0 + k, iHang + k, iPeak + k, i1 + k, tHang,
            conc.copy(i0 = conc.i0 + k, i1 = conc.i1 + k), ecc.copy(i0 = ecc.i0 + k, i1 = ecc.i1 + k),
        )
    }

    /**
     * @param leaveOutRests start a rep when the pull starts and end it when the lowering ends, so hanging
     *   before, between or after reps is in none of them. Rises are still measured from the lowest points.
     */
    private fun detect(
        prim: DoubleArray, landmarkY: DoubleArray, t: DoubleArray, fps: Double, p: ExtremaParams, leaveOutRests: Boolean = false,
    ): List<RawRep> {
        val n = prim.size
        if (n < fps.toInt()) return emptyList()
        val ys = Butterworth.lpf(Num.fillNan(landmarkY), p.lpfHz, fps)
        val minDist = max(2, Num.pyRoundInt(p.minRepS * 0.45 * fps))
        val peaks = FindPeaks.find(prim, distance = minDist.toDouble(), prominence = p.minProminence)
        if (peaks.isEmpty()) return emptyList()

        fun hang(lo0: Int, hi0: Int): Int {
            var lo = lo0.coerceIn(0, n - 1); var hi = hi0.coerceIn(0, n - 1)
            if (hi < lo) { val s = lo; lo = hi; hi = s }
            return Num.argmin(prim, lo, hi)
        }

        val out = ArrayList<RawRep>()
        for ((pi, peak) in peaks.withIndex()) {
            val leftBound = if (pi > 0) peaks[pi - 1] else 0
            val rightBound = if (pi + 1 < peaks.size) peaks[pi + 1] else n - 1
            var vHang = hang(leftBound, peak)
            val v1 = hang(peak, rightBound)
            if (vHang >= peak || v1 <= peak) continue
            if (out.isNotEmpty() && vHang < out.last().i1) {
                vHang = out.last().i1 // share the bottom with the previous rep
                if (vHang >= peak) continue
            }
            if (t[v1] - t[vHang] < p.minRepS) continue
            if (t[peak] - t[vHang] < p.minAscentS || t[v1] - t[peak] < p.minDescentS) continue
            val rise = prim[peak] - prim[vHang]
            val fall = prim[peak] - prim[v1]
            if (rise < p.minProminence * 0.8 || fall < p.minProminence * 0.5) continue
            if (leaveOutRests) {
                val start = moveEnd(prim, vHang, peak, p.motionVelFrac)
                val end = moveEnd(prim, v1, peak, p.motionVelFrac)
                out += RawRep(
                    start, vHang, peak, v1, t[vHang],
                    phase(vHang, peak, t, ys, Num.pyRound(rise, 3)).copy(i0 = start, t0 = t[start]),
                    phase(peak, v1, t, ys, Num.pyRound(fall, 3)).copy(i1 = end, t1 = t[end]),
                )
                continue
            }
            var v0 = if (p.motionStartEnabled) motionStart(prim, vHang, peak, fps, p.motionVelFrac, p.motionHoldS) else vHang
            if (v0 >= peak) v0 = vHang
            if (t[peak] - t[v0] < p.minDescentS) v0 = vHang
            out += RawRep(
                v0, vHang, peak, v1, t[vHang],
                phase(v0, peak, t, ys, Num.pyRound(prim[peak] - prim[v0], 3)),
                phase(peak, v1, t, ys, Num.pyRound(prim[peak] - prim[v1], 3)),
            )
        }
        return out
    }

    private fun phase(i0: Int, i1: Int, t: DoubleArray, ys: DoubleArray, deltaPrimary: Double) = Phase(
        i0 = i0, i1 = i1, t0 = t[i0], t1 = t[i1],
        deltaPrimary = deltaPrimary,
        deltaYUpPx = Num.pyRound(ys[i0] - ys[i1], 2),
        scored = false,
    )

    /** A rest is near the bottom: this share of the rise or less. Slowing down higher up is a hard rep. */
    private const val REST_MAX_FRAC = 0.25

    /**
     * Where the move between [bottom] and [peak] leaves the bottom (either may come first): from its
     * fastest point, the first slow place near the bottom. Unlike [motionStart] it does not begin at the
     * peak, where the body is slow too. Returns [bottom] when there was no rest.
     */
    internal fun moveEnd(yUp: DoubleArray, bottom: Int, peak: Int, velFrac: Double): Int {
        val rise = yUp[peak] - yUp[bottom]
        val step = if (bottom < peak) -1 else 1 // from the peak towards the bottom
        val speed = Num.gradient(yUp).also { v -> for (i in v.indices) v[i] = -step * v[i] }
        val fastest = (minOf(bottom, peak)..maxOf(bottom, peak)).maxBy { speed[it] }
        var i = fastest
        while (i != bottom) {
            if (speed[i] <= velFrac * speed[fastest] && yUp[i] - yUp[bottom] <= REST_MAX_FRAC * rise) return i
            i += step
        }
        return bottom
    }

    /**
     * Walk back from the peak to where the rise left the bottom plateau (desktop
     * `concentric_motion_start`). Returns [iHang] when no clearer start is found.
     */
    fun motionStart(yUp: DoubleArray, iHang: Int, iPeak: Int, fps: Double, velFrac: Double, holdS: Double): Int {
        if (iPeak - iHang < 3) return iHang
        val vel = Num.gradient(yUp).also { for (i in it.indices) it[i] *= fps }
        val peakVel = Num.max(vel, iHang, iPeak)
        if (peakVel <= 1e-6) return iHang
        val thresh = Num.pyMax(peakVel * velFrac, 8.0)
        val hold = max(2, Num.pyRoundInt(holdS * fps))
        var i = iPeak
        while (i > iHang && vel[i] > thresh) i--
        var low = 0
        var j = i
        while (j > iHang) {
            if (vel[j] <= thresh) {
                low++
                if (low >= hold) return min(iPeak - 1, j + hold)
            } else {
                low = 0
            }
            j--
        }
        for (k in iHang until iPeak) if (vel[k] > thresh) return k
        return iHang
    }

    /**
     * Working gate (desktop `annotate_working_by_min` / `annotate_set_trim`): reps whose
     * [metric] reaches [threshold] are working; reps before the first are prep; non-working
     * reps after it are ignored; the last working rep's lowering is dropped as dismount.
     */
    private fun trimByMin(
        raw: List<RawRep>, threshold: Double, metric: String,
        /** Gate for the rep at this index, when holds have their own. */
        gate: (Int) -> Double = { threshold },
    ): Pair<List<Rep>, Trim> {
        val value: (RawRep) -> Double = when (metric) {
            "concentric.delta_primary" -> { r -> r.conc.deltaPrimary }
            "eccentric.delta_primary" -> { r -> r.ecc.deltaPrimary }
            "concentric.delta_y_up_px" -> { r -> r.conc.deltaYUpPx }
            else -> throw AnalysisError("unsupported working gate metric: $metric")
        }
        val passes = raw.mapIndexed { i, r -> val v = value(r); !v.isNaN() && v >= gate(i) }
        val first = passes.indexOf(true)
        val last = passes.lastIndexOf(true)
        val reps = raw.mapIndexed { i, r ->
            val role = when {
                first < 0 || i < first -> RepRole.PREP
                passes[i] -> RepRole.WORKING
                else -> RepRole.IGNORED
            }
            val working = role == RepRole.WORKING
            val dropped = working && i == last
            Rep(
                rep = i + 1, i0 = r.i0, iHang = r.iHang, iPeak = r.iPeak, i1 = r.i1,
                t0 = r.conc.t0, tHang = r.tHang, tPeak = r.conc.t1, t1 = r.ecc.t1,
                concentric = r.conc.copy(scored = working),
                eccentric = r.ecc.copy(scored = working && !dropped),
                role = role,
                eccentricDropped = dropped,
            )
        }
        val trim = Trim(
            gateMetric = metric,
            threshold = threshold,
            nWorking = passes.count { it },
            nPrep = if (first < 0) raw.size else first,
            nIgnored = reps.count { it.role == RepRole.IGNORED },
            setT0 = if (first < 0) null else reps[first].t0,
            setT1 = if (first < 0) null else reps[last].tPeak,
        )
        return reps to trim
    }
}
