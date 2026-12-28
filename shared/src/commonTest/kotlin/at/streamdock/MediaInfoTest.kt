package at.streamdock

import at.streamdock.app.data.MediaInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MediaInfoTest {
    private fun of(vararg v: Pair<String, String?>) = MediaInfo.from(mapOf(*v))

    @Test
    fun usualFilm() {
        val i = of("plot" to " Ein Dorf&nbsp;&amp; sein <b>Geheimnis</b>.\n\n Sehr  spannend. ", "releasedate" to "2023-05-01", "duration_secs" to "7080", "duration" to "01:58:00",
            "genre" to "Drama, Krimi", "rating" to "7.123", "country" to "Österreich", "director" to "Eva Muster", "cast" to "Hans Beispiel, Ute Probe")
        assertEquals("Ein Dorf & sein Geheimnis . Sehr spannend.", i.plot)
        assertEquals("2023 · 1 Std. 58 Min. · Drama, Krimi · ★ 7,1 · Österreich", i.facts)
        assertEquals("Eva Muster" to "Hans Beispiel, Ute Probe", i.director to i.cast)
    }

    @Test
    fun otherNames() {
        assertEquals("1999 · 45 Min.", of("description" to "x", "release_date" to "31.12.1999", "duration" to "00:45:10").facts)
        assertEquals("2 Std.", of("episode_run_time" to "120").facts)
        assertEquals("1 Std. 31 Min.", of("runtime" to "91 min").facts)
        assertEquals("★ 8,0", of("rating" to "7,96/10").facts)
        assertEquals("Hans", of("actors" to "Hans").cast)
        assertEquals("Vorschau", of("plot" to "N/A", "description" to "Vorschau").plot)
    }

    @Test
    fun placeholdersAndRubbish() {
        assertTrue(of().isEmpty)
        assertTrue(of("plot" to "N/A", "rating" to "0", "releasedate" to "0000-00-00", "duration" to "00:00:00", "duration_secs" to "0", "genre" to "null", "cast" to "", "country" to "-").isEmpty)
        assertTrue(of("rating" to "NaN", "duration" to "::", "duration_secs" to "99999999999999999999", "releasedate" to "20235", "episode_run_time" to "-5").isEmpty)
        assertEquals("a", of("plot" to "<a <<b>a").plot.trim())
        assertEquals(3_000, of("plot" to "x".repeat(9_000)).plot.length)
    }
}
