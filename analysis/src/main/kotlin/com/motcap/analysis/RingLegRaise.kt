package com.motcap.analysis

import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Leg raises in ring (or parallel-bar) support: arms locked, body still, straight legs lifted
 * toward an L. Filmed from the front or the side.
 *
 * The lift is thigh elevation: how far the knee rises toward hip height, as an angle from
 * hanging (0°) to horizontal (90°). It uses the knee's height below the hip over the thigh's
 * hanging length, so it reads the same from the front (thigh foreshortened toward the
 * camera) as from the side. Knees are used, not ankles: the feet usually leave the frame at
 * the top. A rep is one rise of the thigh well above its resting level.
 */
object RingLegRaise {
    const val ID = "ring_leg_raise"

    const val HEIGHT_MIN_DEG = 80.0
    const val KNEE_MIN_DEG = 160.0
    const val ELBOW_MIN_DEG = 160.0
    /** Shoulders sinking toward the hands by more than this (torso lengths) is a shrug. */
    const val SHRUG_MAX_TORSO = 0.12
    /** Hips swinging sideways or fore-aft relative to the shoulders (torso lengths). */
    const val SWING_MAX_TORSO = 0.15

    /** A rep rises at least this far above rest. */
    const val MIN_LIFT_DEG = 25.0
    const val MIN_VIS = 0.5f

    val ADVICE = mapOf(
        "height" to "Lift the legs higher: thighs to horizontal (an L)",
        "knees" to "Keep the knees straight as the legs rise",
        "elbows" to "Lock the elbows: stay in straight-arm support",
        "shrug" to "Push the rings down: don't let the shoulders sink toward the hands",
        "swing" to "Keep the body still: no swinging to lift the legs",
    )

    fun analyze(pose: PoseFile, cameraDown: DoubleArray? = null): FormMetrics {
        val tr = pose.toTracks()
        val n = tr.t.size
        val fs = tr.fps
        val vis = FormGeom.visibility(pose)
        val down = FormGeom.downInImage(cameraDown)
        val torsoPx = Body.torsoPx(tr) ?: throw AnalysisError("shoulders or hips not found")

        fun visOk(name: String, i: Int) = (vis[name]?.get(i) ?: 0f) >= MIN_VIS
        // Thigh elevation per side: knee drop below the hip (along gravity) over the hanging thigh length.
        fun thigh(s: String): DoubleArray {
            val h = tr["${s}_hip"]; val k = tr["${s}_knee"]
            val len = DoubleArray(n) { i -> if (h.isFinite(i) && k.isFinite(i)) hypot(k.x[i] - h.x[i], k.y[i] - h.y[i]) else Double.NaN }
            val l95 = percentile(len.filter { it.isFinite() }, 95.0)
            return DoubleArray(n) { i ->
                if (!visOk("${s}_knee", i) || !h.isFinite(i) || !k.isFinite(i) || !(l95 > 0)) Double.NaN
                else {
                    val drop = (k.x[i] - h.x[i]) * down[0] + (k.y[i] - h.y[i]) * down[1]
                    Math.toDegrees(acos((drop / l95).coerceIn(-1.0, 1.0)))
                }
            }
        }
        val tl = thigh("left"); val trr = thigh("right")
        // Legs move together; the higher side is the one less shortened by the view.
        val lift = DoubleArray(n) { i -> listOf(tl[i], trr[i]).filter { it.isFinite() }.maxOrNull() ?: Double.NaN }
        val liftS = FormGeom.smooth(lift, 2.0, fs)
        val rest = percentile(liftS.filter { it.isFinite() }, 25.0)

        val kneeAng = DoubleArray(n) { i ->
            listOf("left", "right").mapNotNull { s ->
                val ok = listOf("hip", "knee", "ankle").all { visOk("${s}_$it", i) } &&
                    PikePushUp.inFrame(pose, tr["${s}_ankle"], i)
                if (ok) Signals.hingeAngleDeg(tr["${s}_knee"], tr["${s}_hip"], tr["${s}_ankle"])[i].takeIf { it.isFinite() } else null
            }.minOrNull() ?: Double.NaN
        }
        val elbowAng = DoubleArray(n) { i ->
            listOf("left", "right").mapNotNull { s ->
                Signals.hingeAngleDeg(tr["${s}_elbow"], tr["${s}_shoulder"], tr["${s}_wrist"])[i].takeIf { it.isFinite() }
            }.minOrNull() ?: Double.NaN
        }
        val elbowS = FormGeom.smooth(elbowAng, 3.0, fs)
        val shMid = FormGeom.mid(tr["left_shoulder"], tr["right_shoulder"])
        val hipMid = FormGeom.mid(tr["left_hip"], tr["right_hip"])
        val wrMid = FormGeom.mid(tr["left_wrist"], tr["right_wrist"])
        // Hands below shoulders along gravity, torso lengths: falls when the shoulders shrug.
        val support = FormGeom.smooth(DoubleArray(n) { i ->
            ((wrMid.x[i] - shMid.x[i]) * down[0] + (wrMid.y[i] - shMid.y[i]) * down[1]) / torsoPx }, 3.0, fs)
        // Hips across gravity relative to the shoulders, torso lengths.
        val sway = FormGeom.smooth(DoubleArray(n) { i ->
            ((hipMid.x[i] - shMid.x[i]) * down[1] - (hipMid.y[i] - shMid.y[i]) * down[0]) / torsoPx }, 3.0, fs)

        val tops = FindPeaks.find(liftS, distance = maxOf(1.0, fs * 1.0), prominence = MIN_LIFT_DEG)
            .filter { liftS[it] >= rest + MIN_LIFT_DEG }
        val win = (4.0 * fs).roundToInt()
        val reps = tops.mapIndexed { k, p ->
            val lo = maxOf(p - win, if (k > 0) tops[k - 1] else 0)
            val hi = minOf(p + win, if (k + 1 < tops.size) tops[k + 1] else n - 1)
            val base = rest + 10
            val i0 = (p downTo lo).firstOrNull { liftS[it] <= base } ?: lo
            val i1 = (p..hi).firstOrNull { liftS[it] <= base } ?: hi
            val peak = FormGeom.nanMax(lift, i0, i1)
            val atTop = (i0..i1).filter { lift[it].isFinite() && lift[it] >= peak - 10 }
            val pre = (2 * (fs * 0.5).roundToInt()).coerceAtLeast(2)
            val supBefore = FormGeom.nanMedian(support, i0 - pre, i0)
            val swayVals = (i0..i1).map { sway[it] }.filter { it.isFinite() }
            val checks = listOf(
                FormGeom.check("height", "Thigh height", peak, "≥ ${HEIGHT_MIN_DEG.toInt()}°", { it >= HEIGHT_MIN_DEG }),
                FormGeom.check("knees", "Knees at the top",
                    atTop.map { kneeAng[it] }.filter { it.isFinite() }.let { if (it.isEmpty()) Double.NaN else Num.median(it.toDoubleArray()) },
                    "≥ ${KNEE_MIN_DEG.toInt()}°", { it >= KNEE_MIN_DEG }),
                FormGeom.check("elbows", "Elbows (least)", FormGeom.nanMin(elbowS, i0, i1),
                    "≥ ${ELBOW_MIN_DEG.toInt()}°", { it >= ELBOW_MIN_DEG }),
                FormGeom.check("shrug", "Shoulder sink", supBefore - FormGeom.nanMin(support, i0, i1),
                    "≤ $SHRUG_MAX_TORSO", { it <= SHRUG_MAX_TORSO }, unit = " torso", places = 2),
                FormGeom.check("swing", "Hip swing", if (swayVals.isEmpty()) Double.NaN else swayVals.max() - swayVals.min(),
                    "≤ $SWING_MAX_TORSO", { it <= SWING_MAX_TORSO }, unit = " torso", places = 2),
                FormGeom.info("hold_s", "Time near the top",
                    if (atTop.isEmpty()) Double.NaN else tr.t[atTop.last()] - tr.t[atTop.first()], "s"),
                FormGeom.info("up_s", "Raising", tr.t[p] - tr.t[i0], "s"),
                FormGeom.info("down_s", "Lowering", tr.t[i1] - tr.t[p], "s"),
            )
            FormRep(k + 1, FormGeom.r(tr.t[i0], 3), FormGeom.r(tr.t[p], 3), FormGeom.r(tr.t[i1], 3), checks)
        }
        val summary = FormGeom.summarize(reps)
        val notes = buildList {
            if (reps.isEmpty()) add("No leg raise found: the knees must rise at least ${MIN_LIFT_DEG.toInt()}° above rest")
            if (reps.isNotEmpty() && summary.firstOrNull { it.id == "knees" }?.nMeasured == 0)
                add("Knees not measured: the feet were out of shot at the top")
            add("Thigh height is read from the knee's height below the hip; with the camera well below hip level it reads low")
            if (cameraDown == null) add("No gravity reading: assumed a level camera")
        }
        return FormMetrics(
            exercise = ID, side = "both", reps = reps, summary = summary,
            cues = FormGeom.cues(summary, ADVICE),
            series = FormGeom.series("thigh height (0° hanging, 90° horizontal)", tr.t, liftS, HEIGHT_MIN_DEG),
            notes = notes,
        )
    }

    private fun percentile(v: List<Double>, p: Double): Double {
        if (v.isEmpty()) return Double.NaN
        val s = v.sorted()
        val pos = p / 100.0 * (s.size - 1)
        val lo = pos.toInt(); val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }
}
