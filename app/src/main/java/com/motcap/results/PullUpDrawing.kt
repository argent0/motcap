package com.motcap.results

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.motcap.analysis.PullUpForm
import com.motcap.analysis.PullUpMarks

/**
 * The pull-up checks on a picture of [width] × [height] px, the same on the results screen and in the
 * shared video. Sizes follow the picture; [sp] keeps text readable on a small screen (0 in a video file).
 */
class PullUpDrawing(private val width: Float, private val height: Float, private val sp: Float = 0f) {
    private val u = width / 1080
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val small = text(maxOf(38 * u, 9 * sp)).apply { setShadowLayer(6 * u, 0f, 0f, BLACK) }
    private val large = text(maxOf(50 * u, 11 * sp))

    private fun text(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = Typeface.DEFAULT_BOLD }

    /** Under the skeleton: the highest rep, the limit and the verdict at the top. Marks are in pose rows; [poseHeight] scales them. */
    fun height(c: Canvas, m: PullUpMarks, now: PullUpMarks.Now, poseHeight: Int) {
        val top = (m.topY * height / poseHeight).toFloat()
        val limit = (m.limitY * height / poseHeight).toFloat()
        val x = 24 * u
        if (now.lines) {
            val col = if (now.height?.ok == true) OK else WHITE
            paint.strokeWidth = 8 * u
            paint.color = col
            c.drawLine(0f, top, width, top, paint)
            paint.color = LIMIT
            paint.pathEffect = DashPathEffect(floatArrayOf(22 * u, 22 * u), 0f)
            c.drawLine(0f, limit, width, limit, paint)
            paint.pathEffect = null
            c.drawText("Highest rep: shoulders", x, top - 6 * u - small.descent(), small.apply { color = col })
            c.drawText("${PullUpForm.HEIGHT_MIN_PCT.toInt()}% limit", x, limit + 6 * u - small.ascent(), small.apply { color = LIMIT })
        }
        now.height?.let { verdict(c, it, x, limit + small.textSize * 2) }
    }

    /** Over the bones, under the joints. Points are x, y; null when not seen. */
    fun arm(c: Canvas, v: PullUpMarks.Verdict, shoulder: FloatArray?, elbow: FloatArray?, wrist: FloatArray?) {
        paint.color = if (v.ok) OK else MISS
        paint.strokeWidth = 18 * u
        if (shoulder != null && elbow != null) c.drawLine(shoulder[0], shoulder[1], elbow[0], elbow[1], paint)
        if (elbow != null && wrist != null) c.drawLine(elbow[0], elbow[1], wrist[0], wrist[1], paint)
    }

    /** The arm's angle on the outside of the arm, away from the middle of the [shoulders]. */
    fun armVerdict(c: Canvas, v: PullUpMarks.Verdict, elbow: FloatArray, shoulders: List<FloatArray>) {
        val left = shoulders.isNotEmpty() && elbow[0] < shoulders.map { it[0] }.average()
        verdict(c, v, elbow[0] + if (left) -45 * u else 45 * u, elbow[1] + 70 * u, toLeft = left)
    }

    /** On a dark plate, kept inside the picture. */
    private fun verdict(c: Canvas, v: PullUpMarks.Verdict, x: Float, y: Float, toLeft: Boolean = false) {
        val pad = large.textSize * 0.4f
        val w = large.measureText(v.text) + 2 * pad
        val h = large.descent() - large.ascent() + pad
        val left = (if (toLeft) x - w else x).coerceIn(0f, maxOf(0f, width - w))
        val top = y.coerceIn(0f, maxOf(0f, height - h))
        paint.color = PLATE
        c.drawRoundRect(RectF(left, top, left + w, top + h), pad, pad, paint)
        c.drawText(v.text, left + pad, top + pad / 2 - large.ascent(), large.apply { color = if (v.ok) OK else MISS })
    }

    private companion object {
        const val OK = 0xFF7CFC9A.toInt()
        const val MISS = 0xFFFF8A80.toInt()
        const val LIMIT = 0xFFFFD54F.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val PLATE = 0xBF000000.toInt()
    }
}
