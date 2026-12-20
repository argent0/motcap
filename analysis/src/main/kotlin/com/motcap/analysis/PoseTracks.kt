package com.motcap.analysis

/** Image-plane path of one landmark; NaN where the pose model did not report it. */
class Track(val x: DoubleArray, val y: DoubleArray) {
    init { require(x.size == y.size) { "x and y lengths differ" } }
    val size: Int get() = x.size
    fun isFinite(i: Int) = x[i].isFinite() && y[i].isFinite()

    companion object {
        fun empty(n: Int) = Track(DoubleArray(n) { Double.NaN }, DoubleArray(n) { Double.NaN })
    }
}

/**
 * Pose output for one clip: per-frame times and a track per landmark, keyed by the
 * canonical COCO-style names the recipes use (`left_shoulder`, `right_elbow`, …).
 */
class PoseTracks(val t: DoubleArray, val fps: Double, val landmarks: Map<String, Track>) {
    init {
        require(fps > 0) { "fps must be positive" }
        for ((name, tr) in landmarks) require(tr.size == t.size) { "track $name has ${tr.size} samples, t has ${t.size}" }
    }

    operator fun get(name: String): Track =
        landmarks[name] ?: throw AnalysisError("no track for landmark: $name")
}

class AnalysisError(message: String) : IllegalArgumentException(message)
