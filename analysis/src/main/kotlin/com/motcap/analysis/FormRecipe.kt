package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A form recipe: one data file per exercise (`<id>.form.json`) that the phone runs offline
 * with [FormEngine]. It names the joints that matter, how to measure them, the limits that
 * mark a fault and the cue to give; reps are optional (holds and flows have none).
 *
 * Written by `tools/agent/recipe_tool.py` after a new exercise has been talked through, or
 * by hand. See `tools/agent/README.md` for the format with examples.
 */
@Serializable
data class FormRecipe(
    val schema: String = SCHEMA,
    /** File-name-safe id, e.g. `pike_push_up`. */
    val id: String,
    /** What the picker shows, e.g. `Pike push-up`. */
    val name: String,
    /** Bumped on every change, so results say which version judged them. */
    val rev: Int = 1,
    /** Camera position the thresholds were set for: `side`, `toward` or `back`. */
    val view: String? = null,
    @SerialName("sample_fps") val sampleFps: Double = 15.0,
    /**
     * Which body side side-relative points (`elbow`, `knee`…) use: `near` (the better-seen
     * side, once per clip), `left`, `right`, or `both` (each measure combines the two sides
     * frame by frame, see [MeasureSpec.combine]).
     */
    val side: String = "near",
    /** Joints that matter, for people reading the recipe (the measures are what is computed). */
    @SerialName("key_joints") val keyJoints: List<String> = emptyList(),
    val measures: Map<String, MeasureSpec>,
    /** The exercise is in progress only where every bound holds (e.g. hips above shoulders). */
    val active: List<BoundSpec> = emptyList(),
    /** Optional rep finder; without it the whole active span is judged as one hold. */
    val reps: RepSpec? = null,
    val checks: List<CheckSpec>,
    /** Measure drawn on the results chart (default: the rep measure, else the first check's). */
    val chart: String? = null,
    /** Dashed target line on the chart. */
    @SerialName("chart_ref") val chartRef: Double? = null,
    /** Filming advice and caveats shown with the results. */
    val notes: List<String> = emptyList(),
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    /** Throws [AnalysisError] naming the first problem. */
    fun validate(): FormRecipe {
        fun fail(msg: String): Nothing = throw AnalysisError("recipe $id: $msg")
        if (schema != SCHEMA) fail("schema must be $SCHEMA")
        if (!ID_RE.matches(id)) fail("id must be lowercase letters, digits and _")
        if (name.isBlank()) fail("name is empty")
        if (side !in SIDES) fail("side must be one of $SIDES")
        if (sampleFps !in 5.0..60.0) fail("sample_fps must be 5–60")
        if (measures.isEmpty()) fail("no measures")
        for ((key, m) in measures) {
            val want = MEASURE_POINTS[m.kind] ?: fail("measure $key: kind must be one of ${MEASURE_POINTS.keys}")
            if (m.points.size != want) fail("measure $key: ${m.kind} takes $want points, got ${m.points.size}")
            for (p in m.points) if (!FormEngine.isPointName(p)) fail("measure $key: unknown point '$p'")
            if (m.combine !in COMBINE) fail("measure $key: combine must be one of $COMBINE")
            if (m.ref !in setOf("up", "down")) fail("measure $key: ref must be up or down")
            if (m.lpfHz < 0 || m.lpfHz >= sampleFps / 2) fail("measure $key: lpf_hz must be 0 (off) or below half of sample_fps")
        }
        for (b in active) {
            if (b.measure !in measures) fail("active: unknown measure ${b.measure}")
            if (b.min == null && b.max == null) fail("active ${b.measure}: give min or max")
        }
        reps?.let { r ->
            if (r.measure !in measures) fail("reps: unknown measure ${r.measure}")
            if (r.key !in setOf("min", "max")) fail("reps.key must be min or max")
            if (r.minRange <= 0) fail("reps.min_range must be > 0")
            if (r.boundRef !in setOf("local", "rest")) fail("reps.bound_ref must be local or rest")
            if (r.tempoLabels.size != 2) fail("reps.tempo_labels needs two labels")
        }
        if (checks.isEmpty()) fail("no checks")
        val ids = HashSet<String>()
        for (c in checks) {
            if (!ids.add(c.id)) fail("check id ${c.id} repeats")
            if (c.measure !in measures) fail("check ${c.id}: unknown measure ${c.measure}")
            if (c.at !in AT) fail("check ${c.id}: at must be one of $AT")
            if (c.stat !in STATS) fail("check ${c.id}: stat must be one of $STATS")
            if (reps == null && c.at in setOf("after_key", "top_zone")) fail("check ${c.id}: at=${c.at} needs reps")
            if (c.min != null && c.max != null && c.min > c.max) fail("check ${c.id}: min > max")
        }
        chart?.let { if (it !in measures) fail("chart: unknown measure $it") }
        return this
    }

    companion object {
        const val SCHEMA = "motcap.form_recipe.v1"
        val SIDES = setOf("near", "left", "right", "both")
        val COMBINE = setOf("max", "min", "mean")
        val MEASURE_POINTS = mapOf("angle" to 3, "vs_vertical" to 2, "elevation" to 2, "along_gravity" to 2, "across_gravity" to 2)
        val AT = setOf("key", "rep", "after_key", "top_zone", "before_rep")
        val STATS = setOf("min", "max", "median", "mean", "range", "drop", "duration")
        private val ID_RE = Regex("[a-z][a-z0-9_]{0,63}")
        val json = Json { ignoreUnknownKeys = false; encodeDefaults = true; prettyPrint = true; explicitNulls = false }
        fun fromJson(text: String): FormRecipe = json.decodeFromString(serializer(), text).validate()
    }
}

/**
 * How one quantity is measured each frame.
 *
 * Points are landmark names. Side-relative names (`shoulder`, `elbow`, `wrist`, `hip`,
 * `knee`, `ankle`, `heel`, `foot_index`, `ear`, `eye`) take the recipe's side; `mid_<name>`
 * is the midpoint of left and right; full names (`nose`, `left_knee`) are used as given.
 *
 * Kinds:
 * - `angle` [a, vertex, b]: interior angle at the vertex, 0–180°.
 * - `vs_vertical` [from, to]: angle of from→to against gravity [ref] (`up`: 0° = pointing up).
 * - `elevation` [from, to]: how far from→to is raised from hanging (0°) toward horizontal (90°),
 *   from its height drop over its longest seen length, so it reads the same seen from the
 *   front (foreshortened) or the side. For limbs: hip→knee is thigh height.
 * - `along_gravity` [a, b]: how far b is below a along gravity, in torso lengths.
 * - `across_gravity` [a, b]: b's offset from a across gravity, in torso lengths.
 */
@Serializable
data class MeasureSpec(
    val kind: String,
    val points: List<String>,
    /** With side `both`: how the two sides combine per frame. */
    val combine: String = "max",
    /** Low-pass after combining; 0 keeps raw values (and gaps, so nothing is invented). */
    @SerialName("lpf_hz") val lpfHz: Double = 0.0,
    /** Frames where any point is less visible than this are not measured. */
    @SerialName("min_visibility") val minVisibility: Double = 0.0,
    /** Frames where any point is outside (or within 3% of the edge of) the image are not measured. */
    @SerialName("in_frame") val inFrame: Boolean = false,
    /** `vs_vertical` only: angle from `up` or `down`. */
    val ref: String = "up",
)

@Serializable
data class BoundSpec(val measure: String, val min: Double? = null, val max: Double? = null)

/**
 * Reps: each a dip (`key = min`) or a rise (`key = max`) of [measure] by at least
 * [minRange], at least [minGapS] apart. Start and end are where it comes back within
 * [boundMargin] of the level before/after (`bound_ref = local`) or of rest (`rest`, the
 * 25th/75th percentile of the clip).
 */
@Serializable
data class RepSpec(
    val measure: String,
    val key: String,
    @SerialName("min_range") val minRange: Double,
    /** The key must reach at least this far (≤ for min, ≥ for max). */
    @SerialName("key_beyond") val keyBeyond: Double? = null,
    /** The key must be at least this far beyond rest. */
    @SerialName("beyond_rest") val beyondRest: Double? = null,
    /** Smoothing of the measure for finding reps (checks use the measure's own). */
    @SerialName("lpf_hz") val lpfHz: Double = 1.5,
    @SerialName("min_gap_s") val minGapS: Double = 1.0,
    @SerialName("max_half_s") val maxHalfS: Double = 4.0,
    @SerialName("bound_ref") val boundRef: String = "local",
    @SerialName("bound_margin") val boundMargin: Double = 10.0,
    /** Labels for the time into the key and back out (e.g. Lowering, Pressing). */
    @SerialName("tempo_labels") val tempoLabels: List<String> = listOf("Into the rep", "Out of the rep"),
)

/**
 * One fault check per rep (or per hold). [at] picks the frames:
 * `key` ±0.2 s around the rep's key frame; `rep` its whole span; `after_key` from the key to
 * 0.4 s past the end (lockout); `top_zone` frames within 10 of the key value (the top of a
 * raise); `before_rep` the second before it starts. [stat] reduces them; `drop` is the median
 * before the rep minus the least during it, `duration` the zone's length in seconds.
 * Within target: ≥ [min] and ≤ [max]; with neither the check is information only.
 */
@Serializable
data class CheckSpec(
    val id: String,
    val label: String,
    val measure: String,
    val at: String = "key",
    val stat: String = "median",
    val min: Double? = null,
    val max: Double? = null,
    /** Advice when most reps miss the target. */
    val cue: String? = null,
    val unit: String? = null,
    val places: Int = 0,
)
