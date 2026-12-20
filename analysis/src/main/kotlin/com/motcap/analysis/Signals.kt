package com.motcap.analysis

import kotlin.math.acos
import kotlin.math.hypot

/**
 * Builds the 1D primary series from pose tracks (desktop `motion.signal_primary`):
 * a landmark axis or a hinge angle, choosing left or right by a confidence score.
 */
object Signals {
    /** Hinge joints a recipe can name, as (proximal, vertex, distal). */
    val JOINT_CHAIN = mapOf("elbow" to Triple("shoulder", "elbow", "wrist"))

    enum class Axis { Y_UP, Y, X }

    /** `y_up` is −image y, so upward motion is positive. */
    fun primaryFromTrack(tr: Track, axis: Axis): DoubleArray = when (axis) {
        Axis.Y_UP -> DoubleArray(tr.size) { -tr.y[it] }
        Axis.Y -> tr.y.copyOf()
        Axis.X -> tr.x.copyOf()
    }

    /** Interior angle A–V–B in degrees (0–180); NaN where a point is missing or coincident. */
    fun hingeAngleDeg(vertex: Track, a: Track, b: Track): DoubleArray = DoubleArray(vertex.size) { i ->
        if (!vertex.isFinite(i) || !a.isFinite(i) || !b.isFinite(i)) return@DoubleArray Double.NaN
        val ax = a.x[i] - vertex.x[i]; val ay = a.y[i] - vertex.y[i]
        val bx = b.x[i] - vertex.x[i]; val by = b.y[i] - vertex.y[i]
        val na = hypot(ax, ay); val nb = hypot(bx, by)
        if (na < 1e-9 || nb < 1e-9) return@DoubleArray Double.NaN
        val cos = ((ax * bx + ay * by) / (na * nb)).coerceIn(-1.0, 1.0)
        Math.toDegrees(acos(cos))
    }

    /**
     * Higher is better: 0.55 × fraction of frames present + 0.45 / (1 + median distance of
     * the raw path from its low-passed version). Desktop `landmark_confidence_proxy`.
     */
    fun confidence(tr: Track, fps: Double, lpfHz: Double): Double {
        val n = tr.size
        if (n == 0) return 0.0
        val finite = BooleanArray(n) { tr.isFinite(it) }
        val count = finite.count { it }
        val frac = count.toDouble() / n
        if (frac < 0.05 || count < 5) return frac
        val fx = Num.fillNan(tr.x); val fy = Num.fillNan(tr.y)
        val sx = Butterworth.lpf(fx, lpfHz, fps); val sy = Butterworth.lpf(fy, lpfHz, fps)
        val resid = (0 until n).filter { finite[it] }.map { hypot(fx[it] - sx[it], fy[it] - sy[it]) }.toDoubleArray()
        val jitter = if (resid.isNotEmpty()) Num.median(resid) else 1e3
        return 0.55 * frac + 0.45 * (1.0 / (1.0 + jitter))
    }

    data class Pick(val landmark: String, val track: Track, val side: String)

    /** Pick the more confident landmark of a pair (ties go to the first). */
    fun pickOfPair(tracks: PoseTracks, first: String, second: String, mostConfident: Boolean, lpfHz: Double): Pick {
        val t1 = tracks[first]; val t2 = tracks[second]
        val chosen = if (!mostConfident ||
            confidence(t1, tracks.fps, lpfHz) >= confidence(t2, tracks.fps, lpfHz)) first else second
        return Pick(chosen, tracks[chosen], sideOf(chosen))
    }

    fun sideOf(name: String) = when {
        name.startsWith("left_") -> "left"
        name.startsWith("right_") -> "right"
        else -> name
    }

    /** Angle on one limb; `side = most_confident` compares the two vertex tracks. */
    fun jointChainAngle(tracks: PoseTracks, joint: String, side: String, lpfHz: Double): AngleSignal {
        val (prox, vert, dist) = JOINT_CHAIN[joint] ?: throw AnalysisError("unsupported angle joint: $joint")
        val chosen = when (side) {
            "left", "right" -> side
            "most_confident" -> {
                val l = confidence(tracks["left_$vert"], tracks.fps, lpfHz)
                val r = confidence(tracks["right_$vert"], tracks.fps, lpfHz)
                if (l >= r) "left" else "right"
            }
            else -> throw AnalysisError("unsupported angle side: $side")
        }
        val a = tracks["${chosen}_$prox"]; val v = tracks["${chosen}_$vert"]; val b = tracks["${chosen}_$dist"]
        return AngleSignal(joint, chosen, v, hingeAngleDeg(v, a, b))
    }

    /** Angle from independently chosen vertex / a / b landmarks (desktop `angle_roles`). */
    fun rolesAngle(tracks: PoseTracks, roles: Map<String, RoleSpec>, lpfHz: Double): AngleSignal {
        fun resolve(key: String): Pick {
            val role = roles[key] ?: throw AnalysisError("landmarks.roles.$key is required")
            return when (role.pair.size) {
                1 -> Pick(role.pair[0], tracks[role.pair[0]], sideOf(role.pair[0]))
                2 -> pickOfPair(tracks, role.pair[0], role.pair[1], role.mostConfident, lpfHz)
                else -> throw AnalysisError("landmarks.roles.$key.pair must have 1 or 2 names")
            }
        }
        val v = resolve("vertex"); val a = resolve("a"); val b = resolve("b")
        val joint = JOINT_CHAIN.entries.firstOrNull { (_, chain) ->
            v.landmark == "left_${chain.second}" || v.landmark == "right_${chain.second}"
        }?.key ?: "custom"
        return AngleSignal(joint, v.side, v.track, hingeAngleDeg(v.track, a.track, b.track))
    }

    class AngleSignal(val joint: String, val side: String, val vertex: Track, val degrees: DoubleArray)
}
