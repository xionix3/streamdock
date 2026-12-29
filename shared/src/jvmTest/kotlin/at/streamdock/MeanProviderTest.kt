package at.streamdock

import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Repository
import at.streamdock.app.data.Settings
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.Platform
import at.streamdock.app.ui.groupFavorites
import at.streamdock.core.FavoriteResolver
import at.streamdock.core.MediaKind
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONException
import at.streamdock.json.JSONObject
import at.streamdock.json.JsonReader
import at.streamdock.json.JsonToken
import at.streamdock.json.StringCharInput
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.encodeUtf8
import okio.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Was macht die App, wenn der Anbieter Unsinn schickt? Ein kleiner Server gibt die üblichen Antworten – nur fehlen darin zufällig
 * Werte, sind falsch, doppelt oder abgeschnitten. Erwartet: kein Programmfehler, keine doppelten Schlüssel in Listen (daran
 * stürzt die Oberfläche ab), Favoriten und bisherige Sender bleiben.
 */
class MeanProviderTest {
    private val dir = Files.createTempDirectory("sd-mean").toString()
    private val main = Executors.newSingleThreadExecutor { r -> Thread(r, "main-test").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val faults = Collections.synchronizedList(ArrayList<String>())
    /** null = anständig, sonst wird gewürfelt. */
    @Volatile private var dice: Random? = null
    @Volatile private var started: PlayItem? = null
    /** Feste Antwort je Aktion (geht vor). */
    private val fixed = HashMap<String, String>()

    private val server = System.setProperty("sun.net.httpserver.nodelay", "true").let { HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0) }.apply {
        createContext("/") { answer(it) }
        executor = Executors.newFixedThreadPool(4) { r -> Thread(r).apply { isDaemon = true } }
        start()
    }

    private val platform = object : Platform {
        override val versionName = "test"
        override fun writeCrash(title: String, e: Throwable) { faults += title + ": " + e.stackTraceToString() }
        override fun readCrash(): String? = null
        override fun clearCrash() {}
        override fun addReminder(r: Reminder) {}
        override fun removeReminder(id: String) {}
        override fun upcomingReminders(): List<Reminder> = emptyList()
        override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) { check(index in items.indices); started = items[index] }
    }
    private val settings = Settings(MemoryKv(), "Test").apply {
        playlists = listOf(PlaylistConfig("p1", "Test", PlaylistConfig.Type.XTREAM, server = "http://127.0.0.1:${server.address.port}", username = "u", password = "p"))
        activeIds = setOf("p1")
    }
    private val repo = Repository(dir, settings)
    private val vm = runBlocking(main) { AppViewModel(scope, repo, platform) }

    @AfterTest fun close() { scope.cancel(); server.stop(0); main.close() }

    // ---------------------------------------------------------------- Anbieter

    /** Uhrzeit beim Anbieter – er steht in Indien (5½ Stunden voraus). */
    private fun theirs(t: Long) = java.time.LocalDateTime.ofEpochSecond(t + 19_800, 0, java.time.ZoneOffset.UTC).toString().replace('T', ' ').let { if (it.length == 16) "$it:00" else it }
    private fun obj(vararg v: Pair<String, Any?>) = linkedMapOf(*v)
    private fun cats(what: String) = List(4) { obj("category_id" to "${it + 1}", "category_name" to "$what ${"ABCD"[it]}", "parent_id" to 0) }

    private fun good(q: Map<String, String>): Any = when (q["action"]) {
        null -> obj("user_info" to obj("auth" to 1, "status" to "Active", "exp_date" to "1893456000", "max_connections" to "1"),
            "server_info" to obj("url" to "x", "timezone" to "Asia/Kolkata", "timestamp_now" to System.currentTimeMillis() / 1000, "time_now" to theirs(System.currentTimeMillis() / 1000)))
        "get_live_categories" -> cats("AT|")
        "get_vod_categories" -> cats("DE| Filme")
        "get_series_categories" -> cats("Serien")
        "get_live_streams" -> List(40) { obj("num" to it, "name" to "AT: Sender ${it + 1} HD", "stream_id" to 100 + it, "stream_icon" to "", "epg_channel_id" to "s$it.at", "category_id" to "${it % 4 + 1}",
            "tv_archive" to if (it % 2 == 0) 1 else 0, "tv_archive_duration" to if (it % 2 == 0) "7" else 0) }
        "get_vod_streams" -> List(30) { obj("name" to "DE - Film $it", "stream_id" to 500 + it, "category_id" to "${it % 4 + 1}", "container_extension" to "mkv") }
        "get_series" -> List(12) { obj("name" to "Serie $it", "series_id" to 900 + it, "cover" to null, "category_id" to "${it % 4 + 1}") }
        "get_vod_info" -> obj("info" to obj("plot" to "Handlung &amp; <i>mehr</i>", "releasedate" to "2021-02-03", "duration_secs" to 5400, "rating" to 6.5, "cast" to "A, B", "genre" to "Drama"),
            "movie_data" to obj("stream_id" to 500, "name" to "Film"))
        "get_series_info" -> obj("info" to obj("name" to "x", "plot" to "Worum es geht", "releaseDate" to "2020-01-01"), "episodes" to (1..2).associate { s -> "$s" to List(3) { obj("id" to "${s * 10 + it}", "episode_num" to it + 1, "title" to "Folge $it", "container_extension" to "mp4", "season" to s) } })
        // Zwei Tage zurück und einer voraus, je eine Stunde; die ältesten gibt es nicht mehr
        "get_simple_data_table" -> obj("epg_listings" to List(72) {
            val start = System.currentTimeMillis() / 1000 / 3600 * 3600 + (it - 48) * 3600
            obj("title" to "Folge $it".encodeUtf8().base64(), "description" to "Text &uuml; $it".encodeUtf8().base64(), "start" to theirs(start), "end" to theirs(start + 3600),
                "start_timestamp" to "$start", "stop_timestamp" to "${start + 3600}", "now_playing" to if (it == 48) 1 else 0, "has_archive" to if (it in 10..47) 1 else 0)
        })
        else -> {
            val now = System.currentTimeMillis() / 1000
            obj("epg_listings" to List(5) { obj("title" to "Sendung $it".encodeUtf8().base64(), "start_timestamp" to "${now + it * 1800 - 600}", "stop_timestamp" to "${now + it * 1800 + 1200}") })
        }
    }

    private val rubbish: List<Any?> = listOf(null, "", "abc", " ", "0", -1, 1e300, "99999999999999999999999", true, false, emptyList<Any>(), emptyMap<String, Any>(),
        "\u0000\u001F\t\n", "🏈 ÄÖÜ\uD83D", "x".repeat(3000), "'\"<b>&amp;\\", listOf(1, listOf(2)), mapOf("a" to null))

    private fun spoil(v: Any?, r: Random): Any? = when {
        r.nextInt(40) == 0 -> rubbish.random(r)
        v is Map<*, *> -> v.entries.filter { r.nextInt(40) != 0 }.associate { (k, x) -> k to spoil(x, r) }
        v is List<*> -> v.flatMap { x -> if (r.nextInt(12) == 0) listOf(spoil(x, r), x, x) else listOf(spoil(x, r)) }
        else -> v
    }

    private fun json(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply { v.forEach { (k, x) -> put(k.toString(), json(x)) } }
        is List<*> -> JSONArray().apply { v.forEach { put(json(it)) } }
        else -> v
    }

    /** Wie oft welche Aktion verlangt wurde. */
    private val asked = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun answer(ex: HttpExchange) {
        val q = ex.requestURI.query.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        asked.merge(q["action"].orEmpty(), 1, Int::plus)
        val r = dice?.let { synchronized(it) { Random(it.nextInt()) } }
        var body = (fixed[q["action"].orEmpty()] ?: json(if (r != null) spoil(good(q), r) else good(q)).toString()).encodeToByteArray()
        var code = 200
        // Bei der Anmeldung seltener, sonst käme man kaum je weiter
        if (r != null && r.nextInt(if (q["action"] == null) 12 else 5) == 0) when (r.nextInt(6)) {
            0 -> body = body.copyOf(r.nextInt(body.size + 1))
            1 -> repeat(1 + body.size / 200) { if (body.isNotEmpty()) body[r.nextInt(body.size)] = r.nextInt().toByte() }
            2 -> body = "<html><body>Wartungsarbeiten</body></html>".encodeToByteArray()
            3 -> body = ByteArray(0)
            4 -> code = listOf(401, 403, 404, 429, 500, 503, 512).random(r)
            else -> body = json(rubbish.random(r)).toString().encodeToByteArray()
        }
        ex.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    // ---------------------------------------------------------------- Prüfungen

    private fun refresh() = runBlocking {
        withContext(main) { vm.load(force = true) }
        withContext(main) {}                                    // erst ab hier läuft das Laden („busy“)
        withTimeout(20_000) { vm.state.first { !it.busy } }
    }

    private fun unique(what: String, keys: List<Any>) = assertEquals(keys.size, keys.toSet().size, "$what: doppelte Schlüssel " + keys.groupBy { it }.filterValues { it.size > 1 }.keys.take(3))

    private suspend fun <T> tolerant(block: suspend () -> List<T>): List<T> = try { block() } catch (_: IOException) { emptyList() }

    @Test
    fun rubbishDoesNoHarm() {
        refresh()
        val s0 = vm.state.value
        assertEquals(82, s0.catalog!!.items.size, s0.error)
        runBlocking(main) {
            for (i in 1..6) vm.addFavorite(s0.catalog!!.items[i * 5], if (i % 2 == 0) "Gruppe" else "Favoriten")
            vm.addFavorite(s0.catalog!!.items.first { it.channel.kind == MediaKind.SERIES }, "Gruppe")
        }
        runBlocking { withTimeout(5_000) { vm.state.first { it.favorites.size == 7 } } }
        val favs = vm.state.value.favorites.map { it.id }

        val rounds = (System.getProperty("mean.rounds") ?: "120").toInt()
        val seed = (System.getProperty("mean.seed") ?: "1").toInt()
        for (round in 1..rounds) {
            val r = Random(seed * 100_003 + round)
            dice = r
            refresh()
            val s = vm.state.value
            assertEquals(favs, s.favorites.map { it.id }, "Runde $round: Favoriten")
            assertTrue(s.catalog != null && s.catalog!!.items.any { it.channel.kind == MediaKind.LIVE }, "Runde $round: Sender weg (${s.error})")
            for ((kind, groups) in s.categories) unique("Runde $round, $kind", groups.map { it.key })
            unique("Runde $round, Programm", vm.guideChannels(false).map { it.channel.uid })
            for (g in s.groups) unique("Runde $round, Gruppe $g", s.groupFavorites(g).map { it.id })
            // Zwischendurch etwas ändern: gemerkte Zuordnungen müssen dieselben sein wie neu gerechnete
            runBlocking(main) { vm.moveFavorite(s.favorites.random(r), 1); vm.sortGroupAz("Gruppe") }
            runBlocking { repeat(3) { withContext(main) {} } }
            val after = vm.state.value
            for (f in after.favorites) assertEquals(FavoriteResolver.resolve(f, after.catalog!!).channel, after.resolutions[f.id]?.channel, "Runde $round: ${f.label}")
            runBlocking(main) {
                val live = s.catalog!!.items.filter { it.channel.kind == MediaKind.LIVE }
                for (c in List(3) { live.random(r) }) {
                    unique("Runde $round, Programm von ${c.channel.name}", tolerant { vm.programme(c) }.map { "${it.start}-${it.title}" })
                    unique("Runde $round, Player-Programm", vm.epgFor(PlayItem("", "", true, c.channel.streamId, c.channel.source), 12).map { "${it.start}-${it.title}" })
                    vm.requestEpg(c)
                    vm.play(listOf(c), 0)
                    val past = tolerant { vm.pastShows(c) }
                    unique("Runde $round, Archiv von ${c.channel.name}", past.map { it.start })
                    assertTrue(past.isEmpty() || vm.hasArchive(c))
                    past.randomOrNull(r)?.let { vm.playPast(c, it) }
                }
                for (c in List(3) { s.catalog!!.items.random(r) }) { vm.play(listOf(c), 0); vm.closeSeries(); vm.alternatives(s.favorites.random(r)) }
                val serie = s.catalog!!.items.filter { it.channel.kind == MediaKind.SERIES }.randomOrNull(r)
                val film = s.catalog!!.items.filter { it.channel.kind == MediaKind.MOVIE }.randomOrNull(r)
                if (film != null) tolerant { listOf(vm.filmInfo(film)) }.forEach { assertTrue(it.minutes in 0..1_440 && it.facts.length < 400, it.facts) }
                if (serie != null) tolerant { vm.loadEpisodes(serie.channel) { about -> assertTrue(about.plot.length <= 3_000) } }.let { eps -> if (eps.isNotEmpty()) vm.playEpisodes(serie.channel, eps, eps.indices.random(r)) }
                vm.searchChannels(listOf("sender 1", "🏈", "\u0000", "", "at", "film").random(r))
            }
            assertEquals(emptyList(), faults.toList(), "Runde $round")
        }
        dice = null
        refresh()
        val s = vm.state.value
        assertEquals(82, s.catalog!!.items.size, "danach ist alles wieder wie vorher (${s.error})")
        assertEquals(null, s.error)
        assertEquals(7, s.favorites.count { s.resolutions[it.id]?.channel != null }, "alle Favoriten wieder zugeordnet")
        val info = runBlocking(main) { vm.filmInfo(s.catalog!!.items.first { it.channel.kind == MediaKind.MOVIE }) }
        assertEquals("Handlung & mehr" to "2021 · 1 Std. 30 Min. · Drama · ★ 6,5", info.plot to info.facts)
        var plot = ""
        assertEquals(6, runBlocking(main) { vm.loadEpisodes(s.catalog!!.items.first { it.channel.kind == MediaKind.SERIES }.channel) { plot = it.plot } }.size)
        assertEquals("Worum es geht", plot)
    }

    /** „Jetzt/Danach“: Offene Listen fragen jede halbe Minute – beim Anbieter kommt trotzdem nur an, was nötig ist. */
    @Test
    fun programmeIsNotAskedAgainAndAgain() {
        refresh()
        val live = vm.state.value.catalog!!.items.filter { it.channel.kind == MediaKind.LIVE }
        fun ask(times: Int) = runBlocking { repeat(times) { withContext(main) { live.take(5).forEach(vm::requestEpg) }; kotlinx.coroutines.delay(150) } }
        ask(6)
        assertEquals(5, asked["get_short_epg"])
        assertEquals("Sendung 0", runBlocking(main) { vm.nowOn(PlayItem("", "", true, live[0].channel.streamId, live[0].channel.source)) })
        // Ohne Ende-Angabe bzw. ganz ohne Programm genauso
        fixed["get_short_epg"] = """{"epg_listings":[{"title":"${"Irgendwas".encodeUtf8().base64()}","start_timestamp":"${System.currentTimeMillis() / 1000 - 60}","stop_timestamp":"0"}]}"""
        runBlocking { repeat(4) { withContext(main) { vm.requestEpg(live[6]) }; kotlinx.coroutines.delay(150) } }
        fixed["get_short_epg"] = "[]"
        runBlocking { repeat(4) { withContext(main) { vm.requestEpg(live[7]) }; kotlinx.coroutines.delay(150) } }
        assertEquals(7, asked["get_short_epg"])
        // Antwort reißt ab: nicht gleich wieder – aber sobald das Netz wieder kommt
        fixed["get_short_epg"] = """{"epg_listings":[{"title":"""
        runBlocking { repeat(4) { withContext(main) { vm.requestEpg(live[8]) }; kotlinx.coroutines.delay(150) } }
        assertEquals(8, asked["get_short_epg"])
        fixed.remove("get_short_epg")
        runBlocking { withContext(main) { vm.onNetwork(); vm.requestEpg(live[8]); vm.requestEpg(live[0]) }; kotlinx.coroutines.delay(300) }
        assertEquals(9, asked["get_short_epg"])
        assertEquals(5, vm.epg.value[live[8].channel.uid]?.size)
    }

    /** Archiv: neueste zuerst, nur was es noch gibt, und die Adresse in der Ortszeit des Anbieters. */
    @Test
    fun pastShows() {
        refresh()
        val live = vm.state.value.catalog!!.items.filter { it.channel.kind == MediaKind.LIVE }
        val c = live.first { it.channel.streamId == "100" }
        assertEquals(listOf(7, 0), listOf(c, live.first { it.channel.streamId == "101" }).map { it.channel.archive })
        val list = runBlocking(main) { vm.pastShows(c) }
        assertEquals((48 downTo 10).map { "Folge $it" }, list.map { it.title }, "die laufende zuerst, die ältesten gibt es nicht mehr")
        assertTrue(list[0].running() && !list[1].running())
        val show = list[3]
        fun play(c: at.streamdock.core.IndexedChannel, s: at.streamdock.app.data.PastShow): PlayItem {
            started = null
            runBlocking(main) { vm.playPast(c, s) }
            return generateSequence { Thread.sleep(20); started ?: "" }.take(200).firstOrNull { it is PlayItem } as PlayItem
        }
        val item = play(c, show)
        val at = theirs(show.start).let { it.substring(0, 10) + ":" + it.substring(11, 13) + "-" + it.substring(14, 16) }
        val base = "http://127.0.0.1:${server.address.port}"
        assertEquals(listOf("$base/timeshift/u/p/70/$at/100.m3u8", "$base/timeshift/u/p/70/$at/100.ts"), item.archive!!.urls(show.start, 70).take(2))
        assertTrue(!item.live && item.key == "a|p1|100|${show.start}" && item.archive!!.live == null)
        assertEquals("AT: Sender 1 HD", play(c, list[0]).archive!!.live?.title, "eingeholt geht es mit dem Sender weiter")
        // Merkt sich, welche Form der Adresse der Anbieter nimmt
        item.archive!!.works(1)
        assertEquals(1, play(c, show).archive!!.form)
        // Kein Programm beim Anbieter: Stunden, und die Zeitzone von der Anmeldung
        for (nothing in listOf("[]", "{\"epg_listings\":[]}", "<html>")) {
            fixed["get_simple_data_table"] = nothing
            val hours = runBlocking(main) { vm.pastShows(c) }
            assertEquals(7 * 24, hours.size)
            assertTrue(hours[0].running() && hours[5].title.endsWith(" Uhr"))
            assertTrue(theirs(hours[5].start).substring(11, 13) in play(c, hours[5]).archive!!.urls(hours[5].start, 60)[1].substringAfter("/60/").substring(11, 13))
        }
        assertEquals(emptyList(), faults.toList())
    }

    /** Antwort an jeder erdenklichen Stelle abgerissen oder verfälscht: ein sauberer Fehler, nie eine Endlosschleife. */
    @Test
    fun cutOffAnywhere() {
        val doc = """{"a":[],"b":{},"c":[1,-2.5e3,"x\\u00e4\"y",true,null,[{"d":'e'},[[]]]], /* k */ "f":{"g":[{"h":"i"},{"j":[1,2]}],"l":false}}"""
        fun check(text: String) {
            try { JsonReader(StringCharInput(text)).use { it.skipValue() } } catch (_: JSONException) {}
            try { JsonReader(StringCharInput(text)).use { walk(it) } } catch (_: JSONException) {}
            try { JSONObject(text).toString() } catch (_: JSONException) {}
        }
        for (n in 0..doc.length) check(doc.substring(0, n))
        val r = Random(7)
        val odd = "[]{}\"',:;=#/*\\\n0-eE.tn\u0000\uD83D"
        repeat(20_000) {
            val b = StringBuilder(doc)
            repeat(r.nextInt(1, 5)) { b[r.nextInt(b.length)] = odd.random(r) }
            check(b.substring(0, r.nextInt(b.length + 1)))
        }
    }

    private fun walk(r: JsonReader) {
        when (r.peek()) {
            JsonToken.BEGIN_ARRAY -> { r.beginArray(); while (r.hasNext()) walk(r); r.endArray() }
            JsonToken.BEGIN_OBJECT -> { r.beginObject(); while (r.hasNext()) { r.nextName(); walk(r) }; r.endObject() }
            JsonToken.STRING, JsonToken.NUMBER -> r.nextString()
            else -> r.skipValue()
        }
    }

    /** Der Anbieter meldet sich an, liefert aber auf einmal nichts – das Bisherige bleibt, und zwar ohne Fehlerbericht. */
    @Test
    fun emptyAnswersKeepTheOldList() {
        refresh()
        fun count(k: MediaKind) = vm.state.value.catalog!!.items.count { it.channel.kind == k }
        for (nothing in listOf("[]", "null", "{}", "false", "{\"error\":\"overload\"}", "", "<html>Wartung</html>", "[{\"name\":")) {
            fixed["get_live_streams"] = nothing
            refresh()
            assertEquals(40, count(MediaKind.LIVE), nothing)
            assertTrue(vm.state.value.error!!.startsWith("Test: "), "$nothing: ${vm.state.value.error}")
            assertTrue(!vm.state.value.error!!.startsWith("Test: Test"), vm.state.value.error)
            fixed.clear()
            fixed["get_vod_streams"] = nothing
            refresh()
            assertEquals(listOf(40, 30, 12), listOf(count(MediaKind.LIVE), count(MediaKind.MOVIE), count(MediaKind.SERIES)), nothing)
            assertTrue("Filme gerade nicht zu laden" in vm.state.value.error.orEmpty(), "$nothing: ${vm.state.value.error}")
            fixed.clear()
        }
        // Nach ein paar Tagen ohne Filme stimmt es wohl
        settings.setLastFilled("p1", MediaKind.MOVIE, System.currentTimeMillis() - 4 * 86_400_000L)
        fixed["get_vod_streams"] = "[]"
        refresh()
        assertEquals(0, count(MediaKind.MOVIE))
        assertEquals(null, vm.state.value.error)
        assertEquals(emptyList(), faults.toList())
    }
}
