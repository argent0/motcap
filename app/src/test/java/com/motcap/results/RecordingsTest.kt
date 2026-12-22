package com.motcap.results

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class RecordingsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun touch(rel: String, text: String = "x"): File =
        File(tmp.root, rel).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun listsVideosAndPhotosButNotTheirAnalysisFiles() {
        // An old clip with its analysis, as on the phone today.
        for (ext in listOf("mp4", "json", "pose.json", "results.json", "sent.json")) touch("sessions/2026-12-21/20261221_183643.$ext")
        touch("sessions/2026-12-22/20261222_101500.jpg"); touch("sessions/2026-12-22/20261222_101500.json")
        touch("sessions/2026-12-22/20261222_093000.mp4")
        val all = Recordings.list(tmp.root)
        assertEquals(listOf("20261222_101500", "20261222_093000", "20261221_183643"), all.map { it.stem })
        assertTrue(all[0] is Capture.Photo)
        assertTrue(all[1] is Capture.Video && all[2] is Capture.Video)
        // The video keeps pointing at its analysis files.
        val old = (all[2] as Capture.Video).clip
        assertTrue(old.poseFile.exists() && old.resultsFile.exists() && old.sidecarFile.exists())
    }

    @Test fun groupsByDayNewestFirst() {
        touch("sessions/2026-12-20/20261220_080000.mp4")
        touch("sessions/2026-12-22/20261222_093000.mp4")
        touch("sessions/2026-12-22/20261222_101500.jpg")
        touch("sessions/2026-12-22/20261222_101500_2.jpg")
        touch("sessions/2026-12-21/20261221_183643.mp4")
        val days = Recordings.byDay(Recordings.list(tmp.root))
        assertEquals(listOf(LocalDate.of(2026, 12, 22), LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 20)), days.map { it.date })
        assertEquals(listOf("20261222_101500_2", "20261222_101500", "20261222_093000"), days[0].captures.map { it.stem })
        assertEquals("1 video · 2 photos", Recordings.countLabel(days[0].captures))
        assertEquals("1 video", Recordings.countLabel(days[1].captures))
    }

    @Test fun dateComesFromTheNameThenTheFolder() {
        assertEquals(LocalDateTime.of(2026, 12, 21, 18, 36, 43), Recordings.takenAt(File("/x/2026-12-21/20261221_183643_2.mp4")))
        // A file renamed by hand still lands under its session day.
        assertEquals(LocalDateTime.of(2026, 11, 25, 0, 0), Recordings.takenAt(File("/x/2026-11-25/pull ups.mp4")))
    }

    @Test fun dayLabels() {
        val today = LocalDate.of(2026, 12, 22)
        assertEquals("Today", Recordings.dayLabel(today, today))
        assertEquals("Yesterday", Recordings.dayLabel(LocalDate.of(2026, 12, 21), today))
        assertEquals("Sun 20 Dec 2026", Recordings.dayLabel(LocalDate.of(2026, 12, 20), today))
    }

    @Test fun noSessionsFolderMeansNoRecordings() {
        assertEquals(emptyList<Day>(), Recordings.byDay(Recordings.list(tmp.root)))
    }
}
