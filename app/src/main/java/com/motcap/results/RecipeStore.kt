package com.motcap.results

import android.content.Context
import com.motcap.analysis.FormRecipe
import com.motcap.diag.FieldLog
import java.io.File
import java.security.MessageDigest

/**
 * Form recipes on the phone: `files/recipes/<id>.form.json`, fetched from the receiver
 * (Clips › Receiver › Update recipes). Each one is a drill in the camera's picker and is
 * judged offline by the analysis module's FormEngine.
 */
object RecipeStore {
    @Volatile private var dir: File? = null

    fun init(context: Context) {
        dir = File(context.filesDir, "recipes").also { it.mkdirs() }
    }

    fun fileFor(id: String): File? = dir?.let { File(it, "$id.form.json") }

    /** Every valid recipe, by name; broken files are logged and skipped. */
    fun all(): List<FormRecipe> = dir?.listFiles { f -> f.name.endsWith(".form.json") }.orEmpty()
        .mapNotNull { f ->
            runCatching { FormRecipe.fromJson(f.readText()) }
                .onFailure { FieldLog.w("recipes", "skipping ${f.name}: ${it.message}") }
                .getOrNull()?.takeIf { f.name == "${it.id}.form.json" }
        }
        .sortedBy { it.name.lowercase() }

    fun load(id: String): FormRecipe? = fileFor(id)?.takeIf { it.exists() }
        ?.let { runCatching { FormRecipe.fromJson(it.readText()) }.getOrNull() }

    /** SHA-256 of the stored file, to skip downloads of unchanged recipes; null if absent. */
    fun sha256(id: String): String? = fileFor(id)?.takeIf { it.exists() }?.let { f ->
        MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    }

    /** Validate and store (atomically) a recipe's JSON; returns it, or throws why not. */
    fun save(text: String): FormRecipe {
        val r = FormRecipe.fromJson(text)
        val f = fileFor(r.id) ?: error("recipe store not initialised")
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) error("could not write ${f.name}")
        return r
    }
}
