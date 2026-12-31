package com.motcap.results

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.motcap.analysis.FormMetrics
import com.motcap.analysis.PoseFile
import com.motcap.analysis.PullUpMarks
import com.motcap.diag.FieldLog
import java.io.File

/**
 * Re-encodes a clip with the pose skeleton drawn into the picture (for sharing). Uses Media3
 * Transformer; must be started on the main thread. Output: `<cache>/exports/<stem>_pose.mp4`.
 */
@OptIn(UnstableApi::class)
class OverlayExport(
    private val context: Context,
    private val video: File,
    private val pose: PoseFile,
    /** Pull-up checks are drawn in too; other drills have none. */
    private val form: FormMetrics? = null,
) {
    val output: File = File(File(context.externalCacheDir ?: context.cacheDir, "exports"), "${video.nameWithoutExtension}_pose.mp4")
    private var transformer: Transformer? = null
    private val main = Handler(Looper.getMainLooper())

    /** [onProgress] gets 0–100; [onDone] gets the file, or null and a message on failure. */
    fun start(onProgress: (Int) -> Unit, onDone: (File?, String?) -> Unit) {
        output.parentFile?.apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val started = System.nanoTime()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(video.toURI().toString()))
            .setEffects(Effects(listOf(), listOf(OverlayEffect(listOf(SkeletonBitmapOverlay(pose, form))))))
            .build()
        val t = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    main.removeCallbacksAndMessages(null)
                    FieldLog.i("export", "skeleton video ${output.name}: %.1f MB in %.1f s".format(
                        output.length() / 1e6, (System.nanoTime() - started) / 1e9))
                    onDone(output, null)
                }

                override fun onError(composition: Composition, result: ExportResult, e: ExportException) {
                    main.removeCallbacksAndMessages(null)
                    FieldLog.e("export", "skeleton video for ${video.name} failed: ${e.errorCodeName}", e)
                    FieldLog.captureLogcat("export failed")
                    output.delete()
                    onDone(null, e.errorCodeName)
                }
            })
            .build()
        transformer = t
        FieldLog.i("export", "skeleton video for ${video.name} started")
        t.start(item, output.absolutePath)
        val holder = ProgressHolder()
        main.post(object : Runnable {
            override fun run() {
                val tr = transformer ?: return
                if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                main.postDelayed(this, 300)
            }
        })
    }

    fun cancel() {
        main.removeCallbacksAndMessages(null)
        transformer?.cancel()
        transformer = null
        output.delete()
        FieldLog.i("export", "skeleton video for ${video.name} cancelled")
    }
}

/**
 * A transparent frame-sized bitmap with the skeleton of the nearest pose frame. Pose points
 * are in upright pixels; if the effect pipeline sees the stored (unrotated) frame, they are
 * rotated back into it.
 */
@OptIn(UnstableApi::class)
private class SkeletonBitmapOverlay(private val pose: PoseFile, private val form: FormMetrics?) : BitmapOverlay() {
    private var size: Size? = null
    private var bitmap: Bitmap? = null
    private var shown: Any? = Unit
    private var shownChecks: PullUpMarks.Now? = null
    private val maxGap = 1.5 / pose.sampleFps
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        size = videoSize
        FieldLog.i("export", "overlay frame ${videoSize.width}x${videoSize.height}, pose ${pose.width}x${pose.height} " +
            "rotation ${pose.rotationDegrees}")
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val sz = size ?: Size(pose.width, pose.height)
        val bmp = bitmap?.takeIf { it.width == sz.width && it.height == sz.height }
            ?: Bitmap.createBitmap(sz.width, sz.height, Bitmap.Config.ARGB_8888).also { bitmap = it; shown = Unit }
        val frame = Skeleton.frameAt(pose.frames, presentationTimeUs / 1e6, maxGap)
        val checks = form?.let { PullUpMarks.at(it, presentationTimeUs / 1e6) }
        if (frame === shown && checks == shownChecks) return bmp // unchanged: same generation id, no re-upload
        shown = frame
        shownChecks = checks
        val c = Canvas(bmp)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        // Upright frame, or the stored one rotated by the clip's rotation tag.
        val upright = (sz.width > sz.height) == (pose.width > pose.height)
        val fw = if (upright) sz.width.toFloat() else sz.height.toFloat()
        val fh = if (upright) sz.height.toFloat() else sz.width.toFloat()
        val sx = fw / pose.width; val sy = fh / pose.height
        // Drawn upright. Upright = stored rotated clockwise by rotationDegrees; undo it.
        c.setMatrix(Matrix().apply {
            if (!upright) when (pose.rotationDegrees) {
                90 -> setValues(floatArrayOf(0f, 1f, 0f, -1f, 0f, sz.height.toFloat(), 0f, 0f, 1f))
                270 -> setValues(floatArrayOf(0f, -1f, sz.width.toFloat(), 1f, 0f, 0f, 0f, 0f, 1f))
            }
        })
        val drawing = PullUpDrawing(fw, fh)
        if (checks != null) drawing.height(c, form!!.marks!!, checks, pose.height)
        val xy = frame?.xy ?: return bmp
        fun pt(i: Int): FloatArray? =
            if (xy[3 * i + 2] < Skeleton.MIN_VISIBILITY) null else floatArrayOf(xy[3 * i] * sx, xy[3 * i + 1] * sy)
        val w = maxOf(fw, fh) / 300f
        paint.strokeWidth = w
        for (b in Skeleton.BONES) {
            val a = pt(b.a) ?: continue
            val d = pt(b.b) ?: continue
            paint.color = when (b.part) {
                Skeleton.Part.LEFT -> 0xFF4FC3F7.toInt()
                Skeleton.Part.RIGHT -> 0xFFFF8A65.toInt()
                Skeleton.Part.CENTRE -> 0xFFE0E0E0.toInt()
            }
            c.drawLine(a[0], a[1], d[0], d[1], paint)
        }
        val arm = checks?.arm
        val first = if (form?.side == "right") 12 else 11 // shoulder; the elbow and wrist follow in steps of 2
        if (arm != null) drawing.arm(c, arm, pt(first), pt(first + 2), pt(first + 4))
        paint.color = Color.WHITE
        for (j in Skeleton.JOINTS) pt(j)?.let { c.drawCircle(it[0], it[1], w * 1.2f, paint) }
        if (arm != null) pt(first + 2)?.let { drawing.armVerdict(c, arm, it, listOfNotNull(pt(11), pt(12))) }
        return bmp
    }
}
