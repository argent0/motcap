package com.motcap.analysis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.zip.GZIPInputStream

/** Field-trip pose fixtures (`/form/<stem>.json.gz`) and the example form recipes. */
object FormFixtures {
    class Clip(val pose: PoseFile, val down: DoubleArray?)

    fun clip(stem: String): Clip {
        val text = GZIPInputStream(FormFixtures::class.java.getResourceAsStream("/form/$stem.json.gz")!!).readBytes().decodeToString()
        val o = Json.parseToJsonElement(text).jsonObject
        val pose = PoseFile.fromJson(o["pose"].toString())
        val d = o["gravity_summary"]?.let { runCatching { it.jsonObject["image_down"]!!.jsonArray }.getOrNull() }
            ?.map { it.jsonPrimitive.doubleOrNull ?: 0.0 }
        return Clip(pose, d?.let { doubleArrayOf(it[0], it[1], 0.0) })
    }

    /** tools/agent/examples, found from the module directory tests run in. */
    fun example(id: String): FormRecipe {
        val f = listOf(File("../tools/agent/examples/$id.form.json"), File("tools/agent/examples/$id.form.json")).first { it.exists() }
        return FormRecipe.fromJson(f.readText())
    }
}
