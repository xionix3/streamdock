package at.streamdock

import at.streamdock.app.data.Abo
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.sys.localMillis
import at.streamdock.app.sys.localTime
import at.streamdock.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AboTest {
    private val now = localMillis(2026, 12, 20, 10, 0)

    @Test
    fun parseUndAnzeige() {
        val exp = Abo.parse("31.12.2026", now)!!
        val t = localTime(exp * 1000)
        assertEquals(listOf(2026, 12, 31, 23), listOf(t.year, t.month, t.day, t.hour))
        assertEquals(exp, Abo.parse("2026-12-31", now))
        assertEquals(exp, Abo.parse("31.12.26", now))
        assertEquals(exp, Abo.parse("31.12.", now))
        assertEquals(2027, localTime(Abo.parse("05.01.", now)!! * 1000).year)   // schon vorbei -> nächstes Jahr
        assertNull(Abo.parse("  ", now))
        assertFailsWith<IllegalArgumentException> { Abo.parse("31.02.2027", now) }
        assertFailsWith<IllegalArgumentException> { Abo.parse("morgen", now) }
        assertEquals(Abo.Status.SOON, Abo.status(exp, now))
        assertEquals(12, Abo.daysLeft(exp, now))
        assertEquals("Abo läuft in 12 Tagen ab (31.12.2026)", Abo.label(exp, now))
        assertEquals(Abo.Status.EXPIRED, Abo.status(now / 1000 - 60, now))
        assertEquals("Abo bis 31.12.2027", Abo.label(Abo.parse("31.12.2027", now), now))
        assertNull(Abo.label(null, now))
    }

    @Test
    fun ablaufdatumVomAnbieter() {
        for (t in listOf("1798761599", " 1798761599 ", "1798761599000", "1798761599.0", "1.798761599E9")) assertEquals(1_798_761_599L, Abo.fromProvider(t), t)
        assertEquals(localMillis(2027, 1, 31, 23, 59) / 1000, Abo.fromProvider("2027-01-31"))
        assertEquals(localMillis(2027, 1, 31, 12, 30) / 1000, Abo.fromProvider("2027-01-31 12:30:00"))
        for (t in listOf(null, "", "null", "0", "-1", "Unlimited", "253402300799", "99999999999999999999999", "1e300", "NaN", "0000-00-00 00:00:00"))
            assertNull(Abo.fromProvider(t), t)
    }

    @Test
    fun ablaufdatumImJson() {
        val p = PlaylistConfig("a", "A", PlaylistConfig.Type.XTREAM, expiresAt = 1_800_000_000L)
        assertEquals(1_800_000_000L, PlaylistConfig.fromJson(JSONObject(p.toJson().toString())).expiresAt)
        assertNull(PlaylistConfig.fromJson(JSONObject(p.copy(expiresAt = null).toJson().toString())).expiresAt)
        val server = JSONObject("""{"id":"x","name":"X","type":"xtream","expiresAt":null}""")
        assertNull(PlaylistConfig.fromServerJson(server).expiresAt)
    }

    @Test
    fun email() {
        assertTrue(Abo.isEmail("oma@example.org"))
        assertTrue(Abo.isEmail(" oma.erna@mail.example.at "))
        assertFalse(Abo.isEmail("oma"))
        assertFalse(Abo.isEmail("oma@example"))
        assertFalse(Abo.isEmail("oma@@example.org"))
        assertFalse(Abo.isEmail("o ma@example.org"))
        assertFalse(Abo.isEmail("@example.org"))
        assertFalse(Abo.isEmail("oma@example."))
    }
}
