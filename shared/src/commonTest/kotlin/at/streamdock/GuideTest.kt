package at.streamdock

import at.streamdock.app.data.Guide
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.sys.localMillis
import at.streamdock.app.sys.localTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuideTest {
    @Test
    fun ausschnitt() {
        val list = (0 until 10).map { EpgEntry("Sendung $it", it * 100L, it * 100L + 100) }
        assertEquals(2..6, Guide.window(list, 300, 600))
        assertEquals(0..1, Guide.window(list, -500, 50))
        assertEquals(9..9, Guide.window(list, 5_000, 6_000))        // alles vorbei: die letzte bleibt erreichbar
        assertEquals(0..0, Guide.window(list, -900, -500))
        assertEquals(0..0, Guide.window(listOf(EpgEntry("ohne Ende", 0, 0)), 1_000, 2_000))
        assertTrue(Guide.window(emptyList(), 0, 10).isEmpty())
    }

    @Test
    fun hauptabend() {
        val now = localMillis(2026, 12, 31, 21, 0)
        val today = localTime(Guide.evening(now = now) * 1000)
        assertEquals(listOf(2026, 12, 31, 20, 15), listOf(today.year, today.month, today.day, today.hour, today.minute))
        val next = localTime(Guide.evening(1, now) * 1000)
        assertEquals(listOf(2027, 1, 1, 20, 15), listOf(next.year, next.month, next.day, next.hour, next.minute))
    }
}
