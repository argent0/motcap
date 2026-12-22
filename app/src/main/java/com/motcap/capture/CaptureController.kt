package com.motcap.capture

import com.motcap.diag.FieldLog
import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import android.util.Range
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.motcap.BuildConfig
import java.io.File
import java.time.LocalDateTime
import java.time.OffsetDateTime

/** Choices the user made before pressing the shutter; copied into the sidecar. */
data class CaptureSettings(
    val drill: Drill,
    val cameraView: CameraView,
    val gridMode: GridMode,
    val lens: Lens = Lens.BACK,
    /** With [Drill.RECIPE]: the form recipe's id and revision. */
    val recipe: String? = null,
    val recipeRev: Int? = null,
)

/** Outcome of one capture, for the UI. */
sealed interface CaptureResult {
    data class Saved(val media: File, val sidecar: File) : CaptureResult
    data class Failed(val message: String) : CaptureResult
}

/**
 * Binds the rear camera with preview, photo and video use cases, and writes each capture with
 * its sidecar under the app's external Movies directory. Video is 1080p at a fixed 30 fps,
 * 16:9, portrait; photos use the same aspect ratio so the framing guide matches both.
 */
class CaptureController(
    private val context: Context,
    private val gravity: GravitySampler,
) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val ratio169 = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
        .build()

    private val preview = Preview.Builder().setResolutionSelector(ratio169).build()
    private val imageCapture = ImageCapture.Builder()
        .setResolutionSelector(ratio169)
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .build()
    private val recorder = Recorder.Builder()
        .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
        .build()
    private val videoCapture = VideoCapture.Builder(recorder)
        .setTargetFrameRate(Range(TARGET_FPS, TARGET_FPS))
        .build()

    private var recording: Recording? = null

    val rootDir: File
        get() = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: context.filesDir

    /** Camera currently bound; change it with [switchLens]. */
    var lens: Lens = Lens.BACK
        private set
    private var bound: Triple<LifecycleOwner, PreviewView, (String) -> Unit>? = null

    /** Rebind to the other camera. Ignored while recording. */
    fun switchLens(to: Lens) {
        if (to == lens || isRecording) return
        FieldLog.i("camera", "switch to ${to.name.lowercase()} camera")
        lens = to
        bound?.let { (owner, view, onError) -> bind(owner, view, onError) }
    }

    fun bind(owner: LifecycleOwner, previewView: PreviewView, onError: (String) -> Unit) {
        bound = Triple(owner, previewView, onError)
        val selector = if (lens == Lens.FRONT) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                preview.surfaceProvider = previewView.surfaceProvider
                provider.bindToLifecycle(
                    owner, selector, preview, imageCapture, videoCapture,
                )
                FieldLog.i("camera", "bound ${lens.name.lowercase()} camera")
            } catch (e: Exception) {
                FieldLog.e("camera", "bind ${lens.name.lowercase()} camera failed", e)
                FieldLog.captureLogcat("camera bind failed")
                onError("Camera failed to start: ${e.message}")
            }
        }, mainExecutor)
    }

    fun takePhoto(settings: CaptureSettings, onResult: (CaptureResult) -> Unit) {
        val now = LocalDateTime.now()
        val started = OffsetDateTime.now()
        val file = newMediaFile(now, "jpg")
        val samples = gravity.snapshot()
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        imageCapture.takePicture(options, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                val info = imageCapture.resolutionInfo
                val media = MediaInfo(
                    width = info?.resolution?.width ?: 0,
                    height = info?.resolution?.height ?: 0,
                    rotationDegrees = info?.rotationDegrees ?: 0,
                )
                FieldLog.i("capture", "photo ${file.name} ${media.width}x${media.height}")
                onResult(writeSidecar(file, CaptureKind.PHOTO, settings, started, null, media, samples))
            }

            override fun onError(exception: ImageCaptureException) {
                FieldLog.e("capture", "photo failed", exception)
                file.delete()
                onResult(CaptureResult.Failed("Photo failed: ${exception.message}"))
            }
        })
    }

    /** Start recording. [withAudio] needs RECORD_AUDIO already granted. */
    @SuppressLint("MissingPermission")
    fun startRecording(
        settings: CaptureSettings,
        withAudio: Boolean,
        onStarted: () -> Unit,
        onResult: (CaptureResult) -> Unit,
    ) {
        if (recording != null) return
        val now = LocalDateTime.now()
        val started = OffsetDateTime.now()
        val file = newMediaFile(now, "mp4")
        var pending = recorder.prepareRecording(context, FileOutputOptions.Builder(file).build())
        if (withAudio) pending = pending.withAudioEnabled()
        recording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    FieldLog.i("capture", "recording ${file.name}: ${settings.drill} ${settings.cameraView} " +
                        "${settings.lens} camera, audio $withAudio; ${FieldLog.status(context)}")
                    gravity.beginRecording(SystemClock.elapsedRealtimeNanos())
                    onStarted()
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    val samples = gravity.endRecording()
                    val usable = event.error == VideoRecordEvent.Finalize.ERROR_NONE ||
                        (file.exists() && file.length() > 0 &&
                            event.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA)
                    FieldLog.i("capture", "stopped ${file.name}: %.1f s, %.1f MB, finalize error %d%s".format(
                        event.recordingStats.recordedDurationNanos / 1e9, file.length() / 1e6, event.error,
                        event.cause?.let { " (${it.message})" } ?: ""))
                    if (!usable) {
                        FieldLog.e("capture", "recording ${file.name} unusable, deleted", event.cause)
                        FieldLog.captureLogcat("recording failed")
                        file.delete()
                        onResult(CaptureResult.Failed("Recording failed (error ${event.error}): ${event.cause?.message}"))
                    } else {
                        val media = videoMediaInfo(file)
                        val duration = event.recordingStats.recordedDurationNanos / 1e9
                        onResult(writeSidecar(file, CaptureKind.VIDEO, settings, started, duration, media, samples))
                    }
                }
                else -> Unit
            }
        }
    }

    fun stopRecording() {
        recording?.stop()
    }

    val isRecording: Boolean get() = recording != null

    /** Size and rotation as stored in the finished file. */
    private fun videoMediaInfo(file: File): MediaInfo {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            fun int(key: Int) = r.extractMetadata(key)?.toIntOrNull() ?: 0
            MediaInfo(
                width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
                height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                rotationDegrees = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION),
                targetFps = TARGET_FPS,
            )
        } catch (e: Exception) {
            MediaInfo(0, 0, 0, TARGET_FPS)
        } finally {
            r.release()
        }
    }

    private fun newMediaFile(now: LocalDateTime, ext: String): File {
        val dir = CaptureNaming.sessionDir(rootDir, now).apply { mkdirs() }
        return File(dir, "${CaptureNaming.stem(dir, now)}.$ext")
    }

    private fun writeSidecar(
        media: File,
        kind: CaptureKind,
        settings: CaptureSettings,
        started: OffsetDateTime,
        durationS: Double?,
        mediaInfo: MediaInfo,
        samples: List<GravitySample>,
    ): CaptureResult {
        val sidecar = Sidecar(
            appVersion = BuildConfig.VERSION_NAME,
            kind = kind,
            mediaFile = media.name,
            drill = settings.drill,
            cameraView = settings.cameraView,
            gridMode = settings.gridMode,
            lens = settings.lens,
            startedAt = started.toString(),
            durationS = durationS?.let { Math.round(it * 1000) / 1000.0 },
            device = DeviceInfo(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT),
            media = mediaInfo,
            gravity = GravityBlock.of(gravity.sensorName, samples),
            recipe = settings.recipe,
            recipeRev = settings.recipeRev,
        )
        val out = CaptureNaming.sidecarFor(media)
        return try {
            out.writeText(sidecar.toJson())
            CaptureResult.Saved(media, out)
        } catch (e: Exception) {
            FieldLog.e("capture", "sidecar for ${media.name} failed", e)
            CaptureResult.Failed("Saved ${media.name} but the sidecar failed: ${e.message}")
        }
    }

    companion object {
        const val TARGET_FPS = 30
    }
}
