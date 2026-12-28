package at.streamdock.app.data

import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import at.streamdock.app.sys.ioDispatcher
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path

/**
 * Wie weit Filme und Folgen angesehen sind (nur auf diesem Gerät): „weiter ab 43:12“, Balken am Bild, Häkchen für gesehen und
 * die Kategorie „Weiterschauen“. Höchstens [MAX] Einträge – die am längsten nicht angesehenen fallen heraus.
 */
class Positions(private val file: Path, private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)) {

    /**
     * [pos] und [dur] in Sekunden (dur 0 = unbekannt), [at] = zuletzt angesehen (ms seit 1970).
     * Bei Folgen: [parent] = Serie, [last] = letzte Folge (danach kommt nichts mehr).
     */
    data class Entry(val key: String, val pos: Long, val dur: Long, val at: Long, val parent: String? = null, val last: Boolean = false) {
        /** Bis (fast) zum Schluss angesehen – der Abspann zählt nicht. */
        val done: Boolean get() = dur > 0 && pos >= dur - maxOf(60L, dur * 6 / 100)
        val share: Float get() = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
        /** „noch 23 min“ */
        val left: String? get() = if (dur > pos) "noch ${maxOf(1L, (dur - pos + 30) / 60)} min" else null
    }

    private val _all = MutableStateFlow(load())
    val all: StateFlow<Map<String, Entry>> = _all
    private val lock = Mutex()
    private var written = 0L

    operator fun get(key: String?): Entry? = key?.let { _all.value[it] }

    /** Hier geht es weiter (Sekunden) – 0 = von vorn: noch nie angesehen, kaum begonnen oder schon fertig. */
    fun startAt(item: PlayItem): Long {
        val e = get(item.key) ?: return 0
        return if (e.done || e.pos < MIN) 0 else e.pos - 5
    }

    /** Stand merken: alle paar Sekunden beim Abspielen, mit [now] sofort auch in die Datei (Pause, Verlassen, Ende). */
    fun note(item: PlayItem, pos: Long, dur: Long, last: Boolean = false, now: Boolean = false) {
        val key = item.key ?: return
        if (item.live || pos < 0) return
        val old = get(key)
        if (pos < MIN && old == null && (dur <= 0 || pos < dur)) return        // nur hineingeschaut (kurze Folge ganz gesehen: merken)
        val e = Entry(key, if (dur > 0) minOf(pos, dur) else pos, maxOf(dur, 0), currentTimeMillis(), item.parent, last)
        if (old == null || old.pos != e.pos || old.dur != e.dur) _all.update { trim(it + (key to e)) }
        if (now || currentTimeMillis() - written > 30_000) save()
    }

    /** Stand eines Films bzw. aller Folgen einer Serie vergessen. */
    fun forget(key: String) {
        _all.update { m -> m.filterValues { it.key != key && it.parent != key } }
        save()
    }

    fun clear() { _all.value = emptyMap(); save() }

    private fun trim(m: Map<String, Entry>) =
        if (m.size <= MAX) m else m.values.sortedByDescending { it.at }.take(MAX - 50).associateBy { it.key }

    private fun save() {
        written = currentTimeMillis()
        scope.launch {
            lock.withLock {
                val items = JSONArray()
                _all.value.values.forEach { e ->
                    items.put(JSONObject().put("k", e.key).put("p", e.pos).put("d", e.dur).put("t", e.at)
                        .apply { e.parent?.let { put("s", it) }; if (e.last) put("l", true) })
                }
                val tmp = file.parent!! / (file.name + ".tmp")
                runCatching {
                    fileSystem.write(tmp) { writeUtf8(JSONObject().put("v", 1).put("items", items).toString()) }
                    fileSystem.atomicMove(tmp, file)
                }
            }
        }
    }

    private fun load(): Map<String, Entry> = runCatching {
        val a = JSONObject(fileSystem.read(file) { readUtf8() }).optJSONArray("items") ?: return@runCatching emptyMap()
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Entry(it.optString("k"), it.optLong("p"), it.optLong("d"), it.optLong("t"), if (it.has("s")) it.optString("s") else null, it.optBoolean("l", false)) }
            .filter { it.key.isNotEmpty() }.associateBy { it.key }
    }.getOrDefault(emptyMap())

    companion object {
        const val MAX = 600
        /** Unter einer Minute gilt es nur als hineingeschaut. */
        const val MIN = 60L

        /** „43:12“ bzw. „1:43:12“ */
        fun clock(seconds: Long): String {
            fun two(v: Long) = v.toString().padStart(2, '0')
            val h = seconds / 3600
            return (if (h > 0) "$h:${two(seconds % 3600 / 60)}" else "${seconds / 60}") + ":" + two(seconds % 60)
        }
    }
}
