package at.streamdock

import at.streamdock.app.player.ChannelNumber
import at.streamdock.app.player.SleepTimer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerAidsTest {
    @Test
    fun channelNumber() {
        val n = ChannelNumber()
        // 10 Sender: „1“ könnte noch 10 werden, „2“ nicht mehr
        assertFalse(n.add(1, 10)); assertEquals(0, n.index(10))
        assertTrue(n.add(0, 10)); assertEquals(9, n.index(10))
        n.clear(); assertEquals("", n.typed); assertNull(n.index(10))
        assertTrue(n.add(2, 10)); assertEquals(1, n.index(10)); n.clear()
        // 9 Sender: jede Ziffer schaltet gleich um
        assertTrue(n.add(1, 9)); n.clear()
        // Nummer, die es nicht gibt
        assertFalse(n.add(1, 12)); assertTrue(n.add(5, 12)); assertNull(n.index(12)); n.clear()
        // lange Liste
        assertFalse(n.add(1, 2000)); assertFalse(n.add(9, 2000)); assertFalse(n.add(9, 2000)); assertTrue(n.add(9, 2000)); assertEquals(1998, n.index(2000))
    }

    @Test
    fun sleepTimer() {
        var now = 5_000L
        val t = SleepTimer { now }
        assertNull(t.left()); assertEquals(SleepTimer.Event.NONE, t.check(true))
        t.start(30)
        assertEquals(30, t.left()); assertEquals(30, t.chosen)
        now += 10 * 60_000 + 1
        assertEquals(20, t.left()); assertEquals(SleepTimer.Event.NONE, t.check(true))
        now += 19 * 60_000
        assertEquals(1, t.left()); assertEquals(SleepTimer.Event.SOON, t.check(true)); assertEquals(SleepTimer.Event.NONE, t.check(true))
        now += 60_000
        assertEquals(SleepTimer.Event.OVER, t.check(true)); assertEquals(SleepTimer.Event.NONE, t.check(true)); assertNull(t.left())
        // abgelaufen, während nichts lief: Das Nächste, was man einschaltet, läuft trotzdem
        t.start(15); now += 20 * 60_000
        assertEquals(SleepTimer.Event.NONE, t.check(false)); assertNull(t.left()); assertEquals(SleepTimer.Event.NONE, t.check(true))
        t.start(60); t.off(); assertNull(t.left()); assertNull(t.chosen)
    }
}
