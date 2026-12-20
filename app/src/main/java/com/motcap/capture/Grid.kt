package com.motcap.capture

import kotlin.math.abs
import kotlin.math.max

/** A line segment in view pixels. */
data class Segment(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val emphasis: Boolean = false)

/** Geometry of the framing guide. Pure function of view size, mode and gravity. */
object Grid {
    /** Cell count across the short edge in FINE mode; rows follow from the aspect ratio. */
    const val FINE_COLUMNS = 6

    fun segments(width: Float, height: Float, mode: GridMode, orientation: FrameOrientation?): List<Segment> =
        when (mode) {
            GridMode.OFF -> emptyList()
            GridMode.THIRDS -> divisions(width, height, 3, 3)
            GridMode.FINE -> {
                val cell = width / FINE_COLUMNS
                val rows = max(1, Math.round(height / cell))
                divisions(width, height, FINE_COLUMNS, rows)
            }
            GridMode.LEVEL -> level(width, height, orientation)
        }

    private fun divisions(w: Float, h: Float, cols: Int, rows: Int): List<Segment> {
        val out = ArrayList<Segment>()
        for (i in 1 until cols) { val x = w * i / cols; out += Segment(x, 0f, x, h) }
        for (j in 1 until rows) { val y = h * j / rows; out += Segment(0f, y, w, y) }
        return out
    }

    /**
     * A plumb line and a horizon through the centre, following true vertical from gravity.
     * They are flagged [Segment.emphasis] when the frame is within 1° of level.
     */
    private fun level(w: Float, h: Float, o: FrameOrientation?): List<Segment> {
        val cx = w / 2f; val cy = h / 2f
        val dx = (o?.imageDownX ?: 0.0).toFloat()
        val dy = (o?.imageDownY ?: 1.0).toFloat()
        val levelNow = o != null && abs(o.rollDeg) < 1.0
        val r = w + h // long enough to cross the view; the canvas clips it
        return listOf(
            Segment(cx - dx * r, cy - dy * r, cx + dx * r, cy + dy * r, levelNow),
            Segment(cx - dy * r, cy + dx * r, cx + dy * r, cy - dx * r, levelNow),
        )
    }
}
