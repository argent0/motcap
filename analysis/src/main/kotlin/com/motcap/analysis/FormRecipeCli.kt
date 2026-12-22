package com.motcap.analysis

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.system.exitProcess

/**
 * Desktop runner for the phone's form engine, for `tools/agent/recipe_tool.py`:
 *
 *     ./gradlew -q :analysis:formRecipe --args="RECIPE.form.json CLIP.pose.json [CLIP.json]"
 *     ./gradlew -q :analysis:formRecipe --args="--validate RECIPE.form.json"
 *
 * Prints the [FormMetrics] JSON on stdout. Gravity comes from the sidecar's
 * `gravity.summary.image_down` when given; exit 2 on a bad recipe or clip.
 */
fun main(args: Array<String>) {
    if (args.size == 2 && args[0] == "--validate") {
        try {
            val r = FormRecipe.fromJson(File(args[1]).readText())
            println("ok ${r.id} rev ${r.rev}: ${r.measures.size} measures, ${r.checks.size} checks" + if (r.reps != null) ", reps on ${r.reps.measure}" else ", hold")
            return
        } catch (e: Exception) {
            System.err.println("error: ${e.message}")
            exitProcess(2)
        }
    }
    if (args.size !in 2..3) {
        System.err.println("usage: formRecipe RECIPE.form.json CLIP.pose.json [CLIP.json]")
        exitProcess(64)
    }
    try {
        val recipe = FormRecipe.fromJson(File(args[0]).readText())
        val pose = PoseFile.fromJson(File(args[1]).readText())
        val down = args.getOrNull(2)?.let { sidecarDown(File(it).readText()) }
        val m = FormEngine.analyze(pose, recipe, down)
        println(Json { prettyPrint = true; encodeDefaults = true; explicitNulls = false }.encodeToString(FormMetrics.serializer(), m))
    } catch (e: Exception) {
        System.err.println("error: ${e.message}")
        exitProcess(2)
    }
}

/** Gravity-down in the image from a motcap sidecar's summary; null when it has none. */
fun sidecarDown(text: String): DoubleArray? = runCatching {
    val d = Json.parseToJsonElement(text).jsonObject["gravity"]!!.jsonObject["summary"]!!.jsonObject["image_down"]!!.jsonArray
    doubleArrayOf(d[0].jsonPrimitive.doubleOrNull!!, d[1].jsonPrimitive.doubleOrNull!!, 0.0)
}.getOrNull()
