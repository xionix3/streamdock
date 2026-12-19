package at.streamdock.app.data

import at.streamdock.core.IndexedChannel
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.text.Normalizer
import java.util.Calendar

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
        val now = System.currentTimeMillis() / 1000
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
        private val MARKS = Regex("\\p{M}+")

        fun fold(s: String): String =
            MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase().replace('ß', 's')

        /** Liest die Antwort von /api/v1/epg gestreamt (Android-TV-Boxen haben wenig Speicher). */
        fun read(file: File): Guide? {
            if (!file.exists() || file.length() == 0L) return null
            return runCatching {
                file.bufferedReader(Charsets.UTF_8).use { fr ->
                    val r = JsonReader(fr)
                    var generated = 0L
                    val map = HashMap<String, List<XtreamClient.EpgEntry>>()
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
                                                    val title = r.nextString()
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
                                    if (id.isNotEmpty() && list.isNotEmpty()) map["$src|$id"] = list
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

        private val DAYS = arrayOf("So", "Mo", "Di", "Mi", "Do", "Fr", "Sa")

        /** "Heute", "Morgen" oder "Do 21.11." */
        fun dayLabel(epochSeconds: Long): String {
            val c = Calendar.getInstance().apply { timeInMillis = epochSeconds * 1000 }
            val today = Calendar.getInstance()
            val diff = dayIndex(c) - dayIndex(today)
            return when (diff) {
                0 -> "Heute"
                1 -> "Morgen"
                -1 -> "Gestern"
                else -> "%s %02d.%02d.".format(DAYS[c.get(Calendar.DAY_OF_WEEK) - 1], c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1)
            }
        }

        private fun dayIndex(c: Calendar): Int = c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR)
    }
}
