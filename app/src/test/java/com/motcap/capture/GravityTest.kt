package com.motcap.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class GravityTest {
    private val g = 9.81f
    private val eps = 1e-6

    @Test fun uprightPhoneIsLevelAndLooksAtHorizon() {
        val o = Gravity.orientation(GravityReading(0f, g, 0f))
        assertEquals(0.0, o.imageDownX, eps)
        assertEquals(1.0, o.imageDownY, eps)
        assertEquals(0.0, o.rollDeg, eps)
        assertEquals(0.0, o.cameraElevationDeg, eps)
    }

    @Test fun phoneTurnedCounterClockwiseGivesPositiveRoll() {
        // Turn the phone 10° counter-clockwise (as seen from the screen): gravity's up vector
        // now leans toward +x in device coordinates.
        val a = Math.toRadians(10.0)
        val o = Gravity.orientation(GravityReading((g * sin(a)).toFloat(), (g * cos(a)).toFloat(), 0f))
        assertEquals(10.0, o.rollDeg, 1e-4)
        // True down then points down and to the left in the image.
        assertTrue(o.imageDownX < 0)
        assertTrue(o.imageDownY > 0)
    }

    @Test fun phoneLeaningBackPointsCameraDown() {
        // Top of the phone tipped away from the user by 20°: the screen faces up a little,
        // so gravity's up vector gains +z, and the rear camera looks down.
        val a = Math.toRadians(20.0)
        val o = Gravity.orientation(GravityReading(0f, (g * cos(a)).toFloat(), (g * sin(a)).toFloat()))
        assertEquals(-20.0, o.cameraElevationDeg, 1e-4)
        assertEquals(0.0, o.rollDeg, 1e-4)
    }

    @Test fun phoneLeaningForwardPointsCameraUp() {
        val a = Math.toRadians(15.0)
        val o = Gravity.orientation(GravityReading(0f, (g * cos(a)).toFloat(), -(g * sin(a)).toFloat()))
        assertEquals(15.0, o.cameraElevationDeg, 1e-4)
    }

    @Test fun flatOnTableFallsBackToImageDown() {
        val o = Gravity.orientation(GravityReading(0f, 0f, g))
        assertEquals(0.0, o.imageDownX, eps)
        assertEquals(1.0, o.imageDownY, eps)
        assertEquals(-90.0, o.cameraElevationDeg, 1e-4)
    }

    @Test fun spreadIsZeroForStillPhoneAndGrowsWhenItMoves() {
        val still = List(5) { GravityReading(0f, g, 0f) }
        assertEquals(0.0, Gravity.spreadDeg(still), 1e-4)
        val a = Math.toRadians(30.0)
        val moved = still + GravityReading((g * sin(a)).toFloat(), (g * cos(a)).toFloat(), 0f)
        assertTrue(Gravity.spreadDeg(moved) > 20.0)
    }
}
