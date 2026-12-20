package at.streamdock

import at.streamdock.app.player.LiveRecovery
import at.streamdock.app.player.StallDetector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveWatchTest {
    @Test
    fun wiederverbindenWieAndroid() {
        val r = LiveRecovery(listOf("a", "b"))
        val s1 = r.next("Bild steht")
        assertEquals("a", s1.url); assertEquals(300L, s1.delayMs); assertTrue(s1.message.startsWith("Bild steht"))
        assertEquals(2_000L, r.next("x").delayMs)
        val alt = r.next("x")
        assertEquals("b", alt.url); assertEquals(0L, alt.delayMs); assertEquals(1, r.urlIndex)
        assertEquals("b", r.next("x").url)
        assertEquals("b", r.next("x").url)
        val round1 = r.next("x", canZap = true)
        assertEquals("a", round1.url); assertEquals(5_000L, round1.delayMs); assertTrue("▲/▼" in round1.message)
        repeat(5) { r.next("x") }                       // a, a, Alternative b, b, b
        assertEquals(10_000L, r.next("x").delayMs)
        repeat(30) { r.next("x") }
        assertTrue(r.next("x").delayMs <= 30_000L, "höchstens 30 s Pause")
        r.stable()
        assertEquals(300L, r.next("x").delayMs, "nach stabiler Wiedergabe wieder von vorn")
    }

    @Test
    fun ohneAlternativen() {
        val r = LiveRecovery(listOf("a"))
        r.next("x"); r.next("x")
        val s = r.next("x")
        assertEquals("a", s.url); assertEquals(5_000L, s.delayMs); assertEquals(6_000L, s.showMs)
    }

    @Test
    fun erkenntHaengendeStreams() {
        val d = StallDetector()
        d.reset(0)
        assertEquals(StallDetector.Result.NONE, d.sample(2_000, buffering = true, position = null))
        assertEquals(StallDetector.Result.NONE, d.sample(16_000, buffering = true, position = null))
        assertEquals(StallDetector.Result.BUFFERING, d.sample(18_000, buffering = true, position = null))

        d.reset(20_000)
        var t = 20_000L
        var pos = 0.0
        repeat(10) { t += 2_000; pos += 2.0; assertEquals(StallDetector.Result.NONE, d.sample(t, false, pos)) }
        assertEquals(StallDetector.Result.NONE, d.sample(t + 2_000, false, pos), "Bild steht erst kurz")
        assertEquals(StallDetector.Result.FROZEN, d.sample(t + 14_000, false, pos))

        d.reset(0)
        t = 0; pos = 0.0
        var stable = false
        repeat(20) { t += 2_000; pos += 2.0; if (d.sample(t, false, pos) == StallDetector.Result.STABLE) stable = true }
        assertTrue(stable, "nach 30 s gleichmäßiger Wiedergabe: stabil")

        // kurzes Nachladen zwischendurch ist kein Hänger
        d.reset(0)
        assertEquals(StallDetector.Result.NONE, d.sample(2_000, false, 1.0))
        assertEquals(StallDetector.Result.NONE, d.sample(4_000, true, 1.0))
        assertEquals(StallDetector.Result.NONE, d.sample(6_000, false, 3.0))
    }
}
