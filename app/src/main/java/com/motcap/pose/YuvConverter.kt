package com.motcap.pose

import java.nio.ByteBuffer

/** One decoded YUV 4:2:0 frame (planes as `android.media.Image` gives them). */
class YuvPlanes(
    val width: Int,
    val height: Int,
    val y: ByteBuffer,
    val u: ByteBuffer,
    val v: ByteBuffer,
    val yRowStride: Int,
    val uvRowStride: Int,
    val uvPixelStride: Int,
)

/**
 * YUV 4:2:0 → upright ARGB, downsampled by [step] and rotated clockwise by
 * [rotationDegrees] in the same pass. The pose model works on ~256 px input, so converting
 * at half resolution loses nothing and is 4× cheaper. BT.601 limited-range coefficients.
 */
class YuvConverter(val srcWidth: Int, val srcHeight: Int, val rotationDegrees: Int, val step: Int = 2) {
    init {
        require(rotationDegrees in setOf(0, 90, 180, 270)) { "rotation must be a multiple of 90" }
        require(step >= 1)
    }

    private val sw = srcWidth / step
    private val sh = srcHeight / step
    private val swap = rotationDegrees == 90 || rotationDegrees == 270

    /** Output (upright, downsampled) size. */
    val outWidth: Int = if (swap) sh else sw
    val outHeight: Int = if (swap) sw else sh

    /** Write the frame into [out] (size outWidth × outHeight, row-major ARGB). */
    fun convert(p: YuvPlanes, out: IntArray) {
        require(out.size >= outWidth * outHeight) { "output buffer too small" }
        for (oy in 0 until outHeight) {
            for (ox in 0 until outWidth) {
                // Upright (ox, oy) ← downsampled source (dx, dy).
                val dx: Int; val dy: Int
                when (rotationDegrees) {
                    0 -> { dx = ox; dy = oy }
                    90 -> { dx = oy; dy = sh - 1 - ox }
                    180 -> { dx = sw - 1 - ox; dy = sh - 1 - oy }
                    else -> { dx = sw - 1 - oy; dy = ox }
                }
                val sx = dx * step
                val sy = dy * step
                val yv = (p.y.get(sy * p.yRowStride + sx).toInt() and 0xFF) - 16
                val uvIndex = (sy / 2) * p.uvRowStride + (sx / 2) * p.uvPixelStride
                val uv = (p.u.get(uvIndex).toInt() and 0xFF) - 128
                val vv = (p.v.get(uvIndex).toInt() and 0xFF) - 128
                val c = 1192 * maxOf(yv, 0)
                val r = clamp((c + 1634 * vv + 512) shr 10)
                val g = clamp((c - 833 * vv - 400 * uv + 512) shr 10)
                val b = clamp((c + 2066 * uv + 512) shr 10)
                out[oy * outWidth + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** Map a normalized point on the converted image to px in the upright full-resolution frame. */
    fun toUprightPx(nx: Float, ny: Float): Pair<Float, Float> {
        val w = if (swap) srcHeight else srcWidth
        val h = if (swap) srcWidth else srcHeight
        return nx * w to ny * h
    }

    val uprightWidth: Int get() = if (swap) srcHeight else srcWidth
    val uprightHeight: Int get() = if (swap) srcWidth else srcHeight

    private fun clamp(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v
}
