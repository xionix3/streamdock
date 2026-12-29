package at.streamdock.core

/**
 * Vergangene Sendungen aus M3U-Listen: Die Angaben `catchup`, `catchup-days` und `catchup-source` sagen, wie aus der Adresse des
 * Senders die einer gespeicherten Sendung wird – dieselben, die auch Kodi und andere Programme verstehen.
 */
object Catchup {

    /** Angaben einer Zeile (`#EXTINF` bzw. `#EXTM3U`, dort für alle Sender) -> (Tage, Merker für [url]); 0 Tage = kein Archiv. */
    fun read(attrs: Map<String, String>): Pair<Int, String?> {
        val source = attrs["catchup-source"]?.trim().orEmpty()
        val kind = (attrs["catchup"] ?: attrs["catchup-type"]).orEmpty().trim().lowercase()
            .ifEmpty { if (source.isEmpty()) "" else if (source.startsWith("http", ignoreCase = true)) "default" else "append" }
        val days = (attrs["catchup-days"] ?: attrs["tvg-rec"] ?: attrs["timeshift"]).orEmpty().trim().toIntOrNull()
        return when (kind) {
            "default", "append" -> if (source.isEmpty()) 0 to null else days(days) to "$kind|$source"
            "shift", "timeshift", "archive" -> days(days) to "shift|"
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> days(days) to "fs|"
            "xc" -> days(days) to "xc|"
            else -> 0 to null
        }
    }

    /** Fehlt die Angabe, sind drei Tage üblich; „0“ heißt ausdrücklich keines. */
    private fun days(n: Int?): Int = (n ?: 3).coerceIn(0, 31)

    /**
     * Adresse der Sendung [start] bis [end] (Unix-Sekunden) – null, wenn die Adresse des Senders [live] nicht zu der Art passt.
     * [clock]: Jahr, Monat, Tag, Stunde, Minute, Sekunde in der Zeitzone dieses Geräts.
     */
    fun url(live: String, how: String, start: Long, end: Long, now: Long, clock: (Long) -> IntArray): String? {
        val source = how.substringAfter('|')
        val template = when (how.substringBefore('|')) {
            "default" -> source
            "append" -> live + source
            "shift" -> live + (if ('?' in live) "&" else "?") + "utc={utc}&lutc={lutc}"
            "fs" -> flussonic(live)
            "xc" -> xtream(live)
            else -> null
        } ?: return null
        return fill(template, start, end, now, clock)
    }

    private fun flussonic(live: String): String? {
        val path = live.substringBefore('?')
        val query = live.substring(path.length)
        val dir = path.substringBeforeLast('/', "")
        val file = path.substringAfterLast('/')
        return when {
            dir.isEmpty() -> null
            file.endsWith(".m3u8", ignoreCase = true) -> "$dir/${file.dropLast(5)}-{utc}-{duration}.m3u8$query"
            else -> "$dir/archive-{utc}-{duration}.ts$query"
        }
    }

    /** http://server/live/benutzer/passwort/123.ts (auch ohne „live“ und Endung) */
    private fun xtream(live: String): String? {
        val scheme = live.substringBefore("://", "")
        val parts = live.substringBefore('?').substringAfter("://").split('/').filter { it.isNotEmpty() }
        if (scheme.isEmpty() || parts.size < 4) return null
        val (user, pass, file) = parts.takeLast(3)
        val id = file.substringBefore('.')
        val ext = file.substringAfter('.', "ts")
        val host = parts.dropLast(3).let { if (it.last() == "live" && it.size > 1) it.dropLast(1) else it }.joinToString("/")
        return "$scheme://$host/timeshift/$user/$pass/{duration:60}/{Y}-{m}-{d}:{H}-{M}/$id.$ext"
    }

    /** Platzhalter `{utc}`, `${start}`, `{duration:60}`, `{Y}` … ersetzen; Unbekanntes bleibt stehen. */
    private fun fill(template: String, start: Long, end: Long, now: Long, clock: (Long) -> IntArray): String {
        val out = StringBuilder()
        var i = 0
        while (i < template.length) {
            val open = template.indexOf('{', i)
            val close = if (open < 0) -1 else template.indexOf('}', open)
            if (close < 0) break
            val key = template.substring(open + 1, close)
            val value = value(key.substringBefore(':'), key.substringAfter(':', ""), start, end, now, clock)
            val dollar = open > i && template[open - 1] == '$'
            out.append(template, i, if (dollar && value != null) open - 1 else open)
            out.append(value ?: template.substring(open, close + 1))
            i = close + 1
        }
        return out.append(template, i, template.length).toString()
    }

    private fun value(name: String, arg: String, start: Long, end: Long, now: Long, clock: (Long) -> IntArray): String? {
        fun time(t: Long) = if (arg.isEmpty()) t.toString() else format(arg, clock(t))
        fun count(n: Long) = (n / (arg.toLongOrNull() ?: 1L).coerceAtLeast(1L)).toString()
        return when (name) {
            "utc", "start" -> time(start)
            "utcend", "end" -> time(end)
            "lutc", "now", "timestamp" -> time(now)
            "duration" -> count(end - start)
            "offset" -> count(now - start)
            "Y", "m", "d", "H", "M", "S" -> format(name, clock(start))
            else -> null
        }
    }

    private fun format(pattern: String, t: IntArray): String = buildString {
        for (ch in pattern) {
            val i = "YmdHMS".indexOf(ch)
            append(if (i < 0) ch.toString() else t[i].toString().padStart(if (i == 0) 4 else 2, '0'))
        }
    }
}
