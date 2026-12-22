package com.motcap.results

import com.motcap.analysis.ClipAnalysis
import com.motcap.analysis.ClipResult
import com.motcap.analysis.PikePushUp
import com.motcap.analysis.PoseFile
import com.motcap.analysis.RingLegRaise
import com.motcap.analysis.TangoWalk
import com.motcap.capture.CameraView
import com.motcap.capture.CaptureNaming
import com.motcap.capture.Drill
import com.motcap.capture.Gravity
import com.motcap.capture.GravityReading
import com.motcap.capture.Lens
import com.motcap.capture.Sidecar
import java.io.File

/** One recorded video and the files beside it. */
class Clip(val video: File) {
    val stem: String get() = video.nameWithoutExtension
    val sidecarFile: File get() = CaptureNaming.sidecarFor(video)
    val poseFile: File get() = File(video.parentFile, "$stem.pose.json")
    val resultsFile: File get() = File(video.parentFile, "$stem.results.json")

    val sidecar: Sidecar? by lazy { runCatching { Sidecar.fromJson(sidecarFile.readText()) }.getOrNull() }
}

/** Finds clips on disk and loads (or computes) their results. All calls do file I/O. */
object ClipStore {
    /** Every recorded video under `<root>/sessions`, newest first. */
    fun list(root: File): List<Clip> =
        File(root, "sessions").walkTopDown()
            .filter { it.isFile && it.extension == "mp4" }
            .sortedByDescending { it.nameWithoutExtension }
            .map(::Clip)
            .toList()

    fun drillId(drill: Drill?): String = when (drill) {
        Drill.PULL_UP -> "pull_up"
        Drill.PUSH_UP -> "push_up"
        Drill.RING_CIRCLES -> "ring_circles"
        Drill.PIKE_PUSH_UP -> PikePushUp.ID
        Drill.RING_LEG_RAISE -> RingLegRaise.ID
        Drill.NEW_EXERCISE -> ClipAnalysis.NEW_EXERCISE
        Drill.RECIPE -> ClipAnalysis.RECIPE_DRILL
        Drill.NONE -> ClipAnalysis.NO_ANALYSIS
        Drill.TANGO_WALK, null -> "tango_walk"
    }

    /** Picker label of the clip's drill: the recipe name for recipe drills. */
    fun drillLabel(sc: com.motcap.capture.Sidecar?): String? = when {
        sc == null -> null
        sc.drill == Drill.RECIPE -> sc.recipe?.let { id -> RecipeStore.load(id)?.name ?: id } ?: sc.drill.label
        else -> sc.drill.label
    }

    fun viewId(view: CameraView?): String = when (view) {
        CameraView.SIDE -> "side"
        CameraView.TOWARD, null -> "toward"
        CameraView.BACK -> "back"
    }

    /** Gravity-down in camera axes from the sidecar's mean gravity reading; null without samples. */
    fun cameraDown(sidecar: Sidecar?): DoubleArray? {
        val samples = sidecar?.gravity?.samples?.takeIf { it.isNotEmpty() } ?: return null
        val g = Gravity.mean(samples.map { GravityReading(it.x, it.y, it.z) })
        if (g.norm < 1e-3) return null
        return TangoWalk.cameraDownFromGravity(g.x.toDouble(), g.y.toDouble(), g.z.toDouble(), sidecar.lens == Lens.FRONT)
    }

    /**
     * Change what a clip is analysed as (a wrong label, or a capture-only clip analysed later):
     * rewrites its sidecar, keeping the drill it was recorded as in `drill_recorded`, and drops
     * the old results. Returns true when the pose is already there (results can be recomputed
     * now), false when the pose job still has to run.
     */
    fun changeExercise(clip: Clip, drill: Drill, view: CameraView, recipe: com.motcap.analysis.FormRecipe?): Boolean {
        val sc = clip.sidecar ?: error("no sidecar for ${clip.stem}")
        val changed = sc.copy(
            drill = drill, cameraView = view,
            recipe = recipe?.id, recipeRev = recipe?.rev,
            drillRecorded = sc.drillRecorded ?: sc.drill,
        )
        val tmp = File(clip.sidecarFile.parentFile, clip.sidecarFile.name + ".tmp")
        tmp.writeText(changed.toJson())
        if (!tmp.renameTo(clip.sidecarFile)) error("could not write ${clip.sidecarFile.name}")
        clip.resultsFile.delete()
        com.motcap.diag.FieldLog.i("results", "${clip.stem}: exercise ${sc.drill} → $drill${recipe?.let { " (${it.id})" } ?: ""}, view $view")
        return clip.poseFile.exists()
    }

    fun loadPose(clip: Clip): PoseFile? =
        if (clip.poseFile.exists()) runCatching { PoseFile.fromJson(clip.poseFile.readText()) }.getOrNull() else null

    /**
     * Results for [clip]: read `<stem>.results.json`, or compute it from the pose file and save
     * it (clips analysed before results existed, or by an older results schema). Null when
     * there is no pose yet.
     */
    fun results(clip: Clip, pose: PoseFile? = null): ClipResult? {
        if (clip.resultsFile.exists()) {
            runCatching { ClipResult.fromJson(clip.resultsFile.readText()) }.getOrNull()
                ?.takeIf { it.schema == ClipResult.SCHEMA }?.let { return it }
        }
        val p = pose ?: loadPose(clip) ?: return null
        return compute(clip, p)
    }

    /** Run the analysis and write `<stem>.results.json` (atomically). */
    fun compute(clip: Clip, pose: PoseFile): ClipResult {
        val sc = clip.sidecar
        val recipe = if (sc?.drill == Drill.RECIPE) sc.recipe?.let { RecipeStore.load(it) } else null
        val res = ClipAnalysis.analyze(pose, drillId(sc?.drill), viewId(sc?.cameraView), cameraDown(sc), recipe, sc?.recipe)
        val tmp = File(clip.resultsFile.parentFile, clip.resultsFile.name + ".tmp")
        tmp.writeText(res.toJson())
        tmp.renameTo(clip.resultsFile)
        return res
    }
}
