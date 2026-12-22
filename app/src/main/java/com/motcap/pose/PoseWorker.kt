package com.motcap.pose

import com.motcap.diag.FieldLog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.motcap.analysis.PoseFile
import com.motcap.analysis.PoseFrame
import com.motcap.analysis.PoseTiming
import com.motcap.analysis.Recipe
import com.motcap.capture.Drill
import com.motcap.capture.Sidecar
import com.motcap.results.Clip
import com.motcap.results.ClipStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Background job run after a recording stops: decode the clip, run MediaPipe pose on frames
 * sampled at the drill's rate, and write `<stem>.pose.json` beside the video with timings.
 * Runs as a foreground job so long clips are not cut off.
 */
class PoseWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    /** Needed for expedited work on Android 11 and older. */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo(File(inputData.getString(KEY_VIDEO) ?: "clip").nameWithoutExtension, 0)

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val video = File(inputData.getString(KEY_VIDEO) ?: return@withContext Result.failure(err("no video path")))
        val sidecarFile = File(inputData.getString(KEY_SIDECAR) ?: return@withContext Result.failure(err("no sidecar path")))
        val stem = video.nameWithoutExtension
        if (!video.exists()) {
            FieldLog.e("pose", "video missing: ${video.name}")
            return@withContext Result.failure(err("video missing: ${video.name}"))
        }
        FieldLog.i("pose", "start ${video.name} (attempt ${runAttemptCount + 1}); ${FieldLog.status(applicationContext)}")
        try {
            setForeground(foregroundInfo(stem, 0))
        } catch (e: Exception) {
            // Not allowed from the background on some versions; run as normal work instead.
            FieldLog.w("pose", "no foreground for ${video.name}: ${e.message}")
        }
        try {
            val sidecar = runCatching { Sidecar.fromJson(sidecarFile.readText()) }.getOrNull()
            val drill = sidecar?.drill
            val sampleFps = sampleFpsFor(drill, sidecar?.recipe)
            val out = poseFileFor(video)
            val result = run(video, sampleFps) { done, total ->
                setProgressAsync(workDataOf(KEY_STEM to stem, KEY_PROGRESS to done.toFloat() / total.coerceAtLeast(1)))
            }
            val tmp = File(out.parentFile, out.name + ".tmp")
            tmp.writeText(result.toJson())
            if (!tmp.renameTo(out)) throw IllegalStateException("could not write ${out.name}")
            val timing = result.timing!!
            // Reps and angles for the results screen.
            val results = ClipStore.compute(Clip(video), result)
            FieldLog.i("pose", "done ${video.name}: ${result.model} on ${result.delegate}, " +
                "${timing.framesWithPose}/${timing.framesPosed} frames with pose, %.1f s for %.1f s of video; ".format(
                    timing.totalS, timing.videoS) + resultSummary(results))
            FieldLog.captureLogcat("pose job done")
            // New exercise: off to the receiver's inbox, skeleton included.
            if (drill == Drill.NEW_EXERCISE) com.motcap.upload.SendFeature.autoSend(applicationContext, Clip(video))
            Result.success(workDataOf(
                KEY_STEM to stem,
                KEY_VIDEO to video.absolutePath,
                KEY_WORKING_REPS to results.nWorking,
                KEY_HAS_REPS to (results.recipe != null && results.note == null),
                KEY_POSE to out.absolutePath,
                KEY_REALTIME to timing.realtimeFactor,
                KEY_FRAMES to timing.framesPosed,
                KEY_WITH_POSE to timing.framesWithPose,
            ))
        } catch (e: Exception) {
            FieldLog.e("pose", "failed ${video.name}", e)
            FieldLog.captureLogcat("pose job failed")
            // A New exercise clip still goes for a first look without the skeleton.
            if (runCatching { Sidecar.fromJson(sidecarFile.readText()).drill }.getOrNull() == Drill.NEW_EXERCISE)
                com.motcap.upload.SendFeature.autoSend(applicationContext, Clip(video))
            Result.failure(err("${e.javaClass.simpleName}: ${e.message}", stem))
        }
    }

    private fun resultSummary(r: com.motcap.analysis.ClipResult): String = buildString {
        append("results ${r.drill}")
        if (r.ring != null) append(": ${r.ring!!.nCircles} circles")
        else if (r.form != null) append(": ${r.form!!.reps.size} reps; ${r.form!!.cues.size} form cues")
        else if (r.recipe != null) append(": ${r.nWorking} working reps, ${r.nPrep} warm-up")
        r.walk?.let { w ->
            append(": ${w.view}, ${w.steps.size} steps, legs in shot ${Math.round(w.legsInShot * 100)}%")
            if (w.left != null) append(", hip FE")
        }
        r.note?.let { append("; note: $it") }
        r.walk?.note?.let { append("; walk note: $it") }
    }

    private fun run(video: File, sampleFps: Double, progress: (Int, Int) -> Unit): PoseFile {
        val started = SystemClock.elapsedRealtimeNanos()
        val source = VideoFrameSource(video)
        val info = source.info()
        val conv = YuvConverter(info.width, info.height, info.rotationDegrees, step = 2)
        val pixels = IntArray(conv.outWidth * conv.outHeight)
        val bitmap = Bitmap.createBitmap(conv.outWidth, conv.outHeight, Bitmap.Config.ARGB_8888)
        val sampler = FrameSampler(sampleFps)
        val expected = (info.durationS * sampleFps).toInt().coerceAtLeast(1)
        val frames = ArrayList<PoseFrame>(expected + 8)
        var convertNs = 0L
        var inferNs = 0L
        var withPose = 0
        var model = ""
        var delegate = ""
        val pose0 = SystemClock.elapsedRealtimeNanos()
        MediaPipePose(applicationContext).use { pose ->
            val initNs = SystemClock.elapsedRealtimeNanos() - pose0
            model = "mediapipe/${pose.model.asset.removeSuffix(".task")}"
            delegate = pose.delegate
            val decoded = source.decode(want = sampler::take) { t, planes ->
                val c0 = SystemClock.elapsedRealtimeNanos()
                conv.convert(planes, pixels)
                bitmap.setPixels(pixels, 0, conv.outWidth, 0, 0, conv.outWidth, conv.outHeight)
                val c1 = SystemClock.elapsedRealtimeNanos()
                val res = pose.detect(bitmap, t)
                inferNs += SystemClock.elapsedRealtimeNanos() - c1
                convertNs += c1 - c0
                val lms = res.landmarks().firstOrNull()
                val world = res.worldLandmarks().firstOrNull()
                if (lms != null) withPose++
                frames += PoseFrame(
                    t = t,
                    xy = lms?.flatMap { lm ->
                        val (x, y) = conv.toUprightPx(lm.x(), lm.y())
                        listOf(round2(x), round2(y), round3(lm.visibility().orElse(0f)))
                    },
                    world = world?.flatMap { lm -> listOf(round4(lm.x()), round4(lm.y()), round4(lm.z())) },
                )
                if (frames.size % 15 == 0) progress(frames.size, expected)
            }
            val totalS = (SystemClock.elapsedRealtimeNanos() - started) / 1e9
            val timing = PoseTiming(
                videoS = info.durationS,
                framesDecoded = decoded,
                framesPosed = frames.size,
                framesWithPose = withPose,
                decodeConvertS = totalS - inferNs / 1e9,
                inferenceS = inferNs / 1e9,
                totalS = totalS,
                initS = initNs / 1e9,
                convertS = convertNs / 1e9,
            )
            Log.i(TAG_LOG, "pose ${video.name}: $timing")
            return PoseFile(
                model = model, delegate = delegate,
                width = conv.uprightWidth, height = conv.uprightHeight,
                rotationDegrees = info.rotationDegrees, sampleFps = sampleFps,
                landmarkNames = PoseFile.BLAZEPOSE_33, frames = frames, timing = timing,
            )
        }
    }

    private fun foregroundInfo(stem: String, percent: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Analysis", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Analysing $stem")
            .setProgress(100, percent, percent == 0)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private fun err(msg: String, stem: String? = null) = workDataOf(KEY_ERROR to msg, KEY_STEM to stem)

    companion object {
        const val KEY_VIDEO = "video"
        const val KEY_SIDECAR = "sidecar"
        const val KEY_STEM = "stem"
        const val KEY_POSE = "pose"
        const val KEY_PROGRESS = "progress"
        const val KEY_REALTIME = "realtime_factor"
        const val KEY_FRAMES = "frames"
        const val KEY_WITH_POSE = "frames_with_pose"
        const val KEY_ERROR = "error"
        const val KEY_WORKING_REPS = "working_reps"
        const val KEY_HAS_REPS = "has_reps"
        const val TAG = "pose"
        private const val TAG_LOG = "PoseWorker"
        private const val CHANNEL = "analysis"
        private const val NOTIFICATION_ID = 1001

        /** Tango is analysed at the full 30 fps (decision 6); rep drills at their recipe's rate. */
        const val TANGO_SAMPLE_FPS = 30.0
        /** Pike push-ups and ring leg raises: 15 fps, as the field-trip clips they were tuned on. */
        const val FORM_SAMPLE_FPS = 15.0

        fun sampleFpsFor(drill: Drill?, recipeId: String? = null): Double = when (drill) {
            Drill.PULL_UP -> Recipe.builtin("pull_up").pose?.sampleFps ?: 15.0
            Drill.PUSH_UP -> Recipe.builtin("push_up").pose?.sampleFps ?: 15.0
            Drill.RING_CIRCLES -> Recipe.builtin("ring_circles").pose?.sampleFps ?: 30.0
            Drill.PIKE_PUSH_UP, Drill.RING_LEG_RAISE -> FORM_SAMPLE_FPS
            Drill.RECIPE -> recipeId?.let { com.motcap.results.RecipeStore.load(it)?.sampleFps } ?: FORM_SAMPLE_FPS
            // The first look on the desktop wants the finest motion: as tango.
            Drill.NEW_EXERCISE -> TANGO_SAMPLE_FPS
            Drill.TANGO_WALK, null -> TANGO_SAMPLE_FPS
        }

        fun poseFileFor(video: File) = File(video.parentFile, video.nameWithoutExtension + ".pose.json")

        private fun round2(v: Float) = Math.round(v * 100f) / 100f
        private fun round3(v: Float) = Math.round(v * 1000f) / 1000f
        private fun round4(v: Float) = Math.round(v * 10000f) / 10000f
    }
}
