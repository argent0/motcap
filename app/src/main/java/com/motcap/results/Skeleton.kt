package com.motcap.results

import com.motcap.analysis.PoseFile
import com.motcap.analysis.PoseFrame

/** Bones drawn on the video, as BlazePose landmark names. */
object Skeleton {
    enum class Part { LEFT, RIGHT, CENTRE }

    class Bone(val a: Int, val b: Int, val part: Part)

    private fun i(name: String) = PoseFile.BLAZEPOSE_33.indexOf(name).also { require(it >= 0) { name } }

    val BONES: List<Bone> = buildList {
        add(Bone(i("left_shoulder"), i("right_shoulder"), Part.CENTRE))
        add(Bone(i("left_hip"), i("right_hip"), Part.CENTRE))
        for ((side, part) in listOf("left" to Part.LEFT, "right" to Part.RIGHT)) {
            for ((a, b) in listOf(
                "shoulder" to "elbow", "elbow" to "wrist", "shoulder" to "hip", "hip" to "knee",
                "knee" to "ankle", "ankle" to "heel", "heel" to "foot_index", "ankle" to "foot_index",
            )) add(Bone(i("${side}_$a"), i("${side}_$b"), part))
        }
    }

    /** Points drawn as dots (body joints, not the face/hand detail). */
    val JOINTS: List<Int> = listOf("nose") .plus(
        listOf("shoulder", "elbow", "wrist", "hip", "knee", "ankle", "heel", "foot_index")
            .flatMap { listOf("left_$it", "right_$it") }
    ).map(::i)

    /** Below this visibility a point is not drawn. */
    const val MIN_VISIBILITY = 0.5f

    /**
     * The pose frame to show at video time [tSeconds]: the nearest one, if it is within
     * [maxGapS] (so the skeleton disappears where pose was not run or not found).
     */
    fun frameAt(frames: List<PoseFrame>, tSeconds: Double, maxGapS: Double): PoseFrame? {
        if (frames.isEmpty()) return null
        var lo = 0; var hi = frames.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (frames[mid].t < tSeconds) lo = mid + 1 else hi = mid
        }
        val best = listOfNotNull(frames.getOrNull(lo - 1), frames[lo]).minBy { kotlin.math.abs(it.t - tSeconds) }
        return if (kotlin.math.abs(best.t - tSeconds) <= maxGapS) best else null
    }
}
