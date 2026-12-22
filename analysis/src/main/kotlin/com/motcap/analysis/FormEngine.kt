package com.motcap.analysis

import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Runs a [FormRecipe] on a clip's pose: measures every frame, finds reps (or the hold),
 * judges each check and writes the same [FormMetrics] the coded form drills give.
 */
object FormEngine {
    /** Names that take the recipe's side; `mid_<name>` averages left and right. */
    val SIDED = setOf("shoulder", "elbow", "wrist", "hip", "knee", "ankle", "heel", "foot_index", "ear", "eye",
        "pinky", "index", "thumb", "eye_inner", "eye_outer")
    val CENTRAL = setOf("nose", "mouth_left", "mouth_right") +
        SIDED.flatMap { listOf("left_$it", "right_$it") }

    fun isPointName(p: String) = p in SIDED || p in CENTRAL || (p.startsWith("mid_") && p.removePrefix("mid_") in SIDED)

    private class Pt(val track: Track, val vis: FloatArray)

    fun analyze(pose: PoseFile, recipe: FormRecipe, cameraDown: DoubleArray? = null): FormMetrics {
        recipe.validate()
        val tr = pose.toTracks()
        val n = tr.t.size
        val fs = tr.fps
        val vis = FormGeom.visibility(pose)
        val down = FormGeom.downInImage(cameraDown)
        val up = doubleArrayOf(-down[0], -down[1])
        val torsoPx = Body.torsoPx(tr) ?: throw AnalysisError("shoulders or hips not found")

        fun point(name: String, side: String): Pt {
            fun raw(full: String) = Pt(tr.landmarks[full] ?: Track.empty(n), vis[full] ?: FloatArray(n))
            return when {
                name.startsWith("mid_") -> {
                    val a = raw("left_${name.removePrefix("mid_")}"); val b = raw("right_${name.removePrefix("mid_")}")
                    Pt(FormGeom.mid(a.track, b.track), FloatArray(n) { minOf(a.vis[it], b.vis[it]) })
                }
                name in SIDED -> raw("${side}_$name")
                else -> raw(name)
            }
        }

        val sided = recipe.measures.values.any { m -> m.points.any { it in SIDED } }
        val side = when (recipe.side) {
            "near" -> {
                val names = recipe.measures.values.flatMap { it.points }.filter { it in SIDED }.distinct()
                fun score(s: String) = names.sumOf { vis["${s}_$it"]?.average() ?: 0.0 }
                if (score("left") >= score("right")) "left" else "right"
            }
            else -> recipe.side
        }

        fun measureSide(m: MeasureSpec, s: String): DoubleArray {
            val pts = m.points.map { point(it, s) }
            val ok = BooleanArray(n) { i ->
                pts.all { p -> p.track.isFinite(i) && p.vis[i] >= m.minVisibility && (!m.inFrame || PikePushUp.inFrame(pose, p.track, i)) }
            }
            val (a, b) = pts[0].track to pts[1].track
            return when (m.kind) {
                "angle" -> Signals.hingeAngleDeg(b, a, pts[2].track).also { x -> for (i in 0 until n) if (!ok[i]) x[i] = Double.NaN }
                "vs_vertical" -> DoubleArray(n) { i -> if (ok[i]) FormGeom.angleTo(a, b, if (m.ref == "up") up else down, i) else Double.NaN }
                "elevation" -> {
                    val len = DoubleArray(n) { i -> if (ok[i]) hypot(b.x[i] - a.x[i], b.y[i] - a.y[i]) else Double.NaN }
                    val l95 = percentile(len.filter { it.isFinite() }, 95.0)
                    DoubleArray(n) { i ->
                        if (!ok[i] || !(l95 > 0)) Double.NaN else {
                            val drop = (b.x[i] - a.x[i]) * down[0] + (b.y[i] - a.y[i]) * down[1]
                            Math.toDegrees(acos((drop / l95).coerceIn(-1.0, 1.0)))
                        }
                    }
                }
                "along_gravity" -> DoubleArray(n) { i ->
                    if (ok[i]) ((b.x[i] - a.x[i]) * down[0] + (b.y[i] - a.y[i]) * down[1]) / torsoPx else Double.NaN }
                "across_gravity" -> DoubleArray(n) { i ->
                    if (ok[i]) ((b.x[i] - a.x[i]) * down[1] - (b.y[i] - a.y[i]) * down[0]) / torsoPx else Double.NaN }
                else -> throw AnalysisError("unknown measure kind ${m.kind}")
            }
        }

        val raw = HashMap<String, DoubleArray>()
        val values = recipe.measures.mapValues { (key, m) ->
            val r = if (recipe.side == "both" && m.points.any { it in SIDED }) {
                val l = measureSide(m, "left"); val rr = measureSide(m, "right")
                DoubleArray(n) { i ->
                    val v = listOf(l[i], rr[i]).filter { it.isFinite() }
                    when {
                        v.isEmpty() -> Double.NaN
                        m.combine == "min" -> v.min()
                        m.combine == "mean" -> v.average()
                        else -> v.max()
                    }
                }
            } else measureSide(m, side)
            raw[key] = r
            if (m.lpfHz > 0) FormGeom.smooth(r, m.lpfHz, fs) else r
        }

        val half = (0.2 * fs).roundToInt().coerceAtLeast(1)
        fun activeAt(i: Int) = recipe.active.all { b ->
            val v = FormGeom.nanMedian(values.getValue(b.measure), i - 2, i + 2)
            v.isFinite() && (b.min == null || v >= b.min) && (b.max == null || v <= b.max)
        }

        // Spans to judge: one per rep, or the active hold.
        class Span(val i0: Int, val key: Int, val i1: Int)
        var detect: DoubleArray? = null
        val spans: List<Span> = recipe.reps?.let { rs ->
            val sig = FormGeom.smooth(raw.getValue(rs.measure), rs.lpfHz, fs).also { detect = it }
            val isMin = rs.key == "min"
            val finite = sig.filter { it.isFinite() }
            val rest = percentile(finite, if (isMin) 75.0 else 25.0)
            val keys = FindPeaks.find(DoubleArray(n) { if (isMin) -sig[it] else sig[it] }, maxOf(1.0, fs * rs.minGapS), rs.minRange)
                .filter { k ->
                    val v = sig[k]
                    (rs.keyBeyond == null || (if (isMin) v <= rs.keyBeyond else v >= rs.keyBeyond)) &&
                        (rs.beyondRest == null || (if (isMin) v <= rest - rs.beyondRest else v >= rest + rs.beyondRest)) &&
                        activeAt(k)
                }
            val win = (rs.maxHalfS * fs).roundToInt()
            keys.mapIndexed { k, p ->
                val lo = maxOf(p - win, if (k > 0) keys[k - 1] else 0)
                val hi = minOf(p + win, if (k + 1 < keys.size) keys[k + 1] else n - 1)
                fun back(level: Double) = if (isMin) { i: Int -> sig[i] >= level } else { i: Int -> sig[i] <= level }
                val (lvBefore, lvAfter) = if (rs.boundRef == "rest") {
                    val lv = if (isMin) rest - rs.boundMargin else rest + rs.boundMargin
                    lv to lv
                } else if (isMin) {
                    FormGeom.nanMax(sig, lo, p) - rs.boundMargin to FormGeom.nanMax(sig, p, hi) - rs.boundMargin
                } else {
                    FormGeom.nanMin(sig, lo, p) + rs.boundMargin to FormGeom.nanMin(sig, p, hi) + rs.boundMargin
                }
                val i0 = (p downTo lo).firstOrNull(back(lvBefore)) ?: lo
                val i1 = (p..hi).firstOrNull(back(lvAfter)) ?: hi
                Span(i0, p, i1)
            }
        } ?: run {
            val act = (0 until n).filter { i -> recipe.measures.keys.any { values.getValue(it)[i].isFinite() } && activeAt(i) }
            if (act.isEmpty()) emptyList() else listOf(Span(act.first(), (act.first() + act.last()) / 2, act.last()))
        }

        val repMeasure = recipe.reps?.measure
        val reps = spans.mapIndexed { k, s ->
            val keyVal = repMeasure?.let { raw.getValue(it) }
            val extreme = keyVal?.let { if (recipe.reps!!.key == "min") FormGeom.nanMin(it, s.i0, s.i1) else FormGeom.nanMax(it, s.i0, s.i1) }
            val zone = if (keyVal != null && extreme != null && extreme.isFinite())
                (s.i0..s.i1).filter { keyVal[it].isFinite() && kotlin.math.abs(keyVal[it] - extreme) <= 10.0 } else emptyList()
            val pre = (2 * (fs * 0.5).roundToInt()).coerceAtLeast(2)
            val checks = recipe.checks.map { c ->
                val m = recipe.measures.getValue(c.measure)
                val x = values.getValue(c.measure)
                val idx: List<Int> = when (c.at) {
                    "key" -> if (recipe.reps == null) (s.i0..s.i1).toList() else (s.key - half..s.key + half).toList()
                    "rep" -> (s.i0..s.i1).toList()
                    "after_key" -> (s.key..s.i1 + 2 * half).toList()
                    "top_zone" -> zone
                    else -> (s.i0 - pre..s.i0).toList()
                }.filter { it in 0 until n }
                val v = idx.map { x[it] }.filter { it.isFinite() }
                val value = when {
                    c.stat == "duration" -> if (idx.isEmpty()) Double.NaN else tr.t[idx.last()] - tr.t[idx.first()]
                    v.isEmpty() -> Double.NaN
                    c.stat == "min" -> v.min()
                    c.stat == "max" -> v.max()
                    c.stat == "mean" -> v.average()
                    c.stat == "range" -> v.max() - v.min()
                    c.stat == "drop" -> FormGeom.nanMedian(x, s.i0 - pre, s.i0) - v.min()
                    else -> Num.median(v.toDoubleArray())
                }
                val unit = c.unit ?: if (c.stat == "duration") "s" else if (m.kind.endsWith("gravity")) " torso" else "°"
                val places = if (c.unit == null && m.kind.endsWith("gravity") && c.places == 0) 2 else c.places
                if (c.min == null && c.max == null) FormGeom.info(c.id, c.label, value, unit, places)
                else {
                    val target = listOfNotNull(c.min?.let { "≥ ${fmt(it)}${if (unit == "°") "°" else ""}" },
                        c.max?.let { "≤ ${fmt(it)}${if (unit == "°") "°" else ""}" }).joinToString(", ")
                    FormGeom.check(c.id, c.label, value, target,
                        { (c.min == null || it >= c.min) && (c.max == null || it <= c.max) }, unit, places)
                }
            }
            val tempo = recipe.reps?.let { rs ->
                listOf(FormGeom.info("in_s", rs.tempoLabels[0], tr.t[s.key] - tr.t[s.i0], "s"),
                    FormGeom.info("out_s", rs.tempoLabels[1], tr.t[s.i1] - tr.t[s.key], "s"))
            }.orEmpty()
            FormRep(k + 1, FormGeom.r(tr.t[s.i0], 3), FormGeom.r(tr.t[s.key], 3), FormGeom.r(tr.t[s.i1], 3), checks + tempo)
        }

        val summary = FormGeom.summarize(reps)
        val cues = FormGeom.cues(summary, recipe.checks.filter { it.cue != null }.associate { it.id to it.cue!! })
        val chartKey = recipe.chart ?: repMeasure ?: recipe.checks.first().measure
        val chartVals = if (chartKey == repMeasure && detect != null) detect!! else values.getValue(chartKey)
        val notes = buildList {
            if (reps.isEmpty()) add(if (recipe.reps != null) "No reps found" else "The exercise was not seen (no frame met the active bounds)")
            for (s in summary) if (reps.isNotEmpty() && s.nMeasured == 0 && s.target.isNotEmpty()) add("${s.label} not measured: joints out of shot or hidden")
            addAll(recipe.notes)
            if (cameraDown == null) add("No gravity reading: assumed a level camera")
        }
        return FormMetrics(
            exercise = recipe.id, side = if (!sided) "none" else if (recipe.side == "both") "both" else side,
            reps = reps, summary = summary, cues = cues,
            series = FormGeom.series(chartKey, tr.t, chartVals, recipe.chartRef),
            notes = notes, recipe = recipe.id, recipeRev = recipe.rev,
        )
    }

    private fun fmt(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else v.toString()

    internal fun percentile(v: List<Double>, p: Double): Double {
        if (v.isEmpty()) return Double.NaN
        val s = v.sorted()
        val pos = p / 100.0 * (s.size - 1)
        val lo = pos.toInt(); val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }
}
