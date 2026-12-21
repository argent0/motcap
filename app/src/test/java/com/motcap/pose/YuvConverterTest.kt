package com.motcap.pose

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class YuvConverterTest {
    /** 4×2 source; Y encodes the pixel so we can see where each one lands. U = V = 128 (grey). */
    private fun planes(w: Int, h: Int, yOf: (Int, Int) -> Int): YuvPlanes {
        val y = ByteBuffer.allocate(w * h)
        for (r in 0 until h) for (c in 0 until w) y.put(r * w + c, yOf(c, r).toByte())
        val uv = ByteBuffer.allocate((w / 2) * (h / 2)).also { for (i in 0 until it.capacity()) it.put(i, 128.toByte()) }
        return YuvPlanes(w, h, y, uv, uv.duplicate(), w, w / 2, 1)
    }

    private fun grey(argb: Int) = argb and 0xFF

    @Test fun greyLevelsFollowLimitedRange() {
        val p = planes(2, 2) { _, _ -> 16 }
        val out = IntArray(4)
        YuvConverter(2, 2, 0, step = 1).convert(p, out)
        assertEquals(0, grey(out[0]))
        val white = planes(2, 2) { _, _ -> 235 }
        YuvConverter(2, 2, 0, step = 1).convert(white, out)
        assertEquals(255, grey(out[0]))
    }

    @Test fun rotationsPutTheSourceTopLeftInTheRightCorner() {
        // Mark source (0,0) bright, everything else black; 4 wide × 2 tall.
        val p = planes(4, 2) { c, r -> if (c == 0 && r == 0) 235 else 16 }
        fun brightAt(rot: Int): Pair<Int, Int> {
            val conv = YuvConverter(4, 2, rot, step = 1)
            val out = IntArray(conv.outWidth * conv.outHeight)
            conv.convert(p, out)
            val i = out.indexOfFirst { grey(it) > 200 }
            return (i % conv.outWidth) to (i / conv.outWidth)
        }
        assertEquals(0 to 0, brightAt(0))
        assertEquals(1 to 0, brightAt(90))   // clockwise: top-left → top-right (width 2)
        assertEquals(3 to 1, brightAt(180))  // → bottom-right
        assertEquals(0 to 3, brightAt(270))  // → bottom-left (height 4)
    }

    @Test fun portraitSamsungClipIsUprightAndHalfSize() {
        // Newer Samsung files: stored 1920×1080 with a 90° tag.
        val c = YuvConverter(1920, 1080, 90, step = 2)
        assertEquals(540, c.outWidth)
        assertEquals(960, c.outHeight)
        assertEquals(1080, c.uprightWidth)
        assertEquals(1920, c.uprightHeight)
        assertEquals(540f to 960f, c.toUprightPx(0.5f, 0.5f))
    }
}
