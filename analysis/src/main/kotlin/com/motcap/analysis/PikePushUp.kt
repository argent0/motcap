package com.motcap.analysis

import kotlin.math.roundToInt

/**
 * Pike push-up form, filmed side-on (feet on the floor or on a box, hips high, head lowered
 * toward the floor between the hands).
 *
 * Measured on the arm nearer the camera (the far arm is hidden behind the body), at each
 * rep's bottom: elbow depth, hip pike angle, torso and forearm against gravity, knees; and at
 * the top: elbow lockout. A rep is a dip of the elbow angle while the hips are above the
 * shoulders, so standing up, walking the feet in and resting are not counted.
 */
object PikePushUp {
    const val ID = "pike_push_up"

    const val DEPTH_MAX_DEG = 90.0
    const val LOCKOUT_MIN_DEG = 165.0
    const val HIP_MAX_DEG = 100.0
    const val TORSO_MAX_DEG = 30.0
    const val FOREARM_MAX_DEG = 15.0
    const val KNEE_MIN_DEG = 160.0

    /** A dip must reach below this and be at least [MIN_DIP_DEG] deep to be a rep. */
    const val BOTTOM_MAX_DEG = 135.0
    const val MIN_DIP_DEG = 35.0
    /** Hips at least this many torso lengths above the shoulders (along gravity) = in the pike. */
    const val PIKE_MIN_TORSO = 0.3

    val ADVICE = mapOf(
        "depth" to "Go deeper: lower until the elbows pass 90° and the head nears the floor",
        "lockout" to "Lock the elbows out fully at the top",
        "hip_angle" to "Keep the hips high and stacked: close the pike angle at the bottom",
        "torso" to "Get the torso closer to vertical (walk the feet in or raise them)",
        "forearm" to "Keep the elbows over the wrists: forearms vertical at the bottom",
        "knees" to "Keep the knees straight",
    )

    fun analyze(pose: PoseFile, cameraDown: DoubleArray? = null): FormMetrics {
        val tr = pose.toTracks()
        val n = tr.t.size
        val fs = tr.fps
        val vis = FormGeom.visibility(pose)
        val down = FormGeom.downInImage(cameraDown)
        val up = doubleArrayOf(-down[0], -down[1])

        // The near side: the far arm and leg are hidden and only guessed by the model.
        val joints = listOf("shoulder", "elbow", "wrist", "hip", "knee")
        fun sideVis(s: String) = joints.sumOf { j -> vis["${s}_$j"]?.average() ?: 0.0 }
        val side = if (sideVis("left") >= sideVis("right")) "left" else "right"
        val sh = tr["${side}_shoulder"]; val el = tr["${side}_elbow"]; val wr = tr["${side}_wrist"]
        val hip = tr["${side}_hip"]; val knee = tr["${side}_knee"]; val ank = tr["${side}_ankle"]

        val torsoPx = Body.torsoPx(tr) ?: throw AnalysisError("shoulders or hips not found")
        val elbow = Signals.hingeAngleDeg(el, sh, wr)
        val elbowFind = FormGeom.smooth(elbow, 1.5, fs)
        val elbowMeas = FormGeom.smooth(elbow, 3.0, fs)
        val hipAng = Signals.hingeAngleDeg(hip, sh, knee)
        val kneeAng = DoubleArray(n) { i ->
            if (inFrame(pose, ank, i) && inFrame(pose, knee, i)) Signals.hingeAngleDeg(knee, hip, ank)[i] else Double.NaN
        }
        val torso = DoubleArray(n) { FormGeom.angleTo(hip, sh, down, it) }
        val forearm = DoubleArray(n) { FormGeom.angleTo(wr, el, up, it) }
        val shMid = FormGeom.mid(tr["left_shoulder"], tr["right_shoulder"])
        val hipMid = FormGeom.mid(tr["left_hip"], tr["right_hip"])
        // Height of the hips over the shoulders along gravity, in torso lengths.
        val pike = DoubleArray(n) { i ->
            ((shMid.x[i] - hipMid.x[i]) * down[0] + (shMid.y[i] - hipMid.y[i]) * down[1]) / torsoPx
        }

        val inv = DoubleArray(n) { -elbowFind[it] }
        val bottoms = FindPeaks.find(inv, distance = maxOf(1.0, fs * 1.0), prominence = MIN_DIP_DEG)
            .filter { b -> elbowFind[b] <= BOTTOM_MAX_DEG && FormGeom.nanMedian(pike, b - 2, b + 2) >= PIKE_MIN_TORSO }
        val win = (4.0 * fs).roundToInt()
        val half = (0.2 * fs).roundToInt().coerceAtLeast(1)
        val reps = bottoms.mapIndexed { k, b ->
            val lo = maxOf(b - win, if (k > 0) bottoms[k - 1] else 0)
            val hi = minOf(b + win, if (k + 1 < bottoms.size) bottoms[k + 1] else n - 1)
            val topBefore = FormGeom.nanMax(elbowFind, lo, b)
            val topAfter = FormGeom.nanMax(elbowFind, b, hi)
            val i0 = (b downTo lo).firstOrNull { elbowFind[it] >= topBefore - 10 } ?: lo
            val i1 = (b..hi).firstOrNull { elbowFind[it] >= topAfter - 10 } ?: hi
            val checks = listOf(
                FormGeom.check("depth", "Elbow at the bottom", FormGeom.nanMin(elbowMeas, i0, i1),
                    "≤ ${DEPTH_MAX_DEG.toInt()}°", { it <= DEPTH_MAX_DEG }),
                FormGeom.check("lockout", "Elbow at the top", FormGeom.nanMax(elbowMeas, b, minOf(n - 1, i1 + half * 2)),
                    "≥ ${LOCKOUT_MIN_DEG.toInt()}°", { it >= LOCKOUT_MIN_DEG }),
                FormGeom.check("hip_angle", "Hip (pike) angle", FormGeom.nanMedian(hipAng, b - half, b + half),
                    "≤ ${HIP_MAX_DEG.toInt()}°", { it <= HIP_MAX_DEG }),
                FormGeom.check("torso", "Torso from vertical", FormGeom.nanMedian(torso, b - half, b + half),
                    "≤ ${TORSO_MAX_DEG.toInt()}°", { it <= TORSO_MAX_DEG }),
                FormGeom.check("forearm", "Forearm from vertical", FormGeom.nanMedian(forearm, b - half, b + half),
                    "≤ ${FOREARM_MAX_DEG.toInt()}°", { it <= FOREARM_MAX_DEG }),
                FormGeom.check("knees", "Knee angle", FormGeom.nanMedian(kneeAng, b - half, b + half),
                    "≥ ${KNEE_MIN_DEG.toInt()}°", { it >= KNEE_MIN_DEG }),
                FormGeom.info("down_s", "Lowering", tr.t[b] - tr.t[i0], "s"),
                FormGeom.info("up_s", "Pressing", tr.t[i1] - tr.t[b], "s"),
            )
            FormRep(k + 1, FormGeom.r(tr.t[i0], 3), FormGeom.r(tr.t[b], 3), FormGeom.r(tr.t[i1], 3), checks)
        }

        val summary = FormGeom.summarize(reps)
        val notes = buildList {
            if (reps.isEmpty()) add("No pike push-up found: the hips must be above the shoulders with the elbows bending past ${BOTTOM_MAX_DEG.toInt()}°")
            if (reps.isNotEmpty() && summary.firstOrNull { it.id == "knees" }?.nMeasured == 0)
                add("Knees not measured: the feet were out of shot")
            if (cameraDown == null) add("No gravity reading: assumed a level camera for the torso and forearm angles")
        }
        return FormMetrics(
            exercise = ID, side = side, reps = reps, summary = summary,
            cues = FormGeom.cues(summary, ADVICE),
            series = FormGeom.series("$side elbow angle", tr.t, elbowMeas, DEPTH_MAX_DEG),
            notes = notes,
        )
    }

    /** Points nearer the frame edge than this (fraction of width/height) are treated as out of shot. */
    const val EDGE_MARGIN = 0.03

    /** The landmark lies well inside the frame: the model extrapolates points beyond the edge. */
    internal fun inFrame(pose: PoseFile, tr: Track, i: Int): Boolean {
        if (!tr.isFinite(i)) return false
        val mx = EDGE_MARGIN * pose.width; val my = EDGE_MARGIN * pose.height
        return tr.x[i] in mx..(pose.width - mx) && tr.y[i] in my..(pose.height - my)
    }
}
