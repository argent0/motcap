package com.motcap.results

import com.motcap.analysis.ClipAnalysis
import com.motcap.analysis.ClipResult
import com.motcap.analysis.PoseFile
import com.motcap.capture.CaptureNaming
import com.motcap.capture.Drill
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
        Drill.TANGO_WALK, null -> "tango_walk"
    }

    fun loadPose(clip: Clip): PoseFile? =
        if (clip.poseFile.exists()) runCatching { PoseFile.fromJson(clip.poseFile.readText()) }.getOrNull() else null

    /**
     * Results for [clip]: read `<stem>.results.json`, or compute it from the pose file and save
     * it (clips analysed before results existed). Null when there is no pose yet.
     */
    fun results(clip: Clip, pose: PoseFile? = null): ClipResult? {
        if (clip.resultsFile.exists()) {
            runCatching { return ClipResult.fromJson(clip.resultsFile.readText()) }
        }
        val p = pose ?: loadPose(clip) ?: return null
        return compute(clip, p)
    }

    /** Run the analysis and write `<stem>.results.json` (atomically). */
    fun compute(clip: Clip, pose: PoseFile): ClipResult {
        val res = ClipAnalysis.analyze(pose, drillId(clip.sidecar?.drill))
        val tmp = File(clip.resultsFile.parentFile, clip.resultsFile.name + ".tmp")
        tmp.writeText(res.toJson())
        tmp.renameTo(clip.resultsFile)
        return res
    }
}
