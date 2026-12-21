package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Pose for one clip, written as `<stem>.pose.json` beside the video.
 *
 * Image coordinates are pixels in the **upright** full-resolution frame (rotation already
 * applied), so recipe thresholds in px mean the same as on the desktop's 1080×1920 footage.
 */
@Serializable
data class PoseFile(
    val schema: String = SCHEMA,
    /** e.g. `mediapipe/pose_landmarker_heavy`. */
    val model: String,
    /** `gpu` or `cpu`. */
    val delegate: String,
    /** Upright frame size in px. */
    val width: Int,
    val height: Int,
    /** Rotation applied to the stored frames to make them upright. */
    @SerialName("rotation_degrees") val rotationDegrees: Int,
    @SerialName("sample_fps") val sampleFps: Double,
    @SerialName("landmark_names") val landmarkNames: List<String>,
    val frames: List<PoseFrame>,
    val timing: PoseTiming? = null,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    /**
     * Tracks for the analysis recipes. A landmark is NaN in frames without a pose, or when its
     * visibility is below [minVisibility] (0 keeps every reported point, like the desktop).
     */
    fun toTracks(minVisibility: Float = 0f): PoseTracks {
        val n = frames.size
        val k = landmarkNames.size
        val xs = Array(k) { DoubleArray(n) { Double.NaN } }
        val ys = Array(k) { DoubleArray(n) { Double.NaN } }
        for ((i, f) in frames.withIndex()) {
            val xy = f.xy ?: continue
            require(xy.size == 3 * k) { "frame $i has ${xy.size} values, want ${3 * k}" }
            for (j in 0 until k) {
                if (xy[3 * j + 2] < minVisibility) continue
                xs[j][i] = xy[3 * j].toDouble()
                ys[j][i] = xy[3 * j + 1].toDouble()
            }
        }
        val t = DoubleArray(n) { frames[it].t }
        val fps = if (n >= 2 && t.last() > t.first()) (n - 1) / (t.last() - t.first()) else sampleFps
        return PoseTracks(t, fps, landmarkNames.indices.associate { landmarkNames[it] to Track(xs[it], ys[it]) })
    }

    companion object {
        const val SCHEMA = "motcap.pose.v1"
        private val json = Json { encodeDefaults = true; explicitNulls = false }
        fun fromJson(text: String): PoseFile = json.decodeFromString(serializer(), text)

        /**
         * MediaPipe Pose Landmarker's 33 points, in model order. The shared body points use the
         * same names as the desktop's COCO-17 skeleton, so recipes work unchanged.
         */
        val BLAZEPOSE_33 = listOf(
            "nose", "left_eye_inner", "left_eye", "left_eye_outer", "right_eye_inner", "right_eye",
            "right_eye_outer", "left_ear", "right_ear", "mouth_left", "mouth_right",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow", "left_wrist", "right_wrist",
            "left_pinky", "right_pinky", "left_index", "right_index", "left_thumb", "right_thumb",
            "left_hip", "right_hip", "left_knee", "right_knee", "left_ankle", "right_ankle",
            "left_heel", "right_heel", "left_foot_index", "right_foot_index",
        )
    }
}

@Serializable
data class PoseFrame(
    /** Seconds from the start of the video (presentation time). */
    val t: Double,
    /** Flattened `x, y, visibility` per landmark in px; absent when no pose was found. */
    val xy: List<Float>? = null,
    /** Flattened `x, y, z` per landmark in metres, hip-centred (MediaPipe world landmarks). */
    val world: List<Float>? = null,
)

@Serializable
data class PoseTiming(
    @SerialName("video_s") val videoS: Double,
    @SerialName("frames_decoded") val framesDecoded: Int,
    @SerialName("frames_posed") val framesPosed: Int,
    @SerialName("frames_with_pose") val framesWithPose: Int,
    @SerialName("decode_convert_s") val decodeConvertS: Double,
    @SerialName("inference_s") val inferenceS: Double,
    @SerialName("total_s") val totalS: Double,
    /** Model load (GPU set-up), included in [totalS]. */
    @SerialName("init_s") val initS: Double? = null,
    /** YUV → RGB bitmap only, included in [decodeConvertS]. */
    @SerialName("convert_s") val convertS: Double? = null,
) {
    /** Wall time over video time; the milestone target is below 2. */
    val realtimeFactor: Double get() = if (videoS > 0) totalS / videoS else Double.NaN
}
