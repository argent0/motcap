package com.motcap.capture

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What is being recorded. Picks the analysis recipe in later milestones. */
@Serializable
enum class Drill(val label: String) {
    @SerialName("pull_up") PULL_UP("Pull-up"),
    @SerialName("push_up") PUSH_UP("Push-up"),
    @SerialName("tango_walk") TANGO_WALK("Tango walk"),
    @SerialName("ring_circles") RING_CIRCLES("Ring circles"),
}

/** Where the camera stands relative to the movement. */
@Serializable
enum class CameraView(val label: String) {
    /** Movement crosses the frame (sagittal plane faces the camera). */
    @SerialName("side") SIDE("Side-on"),
    /** Subject faces or walks toward the camera. */
    @SerialName("toward") TOWARD("Toward"),
    /** Subject faces away (e.g. pull-ups filmed from behind). */
    @SerialName("back") BACK("Back"),
}

/** On-screen framing guide. Never burned into the media and carries no scale. */
@Serializable
enum class GridMode(val label: String) {
    @SerialName("off") OFF("Off"),
    @SerialName("thirds") THIRDS("Thirds"),
    @SerialName("fine") FINE("Fine"),
    @SerialName("level") LEVEL("Level"),
}

/** Which phone camera records. Front-camera video is saved unmirrored (true left/right). */
@Serializable
enum class Lens(val label: String) {
    @SerialName("back") BACK("Back"),
    @SerialName("front") FRONT("Front"),
}

@Serializable
enum class CaptureKind {
    @SerialName("video") VIDEO,
    @SerialName("photo") PHOTO,
}
