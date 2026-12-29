@file:OptIn(ExperimentalStdlibApi::class)

package at.streamdock.app.ui

import at.streamdock.app.data.Account
import at.streamdock.app.data.Archive
import at.streamdock.app.data.ArchiveShow
import at.streamdock.app.data.FavoritesData
import at.streamdock.app.data.PairPayload
import at.streamdock.app.data.PairServer
import at.streamdock.app.data.PastShow
import at.streamdock.app.data.Pairing
import at.streamdock.app.data.createPairServer
import at.streamdock.app.data.Guide
import at.streamdock.app.data.Pin
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Repository
import at.streamdock.app.data.SyncClient
import at.streamdock.app.data.XtreamClient
import at.streamdock.app.reminders.Reminder
import at.streamdock.core.Catalog
import at.streamdock.core.Catchup
import at.streamdock.core.Channel
import at.streamdock.core.Favorite
import at.streamdock.core.FavoriteResolver
import at.streamdock.core.IndexedChannel
import at.streamdock.core.Languages
import at.streamdock.core.MatchMethod
import at.streamdock.core.MediaKind
import at.streamdock.core.NaturalOrder
import at.streamdock.core.PresetMatcher
import at.streamdock.core.Presets
import at.streamdock.core.Quality
import at.streamdock.core.Resolution
import at.streamdock.core.SearchIndex
import at.streamdock.core.SmartList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import at.streamdock.app.sys.SyncLock
import at.streamdock.app.sys.availableProcessors
import at.streamdock.app.sys.maxHeapBytes
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import at.streamdock.app.sys.hhmm
import at.streamdock.app.sys.ioDispatcher
import at.streamdock.app.sys.locked
import at.streamdock.json.JSONObject
import okio.Path.Companion.toPath
import kotlin.concurrent.Volatile
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

data class CategoryGroup(val key: String, val name: String, val source: String?, val items: List<IndexedChannel>)

data class Prefs(
    val quality: Quality = Quality.FHD,
    val hideAdult: Boolean = true,
    val autoPreset: Boolean = false,
    val liveFormat: String = "ts",
    val refreshHours: Int = 24,
    val loadLive: Boolean = true,
    val loadMovies: Boolean = true,
    val loadSeries: Boolean = true,
    val languages: Set<String> = emptySet(),
    val unknownLanguage: Boolean = true,
    val liveLanguages: Set<String> = emptySet(),
    val liveUnknownLanguage: Boolean = true,
)

data class UiState(
    val playlists: List<PlaylistConfig> = emptyList(),
    val activeIds: Set<String> = emptySet(),
    val account: Account? = null,
    val syncing: Boolean = false,
    val busy: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val notice: String? = null,
    /** Gerät-Hinzufügen-Link geöffnet (streamdock://pair?u=…): Adresse des neuen Geräts, wartet auf Bestätigung. */
    val pairRequest: String? = null,
    val catalog: Catalog? = null,
    val index: SearchIndex? = null,
    val categories: Map<MediaKind, List<CategoryGroup>> = emptyMap(),
    val favorites: List<Favorite> = emptyList(),
    val groups: List<String> = listOf(Favorite.DEFAULT_GROUP),
    /** Gruppen mit eigener Reihenfolge; alle anderen A–Z. */
    val customOrder: Set<String> = emptySet(),
    /** Ausgeblendete Favoriten-Gruppen (nur unter Favoriten sichtbar, zum Wieder-Einblenden). */
    val hiddenGroups: Set<String> = emptySet(),
    /** Erwachsenen-Gruppen (wie Erwachsenen-Kategorien nur sichtbar, wenn freigegeben). */
    val adultGroups: Set<String> = emptySet(),
    /** Jugendschutz-PIN (Hash) – nur zum Speichern; prüfen über [AppViewModel.checkPin]. */
    val parentalPin: String? = null,
    /** Erwachsenen-Inhalte gerade ausgeblendet (Einstellung „ausblenden“ und nicht freigeschaltet). */
    val adultHidden: Boolean = true,
    /** Mit PIN freigeschaltet bis (ms); 0 = nicht zeitweise freigeschaltet. */
    val adultUntil: Long = 0L,
    /** Stand des Abgleichs mit dem Server („abgeglichen 19:48“ bzw. warum nicht) – für die Einstellungen. */
    val syncStatus: String? = null,
    val smartLists: List<SmartList> = emptyList(),
    val resolutions: Map<String, Resolution> = emptyMap(),
    val lastRefresh: Long = 0,
    val prefs: Prefs = Prefs(),
    /** null = alle aktiven Anbieter */
    val sourceFilter: String? = null,
    /** Bericht über einen Absturz beim letzten Mal (null = keiner). */
    val crashReport: String? = null,
    val crashSent: Boolean = false,
    /** Aus einer Erinnerung angefordert: (Quelle, Stream-ID) – wird abgespielt, sobald geladen. */
    val pendingPlay: Pair<String?, String>? = null,
    /** Serie, deren Folgen gezeigt werden sollen (z. B. in den Favoriten angeklickt). */
    val openSeries: IndexedChannel? = null,
    val reminders: List<Reminder> = emptyList(),
    /** Einstellungs-Abgleich dieses Geräts laut Server (null = noch nicht entschieden). */
    val deviceSync: Boolean? = null,
    val deviceId: String? = null,
    val devices: List<SyncClient.Device> = emptyList(),
    /** Frage anzeigen: Einstellungen abgleichen – vom Server übernehmen / hochladen / nein? */
    val askSettingsSync: Boolean = false,
    val serverHasSettings: Boolean = false,
    /** Neue App-Version am Server; [updateProgress] während des Ladens (0..1). */
    val update: SyncClient.UpdateInfo? = null,
    val updateProgress: Float? = null,
    /** Neuester Build am Server (null = noch nicht geprüft) – für die Anzeige „installiert / neueste“. */
    val latestBuild: Int? = null,
) {
    val active: List<PlaylistConfig> get() = playlists.filter { it.id in activeIds }
    /** Anbieter eingetragen, aber keiner eingeschaltet – dann ist überall alles leer. */
    val allOff: Boolean get() = playlists.isNotEmpty() && active.isEmpty()
    fun playlist(id: String?): PlaylistConfig? = playlists.firstOrNull { it.id == id }
    fun sourceName(id: String?): String? = playlist(id)?.name
    val multiSource: Boolean get() = activeIds.size > 1
}

/** Was je Plattform (Android, Desktop) anders ist. */
interface Platform {
    val versionName: String
    fun writeCrash(title: String, e: Throwable)
    fun readCrash(): String?
    fun clearCrash()
    fun addReminder(r: Reminder)
    fun removeReminder(id: String)
    fun upcomingReminders(): List<Reminder>
    fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>)

    /** Für App-Updates über den eigenen Server: "android", "windows", "linux" – null = keine Updates. */
    val updatePlatform: String? get() = null
    /** Build-Nummer dieser Installation (aus der CI, 0 = Entwicklerversion). */
    val buildNumber: Int get() = 0
    /** Wohin die Update-Datei geladen wird (Pfad). */
    fun updateFile(build: Int): String? = null
    /** Installation starten. Rückgabe: null = läuft, sonst Hinweis für den Benutzer. */
    fun installUpdate(file: String): String? = "Wird auf diesem Gerät nicht unterstützt"
    /** Woher Updates kommen, wenn die App sich nicht selbst aktualisiert („Google Play“, „den App Store“ …), sonst null. */
    val store: String? get() = null
    /** Jetzt nebenbei große Senderlisten neu aufbereiten? Nein, wenn es die Wiedergabe stören würde. */
    val canRefresh: Boolean get() = true
}

/**
 * App-Logik für Android und Desktop: Anbieter laden, Favoriten zuordnen, Sync, EPG, Erinnerungen.
 * Läuft in [scope] (Android: viewModelScope, Desktop: Anwendungs-Scope).
 */
class AppViewModel(private val scope: CoroutineScope, private val repo: Repository, private val platform: Platform) {

    private val viewModelScope get() = scope
    private val settings = repo.settings
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state
    private var loadJob: Job? = null
    private var pushJob: Job? = null
    private val favLock = Mutex()
    private val syncLock = Mutex()
    /** Favoriten nacheinander speichern – der zuletzt Schreibende schreibt den neuesten Stand. */
    private val persistLock = Mutex()

    /** Fehler in Hintergrund-Aufgaben beenden nicht die App, sondern werden angezeigt und protokolliert. */
    private val safe = CoroutineExceptionHandler { _, e ->
        runCatching { platform.writeCrash("Abgefangener Fehler", e) }
        _state.update { it.copy(busy = false, status = null, error = "Interner Fehler: ${e.message ?: (e::class.simpleName ?: "Fehler")}") }
        sendCaughtNow()
    }
    private var lastCaughtSent = 0L

    /** Abgefangene Fehler gleich melden (die App läuft ja weiter) – höchstens einmal pro Minute. */
    private fun sendCaughtNow() {
        val acc = settings.account ?: return
        val now = currentTimeMillis()
        if (now - lastCaughtSent < 60_000) return
        lastCaughtSent = now
        viewModelScope.launch {
            try {
                val text = platform.readCrash() ?: return@launch
                withContext(ioDispatcher) { repo.sync(acc).sendCrash(text, platform.versionName) }
                platform.clearCrash()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // nicht gemeldet: bleibt gespeichert und geht beim nächsten Start raus
            }
        }
    }

    // EPG (Jetzt/Danach) – nur für sichtbare Sender, zwischengespeichert
    private val _epg = MutableStateFlow<Map<String, List<XtreamClient.EpgEntry>>>(emptyMap())
    val epg: StateFlow<Map<String, List<XtreamClient.EpgEntry>>> = _epg
    private val _clock = MutableStateFlow(currentTimeMillis() / 1000)
    /**
     * Uhrzeit in Sekunden, jede halbe Minute neu, solange die App vorne ist. Danach richten sich „Jetzt“ und der Fortschritt in den
     * Listen – in einer lange offenen Liste (Fernseher, PC) stünde sonst noch die Sendung von vorhin.
     */
    val clock: StateFlow<Long> = _clock
    /** Ab wann (ms) die Sendungen eines Senders wieder beim Anbieter geholt werden dürfen. */
    private val epgNext = HashMap<String, Long>()
    private val epgLock = SyncLock()
    private val epgSem = Semaphore(4)

    // Komplettes Programm vom Sync-Server (TV-Programm, Suche, Jetzt/Danach ohne Einzelabfragen)
    private val _guide = MutableStateFlow<Guide?>(null)
    val guide: StateFlow<Guide?> = _guide
    private val _guideLoading = MutableStateFlow(false)
    val guideLoading: StateFlow<Boolean> = _guideLoading
    // Erwachsenen-Kategorien (vor init deklariert, init lädt schon die Listen)
    private val adultCache = HashMap<String, Boolean>()
    private val adultLock = at.streamdock.app.sys.SyncLock()
    private var lowMemoryNote: String? = null
    /** Zuletzt gescheitertes Laden (Meldung, null = alles gut): Klappt es später von selbst, verschwindet sie wieder. */
    private var loadError: String? = null
    /** Wie oft das Netz schon gekommen ist ([onNetwork]) – und wie oft, als das gescheiterte Laden begann. */
    private var networkCount = 0
    private var networkAtFailure = 0
    /** Anbieter, von denen beim letzten Laden etwas fehlte. */
    private var failedSources = emptySet<String>()
    private var syncFailed = false
    /** Plant das Wieder-Sperren nach zeitweiser Freischaltung (vor init deklariert, init plant schon). */
    private var relockJob: Job? = null
    /** Dieser Hinweis bleibt stehen, bis man ihn wegdrückt (Abo läuft ab). */
    private var stickyNotice: String? = null

    init {
        val fav = repo.loadFavorites()
        val playlists = settings.playlists
        val active = settings.activeIds.filter { id -> playlists.any { it.id == id } }.toMutableSet()
        if (active.isEmpty()) playlists.firstOrNull()?.let { active += it.id }
        settings.activeIds = active
        _state.value = UiState(
            playlists = playlists, activeIds = active, account = settings.account,
            favorites = fav.favorites, groups = fav.groups.distinct(), smartLists = fav.smartLists.distinctBy { it.id },
            customOrder = fav.customOrder, hiddenGroups = fav.hiddenGroups, adultGroups = fav.adultGroups,
            parentalPin = fav.parentalPin, adultHidden = adultHiddenNow(),
            prefs = readPrefs(), crashReport = platform.readCrash(), reminders = platform.upcomingReminders(),
        )
        applyAdult(rebuild = false)
        load(force = false)
        checkAbos()
        viewModelScope.launch(safe) { _guide.value = withContext(ioDispatcher) { repo.loadGuide() } ?: demoGuide() }
        // Leichter Abgleich bei jedem Start (nur Konto + Favoriten, wenige KB) – damit Änderungen aus der
        // Verwaltung ankommen. Die großen Senderlisten lädt das Gerät weiterhin nur laut „Aktualisieren alle …“.
        if (settings.account != null) {
            // Update gleich beim Start prüfen (nicht erst nach dem Abgleich) und direkt fragen
            viewModelScope.launch(safe) { settings.account?.let { checkUpdate(repo.sync(it)) } }
            syncNow(quiet = true)
        }
        // Solange die App vorne ist: alle 2 Minuten kurz prüfen, ob ein anderes Gerät Favoriten geändert hat
        // (bzw. eigene noch nicht hochgeladen sind); alle 3 Stunden der volle Abgleich (Anbieter, Programm)
        viewModelScope.launch(safe) {
            var n = 0
            while (true) {
                delay(120_000L)
                if (!foreground) continue
                refreshIfStale()
                if (settings.account == null) continue
                if (++n % 90 == 0) syncNow(quiet = true) else quickSync()
            }
        }
        viewModelScope.launch(safe) { while (true) { delay(30_000); if (foreground) _clock.value = currentTimeMillis() / 1000 } }
        // Hinweise verschwinden von selbst (Fehler bleiben) – am Fernseher müsste man sonst zu jedem hin und ihn wegdrücken
        viewModelScope.launch(safe) {
            state.map { it.notice }.distinctUntilChanged().collectLatest { n ->
                if (n == null || n == stickyNotice) return@collectLatest
                var left = 8_000L + n.length * 60L
                while (left > 0) { delay(1_000); if (foreground) left -= 1_000 }      // Player davor: Zeit läuft nicht
                _state.update { if (it.notice == n) it.copy(notice = null) else it }
            }
        }
        sendCrashReport()
    }

    private fun readPrefs() = Prefs(
        settings.preferredQuality, settings.hideAdult, settings.autoPreset, settings.liveFormat, settings.refreshHours,
        settings.loadLive, settings.loadMovies, settings.loadSeries, settings.languages, settings.unknownLanguage,
        settings.liveLanguages, settings.liveUnknownLanguage,
    )

    // ================================================================ Absturzberichte

    private fun sendCrashReport() {
        val text = _state.value.crashReport ?: return
        val acc = settings.account ?: return
        viewModelScope.launch(safe) {
            val ok = withContext(ioDispatcher) { runCatching { repo.sync(acc).sendCrash(text, platform.versionName) }.isSuccess }
            if (ok) _state.update { it.copy(crashSent = true) }
        }
    }

    fun dismissCrash() {
        platform.clearCrash()
        _state.update { it.copy(crashReport = null, crashSent = false) }
    }

    // ================================================================ Laden (mehrere Anbieter)

    private fun stale(p: PlaylistConfig): Boolean = currentTimeMillis().let { now ->
        now - settings.lastRefresh(p.id) > settings.refreshHours * 3_600_000L || settings.retryAt(p.id) in 1..now
    }

    private var lastAutoLoad = 0L

    /**
     * Netz (wieder) da: Was ohne gescheitert ist, gleich nachholen statt erst in ein paar Minuten – am Fernseher kommt das WLAN
     * nach dem Einschalten oft später als die App.
     */
    fun onNetwork() {
        networkCount++
        val known = _epg.value
        epgLock.locked { epgNext.keys.retainAll { it in known } }           // Jetzt/Danach, das ohne Netz nicht zu holen war
        if (!foreground) return
        _clock.value = currentTimeMillis() / 1000
        retryLoad()
        if (syncFailed && settings.account != null && !syncLock.isLocked) syncNow(quiet = true)
    }

    private fun retryLoad() {
        val s = _state.value
        if (loadError == null || networkCount == networkAtFailure || s.active.isEmpty() || loadJob?.isActive == true || !platform.canRefresh) return
        lastAutoLoad = currentTimeMillis()
        load(force = false, auto = s.catalog != null, again = failedSources)
    }

    /**
     * „Automatisch aktualisieren alle … h“ gilt auch, wenn die App tagelang offen bleibt (Fernseher, PC). Nur beim Start
     * geprüft, blieben dort z. B. die Namen der NFL- und Dart-Sender von letzter Woche stehen. Hat beim Start das Laden nicht
     * geklappt (WLAN des Fernsehers noch nicht da), wird es ebenfalls nachgeholt.
     */
    private fun refreshIfStale() {
        val s = _state.value
        if (s.active.isEmpty() || loadJob?.isActive == true || lowMemoryNote != null || !platform.canRefresh) return
        val first = s.catalog == null
        if (!first && s.active.none { stale(it) }) return
        val now = currentTimeMillis()
        if (now - lastAutoLoad < (if (first) 1 else 30) * 60_000L) return          // Anbieter gerade nicht erreichbar: nicht dauernd
        lastAutoLoad = now
        load(force = false, auto = !first)
    }

    /**
     * [auto]: von selbst, während die App offen ist – nur Veraltetes holen, Fehler nicht anzeigen (die Liste ist ja da).
     * [again]: Diese Anbieter auf jeden Fall noch einmal.
     */
    fun load(force: Boolean, auto: Boolean = false, again: Set<String> = emptySet()) {
        val active = _state.value.active
        loadJob?.cancel()
        if (active.isEmpty()) {
            _state.update { it.copy(catalog = null, index = null, categories = emptyMap(), busy = false, status = null) }
            return
        }
        loadJob = viewModelScope.launch(safe) {
            lowMemoryNote = null
            val network = networkCount
            _state.update { it.copy(busy = true, error = if (auto) it.error else null, status = "Lade Senderliste …") }
            val lists = LinkedHashMap<String, List<Channel>>()
            val errors = ArrayList<String>()
            val failed = HashSet<String>()
            val expiry = HashMap<PlaylistConfig, Long>()
            try {
                if (auto) {
                    val have = _state.value.catalog?.items.orEmpty().groupBy({ it.channel.source }, { it.channel })
                    for (p in active) have[p.id]?.let { lists[p.id] = it }
                } else if (!force) {
                    for (p in active) withContext(ioDispatcher) { repo.cached(p) }?.let { lists[p.id] = it }
                    if (lists.isNotEmpty()) applyCatalog(active.mapNotNull { lists[it.id] }.flatten(), announce = false)
                }
                var changed = false
                var tried = false
                for (p in active) {
                    if (!force && p.id in lists && !stale(p) && p.id !in again) continue
                    tried = true
                    try {
                        val prev = _state.value.catalog
                        lists[p.id] = withContext(ioDispatcher) {
                            repo.download(p, progress = { msg -> _state.update { s -> s.copy(status = msg) } },
                                reuse = { c -> prev?.byId(c.kind, c.streamId, c.source)?.channel?.takeIf { it == c } ?: c },
                                warn = { errors += it; failed += p.id }, account = { a -> a.expires?.takeIf { it > 0 }?.let { expiry[p] = it } })
                        }
                        changed = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: OutOfMemoryError) {
                        errors += "${p.name}: zu wenig Speicher beim Laden der Liste – die bisherige bleibt."
                    } catch (e: Exception) {
                        if (e !is okio.IOException) {
                            runCatching { platform.writeCrash("Abgefangener Fehler beim Laden (${p.name})", e) }
                            sendCaughtNow()
                        }
                        failed += p.id
                        errors += "${p.name}: ${e.message ?: (e::class.simpleName ?: "Fehler")}"
                    }
                }
                if (changed) applyCatalog(active.mapNotNull { lists[it.id] }.flatten(), announce = true)
                noteExpiry(expiry)
                // Hinweis „zu wenig Speicher“ aus applyCatalog nicht gleich wieder überschreiben
                val notes = (if (auto) emptyList() else errors) + listOfNotNull(lowMemoryNote)
                val before = loadError
                if (tried || !auto) loadError = if (errors.isEmpty()) null else if (auto && before != null) before else errors.joinToString("\n")
                networkAtFailure = network
                if (tried || !auto) failedSources = failed
                _state.update {
                    // Von selbst nachgeholt: Die Meldung vom missglückten Laden vorher ist damit überholt
                    val old = if (auto && !(loadError == null && it.error == before)) it.error else null
                    it.copy(busy = false, status = null, error = notes.joinToString("\n").ifEmpty { old })
                }
                // Das Netz kam, während noch geladen wurde – zu spät für diesen Versuch
                if (loadError != null && network != networkCount) viewModelScope.launch(safe) { delay(1_000); retryLoad() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                lowMemory(refresh = _state.value.catalog != null)
                _state.update { it.copy(busy = false, status = null) }
            } catch (e: Exception) {
                // Netzwerkfehler sind keine Programmfehler – alles andere soll im Fehlerprotokoll landen
                if (e !is okio.IOException) {
                    runCatching { platform.writeCrash("Abgefangener Fehler beim Laden", e) }
                    sendCaughtNow()
                }
                loadError = e.message ?: (e::class.simpleName ?: "Fehler")
                networkAtFailure = network
                _state.update { it.copy(busy = false, status = null, error = loadError) }
            }
        }
    }

    /** Abo-Ende, das der Anbieter bei der Anmeldung mitschickt. Mit Konto kümmert sich der Server darum, ohne die App selbst. */
    private fun noteExpiry(found: Map<PlaylistConfig, Long>) {
        val new = found.filter { (p, exp) -> !p.synced && exp != p.expiresAt }.mapKeys { it.key.id }
        if (new.isEmpty()) return
        val list = settings.playlists.map { p -> new[p.id]?.let { p.copy(expiresAt = it) } ?: p }
        settings.playlists = list
        _state.update { it.copy(playlists = list) }
        checkAbos()
    }

    private suspend fun applyCatalog(channels: List<Channel>, announce: Boolean) {
        _state.update { it.copy(status = "Senderliste aufbereiten …") }
        val hideAdult = adultHiddenNow()
        val p = readPrefs()
        // Beim Aktualisieren sind die meisten Einträge unverändert: die schon aufbereiteten weiterverwenden.
        // Spart Rechenzeit und vor allem Speicher (alte und neue Liste lägen sonst doppelt im Speicher).
        val prev = _state.value.catalog
        val indexed = try { withContext(Dispatchers.Default) {
            val wanted = channels.filter { c -> wanted(c, p) }
            // Namen parallel aufbereiten (auf TV-Boxen mit 4 Kernen deutlich schneller)
            val chunk = maxOf(2000, wanted.size / (availableProcessors() * 2) + 1)
            coroutineScope {
                wanted.chunked(chunk).map { part ->
                    async {
                        val ix = Catalog.Indexer()
                        part.map { c -> prev?.byId(c.kind, c.streamId, c.source)?.takeIf { it.channel == c } ?: ix.index(c) }
                    }
                }.awaitAll().flatten()
            }
        } } catch (e: OutOfMemoryError) {
            lowMemory(refresh = prev != null)
            return
        }
        val live = indexed.filter { it.channel.kind == MediaKind.LIVE }
        if (live.size < indexed.size && _state.value.catalog == null) {
            // Live-TV und Favoriten zuerst benutzbar machen, Filme/Serien folgen
            val first = try {
                withContext(Dispatchers.Default) {
                    val c = Catalog.fromIndexed(live)
                    Triple(c, SearchIndex(c.items), buildCategories(c, hideAdult))
                }
            } catch (e: OutOfMemoryError) {
                // Früher landete das im allgemeinen Fehler-Auffänger: „Interner Fehler“ und gar keine Liste
                lowMemory(refresh = false)
                return
            }
            val (c1, i1, k1) = first
            _state.update { it.copy(catalog = c1, index = i1, categories = k1, status = "Filme und Serien aufbereiten …") }
            reconcileFavorites(announce = false)
        }
        // Beim Aktualisieren den alten Suchindex vorher freigeben: alter und neuer lägen sonst gleichzeitig im
        // Speicher (auf TV-Sticks mit 384 MB Java-Speicher zu viel). Die Suche ist dafür ein paar Sekunden leer.
        if (prev != null) _state.update { it.copy(index = null) }
        val full = try {
            withContext(Dispatchers.Default) {
                val c = Catalog.fromIndexed(indexed)
                Triple(c, SearchIndex(c.items), buildCategories(c, hideAdult))
            }
        } catch (e: OutOfMemoryError) {
            null
        }
        val last = _state.value.active.maxOfOrNull { settings.lastRefresh(it.id) } ?: 0L
        if (full == null) {
            // Schwache Geräte (TV-Sticks): statt Absturz weiter mit der bisherigen bzw. der Live-Liste
            lowMemory(refresh = prev != null)
            // Suchindex der bisherigen Liste wieder aufbauen (wurde oben freigegeben)
            val oldIndex = if (prev != null && _state.value.index == null) withContext(Dispatchers.Default) {
                try { SearchIndex(_state.value.catalog?.items ?: prev.items) } catch (e: OutOfMemoryError) { null }
            } else null
            _state.update { it.copy(lastRefresh = last, index = it.index ?: oldIndex) }
            reconcileFavorites(announce)
            pendingPlayCheck()
            return
        }
        val (catalog, index, cats) = full
        _state.update { it.copy(catalog = catalog, index = index, categories = cats, lastRefresh = last) }
        reconcileFavorites(announce)
        pendingPlayCheck()
    }

    private fun lowMemory(refresh: Boolean) {
        val tip = " Unter Einstellungen → Inhalte Filme/Serien abwählen oder Sprachen einschränken."
        val cat = _state.value.catalog
        val msg = (if (refresh) "Zu wenig Speicher zum Aktualisieren – die bisherige Senderliste bleibt."
            else if (cat != null) "Zu wenig Speicher für alle Filme und Serien auf diesem Gerät – Live-TV ist da."
            else "Zu wenig Speicher für diese Senderliste auf diesem Gerät.") + tip
        lowMemoryNote = msg
        _state.update { it.copy(error = msg) }
    }

    /** Inhaltsauswahl + Sprachfilter (Filme/Serien) dieses Geräts. */
    private fun wanted(c: Channel, p: Prefs): Boolean = when (c.kind) {
        MediaKind.LIVE -> p.loadLive && (p.liveLanguages.isEmpty() ||
            (Languages.detect(c.categoryName, c.name)?.let { it in p.liveLanguages } ?: p.liveUnknownLanguage))
        MediaKind.MOVIE, MediaKind.SERIES -> {
            if (c.kind == MediaKind.MOVIE && !p.loadMovies) false
            else if (c.kind == MediaKind.SERIES && !p.loadSeries) false
            else if (p.languages.isEmpty()) true
            else {
                val lang = Languages.detect(c.categoryName, c.name)
                if (lang == null) p.unknownLanguage else lang in p.languages
            }
        }
    }

    private fun buildCategories(catalog: Catalog, hideAdult: Boolean): Map<MediaKind, List<CategoryGroup>> {
        val out = HashMap<MediaKind, List<CategoryGroup>>()
        for (kind in MediaKind.values()) {
            // Alles alphabetisch (Zahlen nach Wert, Groß/klein und Akzente egal). Einmal sortieren und dann verteilen:
            // die Sortierschlüssel entstehen so nur einmal je Eintrag (bei 100.000 Filmen spürbar weniger Speicher).
            val all = NaturalOrder.sort(catalog.items.filter { c -> c.channel.kind == kind && !(hideAdult && isAdult(c)) }) { it.channel.name }
            val map = LinkedHashMap<String, MutableList<IndexedChannel>>()
            val names = HashMap<String, Pair<String, String?>>()
            for (c in all) {
                val key = (c.channel.source ?: "") + "|" + (c.channel.categoryId ?: c.channel.categoryName ?: "-")
                map.getOrPut(key) { ArrayList() } += c
                names.getOrPut(key) { (c.channel.categoryName ?: "Ohne Kategorie") to c.channel.source }
            }
            val groups = NaturalOrder.sort(map.map { (k, v) -> CategoryGroup(k, names[k]!!.first, names[k]!!.second, v) }) { it.name }
            out[kind] = if (groups.size > 1) listOf(CategoryGroup("*", "Alle", null, all)) + groups else groups
        }
        return out
    }

    /** Erwachsenen-Kategorie? Je Kategorie nur einmal geprüft (Suche und Listen fragen das für sehr viele Einträge). */
    fun isAdult(c: IndexedChannel): Boolean {
        val n = c.channel.categoryName ?: return false
        adultLock.locked { adultCache[n] }?.let { return it }
        val v = ADULT.containsMatchIn(n)
        adultLock.locked { if (adultCache.size < 50_000) adultCache[n] = v }
        return v
    }
    fun setSourceFilter(id: String?) = _state.update { it.copy(sourceFilter = id) }

    // ================================================================ Favoriten

    /** Für welche Senderliste ([Catalog.token]) die Zuordnungen in [UiState.resolutions] gelten. */
    private var resolvedFor = 0L

    private suspend fun reconcileFavorites(announce: Boolean) = favLock.withLock {
      // Die Zuordnung dauert bei großen Listen Sekunden. Ändern sich währenddessen die Favoriten (z. B. neuer Stand
      // vom Server), wird neu gerechnet statt mit dem alten Stand zu überschreiben – sonst gingen neue Gruppen
      // verloren und das Gerät hielte sich trotzdem für aktuell (so fehlte am PC die NFL-Gruppe).
      while (true) {
        val s = _state.value
        val catalog = s.catalog ?: return@withLock
        val auto = settings.autoPreset
        val dismissed = settings.dismissedPresets
        val order = settings.qualityOrder
        val (res, added, updated) = withContext(Dispatchers.Default) {
            var favs = s.favorites
            var added = 0
            if (auto) {
                val before = favs.size
                favs = PresetMatcher.apply(favs, PresetMatcher.match(Presets.DACH, catalog, order), dismissed) { newId() }
                added = favs.size - before
            }
            val res = FavoriteResolver.resolveAll(favs, catalog, if (resolvedFor == catalog.token) s.resolutions else emptyMap())
            Triple(res, added, res.map { FavoriteResolver.updated(it) })
        }
        val groups = s.groups.toMutableList()
        for (f in updated) if (f.group !in groups) groups += f.group
        val relinked = res.count { it.method != MatchMethod.SAME_ID && it.method != MatchMethod.NONE }
        val missing = res.count { it.method == MatchMethod.NONE }
        val notice = if (!announce) s.notice else buildList {
            if (added > 0) add("$added Sender aus dem AT/DE-Paket ergänzt")
            if (relinked > 0) add("$relinked Favoriten automatisch neu zugeordnet")
            if (missing > 0) add("$missing Favoriten derzeit nicht im Angebot")
        }.joinToString(" · ").ifEmpty { null }
        var applied = false
        _state.update {
            applied = it.favorites === s.favorites && it.groups === s.groups && it.catalog === s.catalog
            if (!applied) it
            else it.copy(favorites = updated, groups = groups, resolutions = res.associateBy { r -> r.favorite.id }, notice = notice)
        }
        if (!applied) continue
        resolvedFor = catalog.token
        persist(markDirty = added > 0)
        return@withLock
      }
    }

    /** Lokal speichern; bei Benutzer-Änderungen zusätzlich zum Sync-Server schieben. */
    private suspend fun persist(markDirty: Boolean) {
        persistLock.withLock {
            try {
                val d = currentFavorites()
                withContext(ioDispatcher) { repo.saveFavorites(d) }
            } catch (e: okio.IOException) {
                // Voller Speicher ist kein Programmfehler – aber der Benutzer muss es wissen
                _state.update { it.copy(error = "Favoriten konnten nicht gespeichert werden – ist am Gerät noch Platz frei? (${e.message ?: "Fehler"})") }
            }
        }
        if (markDirty && settings.account != null) {
            settings.favoritesDirty = true
            schedulePush()
        }
    }

    private fun mutate(change: (UiState) -> UiState) {
        viewModelScope.launch(safe) {
            _state.update(change)
            if (_state.value.catalog != null) reconcileFavorites(announce = false)
            persist(markDirty = true)
        }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }
    fun tell(text: String) = _state.update { it.copy(notice = text) }
    fun dismissError() = _state.update { it.copy(error = null) }
    fun showError(text: String) = _state.update { it.copy(error = text) }

    /** Abo-Ende aus der Eingabe (TT.MM.JJJJ) setzen; Fehler erscheinen oben als Meldung. */
    fun setExpiryText(p: PlaylistConfig, text: String) {
        val exp = try {
            at.streamdock.app.data.Abo.parse(text)
        } catch (e: IllegalArgumentException) {
            showError(e.message ?: "Datum nicht erkannt"); return
        }
        setExpiry(p, exp) { err -> if (err != null) showError(err) }
    }

    fun isFavorite(c: IndexedChannel): Boolean {
        val s = _state.value
        return s.favorites.any { f ->
            f.kind == c.channel.kind &&
                (s.resolutions[f.id]?.channel?.channel?.uid == c.channel.uid || f.anchorKey == c.norm.key)
        }
    }

    fun addFavorite(c: IndexedChannel, group: String) = mutate { s ->
        val pos = (s.favorites.filter { it.group == group }.maxOfOrNull { it.position } ?: -1) + 1
        val groups = if (group in s.groups) s.groups else s.groups + group
        s.copy(favorites = s.favorites + Favorite.from(c, newId(), group, pos), groups = groups)
    }

    /** Mehrere Sender auf einmal zu einer Gruppe (schon vorhandene werden übersprungen). -> Anzahl neu */
    fun addFavorites(list: List<IndexedChannel>, group: String): Int {
        val s0 = _state.value
        val have = s0.favorites.filter { it.group == group }.map { it.kind to it.anchorKey }.toMutableSet()
        var pos = (s0.favorites.filter { it.group == group }.maxOfOrNull { it.position } ?: -1) + 1
        val new = list.distinctBy { it.channel.uid }.mapNotNull { c ->
            if (!have.add(c.channel.kind to c.norm.key)) null else Favorite.from(c, newId(), group, pos++)
        }
        if (new.isNotEmpty()) mutate { s ->
            val groups = if (group in s.groups) s.groups else s.groups + group
            s.copy(favorites = s.favorites + new, groups = groups)
        }
        val skipped = list.size - new.size
        _state.update {
            it.copy(notice = when {
                new.isEmpty() -> "Schon alle in „$group“"
                skipped > 0 -> "${new.size} zu „$group“ hinzugefügt ($skipped waren schon drin)"
                new.size == 1 -> "„${new[0].label}“ zu „$group“ hinzugefügt"
                else -> "${new.size} zu „$group“ hinzugefügt"
            })
        }
        return new.size
    }

    /** Sender zu einem laufenden Stream finden (Player -> Favoriten, Programm). */
    fun channelFor(sourceId: String?, streamId: String?): IndexedChannel? {
        val catalog = _state.value.catalog ?: return null
        val id = streamId ?: return null
        return catalog.byId(MediaKind.LIVE, id, sourceId)
            ?: catalog.items.firstOrNull { it.channel.streamId == id && it.channel.kind == MediaKind.LIVE && (sourceId == null || it.channel.source == sourceId) }
    }

    /** Laufenden Sender aus dem Player zu einer Gruppe. -> Meldung */
    fun addPlayingToFavorites(item: PlayItem, group: String): String {
        val c = channelFor(item.sourceId, item.streamId) ?: return "Sender nicht in der Senderliste gefunden"
        addFavorites(listOf(c), group)
        return _state.value.notice ?: "Hinzugefügt"
    }

    fun removeFavorite(f: Favorite) {
        f.presetId?.let { settings.dismissedPresets = settings.dismissedPresets + it }
        mutate { s -> s.copy(favorites = s.favorites.filterNot { it.id == f.id }) }
    }

    /** Verschieben macht aus der A–Z-Gruppe eine mit eigener Reihenfolge (ausgehend von der angezeigten). */
    fun moveFavorite(f: Favorite, delta: Int) = mutate { s ->
        val inGroup = s.groupFavorites(f.group).toMutableList()
        val i = inGroup.indexOfFirst { it.id == f.id }
        val j = (i + delta).coerceIn(0, maxOf(0, inGroup.lastIndex))
        if (i < 0 || i == j) return@mutate s
        val item = inGroup.removeAt(i)
        inGroup.add(j, item)
        val newPos = inGroup.mapIndexed { idx, fav -> fav.id to idx }.toMap()
        s.copy(favorites = s.favorites.map { fav -> newPos[fav.id]?.let { fav.copy(position = it) } ?: fav }, customOrder = s.customOrder + f.group)
    }

    fun changeGroup(f: Favorite, group: String) = mutate { s ->
        val pos = (s.favorites.filter { it.group == group }.maxOfOrNull { it.position } ?: -1) + 1
        val groups = if (group in s.groups) s.groups else s.groups + group
        s.copy(favorites = s.favorites.map { if (it.id == f.id) it.copy(group = group, position = pos) else it }, groups = groups)
    }

    /** Kopie in eine andere Gruppe (eigene ID, Original bleibt). */
    fun copyToGroup(f: Favorite, group: String) = mutate { s ->
        val exists = s.favorites.any { it.group == group && it.kind == f.kind && it.anchorKey == f.anchorKey && it.slotKey == f.slotKey }
        if (exists) return@mutate s
        val pos = (s.favorites.filter { it.group == group }.maxOfOrNull { it.position } ?: -1) + 1
        val groups = if (group in s.groups) s.groups else s.groups + group
        s.copy(favorites = s.favorites + f.copy(id = newId(), group = group, position = pos, presetId = null), groups = groups)
    }

    /** Neue Reihenfolge einer Gruppe (z. B. nach Ziehen mit dem Finger). */
    fun reorderGroup(group: String, orderedIds: List<String>) = mutate { s ->
        if (orderedIds == s.groupFavorites(group).map { it.id }) return@mutate s
        val pos = orderedIds.withIndex().associate { (i, id) -> id to i }
        s.copy(
            favorites = s.favorites.map { f -> if (f.group == group) pos[f.id]?.let { f.copy(position = it) } ?: f else f },
            customOrder = s.customOrder + group,
        )
    }

    /** Eigene Reihenfolge verwerfen: wieder A–Z (die Positionen folgen der A–Z-Reihenfolge). */
    fun sortGroupAz(group: String) = mutate { s ->
        val az = s.copy(customOrder = s.customOrder - group).groupFavorites(group)
        val pos = az.withIndex().associate { (i, f) -> f.id to i }
        s.copy(favorites = s.favorites.map { f -> pos[f.id]?.let { f.copy(position = it) } ?: f }, customOrder = s.customOrder - group)
    }

    fun relink(f: Favorite, c: IndexedChannel, takeOverAnchor: Boolean) = mutate { s ->
        s.copy(favorites = s.favorites.map {
            if (it.id != f.id) it
            else if (takeOverAnchor) it.copy(
                lastStreamId = c.channel.streamId, lastSource = c.channel.source, anchorKey = c.norm.key,
                slotKey = c.norm.slotKey, categoryKey = c.categoryKey, quality = c.norm.quality,
                epgId = c.channel.epgId ?: it.epgId,
            )
            else it.copy(lastStreamId = c.channel.streamId, lastSource = c.channel.source, quality = c.norm.quality)
        })
    }

    fun alternatives(f: Favorite): List<IndexedChannel> {
        val catalog = _state.value.catalog ?: return emptyList()
        return FavoriteResolver.alternatives(f, catalog)
    }

    fun addGroup(name: String) = mutate { s ->
        val n = name.trim()
        if (n.isEmpty() || n in s.groups) s else s.copy(groups = s.groups + n)
    }

    fun renameGroup(old: String, new: String) = mutate { s ->
        val n = new.trim()
        if (n.isEmpty() || n == old) return@mutate s
        s.copy(
            groups = s.groups.map { if (it == old) n else it }.distinct(),
            favorites = s.favorites.map { if (it.group == old) it.copy(group = n) else it },
            customOrder = if (old in s.customOrder) s.customOrder - old + n else s.customOrder,
            hiddenGroups = if (old in s.hiddenGroups) s.hiddenGroups - old + n else s.hiddenGroups,
            adultGroups = if (old in s.adultGroups) s.adultGroups - old + n else s.adultGroups,
        )
    }

    fun deleteGroup(name: String) {
        val presetIds = _state.value.favorites.filter { it.group == name }.mapNotNull { it.presetId }
        if (presetIds.isNotEmpty()) settings.dismissedPresets = settings.dismissedPresets + presetIds
        mutate { s ->
            val groups = s.groups.filterNot { it == name }.ifEmpty { listOf(Favorite.DEFAULT_GROUP) }
            s.copy(
                groups = groups, favorites = s.favorites.filterNot { it.group == name }, customOrder = s.customOrder - name,
                hiddenGroups = s.hiddenGroups - name, adultGroups = s.adultGroups - name,
            )
        }
    }

    fun moveGroup(name: String, delta: Int) = mutate { s ->
        val g = s.groups.toMutableList()
        val i = g.indexOf(name)
        val j = (i + delta).coerceIn(0, g.lastIndex)
        if (i < 0 || i == j) return@mutate s
        g.add(j, g.removeAt(i))
        s.copy(groups = g)
    }

    fun addSmartList(title: String, query: String, kinds: Set<MediaKind>) = mutate { s ->
        s.copy(smartLists = s.smartLists + SmartList(newId(), title.trim().ifEmpty { query }, query, kinds))
    }

    fun deleteSmartList(id: String) = mutate { s -> s.copy(smartLists = s.smartLists.filterNot { it.id == id }) }

    fun setupDachPreset() {
        settings.autoPreset = true
        settingsChanged()
        settings.dismissedPresets = emptySet()
        _state.update { s ->
            val groups = s.groups.toMutableList()
            for (g in listOf(Presets.AT, Presets.DE, Presets.SKY_SPORT, Presets.SKY_ENT, Presets.SPORT)) if (g !in groups) groups += g
            s.copy(groups = groups, prefs = readPrefs())
        }
        viewModelScope.launch(safe) { reconcileFavorites(announce = true); persist(markDirty = true) }
    }

    // ================================================================ Konto & Sync

    /** Anmelden am eigenen StreamDock-Sync-Server. Rückgabe über [onResult]: null = ok, sonst Fehlermeldung. */
    fun login(serverUrl: String, username: String, password: String, onResult: (String?) -> Unit) {
        viewModelScope.launch(safe) {
            try {
                val acc = withContext(ioDispatcher) { repo.syncAnonymous(serverUrl).login(username.trim(), password).account }
                applyLogin(acc)
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message ?: "Anmeldung fehlgeschlagen")
            }
        }
    }

    /** Programm für die Demo (ohne Konto), damit „TV-Programm“ auch ohne Sync-Server etwas zeigt. */
    private fun demoGuide(): Guide? =
        if (settings.account == null && settings.playlists.any { at.streamdock.app.data.Demo.isDemo(it) }) at.streamdock.app.data.Demo.guide() else null

    /** Demo-Anbieter und Demo-Gruppen entfernen (vor der Anmeldung an einem Konto, damit nichts davon hochgeht). */
    private suspend fun dropDemo() {
        val s = _state.value
        val demo = settings.playlists.firstOrNull { at.streamdock.app.data.Demo.isDemo(it) }
        val prefix = at.streamdock.app.data.Demo.GROUP_PREFIX
        if (demo == null && s.groups.none { it.startsWith(prefix) }) return
        if (demo != null) {
            settings.playlists = settings.playlists.filterNot { it.id == demo.id }
            settings.activeIds = settings.activeIds - demo.id
            withContext(ioDispatcher) { repo.deleteCache(demo.id) }
        }
        _state.update {
            it.copy(playlists = settings.playlists, activeIds = settings.activeIds,
                favorites = it.favorites.filterNot { f -> f.group.startsWith(prefix) },
                groups = it.groups.filterNot { g -> g.startsWith(prefix) }.ifEmpty { listOf(Favorite.DEFAULT_GROUP) })
        }
        persist(markDirty = false)
    }

    private suspend fun applyLogin(acc: Account) {
        dropDemo()
        settings.account = acc
        settings.lastServerUrl = acc.serverUrl
        settings.favoritesVersion = 0
        settings.favoritesDirty = _state.value.favorites.isNotEmpty()
        withContext(ioDispatcher) { repo.deleteFavoritesBase() }
        _state.update { it.copy(account = acc) }
        syncNow(firstLogin = true).join()
    }

    // ---------------------------------------------------------------- Gerät hinzufügen (QR-Code)
    private var pairReceiver: PairServer? = null

    /**
     * Dieses Gerät per Handy anmelden: Empfänger im Heimnetz starten. [onUrl] bekommt die Adresse für den QR-Code
     * (oder eine Fehlermeldung), [onDone] meldet sich, sobald das Handy die Anmeldung geschickt hat und alles geladen ist.
     */
    fun startPairing(onUrl: (url: String?, error: String?) -> Unit, onDone: () -> Unit) {
        stopPairing()
        val r = createPairServer(settings.deviceName) { p ->
            // Empfangs-Thread: anmelden (Netz), dann im Hintergrund übernehmen und abgleichen
            val acc = try {
                when (p) {
                    is PairPayload.Invite -> repo.syncAnonymous(p.server).redeem(p.code).account
                    is PairPayload.Credentials -> repo.syncAnonymous(p.server).login(p.username, p.password).account
                }
            } catch (e: at.streamdock.app.data.SyncClient.HttpError) {
                return@createPairServer e.message ?: "Anmeldung abgelehnt"   // Server erreicht, sagt aber nein
            } catch (e: okio.IOException) {
                // Antwort geht ans Handy: dieses Gerät kommt nicht zum Sync-Server (Adresse nur im Heimnetz gültig?)
                return@createPairServer "Dieses Gerät erreicht den StreamDock-Server (${p.server}) nicht. " +
                    "Am Handy unter Einstellungen die Server-Adresse prüfen – sie muss auch von hier aus erreichbar sein."
            }
            viewModelScope.launch(safe) {
                applyLogin(acc)
                stopPairing()
                onDone()
            }
            null
        } ?: return onUrl(null, "Auf diesem Gerät nicht verfügbar – bitte am anderen Gerät scannen")
        pairReceiver = r
        viewModelScope.launch(safe) {
            val res = withContext(ioDispatcher) { runCatching { r.start() } }
            res.onSuccess { onUrl(it, null) }.onFailure { onUrl(null, it.message ?: "Empfänger konnte nicht starten") }
        }
    }

    fun stopPairing() {
        pairReceiver?.stop()
        pairReceiver = null
    }

    /** Von einem Gerät-Hinzufügen-Link (streamdock://pair?u=…) geöffnet: Bestätigung anzeigen. */
    fun requestPair(url: String?) {
        if (!url.isNullOrBlank()) _state.update { it.copy(pairRequest = url) }
    }

    fun clearPairRequest() = _state.update { it.copy(pairRequest = null) }

    /**
     * Anderes Gerät mit diesem Konto anmelden – [text] ist ein gescannter QR-Code (Adresse des Geräts im Heimnetz bzw.
     * `<Server>/pair?c=…` vom Fernseher-Browser) oder ein eingetippter Code. [onResult]: (ok, Meldung).
     */
    fun pairDevice(text: String, onResult: (Boolean, String) -> Unit) {
        val acc = settings.account ?: return onResult(false, "Erst auf diesem Gerät anmelden")
        viewModelScope.launch(safe) {
            val res = withContext(ioDispatcher) {
                runCatching {
                    val key = Pairing.keyOf(text)
                    val code = if (key == null) Pairing.codeOf(text) else null
                    when {
                        key != null -> {
                            val invite = repo.sync(acc).createInvite()
                            val body = JSONObject().put("k", key).put("server", acc.serverUrl).put("invite", invite)
                            Pairing.send(repo.http, text.trim(), body)
                        }
                        code != null -> repo.sync(acc).approvePair(code)
                        else -> throw IllegalArgumentException("Das ist kein StreamDock-QR-Code")
                    }
                }
            }
            res.onSuccess { onResult(true, "✓ „$it“ ist jetzt mit deinem Konto angemeldet") }
                .onFailure { onResult(false, it.message ?: "Gerät hinzufügen fehlgeschlagen") }
        }
    }

    /** Eigenes Konto-Passwort ändern. Rückgabe über [onResult]: null = ok, sonst Fehlermeldung. */
    fun changePassword(old: String, new: String, logoutOthers: Boolean, onResult: (String?) -> Unit) {
        val acc = settings.account ?: return onResult("Nicht angemeldet")
        viewModelScope.launch(safe) {
            val error = try {
                withContext(ioDispatcher) { repo.sync(acc).changePassword(old, new, logoutOthers) }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Passwort ändern fehlgeschlagen"
            }
            if (error == null && logoutOthers) _state.update { st -> st.copy(devices = st.devices.filter { it.current }) }
            onResult(error)
        }
    }

    /** Erinnerung vor Abo-Ablauf per Mail (verschickt der Sync-Server). [onResult]: null = gespeichert, sonst Fehlertext. */
    fun setAboMail(email: String, enabled: Boolean, onResult: (String?) -> Unit = {}) {
        val acc = settings.account ?: return onResult("Nicht angemeldet")
        val mail = email.trim()
        if (enabled && !at.streamdock.app.data.Abo.isEmail(mail)) return onResult("Bitte eine gültige E-Mail-Adresse eingeben")
        viewModelScope.launch(safe) {
            val error = try {
                val (m, on) = withContext(ioDispatcher) { repo.sync(acc).setAboMail(mail, enabled) }
                val acc2 = (settings.account ?: acc).copy(email = m, aboMail = on)
                settings.account = acc2
                _state.update { it.copy(account = acc2) }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Speichern fehlgeschlagen"
            }
            onResult(error)
        }
    }

    @Volatile private var foreground = true

    /** App wieder vorne (Handy entsperrt, Fenster aktiv): abgleichen, wenn es länger her ist oder etwas offen ist. */
    fun onForeground() {
        foreground = true
        _clock.value = currentTimeMillis() / 1000
        // PC und iPhone melden nicht, wenn das Netz kommt: Beim Zurückkommen in die App ist es einen neuen Versuch wert
        if (currentTimeMillis() - lastAutoLoad > 10 * 60_000L) networkAtFailure = -1
        retryLoad()
        refreshIfStale()
        if (settings.account == null || syncLock.isLocked) return
        if (currentTimeMillis() - settings.lastSyncAt > 60_000L || settings.favoritesDirty || repo.positions.changed) syncNow(quiet = true)
    }

    fun onBackground() {
        foreground = false
    }

    private fun noteSync(error: Throwable?) {
        syncFailed = error != null
        val time = hhmm(currentTimeMillis())
        val text = when {
            error == null && settings.favoritesDirty -> "Favoriten noch nicht hochgeladen ($time) – wird wiederholt"
            error == null -> "Abgeglichen um $time"
            error is SyncClient.HttpError -> "Nicht abgeglichen ($time): ${error.message}"
            else -> "Server nicht erreichbar ($time): ${error.message ?: (error::class.simpleName ?: "Fehler")} – wird wiederholt"
        }
        _state.update { it.copy(syncStatus = text) }
    }

    /** Kurzer Abgleich nur der Favoriten (Stand am Server vergleichen, offene Änderungen hochladen) und von „Weiterschauen“. */
    private suspend fun quickSync() {
        val acc = settings.account ?: return
        if (_state.value.syncing || syncLock.isLocked) return
        syncLock.withLock {
            try {
                val client = repo.sync(acc)
                val me = withContext(ioDispatcher) { client.me() }
                if (me.favoritesVersion != settings.favoritesVersion || settings.favoritesDirty) syncFavorites(client)
                if (repo.positions.changed) syncPositions(client)
                settings.lastSyncAt = currentTimeMillis()
                noteSync(null)
                checkAbos()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteSync(e)
            }
        }
    }

    /** [quiet]: automatischer Abgleich beim Start – Netzwerkfehler nicht anzeigen (z. B. unterwegs ohne Heimnetz). */
    fun syncNow(firstLogin: Boolean = false, quiet: Boolean = false): Job = viewModelScope.launch(safe) {
        val acc = settings.account ?: return@launch
        syncLock.withLock {
            _state.update { it.copy(syncing = true) }
            try {
                val client = repo.sync(acc)
                val me = withContext(ioDispatcher) { client.me() }
                val before = settings.playlists
                val prevSynced = before.filter { it.synced }.map { it.id }.toSet()
                // Anbieter, die hier ohne Konto (bzw. vor der Anmeldung) angelegt wurden, ins Konto übernehmen –
                // sonst fehlen sie auf allen anderen Geräten. Gleicher Zugang schon im Konto → den verwenden.
                var sources = me.sources
                val moved = mutableMapOf<String, String>()          // lokale ID -> ID im Konto
                if (me.canAddSources) {
                    for (p in before.filter { !it.synced && !it.managed && !at.streamdock.app.data.Demo.isDemo(it) }) {
                        val same = sources.firstOrNull { it.sameAccess(p) }
                        val target = same ?: runCatching { withContext(ioDispatcher) { client.addSource(p) } }.getOrNull() ?: continue
                        if (same == null) sources = sources + target
                        moved[p.id] = target.id
                        withContext(ioDispatcher) { repo.deleteCache(p.id) }
                    }
                }
                val merged = before.filter { !it.synced && it.id !in moved } + sources
                val newOnes = sources.filter { it.id !in prevSynced && it.id !in moved.values }
                val active = settings.activeIds.map { moved[it] ?: it }.filter { id -> merged.any { it.id == id } }.toMutableSet()
                if (firstLogin || active.isEmpty()) active += newOnes.map { it.id }
                else active += newOnes.filter { n -> !n.managed }.map { it.id }   // auf einem anderen Gerät angelegt: gleich mit dabei
                (prevSynced - me.sources.map { it.id }.toSet()).forEach { id -> withContext(ioDispatcher) { repo.deleteCache(id) } }
                val acc2 = acc.copy(
                    canAddSources = me.canAddSources, displayName = me.displayName.ifBlank { acc.username },
                    email = me.email, aboMail = me.aboMail, aboMailAvailable = me.aboMailAvailable,
                )
                settings.playlists = merged
                settings.activeIds = active
                settings.account = acc2
                val sourcesChanged = merged.filter { it.id in active }.map { it.toJson().toString() } !=
                    before.filter { it.id in _state.value.activeIds }.map { it.toJson().toString() } || active != _state.value.activeIds
                _state.update {
                    it.copy(
                        playlists = merged, activeIds = active, account = acc2,
                        notice = when {
                            moved.isNotEmpty() -> "Ins Konto übernommen: " + before.filter { p -> p.id in moved }.joinToString { p -> p.name } +
                                " – jetzt auch auf deinen anderen Geräten"
                            !firstLogin && newOnes.any { n -> n.id !in active } ->
                                "Neu im Konto: ${newOnes.filter { n -> n.id !in active }.joinToString { n -> n.name }} – in den Einstellungen aktivieren"
                            else -> it.notice
                        },
                    )
                }
                _state.update { it.copy(devices = me.devices, deviceSync = me.device?.settingsSync, deviceId = me.device?.id) }
                syncSettings(client, me, firstLogin)
                syncFavorites(client)
                syncPositions(client)
                checkUpdate(client)
                settings.lastSyncAt = currentTimeMillis()
                noteSync(null)
                viewModelScope.launch(safe) { refreshGuide(client, force = false) }
                if (sourcesChanged) load(force = false)
            } catch (e: SyncClient.HttpError) {
                noteSync(e)
                if (e.code == 401) {
                    settings.account = null
                    _state.update { it.copy(account = null, error = "Sync: Sitzung abgelaufen – bitte in den Einstellungen neu anmelden") }
                } else if (!quiet) _state.update { it.copy(error = "Sync: ${e.message}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteSync(e)
                if (!quiet) _state.update { it.copy(error = "Sync-Server nicht erreichbar: ${e.message ?: (e::class.simpleName ?: "Fehler")}") }
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
    }

    // ================================================================ Einstellungen über Geräte hinweg

    /**
     * Pro Gerät schaltbar. Ist es dabei, gilt: die zuletzt geänderte Einstellung gewinnt
     * (das zuletzt sendende Gerät). Gerätebezogenes (aktive Anbieter) bleibt immer lokal.
     */
    private suspend fun syncSettings(client: SyncClient, me: SyncClient.Me, firstLogin: Boolean) {
        val flag = me.device?.settingsSync
        when {
            flag == null || (flag && !settings.settingsJoined) -> {
                // Noch nicht entschieden (erste Anmeldung) oder von einem anderen Gerät aus eingeschaltet -> fragen
                _state.update { it.copy(askSettingsSync = true, serverHasSettings = me.settingsVersion > 0) }
            }
            !flag -> settings.settingsJoined = false
            else -> pullOrPushSettings(client, me.settingsVersion)
        }
    }

    private suspend fun pullOrPushSettings(client: SyncClient, remoteVersion: Int) {
        when {
            remoteVersion == 0 -> pushSettings(client)
            remoteVersion != settings.settingsVersion && !settings.settingsDirty -> {
                val d = withContext(ioDispatcher) { client.getData("settings") }
                d.data?.let { applyRemoteSettings(it) }
                settings.settingsVersion = d.version
            }
            settings.settingsDirty -> pushSettings(client)
        }
    }

    /** Senden; hat inzwischen ein anderes Gerät gesendet, gewinnt trotzdem dieses (letzte Änderung zählt). */
    private suspend fun pushSettings(client: SyncClient) {
        var base = settings.settingsVersion
        repeat(2) {
            when (val r = withContext(ioDispatcher) { client.putData("settings", base, settings.syncedJson()) }) {
                is SyncClient.PutResult.Saved -> {
                    settings.settingsVersion = r.version
                    settings.settingsDirty = false
                    return
                }
                is SyncClient.PutResult.Conflict -> base = r.remote.version
            }
        }
    }

    private fun applyRemoteSettings(o: JSONObject) {
        val before = readPrefs()
        settings.applySynced(o)
        val after = readPrefs()
        _state.update { it.copy(prefs = after) }
        val reload = before.loadLive != after.loadLive || before.loadMovies != after.loadMovies || before.loadSeries != after.loadSeries ||
            before.languages != after.languages || before.unknownLanguage != after.unknownLanguage ||
            before.liveLanguages != after.liveLanguages || before.liveUnknownLanguage != after.liveUnknownLanguage
        if (reload) {
            if (!before.loadLive && after.loadLive || !before.loadMovies && after.loadMovies || !before.loadSeries && after.loadSeries) {
                _state.value.active.forEach { settings.setLastRefresh(it.id, 0) }
            }
            load(force = false)
        } else if (before.hideAdult != after.hideAdult) {
            setHideAdult(after.hideAdult)
        }
    }

    private var settingsPushJob: Job? = null

    private fun settingsChanged() {
        val acc = settings.account ?: return
        if (!settings.settingsJoined || _state.value.deviceSync != true) return
        settings.settingsDirty = true
        settingsPushJob?.cancel()
        settingsPushJob = viewModelScope.launch(safe) {
            delay(2000)
            syncLock.withLock {
                try {
                    pushSettings(repo.sync(acc))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // bleibt "dirty", wird beim nächsten Abgleich nachgeholt
                }
            }
        }
    }

    /**
     * Antwort auf die Frage: "server" = Einstellungen vom Server übernehmen, "upload" = diese hochladen,
     * "off" = nur auf diesem Gerät.
     */
    fun chooseSettingsSync(mode: String) {
        val acc = settings.account ?: return
        val id = _state.value.deviceId
        _state.update { it.copy(askSettingsSync = false) }
        viewModelScope.launch(safe) {
            try {
                val client = repo.sync(acc)
                if (id != null) withContext(ioDispatcher) { client.setDeviceSync(id, mode != "off") }
                when (mode) {
                    "off" -> settings.settingsJoined = false
                    "server" -> {
                        val d = withContext(ioDispatcher) { client.getData("settings") }
                        settings.settingsJoined = true
                        settings.settingsDirty = false
                        if (d.data != null) { applyRemoteSettings(d.data); settings.settingsVersion = d.version } else pushSettings(client)
                    }
                    else -> {
                        settings.settingsJoined = true
                        val d = withContext(ioDispatcher) { client.getData("settings") }
                        settings.settingsVersion = d.version
                        pushSettings(client)
                    }
                }
                _state.update { s -> s.copy(deviceSync = mode != "off", devices = s.devices.map { if (it.current) it.copy(settingsSync = mode != "off") else it }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = "Einstellungen: ${e.message ?: (e::class.simpleName ?: "Fehler")}") }
            }
        }
    }

    fun dismissSettingsQuestion() = _state.update { it.copy(askSettingsSync = false) }

    // ================================================================ App-Updates (über den eigenen Server)

    private var dismissedBuild = 0

    private suspend fun checkUpdate(client: SyncClient, manual: Boolean = false) {
        val platformName = platform.updatePlatform
        if (platformName == null || platform.buildNumber <= 0) {
            if (manual) _state.update { it.copy(notice = "Diese Fassung aktualisiert sich nicht selbst (Entwicklung bzw. portable).") }
            return
        }
        val info = runCatching { withContext(ioDispatcher) { client.updateInfo(platformName, platform.buildNumber) } }.getOrNull()
        if (info == null) {
            if (manual) _state.update { it.copy(notice = "Update-Prüfung: Server nicht erreichbar") }
            return
        }
        _state.update { it.copy(latestBuild = info.build) }
        val newer = info.available && info.build > platform.buildNumber
        if (newer && (manual || (info.build != settings.skippedUpdate && info.build != dismissedBuild))) {
            _state.update { it.copy(update = info) }
        } else if (manual && !newer) {
            _state.update { it.copy(notice = "StreamDock ist aktuell (Build ${platform.buildNumber}).") }
        }
    }

    /** „Nach Update suchen“ in den Einstellungen – fragt auch bei übersprungener Version. */
    fun checkForUpdate() {
        platform.store?.let { st -> _state.update { it.copy(notice = "Updates kommen über $st.") }; return }
        val acc = settings.account
        if (acc == null) {
            _state.update { it.copy(notice = "Updates kommen über deinen StreamDock-Server – dafür mit dem Konto anmelden.") }
            return
        }
        viewModelScope.launch(safe) { checkUpdate(repo.sync(acc), manual = true) }
    }

    /** Store, über den diese Fassung aktualisiert wird; null = über den eigenen Server. */
    val updateStore: String? get() = platform.store

    /** Installierter Build dieser App (0 = Entwicklung). */
    val installedBuild: Int get() = platform.buildNumber

    fun installUpdate() {
        val info = _state.value.update ?: return
        val acc = settings.account ?: return
        val platformName = platform.updatePlatform ?: return
        val file = platform.updateFile(info.build) ?: return
        val path = file.toPath()
        if (_state.value.updateProgress != null) return
        _state.update { it.copy(updateProgress = 0f) }
        viewModelScope.launch(safe) {
            try {
                if (fileSystem.metadataOrNull(path)?.size != info.size) {
                    withContext(ioDispatcher) {
                        repo.sync(acc).downloadUpdate(platformName, path) { p -> _state.update { it.copy(updateProgress = p) } }
                    }
                }
                val msg = withContext(ioDispatcher) { platform.installUpdate(file) }
                _state.update { it.copy(updateProgress = null, notice = msg ?: it.notice) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(updateProgress = null, error = "Update: ${e.message ?: (e::class.simpleName ?: "Fehler")}") }
            }
        }
    }

    fun laterUpdate() {
        _state.value.update?.let { dismissedBuild = it.build }
        _state.update { it.copy(update = null) }
    }

    fun skipUpdate() {
        _state.value.update?.let { settings.skippedUpdate = it.build }
        _state.update { it.copy(update = null) }
    }

    /** Gerät aus dem Konto entfernen. Das eigene Gerät = abmelden. */
    fun removeDevice(d: SyncClient.Device) {
        if (d.current) { logout(); return }
        val acc = settings.account ?: return
        viewModelScope.launch(safe) {
            try {
                withContext(ioDispatcher) { repo.sync(acc).removeDevice(d.id) }
                _state.update { s -> s.copy(devices = s.devices.filterNot { it.id == d.id }, notice = "${d.name} abgemeldet") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = "Gerät: ${e.message ?: (e::class.simpleName ?: "Fehler")}") }
            }
        }
    }

    /** Ein Gerät (auch ein anderes) zum Abgleich an-/abmelden. Für dieses Gerät wird beim Einschalten gefragt. */
    fun setDeviceSync(d: SyncClient.Device, on: Boolean) {
        if (d.current) {
            if (on) _state.update { it.copy(askSettingsSync = true, serverHasSettings = true) } else chooseSettingsSync("off")
            return
        }
        val acc = settings.account ?: return
        viewModelScope.launch(safe) {
            try {
                withContext(ioDispatcher) { repo.sync(acc).setDeviceSync(d.id, on) }
                _state.update { s -> s.copy(devices = s.devices.map { if (it.id == d.id) it.copy(settingsSync = on) else it }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = "Gerät: ${e.message ?: (e::class.simpleName ?: "Fehler")}") }
            }
        }
    }

    /** Favoriten abgleichen: Server leer -> hochladen; Server neuer -> übernehmen (lokale Änderungen werden ergänzt). */
    private suspend fun syncFavorites(client: SyncClient) {
        val remote = withContext(ioDispatcher) { client.getFavorites() }
        val local = currentFavorites()
        when {
            remote.version == 0 || remote.data == null -> if (local.favorites.isNotEmpty() || local.smartLists.isNotEmpty()) push(client)
            remote.version != settings.favoritesVersion -> {
                val incoming = repo.favoritesFromJson(remote.data)
                if (settings.favoritesDirty) {
                    applyFavorites(combine(incoming, local))
                    settings.favoritesVersion = remote.version
                    push(client)
                } else {
                    applyFavorites(incoming)
                    settings.favoritesVersion = remote.version
                    withContext(ioDispatcher) { repo.saveFavoritesBase(incoming) }
                }
            }
            settings.favoritesDirty -> push(client)
            remote.data != null -> {
                // Gleicher Stand laut Nummer, aber andere Gruppen/Einträge als am Server (Folge des früheren Fehlers
                // in reconcileFavorites): Server-Stand übernehmen, statt ihn später versehentlich zu überschreiben.
                val incoming = repo.favoritesFromJson(remote.data)
                if (structure(incoming) != structure(local)) {
                    applyFavorites(incoming)
                    withContext(ioDispatcher) { repo.saveFavoritesBase(incoming) }
                }
            }
        }
    }

    /** „Weiterschauen“ gilt mit Konto auf allen Geräten: am Fernseher anfangen, am Handy weiterschauen. */
    private suspend fun syncPositions(client: SyncClient, again: Boolean = true) {
        val remote = withContext(ioDispatcher) { client.getData("positions") }
        if (!repo.positions.merge(remote.data)) return
        val sent = withContext(ioDispatcher) { client.putData("positions", remote.version, repo.positions.export()) }
        if (sent is SyncClient.PutResult.Conflict && again) syncPositions(client, again = false)     // ein anderes Gerät war schneller
    }

    /** Was der Benutzer sieht: welche Einträge, welche Gruppen in welcher Reihenfolge, Markierungen. */
    private fun structure(d: FavoritesData) =
        listOf(d.favorites.map { it.id }.toSet(), d.groups, d.customOrder, d.hiddenGroups, d.adultGroups)

    /** Server-Stand und eigene Änderungen zusammenführen (drei Wege, wenn der letzte gemeinsame Stand bekannt ist). */
    private suspend fun combine(remote: FavoritesData, local: FavoritesData): FavoritesData {
        val base = withContext(ioDispatcher) { repo.loadFavoritesBase() }
        return if (base != null) at.streamdock.app.data.FavoritesMerge.merge3(base, local, remote) else merge(remote, local)
    }

    private suspend fun push(client: SyncClient, retry: Boolean = true) {
        val sent = currentFavorites()
        val data = repo.favoritesToJson(sent)
        when (val r = withContext(ioDispatcher) { client.putFavorites(settings.favoritesVersion, data) }) {
            is SyncClient.PutResult.Saved -> {
                settings.favoritesVersion = r.version
                settings.favoritesDirty = false
                withContext(ioDispatcher) { repo.saveFavoritesBase(sent) }
            }
            is SyncClient.PutResult.Conflict -> {
                // Ein anderes Gerät war schneller: zusammenführen und erneut senden
                r.remote.data?.let { applyFavorites(combine(repo.favoritesFromJson(it), currentFavorites())) }
                settings.favoritesVersion = r.remote.version
                if (retry) push(client, retry = false)
            }
        }
    }

    private fun schedulePush() {
        pushJob?.cancel()
        pushJob = viewModelScope.launch(safe) {
            delay(2500)
            val acc = settings.account ?: return@launch
            syncLock.withLock {
                try {
                    push(repo.sync(acc))
                    noteSync(null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // bleibt "dirty" und wird beim nächsten kurzen Abgleich (spätestens 2 Min.) nachgeholt
                    noteSync(e)
                }
            }
        }
    }

    private fun currentFavorites(): FavoritesData {
        val s = _state.value
        return FavoritesData(s.favorites, s.groups, s.smartLists, s.customOrder, s.hiddenGroups, s.adultGroups, s.parentalPin)
    }

    private suspend fun applyFavorites(d: FavoritesData) {
        _state.update {
            it.copy(
                favorites = d.favorites, groups = d.groups, smartLists = d.smartLists, customOrder = d.customOrder,
                hiddenGroups = d.hiddenGroups, adultGroups = d.adultGroups, parentalPin = d.parentalPin,
            )
        }
        if (_state.value.catalog != null) reconcileFavorites(announce = false)
        else withContext(ioDispatcher) { repo.saveFavorites(d) }
    }

    /** Server-Stand gewinnt bei gleichen Einträgen; nur lokal vorhandene werden ergänzt. */
    private fun merge(remote: FavoritesData, local: FavoritesData): FavoritesData {
        val ids = remote.favorites.map { it.id }.toHashSet()
        val favs = remote.favorites + local.favorites.filter { it.id !in ids }
        val groups = (remote.groups + local.groups + favs.map { it.group }).distinct()
        val sl = remote.smartLists + local.smartLists.filter { l -> remote.smartLists.none { it.id == l.id } }
        fun flags(r: Set<String>, l: Set<String>) = r + l.filter { it !in remote.groups }
        return FavoritesData(
            favs, groups, sl, flags(remote.customOrder, local.customOrder), flags(remote.hiddenGroups, local.hiddenGroups),
            flags(remote.adultGroups, local.adultGroups), remote.parentalPin ?: local.parentalPin,
        )
    }

    /** Vom Konto abmelden: Anbieter und Favoriten des Kontos verschwinden von diesem Gerät. */
    fun logout() {
        val acc = settings.account
        viewModelScope.launch(safe) {
            pushJob?.cancel()
            if (acc != null) withContext(ioDispatcher) { repo.sync(acc).logout() }
            _guide.value = null
            settings.epgGeneratedAt = 0
            withContext(ioDispatcher) { repo.deleteGuide() }
            val synced = settings.playlists.filter { it.synced }
            withContext(ioDispatcher) {
                synced.forEach { repo.deleteCache(it.id) }
                repo.deleteFavorites()
                repo.positions.clear()
                repo.recents.clear()
            }
            val rest = settings.playlists.filterNot { it.synced }
            settings.playlists = rest
            settings.activeIds = settings.activeIds.filter { id -> rest.any { it.id == id } }.toSet()
                .ifEmpty { rest.firstOrNull()?.let { setOf(it.id) } ?: emptySet() }
            settings.account = null
            settings.favoritesVersion = 0
            settings.favoritesDirty = false
            repo.deleteFavoritesBase()
            _state.update {
                it.copy(
                    account = null, playlists = rest, activeIds = settings.activeIds,
                    favorites = emptyList(), groups = listOf(Favorite.DEFAULT_GROUP), smartLists = emptyList(),
                    resolutions = emptyMap(), catalog = null, index = null, categories = emptyMap(),
                    customOrder = emptySet(), hiddenGroups = emptySet(), adultGroups = emptySet(), parentalPin = null,
                    notice = "Abgemeldet", error = null,
                )
            }
            load(force = false)
        }
    }

    /** Werkszustand: alles auf diesem Gerät löschen (inkl. Abmelden). */
    fun resetDevice() {
        val acc = settings.account
        viewModelScope.launch(safe) {
            loadJob?.cancel(); pushJob?.cancel()
            if (acc != null) withContext(ioDispatcher) { repo.sync(acc).logout() }
            withContext(ioDispatcher) {
                settings.playlists.forEach { repo.deleteCache(it.id) }
                repo.deleteFavorites()
                repo.positions.clear()
                repo.recents.clear()
            }
            settings.clearAll()
            _guide.value = null
            withContext(ioDispatcher) { repo.deleteGuide() }
            _state.value = UiState(prefs = readPrefs())
        }
    }

    // ================================================================ Anbieter

    /** Schnellwahl oben: genau diese Anbieter verwenden (leer = unverändert). */
    fun useSources(ids: Set<String>) {
        val set = ids.filter { id -> _state.value.playlists.any { it.id == id } }.toSet()
        if (set.isEmpty() || set == _state.value.activeIds) return
        settings.activeIds = set
        _state.update { it.copy(activeIds = set, sourceFilter = null) }
        load(force = false)
    }

    fun toggleActive(p: PlaylistConfig) {
        val set = settings.activeIds.toMutableSet()
        if (p.id in set) set -= p.id else set += p.id
        settings.activeIds = set
        _state.update { it.copy(activeIds = set, sourceFilter = it.sourceFilter?.takeIf { f -> f in set }) }
        load(force = false)
    }

    /** Demo mit freien Teststreams (nur auf diesem Gerät, nie zum Server). Legt beim ersten Mal zwei Favoriten-Gruppen an. */
    fun startDemo() {
        viewModelScope.launch(safe) {
            val demo = at.streamdock.app.data.Demo.config()
            val list = settings.playlists.filterNot { it.id == demo.id } + demo
            settings.playlists = list
            settings.activeIds = settings.activeIds + demo.id
            _state.update { it.copy(playlists = list, activeIds = settings.activeIds) }
            load(force = false)
            if (_guide.value == null) _guide.value = demoGuide()
            val ready = withTimeoutOrNull(30_000) { state.first { s -> !s.busy && s.catalog?.items?.any { c -> c.channel.source == demo.id } == true } } ?: return@launch
            if (ready.favorites.isNotEmpty()) return@launch
            val byId = ready.catalog?.items.orEmpty().filter { it.channel.source == demo.id }.associateBy { it.channel.streamId }
            for ((group, ids) in at.streamdock.app.data.Demo.starterGroups) {
                val chans = ids.mapNotNull { byId[it] }
                if (chans.isNotEmpty()) addFavorites(chans, group)
            }
            _state.update { it.copy(notice = "Demo mit freien Teststreams – deinen eigenen Anbieter trägst du unter Einstellungen → Anbieter ein") }
        }
    }

    /** Neu oder geändert. Mit Konto (und Erlaubnis) landet er auch auf dem Server. */
    fun savePlaylist(input: PlaylistConfig, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch(safe) {
            try {
                val acc = settings.account
                val existing = settings.playlists.firstOrNull { it.id == input.id }
                // Der Dialog kennt das Abo-Ende nicht – eingetragenes Datum behalten
                val p = if (input.expiresAt == null) input.copy(expiresAt = existing?.expiresAt) else input
                val saved = when {
                    existing?.managed == true -> throw IllegalStateException("Dieser Anbieter wird vom Administrator verwaltet")
                    acc != null && existing?.synced == true -> withContext(ioDispatcher) { repo.sync(acc).updateSource(p) }
                    acc != null && existing == null && acc.canAddSources -> withContext(ioDispatcher) { repo.sync(acc).addSource(p) }
                    else -> p.copy(synced = false, managed = false)
                }
                val list = settings.playlists.filterNot { it.id == p.id } + saved
                settings.playlists = list
                settings.activeIds = settings.activeIds + saved.id
                withContext(ioDispatcher) { repo.deleteCache(saved.id) }
                settings.setLastRefresh(saved.id, 0)
                _state.update { it.copy(playlists = list, activeIds = settings.activeIds) }
                load(force = false)
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message ?: "Speichern fehlgeschlagen")
            }
        }
    }

    /**
     * Abo-Ende eintragen (null = löschen). Mit Konto landet es auf dem Sync-Server (Verwaltung → Abos, Erinnerung per Mail);
     * bei vom Admin verwalteten Zugängen ohne eigene Zugangsdaten lehnt der Server ab.
     */
    fun setExpiry(p: PlaylistConfig, expiresAt: Long?, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch(safe) {
            try {
                val acc = settings.account
                val exp = if (acc != null && p.synced) {
                    withContext(ioDispatcher) { repo.sync(acc).setExpiry(p.id, expiresAt) }.expiresAt
                } else expiresAt
                val list = settings.playlists.map { if (it.id == p.id) it.copy(expiresAt = exp) else it }
                settings.playlists = list
                _state.update { it.copy(playlists = list) }
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message ?: "Speichern fehlgeschlagen")
            }
        }
    }

    /** Einmal am Tag: Hinweis, wenn ein aktiver Zugang bald abläuft bzw. abgelaufen ist. */
    private fun checkAbos() {
        val s = _state.value
        val due = s.playlists.filter { it.id in s.activeIds && !at.streamdock.app.data.Demo.isDemo(it) }
            .mapNotNull { p -> at.streamdock.app.data.Abo.status(p.expiresAt)?.takeIf { it != at.streamdock.app.data.Abo.Status.OK }?.let { p } }
        if (due.isEmpty()) return
        val today = currentTimeMillis() / 86_400_000L
        if (settings.aboNoticeDay == today) return
        settings.aboNoticeDay = today
        val text = due.joinToString(" · ") { p -> "${p.name}: ${at.streamdock.app.data.Abo.label(p.expiresAt)}" }
        stickyNotice = text
        _state.update { it.copy(notice = text) }
    }

    fun deletePlaylist(p: PlaylistConfig) {
        if (p.managed) return
        viewModelScope.launch(safe) {
            val acc = settings.account
            if (p.synced && acc != null) {
                try {
                    withContext(ioDispatcher) { repo.sync(acc).deleteSource(p.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(error = "Löschen am Server fehlgeschlagen: ${e.message}") }
                    return@launch
                }
            }
            withContext(ioDispatcher) { repo.deleteCache(p.id) }
            val list = settings.playlists.filterNot { it.id == p.id }
            settings.playlists = list
            settings.activeIds = settings.activeIds - p.id
            _state.update { it.copy(playlists = list, activeIds = settings.activeIds, sourceFilter = null) }
            load(force = false)
        }
    }

    fun setQuality(q: Quality) { settings.preferredQuality = q; _state.update { it.copy(prefs = readPrefs()) }; settingsChanged() }
    fun setAutoPreset(v: Boolean) { settings.autoPreset = v; _state.update { it.copy(prefs = readPrefs()) }; settingsChanged() }
    fun setLiveFormat(v: String) { settings.liveFormat = v; _state.update { it.copy(prefs = readPrefs()) }; settingsChanged() }
    fun setRefreshHours(v: Int) { settings.refreshHours = v; _state.update { it.copy(prefs = readPrefs()) }; settingsChanged() }

    /** Live-TV auf Sprachen/Länder einschränken (z. B. nur Deutsch = DE, AT, CH). */
    fun setLiveLanguages(langs: Set<String>, unknown: Boolean) {
        settings.liveLanguages = langs
        settings.liveUnknownLanguage = unknown
        _state.update { it.copy(prefs = readPrefs()) }
        settingsChanged()
        load(force = false)
    }
    val lastServerUrl: String get() = settings.lastServerUrl

    /** Inhalte ein/aus: Einschalten lädt beim Anbieter nach, Ausschalten wirkt sofort. */
    fun setLoad(kind: MediaKind, on: Boolean) {
        settingsChanged()
        when (kind) {
            MediaKind.LIVE -> settings.loadLive = on
            MediaKind.MOVIE -> settings.loadMovies = on
            MediaKind.SERIES -> settings.loadSeries = on
        }
        _state.update { it.copy(prefs = readPrefs()) }
        if (on) _state.value.active.forEach { settings.setLastRefresh(it.id, 0) }
        load(force = false)
    }

    fun setLanguages(langs: Set<String>, unknown: Boolean) {
        settingsChanged()
        settings.languages = langs
        settings.unknownLanguage = unknown
        _state.update { it.copy(prefs = readPrefs()) }
        load(force = false)
    }

    // ================================================================ EPG

    /** Programm vom Server holen, wenn es dort neuer ist (oder [force]). */
    private suspend fun refreshGuide(client: SyncClient, force: Boolean) {
        if (_guideLoading.value) return
        _guideLoading.value = true
        try {
            val remote = withContext(ioDispatcher) { client.epgGeneratedAt() }
            if (remote == 0L) return
            if (!force && remote == settings.epgGeneratedAt && _guide.value != null) return
            val g = withContext(ioDispatcher) {
                client.downloadEpg(repo.guideFile)
                // Geräte mit wenig Java-Speicher (TV-Sticks: 384 MB): altes Programm vorher freigeben, sonst lägen
                // altes und neues gleichzeitig im Speicher. Das Programm fehlt dafür ein paar Sekunden.
                if (maxHeapBytes() < 600L * 1024 * 1024) _guide.value = null
                repo.loadGuide()
            }
            if (g != null) {
                _guide.value = g
                settings.epgGeneratedAt = g.generatedAt
                _epg.value = emptyMap()
                epgLock.locked { epgNext.clear() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Programm ist Beiwerk – ohne bleibt die Einzelabfrage beim Anbieter
        } finally {
            _guideLoading.value = false
        }
    }

    /** Für den Knopf im TV-Programm. */
    fun refreshGuideNow() {
        val acc = settings.account ?: return
        viewModelScope.launch(safe) { refreshGuide(repo.sync(acc), force = true) }
    }

    /** Live-Sender mit Programm, Favoriten zuerst (Reihenfolge wie in den Gruppen). */
    fun guideChannels(favoritesOnly: Boolean): List<IndexedChannel> {
        val s = _state.value
        val g = _guide.value
        val catalog = s.catalog ?: return emptyList()
        val favs = s.shownGroups().flatMap { grp -> s.groupFavorites(grp) }
            .mapNotNull { s.resolutions[it.id]?.channel }.filter { it.channel.kind == MediaKind.LIVE }.distinctBy { it.channel.uid }
        if (favoritesOnly) return favs
        val rest = NaturalOrder.sort(catalog.items.filter {
            it.channel.kind == MediaKind.LIVE && (g == null || g.byUid.containsKey(it.channel.uid)) && !(adultHiddenNow() && isAdult(it))
        }) { it.channel.name }
        return (favs + rest).distinctBy { it.channel.uid }
    }

    /**
     * Sender fürs TV-Programm nach Auswahl: "g:<Gruppe>" = Favoriten dieser Gruppe,
     * "c:<Kategorie-Schlüssel>" = Live-Kategorie, sonst alle (Favoriten zuerst).
     */
    fun guideChannelsFor(selection: String?): List<IndexedChannel> {
        val s = _state.value
        return when {
            selection == null || selection == "all" -> guideChannels(favoritesOnly = false)
            selection.startsWith("g:") -> {
                val grp = selection.removePrefix("g:")
                s.groupFavorites(grp)
                    .mapNotNull { s.resolutions[it.id]?.channel }.filter { it.channel.kind == MediaKind.LIVE }.distinctBy { it.channel.uid }
            }
            selection.startsWith("c:") -> {
                val key = selection.removePrefix("c:")
                s.categories[MediaKind.LIVE].orEmpty().firstOrNull { it.key == key }?.items.orEmpty().distinctBy { it.channel.uid }
            }
            else -> guideChannels(favoritesOnly = false)
        }
    }

    /** Favoriten-Gruppen, in denen Live-Sender stecken (Auswahl im TV-Programm). */
    fun liveFavoriteGroups(): List<String> {
        val s = _state.value
        return s.shownGroups().filter { g -> s.favorites.any { it.group == g && it.kind == MediaKind.LIVE } }
    }

    /** Sender suchen (für das TV-Programm). */
    suspend fun searchChannels(query: String, limit: Int = 12): List<IndexedChannel> {
        val index = _state.value.index ?: return emptyList()
        return withContext(Dispatchers.Default) {
            NaturalOrder.sort(index.search(query, limit = limit, kinds = setOf(MediaKind.LIVE), exclude = { adultHiddenNow() && isAdult(it) }).map { it.item }) { it.channel.name }
        }
    }

    suspend fun searchGuide(query: String): List<Guide.Hit> {
        val g = _guide.value ?: return emptyList()
        val chans = guideChannels(favoritesOnly = false)
        val acc = settings.account
        if (acc != null) {
            // Am Server auch in den Beschreibungen suchen
            try {
                val byUid = chans.associateBy { it.channel.uid }
                val hits = withContext(ioDispatcher) { repo.sync(acc).epgSearch(query) }
                return hits.mapNotNull { h -> byUid["${h.source}|${h.streamId}"]?.let { Guide.Hit(it, h.entry) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // offline: lokal über die Titel suchen
            }
        }
        return withContext(Dispatchers.Default) { g.search(query, chans) }
    }

    /** Beschreibung nachladen (das Programm auf dem Gerät enthält nur Titel und Zeiten). */
    suspend fun programmeDescription(c: IndexedChannel, e: XtreamClient.EpgEntry): String {
        if (e.desc.isNotBlank()) return e.desc
        val acc = settings.account ?: return ""
        val src = c.channel.source ?: return ""
        return try {
            withContext(ioDispatcher) { repo.sync(acc).epgDetail(src, c.channel.streamId, e.start) }
        } catch (ex: CancellationException) {
            throw ex
        } catch (_: Exception) {
            ""
        }
    }

    private fun epgKey(c: IndexedChannel) = c.channel.uid

    /**
     * Jetzt/Danach für einen sichtbaren Sender holen (max. 4 gleichzeitig). Darf beliebig oft gerufen werden: Beim Anbieter
     * nachgefragt wird erst wieder, wenn die laufende Sendung zu Ende ist.
     */
    fun requestEpg(c: IndexedChannel) {
        if (c.channel.kind != MediaKind.LIVE) return
        val key = epgKey(c)
        val now = currentTimeMillis()
        // Programm vom Server vorhanden (und nicht schon abgelaufen)? Dann keine Einzelabfrage beim Anbieter nötig.
        val nowS = now / 1000
        _guide.value?.forChannel(c.channel.uid)?.filter { it.end == 0L || it.end > nowS }?.takeIf { it.isNotEmpty() }?.let { list ->
            val cur = _epg.value[key]
            if (cur.isNullOrEmpty() || cur.first().end in 1..nowS) _epg.update { it + (key to list.take(4)) }
            return
        }
        val p = _state.value.playlist(c.channel.source) ?: return
        if (at.streamdock.app.data.Demo.isDemo(p)) {
            val cur = _epg.value[key]
            if (cur == null || cur.first().end * 1000 <= now) _epg.update { it + (key to at.streamdock.app.data.Demo.epg(c.channel.streamId, 4)) }
            return
        }
        if (p.type != PlaylistConfig.Type.XTREAM) return
        epgLock.locked {
            if (now < (epgNext[key] ?: 0L)) return
            epgNext[key] = now + 5 * 60_000L            // läuft gerade; klappt es nicht, erst in fünf Minuten wieder
        }
        viewModelScope.launch(safe) {
            val list = epgSem.withPermit {
                withContext(ioDispatcher) { runCatching { repo.xtream(p).shortEpg(c.channel.streamId, 4) }.getOrNull() }
            } ?: return@launch
            val t = currentTimeMillis()
            val coming = list.filter { it.end == 0L || it.end * 1000 > t }
            val until = coming.firstOrNull()?.let { it.end * 1000 } ?: 0L
            epgLock.locked { epgNext[key] = if (until > 0) until.coerceIn(t + 60_000L, t + 60 * 60_000L) else t + 20 * 60_000L }
            _epg.update { it + (key to coming) }
        }
    }

    /** Programmvorschau für den Dialog (mehr Einträge). */
    suspend fun programme(c: IndexedChannel): List<XtreamClient.EpgEntry> {
        val nowS0 = currentTimeMillis() / 1000
        _guide.value?.forChannel(c.channel.uid)?.filter { it.end == 0L || it.end > nowS0 }?.distinctBy { it.start to it.title }
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        val p = _state.value.playlist(c.channel.source) ?: return emptyList()
        if (at.streamdock.app.data.Demo.isDemo(p)) return at.streamdock.app.data.Demo.epg(c.channel.streamId, 16)
        if (p.type != PlaylistConfig.Type.XTREAM) return emptyList()
        val nowS = currentTimeMillis() / 1000
        return withContext(ioDispatcher) { repo.xtream(p).shortEpg(c.channel.streamId, 16) }.filter { it.end == 0L || it.end > nowS }
    }

    // ================================================================ Archiv: vergangene Sendungen, die der Anbieter gespeichert hat

    fun hasArchive(c: IndexedChannel): Boolean = c.channel.kind == MediaKind.LIVE && c.channel.archive > 0

    /** Läuft die Sendung noch oder ist sie höchstens so lange her, wie der Anbieter sie aufhebt? */
    fun canReplay(c: IndexedChannel, e: XtreamClient.EpgEntry): Boolean {
        val now = currentTimeMillis() / 1000
        return hasArchive(c) && e.start in now - c.channel.archive * 86_400L until now - 60
    }

    /**
     * Vergangene Sendungen, neueste zuerst; ganz oben steht die laufende. Kennt der Anbieter das Programm nicht, stehen die Stunden da –
     * nur die letzten Sendungen sind dann aus dem Programm vom Sync-Server.
     */
    suspend fun pastShows(c: IndexedChannel): List<PastShow> {
        val p = _state.value.playlist(c.channel.source) ?: return emptyList()
        val days = c.channel.archive
        val now = currentTimeMillis() / 1000
        if (days <= 0) return emptyList()
        if (at.streamdock.app.data.Demo.isDemo(p)) return at.streamdock.app.data.Demo.past(c.channel.streamId, days, now)
        val list = if (p.type != PlaylistConfig.Type.XTREAM) emptyList()
        else try {
            withContext(ioDispatcher) { repo.xtream(p).pastShows(c.channel.streamId, days, now) }
        } catch (e: at.streamdock.app.net.NetworkException) {
            throw e
        } catch (e: okio.IOException) {
            emptyList()                              // kann oder will der Anbieter nicht sagen
        }
        if (list.isNotEmpty()) return list
        val known = Archive.usable(_guide.value?.forChannel(c.channel.uid).orEmpty().map { PastShow(it.title, it.start, it.end, it.desc) }, days, now)
        val before = known.minOfOrNull { it.start } ?: Long.MAX_VALUE
        return known + Archive.hours(days, now).filter { it.end <= before }
    }

    /** Laufende Sendung, falls der Anbieter sie von Anfang an gespeichert hat (für „Von Anfang an“). */
    fun runningShow(c: IndexedChannel): XtreamClient.EpgEntry? {
        val now = currentTimeMillis() / 1000
        val list = _guide.value?.forChannel(c.channel.uid).orEmpty().ifEmpty { _epg.value[c.channel.uid].orEmpty() }
        return list.firstOrNull { it.start <= now && it.end > now }?.takeIf { canReplay(c, it) }
    }

    fun playPast(c: IndexedChannel, e: XtreamClient.EpgEntry) = playPast(c, PastShow(e.title, e.start, e.end, e.desc))

    /** Gespeicherte Sendung abspielen – die laufende von Anfang an. */
    fun playPast(c: IndexedChannel, show: PastShow) {
        viewModelScope.launch(safe) { pastItem(c, show)?.let { startPlayer(listOf(it), 0) } }
    }

    /**
     * Gespeicherte Sendung für den Player; null = dazu fehlt die Adresse (die Meldung steht dann in der App).
     * [live] = der Sender, von dem aus man sie einschaltet: Dorthin geht es zurück, wenn man die laufende Sendung eingeholt hat.
     */
    suspend fun pastItem(c: IndexedChannel, show: PastShow, live: PlayItem? = null): PlayItem? {
        val p = _state.value.playlist(c.channel.source) ?: return null
        val build = archiveUrls(p, c.channel, show) ?: run {
            _state.update { it.copy(error = "Zu dieser Sendung fehlt die Adresse beim Anbieter.") }
            return null
        }
        val now = currentTimeMillis() / 1000
        val archive = ArchiveShow(
            start = show.start, end = show.end + Archive.RESERVE, endsAt = show.end, form = settings.archiveForm(p.id),
            live = live ?: if (show.end > now) livePlayItem(c) else null, onForm = { settings.setArchiveForm(p.id, it) }, build = build,
        )
        val at = "${Guide.dayLabel(show.start)}, ${hhmm(show.start * 1000)}"
        return PlayItem("${show.title}  ·  ${c.channel.name}  ·  $at", build(show.start, 1).first(), live = false, sourceId = p.id,
            logo = c.channel.logo, key = pastKey(c, show.start), adult = isAdult(c), archive = archive)
    }

    /** Unter diesem Schlüssel steht in [positions], wie weit man eine gespeicherte Sendung gesehen hat. */
    fun pastKey(c: IndexedChannel, start: Long): String = "a|${c.channel.uid}|$start"

    /** Laufende Sendung dieses Senders von Anfang an – für den Player, der ihn gerade zeigt; null = geht nicht. */
    suspend fun fromStart(item: PlayItem): PlayItem? {
        val c = channelFor(item.sourceId, item.streamId) ?: return null
        val e = runningShow(c) ?: return null
        return pastItem(c, PastShow(e.title, e.start, e.end, e.desc), live = item)
    }

    fun canReplay(item: PlayItem): Boolean = item.live && channelFor(item.sourceId, item.streamId)?.let { runningShow(it) } != null

    /** -> Adressen ab einem Zeitpunkt; null = für diesen Sender geht es nicht. */
    private suspend fun archiveUrls(p: PlaylistConfig, c: Channel, show: PastShow): ((Long, Int) -> List<String>)? {
        if (at.streamdock.app.data.Demo.isDemo(p)) return { _, _ -> listOfNotNull(c.url) }
        if (p.type != PlaylistConfig.Type.XTREAM) {
            val how = c.catchup ?: return null
            val live = c.url ?: return null
            val urls = { from: Long, minutes: Int ->
                listOfNotNull(Catchup.url(live, how, from, from + minutes * 60L, currentTimeMillis() / 1000, Archive::localParts))
            }
            return urls.takeIf { it(show.start, 1).isNotEmpty() }
        }
        val x = repo.xtream(p)
        // Die Uhr des Anbieters: aus der Sendung selbst, sonst vom letzten Laden, sonst jetzt fragen; zur Not gilt unsere Zeitzone
        val shift = show.shift ?: settings.archiveShift(p.id)
            ?: withContext(ioDispatcher) { runCatching { x.authenticate().shift }.getOrNull() }?.also { settings.setArchiveShift(p.id, it) }
            ?: Archive.localParts(show.start).let { at -> Archive.parse("${at[0]}-${at[1]}-${at[2]} ${at[3]}:${at[4]}")?.let { ((it - show.start / 60 * 60)).toInt() } } ?: 0
        return { from, minutes -> x.archiveUrls(c.streamId, from, minutes, shift) }
    }

    fun livePlayItem(c: IndexedChannel): PlayItem? {
        val p = _state.value.playlist(c.channel.source) ?: return null
        val url = repo.playUrl(p, c.channel) ?: return null
        return PlayItem(c.channel.name, url, live = true, c.channel.streamId, c.channel.source, logo = c.channel.logo, adult = isAdult(c))
    }

    // ================================================================ Erinnerungen

    /** switch = true: kurz vor Beginn automatisch umschalten (sonst nur erinnern), record = true: aufnehmen (nur am PC). */
    fun addReminder(c: IndexedChannel, e: XtreamClient.EpgEntry, channelLabel: String = c.channel.name, switch: Boolean = false, record: Boolean = false) {
        val r = Reminder(
            id = "${c.channel.uid}@${e.start}", title = e.title, channel = channelLabel,
            source = c.channel.source, streamId = c.channel.streamId, start = e.start, end = e.end, switch = switch, record = record,
        )
        platform.addReminder(r)
        val text = if (record) "Aufnahme vorgemerkt: ${e.title} (${r.label}) – StreamDock muss dann laufen"
        else if (switch) "Umschalten eingestellt: ${e.title} (${r.label}) – 1 Minute vorher wird umgeschaltet"
        else "Erinnerung gesetzt: ${e.title} (${r.label})"
        _state.update { it.copy(reminders = platform.upcomingReminders(), notice = text) }
    }

    fun reminderFor(c: IndexedChannel, e: XtreamClient.EpgEntry): Reminder? =
        _state.value.reminders.firstOrNull { it.id == "${c.channel.uid}@${e.start}" }

    /** Fällige Umschalt-Erinnerung ausführen: Sender starten und kurz Bescheid geben. */
    fun switchFor(r: Reminder) {
        _state.update { it.copy(notice = "Umgeschaltet auf ${r.channel}: ${r.title}") }
        watch(r)
    }

    /**
     * Sender einer Erinnerung starten – auch, wenn die Oberfläche gerade verdeckt ist und nicht selbst nachsieht. Damit ist sie
     * erledigt: Bliebe sie stehen, schaltete die App bei jedem neuen Start während der Sendung wieder um.
     */
    fun watch(r: Reminder) {
        removeReminder(r.id)
        requestPlay(r.source, r.streamId)
        if (_state.value.catalog != null) consumePendingPlay()
    }

    fun removeReminder(id: String) {
        platform.removeReminder(id)
        _state.update { it.copy(reminders = platform.upcomingReminders()) }
    }

    fun hasReminder(c: IndexedChannel, e: XtreamClient.EpgEntry) = _state.value.reminders.any { it.id == "${c.channel.uid}@${e.start}" }

    fun refreshReminders() = _state.update { it.copy(reminders = platform.upcomingReminders()) }

    // ================================================================ Abspielen auf Anforderung (Erinnerung)

    fun requestPlay(source: String?, streamId: String) {
        _state.update { it.copy(pendingPlay = source to streamId) }
    }

    private fun pendingPlayCheck() { /* AppRoot führt pendingPlay aus, sobald der Katalog da ist */ }

    /** Wird von der Oberfläche aufgerufen, sobald ein Katalog geladen ist. */
    fun consumePendingPlay() {
        val s = _state.value
        val (source, stream) = s.pendingPlay ?: return
        val catalog = s.catalog ?: return
        val c = catalog.byId(MediaKind.LIVE, stream, source) ?: catalog.items.firstOrNull { it.channel.streamId == stream && it.channel.kind == MediaKind.LIVE }
        _state.update { it.copy(pendingPlay = null) }
        if (c != null) play(listOf(c), 0)
        else _state.update { it.copy(error = "Der Sender der Erinnerung ist derzeit nicht in der Senderliste") }
    }

    /** Erwachsenen-Inhalte aus-/einblenden. Einblenden mit gesetzter PIN nur über [unlockAdult]. */
    fun setHideAdult(v: Boolean) {
        if (!v && _state.value.parentalPin != null && settings.hideAdult) {
            _state.update { it.copy(notice = "Erwachsenen-Inhalte sind mit PIN geschützt") }
            return
        }
        settings.hideAdult = v
        if (v) settings.adultUntil = 0L
        settingsChanged()
        applyAdult()
    }

    // ================================================================ Jugendschutz

    private fun adultHiddenNow(): Boolean = settings.hideAdult && currentTimeMillis() >= settings.adultUntil

    /** Sichtbarkeit neu berechnen, Kategorien neu filtern und das automatische Wieder-Sperren planen. */
    private fun applyAdult(rebuild: Boolean = true) {
        val hidden = adultHiddenNow()
        val until = if (settings.hideAdult && !hidden) settings.adultUntil else 0L
        val changed = _state.value.adultHidden != hidden
        _state.update { it.copy(prefs = readPrefs(), adultHidden = hidden, adultUntil = until) }
        val catalog = _state.value.catalog
        if (rebuild && catalog != null && changed) viewModelScope.launch(safe) {
            val cats = withContext(Dispatchers.Default) { buildCategories(catalog, hidden) }
            _state.update { it.copy(categories = cats) }
        }
        relockJob?.cancel()
        if (until > 0L && until < Long.MAX_VALUE) {
            relockJob = viewModelScope.launch(safe) {
                delay((until - currentTimeMillis()).coerceAtLeast(1000L))
                settings.adultUntil = 0L
                applyAdult()
            }
        }
    }

    fun checkPin(pin: String): Boolean = _state.value.parentalPin.let { it == null || Pin.matches(it, pin) }

    /**
     * Erwachsenen-Inhalte mit PIN zeigen: [forMs] = null → dauerhaft (Ausblenden aus), sonst nur so lange auf diesem Gerät.
     * Gibt false zurück, wenn die PIN falsch ist.
     */
    fun unlockAdult(pin: String, forMs: Long?): Boolean {
        if (!checkPin(pin)) {
            _state.update { it.copy(notice = "Falsche PIN") }
            return false
        }
        if (forMs == null && _state.value.parentalPin != null) {
            // Mit PIN nur dieses Gerät dauerhaft öffnen – „Ausblenden“ bleibt an (wird abgeglichen, andere Geräte bleiben zu)
            settings.adultUntil = Long.MAX_VALUE
        } else if (forMs == null) {
            settings.hideAdult = false
            settings.adultUntil = 0L
            settingsChanged()
        } else {
            settings.adultUntil = currentTimeMillis() + forMs
        }
        applyAdult()
        return true
    }

    /** Sofort wieder sperren (Ausblenden an, zeitweise Freischaltung weg). */
    fun lockAdult() = setHideAdult(true)

    /** PIN festlegen, ändern oder entfernen ([new] = null). Mit bestehender PIN muss [old] stimmen. */
    fun setPin(old: String?, new: String?): Boolean {
        val cur = _state.value.parentalPin
        if (cur != null && (old == null || !Pin.matches(cur, old))) {
            _state.update { it.copy(notice = "Bisherige PIN stimmt nicht") }
            return false
        }
        if (new != null && !Pin.valid(new)) {
            _state.update { it.copy(notice = "Die PIN braucht 4 bis 8 Ziffern") }
            return false
        }
        val hash = new?.let { Pin.hash(it) }
        mutate { s -> s.copy(parentalPin = hash) }
        if (hash != null && !settings.hideAdult) {
            // Mit neuer PIN gleich schützen – sonst blieben die Inhalte offen
            settings.hideAdult = true
            settings.adultUntil = 0L
            settingsChanged()
            applyAdult()
        }
        _state.update {
            it.copy(notice = if (hash == null) "PIN entfernt" else "PIN gespeichert – Erwachsenen-Inhalte gibt es jetzt nur noch mit PIN (auf allen Geräten)")
        }
        return true
    }

    /** Gruppe in Live-TV, Programm und Player aus-/einblenden (unter Favoriten bleibt sie zum Wieder-Einblenden). */
    fun setGroupHidden(group: String, hidden: Boolean) = mutate { s ->
        s.copy(hiddenGroups = if (hidden) s.hiddenGroups + group else s.hiddenGroups - group)
    }

    /** Gruppe als Erwachsenen-Gruppe markieren; die Markierung entfernen braucht bei gesetzter PIN die PIN. */
    fun setGroupAdult(group: String, adult: Boolean, pin: String? = null): Boolean {
        if (!adult && !checkPin(pin ?: "")) {
            _state.update { it.copy(notice = "Falsche PIN") }
            return false
        }
        mutate { s -> s.copy(adultGroups = if (adult) s.adultGroups + group else s.adultGroups - group) }
        if (adult && _state.value.adultHidden) {
            _state.update { it.copy(notice = "„$group“ ist ausgeblendet, bis Erwachsenen-Inhalte freigeschaltet sind") }
        }
        return true
    }

    // ================================================================ Abspielen

    fun play(items: List<IndexedChannel>, index: Int, favorites: List<Favorite>? = null) {
        val chosen = items.getOrNull(index) ?: return
        // Serie (z. B. aus den Favoriten): Folgen zeigen – hat selbst keinen Stream, sonst startete der erste Eintrag der Gruppe
        if (chosen.channel.kind == MediaKind.SERIES) { _state.update { it.copy(openSeries = chosen) }; return }
        // Einzelner Live-Sender (aus Programm, Suche, Erinnerung): Gruppe bzw. Kategorie mitgeben,
        // damit Senderliste und ↑/↓ im Player funktionieren
        if (items.size == 1 && favorites == null && chosen.channel.kind == MediaKind.LIVE) {
            liveContext(items[0])?.let { (list, favs) ->
                val i = list.indexOfFirst { it.channel.uid == items[0].channel.uid }
                if (list.size > 1 && i >= 0) return play(list, i, favs)
            }
        }
        val s = _state.value
        val playable = ArrayList<PlayItem>()
        var start = -1
        // Sehr lange Listen („Alle“ mit zigtausend Sendern): Nur die Umgebung mitgeben. Für alle die Adressen zu bauen, dauerte am
        // TV-Stick spürbar und kostete viel Speicher – bis ans Ende schaltet ohnehin niemand durch.
        val from = if (items.size <= NEAR) 0 else (index - NEAR / 2).coerceIn(0, items.size - NEAR)
        for (i in from until minOf(from + NEAR, items.size)) {
            val c = items[i]
            // Umschalten geht nur zwischen Sendern; ein Film läuft allein (danach soll nicht der nächste der Liste anfangen)
            if (if (chosen.channel.kind == MediaKind.LIVE) c.channel.kind != MediaKind.LIVE else i != index) continue
            val p = s.playlist(c.channel.source) ?: continue
            val url = repo.playUrl(p, c.channel) ?: continue
            if (i == index) start = playable.size
            val alts = favorites?.getOrNull(i)?.let { f ->
                alternatives(f).filter { it.channel.uid != c.channel.uid }
                    .mapNotNull { a -> s.playlist(a.channel.source)?.let { ap -> repo.playUrl(ap, a.channel) } }.take(4)
            }.orEmpty()
            val title = favorites?.getOrNull(i)?.label ?: c.channel.name
            val live = c.channel.kind == MediaKind.LIVE
            playable += PlayItem(title, url, live, c.channel.streamId, c.channel.source, alts, c.channel.logo,
                key = if (live) null else resumeKey(c), adult = live && isAdult(c))
        }
        if (start < 0) { _state.update { it.copy(error = "„${chosen.channel.name}“ lässt sich gerade nicht abspielen – Anbieter noch eingeschaltet?") }; return }
        startPlayer(playable, start)
    }

    fun closeSeries() = _state.update { it.copy(openSeries = null) }

    // ------------------------------------------------ Weiterschauen
    val positions: StateFlow<Map<String, at.streamdock.app.data.Positions.Entry>> get() = repo.positions.all

    /** Kennung, unter der der Stand eines Films steht (bei Serien steht er bei den Folgen, siehe [episodeKey]). */
    fun resumeKey(c: IndexedChannel): String = "m|" + c.channel.uid
    fun episodeKey(series: Channel, e: XtreamClient.Episode): String = "e|${series.source}|${e.id}"

    /** Angefangene Filme bzw. Serien, zuletzt angesehene zuerst. */
    fun resumeItems(kind: MediaKind, known: Map<String, at.streamdock.app.data.Positions.Entry> = positions.value): List<IndexedChannel> {
        val catalog = _state.value.catalog ?: return emptyList()
        val wanted = HashMap<String, Long>()
        for (e in known.values) {
            val uid = when {
                // Von vorn begonnen und gleich wieder zu: gilt als nicht angefangen
                kind == MediaKind.MOVIE && e.parent == null && !e.done && e.pos >= at.streamdock.app.data.Positions.MIN -> e.key.removePrefix("m|")
                kind == MediaKind.SERIES && e.parent != null -> e.parent
                else -> continue
            }
            wanted[uid] = maxOf(wanted[uid] ?: 0L, e.at)
        }
        // Serie ganz durch: letzte Folge fertig und danach nichts mehr angesehen
        for (e in known.values) if (e.parent != null && e.last && e.done && wanted[e.parent] == e.at) wanted.remove(e.parent)
        if (wanted.isEmpty()) return emptyList()
        return catalog.items.filter { it.channel.kind == kind && it.channel.uid in wanted && !(adultHiddenNow() && isAdult(it)) }
            .sortedByDescending { wanted[it.channel.uid] }
    }

    /** Folge, mit der es weitergeht: die zuletzt angesehene bzw. (ist die fertig) die nächste. */
    fun nextEpisode(series: Channel, episodes: List<XtreamClient.Episode>): Int {
        val known = positions.value
        val i = episodes.indices.filter { known[episodeKey(series, episodes[it])] != null }
            .maxByOrNull { known.getValue(episodeKey(series, episodes[it])).at } ?: return 0
        val done = known.getValue(episodeKey(series, episodes[i])).done
        return if (done && i < episodes.lastIndex) i + 1 else i
    }

    /** Stand vergessen – beginnt wieder von vorn und verschwindet aus „Weiterschauen“. */
    fun forgetPosition(c: IndexedChannel) = repo.positions.forget(if (c.channel.kind == MediaKind.SERIES) c.channel.uid else resumeKey(c))
    fun hasPosition(c: IndexedChannel, known: Map<String, at.streamdock.app.data.Positions.Entry> = positions.value): Boolean =
        if (c.channel.kind == MediaKind.SERIES) known.values.any { it.parent == c.channel.uid } else resumeKey(c) in known

    // ------------------------------------------------ Zuletzt gesehen
    val recents: StateFlow<List<at.streamdock.app.data.Recents.Seen>> get() = repo.recents.all

    /** Zuletzt gesehene Sender, neueste zuerst – soweit es sie beim Anbieter noch gibt. */
    fun recentChannels(known: List<at.streamdock.app.data.Recents.Seen> = recents.value): List<IndexedChannel> {
        val catalog = _state.value.catalog ?: return emptyList()
        return known.mapNotNull { catalog.byId(MediaKind.LIVE, it.id, it.source) }.filterNot { adultHiddenNow() && isAdult(it) }
    }
    fun isRecent(c: IndexedChannel) = at.streamdock.app.data.Recents.Seen(c.channel.source, c.channel.streamId) in recents.value
    fun forgetRecent(c: IndexedChannel) = repo.recents.forget(at.streamdock.app.data.Recents.Seen(c.channel.source, c.channel.streamId))

    /**
     * Kategorie, die gleich nach „Alle“ steht: angefangene Filme bzw. Serien, bei Live-TV die zuletzt gesehenen Sender
     * (null = noch nichts). [only] = nur dieser Anbieter.
     */
    fun againCategory(
        kind: MediaKind, known: Map<String, at.streamdock.app.data.Positions.Entry>, seen: List<at.streamdock.app.data.Recents.Seen>, only: String? = null,
    ): CategoryGroup? {
        val items = (if (kind == MediaKind.LIVE) recentChannels(seen) else resumeItems(kind, known)).filter { only == null || it.channel.source == only }
        return if (items.isEmpty()) null
        else if (kind == MediaKind.LIVE) CategoryGroup("~zuletzt", "Zuletzt gesehen", null, items) else CategoryGroup("~weiter", "Weiterschauen", null, items)
    }

    /** Laufende Sendung für die Senderliste im Player; noch unbekannte wird geholt und steht beim nächsten Mal da. */
    fun nowOn(item: PlayItem): String? {
        val c = channelFor(item.sourceId, item.streamId) ?: return null
        requestEpg(c)
        val now = currentTimeMillis() / 1000
        return _epg.value[c.channel.uid]?.firstOrNull { it.start <= now && (it.end == 0L || it.end > now) }?.title
    }

    /** Favoriten-Gruppe, in der der Sender steckt (erste in Gruppen-Reihenfolge) – sonst seine Kategorie. */
    private fun liveContext(c: IndexedChannel): Pair<List<IndexedChannel>, List<Favorite>?>? {
        val s = _state.value
        val uid = c.channel.uid
        val groupOrder = s.shownGroups().withIndex().associate { it.value to it.index }
        val live = s.favorites.filter { it.kind == MediaKind.LIVE && it.group in groupOrder }
        val hit = live.filter { s.resolutions[it.id]?.channel?.channel?.uid == uid }
            .minWithOrNull(compareBy({ groupOrder[it.group] ?: Int.MAX_VALUE }, { it.position }))
        if (hit != null) {
            val pairs = s.groupFavorites(hit.group).filter { it.kind == MediaKind.LIVE }
                .mapNotNull { f -> s.resolutions[f.id]?.channel?.let { ch -> f to ch } }
                .distinctBy { it.second.channel.uid }
            return pairs.map { it.second } to pairs.map { it.first }
        }
        // nicht „Alle“ – sonst ginge ▲/▼ durch sämtliche Sender statt durch die der Kategorie
        val cat = s.categories[MediaKind.LIVE].orEmpty().firstOrNull { g -> g.key != "*" && g.items.any { it.channel.uid == uid } } ?: return null
        return cat.items.distinctBy { it.channel.uid } to null
    }

    fun playEpisodes(series: Channel, episodes: List<XtreamClient.Episode>, index: Int) {
        val p = _state.value.playlist(series.source) ?: return
        val x = repo.xtream(p)
        val items = episodes.map { e ->
            PlayItem("${series.name} – S${e.season} E${e.number} ${e.title}", x.episodeUrl(e.id, e.extension), live = false, sourceId = p.id,
                logo = series.logo, key = episodeKey(series, e), parent = series.uid)
        }
        startPlayer(items, index)
    }

    private fun startPlayer(items: List<PlayItem>, index: Int) {
        platform.startPlayer(items, index, _state.value.playlists.associateBy { it.id })
    }

    /** Für Player-Overlays (Desktop): EPG eines Wiedergabe-Eintrags. */
    suspend fun epgFor(item: PlayItem, limit: Int = 3): List<XtreamClient.EpgEntry> {
        val p = _state.value.playlist(item.sourceId) ?: return emptyList()
        val id = item.streamId ?: return emptyList()
        val nowG = currentTimeMillis() / 1000
        _guide.value?.forChannel("${item.sourceId}|$id")?.filter { it.end == 0L || it.end > nowG }?.distinctBy { it.start to it.title }
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        if (!item.live || p.type != PlaylistConfig.Type.XTREAM) return emptyList()
        val nowS = currentTimeMillis() / 1000
        return withContext(ioDispatcher) { runCatching { repo.xtream(p).shortEpg(id, limit) }.getOrDefault(emptyList()) }
            .filter { it.end == 0L || it.end > nowS }
    }

    /** Kann der Anbieter etwas zu diesem Film sagen (Handlung, Jahr, Dauer …)? Eine M3U-Liste kennt nur Namen. */
    fun hasInfo(c: IndexedChannel): Boolean = c.channel.kind == MediaKind.MOVIE && _state.value.playlist(c.channel.source)?.type == PlaylistConfig.Type.XTREAM

    suspend fun filmInfo(c: IndexedChannel): at.streamdock.app.data.MediaInfo {
        val p = _state.value.playlist(c.channel.source) ?: return at.streamdock.app.data.MediaInfo.NONE
        return withContext(ioDispatcher) { repo.xtream(p).filmInfo(c.channel.streamId) }
    }

    /** [info]: Angaben zur Serie selbst (Handlung, Jahr …). */
    suspend fun loadEpisodes(series: Channel, info: (at.streamdock.app.data.MediaInfo) -> Unit = {}): List<XtreamClient.Episode> {
        val p = _state.value.playlist(series.source) ?: return emptyList()
        if (p.type != PlaylistConfig.Type.XTREAM) return emptyList()
        var about: at.streamdock.app.data.MediaInfo? = null
        val list = withContext(ioDispatcher) { repo.xtream(p).seriesEpisodes(series.streamId) { about = it } }
        about?.let(info)
        return list
    }

    companion object {
        private val ADULT = at.streamdock.core.Rx("(?i)(xxx|adult|porn|erotik|\\b18\\+)")
        /** So viele Einträge einer langen Senderliste gehen höchstens an den Player. */
        private const val NEAR = 2_000
        @OptIn(ExperimentalUuidApi::class)
        fun newId(): String = Uuid.random().toString()
    }
}

/** Favoriten einer Gruppe in Anzeige-Reihenfolge: eigene Reihenfolge, wenn selbst sortiert, sonst A–Z nach Name. */
fun UiState.groupFavorites(group: String): List<Favorite> {
    val inGroup = favorites.filter { it.group == group }
    return if (group in customOrder) inGroup.sortedBy { it.position }
    else NaturalOrder.sort(inGroup.sortedBy { it.position }) { it.label }
}

/** Gruppen zum Anschauen (Live-TV, Programm, Player): ohne ausgeblendete und ohne gesperrte Erwachsenen-Gruppen. */
fun UiState.shownGroups(): List<String> = groups.filter { it !in hiddenGroups && !(adultHidden && it in adultGroups) }

/** Gruppen zum Verwalten und Hinzufügen: alle außer gesperrten Erwachsenen-Gruppen (Kinder sehen sie nicht). */
fun UiState.editableGroups(): List<String> = groups.filter { !(adultHidden && it in adultGroups) }

/** Rückfragen vor dem Löschen – es wirkt sofort und mit Konto auf allen Geräten. */
fun groupDeleteText(s: UiState, group: String): String {
    val n = s.favorites.count { it.group == group }
    val what = when (n) { 0 -> "Die Gruppe ist leer."; 1 -> "Der Favorit darin wird mit gelöscht."; else -> "Die $n Favoriten darin werden mit gelöscht." }
    return what + if (s.account != null) " Das gilt auch auf deinen anderen Geräten." else ""
}

fun providerDeleteText(p: PlaylistConfig): String =
    if (p.synced) "Er verschwindet aus deinem Konto und damit von allen deinen Geräten. Deine Favoriten bleiben erhalten."
    else "Er wird von diesem Gerät entfernt. Deine Favoriten bleiben erhalten."

const val DEVICE_REMOVE_TEXT = "Auf dem Gerät muss man sich danach neu anmelden."

/** Anzahl gerade gesperrter Erwachsenen-Gruppen. */
fun UiState.lockedGroups(): Int = if (adultHidden) groups.count { it in adultGroups } else 0
