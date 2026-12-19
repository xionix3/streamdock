package at.streamdock.app.data

import at.streamdock.core.Channel
import at.streamdock.core.M3uParser
import at.streamdock.core.MediaKind
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Daten-Zugriff (Anbieter, Zwischenspeicher, Favoriten). [dir] = privates App-Verzeichnis. */
class Repository(dir: File, val settings: Settings) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val catalogs = CatalogStore(dir)
    val guideFile = File(dir, "epg.json")

    fun loadGuide(): Guide? = Guide.read(guideFile)
    private val favorites = FavoriteStore(File(dir, "favorites.json"))

    fun loadFavorites(): FavoritesData = favorites.load()
    fun saveFavorites(d: FavoritesData) = favorites.save(d)
    fun deleteFavorites() = favorites.delete()
    fun favoritesToJson(d: FavoritesData) = favorites.toJson(d)
    fun favoritesFromJson(o: org.json.JSONObject) = favorites.fromJson(o)

    /** Stand beim letzten Abgleich mit dem Server – Grundlage für den Drei-Wege-Abgleich. */
    private val favoritesBase = FavoriteStore(File(dir, "favorites-base.json"))
    fun loadFavoritesBase(): FavoritesData? = favoritesBase.loadOrNull()
    fun saveFavoritesBase(d: FavoritesData) = favoritesBase.save(d)
    fun deleteFavoritesBase() = favoritesBase.delete()

    /** Zwischengespeicherte Liste – jeder Eintrag kennt seine Quelle (mehrere Anbieter gleichzeitig). */
    fun cached(p: PlaylistConfig): List<Channel>? = catalogs.load(p.id)?.map { it.copy(source = p.id) }
    fun deleteCache(id: String) = catalogs.delete(id)

    fun sync(account: Account) = SyncClient(http, account.serverUrl, account.token, settings.deviceName)
    fun syncAnonymous(serverUrl: String) = SyncClient(http, serverUrl, null, settings.deviceName)

    fun xtream(p: PlaylistConfig) = XtreamClient(http, p)

    /** Lädt die Senderliste neu vom Anbieter (nur die eingeschalteten Inhalte) und speichert sie lokal. */
    fun download(p: PlaylistConfig, progress: (String) -> Unit): List<Channel> {
        val list: List<Channel> = when (p.type) {
            PlaylistConfig.Type.XTREAM -> {
                val x = xtream(p)
                progress("${p.name}: Anmelden …")
                x.authenticate()
                val live = if (settings.loadLive) {
                    progress("${p.name}: Live-Sender …")
                    x.liveStreams(x.categories("get_live_categories"))
                } else emptyList()
                val movies = if (settings.loadMovies) {
                    progress("${p.name}: Filme …")
                    runCatching { x.vodStreams(x.categories("get_vod_categories")) }.getOrDefault(emptyList())
                } else emptyList()
                val series = if (settings.loadSeries) {
                    progress("${p.name}: Serien …")
                    runCatching { x.series(x.categories("get_series_categories")) }.getOrDefault(emptyList())
                } else emptyList()
                live + movies + series
            }
            PlaylistConfig.Type.M3U -> if (Demo.isDemo(p)) Demo.channels() else {
                progress("${p.name}: Playlist …")
                val req = Request.Builder().url(p.m3uUrl).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("Playlist nicht erreichbar (HTTP ${resp.code})")
                    val body = resp.body ?: throw IOException("Leere Playlist")
                    body.charStream().buffered().useLines { M3uParser.parse(it) }
                }
            }
        }
        if (list.isEmpty()) throw IOException("${p.name}: leere Senderliste")
        catalogs.save(p.id, list)
        settings.setLastRefresh(p.id, System.currentTimeMillis())
        return list.map { it.copy(source = p.id) }
    }

    fun playUrl(p: PlaylistConfig, c: Channel): String? = c.url ?: when (c.kind) {
        MediaKind.LIVE -> xtream(p).liveUrl(c.streamId, settings.liveFormat)
        MediaKind.MOVIE -> xtream(p).movieUrl(c.streamId, c.extension ?: "mp4")
        MediaKind.SERIES -> null
    }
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
    fun favoriteGroups(): List<String>
    /** -> Meldung für den Nutzer */
    fun addToFavorites(item: PlayItem, group: String): String
}
