package com.motcap.analysis

import kotlin.math.roundToInt

/**
 * Pull-up form, from behind or from the side: are the arms straight before each pull, and does each
 * rep get as high as the best one? Every try counts here, half reps too: those are what the height
 * check is for. The height compares the reps of one clip with each other, so it cannot tell that all
 * of them were low.
 */
object PullUpForm {
    const val ID = "pull_up"

    const val ARMS_MIN_DEG = 160.0
    /** Share of the highest rep, in percent. */
    const val HEIGHT_MIN_PCT = 85.0

    /** The arms are judged from this long before the pull; longer ago is hanging. */
    private const val BEFORE_PULL_S = 1.0
    private const val MIN_VISIBILITY = 0.5f
    /** A bent arm is marked while it is within this of its straightest. */
    private const val BENT_SPAN_DEG = 5.0

    fun analyze(pose: PoseFile, run: RepAnalysis, elbow: Signals.AngleSignal): FormMetrics {
        val found = run.periods.reps
        val height = run.periods.signal // shoulder height in px, up is plus
        val fs = (run.t.size - 1) / (run.t.last() - run.t.first())
        val vis = FormGeom.visibility(pose)
        val joints = listOf("shoulder", "elbow", "wrist").map { vis.getValue("${elbow.side}_$it") }
        val bend = FormGeom.smooth(elbow.degrees, 3.0, fs).also { a ->
            for (i in a.indices) if (joints.any { it[i] < MIN_VISIBILITY }) a[i] = Double.NaN
        }
        val bottom = Num.median(DoubleArray(found.size) { height[found[it].iHang] })
        val best = found.maxOfOrNull { height[it.iPeak] } ?: Double.NaN
        val before = (BEFORE_PULL_S * fs).roundToInt()

        // The part of each rep the arms are judged in.
        val armsIn = found.mapIndexed { k, p ->
            maxOf(p.i0 - before, if (k > 0) found[k - 1].iPeak else 0, run.hangs?.lastOrNull { it.i0 <= p.i0 }?.i0 ?: 0)..p.iPeak
        }
        val reps = found.mapIndexed { k, p ->
            // Judged on the rounded value, so that what is shown and the verdict agree.
            val checks = buildList {
                add(FormGeom.check("arms", "Arms straight at the bottom", FormGeom.r(FormGeom.nanMax(bend, armsIn[k].first, armsIn[k].last), 0),
                    "≥ ${ARMS_MIN_DEG.toInt()}°", { it >= ARMS_MIN_DEG }))
                if (found.size > 1) add(FormGeom.check("height", "Height, of your highest rep",
                    FormGeom.r(100 * (height[p.iPeak] - bottom) / (best - bottom), 0), "≥ ${HEIGHT_MIN_PCT.toInt()}%", { it >= HEIGHT_MIN_PCT }, unit = "%"))
                add(FormGeom.info("top_elbow", "Elbow at the top", FormGeom.nanMin(bend, p.i0, p.i1), "°", places = 0))
                add(FormGeom.info("up_s", "Pulling up", p.concentric.t1 - p.concentric.t0, "s"))
                add(FormGeom.info("down_s", "Lowering", p.eccentric.t1 - p.eccentric.t0, "s"))
            }
            FormRep(p.rep, FormGeom.r(p.t0, 3), FormGeom.r(p.tPeak, 3), FormGeom.r(p.t1, 3), checks)
        }
        return FormMetrics(
            exercise = ID, side = elbow.side, reps = reps, summary = FormGeom.summarize(reps),
            // One short rep is worth saying, so unlike the other drills no majority is needed.
            cues = listOfNotNull(
                missed(reps, "height")?.let { "Pull every rep to the same height: $it stopped short" },
                missed(reps, "arms")?.let { "Straighten the arms before each pull: $it started bent" },
            ),
            series = FormGeom.series("${elbow.side} elbow angle", run.t, bend, ARMS_MIN_DEG),
            notes = if (reps.size == 1) listOf("Height not checked: it compares reps, and there is only one") else emptyList(),
            marks = PullUpMarks(
                topY = FormGeom.r(-best, 1), limitY = FormGeom.r(-(bottom + HEIGHT_MIN_PCT / 100 * (best - bottom)), 1),
                arms = armsIn.map { r ->
                    val best = r.filter { bend[it].isFinite() }.maxByOrNull { bend[it] } ?: return@map null
                    // Straight, as the check rounds it; for a bent arm, about as straight as it got.
                    val still = if (FormGeom.r(bend[best], 0) >= ARMS_MIN_DEG) ARMS_MIN_DEG - 0.5 else bend[best] - BENT_SPAN_DEG
                    var a = best; var b = best
                    while (a > r.first && bend[a - 1] >= still) a--
                    while (b < r.last && bend[b + 1] >= still) b++
                    PullUpMarks.ArmSpan(FormGeom.r(run.t[a], 3), FormGeom.r(run.t[b], 3))
                },
            ),
        )
    }

    /** "rep 2", "reps 2 and 3", "reps 2, 3 and 5"; null when none missed the check. */
    private fun missed(reps: List<FormRep>, id: String): String? {
        val n = reps.filter { r -> r.checks.any { it.id == id && it.ok == false } }.map { it.rep.toString() }
        return when (n.size) {
            0 -> null
            1 -> "rep ${n[0]}"
            else -> "reps ${n.dropLast(1).joinToString()} and ${n.last()}"
        }
    }
}
