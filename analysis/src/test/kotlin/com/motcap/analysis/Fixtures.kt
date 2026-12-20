package com.motcap.analysis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import kotlin.math.abs
import kotlin.math.max

/** Loads parity fixtures written by tools/export_parity_fixtures.py. */
object Fixtures {
    fun load(path: String): JsonObject {
        val text = Fixtures::class.java.getResource("/parity/$path")?.readText()
            ?: error("missing fixture parity/$path — run tools/export_parity_fixtures.py")
        return Json.parseToJsonElement(text).jsonObject
    }

    fun list(dir: String): List<String> {
        val url = Fixtures::class.java.getResource("/parity/$dir") ?: error("missing fixture dir parity/$dir")
        return java.io.File(url.toURI()).list()!!.filter { it.endsWith(".json") }.sorted()
    }

    fun doubles(e: JsonElement): DoubleArray =
        e.jsonArray.map { if (it is JsonNull) Double.NaN else it.jsonPrimitive.doubleOrNull ?: Double.NaN }.toDoubleArray()

    fun ints(e: JsonElement): IntArray = e.jsonArray.map { it.jsonPrimitive.content.toInt() }.toIntArray()

    operator fun JsonObject.invoke(key: String): JsonElement = this[key] ?: error("fixture missing $key")
    fun JsonElement.d(): Double? = (this as? JsonNull)?.let { null } ?: jsonPrimitive.doubleOrNull
    fun JsonElement.i(): Int = jsonPrimitive.content.toInt()
    fun JsonElement.b(): Boolean = jsonPrimitive.booleanOrNull ?: error("not a boolean: $this")
    fun JsonElement.s(): String = jsonPrimitive.content
    fun JsonElement.obj(): JsonObject = jsonObject
    fun JsonElement.arr(): JsonArray = jsonArray

    /** Element-wise compare with a tolerance relative to the series' magnitude; NaN must match NaN. */
    fun assertClose(what: String, want: DoubleArray, got: DoubleArray, rel: Double = 1e-9, abs0: Double = 1e-9) {
        assertEquals("$what: length", want.size, got.size)
        val scale = max(1.0, want.filter { it.isFinite() }.maxOfOrNull { abs(it) } ?: 1.0)
        for (i in want.indices) {
            if (want[i].isNaN() || got[i].isNaN()) {
                if (want[i].isNaN() != got[i].isNaN()) fail("$what[$i]: want ${want[i]}, got ${got[i]}")
                continue
            }
            val err = abs(want[i] - got[i])
            if (err > abs0 + rel * scale) fail("$what[$i]: want ${want[i]}, got ${got[i]} (err $err)")
        }
    }

    /** `{"t": [...], "fps": f, "tracks": {name: [[x, y] | null, ...]}}` → [PoseTracks]. */
    fun tracks(fx: JsonObject): PoseTracks {
        val t = doubles(fx("t"))
        val map = fx("tracks").obj().mapValues { (_, pts) ->
            val list = pts.arr()
            Track(
                DoubleArray(list.size) { if (list[it] is JsonNull) Double.NaN else list[it].arr()[0].d() ?: Double.NaN },
                DoubleArray(list.size) { if (list[it] is JsonNull) Double.NaN else list[it].arr()[1].d() ?: Double.NaN },
            )
        }
        return PoseTracks(t, fx("fps").d()!!, map)
    }

    fun paramsFrom(p: JsonObject) = ExtremaParams(
        minProminence = p("min_prominence").d()!!,
        minRepS = p("min_rep_s").d()!!,
        minAscentS = p("min_ascent_s").d()!!,
        minDescentS = p("min_descent_s").d()!!,
        lpfHz = p("lpf_hz").d()!!,
        motionStartEnabled = p("motion_start_enabled").b(),
        motionVelFrac = p("motion_vel_frac").d()!!,
        motionHoldS = p("motion_hold_s").d()!!,
        workingMinDeg = p("working_min_deg").d(),
        workingGateMetric = p("working_gate_metric").s(),
        workingMinFracTorso = p("working_min_frac_torso").d()!!,
        workingFallbackPx = p("working_fallback_px").d()!!,
    )
}
