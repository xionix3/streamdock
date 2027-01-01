package at.streamdock

import at.streamdock.app.data.CatalogStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Positions
import at.streamdock.app.data.Recents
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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Was startet, wenn man etwas auswählt – und wo Filme und Serien weitergehen. */
class PlayTest {
    private val dir = Files.createTempDirectory("sd-play").toString()
    // Ein einzelner Faden wie der Oberflächen-Faden der Apps – darauf verlässt sich die App-Logik
    private val main = Executors.newSingleThreadExecutor { r -> Thread(r, "main-test").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private var started: Pair<List<PlayItem>, Int>? = null

    private val platform = object : Platform {
        override val versionName = "test"
        override fun writeCrash(title: String, e: Throwable) = throw AssertionError(title, e)
        override fun readCrash(): String? = null
        override fun clearCrash() {}
        private val reminders = ArrayList<Reminder>()
        override fun addReminder(r: Reminder) { reminders += r }
        override fun removeReminder(id: String) { reminders.removeAll { it.id == id } }
        override fun upcomingReminders(): List<Reminder> = reminders.toList()
        override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) { started = items to index }
    }

    private val repo: Repository
    private val vm: AppViewModel

    init {
        CatalogStore(dir.toPath()).save("p1", listOf(
            Channel("1", "ORF 1", MediaKind.LIVE, "a", "AT"), Channel("2", "ORF 2", MediaKind.LIVE, "a", "AT"), Channel("3", "ZDF", MediaKind.LIVE, "b", "DE"),
            Channel("10", "Film A", MediaKind.MOVIE, "m", "Kino", extension = "mkv"), Channel("11", "Film B", MediaKind.MOVIE, "m", "Kino"),
            Channel("20", "Serie", MediaKind.SERIES, "s", "Serien"), Channel("21", "Andere Serie", MediaKind.SERIES, "s", "Serien"),
            Channel("4", "Nachtkanal", MediaKind.LIVE, "x", "XXX"),
        ))
        val s = Settings(MemoryKv(), "Test")
        s.playlists = listOf(PlaylistConfig("p1", "Test", PlaylistConfig.Type.XTREAM, server = "http://127.0.0.1:9", username = "u", password = "p"))
        s.activeIds = setOf("p1")
        s.setLastRefresh("p1", System.currentTimeMillis())
        repo = Repository(dir, s)
        vm = runBlocking(main) { AppViewModel(scope, repo, platform) }
        runBlocking { withTimeout(20_000) { vm.state.first { it.catalog != null && !it.busy } } }
    }

    @AfterTest fun close() { scope.cancel(); main.close() }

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
        assertNull(repo.positions[film.key])
        val clip = film.copy(key = "m|p1|kurz")
        repo.positions.note(clip, 20, 40)
        assertNull(repo.positions[clip.key])
        repo.positions.note(clip, 40, 40)
        assertTrue(repo.positions[clip.key]!!.done, "kurz, aber ganz angesehen")
        repo.positions.forget(clip.key!!)
        repo.positions.note(film, 2592, 6000)
        assertEquals(2587, repo.positions.startAt(film))
        assertEquals(listOf("Film A"), vm.resumeItems(MediaKind.MOVIE).map { it.channel.name })
        repo.positions.note(film, 3, 6000)
        assertTrue(repo.positions.startAt(film) == 0L && vm.resumeItems(MediaKind.MOVIE).isEmpty(), "von vorn begonnen und gleich wieder zu")
        repo.positions.note(film, 2592, 6000)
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

    /** „Weiterschauen“ über das Konto: zwei Geräte, je Film zählt das zuletzt Angesehene, Entferntes bleibt weg. */
    @Test
    fun positionsOnAllDevices() {
        val tv = Positions(dir.toPath() / "tv.json")
        val phone = Positions(dir.toPath() / "handy.json")
        fun film(id: String, parent: String? = null) = PlayItem("Film $id", "x", live = false, streamId = id, sourceId = "p1", key = "m|p1|$id", parent = parent)
        var account: at.streamdock.json.JSONObject? = null
        fun sync(p: Positions): Boolean = p.merge(account?.let { at.streamdock.json.JSONObject(it.toString()) }).also { if (it) account = p.export() }

        tv.note(film("1"), 600, 6000)
        assertTrue(tv.changed)
        assertTrue(sync(tv) && !tv.changed, "Neues hochladen")
        assertTrue(!sync(phone), "nur übernommen, nichts Eigenes")
        assertEquals(600L, phone["m|p1|1"]!!.pos)
        assertTrue(!sync(tv) && !sync(phone), "danach ist Ruhe")

        // Am Handy weitergeschaut, am Fernseher einen anderen Film begonnen
        Thread.sleep(5)
        phone.note(film("1"), 900, 6000)
        tv.note(film("2"), 120, 5000)
        assertTrue(sync(phone)); assertTrue(sync(tv)); assertTrue(!sync(phone))
        for (p in listOf(tv, phone)) assertEquals(listOf(900L, 120L), listOf(p["m|p1|1"]!!.pos, p["m|p1|2"]!!.pos))

        // Am Fernseher entfernt: kommt vom Handy nicht zurück; wieder angesehen gilt es wieder
        Thread.sleep(5)
        tv.forget("m|p1|1")
        assertTrue(sync(tv)); assertTrue(!sync(phone))
        assertNull(phone["m|p1|1"]); assertNull(tv["m|p1|1"])
        Thread.sleep(5)
        phone.note(film("1"), 300, 6000)
        assertTrue(sync(phone)); assertTrue(!sync(tv))
        assertEquals(300L, tv["m|p1|1"]!!.pos)

        // Abmelden leert nur das Gerät
        phone.clear()
        assertTrue(!sync(phone))
        assertEquals(2, phone.all.value.size)

        // Ein Gerät mit falschem Jahr darf den anderen nicht jahrelang seinen Stand aufzwingen
        val future = System.currentTimeMillis() + 4L * 365 * 24 * 3600 * 1000
        val list = account!!.getJSONArray("items")
        (0 until list.length()).map { list.getJSONObject(it) }.first { it.optString("k") == "m|p1|1" }.put("p", 77).put("t", future)
        assertTrue(sync(tv), "der eigene Stand gilt weiter und geht wieder ins Konto")
        Thread.sleep(5)
        tv.note(film("1"), 1_200, 6000)
        assertTrue(sync(tv)); assertTrue(!sync(phone))
        assertEquals(listOf(1_200L, 1_200L), listOf(tv["m|p1|1"]!!.pos, phone["m|p1|1"]!!.pos))
    }

    /** Anbieter gerade entfernt: nicht einfach den ersten anderen Eintrag der Liste starten. */
    @Test
    fun nothingElseStarts() {
        started = null
        val c = item("3", MediaKind.LIVE)
        val lost = c.copy(channel = c.channel.copy(streamId = "s9", name = "Weg", source = "gibt-es-nicht"))
        vm.play(listOf(c, lost), 1)
        assertNull(started)
        assertTrue("Weg" in vm.state.value.error.orEmpty())
        vm.play(listOf(lost, c), 1)
        assertEquals("s9" to 0, "s9" to started!!.second)
        assertEquals(1, started!!.first.size)
    }

    @Test
    fun longListsAreCut() {
        val c = item("3", MediaKind.LIVE)
        val many = List(5_000) { i -> c.copy(channel = c.channel.copy(streamId = "s$i", name = "Sender $i")) }
        for (i in listOf(0, 999, 2_500, 4_999)) {
            vm.play(many, i)
            val (items, index) = started!!
            assertEquals(2_000, items.size)
            assertEquals("Sender $i", items[index].title)
        }
        assertEquals("Sender 3000", started!!.first.first().title, "am Ende der Liste die letzten 2000")
    }

    /** Zwischen zwei Sendern wechseln, auch wenn man in den zweiten nur kurz hineinschaut. */
    @Test
    fun backAndForth() {
        val r = repo.recents
        fun open(id: String): Pair<List<PlayItem>, Int> { vm.play(listOf(item(id, MediaKind.LIVE)), 0); return started!! }
        fun watch(id: String): Pair<List<PlayItem>, Int> = open(id).also { r.watched(it.first, it.second) }
        fun jump(from: Pair<List<PlayItem>, Int>) = r.jump(from.first, from.second)?.item?.title
        fun last(at: Pair<List<PlayItem>, Int>) = r.last(at.first[at.second])?.item?.title
        assertNull(jump(open("1")), "noch kein letzter Sender")
        assertNull(r.last(null), "…und dabei merkt er sich auch nichts")
        watch("1")
        val zdf = watch("3")
        val orf2 = open("2")                                              // keine 10 s
        assertEquals("ZDF", jump(orf2))
        assertEquals("ORF 2", last(zdf), "zurück zu dem, der gerade lief, nicht zu einem dritten")
        assertEquals(listOf("ZDF", "ORF 1"), vm.recentChannels().map { it.channel.name }, "„Zuletzt gesehen“ zählt weiter erst ab 10 s")
        repeat(3) {
            assertEquals("ORF 2", jump(zdf))
            assertEquals("ZDF", jump(orf2))
        }
        r.watched(zdf.first, zdf.second)
        assertEquals("ORF 2", last(zdf), "läuft er dann länger, bleibt das Paar")
        val orf1 = watch("1")
        assertEquals("ZDF", last(orf1), "ein dritter: zurück zu dem davor")
        // Erwachsenen-Sender und Filme nie
        assertEquals("ORF 1", jump(open("4")))
        assertEquals("ZDF", last(orf1))
        assertNull(r.jump(listOf(PlayItem("Film A", "x", live = false, streamId = "10", sourceId = "p1")), 0))
        assertNull(r.jump(emptyList(), 0))
        // Langer Name im Hinweis
        fun name(t: String) = Recents.Stop(listOf(PlayItem(t, "x", live = true)), 0).name
        assertEquals("ORF 1", name(" ORF 1 "))
        assertEquals("1234567890123456789012345678", name("1234567890123456789012345678"))
        assertEquals("123456789012345678901234567…", name("12345678901234567890123456789"))
        assertEquals("12345678901234567890123456…", name("12345678901234567890123456\uD83D\uDCFA 4K"), "kein halbes Zeichen am Ende")
    }

    @Test
    fun lastChannels() {
        val r = repo.recents
        fun watch(id: String): PlayItem {
            vm.play(listOf(item(id, MediaKind.LIVE)), 0)
            val (items, index) = started!!
            r.watched(items, index)
            return items[index]
        }
        fun names() = vm.recentChannels().map { it.channel.name }
        assertNull(r.last(null))
        val orf1 = watch("1")
        assertNull(r.last(orf1), "der erste Sender hat keinen Vorgänger")
        val zdf = watch("3")
        assertEquals("ORF 1", r.last(zdf)!!.item.title)
        assertEquals(listOf("ZDF", "ORF 1"), names())
        // Hin und her, auch wenn man nur kurz schaut
        assertEquals("ZDF", r.last(orf1)!!.item.title)
        val orf2 = watch("2")
        assertEquals("ZDF", r.last(orf2)!!.item.title)
        assertEquals(listOf("ORF 1", "ORF 2"), r.last(orf1)!!.items.map { it.title }, "samt der Liste, aus der er kam")
        assertEquals("ORF 2", r.last(PlayItem("Neu", "x", live = true, streamId = "99", sourceId = "p1"))!!.item.title)
        watch("4")
        assertEquals(listOf("ORF 2", "ZDF", "ORF 1"), names(), "Erwachsenen-Sender merkt sich die App nicht")
        r.watched(listOf(PlayItem("Film A", "x", live = false, streamId = "10", sourceId = "p1")), 0)
        assertEquals(3, names().size, "Filme gehören nicht dazu")
        assertTrue(vm.isRecent(item("3", MediaKind.LIVE)))
        vm.forgetRecent(item("3", MediaKind.LIVE))
        assertEquals(listOf("ORF 2", "ORF 1"), names())
        assertEquals(listOf("ORF 2"), vm.againCategory(MediaKind.LIVE, emptyMap(), r.all.value.take(1))!!.items.map { it.channel.name })
        assertNull(vm.againCategory(MediaKind.LIVE, emptyMap(), r.all.value, only = "anderer"))
        // Nach einem Neustart noch da, höchstens 30
        val file = dir.toPath() / "recent.json"
        assertTrue(generateSequence { Thread.sleep(50); Recents(file).all.value.map { it.id } }.take(60).any { it == listOf("2", "1") })
        repeat(40) { r.watched(listOf(PlayItem("$it", "u$it", live = true, streamId = "n$it", sourceId = "p1")), 0) }
        assertEquals(30, r.all.value.size)
        r.clear()
        assertTrue(r.all.value.isEmpty() && r.last(null) == null)
    }

    @Test
    fun handledReminderIsGone() {
        val now = System.currentTimeMillis() / 1000
        val show = XtreamClient.EpgEntry("Tatort", now + 30, now + 5_400)
        for (switch in listOf(true, false)) {
            started = null
            vm.addReminder(item("2", MediaKind.LIVE), show, switch = switch)
            val r = vm.state.value.reminders.single()
            assertTrue(r.due(now) && r.switchNow(now) == switch)
            if (switch) vm.switchFor(r) else vm.watch(r)
            assertEquals("ORF 2", started!!.let { (items, i) -> items[i].title })
            assertTrue(vm.state.value.reminders.isEmpty(), "sonst schaltet die App nach jedem Neustart während der Sendung wieder um")
        }
    }

    @Test
    fun reminderTimes() {
        val r = Reminder("x", "Tatort", "ORF 2", "p1", "2", start = 1_000, end = 8_200, switch = true)
        assertEquals(listOf(false, true, true, false), listOf(939L, 940L, 8_199L, 8_200L).map { r.due(it) })
        assertEquals(listOf(true, true, false), listOf(940L, 1_119L, 1_120L).map { r.switchNow(it) }, "mitten in der Sendung lieber fragen")
        assertEquals(listOf(true, true, false), listOf(1_000L, 2_799L, 2_800L).map { r.copy(end = 0).due(it) }, "ohne Ende im Programm")
        assertEquals(listOf(true, false), listOf(1_000L, 2_800L).map { r.copy(end = 0).until > it })
    }

    @Test
    fun clock() {
        assertEquals("0:05", Positions.clock(5))
        assertEquals("43:12", Positions.clock(2592))
        assertEquals("1:43:12", Positions.clock(6192))
    }
}
