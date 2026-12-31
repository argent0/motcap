package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the results screen shows for one clip, written as `<stem>.results.json` beside it.
 * Reps come from the drill's recipe (pull-up, push-up), circles from the ring circles recipe;
 * every clip gets elbow angles.
 */
@Serializable
data class ClipResult(
    val schema: String = SCHEMA,
    /** Drill id from the sidecar: `pull_up`, `push_up`, `tango_walk`, `ring_circles`. */
    val drill: String,
    /** Recipe used for reps; null when the drill has none yet (tango: milestone 5). */
    val recipe: String? = null,
    /** e.g. `left_shoulder:y_up` or `angle:elbow:right`. */
    @SerialName("primary_label") val primaryLabel: String? = null,
    @SerialName("torso_px") val torsoPx: Double? = null,
    @SerialName("n_working") val nWorking: Int = 0,
    @SerialName("n_prep") val nPrep: Int = 0,
    @SerialName("n_ignored") val nIgnored: Int = 0,
    @SerialName("set_t0") val setT0: Double? = null,
    @SerialName("set_t1") val setT1: Double? = null,
    /** The set is free of the mount and the dismount, so playback keeps to it ([playWindow]). */
    @SerialName("play_set") val playSet: Boolean = false,
    val reps: List<RepCard> = emptyList(),
    /** Elbow angle of the arm tracked best (the arm reps are measured on for push-ups). */
    val elbow: AngleSeries? = null,
    /** Tango walk metrics (hip FE, jerk, posture, steps); null for other drills. */
    val walk: WalkMetrics? = null,
    /** Ring circles (periods, wrist MAJ, shoulder-jerk hull); null for other drills. [nWorking] is the circle count. */
    val ring: RingMetrics? = null,
    /**
     * Form checks per rep (pull-ups, pike push-ups, ring leg raises, form recipes); null for other drills.
     * [nWorking] is the rep count, except for pull-ups: there it leaves half reps out, and the checks do not.
     */
    val form: FormMetrics? = null,
    /** Path of the body against a straight line, per part of a rep ([BodyPath]); null when none was found. */
    val path: ClipPath? = null,
    /** Why something is missing (no recipe, too little pose, an analysis error). */
    val note: String? = null,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    /** What playback runs over and repeats; null plays the whole clip. The video file is never cut. */
    val playWindow: PlayWindow? get() {
        val a = setT0; val b = setT1
        return if (playSet && a != null && b != null && b > a) PlayWindow(a, b) else null
    }

    /**
     * Draw a bent elbow at the top of the chart, so the line rises when the body does: in a
     * pull-up the elbow is most bent at the top, in a push-up at the bottom.
     */
    val elbowBentUp: Boolean get() = recipe == "pull_up"

    /**
     * Degrees the elbow chart spans: the angles inside the set with a little room, so the mount
     * and the dismount do not set the scale; 0–180 when there is no set.
     */
    fun elbowScale(): ClosedFloatingPointRange<Double> {
        val w = playWindow; val e = elbow
        val inSet = if (w == null || e == null) emptyList()
            else e.t.indices.filter { e.t[it] in w.start..w.end }.mapNotNull { e.deg[it] }
        if (inSet.isEmpty()) return 0.0..180.0
        val room = maxOf(3.0, 0.05 * (inSet.max() - inSet.min()))
        return (inSet.min() - room)..(inSet.max() + room)
    }

    companion object {
        /** v6 adds form checks for pull-ups and leaves the hang out of their reps; older files are recomputed. */
        const val SCHEMA = "motcap.results.v6"
        private val json = Json { encodeDefaults = true; explicitNulls = false; ignoreUnknownKeys = true }
        fun fromJson(text: String): ClipResult = json.decodeFromString(serializer(), text)
    }
}

/** The set, in seconds of the video. */
data class PlayWindow(val start: Double, val end: Double) {
    /**
     * True when playback has just run past the end of the set and should go back to [start].
     * [before] and [now] are positions with no seek in between (NaN after one), so a jump to the
     * part after the set plays on.
     */
    fun reachedEnd(before: Double, now: Double): Boolean = before < end && now >= end
}

@Serializable
data class RepCard(
    val rep: Int,
    /** `working`, `prep` or `ignored`. */
    val role: String,
    val t0: Double,
    @SerialName("t_peak") val tPeak: Double,
    val t1: Double,
    /** Up / push phase length. */
    @SerialName("concentric_s") val concentricS: Double,
    @SerialName("eccentric_s") val eccentricS: Double,
    /** Range on the primary signal during the concentric (px for pull-ups, degrees for push-ups). */
    @SerialName("delta_primary") val deltaPrimary: Double,
    /** Elbow angle range over the rep. */
    @SerialName("elbow_min_deg") val elbowMinDeg: Double? = null,
    @SerialName("elbow_max_deg") val elbowMaxDeg: Double? = null,
)

@Serializable
data class AngleSeries(
    val joint: String,
    val side: String,
    val t: List<Double>,
    /** Degrees, null where the arm was not tracked. */
    val deg: List<Double?>,
)

object ClipAnalysis {
    /** Recipe per drill; drills not listed get pose and elbow angles only. */
    val RECIPE_FOR_DRILL = mapOf("pull_up" to "pull_up", "push_up" to "push_up", "ring_circles" to "ring_circles")

    /** Drills whose clips get [ClipResult.path], when the body goes up and down over a still hand. */
    val PATH_DRILLS = setOf("pull_up", NEW_EXERCISE)

    const val WALK_DRILL = "tango_walk"

    /** Form-first drills: analysed in code, results in [ClipResult.form]. */
    val FORM_DRILLS = setOf(PikePushUp.ID, RingLegRaise.ID)

    /** Judged by a form recipe ([FormEngine]); the recipe comes with the call. */
    const val RECIPE_DRILL = "recipe"

    /** Not analysed on the phone: sent to the receiver's inbox for a first look. */
    const val NEW_EXERCISE = "new_exercise"

    /** Capture-only clips: recorded without analysis. */
    const val NO_ANALYSIS = "none"

    /**
     * @param view the sidecar's camera view (`side`, `toward`, `back`); used by tango walks.
     * @param cameraDown gravity-down in camera axes from the sidecar ([TangoWalk.cameraDownFromGravity]).
     */
    fun analyze(
        pose: PoseFile, drill: String, view: String = "toward", cameraDown: DoubleArray? = null,
        /** With [RECIPE_DRILL]: the recipe, or null when the phone no longer has it ([recipeId] names it). */
        formRecipe: FormRecipe? = null, recipeId: String? = null,
    ): ClipResult {
        val res = measure(pose, drill, view, cameraDown, formRecipe, recipeId)
        return if (drill in PATH_DRILLS) res.copy(path = runCatching { BodyPath.analyze(pose) }.getOrNull()) else res
    }

    private fun measure(
        pose: PoseFile, drill: String, view: String, cameraDown: DoubleArray?, formRecipe: FormRecipe?, recipeId: String?,
    ): ClipResult {
        val tracks = pose.toTracks()
        val withPose = pose.frames.count { it.xy != null }
        if (withPose < 5) return ClipResult(drill = drill, note = "Pose found in only $withPose frames")
        val elbowSig = runCatching { Signals.jointChainAngle(tracks, "elbow", "most_confident", 1.5) }.getOrNull()
        val elbow = elbowSig?.let { s ->
            AngleSeries(s.joint, s.side, tracks.t.map { r(it, 3) }, s.degrees.map { if (it.isFinite()) r(it, 1) else null })
        }
        if (drill == WALK_DRILL) {
            return try {
                ClipResult(drill = drill, elbow = elbow, walk = TangoWalk.analyze(pose, view, cameraDown))
            } catch (e: Exception) {
                ClipResult(drill = drill, elbow = elbow, note = "Walk analysis failed: ${e.message}")
            }
        }
        if (drill == NO_ANALYSIS) return ClipResult(drill = drill, elbow = elbow, note = "Captured without analysis")
        if (drill == NEW_EXERCISE) {
            return ClipResult(drill = drill, elbow = elbow, note = "New exercise: no form check yet. Send it for a first look when you're ready")
        }
        if (drill == RECIPE_DRILL) {
            if (formRecipe == null) return ClipResult(drill = drill, recipe = recipeId, elbow = elbow,
                note = "Form recipe ${recipeId ?: "(none)"} is not on this phone")
            return try {
                val form = FormEngine.analyze(pose, formRecipe, cameraDown)
                ClipResult(
                    drill = drill, recipe = formRecipe.id, primaryLabel = form.series.label,
                    torsoPx = Body.torsoPx(tracks)?.let { r(it, 1) },
                    nWorking = form.reps.size, setT0 = form.reps.firstOrNull()?.t0, setT1 = form.reps.lastOrNull()?.t1,
                    elbow = elbow, form = form,
                )
            } catch (e: Exception) {
                ClipResult(drill = drill, recipe = formRecipe.id, elbow = elbow, note = "Form recipe failed: ${e.message}")
            }
        }
        if (drill in FORM_DRILLS) {
            return try {
                val form = when (drill) {
                    PikePushUp.ID -> PikePushUp.analyze(pose, cameraDown)
                    else -> RingLegRaise.analyze(pose, cameraDown)
                }
                ClipResult(
                    drill = drill, primaryLabel = form.series.label, torsoPx = Body.torsoPx(tracks)?.let { r(it, 1) },
                    nWorking = form.reps.size, setT0 = form.reps.firstOrNull()?.t0, setT1 = form.reps.lastOrNull()?.t1,
                    elbow = elbow, form = form,
                )
            } catch (e: Exception) {
                ClipResult(drill = drill, elbow = elbow, note = "Form analysis failed: ${e.message}")
            }
        }
        val recipeId = RECIPE_FOR_DRILL[drill]
            ?: return ClipResult(drill = drill, elbow = elbow, note = "No analysis for drill $drill")
        val recipe = try {
            Recipe.builtin(recipeId)
        } catch (e: Exception) {
            return ClipResult(drill = drill, recipe = recipeId, elbow = elbow, note = "Recipe failed to load: ${e.message}")
        }
        if (recipe.isRingPeriod) {
            val ring = try {
                RingCircles.analyze(pose, recipe)
            } catch (e: Exception) {
                return ClipResult(drill = drill, recipe = recipeId, elbow = elbow, note = "Ring circles analysis failed: ${e.message}")
            }
            return ClipResult(
                drill = drill, recipe = recipeId, primaryLabel = "wrist separation / shoulder width",
                torsoPx = ring.torsoPx?.let { r(it, 1) },
                nWorking = ring.nCircles, setT0 = ring.setT0, setT1 = ring.setT1,
                elbow = elbow, ring = ring,
            )
        }
        val rep = try {
            val both = RecipeRunner.run(recipe, tracks)
            // From the side the far hand is hidden and its guessed place jumps about, which looks like
            // letting go of the bar and loses reps. When the hand the camera sees finds more, go by that one.
            if (both.hangs == null) both
            else RecipeRunner.run(recipe, seenHandOnly(pose, tracks)).takeIf { it.periods.nWorking > both.periods.nWorking } ?: both
        } catch (e: Exception) {
            return ClipResult(drill = drill, recipe = recipeId, elbow = elbow, note = "Rep analysis failed: ${e.message}")
        }
        val tr = rep.periods.trim
        val cards = rep.periods.reps.map { p ->
            val (lo, hi) = elbowSig?.let { rangeOf(it.degrees, p.i0, p.i1) } ?: (null to null)
            RepCard(
                rep = p.rep,
                role = p.role.name.lowercase(),
                t0 = r(p.t0, 3), tPeak = r(p.tPeak, 3), t1 = r(p.t1, 3),
                concentricS = r(p.concentric.t1 - p.concentric.t0, 2),
                eccentricS = r(p.eccentric.t1 - p.eccentric.t0, 2),
                deltaPrimary = r(p.concentric.deltaPrimary, 1),
                elbowMinDeg = lo?.let { r(it, 1) }, elbowMaxDeg = hi?.let { r(it, 1) },
            )
        }
        return ClipResult(
            drill = drill, recipe = recipeId, primaryLabel = rep.label,
            torsoPx = rep.torsoPx?.let { r(it, 1) },
            nWorking = tr.nWorking, nPrep = tr.nPrep, nIgnored = tr.nIgnored,
            setT0 = tr.setT0?.let { r(it, 3) }, setT1 = tr.setT1?.let { r(it, 3) },
            playSet = rep.hangs != null && tr.nWorking > 0,
            reps = cards, elbow = elbow,
            form = if (recipeId == "pull_up" && elbowSig != null && rep.periods.reps.isNotEmpty()) PullUpForm.analyze(pose, rep, elbowSig) else null,
            note = if (rep.hangs?.isEmpty() == true) "No hang from a bar found, so no pull-ups were counted" else null,
        )
    }

    /** The better-seen wrist standing in for both. */
    private fun seenHandOnly(pose: PoseFile, tracks: PoseTracks): PoseTracks {
        val wrists = listOf("left_wrist", "right_wrist")
        val seen = wrists.maxBy { w ->
            val j = pose.landmarkNames.indexOf(w)
            Num.median(pose.frames.mapNotNull { it.xy?.get(3 * j + 2)?.toDouble() }.toDoubleArray())
        }
        return PoseTracks(tracks.t, tracks.fps, tracks.landmarks + wrists.associateWith { tracks[seen] })
    }

    private fun rangeOf(x: DoubleArray, i0: Int, i1: Int): Pair<Double?, Double?> {
        var lo = Double.POSITIVE_INFINITY; var hi = Double.NEGATIVE_INFINITY
        for (i in maxOf(0, i0)..minOf(x.size - 1, i1)) if (x[i].isFinite()) { lo = minOf(lo, x[i]); hi = maxOf(hi, x[i]) }
        return if (lo.isFinite()) lo to hi else null to null
    }

    private fun r(v: Double, n: Int): Double {
        val f = Math.pow(10.0, n.toDouble())
        return Math.round(v * f) / f
    }
}
