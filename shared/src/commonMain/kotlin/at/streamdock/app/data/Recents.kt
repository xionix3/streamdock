package at.streamdock.app.data

import at.streamdock.app.sys.fileSystem
import at.streamdock.app.sys.ioDispatcher
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path

/**
 * Zuletzt gesehene Sender (nur auf diesem Gerät): die Kategorie „Zuletzt gesehen“ bei Live-TV und im Player der Sprung zum
 * letzten Sender. Es zählt erst, was [STAY_MS] lief – sonst rutschte beim Durchschalten jeder hinein. Erwachsenen-Sender nie.
 */
class Recents(private val file: Path, private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)) {

    data class Seen(val source: String?, val id: String)

    private val _all = MutableStateFlow(load())
    /** Neueste zuerst. */
    val all: StateFlow<List<Seen>> = _all
    private val lock = Mutex()

    /** Sender samt der Liste, aus der er gestartet wurde: Nach dem Sprung zurück schaltet man wieder darin um. */
    class Stop(val items: List<PlayItem>, val index: Int) { val item: PlayItem get() = items[index] }
    private var stops: List<Stop> = emptyList()

    /** Der Sender [index] aus [items] läuft seit [STAY_MS]. */
    fun watched(items: List<PlayItem>, index: Int) {
        val item = items.getOrNull(index) ?: return
        if (!item.live || item.adult) return
        stops = listOf(Stop(items, index)) + stops.filterNot { same(it.item, item) }.take(1)
        val seen = Seen(item.sourceId, item.streamId ?: return)
        if (_all.value.firstOrNull() == seen) return
        _all.value = (listOf(seen) + (_all.value - seen)).take(MAX)
        save()
    }

    /** Der letzte Sender vor dem, der gerade läuft ([current]) – null, wenn es noch keinen gibt. */
    fun last(current: PlayItem?): Stop? = stops.firstOrNull { current == null || !same(it.item, current) }

    fun forget(seen: Seen) {
        stops = stops.filterNot { it.item.sourceId == seen.source && it.item.streamId == seen.id }
        _all.value = _all.value - seen
        save()
    }

    fun clear() { stops = emptyList(); _all.value = emptyList(); save() }

    private fun same(a: PlayItem, b: PlayItem) = if (a.streamId != null) a.streamId == b.streamId && a.sourceId == b.sourceId else a.url == b.url

    private fun save() {
        scope.launch {
            lock.withLock {
                val items = JSONArray()
                _all.value.forEach { items.put(JSONObject().put("s", it.source).put("i", it.id)) }
                val tmp = file.parent!! / (file.name + ".tmp")
                runCatching {
                    fileSystem.write(tmp) { writeUtf8(JSONObject().put("v", 1).put("items", items).toString()) }
                    fileSystem.atomicMove(tmp, file)
                }
            }
        }
    }

    private fun load(): List<Seen> = runCatching {
        val a = JSONObject(fileSystem.read(file) { readUtf8() }).optJSONArray("items") ?: return@runCatching emptyList()
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Seen(if (it.isNull("s")) null else it.optString("s"), it.optString("i")) }.filter { it.id.isNotEmpty() }.take(MAX)
    }.getOrDefault(emptyList())

    companion object {
        const val MAX = 30
        /** So lange muss ein Sender laufen, bis er zählt. */
        const val STAY_MS = 10_000L
    }
}
