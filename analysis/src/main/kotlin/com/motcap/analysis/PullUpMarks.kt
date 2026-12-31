package com.motcap.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the pull-up checks need to be drawn on the video. Heights are image rows in pose pixels, down is plus. */
@Serializable
data class PullUpMarks(
    /** Where the shoulder was at the top of the highest rep. It says nothing about the bar. */
    @SerialName("top_y") val topY: Double,
    /** Where the shoulder has to get to for the height check. */
    @SerialName("limit_y") val limitY: Double,
    /** Per rep, while the arm was straight before the pull, or as straight as it got; null when it could not be seen. */
    val arms: List<ArmSpan?>,
) {
    @Serializable
    data class ArmSpan(val t0: Double, val t1: Double)

    /** A verdict to show now. */
    data class Verdict(val text: String, val ok: Boolean)

    /** What to draw at one moment; [lines] are the two height lines. */
    data class Now(val lines: Boolean, val arm: Verdict?, val height: Verdict?)

    companion object {
        /** The lines come up this long before the first pull. */
        private const val LEAD_S = 1.0
        /** The height's verdict stays at least this long. */
        private const val SHOW_S = 0.8

        /** Verdicts come when the rep earns them, not before: the arm while straight, the height at the top. */
        fun at(form: FormMetrics, t: Double): Now? {
            val m = form.marks ?: return null
            if (form.reps.isEmpty()) return null
            val armRep = form.reps.indices.lastOrNull { i -> m.arms.getOrNull(i)?.let { t >= it.t0 && t <= it.t1 } == true }
            val topRep = form.reps.lastOrNull { t >= it.tKey && t <= maxOf(it.tKey + SHOW_S, it.t1) }
            return Now(
                // One rep has nothing to be compared with, so no lines.
                lines = form.reps.size > 1 && t >= form.reps.first().t0 - LEAD_S && t <= form.reps.last().t1,
                arm = armRep?.let { verdict(form.reps[it], "arms") { v, ok -> if (ok) "$v° OK" else "$v°: bent" } },
                height = topRep?.let { verdict(it, "height") { v, ok -> if (ok) "Height $v% OK" else "Height $v%: short" } },
            )
        }

        private fun verdict(rep: FormRep, id: String, text: (Int, Boolean) -> String): Verdict? {
            val c = rep.checks.firstOrNull { it.id == id } ?: return null
            val ok = c.ok ?: return null
            return Verdict(text((c.value ?: return null).toInt(), ok), ok)
        }
    }
}
