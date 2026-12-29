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
import kotlin.concurrent.Volatile

/**
 * Wie weit Filme und Folgen angesehen sind: „weiter ab 43:12“, Balken am Bild, Häkchen für gesehen und die Kategorie
 * „Weiterschauen“. Mit Konto auf allen Geräten gleich (siehe [merge]), sonst nur auf diesem.
 * Höchstens [MAX] Einträge – die am längsten nicht angesehenen fallen heraus.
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

    /** Entferntes mit Zeitpunkt – sonst käme es beim Abgleich von einem anderen Gerät zurück. */
    @Volatile private var gone: Map<String, Long> = emptyMap()
    /** Hier wurde seit dem letzten Abgleich etwas angesehen oder entfernt. */
    @Volatile var changed = false
        private set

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
        if (old == null || old.pos != e.pos || old.dur != e.dur) { _all.update { trim(it + (key to e)) }; changed = true }
        if (now || currentTimeMillis() - written > 30_000) save()
    }

    /** Stand eines Films bzw. aller Folgen einer Serie vergessen. */
    fun forget(key: String) {
        val now = currentTimeMillis()
        gone = gone + _all.value.values.filter { it.key == key || it.parent == key }.map { it.key to now }
        _all.update { m -> m.filterValues { it.key != key && it.parent != key } }
        changed = true
        save()
    }

    /** Nur auf diesem Gerät leeren (Abmelden, Werkszustand) – im Konto bleibt der Stand. */
    fun clear() { gone = emptyMap(); changed = false; _all.value = emptyMap(); save() }

    /**
     * Stand des Kontos dazunehmen: Je Film bzw. Folge zählt, was zuletzt angesehen oder entfernt wurde.
     * -> true: Hier steht etwas Neueres als dort, also [export] hochladen.
     */
    fun merge(remote: JSONObject?): Boolean {
        changed = false
        val theirs = entries(remote).associateBy { it.key }
        val theirsGone = goneIn(remote)
        val limit = currentTimeMillis() - KEEP_GONE
        val all = (gone.keys + theirsGone.keys).associateWith { maxOf(gone[it] ?: 0L, theirsGone[it] ?: 0L) }.filterValues { it > limit }
        val before = _all.value
        _all.update { mine ->
            val m = LinkedHashMap(mine)
            for (e in theirs.values) if (e.at > (m[e.key]?.at ?: 0L)) m[e.key] = e
            trim(m.filterValues { it.at > (all[it.key] ?: 0L) })
        }
        val now = _all.value
        gone = all.filterKeys { it !in now }
        if (now != before || theirsGone != gone) save()
        return now.values.any { shared(it.key) && it.at > (theirs[it.key]?.at ?: 0L) } || gone.any { (k, t) -> shared(k) && t > (theirsGone[k] ?: 0L) }
    }

    /** Eigene Aufnahmen („r|…“) liegen nur auf diesem PC – ihr Stand hat im Konto nichts verloren. */
    private fun shared(key: String) = !key.startsWith("r|")

    /** Stand für das Konto; [file] = für die Datei auf diesem Gerät, dort steht alles. */
    fun export(file: Boolean = false): JSONObject {
        val items = JSONArray()
        _all.value.values.filter { file || shared(it.key) }.forEach { e ->
            items.put(JSONObject().put("k", e.key).put("p", e.pos).put("d", e.dur).put("t", e.at)
                .apply { e.parent?.let { put("s", it) }; if (e.last) put("l", true) })
        }
        val o = JSONObject().put("v", 1).put("items", items)
        val gone = gone.filterKeys { file || shared(it) }
        if (gone.isNotEmpty()) o.put("gone", JSONObject().apply { gone.forEach { (k, t) -> put(k, t) } })
        return o
    }

    private fun trim(m: Map<String, Entry>) =
        if (m.size <= MAX) m else m.values.sortedByDescending { it.at }.take(MAX - 50).associateBy { it.key }

    private fun save() {
        written = currentTimeMillis()
        scope.launch {
            lock.withLock {
                val text = export(file = true).toString()
                runCatching { SafeFile.write(file, keep = true) { writeUtf8(text) } }
            }
        }
    }

    private fun load(): Map<String, Entry> {
        val o = SafeFile.read(file) { JSONObject(it) } ?: return emptyMap()
        gone = goneIn(o)
        return entries(o).associateBy { it.key }
    }

    private fun entries(o: JSONObject?): List<Entry> {
        val a = o?.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Entry(it.optString("k"), it.optLong("p"), it.optLong("d"), time(it.optLong("t")), if (it.has("s")) it.optString("s") else null, it.optBoolean("l", false)) }
            .filter { it.key.isNotEmpty() }
    }

    private fun goneIn(o: JSONObject?): Map<String, Long> {
        val g = o?.optJSONObject("gone") ?: return emptyMap()
        return g.keys().asSequence().associateWith { time(g.optLong(it)) }
    }

    /**
     * Ging die Uhr eines Geräts vor (falsches Jahr), schlüge sein Stand jahrelang jeden neueren – auf allen Geräten des Kontos.
     * Zeiten aus der Zukunft zählen deshalb als ganz alt; beim nächsten Ansehen steht wieder das Richtige da.
     */
    private fun time(t: Long): Long = if (t > currentTimeMillis() + 24 * 3600_000L) 1L else t

    companion object {
        const val MAX = 600
        /** Unter einer Minute gilt es nur als hineingeschaut. */
        const val MIN = 60L
        /** So lange merkt sich der Abgleich Entferntes (ein halbes Jahr). */
        private const val KEEP_GONE = 180L * 24 * 3600 * 1000

        /** „43:12“ bzw. „1:43:12“ */
        fun clock(seconds: Long): String {
            fun two(v: Long) = v.toString().padStart(2, '0')
            val h = seconds / 3600
            return (if (h > 0) "$h:${two(seconds % 3600 / 60)}" else "${seconds / 60}") + ":" + two(seconds % 60)
        }
    }
}
