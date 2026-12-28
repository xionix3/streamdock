package at.streamdock.app.data

import at.streamdock.app.sys.LocalTime
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import at.streamdock.app.sys.localMillis
import at.streamdock.app.sys.localTime
import at.streamdock.app.sys.pad2
import at.streamdock.app.sys.utf8Chars
import at.streamdock.core.IndexedChannel
import at.streamdock.core.nfd
import at.streamdock.json.JsonReader
import at.streamdock.json.JsonToken
import okio.Path
import okio.buffer

/**
 * Fernsehprogramm vom eigenen Sync-Server: bereits den Sendern zugeordnet
 * (Schlüssel = Channel.uid, also "Quelle|Stream-ID").
 */
class Guide(val generatedAt: Long, val byUid: Map<String, List<XtreamClient.EpgEntry>>) {

    val programmeCount: Int get() = byUid.values.sumOf { it.size }

    fun forChannel(uid: String): List<XtreamClient.EpgEntry> = byUid[uid].orEmpty()

    data class Hit(val channel: IndexedChannel, val entry: XtreamClient.EpgEntry)

    /** Sendungen suchen (Titel und Beschreibung), nur was noch läuft oder kommt. */
    fun search(query: String, channels: List<IndexedChannel>, limit: Int = 300): List<Hit> {
        val q = fold(query).split(' ').filter { it.isNotBlank() }
        if (q.isEmpty()) return emptyList()
        val now = currentTimeMillis() / 1000
        val out = ArrayList<Pair<Int, Hit>>()
        val seen = HashSet<String>()
        for (c in channels) {
            if (!seen.add(c.channel.uid)) continue
            for (e in byUid[c.channel.uid] ?: continue) {
                if (e.end in 1..now) continue
                val title = fold(e.title)
                val score = when {
                    q.all { title.contains(it) } -> if (title.startsWith(q.first())) 0 else 1
                    q.all { title.contains(it) || fold(e.desc).contains(it) } -> 2
                    else -> continue
                }
                out += score to Hit(c, e)
            }
        }
        return out.sortedWith(compareBy({ it.first }, { it.second.entry.start })).take(limit).map { it.second }
    }

    companion object {

        fun fold(s: String): String =
            at.streamdock.core.stripMarks(nfd(s)).lowercase().replace('ß', 's')

        /** Liest die Antwort von /api/v1/epg gestreamt (Android-TV-Boxen haben wenig Speicher). */
        fun read(file: Path): Guide? {
            val size = runCatching { fileSystem.metadataOrNull(file)?.size }.getOrNull() ?: return null
            if (size == 0L) return null
            return runCatching {
                JsonReader(utf8Chars(fileSystem.source(file).buffer())).use { r ->
                    var generated = 0L
                    val map = HashMap<String, List<XtreamClient.EpgEntry>>()
                    // Speicher: Der Server schickt das Programm je Stream – HD/FHD/4K-Varianten desselben Senders haben
                    // dieselbe Liste. Gleiche Listen und gleiche Titel nur einmal halten (auf TV-Sticks mit 384 MB
                    // Java-Speicher machte das Programm sonst ein Drittel davon aus).
                    val lists = HashMap<List<XtreamClient.EpgEntry>, List<XtreamClient.EpgEntry>>()
                    val titles = HashMap<String, String>()
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "generatedAt" -> generated = r.nextLong()
                            "items" -> {
                                r.beginArray()
                                while (r.hasNext()) {
                                    var src = ""
                                    var id = ""
                                    val list = ArrayList<XtreamClient.EpgEntry>()
                                    r.beginObject()
                                    while (r.hasNext()) {
                                        when (r.nextName()) {
                                            "s" -> src = r.nextString()
                                            "i" -> id = r.nextString()
                                            "p" -> {
                                                r.beginArray()
                                                while (r.hasNext()) {
                                                    r.beginArray()
                                                    val start = r.nextLong()
                                                    val end = r.nextLong()
                                                    val title = r.nextString().let { t -> titles.getOrPut(t) { t } }
                                                    val desc = if (r.hasNext() && r.peek() == JsonToken.STRING) r.nextString() else ""
                                                    while (r.hasNext()) r.skipValue()
                                                    r.endArray()
                                                    list += XtreamClient.EpgEntry(title, start, end, desc)
                                                }
                                                r.endArray()
                                            }
                                            else -> r.skipValue()
                                        }
                                    }
                                    r.endObject()
                                    if (id.isNotEmpty() && list.isNotEmpty()) {
                                        list.trimToSize()
                                        map["$src|$id"] = lists.getOrPut(list) { list }
                                    }
                                }
                                r.endArray()
                            }
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                    Guide(generated, map)
                }
            }.getOrNull()
        }

        private val DAYS = arrayOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

        /** "Heute", "Morgen" oder "Do 21.11." */
        fun dayLabel(epochSeconds: Long, now: Long = currentTimeMillis()): String {
            val c = localTime(epochSeconds * 1000)
            val diff = dayIndex(c) - dayIndex(localTime(now))
            return when (diff) {
                0 -> "Heute"
                1 -> "Morgen"
                -1 -> "Gestern"
                else -> "${DAYS[c.dayOfWeek - 1]} ${pad2(c.day)}.${pad2(c.month)}."
            }
        }

        /** Fortlaufende Nummer des Tages – auch über den Jahreswechsel hinweg. */
        private fun dayIndex(c: LocalTime): Int = (c.year - 1).let { it * 365 + it / 4 - it / 100 + it / 400 } + c.dayOfYear

        /** Beginn des Programmrasters: die letzte halbe Stunde vor der laufenden. */
        fun gridStart(now: Long = currentTimeMillis()): Long = now / 1000 / 1800 * 1800 - 1800

        /** Hauptabend, 20:15 Uhr heute bzw. [plusDays] Tage danach (Unix-Sekunden). */
        fun evening(plusDays: Int = 0, now: Long = currentTimeMillis()): Long =
            localTime(now + plusDays * 86_400_000L).let { localMillis(it.year, it.month, it.day, 20, 15) / 1000 }

        /** Welche Sendungen aus [list] (nach Beginn sortiert) zwischen [from] und [to] laufen – dazu je eine davor und danach. */
        fun window(list: List<XtreamClient.EpgEntry>, from: Long, to: Long): IntRange {
            val first = list.indexOfFirst { (if (it.end > 0) it.end else it.start + 1800) > from }
            val last = list.indexOfLast { it.start < to }
            return maxOf((if (first < 0) list.size else first) - 1, 0)..minOf(last + 1, list.lastIndex)
        }
    }
}
