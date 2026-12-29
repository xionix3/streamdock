package at.streamdock.app.data

import kotlin.math.roundToInt

/** Angaben des Anbieters zu einem Film bzw. einer Serie. Leer bzw. 0 = nichts bekannt – viele Anbieter liefern nur einen Teil. */
data class MediaInfo(
    val plot: String = "", val year: String = "", val minutes: Int = 0, val genre: String = "", val rating: String = "",
    val country: String = "", val director: String = "", val cast: String = "",
) {
    /** Eine Zeile: „2023 · 1 Std. 58 Min. · Drama, Krimi · ★ 7,1 · Österreich“ */
    val facts: String get() = listOf(year, length(minutes), genre, if (rating.isEmpty()) "" else "★ $rating", country).filter { it.isNotEmpty() }.joinToString(" · ")
    val isEmpty: Boolean get() = this == NONE

    companion object {
        val NONE = MediaInfo()

        /** So heißen die Angaben bei den verschiedenen Panels. */
        val KEYS = setOf("plot", "description", "overview", "releasedate", "releaseDate", "release_date", "year", "genre", "duration_secs", "duration",
            "episode_run_time", "runtime", "rating", "country", "director", "cast", "actors")

        fun from(m: Map<String, String?>): MediaInfo {
            fun first(vararg keys: String): String = keys.firstNotNullOfOrNull { k -> clean(m[k]).ifEmpty { null } }.orEmpty()
            return MediaInfo(
                plot = first("plot", "description", "overview").take(3_000),
                year = yearIn(first("releasedate", "releaseDate", "release_date", "year")),
                minutes = minutes(first("duration_secs"), first("duration"), first("episode_run_time", "runtime")),
                genre = first("genre").take(80),
                rating = rating(first("rating")),
                country = first("country").take(60),
                director = first("director").take(120),
                cast = first("cast", "actors").take(400),
            )
        }

        private val NOTHING = setOf("n/a", "na", "null", "none", "-", "0", "unknown", "nan", "undefined")

        /** HTML-Reste und Platzhalter weg, Leerraum zusammengefasst. */
        private fun clean(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            var s: String = raw.take(20_000)
            if ('<' in s) s = StringBuilder(s.length).also { b ->
                var inside = false
                for (c in s) when { c == '<' -> { inside = true; b.append(' ') }; c == '>' && inside -> inside = false; !inside -> b.append(c) }
            }.toString()
            if ('&' in s) for ((k, v) in ENTITIES) s = s.replace(k, v)
            val out = StringBuilder(s.length)
            for (c in s) if (c.isWhitespace() || c < ' ') { if (out.isNotEmpty() && out.last() != ' ') out.append(' ') } else out.append(c)
            val text = out.toString().trim()
            return if (text.lowercase() in NOTHING) "" else text
        }

        private val ENTITIES = listOf("&quot;" to "\"", "&#039;" to "'", "&#39;" to "'", "&apos;" to "'", "&nbsp;" to " ", "&lt;" to "<", "&gt;" to ">", "&amp;" to "&")

        /** Erste sinnvolle Jahreszahl („2023-05-01“, „01.05.2023“, „(2023)“). */
        private fun yearIn(s: String): String {
            var i = 0
            while (i < s.length) {
                val from = i
                while (i < s.length && s[i] in '0'..'9') i++
                if (i - from == 4) s.substring(from, i).let { if (it.toInt() in 1880..2100) return it }
                if (i == from) i++
            }
            return ""
        }

        /** Dauer in Minuten: aus Sekunden, „01:58:00“ oder „118“ bzw. „118 min“. */
        private fun minutes(seconds: String, clock: String, plain: String): Int {
            val a = (seconds.toIntOrNull() ?: 0) / 60
            val parts = clock.split(':').map { it.trim().toIntOrNull() }
            val b = when {
                parts.size == 3 && parts.none { it == null } -> parts[0]!!.coerceIn(0, 99) * 60 + parts[1]!!.coerceIn(0, 59)
                parts.size == 1 -> clock.takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0
                else -> 0
            }
            val c = plain.takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0
            return listOf(a, b, c).firstOrNull { it in 1..1_440 } ?: 0
        }

        /** Wertung von 10, mit Komma; „0“ heißt: keine. */
        private fun rating(s: String): String {
            val v = s.replace(',', '.').substringBefore('/').trim().toDoubleOrNull() ?: return ""
            if (v.isNaN() || v <= 0 || v > 10) return ""
            val tenths = (v * 10).roundToInt()
            return "${tenths / 10},${tenths % 10}"
        }

        fun length(minutes: Int): String = when {
            minutes <= 0 -> ""
            minutes < 60 -> "$minutes Min."
            minutes % 60 == 0 -> "${minutes / 60} Std."
            else -> "${minutes / 60} Std. ${minutes % 60} Min."
        }
    }
}
