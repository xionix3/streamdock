package at.streamdock

import at.streamdock.app.data.CatalogStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Repository
import at.streamdock.app.data.Settings
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.Platform
import at.streamdock.app.ui.UiState
import at.streamdock.core.Channel
import at.streamdock.core.MediaKind
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Die App startet, bevor das WLAN da ist (Fernseher): Sobald es kommt, lädt sie von selbst, und die Fehlermeldung verschwindet. */
class NetworkBackTest {
    private val dir = Files.createTempDirectory("sd-netz").toString()
    private val main = Executors.newSingleThreadExecutor { r -> Thread(r, "main-test").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val port = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).run { start(); address.port.also { stop(0) } }
    private var server: HttpServer? = null
    private val logins = AtomicInteger()
    /** So lange wartet der Anbieter mit der Antwort und schickt dann diesen Code. */
    @Volatile private var slow = 0L
    @Volatile private var code = 200
    /** Bei den Filmen reißt die Verbindung ab. */
    @Volatile private var torn = false
    private lateinit var settings: Settings

    private val platform = object : Platform {
        override val versionName = "test"
        override fun writeCrash(title: String, e: Throwable) = throw AssertionError(title, e)
        override fun readCrash(): String? = null
        override fun clearCrash() {}
        override fun addReminder(r: Reminder) {}
        override fun removeReminder(id: String) {}
        override fun upcomingReminders(): List<Reminder> = emptyList()
        override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) {}
    }

    /** Netz da: Anbieter mit drei Sendern. */
    private fun online() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
            createContext("/") { ex ->
                val action = ex.requestURI.query.orEmpty().split('&').firstOrNull { it.startsWith("action=") }?.substringAfter('=')
                if (action == null) logins.incrementAndGet()
                val c = code
                Thread.sleep(slow)
                if (torn && action == "get_vod_streams") { ex.sendResponseHeaders(200, 5_000); ex.responseBody.write("[{\"name\":\"Film 1\",".encodeToByteArray()); ex.close(); return@createContext }
                val body = when (action) {
                    null -> """{"user_info":{"auth":1,"status":"Active"}}"""
                    "get_live_categories" -> """[{"category_id":"1","category_name":"AT"}]"""
                    "get_live_streams" -> (1..3).joinToString(",", "[", "]") { """{"name":"Sender $it","stream_id":$it,"category_id":"1"}""" }
                    "get_vod_streams" -> (1..2).joinToString(",", "[", "]") { """{"name":"Film $it","stream_id":${it + 50},"category_id":"1","container_extension":"mkv"}""" }
                    else -> "[]"
                }.encodeToByteArray()
                ex.sendResponseHeaders(c, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            executor = Executors.newFixedThreadPool(4) { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
    }

    private fun app(list: List<Channel> = emptyList()): AppViewModel {
        if (list.isNotEmpty()) CatalogStore(dir.toPath()).save("p1", list)
        val s = Settings(MemoryKv(), "Test").also { settings = it }
        s.playlists = listOf(PlaylistConfig("p1", "Test", PlaylistConfig.Type.XTREAM, server = "http://127.0.0.1:$port", username = "u", password = "p"))
        s.activeIds = setOf("p1")
        return runBlocking(main) { AppViewModel(scope, Repository(dir, s), platform) }
    }

    private fun AppViewModel.wait(what: String, ok: (UiState) -> Boolean): UiState =
        runBlocking { runCatching { withTimeout(15_000) { state.first(ok) } }.getOrElse { throw AssertionError("$what: ${state.value.error}, ${state.value.catalog?.items?.size} Einträge") } }

    @AfterTest fun close() { scope.cancel(); server?.stop(0); main.close() }

    @Test
    fun startBeforeNetwork() {
        val vm = app()
        vm.wait("ohne Netz: Fehler") { !it.busy && it.error != null && it.catalog == null }
        online()
        runBlocking(main) { vm.onNetwork() }
        val s = vm.wait("mit Netz: Liste") { !it.busy && it.catalog != null }
        assertEquals(5, s.catalog!!.items.size)
        assertNull(s.error)
        // Alles gut: Kommt das Netz noch einmal (WLAN ↔ Mobilfunk), wird nichts geladen
        val n = logins.get()
        runBlocking { withContext(main) { vm.onNetwork() }; delay(600) }
        assertEquals(n, logins.get())
    }

    @Test
    fun oldListIsRefreshed() {
        val vm = app(listOf(Channel("7", "Alter Sender", MediaKind.LIVE, "a", "AT")))
        val s = vm.wait("ohne Netz: alte Liste und Meldung") { !it.busy && it.error != null }
        assertEquals("Alter Sender", s.catalog!!.items.single().channel.name)
        online()
        runBlocking(main) { vm.onNetwork() }
        assertNull(vm.wait("mit Netz: neue Liste") { !it.busy && it.catalog?.items?.size == 5 }.error)
    }

    /** PC und iPhone erfahren nicht, wann das Netz kommt – dort zählt, dass man die App wieder nach vorne holt. */
    @Test
    fun backToTheApp() {
        val vm = app()
        vm.wait("ohne Netz: Fehler") { !it.busy && it.error != null }
        online()
        runBlocking(main) { vm.onForeground() }
        assertNull(vm.wait("beim Zurückkommen: Liste") { !it.busy && it.catalog?.items?.size == 5 }.error)
    }

    @Test
    fun networkComesWhileLoading() {
        slow = 900; code = 503
        online()
        val vm = app()
        runBlocking { delay(300); withContext(main) { vm.onNetwork() }; code = 200; slow = 0 }
        assertNotNull(vm.wait("zweiter Versuch von selbst") { !it.busy && it.catalog != null }.catalog)
    }

    /** Erstes Laden, bei den Filmen bricht die Verbindung ab: sagen, dass sie fehlen, und nicht erst morgen wieder versuchen. */
    @Test
    fun filmsTornOff() {
        torn = true
        online()
        val vm = app()
        val s = vm.wait("Sender da, Hinweis auf Filme") { !it.busy && it.error != null }
        assertEquals(3, s.catalog!!.items.size)
        assertTrue("Filme gerade nicht zu laden" in s.error!!, s.error)
        assertTrue(settings.retryAt("p1") - System.currentTimeMillis() in 25 * 60_000L..31 * 60_000L)
        // Netz ist wieder in Ordnung: Der Anbieter wird noch einmal geladen, obwohl seine Liste ganz frisch ist
        torn = false
        runBlocking(main) { vm.onNetwork() }
        assertNull(vm.wait("Filme kommen nach") { !it.busy && it.catalog?.items?.size == 5 }.error)
        assertEquals(0L, settings.retryAt("p1"))
    }
}
