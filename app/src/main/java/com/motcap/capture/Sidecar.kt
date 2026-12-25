package com.motcap.capture

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * JSON written next to every capture (`<stem>.json` beside `<stem>.mp4` / `<stem>.jpg`).
 * Later milestones read it to pick the recipe and to measure angles against true vertical.
 */
@Serializable
data class Sidecar(
    @SerialName("schema_version") val schemaVersion: Int = SCHEMA_VERSION,
    val app: String = "motcap",
    @SerialName("app_version") val appVersion: String,
    val kind: CaptureKind,
    @SerialName("media_file") val mediaFile: String,
    val drill: Drill,
    @SerialName("camera_view") val cameraView: CameraView,
    @SerialName("grid_mode") val gridMode: GridMode,
    /** Files from before camera switching have no lens; they were all back camera. */
    val lens: Lens = Lens.BACK,
    /** Wall-clock start, ISO-8601 with offset. */
    @SerialName("started_at") val startedAt: String,
    /** Recording length; null for photos. */
    @SerialName("duration_s") val durationS: Double? = null,
    val device: DeviceInfo,
    val media: MediaInfo,
    val gravity: GravityBlock,
    /** Form recipe id and revision when [drill] is `recipe`. */
    val recipe: String? = null,
    @SerialName("recipe_rev") val recipeRev: Int? = null,
    /** The drill picked when recording, kept when the exercise is changed afterwards. */
    @SerialName("drill_recorded") val drillRecorded: Drill? = null,
    /** Brought in from the phone's gallery ([ClipImport]): lens, device and gravity are not the camera's. */
    val imported: Boolean = false,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        const val SCHEMA_VERSION = 1
        val json = Json { prettyPrint = true; encodeDefaults = true; explicitNulls = true }
        fun fromJson(text: String): Sidecar = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    @SerialName("android_sdk") val androidSdk: Int,
)

@Serializable
data class MediaInfo(
    /** Encoded size before rotation is applied (as stored in the file). */
    val width: Int,
    val height: Int,
    /** Rotation a player must apply to show the frame upright (portrait). */
    @SerialName("rotation_degrees") val rotationDegrees: Int,
    /** Requested capture rate; null for photos. */
    @SerialName("target_fps") val targetFps: Int? = null,
)

@Serializable
data class GravitySample(
    /** Seconds since recording start (negative = just before it); 0 for photos. */
    @SerialName("t_s") val tS: Double,
    val x: Float,
    val y: Float,
    val z: Float,
)

@Serializable
data class GravityBlock(
    /** "gravity" (fused TYPE_GRAVITY), "accelerometer" (low-passed), or "none". */
    val sensor: String,
    val samples: List<GravitySample>,
    val summary: GravitySummary?,
) {
    companion object {
        /** Build the block, deriving the summary from the samples when there are any. */
        fun of(sensor: String, samples: List<GravitySample>): GravityBlock {
            if (samples.isEmpty()) return GravityBlock(sensor, samples, null)
            val readings = samples.map { GravityReading(it.x, it.y, it.z) }
            val o = Gravity.orientation(Gravity.mean(readings))
            return GravityBlock(
                sensor,
                samples,
                GravitySummary(
                    imageDown = listOf(o.imageDownX.round(4), o.imageDownY.round(4)),
                    rollDeg = o.rollDeg.round(2),
                    cameraElevationDeg = o.cameraElevationDeg.round(2),
                    spreadDeg = Gravity.spreadDeg(readings).round(2),
                ),
            )
        }

        private fun Double.round(places: Int): Double {
            val f = Math.pow(10.0, places.toDouble())
            return Math.round(this * f) / f
        }
    }
}

@Serializable
data class GravitySummary(
    /** Unit vector of true down in portrait image coordinates (x right, y down). */
    @SerialName("image_down") val imageDown: List<Double>,
    @SerialName("roll_deg") val rollDeg: Double,
    @SerialName("camera_elevation_deg") val cameraElevationDeg: Double,
    /** Max deviation of any sample from the mean; high = the phone moved. */
    @SerialName("spread_deg") val spreadDeg: Double,
)
