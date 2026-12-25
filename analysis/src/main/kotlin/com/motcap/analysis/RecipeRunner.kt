package com.motcap.analysis

/** Result of running a rep recipe on one clip. */
class RepAnalysis(
    /** e.g. `left_shoulder:y_up` or `angle:elbow:right`, as the desktop labels it. */
    val label: String,
    /** `left` / `right` limb the primary came from. */
    val side: String,
    val t: DoubleArray,
    /** The primary series as measured (not low-passed); `periods.signal` is what reps were found on. */
    val primary: DoubleArray,
    /** Torso length used for the px gate; null when not used (parity mode, or no hips). */
    val torsoPx: Double?,
    val periods: Periods,
    /** Time spent hanging from the bar; null when the recipe does not ask or the hands are not tracked. */
    val hangs: List<Hang>? = null,
)

/** Pose tracks → primary signal → reps, following the desktop `recipe_analysis` stem run. */
object RecipeRunner {
    enum class Mode {
        /**
         * What the app uses: the primary is low-passed at the recipe's `lpf_hz` before reps
         * are found, and the px gate is `min_frac_torso` × torso length (falling back to
         * `fallback_px` only when shoulders or hips are missing). A recipe with a `hang` block
         * counts reps only while the hands hold the bar, gated on the way up to it ([BarHang]).
         */
        MOTCAP,

        /** Exactly the desktop run: raw primary, px gate fixed at `fallback_px`. For parity tests. */
        DESKTOP_PARITY,
    }

    fun run(recipe: Recipe, tracks: PoseTracks, mode: Mode = Mode.MOTCAP): RepAnalysis {
        val sig = recipe.signal
        val lpfHz = sig.lpfHz
        val label: String
        val side: String
        val primary: DoubleArray
        val landmarkY: DoubleArray
        when (sig.primary.kind) {
            "angle" -> {
                val lm = sig.landmarks
                val ang = if (lm.mode == "angle_roles") {
                    Signals.rolesAngle(tracks, lm.roles!!, lpfHz)
                } else {
                    Signals.jointChainAngle(
                        tracks,
                        joint = lm.joint ?: sig.primary.joint ?: "elbow",
                        side = lm.side ?: sig.primary.side ?: "most_confident",
                        lpfHz = lpfHz,
                    )
                }
                primary = ang.degrees
                label = "angle:${ang.joint}:${ang.side}"
                side = ang.side
                landmarkY = ang.vertex.y
            }
            else -> {
                val (first, second) = sig.landmarks.pair!!
                val pick = Signals.pickOfPair(tracks, first, second, sig.landmarks.mostConfident, lpfHz)
                val axis = recipe.axis()
                primary = Signals.primaryFromTrack(pick.track, axis)
                label = "${pick.landmark}:${sig.primary.axis}"
                side = pick.side
                landmarkY = pick.track.y
            }
        }
        val t = if (tracks.t.size == primary.size) tracks.t else DoubleArray(primary.size) { it / tracks.fps }
        val motcap = mode == Mode.MOTCAP
        val params = recipe.extremaParams().copy(smoothPrimary = motcap)
        val torso = if (motcap) Body.torsoPx(tracks) else null
        val hang = if (motcap) recipe.hangParams() else null
        val hangs = hang?.let { BarHang.find(tracks, torso, it) }
        val periods = ExtremaCycle.periods(
            primary, t, tracks.fps, params, landmarkY, torsoPx = torso,
            hangs = hangs, minFracReach = hang?.minFracReach ?: 0.6,
        )
        return RepAnalysis(label, side, t, primary, torso, periods, hangs)
    }
}
