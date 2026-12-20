package com.motcap.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GridTest {
    private val w = 900f
    private val h = 1600f

    @Test fun offDrawsNothing() {
        assertTrue(Grid.segments(w, h, GridMode.OFF, null).isEmpty())
    }

    @Test fun thirdsDrawsTwoVerticalAndTwoHorizontal() {
        val s = Grid.segments(w, h, GridMode.THIRDS, null)
        assertEquals(4, s.size)
        assertEquals(listOf(300f, 600f), s.filter { it.x0 == it.x1 }.map { it.x0 })
        assertEquals(listOf(1600f / 3, 3200f / 3), s.filter { it.y0 == it.y1 }.map { it.y0 })
    }

    @Test fun fineGridHasRoughlySquareCells() {
        val s = Grid.segments(w, h, GridMode.FINE, null)
        val verticals = s.count { it.x0 == it.x1 }
        val horizontals = s.count { it.y0 == it.y1 }
        assertEquals(Grid.FINE_COLUMNS - 1, verticals)
        val cellW = w / Grid.FINE_COLUMNS
        val cellH = h / (horizontals + 1)
        assertTrue(abs(cellW - cellH) / cellW < 0.1)
    }

    @Test fun levelLinesFollowGravityAndAreFlaggedWhenLevel() {
        val upright = Gravity.orientation(GravityReading(0f, 9.81f, 0f))
        val (plumb, horizon) = Grid.segments(w, h, GridMode.LEVEL, upright)
        assertEquals(plumb.x0, plumb.x1, 1e-3f)
        assertEquals(horizon.y0, horizon.y1, 1e-3f)
        assertTrue(plumb.emphasis && horizon.emphasis)

        val tilted = Gravity.orientation(GravityReading(1.7f, 9.66f, 0f)) // about 10°
        val (p2, _) = Grid.segments(w, h, GridMode.LEVEL, tilted)
        assertTrue(abs(p2.x0 - p2.x1) > 1f)
        assertTrue(!p2.emphasis)
    }
}
