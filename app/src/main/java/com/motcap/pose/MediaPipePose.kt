package com.motcap.pose

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult

/** Which bundled MediaPipe model to run (both ship in the APK's assets). */
enum class PoseModel(val asset: String) {
    HEAVY("pose_landmarker_heavy.task"),
    FULL("pose_landmarker_full.task"),
}

/**
 * MediaPipe Pose Landmarker in VIDEO mode (tracks one person across frames). Tries the GPU
 * delegate first and falls back to the CPU.
 */
class MediaPipePose(context: Context, val model: PoseModel = PoseModel.HEAVY) : AutoCloseable {
    val delegate: String
    private val landmarker: PoseLandmarker
    private var lastMs = -1L

    init {
        var made: Pair<PoseLandmarker, String>? = null
        for (d in listOf(Delegate.GPU, Delegate.CPU)) {
            try {
                made = create(context, d) to d.name.lowercase()
                break
            } catch (e: Exception) {
                Log.w(TAG, "pose landmarker on ${d.name} failed: ${e.message}")
            }
        }
        val (l, d) = made ?: throw IllegalStateException("MediaPipe pose landmarker could not start")
        landmarker = l
        delegate = d
    }

    private fun create(context: Context, d: Delegate): PoseLandmarker {
        val base = BaseOptions.builder().setModelAssetPath(model.asset).setDelegate(d).build()
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(1)
            .setMinPoseDetectionConfidence(0.5f)
            .setMinPosePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        return PoseLandmarker.createFromOptions(context, options)
    }

    /** Run on one upright frame; [tSeconds] must increase from call to call. */
    fun detect(bitmap: Bitmap, tSeconds: Double): PoseLandmarkerResult {
        var ms = Math.round(tSeconds * 1000)
        if (ms <= lastMs) ms = lastMs + 1 // VIDEO mode needs strictly increasing timestamps
        lastMs = ms
        return landmarker.detectForVideo(BitmapImageBuilder(bitmap).build(), ms)
    }

    override fun close() = landmarker.close()

    private companion object {
        const val TAG = "MediaPipePose"
    }
}
