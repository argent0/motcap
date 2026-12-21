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

    private var yBuf = ByteArray(0)
    private var uBuf = ByteArray(0)
    private var vBuf = ByteArray(0)
    // Source index of each output pixel's luma/chroma sample, built once per stride layout.
    private var lutKey = Triple(-1, -1, -1)
    private var yIdx = IntArray(0)
    private var uvIdx = IntArray(0)

    /** Write the frame into [out] (size outWidth × outHeight, row-major ARGB). */
    fun convert(p: YuvPlanes, out: IntArray) {
        require(out.size >= outWidth * outHeight) { "output buffer too small" }
        val key = Triple(p.yRowStride, p.uvRowStride, p.uvPixelStride)
        if (key != lutKey) buildLut(p.yRowStride, p.uvRowStride, p.uvPixelStride)
        yBuf = copy(p.y, yBuf)
        uBuf = copy(p.u, uBuf)
        vBuf = copy(p.v, vBuf)
        val ya = yBuf; val ua = uBuf; val va = vBuf; val yi = yIdx; val ci = uvIdx
        for (i in 0 until outWidth * outHeight) {
            val yv = (ya[yi[i]].toInt() and 0xFF) - 16
            val c0 = ci[i]
            val uv = (ua[c0].toInt() and 0xFF) - 128
            val vv = (va[c0].toInt() and 0xFF) - 128
            val c = 1192 * (if (yv < 0) 0 else yv)
            var r = (c + 1634 * vv + 512) shr 10
            var g = (c - 833 * vv - 400 * uv + 512) shr 10
            var b = (c + 2066 * uv + 512) shr 10
            r = if (r < 0) 0 else if (r > 255) 255 else r
            g = if (g < 0) 0 else if (g > 255) 255 else g
            b = if (b < 0) 0 else if (b > 255) 255 else b
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun buildLut(yRowStride: Int, uvRowStride: Int, uvPixelStride: Int) {
        val n = outWidth * outHeight
        yIdx = IntArray(n); uvIdx = IntArray(n)
        for (oy in 0 until outHeight) for (ox in 0 until outWidth) {
            // Upright (ox, oy) <- downsampled source (dx, dy).
            val dx: Int; val dy: Int
            when (rotationDegrees) {
                0 -> { dx = ox; dy = oy }
                90 -> { dx = oy; dy = sh - 1 - ox }
                180 -> { dx = sw - 1 - ox; dy = sh - 1 - oy }
                else -> { dx = sw - 1 - oy; dy = ox }
            }
            val sx = dx * step; val sy = dy * step
            val i = oy * outWidth + ox
            yIdx[i] = sy * yRowStride + sx
            uvIdx[i] = (sy / 2) * uvRowStride + (sx / 2) * uvPixelStride
        }
        lutKey = Triple(yRowStride, uvRowStride, uvPixelStride)
    }

    /** Bulk-copy a plane (one JNI-free memcpy instead of a get() per pixel). */
    private fun copy(src: java.nio.ByteBuffer, dst: ByteArray): ByteArray {
        val b = src.duplicate().apply { position(0) }
        val n = b.remaining()
        val arr = if (dst.size >= n) dst else ByteArray(n)
        b.get(arr, 0, n)
        return arr
    }

    /** Map a normalized point on the converted image to px in the upright full-resolution frame. */
    fun toUprightPx(nx: Float, ny: Float): Pair<Float, Float> {
        val w = if (swap) srcHeight else srcWidth
        val h = if (swap) srcWidth else srcHeight
        return nx * w to ny * h
    }

    val uprightWidth: Int get() = if (swap) srcHeight else srcWidth
    val uprightHeight: Int get() = if (swap) srcWidth else srcHeight

}
