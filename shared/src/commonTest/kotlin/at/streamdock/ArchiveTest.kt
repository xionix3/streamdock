package at.streamdock

import at.streamdock.app.data.Archive
import at.streamdock.app.data.ArchiveShow
import at.streamdock.app.data.PastShow
import at.streamdock.app.player.ArchiveTrack
import at.streamdock.core.Catchup
import at.streamdock.core.M3uParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Vergangene Sendungen: Zeiten des Anbieters, Adressen und Spulen auch dort, wo er es nicht kann. */
class ArchiveTest {
    private val abend = 1_798_485_300L                       // 28. 12. 2026, 19:15 Uhr Weltzeit = 20:15 in Wien

    @Test
    fun zeiten() {
        assertEquals(abend, Archive.parse("2026-12-28 19:15:00"))
        assertEquals(listOf(2026, 12, 28, 19, 15, 0), Archive.parts(abend).toList())
        assertEquals("2026-12-28:20-15", Archive.stamp(abend, 3600))
        assertEquals("2026-12-29:00-05", Archive.stamp(abend + 230 * 60, 3600))
        assertNull(Archive.parse(null)); assertNull(Archive.parse("")); assertNull(Archive.parse("0000-00-00 00:00:00")); assertNull(Archive.parse("99999999999999"))
        // Jeder Tag über Schaltjahre und Jahrhunderte hinweg: hin und zurück
        var t = Archive.parse("1999-12-31 23:59:59")!!
        var last = intArrayOf(1999, 12, 30)
        while (t < Archive.parse("2101-01-02 00:00:00")!!) {
            val p = Archive.parts(t)
            assertEquals(t, Archive.parse("${p[0]}-${p[1]}-${p[2]} ${p[3]}:${p[4]}:${p[5]}"))
            val next = p[2] == last[2] + 1 && p[1] == last[1] || p[2] == 1 && (p[1] == last[1] + 1 || p[1] == 1 && p[0] == last[0] + 1)
            assertTrue(next, "${last.toList()} -> ${p.toList()}")
            last = p
            t += 86_400
        }
    }

    @Test
    fun uhrDesAnbieters() {
        assertEquals(3600, Archive.shift("2026-12-28 20:15:00", abend))
        assertEquals(3600, Archive.shift("2026-12-28 20:14:07", abend))          // seine Uhr geht nicht ganz genau
        assertEquals(-5 * 3600, Archive.shift("2026-12-28 14:15:00", abend))
        assertEquals(5 * 3600 + 1800, Archive.shift("2026-12-29 00:45:00", abend))
        assertEquals(0, Archive.shift("2026-12-28 19:15:00", abend))
        assertNull(Archive.shift("2026-12-20 19:15:00", abend)); assertNull(Archive.shift(null, abend)); assertNull(Archive.shift("2026-12-28 19:15:00", 0))
    }

    @Test
    fun auswahl() {
        fun show(title: String, start: Long, minutes: Int = 30) = PastShow(title, start, start + minutes * 60)
        val list = Archive.usable(listOf(show("alt", abend - 4 * 86_400), show("vorhin", abend - 7200), show("jetzt", abend - 600), show("jetzt", abend - 600),
            show("", abend - 9000), show("kommt", abend + 60)), 3, abend)
        assertEquals(listOf("jetzt", "vorhin"), list.map { it.title })
        assertTrue(list[0].running(abend)); assertFalse(list[1].running(abend))
        val hours = Archive.hours(2, abend)
        assertEquals(48, hours.size)
        assertTrue(hours[0].start <= abend && hours[0].end > abend)
        assertEquals(hours[1].end, hours[0].start)
    }

    private fun track(start: Long, minutes: Int, now: () -> Long, ext: String = "ts", form: Int = 0, onForm: (Int) -> Unit = {}) = ArchiveTrack(
        ArchiveShow(start, start + minutes * 60, start + minutes * 60, form, null, onForm) { from, m -> listOf("$from+$m.$ext", "$from+$m.zweite.ts") }, now)

    /** Anbieter ohne Spulen: neu verbinden ab der Minute, und immer in die gewünschte Richtung. */
    @Test
    fun spulenOhneHilfe() {
        val t = track(abend, 90, { abend + 86_400 })
        assertEquals(0L, t.open(0)); assertEquals("$abend+90.ts", t.url); assertFalse(t.seekable)
        t.open(754)
        assertEquals(720L, t.base); assertEquals("${abend + 720}+78.ts", t.url)
        assertEquals(780L, t.target(754, 764))                       // +10 s: nicht zurück zum Anfang derselben Minute
        assertEquals(744L, t.target(754, 744))
        assertEquals(3600L, t.target(754, 3600))
        assertEquals(0L, t.target(5, -5))
        assertEquals(90 * 60L - 30, t.target(754, 999_999))
    }

    /** Beginnt die Sendung nicht zur vollen Minute, liegt der Anfang knapp davor. */
    @Test
    fun krummerBeginn() {
        val t = track(abend + 40, 30, { abend + 86_400 })
        t.open(0)
        assertEquals(-40L, t.base); assertEquals("$abend+31.ts", t.url)
    }

    @Test
    fun mitHls() {
        val t = track(abend, 90, { abend + 86_400 }, ext = "m3u8")
        assertEquals(754L, t.open(754)); assertTrue(t.seekable); assertEquals(0L, t.base)
        assertEquals("$abend+90.m3u8", t.url, "die ganze Sendung – darin spult der Player selbst")
    }

    /**
     * Sender während der Aufzeichnung neu gestartet: Die Zeitstempel springen, mpv zählt dann auch bei HLS falsch weiter (um 2^33 Takte =
     * 95443 s oder wieder von vorn). Ab da wird zum Spulen neu verbunden.
     */
    @Test
    fun hlsMitSprung() {
        var now = abend + 86_400
        val t = track(abend, 40, { now }, ext = "m3u8")
        fun stands(expected: Double, raw: Double, moved: Boolean = false) = assertEquals(expected, t.position(raw, moved), 0.01)
        t.open(0); stands(3.0, 3.0, moved = true)
        now += 2; stands(5.0, 5.0)
        t.sought(1200); now += 1; stands(6.0, 6.0, moved = true)     // noch nicht dort
        assertTrue(t.seekable)
        now += 1; stands(1200.0, 72_333.0, moved = true)             // dort, aber mit falscher Zeit
        assertTrue(t.jumped); assertFalse(t.seekable)
        now += 10; stands(1210.0, 72_343.0)
        assertEquals(0L, t.open(1500)); assertEquals("${abend + 1500}+15.m3u8", t.url)
        now += 5; stands(1505.0, 5.0, moved = true)
        now += 2; stands(1505.0, 2_000.0)                            // noch einer (genau bis auf die Zeit seit der letzten Meldung)
        now += 5; stands(1510.0, 2_005.0)
    }

    /** Dasselbe im laufenden Bild erreicht: zählt weiter, obwohl die neue Zeit auch zur Sendung passte. */
    @Test
    fun hlsMitSprungOhneSpulen() {
        var now = abend + 86_400
        val t = track(abend, 40, { now }, ext = "m3u8")
        t.open(590); assertEquals(590.0, t.position(590.0, moved = true), 0.01)
        now += 8; assertEquals(598.0, t.position(598.0, moved = false), 0.01); assertFalse(t.jumped)
        now += 4; assertEquals(602.0, t.position(2.0, moved = false), 0.01); assertTrue(t.jumped)
        now += 60; assertEquals(662.0, t.position(62.0, moved = false), 0.01)
    }

    /** Über die Leiste des Players gespult oder lange angehalten: kein Sprung. */
    @Test
    fun hlsOhneSprung() {
        var now = abend + 86_400
        val t = track(abend, 40, { now }, ext = "m3u8")
        t.open(0); t.position(1.0, moved = true)
        now += 2; assertEquals(1800.0, t.position(1800.0, moved = true), 0.01)
        now += 2; assertEquals(300.0, t.position(300.0, moved = true), 0.01)
        now += 3600; assertEquals(300.0, t.position(300.0, moved = false), 0.01)
        now += 2; assertEquals(302.0, t.position(302.0, moved = false), 0.01)
        assertFalse(t.jumped)
    }

    /** Der Player findet die Stelle nicht und liest bis zum Ende durch. */
    @Test
    fun hlsStelleNichtGefunden() {
        val now = abend + 86_400
        val t = track(abend, 40, { now }, ext = "m3u8")
        t.open(0); t.position(5.0, moved = true); t.sought(1200); t.position(1200.0, moved = true)
        assertEquals(1200L, t.lost()); assertFalse(t.seekable)
        assertEquals(0L, t.open(1200)); assertEquals(1200L, t.base)
        assertEquals(null, t.lost())                                 // nur einmal, dann gilt das Ende als Ende
        val u = track(abend, 40, { now }, ext = "m3u8")
        u.open(0); u.position(1.0, moved = true); u.position(900.0, moved = true)         // über die Leiste des Players
        assertEquals(900L, u.lost())
        val v = track(abend, 40, { now }, ext = "m3u8")
        v.open(0); v.sought(40 * 60 - 30)
        assertEquals(null, v.lost())                                 // wirklich am Ende
    }

    @Test
    fun formen() {
        var saved = -1
        val t = track(abend, 30, { abend + 86_400 }, onForm = { saved = it })
        t.open(0); t.works()
        assertEquals(-1, saved)                                      // gleich die erste ging: nichts zu merken
        assertTrue(t.next()); t.open(0); assertEquals("$abend+30.zweite.ts", t.url); t.works()
        assertEquals(1, saved)
        assertTrue(t.next()); assertFalse(t.next())                  // beide durch
    }

    @Test
    fun ende() {
        var now = abend + 86_400
        val t = track(abend, 90, { now })
        t.open(0); now += 600
        assertEquals(ArchiveTrack.End.ON, t.ended(600))              // abgerissen: dort weiter
        assertEquals(ArchiveTrack.End.OVER, t.ended(90 * 60 - 20))
        repeat(2) { t.open(600); assertEquals(ArchiveTrack.End.ON, t.ended(601)) }
        t.open(600); assertEquals(ArchiveTrack.End.BROKEN, t.ended(601))
    }

    /** Laufende Sendung von Anfang an: Sie wächst weiter; holt man sie ein, geht es mit dem Sender selbst weiter. */
    @Test
    fun laufende() {
        var now = abend + 1800
        val t = track(abend, 90, { now })
        assertEquals(1800L, t.available); assertEquals(5400L, t.length)
        assertEquals(1770L, t.target(0, 5000))
        t.open(0); now += 1200
        assertEquals(ArchiveTrack.End.ON, t.ended(1800))
        assertEquals(ArchiveTrack.End.LIVE, t.ended(2950))
    }

    @Test
    fun m3u() {
        val list = M3uParser.parse("""
            #EXTM3U catchup="append" catchup-days="5" catchup-source="?utc={utc}&dauer={duration:60}"
            #EXTINF:-1 tvg-id="a",Mit Kopfangabe
            http://h/a.ts
            #EXTINF:-1 catchup="shift" catchup-days="2",Eigene
            http://h/b.m3u8?t=1
            #EXTINF:-1 tvg-rec="0",Ausdrücklich keins
            http://h/c.ts
            #EXTINF:-1 catchup="flussonic",Flussonic
            http://h/d/index.m3u8?token=x
            #EXTINF:-1 catchup="xc",Xtream
            http://h:8080/live/u/p/77.ts
            #EXTINF:-1 catchup="default" catchup-source="http://h/arch/\{Y}/\{m}-\{d}/\{H}\{M}\{S}?bis=\{utcend}&jetzt=\{lutc}&x=\{egal}",Vorlage
            http://h/e.ts
        """.trimIndent().replace("\\{", "\${"))
        assertEquals(listOf(5, 2, 0, 5, 5, 5), list.map { it.archive })
        fun url(i: Int) = Catchup.url(list[i].url!!, list[i].catchup!!, abend, abend + 5400, abend + 9000) { intArrayOf(2026, 12, 28, 20, 15, 0) }
        assertEquals("http://h/a.ts?utc=$abend&dauer=90", url(0))
        assertEquals("http://h/b.m3u8?t=1&utc=$abend&lutc=${abend + 9000}", url(1))
        assertNull(list[2].catchup)
        assertEquals("http://h/d/index-$abend-5400.m3u8?token=x", url(3))
        assertEquals("http://h:8080/timeshift/u/p/90/2026-12-28:20-15/77.ts", url(4))
        assertEquals("http://h/arch/2026/12-28/201500?bis=${abend + 5400}&jetzt=${abend + 9000}&x=\${egal}", url(5))
        assertNull(Catchup.url("http://h/a.ts", "xc|", abend, abend + 60, abend) { IntArray(6) })
    }

    @Test
    fun m3uOhneArchiv() {
        val c = M3uParser.parse("#EXTM3U\n#EXTINF:-1 tvg-rec=\"7\" timeshift=\"3\",Sender\nhttp://h/a.ts").single()
        assertEquals(0, c.archive); assertNull(c.catchup)
    }
}
