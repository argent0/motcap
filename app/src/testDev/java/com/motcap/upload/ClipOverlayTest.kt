package com.motcap.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class ClipOverlayTest {
    @get:Rule val tmp = TemporaryFolder()
    private val stem = "20261216_173742"

    private fun track(area: Double) = """{"area_pct_torso2":$area,"mean_off_pct":4.0,"max_off_pct":-7.3,"path":[[1.0,10,900],[1.1,12,800],[1.2,11,700]]}"""
    private fun leg(rep: Int, dir: String, t0: Double) = """{"rep":$rep,"dir":"$dir","t0":$t0,"t1":${t0 + 1},"shoulders":${track(3.29)},"hips":${track(1.61)}}"""
    private fun json(clip: String = stem, legs: String = leg(1, "up", 1.0) + "," + leg(1, "down", 2.0) + "," + leg(2, "up", 5.0)) =
        """{"schema":"motcap.overlay.v1","clip":"$clip","width":1080,"height":1920,"legs":[$legs]}"""

    /** Answers one request, and hands back what was asked. */
    private fun answer(status: String, body: String, use: (String) -> Unit): String {
        val asked = StringBuilder()
        ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { s ->
            val t = thread {
                s.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (true) { val l = r.readLine(); if (l.isNullOrEmpty()) break; asked.appendLine(l) }
                    c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
            }
            try { use("http://127.0.0.1:${s.localPort}") } finally { t.join(5000) }
        }
        return asked.toString()
    }

    @Test fun readsPathsAndNumbers() {
        val o = ClipOverlay.parse(json(), stem)
        assertEquals("Rep 1 down", o.legs[1].label)
        assertEquals(3.29, o.legs[0].shoulders.area, 0.0)
        assertEquals(-7.3, o.legs[0].hips.maxOff, 0.0)
        assertEquals(listOf(1.1, 12.0, 800.0), o.legs[0].shoulders.at(1.12))
        assertNull(o.legs[0].shoulders.at(3.0))
    }

    @Test fun drawsTheRepBeingPlayed() {
        val o = ClipOverlay.parse(json(), stem)
        assertEquals(listOf(1, 1, 1, 2, 2), listOf(0.0, 1.5, 4.0, 5.0, 60.0).map(o::repAt))
    }

    @Test fun refusesWhatItCannotDraw() {
        for (bad in listOf("", "{}", "<html>", json(clip = "20261216_173743"), json(legs = ""),
            json().replace("overlay.v1", "overlay.v9"), json().replace("[1.0,10,900]", "[1.0,10]"))) {
            assertThrows(bad, IOException::class.java) { ClipOverlay.parse(bad, stem) }
        }
    }

    @Test fun fetchSendsTheKeyAndKeepsACopy() {
        val video = File(tmp.root, "$stem.mp4")
        val asked = answer("200 OK", json()) { base ->
            assertEquals(3, ClipOverlay.fetch(base, video) { it.setRequestProperty("X-Motcap-Key", "abc") }.legs.size)
        }
        assertTrue(asked, asked.startsWith("GET /results/$stem/overlay.json "))
        assertTrue(asked, asked.contains("X-Motcap-Key: abc"))
        assertEquals(3, ClipOverlay.load(video)!!.legs.size)
    }

    @Test fun failedFetchKeepsTheOldCopy() {
        val video = File(tmp.root, "$stem.mp4")
        ClipOverlay.file(video).writeText(json())
        for ((status, body, why) in listOf(
            Triple("404 Not Found", "{}", ClipOverlay.NONE_YET), Triple("401 Unauthorized", "{}", ClipUpload.NOT_PAIRED),
            Triple("200 OK", "{}", "can't be read"))) {
            answer(status, body) { base ->
                val e = assertThrows(IOException::class.java) { ClipOverlay.fetch(base, video) {} }
                assertTrue(e.message, e.message!!.contains(why))
            }
        }
        assertEquals(3, ClipOverlay.load(video)!!.legs.size)
        assertFalse(File(tmp.root, "$stem.overlay.json.tmp").exists())
    }
}
