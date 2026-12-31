package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.acos
import kotlin.math.hypot

/**
 * Form feedback for the form-first drills (pike push-ups, ring support leg raises).
 * Reps are only the frame each check is measured in; the checks are the result.
 */
@Serializable
data class FormCheck(
    /** Stable key, e.g. `depth`, `lockout`, `knees_straight`. */
    val id: String,
    val label: String,
    /** Measured value; null when the joints were not visible enough to measure. */
    val value: Double? = null,
    val unit: String = "°",
    /** Human-readable target, e.g. `≤ 90°`. Empty for information-only checks. */
    val target: String = "",
    /** True when within target, false when not, null when not measured or information only. */
    val ok: Boolean? = null,
)

@Serializable
data class FormRep(
    val rep: Int,
    val t0: Double,
    /** The rep's key moment: bottom of a push-up, top of a leg raise. */
    @SerialName("t_key") val tKey: Double,
    val t1: Double,
    val checks: List<FormCheck>,
)

/** One check over the whole set: how many measured reps were within target. */
@Serializable
data class FormSummary(
    val id: String,
    val label: String,
    val target: String,
    /** Mean of the measured values. */
    val mean: Double? = null,
    val unit: String = "°",
    @SerialName("n_ok") val nOk: Int = 0,
    @SerialName("n_measured") val nMeasured: Int = 0,
)

/** A plotted signal: what reps were found on, with the target line. */
@Serializable
data class FormSeries(
    val label: String,
    val t: List<Double>,
    val v: List<Double?>,
    /** Target level drawn as a dashed line, if any. */
    val ref: Double? = null,
)

@Serializable
data class FormMetrics(
    /** `pike_push_up`, `ring_leg_raise`. */
    val exercise: String,
    /** Body side measured (`left`/`right`), or `both`. */
    val side: String,
    val reps: List<FormRep>,
    val summary: List<FormSummary>,
    /** Short advice for the checks most reps missed, most-missed first. */
    val cues: List<String>,
    val series: FormSeries,
    /** Why something could not be measured (camera view, joints out of shot). */
    val notes: List<String> = emptyList(),
    /** Form recipe that judged the clip and its revision; null for the coded drills. */
    val recipe: String? = null,
    @SerialName("recipe_rev") val recipeRev: Int? = null,
    /** Pull-ups only: what to draw on the video. */
    val marks: PullUpMarks? = null,
)

/** Shared geometry for the form drills. */
internal object FormGeom {
    /** Per-landmark visibility (0 in frames with no pose). */
    fun visibility(pose: PoseFile): Map<String, FloatArray> {
        val k = pose.landmarkNames.size
        return pose.landmarkNames.indices.associate { j ->
            pose.landmarkNames[j] to FloatArray(pose.frames.size) { i ->
                pose.frames[i].xy?.takeIf { it.size == 3 * k }?.get(3 * j + 2) ?: 0f
            }
        }
    }

    /** Gravity-down in the image plane; level camera when the sidecar has none. */
    fun downInImage(cameraDown: DoubleArray?): DoubleArray = cameraDown?.let { d ->
        hypot(d[0], d[1]).let { if (it > 1e-6) doubleArrayOf(d[0] / it, d[1] / it) else null }
    } ?: doubleArrayOf(0.0, 1.0)

    /** Angle in degrees between the vector [from]→[to] and the direction [dir] (unit). */
    fun angleTo(from: Track, to: Track, dir: DoubleArray, i: Int): Double {
        if (!from.isFinite(i) || !to.isFinite(i)) return Double.NaN
        val vx = to.x[i] - from.x[i]; val vy = to.y[i] - from.y[i]
        val n = hypot(vx, vy)
        if (n < 1e-9) return Double.NaN
        return Math.toDegrees(acos(((vx * dir[0] + vy * dir[1]) / n).coerceIn(-1.0, 1.0)))
    }

    fun mid(a: Track, b: Track) = Track(
        DoubleArray(a.size) { (a.x[it] + b.x[it]) / 2 }, DoubleArray(a.size) { (a.y[it] + b.y[it]) / 2 })

    /** Gap-fill then low-pass; all-NaN input stays NaN. */
    fun smooth(x: DoubleArray, hz: Double, fs: Double): DoubleArray {
        if (x.count { it.isFinite() } < 5) return DoubleArray(x.size) { Double.NaN }
        return Butterworth.lpf(Num.fillNan(x), hz, fs)
    }

    fun nanMedian(x: DoubleArray, lo: Int, hi: Int): Double {
        val v = (maxOf(0, lo)..minOf(x.size - 1, hi)).map { x[it] }.filter { it.isFinite() }
        return if (v.isEmpty()) Double.NaN else Num.median(v.toDoubleArray())
    }

    fun nanMin(x: DoubleArray, lo: Int, hi: Int): Double =
        (maxOf(0, lo)..minOf(x.size - 1, hi)).map { x[it] }.filter { it.isFinite() }.minOrNull() ?: Double.NaN

    fun nanMax(x: DoubleArray, lo: Int, hi: Int): Double =
        (maxOf(0, lo)..minOf(x.size - 1, hi)).map { x[it] }.filter { it.isFinite() }.maxOrNull() ?: Double.NaN

    fun r(v: Double, n: Int): Double {
        val f = Math.pow(10.0, n.toDouble())
        return Math.round(v * f) / f
    }

    fun check(id: String, label: String, value: Double, target: String, ok: (Double) -> Boolean, unit: String = "°", places: Int = 0) =
        if (value.isFinite()) FormCheck(id, label, r(value, places), unit, target, ok(value))
        else FormCheck(id, label, null, unit, target, null)

    fun info(id: String, label: String, value: Double, unit: String, places: Int = 1) =
        FormCheck(id, label, if (value.isFinite()) r(value, places) else null, unit)

    fun summarize(reps: List<FormRep>): List<FormSummary> {
        val first = reps.firstOrNull()?.checks ?: return emptyList()
        return first.map { c ->
            val all = reps.mapNotNull { rep -> rep.checks.firstOrNull { it.id == c.id } }
            val vals = all.mapNotNull { it.value }
            FormSummary(
                id = c.id, label = c.label, target = c.target,
                mean = if (vals.isEmpty()) null else r(vals.average(), 1), unit = c.unit,
                nOk = all.count { it.ok == true }, nMeasured = all.count { it.ok != null },
            )
        }
    }

    /** Advice for checks missed in at least half the measured reps, most-missed first. */
    fun cues(summary: List<FormSummary>, advice: Map<String, String>): List<String> =
        summary.filter { it.nMeasured > 0 && it.nOk * 2 <= it.nMeasured && it.id in advice }
            .sortedBy { it.nOk.toDouble() / it.nMeasured }
            .map { s -> "${advice.getValue(s.id)} (${s.nMeasured - s.nOk} of ${s.nMeasured} reps; mean ${s.mean?.let { fmt(it) }}${s.unit}, target ${s.target})" }

    private fun fmt(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else v.toString()

    fun series(label: String, t: DoubleArray, v: DoubleArray, ref: Double?) =
        FormSeries(label, t.map { r(it, 3) }, v.map { if (it.isFinite()) r(it, 1) else null }, ref)
}
