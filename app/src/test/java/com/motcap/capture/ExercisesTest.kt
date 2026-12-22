package com.motcap.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExercisesTest {
    @Test fun pickerOffersEveryRecordableDrillOnce() {
        val offered = Exercises.ALL.map { it.drill }
        assertEquals(offered.size, offered.toSet().size)
        // RECIPE is offered once per recipe, NONE is the Capture mode: neither is a row of its own.
        assertEquals(Drill.entries.toSet() - Drill.RECIPE - Drill.NONE, offered.toSet())
    }

    @Test fun formChecksComeFirst() {
        assertEquals(Exercises.Group.FORM, Exercises.ALL.first().group)
        val groups = Exercises.ALL.map { it.group.ordinal }
        assertEquals(groups.sorted(), groups)
    }

    @Test fun suggestedViewsMatchHowTheDrillsAreFilmed() {
        assertEquals(CameraView.SIDE, Exercises.suggestedView(Drill.PIKE_PUSH_UP))
        assertEquals(CameraView.TOWARD, Exercises.suggestedView(Drill.RING_LEG_RAISE))
        assertEquals(CameraView.TOWARD, Exercises.suggestedView(Drill.RING_CIRCLES))
        assertEquals(CameraView.BACK, Exercises.suggestedView(Drill.PULL_UP))
        assertEquals(CameraView.TOWARD, Exercises.viewOf("toward"))
        assertEquals(null, Exercises.viewOf("overhead"))
    }

    /**
     * New exercise clips leave the phone only when Send is tapped: nothing in the app enqueues
     * an upload outside the Send dialogs (no auto-send after the pose job, on any network).
     */
    @Test fun uploadsAreOnlyQueuedFromTheSendDialogs() {
        // Unit tests run in the app module's folder.
        val src = File("src").absoluteFile
        assertTrue(src.path, File(src, "main").isDirectory)
        val callers = src.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.name.endsWith("Test.kt") }
            .filter { f -> f.readText().contains("ClipUpload.enqueue(") }
            .map { it.name }.toSet()
        assertEquals(setOf("SendDialog.kt", "SendManyDialog.kt"), callers)
        val all = src.walkTopDown().filter { it.isFile && it.extension == "kt" && !it.name.endsWith("Test.kt") }.joinToString("\n") { it.readText() }
        assertFalse("autoSend is back", all.contains("autoSend" + "("))
    }
}
