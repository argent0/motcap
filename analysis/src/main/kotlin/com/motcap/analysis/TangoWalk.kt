package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Tango walk metrics (milestone 5): hip flexion/extension per leg and its jerk, hip-centre
 * jerk, posture lean against gravity, and steps.
 *
 * Hip FE is the desktop `motion.hip_fe` definition: the signed angle of the thigh
 * (hip → knee) from gravity-down in the sagittal plane, + when the thigh is ahead of the
 * hip in the walking direction, low-passed at 3 Hz (order 4, zero phase). Jerk is the
 * third derivative by Savitzky–Golay (order 3) over a window of about 0.6 s (9 samples at
 * the desktop's 15 fps, 19 at 30 fps).
 *
 * Hip FE is measured **side-on only**, from the 2D image thigh against gravity-down in the
 * image. Filmed toward or away from the camera the thigh swings in depth, and MediaPipe's
 * depth guess missed by 8° RMS on the desktop's hallway walks, seeing under half the
 * swing on some (decision 9), so those views get no FE, no FE jerk and no FE-based steps.
 *
 * - **Toward / back:** forward lean would also need depth, so these views report only what
 *   the image shows: side tilt of the trunk and head against gravity (the sidecar's roll),
 *   steps from the feet (the front foot sits lower in the image), sideways wander and jerk.
 *   (MediaPipe's world axes also ignore the camera's pitch: on the phone, a 20° backward
 *   lean left the world trunk within 7° of image vertical, and its head lean read ±47°.)
 *
 * Frames where a hip or knee is below [MIN_VISIBILITY] are left out of the series and the
 * summaries; [WalkMetrics.legsInShot] says how many frames were usable.
 */
object TangoWalk {
    const val LPF_HZ = 3.0
    const val JERK_WINDOW_S = 0.6
    /** Steps are flexion peaks at least this far apart and this prominent. */
    const val STEP_MIN_GAP_S = 0.35
    const val STEP_PROMINENCE_DEG = 5.0

    /** Toward/back steps: ankle height difference peaks at least this big, torso lengths. */
    const val FOOT_STEP_PROMINENCE = 0.08

    /** Hips and knees below this MediaPipe visibility don't count (often out of frame). */
    const val MIN_VISIBILITY = 0.5f
    /** Below this fraction of usable frames the walk result carries a warning note. */
    const val MIN_LEGS_IN_SHOT = 0.6

    /**
     * @param view `side`, `toward` or `back` (the sidecar's camera view).
     * @param cameraDown unit gravity-down vector in camera axes (x right, y down, z along the
     *   optical axis), from the sidecar; null assumes an upright, level camera (0, 1, 0).
     */
    fun analyze(pose: PoseFile, view: String, cameraDown: DoubleArray? = null): WalkMetrics {
        val tr = pose.toTracks()
        val n = tr.t.size
        val fs = tr.fps
        val gravitySource = if (cameraDown != null) "sidecar" else "assumed_level"
        // Down projected onto the image plane (the phone's roll only).
        val dImg = cameraDown?.let { d ->
            hypot(d[0], d[1]).let { if (it > 1e-6) doubleArrayOf(d[0] / it, d[1] / it) else null }
        } ?: doubleArrayOf(0.0, 1.0)
        val vis = visibility(pose)
        val ok = BooleanArray(n) { i ->
            listOf("left_hip", "right_hip", "left_knee", "right_knee").all { (vis[it]?.get(i) ?: 0f) >= MIN_VISIBILITY }
        }
        fun masked(x: DoubleArray) = DoubleArray(n) { if (ok[it]) x[it] else Double.NaN }

        val hipL = tr["left_hip"]; val hipR = tr["right_hip"]
        val hipMid = mid(hipL, hipR)
        val shMid = mid(tr["left_shoulder"], tr["right_shoulder"])
        val earMid = mid(tr["left_ear"], tr["right_ear"])
        val ankMid = mid(tr["left_ankle"], tr["right_ankle"])

        // Per-frame body scale: apparent torso length, smoothed (it changes as the dancer
        // walks toward or away from the camera).
        val torsoRaw = DoubleArray(n) { dist(shMid, hipMid, it) }
        val torso = smoothScale(torsoRaw, fs)

        val sideOn = view == "side"
        val travel: String
        var feL: DoubleArray? = null; var feR: DoubleArray? = null
        val lean = HashMap<String, DoubleArray>()
        if (sideOn) {
            // Forward along the image axis perpendicular to down, signed by the hip path.
            var f = doubleArrayOf(-dImg[1], dImg[0]) // down rotated 90° clockwise: image right when level
            val dx = netAlong(hipMid, f)
            if (dx < 0) f = doubleArrayOf(-f[0], -f[1])
            travel = if (f[0] >= 0) "right" else "left"
            feL = lpf(masked(angle2d(hipL, tr["left_knee"], dImg, f)), fs)
            feR = lpf(masked(angle2d(hipR, tr["right_knee"], dImg, f)), fs)
            lean["head"] = lpf(lean2d(shMid, earMid, dImg, f), fs)
            lean["trunk"] = lpf(lean2d(hipMid, shMid, dImg, f), fs)
            lean["legs"] = lpf(lean2d(ankMid, hipMid, dImg, f), fs)
        } else {
            // Toward the camera when the dancer grows in the image.
            val towardCam = slope(tr.t, torsoRaw) > 0
            travel = if (towardCam) "toward_camera" else "away_from_camera"
            // Sideways tilt of the trunk in the image (frontal plane), + toward image right.
            val right = doubleArrayOf(-dImg[1], dImg[0])
            lean["trunk_side"] = lpf(lean2d(hipMid, shMid, dImg, right), fs)
            lean["head_side"] = lpf(lean2d(shMid, earMid, dImg, right), fs)
        }

        val win = jerkWindow(fs, n)
        val jerkL = feL?.let { jerkOf(it, fs, win) }; val jerkR = feR?.let { jerkOf(it, fs, win) }

        // Hip-centre path in body units: (px − image centre) / torso px, which undoes the
        // perspective scale change of walking toward or away from the camera.
        val cx = pose.width / 2.0; val cy = pose.height / 2.0
        val hx = DoubleArray(n) { (hipMid.x[it] - cx) / torso[it] }
        val hy = DoubleArray(n) { (hipMid.y[it] - cy) / torso[it] }
        val hipJerk = hipJerk(hx, hy, fs, win)

        val steps = if (feL != null && feR != null) steps(tr.t, masked(feL), masked(feR), fs)
        else footSteps(tr, torso, ok, fs)
        val stepTimes = steps.map { it.t }
        val periods = stepTimes.zipWithNext { a, b -> b - a }

        val stepLen = if (sideOn) stepLengths(steps, tr, torso) else null
        val drift = if (!sideOn) lateralDrift(tr.t, hx, ok) else null

        fun leg(fe: DoubleArray, jerk: DoubleArray): LegSummary {
            val okFe = fe.filterIndexed { i, v -> ok[i] && v.isFinite() }.toDoubleArray()
            val okJ = jerk.filterIndexed { i, v -> ok[i] && v.isFinite() }.map { abs(it) }.toDoubleArray()
            val flex = okFe.map { maxOf(it, 0.0) }.toDoubleArray()
            val ext = okFe.map { maxOf(-it, 0.0) }.toDoubleArray()
            return LegSummary(
                flexP95Deg = r(pct(flex, 95.0), 1), extP95Deg = r(pct(ext, 95.0), 1),
                rangeDeg = r(pct(okFe, 97.5) - pct(okFe, 2.5), 1),
                rmsDeg = r(sqrt(okFe.map { it * it }.average()), 1),
                jerkP95 = r(pct(okJ, 95.0), 0),
            )
        }
        val l = if (feL != null && jerkL != null) leg(feL, jerkL) else null
        val rr = if (feR != null && jerkR != null) leg(feR, jerkR) else null
        val hj = hipJerk.filterIndexed { i, v -> ok[i] && v.isFinite() }.toDoubleArray()
        val jerkThreshold = pct(hj, 90.0)

        fun series(x: DoubleArray, places: Int) = x.mapIndexed { i, v -> if (ok[i] && v.isFinite()) r(v, places) else null }
        fun leanSummary(x: DoubleArray) = x.filterIndexed { i, v -> ok[i] && v.isFinite() }.toDoubleArray().let {
            if (it.isEmpty()) null else LeanSummary(r(Num.median(it), 1), r(pct(it, 5.0), 1), r(pct(it, 95.0), 1))
        }

        val legsInShot = ok.count { it }.toDouble() / maxOf(n, 1)
        return WalkMetrics(
            legsInShot = r(legsInShot, 2),
            note = if (legsInShot < MIN_LEGS_IN_SHOT)
                "Hips and knees clearly in shot in only ${Math.round(legsInShot * 100)}% of frames: " +
                    "keep the whole body in frame, feet included." else null,
            view = view,
            gravity = gravitySource,
            travel = travel,
            sampleFps = r(fs, 3),
            t = tr.t.map { r(it, 3) },
            feL = feL?.let { series(it, 1) }, feR = feR?.let { series(it, 1) },
            jerkL = jerkL?.let { series(it, 0) }, jerkR = jerkR?.let { series(it, 0) },
            hipJerk = series(hipJerk, 2),
            lean = lean.mapValues { (_, v) -> series(v, 1) },
            left = l, right = rr,
            asymFlexDeg = if (l != null && rr != null) r(abs(l.flexP95Deg - rr.flexP95Deg), 1) else null,
            asymExtDeg = if (l != null && rr != null) r(abs(l.extP95Deg - rr.extP95Deg), 1) else null,
            hipJerkRms = r(sqrt(hj.map { it * it }.average()), 2),
            hipJerkP95 = r(pct(hj, 95.0), 2),
            leanSummary = lean.mapNotNull { (k, v) -> leanSummary(v)?.let { k to it } }.toMap(),
            steps = steps.map { Step(r(it.t, 3), it.leg) },
            stepPeriodS = if (periods.isNotEmpty()) r(Num.median(periods.toDoubleArray()), 2) else null,
            stepCv = if (periods.size >= 2) r(std(periods) / periods.average(), 2) else null,
            stepLengthLegs = stepLen?.let { r(it, 2) },
            lateralDriftRms = drift?.let { r(it, 2) },
            highJerk = spans(tr.t, hipJerk, ok, jerkThreshold, minS = 0.15).map { (a, b) -> listOf(r(a, 2), r(b, 2)) },
        )
    }

    /**
     * Gravity-down in camera axes (x right, y down, z along the optical axis) from one
     * Android gravity reading (device axes, pointing up), for a portrait phone.
     * The front camera looks along +device z and its saved video is unmirrored.
     */
    fun cameraDownFromGravity(gx: Double, gy: Double, gz: Double, frontCamera: Boolean): DoubleArray {
        val v = if (frontCamera) doubleArrayOf(gx, gy, -gz) else doubleArrayOf(-gx, gy, gz)
        return unit3(v)
    }

    // ---- signals ----------------------------------------------------------------------

    private fun lpf(x: DoubleArray, fs: Double) = Butterworth.lpf(x, LPF_HZ, fs)

    /** Odd window of about [JERK_WINDOW_S], at least 5, at most the series length. */
    fun jerkWindow(fs: Double, n: Int): Int {
        var w = Math.round(JERK_WINDOW_S * fs).toInt()
        if (w % 2 == 0) w += 1
        w = maxOf(w, 5)
        if (w > n) w = if (n % 2 == 1) n else n - 1
        return w
    }

    /** Desktop `hip_fe.jerk_of`: SG third derivative, or three gradients when too short. */
    fun jerkOf(theta: DoubleArray, fs: Double, window: Int): DoubleArray {
        val x = Num.fillNan(theta)
        if (x.none { it.isFinite() }) return x
        val dt = 1.0 / fs
        if (window >= 5 && window <= x.size) return SavitzkyGolay.filter(x, window, 3, deriv = 3, delta = dt)
        var g = x
        repeat(3) { g = Num.gradient(g).map { it / dt }.toDoubleArray() }
        return g
    }

    private fun hipJerk(hx: DoubleArray, hy: DoubleArray, fs: Double, win: Int): DoubleArray {
        val jx = jerkOf(lpf(hx, fs), fs, win)
        val jy = jerkOf(lpf(hy, fs), fs, win)
        return DoubleArray(hx.size) { hypot(jx[it], jy[it]) }
    }

    // ---- geometry ---------------------------------------------------------------------

    private fun mid(a: Track, b: Track) = Track(
        DoubleArray(a.size) { (a.x[it] + b.x[it]) / 2 }, DoubleArray(a.size) { (a.y[it] + b.y[it]) / 2 })

    private fun dist(a: Track, b: Track, i: Int) =
        if (a.isFinite(i) && b.isFinite(i)) hypot(a.x[i] - b.x[i], a.y[i] - b.y[i]) else Double.NaN

    /** Torso px low-passed at 0.5 Hz; frames before the first pose take the first value. */
    private fun smoothScale(raw: DoubleArray, fs: Double): DoubleArray {
        val s = Butterworth.lpf(raw, 0.5, fs)
        val med = raw.filter { it.isFinite() }.toDoubleArray().let { if (it.isEmpty()) 1.0 else Num.median(it) }
        return DoubleArray(s.size) { if (s[it].isFinite() && s[it] > 0.2 * med) s[it] else med }
    }

    /** Net displacement of a path along direction f (last finite − first finite). */
    private fun netAlong(p: Track, f: DoubleArray): Double {
        val idx = (0 until p.size).filter { p.isFinite(it) }
        if (idx.size < 2) return 0.0
        // Least-squares slope is steadier than first − last.
        val t = idx.map { it.toDouble() }.toDoubleArray()
        val v = idx.map { p.x[it] * f[0] + p.y[it] * f[1] }.toDoubleArray()
        return slope(t, v)
    }

    /** Least-squares slope of y over t, ignoring NaNs. */
    fun slope(t: DoubleArray, y: DoubleArray): Double {
        val idx = t.indices.filter { y[it].isFinite() }
        if (idx.size < 2) return 0.0
        val mt = idx.sumOf { t[it] } / idx.size; val my = idx.sumOf { y[it] } / idx.size
        var num = 0.0; var den = 0.0
        for (i in idx) { num += (t[i] - mt) * (y[i] - my); den += (t[i] - mt) * (t[i] - mt) }
        return if (den > 0) num / den else 0.0
    }

    /** Signed angle of a→b from [down] toward [fwd], degrees (image plane). */
    private fun angle2d(a: Track, b: Track, down: DoubleArray, fwd: DoubleArray) = DoubleArray(a.size) { i ->
        if (!a.isFinite(i) || !b.isFinite(i)) return@DoubleArray Double.NaN
        val vx = b.x[i] - a.x[i]; val vy = b.y[i] - a.y[i]
        Math.toDegrees(atan2(vx * fwd[0] + vy * fwd[1], vx * down[0] + vy * down[1]))
    }

    /** Lean of the segment lower→upper from gravity-up, + toward [fwd]. */
    private fun lean2d(lower: Track, upper: Track, down: DoubleArray, fwd: DoubleArray) = DoubleArray(lower.size) { i ->
        if (!lower.isFinite(i) || !upper.isFinite(i)) return@DoubleArray Double.NaN
        val vx = upper.x[i] - lower.x[i]; val vy = upper.y[i] - lower.y[i]
        Math.toDegrees(atan2(vx * fwd[0] + vy * fwd[1], -(vx * down[0] + vy * down[1])))
    }

    /** MediaPipe visibility per landmark and frame (0 where there is no pose). */
    private fun visibility(pose: PoseFile): Map<String, FloatArray> {
        val k = pose.landmarkNames.size
        return pose.landmarkNames.indices.associate { j ->
            pose.landmarkNames[j] to FloatArray(pose.frames.size) { i ->
                pose.frames[i].xy?.takeIf { it.size == 3 * k }?.get(3 * j + 2) ?: 0f
            }
        }
    }

    // ---- steps and paths --------------------------------------------------------------

    data class StepEvent(val t: Double, val leg: String, val i: Int)

    /** Steps are flexion peaks of each leg's FE. */
    fun steps(t: DoubleArray, feL: DoubleArray, feR: DoubleArray, fs: Double): List<StepEvent> {
        fun peaks(x: DoubleArray, leg: String): List<StepEvent> {
            if (x.count { it.isFinite() } < 5) return emptyList()
            val y = Num.fillNan(x)
            return FindPeaks.find(y, distance = STEP_MIN_GAP_S * fs * 2, prominence = STEP_PROMINENCE_DEG)
                .filter { y[it] > 0 }.map { StepEvent(t[it], leg, it) }
        }
        return (peaks(feL, "left") + peaks(feR, "right")).sortedBy { it.t }
    }

    /**
     * Toward / back: the front foot is nearer the camera, so lower in the image. Peaks of
     * (left ankle y − right ankle y) / torso mark the left foot in front, troughs the right.
     */
    private fun footSteps(tr: PoseTracks, torso: DoubleArray, ok: BooleanArray, fs: Double): List<StepEvent> {
        val al = tr["left_ankle"]; val ar = tr["right_ankle"]
        val d = DoubleArray(tr.t.size) { i ->
            if (ok[i] && al.isFinite(i) && ar.isFinite(i)) (al.y[i] - ar.y[i]) / torso[i] else Double.NaN
        }
        if (d.count { it.isFinite() } < 5) return emptyList()
        val y = lpf(d, fs)
        fun peaks(x: DoubleArray, leg: String) =
            FindPeaks.find(x, distance = STEP_MIN_GAP_S * fs * 2, prominence = FOOT_STEP_PROMINENCE)
                .filter { x[it] > 0 }.map { StepEvent(tr.t[it], leg, it) }
        return (peaks(y, "left") + peaks(DoubleArray(y.size) { -y[it] }, "right")).sortedBy { it.t }
    }

    /** Side-on: median ankle separation along the image horizontal at each step, in leg lengths. */
    private fun stepLengths(steps: List<StepEvent>, tr: PoseTracks, torso: DoubleArray): Double? {
        val al = tr["left_ankle"]; val ar = tr["right_ankle"]
        val hl = tr["left_hip"]; val hr = tr["right_hip"]
        val legs = (0 until al.size).mapNotNull { i ->
            if (!al.isFinite(i) || !hl.isFinite(i) || !ar.isFinite(i) || !hr.isFinite(i)) null
            else (hypot(al.x[i] - hl.x[i], al.y[i] - hl.y[i]) + hypot(ar.x[i] - hr.x[i], ar.y[i] - hr.y[i])) / 2
        }
        if (legs.isEmpty()) return null
        val leg = pct(legs.toDoubleArray(), 90.0)
        val seps = steps.mapNotNull { s ->
            val i = s.i
            if (!al.isFinite(i) || !ar.isFinite(i)) null else hypot(al.x[i] - ar.x[i], al.y[i] - ar.y[i]) / leg
        }
        return if (seps.isEmpty()) null else Num.median(seps.toDoubleArray())
    }

    /** Toward / back: RMS sideways distance of the hip centre from its straight-line fit, body units. */
    private fun lateralDrift(t: DoubleArray, hx: DoubleArray, ok: BooleanArray): Double? {
        val x = DoubleArray(hx.size) { if (ok[it]) hx[it] else Double.NaN }
        val idx = x.indices.filter { x[it].isFinite() }
        if (idx.size < 10) return null
        val b = slope(t, x)
        val mt = idx.sumOf { t[it] } / idx.size; val mx = idx.sumOf { x[it] } / idx.size
        return sqrt(idx.sumOf { val e = x[it] - (mx + b * (t[it] - mt)); e * e } / idx.size)
    }

    /** Stretches where x > threshold for at least [minS] seconds. */
    private fun spans(t: DoubleArray, x: DoubleArray, ok: BooleanArray, threshold: Double, minS: Double): List<Pair<Double, Double>> {
        if (!threshold.isFinite()) return emptyList()
        val out = ArrayList<Pair<Double, Double>>()
        var start = -1
        for (i in 0..x.size) {
            val hot = i < x.size && ok[i] && x[i].isFinite() && x[i] > threshold
            if (hot && start < 0) start = i
            if (!hot && start >= 0) {
                val t0 = t[start]; val t1 = t[i - 1]
                if (t1 - t0 >= minS) out.add(t0 to t1)
                start = -1
            }
        }
        return out
    }

    // ---- small maths ------------------------------------------------------------------

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(a: DoubleArray) = sqrt(dot(a, a))
    private fun unit3(a: DoubleArray): DoubleArray {
        val nn = norm(a)
        require(nn > 1e-9) { "zero vector" }
        return doubleArrayOf(a[0] / nn, a[1] / nn, a[2] / nn)
    }

    /** numpy `percentile` (linear); NaN for an empty array. */
    fun pct(x: DoubleArray, q: Double): Double {
        if (x.isEmpty()) return Double.NaN
        val s = x.sortedArray()
        val pos = q / 100.0 * (s.size - 1)
        val lo = pos.toInt(); val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    private fun std(x: List<Double>): Double {
        val m = x.average()
        return sqrt(x.sumOf { (it - m) * (it - m) } / x.size)
    }

    private fun r(v: Double, n: Int): Double {
        if (!v.isFinite()) return v
        val f = Math.pow(10.0, n.toDouble())
        return Math.round(v * f) / f
    }
}

@Serializable
data class WalkMetrics(
    /** Fraction of frames with both hips and knees clearly visible. */
    @SerialName("legs_in_shot") val legsInShot: Double,
    /** A warning to show with the results (e.g. legs out of shot). */
    val note: String? = null,
    val view: String,
    /** `sidecar` (the phone's roll from the sidecar) or `assumed_level`. */
    val gravity: String,
    /** `left`/`right` (side-on), `toward_camera`/`away_from_camera`. */
    val travel: String,
    @SerialName("sample_fps") val sampleFps: Double,
    val t: List<Double>,
    /** Hip FE, degrees: + flexion (thigh ahead), − extension. Side-on only, else null. */
    @SerialName("fe_l") val feL: List<Double?>? = null,
    @SerialName("fe_r") val feR: List<Double?>? = null,
    /** FE jerk, deg/s³ (side-on only). */
    @SerialName("jerk_l") val jerkL: List<Double?>? = null,
    @SerialName("jerk_r") val jerkR: List<Double?>? = null,
    /** Hip-centre jerk magnitude, torso lengths/s³ (image plane). */
    @SerialName("hip_jerk") val hipJerk: List<Double?>,
    /**
     * Lean from gravity-up, degrees. Side-on: `head`, `trunk`, `legs`, + forward. Toward/back:
     * `trunk_side`, `head_side`, + toward image right.
     */
    val lean: Map<String, List<Double?>>,
    /** Per-leg FE summary (side-on only). */
    val left: LegSummary? = null,
    val right: LegSummary? = null,
    @SerialName("asym_flex_deg") val asymFlexDeg: Double? = null,
    @SerialName("asym_ext_deg") val asymExtDeg: Double? = null,
    @SerialName("hip_jerk_rms") val hipJerkRms: Double,
    @SerialName("hip_jerk_p95") val hipJerkP95: Double,
    @SerialName("lean_summary") val leanSummary: Map<String, LeanSummary>,
    val steps: List<Step>,
    @SerialName("step_period_s") val stepPeriodS: Double? = null,
    @SerialName("step_cv") val stepCv: Double? = null,
    /** Side-on only: ankle separation at each step's peak flexion, in leg lengths. */
    @SerialName("step_length_legs") val stepLengthLegs: Double? = null,
    /** Toward/back only: RMS sideways wander of the hips from a straight line, torso lengths. */
    @SerialName("lateral_drift_rms") val lateralDriftRms: Double? = null,
    /** Time spans where hip-centre jerk is in the clip's top 10%. */
    @SerialName("high_jerk") val highJerk: List<List<Double>>,
)

@Serializable
data class LegSummary(
    @SerialName("flex_p95_deg") val flexP95Deg: Double,
    @SerialName("ext_p95_deg") val extP95Deg: Double,
    @SerialName("range_deg") val rangeDeg: Double,
    @SerialName("rms_deg") val rmsDeg: Double,
    @SerialName("jerk_p95") val jerkP95: Double,
)

@Serializable
data class LeanSummary(
    @SerialName("median_deg") val medianDeg: Double,
    @SerialName("p5_deg") val p5Deg: Double,
    @SerialName("p95_deg") val p95Deg: Double,
)

@Serializable
data class Step(val t: Double, val leg: String)
