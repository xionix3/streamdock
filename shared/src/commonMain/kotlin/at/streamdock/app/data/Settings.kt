package at.streamdock.app.data

import at.streamdock.core.MediaKind
import at.streamdock.core.PresetMatcher
import at.streamdock.core.Quality
import at.streamdock.app.net.Url
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject

data class PlaylistConfig(
    val id: String,
    val name: String,
    val type: Type,
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val m3uUrl: String = "",
    /** Kommt aus dem StreamDock-Konto (Sync-Server). */
    val synced: Boolean = false,
    /** Vom Admin zugewiesen – auf dem Gerät nur aktivierbar, nicht änderbar. */
    val managed: Boolean = false,
    /** Abo gültig bis (Unix-Sekunden), null = unbekannt. Vom Sync-Server bzw. selbst eingetragen (siehe [Abo]). */
    val expiresAt: Long? = null,
) {
    enum class Type { XTREAM, M3U }

    /** Gleicher Zugang (Adresse + Benutzer bzw. M3U-Adresse) – unabhängig von Name und ID. */
    fun sameAccess(o: PlaylistConfig): Boolean {
        fun norm(u: String) = u.trim().trimEnd('/').removePrefix("https://").removePrefix("http://").lowercase()
        return type == o.type && when (type) {
            Type.XTREAM -> norm(server) == norm(o.server) && username.trim() == o.username.trim()
            Type.M3U -> norm(m3uUrl) == norm(o.m3uUrl)
        }
    }

    val subtitle: String
        get() = if (m3uUrl == Demo.URL) "Demo · freie Teststreams" else if (type == Type.XTREAM) "Xtream · " + server.removePrefix("http://").removePrefix("https://")
        else "M3U · " + m3uUrl.removePrefix("http://").removePrefix("https://").take(48)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type.name)
        .put("server", server).put("username", username).put("password", password).put("m3uUrl", m3uUrl)
        .put("synced", synced).put("managed", managed)
        .also { o -> expiresAt?.let { o.put("expiresAt", it) } }

    /** Format des Sync-Servers. */
    fun toServerJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", if (type == Type.XTREAM) "xtream" else "m3u")
        .put("server", server).put("username", username).put("password", password).put("m3uUrl", m3uUrl)

    companion object {
        fun fromJson(o: JSONObject) = PlaylistConfig(
            id = o.getString("id"),
            name = o.optString("name"),
            type = runCatching { Type.valueOf(o.optString("type", "XTREAM")) }.getOrDefault(Type.XTREAM),
            server = o.optString("server"),
            username = o.optString("username"),
            password = o.optString("password"),
            m3uUrl = o.optString("m3uUrl"),
            synced = o.optBoolean("synced"),
            managed = o.optBoolean("managed"),
            expiresAt = o.optLong("expiresAt", 0L).takeIf { it > 0 },
        )

        fun fromServerJson(o: JSONObject) = PlaylistConfig(
            id = o.getString("id"),
            name = o.optString("name"),
            type = if (o.optString("type") == "m3u") Type.M3U else Type.XTREAM,
            server = o.optString("server"),
            username = o.optString("username"),
            password = o.optString("password"),
            m3uUrl = o.optString("m3uUrl"),
            synced = true,
            managed = o.optBoolean("managed"),
            expiresAt = o.optLong("expiresAt", 0L).takeIf { it > 0 },
        )

        /** Xtream-M3U-Links (get.php?username=…&password=…) werden automatisch zu Xtream-Zugängen. */
        fun fromM3uLink(id: String, name: String, url: String): PlaylistConfig {
            val u = Url.parse(url)
            if (u != null && u.path.endsWith("get.php")) {
                val user = u.queryParameter("username")
                val pass = u.queryParameter("password")
                if (!user.isNullOrBlank() && !pass.isNullOrBlank()) {
                    val port = if (u.effectivePort != u.defaultPort) ":${u.effectivePort}" else ""
                    return PlaylistConfig(id, name, Type.XTREAM, "${u.scheme}://${u.host}$port", user, pass)
                }
            }
            return PlaylistConfig(id, name, Type.M3U, m3uUrl = url.trim())
        }
    }
}

/** Anmeldung am eigenen StreamDock-Sync-Server. */
data class Account(
    val serverUrl: String,
    val token: String,
    val username: String,
    val displayName: String,
    val canAddSources: Boolean,
    /** E-Mail für die Abo-Erinnerung (verschickt der Server). */
    val email: String = "",
    /** Erinnerung vor Abo-Ablauf per Mail eingeschaltet. */
    val aboMail: Boolean = false,
    /** Bietet der Server Mail-Erinnerungen an? */
    val aboMailAvailable: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("serverUrl", serverUrl).put("token", token).put("username", username)
        .put("displayName", displayName).put("canAddSources", canAddSources)
        .put("email", email).put("aboMail", aboMail).put("aboMailAvailable", aboMailAvailable)

    companion object {
        fun fromJson(o: JSONObject) = Account(
            o.getString("serverUrl"), o.getString("token"), o.optString("username"),
            o.optString("displayName"), o.optBoolean("canAddSources", true),
            o.optString("email"), o.optBoolean("aboMail", false), o.optBoolean("aboMailAvailable", false),
        )
    }
}

/** Schlüssel/Wert-Speicher: auf Android SharedPreferences, am Desktop eine JSON-Datei. */
interface KeyValueStore {
    fun getString(key: String, def: String?): String?
    fun putString(key: String, value: String?)
    fun getStringSet(key: String): Set<String>?
    fun putStringSet(key: String, value: Set<String>)
    fun getInt(key: String, def: Int): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, def: Long): Long
    fun putLong(key: String, value: Long)
    fun getBoolean(key: String, def: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun clear()
}

class Settings(private val p: KeyValueStore, val deviceName: String) {

    var playlists: List<PlaylistConfig>
        get() = runCatching {
            val a = JSONArray(p.getString("playlists", "[]") ?: "[]")
            (0 until a.length()).map { PlaylistConfig.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        set(v) {
            val a = JSONArray()
            v.forEach { a.put(it.toJson()) }
            p.putString("playlists", a.toString())
        }

    /** Welche Anbieter sind auf DIESEM Gerät aktiv (mehrere möglich). */
    var activeIds: Set<String>
        get() {
            val set = p.getStringSet("activeIds")
            if (set != null) return HashSet(set)
            // Übernahme aus Version 0.1 (nur ein aktiver Anbieter)
            return p.getString("active", null)?.let { setOf(it) } ?: emptySet()
        }
        set(v) = p.putStringSet("activeIds", HashSet(v))

    var account: Account?
        get() = p.getString("account", null)?.let { runCatching { Account.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = p.putString("account", v?.toJson()?.toString())

    /** Zuletzt mit dem Server abgeglichene Favoriten-Version und ob seither lokal geändert wurde. */
    var favoritesVersion: Int
        get() = p.getInt("favVersion", 0)
        set(v) = p.putInt("favVersion", v)
    var favoritesDirty: Boolean
        get() = p.getBoolean("favDirty", false)
        set(v) = p.putBoolean("favDirty", v)

    var lastServerUrl: String
        get() = p.getString("lastServerUrl", "") ?: ""
        set(v) = p.putString("lastServerUrl", v)

    var preferredQuality: Quality
        get() = runCatching { Quality.valueOf(p.getString("quality", "FHD")!!) }.getOrDefault(Quality.FHD)
        set(v) = p.putString("quality", v.name)

    var hideAdult: Boolean
        get() = p.getBoolean("hideAdult", true)
        set(v) = p.putBoolean("hideAdult", v)

    /** Erwachsenen-Inhalte auf diesem Gerät mit PIN freigeschaltet bis (ms seit 1970); 0 = gesperrt. Wird nicht abgeglichen. */
    var adultUntil: Long
        get() = p.getLong("adultUntil", 0L)
        set(v) = p.putLong("adultUntil", v)

    var autoPreset: Boolean
        get() = p.getBoolean("autoPreset", false)
        set(v) = p.putBoolean("autoPreset", v)

    var liveFormat: String
        get() = p.getString("liveFormat", "ts") ?: "ts"
        set(v) = p.putString("liveFormat", v)

    /** Senderlisten vom Anbieter neu laden: standardmäßig einmal am Tag (oder per Hand). */
    var refreshHours: Int
        get() = p.getInt("refreshHours", 24)
        set(v) = p.putInt("refreshHours", v)

    /** Welche Inhalte auf diesem Gerät geladen werden (weniger = schnellerer Start, weniger Speicher). */
    var loadLive: Boolean
        get() = p.getBoolean("loadLive", true)
        set(v) = p.putBoolean("loadLive", v)
    var loadMovies: Boolean
        get() = p.getBoolean("loadMovies", true)
        set(v) = p.putBoolean("loadMovies", v)
    var loadSeries: Boolean
        get() = p.getBoolean("loadSeries", true)
        set(v) = p.putBoolean("loadSeries", v)

    /** Sprachfilter für Filme/Serien (leer = alle). */
    var languages: Set<String>
        get() = HashSet(p.getStringSet("languages") ?: emptySet())
        set(v) = p.putStringSet("languages", HashSet(v))
    /** Sprachfilter für Live-TV (leer = alle), erkannt an Präfix/Kategorie wie „DE:“, „|AT|“. */
    var liveLanguages: Set<String>
        get() = HashSet(p.getStringSet("liveLanguages") ?: emptySet())
        set(v) = p.putStringSet("liveLanguages", HashSet(v))
    var liveUnknownLanguage: Boolean
        get() = p.getBoolean("liveUnknownLanguage", true)
        set(v) = p.putBoolean("liveUnknownLanguage", v)

    /** Einstellungs-Abgleich: dieses Gerät ist dabei (lokal bestätigt), Stand und ungesendete Änderungen. */
    var settingsJoined: Boolean
        get() = p.getBoolean("settingsJoined", false)
        set(v) = p.putBoolean("settingsJoined", v)
    var settingsVersion: Int
        get() = p.getInt("settingsVersion", 0)
        set(v) = p.putInt("settingsVersion", v)
    var settingsDirty: Boolean
        get() = p.getBoolean("settingsDirty", false)
        set(v) = p.putBoolean("settingsDirty", v)

    /**
     * Was über Geräte hinweg gleich sein darf. Gerätebezogenes (aktive Anbieter, User-Agent, Konto)
     * bleibt immer lokal.
     */
    fun syncedJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("loadLive", loadLive).put("loadMovies", loadMovies).put("loadSeries", loadSeries)
        .put("languages", JSONArray(languages.sorted())).put("unknownLanguage", unknownLanguage)
        .put("liveLanguages", JSONArray(liveLanguages.sorted())).put("liveUnknownLanguage", liveUnknownLanguage)
        .put("quality", preferredQuality.name).put("hideAdult", hideAdult).put("autoPreset", autoPreset)
        .put("liveFormat", liveFormat).put("refreshHours", refreshHours)

    /** Übernimmt Werte vom Server; unbekannte/fehlende Felder bleiben, wie sie sind. */
    fun applySynced(o: JSONObject) {
        fun strings(k: String): Set<String>? = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
        if (o.has("loadLive")) loadLive = o.optBoolean("loadLive", loadLive)
        if (o.has("loadMovies")) loadMovies = o.optBoolean("loadMovies", loadMovies)
        if (o.has("loadSeries")) loadSeries = o.optBoolean("loadSeries", loadSeries)
        strings("languages")?.let { languages = it }
        if (o.has("unknownLanguage")) unknownLanguage = o.optBoolean("unknownLanguage", unknownLanguage)
        strings("liveLanguages")?.let { liveLanguages = it }
        if (o.has("liveUnknownLanguage")) liveUnknownLanguage = o.optBoolean("liveUnknownLanguage", liveUnknownLanguage)
        runCatching { Quality.valueOf(o.optString("quality")) }.getOrNull()?.let { preferredQuality = it }
        if (o.has("hideAdult")) hideAdult = o.optBoolean("hideAdult", hideAdult)
        if (o.has("autoPreset")) autoPreset = o.optBoolean("autoPreset", autoPreset)
        o.optString("liveFormat").takeIf { it == "ts" || it == "m3u8" }?.let { liveFormat = it }
        o.optInt("refreshHours", 0).takeIf { it in 1..168 }?.let { refreshHours = it }
    }

    /** Filme/Serien ohne erkennbare Sprache trotzdem zeigen. */
    var unknownLanguage: Boolean
        get() = p.getBoolean("unknownLanguage", true)
        set(v) = p.putBoolean("unknownLanguage", v)

    /** Tag (Unix-Tage) des letzten Abo-Hinweises – höchstens einmal am Tag. */
    var aboNoticeDay: Long
        get() = p.getLong("aboNoticeDay", 0L)
        set(v) = p.putLong("aboNoticeDay", v)

    /** Letzter Abgleich mit dem Sync-Server (Anbieterliste); Favoriten werden sofort übertragen. */
    var lastSyncAt: Long
        get() = p.getLong("lastSyncAt", 0L)
        set(v) = p.putLong("lastSyncAt", v)

    /** Stand des zuletzt geholten Programms (Server-Zeit, Sekunden). */
    var epgGeneratedAt: Long
        get() = p.getLong("epgGeneratedAt", 0L)
        set(v) = p.putLong("epgGeneratedAt", v)

    /** Diese Version nicht mehr anbieten ("Überspringen"). */
    var skippedUpdate: Int
        get() = p.getInt("skippedUpdate", 0)
        set(v) = p.putInt("skippedUpdate", v)

    var userAgent: String
        get() = p.getString("userAgent", "") ?: ""
        set(v) = p.putString("userAgent", v)

    var dismissedPresets: Set<String>
        get() = HashSet(p.getStringSet("dismissedPresets") ?: emptySet())
        set(v) = p.putStringSet("dismissedPresets", HashSet(v))

    fun lastRefresh(playlistId: String): Long = p.getLong("lastRefresh_$playlistId", 0L)
    fun setLastRefresh(playlistId: String, time: Long) = p.putLong("lastRefresh_$playlistId", time)
    /** Schon vorher wieder laden, weil etwas fehlt (0 = nein). */
    fun retryAt(playlistId: String): Long = p.getLong("retryAt_$playlistId", 0L)
    fun setRetryAt(playlistId: String, time: Long) = p.putLong("retryAt_$playlistId", time)

    /** Gespeicherte Sendungen: Form der Adresse, die bei diesem Anbieter ging, und um wie viel seine Uhr vorgeht (Sekunden, null = unbekannt). */
    fun archiveForm(playlistId: String): Int = p.getInt("archiveForm_$playlistId", 0)
    fun setArchiveForm(playlistId: String, form: Int) = p.putInt("archiveForm_$playlistId", form)
    fun archiveShift(playlistId: String): Int? = p.getInt("archiveShift_$playlistId", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
    fun setArchiveShift(playlistId: String, seconds: Int) = p.putInt("archiveShift_$playlistId", seconds)

    /** Wann der Anbieter zuletzt überhaupt Sender, Filme bzw. Serien geliefert hat (siehe [Repository]). */
    fun lastFilled(playlistId: String, kind: MediaKind): Long = p.getLong("lastFilled_${playlistId}_$kind", 0L)
    fun setLastFilled(playlistId: String, kind: MediaKind, time: Long) = p.putLong("lastFilled_${playlistId}_$kind", time)

    val qualityOrder: List<Quality>
        get() = when (preferredQuality) {
            Quality.UHD -> listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.UNKNOWN, Quality.SD)
            Quality.HD -> listOf(Quality.HD, Quality.FHD, Quality.UNKNOWN, Quality.UHD, Quality.SD)
            Quality.SD -> listOf(Quality.SD, Quality.HD, Quality.UNKNOWN, Quality.FHD, Quality.UHD)
            else -> PresetMatcher.DEFAULT_QUALITY_ORDER
        }

    /** Alles auf diesem Gerät löschen (Abmelden + Werkszustand). */
    fun clearAll() = p.clear()
}
