package at.streamdock.app.data

import at.streamdock.app.net.HttpClient
import at.streamdock.app.net.NetworkException
import at.streamdock.app.net.createHttpClient
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import at.streamdock.core.Channel
import at.streamdock.core.M3uParser
import at.streamdock.core.MediaKind
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/** Daten-Zugriff (Anbieter, Zwischenspeicher, Favoriten). [dirPath] = privates App-Verzeichnis. */
class Repository(dirPath: String, val settings: Settings, val http: HttpClient = createHttpClient()) {

    private val dir: Path = dirPath.toPath()
    private val catalogs = CatalogStore(dir)
    /** Wie weit Filme und Folgen angesehen sind. */
    val positions = Positions(dir / "positions.json")
    /** Zuletzt gesehene Sender. */
    val recents = Recents(dir / "recent.json")
    val guideFile: Path = dir / "epg.json"

    init {
        // Reste abgebrochener Schreibvorgänge (App mittendrin beendet) – eine große Senderliste hat leicht 30 MB
        runCatching {
            val old = currentTimeMillis() - 3_600_000L
            fileSystem.list(dir).filter { it.name.endsWith(".tmp") || it.name.endsWith(".part") }
                .filter { (fileSystem.metadataOrNull(it)?.lastModifiedAtMillis ?: 0L) < old }
                .forEach { fileSystem.delete(it) }
        }
    }

    fun loadGuide(): Guide? = Guide.read(guideFile)
    fun deleteGuide() { runCatching { fileSystem.delete(guideFile) } }
    private val favorites = FavoriteStore(dir / "favorites.json")

    fun loadFavorites(): FavoritesData = favorites.load()
    fun saveFavorites(d: FavoritesData) = favorites.save(d)
    fun deleteFavorites() = favorites.delete()
    fun favoritesToJson(d: FavoritesData) = favorites.toJson(d)
    fun favoritesFromJson(o: at.streamdock.json.JSONObject) = favorites.fromJson(o)

    /** Stand beim letzten Abgleich mit dem Server – Grundlage für den Drei-Wege-Abgleich. */
    private val favoritesBase = FavoriteStore(dir / "favorites-base.json")
    fun loadFavoritesBase(): FavoritesData? = favoritesBase.loadOrNull()
    fun saveFavoritesBase(d: FavoritesData) = favoritesBase.save(d)
    fun deleteFavoritesBase() = favoritesBase.delete()

    /** Zwischengespeicherte Liste – jeder Eintrag kennt seine Quelle (mehrere Anbieter gleichzeitig). */
    fun cached(p: PlaylistConfig): List<Channel>? = catalogs.load(p.id, source = p.id).also {
        // Von einer früheren Fassung: gleich im Hintergrund neu holen, sonst fehlten die Angaben zum Archiv bis zum nächsten Tag
        if (it != null && catalogs.outdated && settings.retryAt(p.id) == 0L) settings.setRetryAt(p.id, 1L)
    }
    fun deleteCache(id: String) = catalogs.delete(id)

    fun sync(account: Account) = SyncClient(http, account.serverUrl, account.token, settings.deviceName)
    fun syncAnonymous(serverUrl: String) = SyncClient(http, serverUrl, null, settings.deviceName)

    fun xtream(p: PlaylistConfig) = XtreamClient(http, p)

    /** Anbieter, bei denen das letzte Laden mittendrin abriss. */
    private val tornBefore = HashSet<String>()

    /**
     * Lädt die Senderliste neu vom Anbieter (nur die eingeschalteten Inhalte) und speichert sie lokal.
     * [warn]: Hinweis, wenn ein Teil nicht zu bekommen war · [account]: Angaben des Anbieters zum Zugang (Abo-Ende).
     */
    fun download(
        p: PlaylistConfig, progress: (String) -> Unit, reuse: (Channel) -> Channel = { it },
        warn: (String) -> Unit = {}, account: (XtreamClient.Account) -> Unit = {},
    ): List<Channel> {
        var torn = false
        val list: List<Channel> = when (p.type) {
            PlaylistConfig.Type.XTREAM -> {
                val x = xtream(p)
                x.reuse = reuse
                progress("${p.name}: Anmelden …")
                account(x.authenticate().also { a -> a.shift?.let { settings.setArchiveShift(p.id, it) } })
                val live = if (settings.loadLive) {
                    progress("${p.name}: Live-Sender …")
                    x.liveStreams(x.categories("get_live_categories")).also { list ->
                        if (vanished(p, MediaKind.LIVE, list)) throw IOException("Der Anbieter liefert gerade keine Sender – die bisherigen bleiben")
                    }
                } else emptyList()
                val movies = if (settings.loadMovies) {
                    progress("${p.name}: Filme …")
                    orOld(p, MediaKind.MOVIE, "Filme", warn, { torn = true }) { x.vodStreams(x.categories("get_vod_categories")) }
                } else emptyList()
                val series = if (settings.loadSeries) {
                    progress("${p.name}: Serien …")
                    orOld(p, MediaKind.SERIES, "Serien", warn, { torn = true }) { x.series(x.categories("get_series_categories")) }
                } else emptyList()
                live + movies + series
            }
            PlaylistConfig.Type.M3U -> if (Demo.isDemo(p)) Demo.channels() else {
                progress("${p.name}: Playlist …")
                http.execute("GET", p.m3uUrl).use { resp ->
                    if (!resp.isSuccessful) throw IOException(XtreamClient.refusal(resp.code))
                    M3uParser.parse(generateSequence { resp.body.readTextLine() }).map(reuse)
                }
            }
        }
        if (list.isEmpty()) throw IOException("leere Senderliste")
        try {
            catalogs.save(p.id, list)
            // Mittendrin abgerissen: nicht bis morgen warten, sondern in einer halben Stunde noch einmal – aber nur einmal hintereinander,
            // manche Anbieter schaffen ihre Filmliste nie
            val soon = if (torn) tornBefore.add(p.id) else { tornBefore.remove(p.id); false }
            settings.setLastRefresh(p.id, currentTimeMillis())
            settings.setRetryAt(p.id, if (soon) currentTimeMillis() + 30 * 60_000L else 0L)
        } catch (e: IOException) {
            // Voller Speicher (TV-Sticks haben wenig): Bis zum Beenden ist die neue Liste trotzdem da
            warn("${p.name}: Senderliste nicht gespeichert, ist am Gerät noch Platz frei? (${e.message ?: "Fehler"})")
        }
        // Xtream trägt die Quelle schon beim Lesen ein – keine Kopie aller Einträge (Speicher bei großen Listen)
        return if (list.all { it.source == p.id }) list else list.map { it.copy(source = p.id) }
    }

    /**
     * Filme/Serien sind optional. Liefert der Anbieter sie gerade nicht, bleiben die bisherigen – sonst wären sie bis zur
     * nächsten Aktualisierung einfach weg. Speichermangel weiterreichen: Dann bleibt die ganze bisherige Liste.
     */
    private inline fun orOld(
        p: PlaylistConfig, kind: MediaKind, what: String, warn: (String) -> Unit, torn: () -> Unit, block: () -> List<Channel>,
    ): List<Channel> = try {
        block().also { if (vanished(p, kind, it)) throw IOException("leere Liste vom Anbieter") }
    } catch (e: OutOfMemoryError) {
        throw e
    } catch (e: Throwable) {
        val old = cached(p)?.filter { it.kind == kind }.orEmpty()
        if (e is NetworkException) torn()
        // Noch gar keine: nur bei Netzproblemen etwas sagen – mancher Anbieter hat keine Filme und meldet dafür einen Fehler
        if (old.isNotEmpty()) warn("${p.name}: $what gerade nicht zu laden – die bisherigen bleiben (${e.message ?: "Fehler"})")
        else if (e is NetworkException) warn("${p.name}: $what gerade nicht zu laden (${e.message ?: "Fehler"})")
        old
    }

    /**
     * Auf einmal gar nichts mehr, obwohl der Anbieter die letzten Tage etwas geliefert hat: Das ist fast immer eine Störung
     * dort. Bleibt es dabei, stimmt es wohl (Paket geändert) – dann gilt die leere Liste.
     */
    private fun vanished(p: PlaylistConfig, kind: MediaKind, list: List<Channel>): Boolean {
        val now = currentTimeMillis()
        if (list.isEmpty()) return now - settings.lastFilled(p.id, kind) < 3 * 86_400_000L
        settings.setLastFilled(p.id, kind, now)
        return false
    }

    fun playUrl(p: PlaylistConfig, c: Channel): String? = c.url ?: when (c.kind) {
        MediaKind.LIVE -> xtream(p).liveUrl(c.streamId, settings.liveFormat)
        MediaKind.MOVIE -> xtream(p).movieUrl(c.streamId, c.extension ?: "mp4")
        MediaKind.SERIES -> null
    }
}

/** Zeile einer Playlist: üblich ist UTF-8, alte Listen sind aber noch in Latin-1 – sonst stünde statt „ö“ ein Fragezeichen da. */
internal fun BufferedSource.readTextLine(): String? {
    if (exhausted()) return null
    val end = indexOf('\n'.code.toByte())
    val bytes = if (end >= 0) readByteString(end).also { skip(1) } else readByteString()
    val text = bytes.utf8()
    return if ('\uFFFD' !in text || bytes.indexOf("\uFFFD".encodeUtf8()) >= 0) text
    else CharArray(bytes.size) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString()
}

data class PlayItem(
    val title: String,
    val url: String,
    val live: Boolean,
    val streamId: String? = null,
    val sourceId: String? = null,
    /** Weitere Quellen desselben Senders – werden automatisch probiert, wenn der Stream hängt. */
    val alternatives: List<String> = emptyList(),
    /** Senderlogo (Sperrbildschirm/Benachrichtigung am Handy). */
    val logo: String? = null,
    /** Film oder Folge: Kennung, unter der [Positions] den Stand merkt; [parent] = Serie. */
    val key: String? = null,
    val parent: String? = null,
    /** Gespeicherte Sendung aus dem Archiv des Anbieters – die Adressen dazu baut [at.streamdock.app.player.ArchiveTrack]. */
    val archive: ArchiveShow? = null,
    /** Erwachsenen-Sender: taucht nicht unter „Zuletzt gesehen“ auf. */
    val adult: Boolean = false,
)

/** Übergabe an den Player (Android: Intent-Extras wären für lange Senderlisten zu groß). */
object PlaybackQueue {
    var items: List<PlayItem> = emptyList()
    var index: Int = 0
    var playlists: Map<String, PlaylistConfig> = emptyMap()
    /** Aktionen des Players, die die App-Logik braucht (Android: vom Hauptfenster gesetzt). */
    var actions: PlayerActions? = null
}

interface PlayerActions {
    /** Laufende Sendung (Senderliste im Player) – null, solange nichts bekannt ist; wird bei Bedarf geholt. */
    fun nowOn(item: PlayItem): String?
    /** Jetzt und danach auf diesem Sender, wie in den Listen (Programm des Servers, sonst das des Anbieters); leer = nichts bekannt. */
    suspend fun programme(item: PlayItem): List<XtreamClient.EpgEntry>
    fun favoriteGroups(): List<String>
    /** -> Meldung für den Nutzer */
    fun addToFavorites(item: PlayItem, group: String): String
    /** Hat der Anbieter die laufende Sendung dieses Senders von Anfang an gespeichert? */
    fun canReplay(item: PlayItem): Boolean
    /** Diese Sendung zum Abspielen, null = geht nicht. */
    suspend fun fromStart(item: PlayItem): PlayItem?
}
