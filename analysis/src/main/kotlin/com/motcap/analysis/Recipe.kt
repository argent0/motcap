package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * An analysis recipe, in the desktop app's recipe JSON schema (`videos/.app/recipes/<id>/
 * recipe.json`). Only the fields motcap uses are modelled; others are ignored, so desktop
 * recipes load unchanged. Supported: `extrema_cycle` events on a `landmark_axis` or `angle`
 * primary, and `ring_period` events on a `pair_separation` primary (ring circles).
 */
@Serializable
data class Recipe(
    val id: String,
    val title: String? = null,
    val pose: PoseSpec? = null,
    val signal: SignalSpec,
    val events: EventsSpec,
) {
    /** Event knobs for [ExtremaCycle.periods]. */
    fun extremaParams(): ExtremaParams {
        val p = events.params
        val ms = events.motionStart
        val gate = events.trim?.workingGate
        return ExtremaParams(
            minProminence = p.minProminencePx,
            minRepS = p.minRepS,
            minAscentS = p.minAscentS,
            minDescentS = p.minDescentS,
            lpfHz = signal.lpfHz,
            motionStartEnabled = ms?.enabled ?: true,
            motionVelFrac = ms?.velFrac ?: 0.18,
            motionHoldS = ms?.holdS ?: 0.12,
            workingMinDeg = gate?.minDeg,
            workingGateMetric = gate?.metric ?: "concentric.delta_primary",
            workingMinFracTorso = gate?.minFracTorso ?: 0.65,
            workingFallbackPx = gate?.fallbackPx ?: 220.0,
        )
    }

    /** Bar-hang knobs, or null when reps need no hang (everything but pull-ups). */
    fun hangParams(): HangParams? = events.hang?.let {
        HangParams(it.pair[0], it.pair[1], it.tolFracTorso, it.minHangS, it.maxGapS, it.minReachFracTorso, it.minFracReach)
    }

    /** Ring-circle knobs for [RingCircles.analyze] (`ring_period` recipes). */
    fun ringParams(): RingParams {
        val p = events.params
        val ms = events.motionStart
        val lm = signal.landmarks
        return RingParams(
            pair = lm.pair!!.let { it[0] to it[1] },
            scalePair = lm.scalePair!!.let { it[0] to it[1] },
            axis = signal.primary.axis ?: "x",
            lpfHz = signal.lpfHz,
            separationLpfHz = p.separationLpfHz ?: signal.lpfHz,
            minProminenceSw = p.minProminencePx,
            minRepS = p.minRepS,
            minAscentS = p.minAscentS,
            minDescentS = p.minDescentS,
            motionStartEnabled = ms?.enabled ?: true,
            motionVelFrac = ms?.velFrac ?: 0.18,
            motionHoldS = ms?.holdS ?: 0.12,
            minSw = events.trim?.workingGate?.minSw ?: 0.8,
        )
    }

    val isRingPeriod: Boolean get() = events.strategy == RING_PERIOD

    /** Throws [AnalysisError] when the recipe asks for something motcap cannot run. */
    fun validate(): Recipe {
        if (events.strategy == RING_PERIOD) {
            // Desktop motion.signal_primary: pair_separation needs a landmark pair and a scale pair.
            if (signal.primary.kind != "pair_separation") fail("ring_period requires signal.primary.kind pair_separation")
            if (signal.landmarks.mode != "pair_separation") fail("pair_separation requires landmarks.mode pair_separation")
            if (signal.landmarks.pair?.size != 2) fail("pair_separation landmarks.pair must be length 2")
            if (signal.landmarks.scalePair?.size != 2) fail("pair_separation landmarks.scale_pair must be length 2")
            axis()
            return this
        }
        if (events.strategy != "extrema_cycle") fail("unsupported events.strategy: ${events.strategy}")
        when (signal.primary.kind) {
            "landmark_axis" -> {
                if (signal.landmarks.mode != "single_pair") fail("landmark_axis requires landmarks.mode single_pair")
                if (signal.landmarks.pair?.size != 2) fail("signal.landmarks.pair must have 2 names")
                axis()
            }
            "angle" -> when (signal.landmarks.mode) {
                "joint_chain" -> {
                    val joint = signal.landmarks.joint ?: signal.primary.joint ?: "elbow"
                    if (joint !in Signals.JOINT_CHAIN) fail("unsupported angle joint: $joint")
                    val side = signal.landmarks.side ?: signal.primary.side ?: "most_confident"
                    if (side !in setOf("left", "right", "most_confident")) fail("unsupported angle side: $side")
                }
                "angle_roles" -> {
                    val roles = signal.landmarks.roles ?: fail("landmarks.roles required for angle_roles")
                    for (key in listOf("vertex", "a", "b")) {
                        val r = roles[key] ?: fail("landmarks.roles.$key is required")
                        if (r.pair.size !in 1..2) fail("landmarks.roles.$key.pair must have 1 or 2 names")
                    }
                }
                else -> fail("unsupported landmarks.mode for angle: ${signal.landmarks.mode}")
            }
            else -> fail("unsupported primary.kind: ${signal.primary.kind}")
        }
        if (events.hang != null && events.hang.pair.size != 2) fail("events.hang.pair must have 2 names")
        val gate = events.trim?.workingGate
        if (gate?.minDeg == null && gate?.metric != null && gate.metric != "concentric.delta_y_up_px") {
            fail("working gate ${gate.metric} needs min_deg")
        }
        return this
    }

    fun axis(): Signals.Axis = when (signal.primary.axis) {
        "y_up" -> Signals.Axis.Y_UP
        "y" -> Signals.Axis.Y
        "x" -> Signals.Axis.X
        else -> fail("unsupported primary.axis: ${signal.primary.axis}")
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): Recipe = json.decodeFromString(serializer(), text).validate()

        /** A recipe bundled with motcap (`recipes/<id>.json` on the classpath). */
        fun builtin(id: String): Recipe {
            val stream = Recipe::class.java.getResourceAsStream("/recipes/$id.json")
                ?: throw AnalysisError("no built-in recipe: $id")
            return stream.bufferedReader().use { parse(it.readText()) }
        }

        val BUILTIN_IDS = listOf("pull_up", "push_up", "ring_circles")

        /** Events strategy of the desktop ring circles recipe: one period per circle. */
        const val RING_PERIOD = "ring_period"

        private fun fail(msg: String): Nothing = throw AnalysisError(msg)
    }

    private fun fail(msg: String): Nothing = throw AnalysisError(msg)
}

@Serializable
data class PoseSpec(
    val detector: String? = null,
    @SerialName("sample_fps") val sampleFps: Double? = null,
)

@Serializable
data class SignalSpec(
    val landmarks: LandmarksSpec,
    val primary: PrimarySpec,
    @SerialName("lpf_hz") val lpfHz: Double = 1.5,
)

@Serializable
data class LandmarksSpec(
    val mode: String = "single_pair",
    val pair: List<String>? = null,
    /** pair_separation: the pair whose separation is the unit (shoulders). */
    @SerialName("scale_pair") val scalePair: List<String>? = null,
    @SerialName("most_confident") val mostConfident: Boolean = true,
    val joint: String? = null,
    val side: String? = null,
    val roles: Map<String, RoleSpec>? = null,
)

@Serializable
data class RoleSpec(
    val pair: List<String>,
    @SerialName("most_confident") val mostConfident: Boolean = true,
)

@Serializable
data class PrimarySpec(
    val kind: String,
    val axis: String? = null,
    val joint: String? = null,
    val side: String? = null,
)

@Serializable
data class EventsSpec(
    val strategy: String,
    val params: EventParamsSpec,
    @SerialName("motion_start") val motionStart: MotionStartSpec? = null,
    val trim: TrimSpec? = null,
    /** motcap only (the desktop ignores it): count reps only while hanging from the bar. */
    val hang: HangSpec? = null,
)

/** See [HangParams]. */
@Serializable
data class HangSpec(
    val pair: List<String> = listOf("left_wrist", "right_wrist"),
    @SerialName("tol_frac_torso") val tolFracTorso: Double = 0.25,
    @SerialName("min_hang_s") val minHangS: Double = 1.5,
    @SerialName("max_gap_s") val maxGapS: Double = 0.4,
    @SerialName("min_reach_frac_torso") val minReachFracTorso: Double = 0.4,
    @SerialName("min_frac_reach") val minFracReach: Double = 0.6,
)

@Serializable
data class EventParamsSpec(
    @SerialName("min_prominence_px") val minProminencePx: Double = 25.0,
    @SerialName("min_rep_s") val minRepS: Double = 0.8,
    @SerialName("min_ascent_s") val minAscentS: Double = 0.5,
    @SerialName("min_descent_s") val minDescentS: Double = 0.35,
    /** ring_period: low-pass for the separation series before periods are found. */
    @SerialName("separation_lpf_hz") val separationLpfHz: Double? = null,
)

@Serializable
data class MotionStartSpec(
    val enabled: Boolean = true,
    @SerialName("vel_frac") val velFrac: Double = 0.18,
    @SerialName("hold_s") val holdS: Double = 0.12,
)

@Serializable
data class TrimSpec(@SerialName("working_gate") val workingGate: WorkingGateSpec? = null)

@Serializable
data class WorkingGateSpec(
    val metric: String? = null,
    @SerialName("min_deg") val minDeg: Double? = null,
    @SerialName("min_frac_torso") val minFracTorso: Double? = null,
    @SerialName("fallback_px") val fallbackPx: Double? = null,
    /** ring_period: minimum separation change of a circle, in shoulder widths. */
    @SerialName("min_sw") val minSw: Double? = null,
)
