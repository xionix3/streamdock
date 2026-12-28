package at.streamdock

import at.streamdock.app.data.CatalogStore
import at.streamdock.app.data.KeyValueStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Positions
import at.streamdock.app.data.Repository
import at.streamdock.app.data.Settings
import at.streamdock.app.data.XtreamClient
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.Platform
import at.streamdock.core.Channel
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Was startet, wenn man etwas auswählt – und wo Filme und Serien weitergehen. */
class PlayTest {
    private val dir = Files.createTempDirectory("sd-play").toString()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started: Pair<List<PlayItem>, Int>? = null

    private class Kv : KeyValueStore {
        val m = java.util.concurrent.ConcurrentHashMap<String, Any>()
        override fun getString(key: String, def: String?) = m[key] as String? ?: def
        override fun putString(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
        @Suppress("UNCHECKED_CAST") override fun getStringSet(key: String) = m[key] as Set<String>?
        override fun putStringSet(key: String, value: Set<String>) { m[key] = value }
        override fun getInt(key: String, def: Int) = m[key] as Int? ?: def
        override fun putInt(key: String, value: Int) { m[key] = value }
        override fun getLong(key: String, def: Long) = m[key] as Long? ?: def
        override fun putLong(key: String, value: Long) { m[key] = value }
        override fun getBoolean(key: String, def: Boolean) = m[key] as Boolean? ?: def
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
        override fun clear() = m.clear()
    }

    private val platform = object : Platform {
        override val versionName = "test"
        override fun writeCrash(title: String, e: Throwable) = throw AssertionError(title, e)
        override fun readCrash(): String? = null
        override fun clearCrash() {}
        override fun addReminder(r: Reminder) {}
        override fun removeReminder(id: String) {}
        override fun upcomingReminders(): List<Reminder> = emptyList()
        override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) { started = items to index }
    }

    private val repo: Repository
    private val vm: AppViewModel

    init {
        CatalogStore(dir.toPath()).save("p1", listOf(
            Channel("1", "ORF 1", MediaKind.LIVE, "a", "AT"), Channel("2", "ORF 2", MediaKind.LIVE, "a", "AT"), Channel("3", "ZDF", MediaKind.LIVE, "b", "DE"),
            Channel("10", "Film A", MediaKind.MOVIE, "m", "Kino", extension = "mkv"), Channel("11", "Film B", MediaKind.MOVIE, "m", "Kino"),
            Channel("20", "Serie", MediaKind.SERIES, "s", "Serien"), Channel("21", "Andere Serie", MediaKind.SERIES, "s", "Serien"),
        ))
        val s = Settings(Kv(), "Test")
        s.playlists = listOf(PlaylistConfig("p1", "Test", PlaylistConfig.Type.XTREAM, server = "http://127.0.0.1:9", username = "u", password = "p"))
        s.activeIds = setOf("p1")
        s.setLastRefresh("p1", System.currentTimeMillis())
        repo = Repository(dir, s)
        vm = AppViewModel(scope, repo, platform)
        runBlocking { withTimeout(20_000) { vm.state.first { it.catalog != null && !it.busy } } }
    }

    @AfterTest fun close() = scope.cancel()

    private fun item(id: String, kind: MediaKind): IndexedChannel = vm.state.value.catalog!!.byId(kind, id, "p1")!!
    private val mixed get() = listOf(item("1", MediaKind.LIVE), item("10", MediaKind.MOVIE), item("20", MediaKind.SERIES), item("2", MediaKind.LIVE))

    @Test
    fun seriesInFavoritesOpensEpisodes() {
        vm.play(mixed, 2)
        assertNull(started, "Serie hat keinen Stream – es darf nicht der erste Sender der Gruppe starten")
        assertEquals("Serie", vm.state.value.openSeries?.channel?.name)
        vm.closeSeries()
        assertNull(vm.state.value.openSeries)
    }

    @Test
    fun zapOnlyBetweenChannels() {
        vm.play(mixed, 3)
        assertEquals(listOf("ORF 1", "ORF 2"), started!!.first.map { it.title })
        assertEquals(1, started!!.second)
        assertTrue(started!!.first.all { it.live && it.key == null })
    }

    @Test
    fun filmRunsAlone() {
        vm.play(mixed, 1)
        val (items, index) = started!!
        assertEquals(listOf("Film A"), items.map { it.title })
        assertEquals(0, index)
        assertEquals("http://127.0.0.1:9/movie/u/p/10.mkv", items[0].url)
        assertEquals("m|p1|10", items[0].key)
    }

    @Test
    fun resumeFilmsAndSeries() {
        val film = PlayItem("Film A", "x", live = false, key = vm.resumeKey(item("10", MediaKind.MOVIE)))
        val serie = item("20", MediaKind.SERIES)
        val eps = (1..3).map { XtreamClient.Episode("e$it", 1, it, "Folge $it", "mp4") }
        assertEquals(0, vm.nextEpisode(serie.channel, eps))
        assertTrue(vm.resumeItems(MediaKind.MOVIE).isEmpty() && vm.resumeItems(MediaKind.SERIES).isEmpty())

        repo.positions.note(film, 30, 6000)
        assertEquals(0, repo.positions.startAt(film), "nur kurz hineingeschaut")
        repo.positions.note(film, 2592, 6000)
        assertEquals(2587, repo.positions.startAt(film))
        assertEquals(listOf("Film A"), vm.resumeItems(MediaKind.MOVIE).map { it.channel.name })
        repo.positions.note(film, 5700, 6000, now = true)
        assertTrue(repo.positions[film.key]!!.done && repo.positions.startAt(film) == 0L, "Abspann gilt als fertig")
        assertTrue(vm.resumeItems(MediaKind.MOVIE).isEmpty())

        fun episode(i: Int) = PlayItem("", "x", live = false, key = vm.episodeKey(serie.channel, eps[i]), parent = serie.channel.uid)
        repo.positions.note(episode(0), 600, 1500)
        assertEquals(0, vm.nextEpisode(serie.channel, eps))
        repo.positions.note(episode(0), 1500, 1500)
        assertEquals(1, vm.nextEpisode(serie.channel, eps), "Folge 1 fertig: weiter mit der nächsten")
        assertEquals(listOf("Serie"), vm.resumeItems(MediaKind.SERIES).map { it.channel.name })
        Thread.sleep(5)
        repo.positions.note(episode(2), 1500, 1500, last = true, now = true)
        assertTrue(vm.resumeItems(MediaKind.SERIES).isEmpty(), "letzte Folge fertig: Serie ist durch")

        // Nach einem Neustart noch da
        val file = dir.toPath() / "positions.json"
        val again = generateSequence { Thread.sleep(50); Positions(file) }.take(60).first { it.all.value.size == 3 }
        assertTrue(again["m|p1|10"]!!.done && again[vm.episodeKey(serie.channel, eps[2])]!!.last)
        vm.forgetPosition(serie)
        assertTrue(!vm.hasPosition(serie) && vm.hasPosition(item("10", MediaKind.MOVIE)))
    }

    @Test
    fun clock() {
        assertEquals("0:05", Positions.clock(5))
        assertEquals("43:12", Positions.clock(2592))
        assertEquals("1:43:12", Positions.clock(6192))
    }
}
