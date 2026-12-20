package com.motcap.capture

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * One reading from TYPE_GRAVITY (or a low-passed accelerometer), in Android device
 * coordinates: x to the right of the screen, y up the long edge, z out of the screen.
 * Like an accelerometer, it points *up* (an upright phone reads y ≈ +9.81).
 */
data class GravityReading(val x: Float, val y: Float, val z: Float) {
    val norm: Double get() = sqrt((x * x + y * y + z * z).toDouble())
}

/**
 * Orientation of the portrait frame relative to gravity.
 *
 * @property imageDownX x of the unit vector pointing straight down, in portrait image
 *   coordinates (x right, y down), projected onto the image plane.
 * @property imageDownY y of that vector.
 * @property rollDeg rotation of the frame about the optical axis: 0 when the long edge is
 *   vertical, positive when true vertical leans clockwise in the image (phone turned
 *   counter-clockwise).
 * @property cameraElevationDeg angle of the rear camera's optical axis above the horizon:
 *   positive when it looks up, negative when it looks down.
 */
data class FrameOrientation(
    val imageDownX: Double,
    val imageDownY: Double,
    val rollDeg: Double,
    val cameraElevationDeg: Double,
)

object Gravity {
    /** Derive the frame orientation from one gravity reading (portrait, rear camera). */
    fun orientation(g: GravityReading): FrameOrientation {
        val n = g.norm
        require(n > 1e-6) { "gravity reading has zero length" }
        // Down in device coordinates is -g. Image x = device x, image y = -device y.
        val downX = -g.x.toDouble()
        val downY = g.y.toDouble()
        val planar = hypot(downX, downY)
        val (ux, uy) = if (planar > 1e-9) downX / planar to downY / planar else 0.0 to 1.0
        // A clockwise lean of true vertical puts its down end to the left (ux < 0).
        val roll = Math.toDegrees(atan2(-ux, uy))
        // Rear optical axis is -z in device coordinates; elevation = asin(axis · up).
        val elevation = Math.toDegrees(asin((-g.z / n).coerceIn(-1.0, 1.0)))
        return FrameOrientation(ux, uy, roll, elevation)
    }

    /** Component-wise mean of a non-empty list of readings. */
    fun mean(readings: List<GravityReading>): GravityReading {
        require(readings.isNotEmpty()) { "no gravity readings" }
        var sx = 0.0; var sy = 0.0; var sz = 0.0
        for (r in readings) { sx += r.x; sy += r.y; sz += r.z }
        val k = readings.size.toDouble()
        return GravityReading((sx / k).toFloat(), (sy / k).toFloat(), (sz / k).toFloat())
    }

    /**
     * Largest angle in degrees between any reading and the mean direction. Large values mean
     * the phone moved during capture (handheld or knocked over).
     */
    fun spreadDeg(readings: List<GravityReading>): Double {
        if (readings.size < 2) return 0.0
        val m = mean(readings)
        val mn = m.norm
        return readings.maxOf { r ->
            val dot = (r.x * m.x + r.y * m.y + r.z * m.z) / (r.norm * mn)
            Math.toDegrees(kotlin.math.acos(dot.coerceIn(-1.0, 1.0)))
        }
    }
}
