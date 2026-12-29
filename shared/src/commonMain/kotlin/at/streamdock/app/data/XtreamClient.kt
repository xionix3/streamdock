package at.streamdock.app.data

import at.streamdock.app.net.HttpClient
import at.streamdock.app.net.Url
import at.streamdock.app.sys.utf8Chars
import at.streamdock.core.Channel
import at.streamdock.core.Interner
import at.streamdock.core.MediaKind
import at.streamdock.json.JSONException
import at.streamdock.json.JsonReader
import at.streamdock.json.JsonToken
import okio.ByteString.Companion.decodeBase64
import okio.IOException

/**
 * Xtream-Codes-API (player_api.php) – dieselbe Schnittstelle, die auch die Original-App nutzt.
 * Antworten werden gestreamt gelesen (JsonReader), damit auch 100.000 Filme
 * auf schwachen TV-Boxen nicht den Speicher sprengen.
 */
class XtreamClient(private val http: HttpClient, private val cfg: PlaylistConfig) {
    /**
     * Beim Aktualisieren: unveränderte Einträge durch die schon geladenen ersetzen, sobald sie gelesen sind. Sonst lägen
     * alle Einträge zweimal im Speicher (alte Liste + frisch gelesene) – auf TV-Sticks mit 384 MB fast an der Grenze.
     */
    var reuse: (Channel) -> Channel = { it }

    val base: String = normalizeBase(cfg.server)

    /** [shift]: So viele Sekunden geht die Uhr des Anbieters gegenüber der Weltzeit vor (seine Zeitzone), null = sagt er nicht. */
    data class Account(val status: String?, val expires: Long?, val maxConnections: String?, val shift: Int? = null)
    data class Episode(val id: String, val season: Int, val number: Int, val title: String, val extension: String)
    data class EpgEntry(val title: String, val start: Long, val end: Long, val desc: String = "")

    fun authenticate(): Account = get(api(null)) { r ->
        if (r.peek() != JsonToken.BEGIN_OBJECT) {
            r.skipValue()
            throw IOException("Unerwartete Antwort – Server-Adresse prüfen")
        }
        var auth: String? = null
        var acc = Account(null, null, null)
        var shift: Int? = null
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            if (name == "user_info" && r.peek() == JsonToken.BEGIN_OBJECT) {
                val m = r.readObject(setOf("auth", "status", "exp_date", "max_connections"))
                auth = m["auth"]
                acc = Account(m["status"], Abo.fromProvider(m["exp_date"]), m["max_connections"])
            } else if (name == "server_info" && r.peek() == JsonToken.BEGIN_OBJECT) {
                val m = r.readObject(setOf("time_now", "timestamp_now"))
                shift = Archive.shift(m["time_now"], m["timestamp_now"]?.toLongOrNull() ?: 0L)
            } else r.skipValue()
        }
        r.endObject()
        acc = acc.copy(shift = shift)
        // Üblich ist 1, manche Panels schreiben true oder lassen es weg und nennen nur den Zustand des Zugangs
        val ok = auth == "1" || auth.equals("true", ignoreCase = true) || auth == null && !acc.status.isNullOrBlank()
        if (!ok) throw IOException("Anmeldung fehlgeschlagen – Benutzername/Passwort prüfen")
        acc
    }

    /** category_id -> category_name */
    fun categories(action: String): Map<String, String> = get(api(action)) { r ->
        val out = LinkedHashMap<String, String>()
        r.forEachObject(setOf("category_id", "category_name")) { m ->
            val id = m["category_id"] ?: return@forEachObject
            out[id] = m["category_name"] ?: id
        }
        out
    }

    fun liveStreams(cats: Map<String, String>): List<Channel> = get(api("get_live_streams")) { r ->
        val out = ArrayList<Channel>()
        val list = r.peek() == JsonToken.BEGIN_ARRAY
        val strings = Interner()
        r.forEachObject(setOf("num", "name", "stream_id", "stream_icon", "epg_channel_id", "category_id", "tv_archive", "tv_archive_duration")) { m ->
            val id = m["stream_id"] ?: return@forEachObject
            val cat = strings.ofOrNull(m["category_id"])
            out += reuse(Channel(
                streamId = id, name = nameOf(m), kind = MediaKind.LIVE, source = cfg.id,
                categoryId = cat, categoryName = cat?.let { cats[it] },
                epgId = m["epg_channel_id"]?.takeIf { it.isNotBlank() },
                logo = m["stream_icon"]?.takeIf { it.isNotBlank() },
                number = m["num"]?.toIntOrNull(),
                archive = archiveDays(m["tv_archive"], m["tv_archive_duration"]),
            ))
        }
        if (out.isEmpty() && !list) throw IOException(NONSENSE)
        out
    }

    fun vodStreams(cats: Map<String, String>): List<Channel> = get(api("get_vod_streams")) { r ->
        val out = ArrayList<Channel>()
        val list = r.peek() == JsonToken.BEGIN_ARRAY
        val strings = Interner()
        r.forEachObject(setOf("name", "stream_id", "stream_icon", "category_id", "container_extension")) { m ->
            val id = m["stream_id"] ?: return@forEachObject
            val cat = strings.ofOrNull(m["category_id"])
            out += reuse(Channel(
                streamId = id, name = nameOf(m), kind = MediaKind.MOVIE, source = cfg.id,
                categoryId = cat, categoryName = cat?.let { cats[it] },
                logo = m["stream_icon"]?.takeIf { it.isNotBlank() },
                extension = strings.ofOrNull(m["container_extension"]?.takeIf { it.isNotBlank() }),
            ))
        }
        if (out.isEmpty() && !list) throw IOException(NONSENSE)
        out
    }

    fun series(cats: Map<String, String>): List<Channel> = get(api("get_series")) { r ->
        val out = ArrayList<Channel>()
        val list = r.peek() == JsonToken.BEGIN_ARRAY
        val strings = Interner()
        r.forEachObject(setOf("name", "series_id", "cover", "category_id")) { m ->
            val id = m["series_id"] ?: return@forEachObject
            val cat = strings.ofOrNull(m["category_id"])
            out += reuse(Channel(
                streamId = id, name = nameOf(m), kind = MediaKind.SERIES, source = cfg.id,
                categoryId = cat, categoryName = cat?.let { cats[it] },
                logo = m["cover"]?.takeIf { it.isNotBlank() },
            ))
        }
        if (out.isEmpty() && !list) throw IOException(NONSENSE)
        out
    }

    /** Handlung, Jahr, Dauer … zu einem Film. */
    fun filmInfo(id: String): MediaInfo = get(api("get_vod_info", "vod_id" to id)) { r ->
        var info = MediaInfo.NONE
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return@get info }
        r.beginObject()
        while (r.hasNext()) {
            if (r.nextName() == "info" && r.peek() == JsonToken.BEGIN_OBJECT) info = MediaInfo.from(r.readObject(MediaInfo.KEYS)) else r.skipValue()
        }
        r.endObject()
        info
    }

    /** [info]: Handlung, Jahr … der Serie, falls der Anbieter sie mitschickt. */
    fun seriesEpisodes(seriesId: String, info: (MediaInfo) -> Unit = {}): List<Episode> = get(api("get_series_info", "series_id" to seriesId)) { r ->
        val out = ArrayList<Episode>()
        val keys = setOf("id", "episode_num", "title", "container_extension", "season")
        fun add(m: Map<String, String?>, seasonHint: Int) {
            val id = m["id"] ?: return
            out += Episode(
                id = id,
                season = m["season"]?.toIntOrNull() ?: seasonHint,
                number = m["episode_num"]?.toIntOrNull() ?: 0,
                title = m["title"]?.takeIf { it.isNotBlank() } ?: "Episode",
                extension = m["container_extension"]?.takeIf { it.isNotBlank() } ?: "mp4",
            )
        }
        fun readList(season: Int) {
            if (r.peek() != JsonToken.BEGIN_ARRAY) { r.skipValue(); return }
            r.beginArray()
            while (r.hasNext()) {
                if (r.peek() == JsonToken.BEGIN_OBJECT) add(r.readObject(keys), season) else r.skipValue()
            }
            r.endArray()
        }
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return@get out }
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            if (name == "info" && r.peek() == JsonToken.BEGIN_OBJECT) { info(MediaInfo.from(r.readObject(MediaInfo.KEYS))); continue }
            if (name != "episodes") { r.skipValue(); continue }
            when (r.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    r.beginObject()
                    while (r.hasNext()) readList(r.nextName().toIntOrNull() ?: 0)
                    r.endObject()
                }
                JsonToken.BEGIN_ARRAY -> {
                    r.beginArray()
                    var season = 1
                    while (r.hasNext()) {
                        when (r.peek()) {
                            JsonToken.BEGIN_ARRAY -> { readList(season); season++ }
                            JsonToken.BEGIN_OBJECT -> add(r.readObject(keys), 0)
                            else -> r.skipValue()
                        }
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    fun shortEpg(streamId: String, limit: Int = 3): List<EpgEntry> = get(api("get_short_epg", "stream_id" to streamId, "limit" to limit.toString())) { r ->
        val out = ArrayList<EpgEntry>()
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return@get out }
        r.beginObject()
        while (r.hasNext()) {
            if (r.nextName() != "epg_listings") { r.skipValue(); continue }
            r.forEachObject(setOf("title", "start_timestamp", "stop_timestamp")) { m ->
                out += EpgEntry(text(m["title"]), m["start_timestamp"]?.toLongOrNull() ?: 0, m["stop_timestamp"]?.toLongOrNull() ?: 0)
            }
        }
        r.endObject()
        // Zweimal eingelesenes Programm: Gleiche Einträge brächten die Programmliste zum Absturz (gleicher Schlüssel)
        out.sortedBy { it.start }.distinctBy { it.start to it.title }
    }

    /** Manche Panels schicken Texte unverschlüsselt: „News“ ist zufällig auch gültiges Base64 und ergäbe Zeichensalat. */
    private fun text(raw: String?): String =
        (raw.orEmpty().decodeBase64()?.utf8()?.takeIf { t -> t.none { it == '\uFFFD' || it < ' ' && !it.isWhitespace() } } ?: raw.orEmpty()).trim()

    /**
     * Sendungen eines Senders, die der Anbieter gespeichert hat – samt der laufenden. Er liefert sein ganzes Programm, auch das
     * künftige; was es wirklich gibt, sagt „has_archive“ (steht das nirgends, gelten alle).
     */
    fun pastShows(streamId: String, days: Int, now: Long): List<PastShow> = get(api("get_simple_data_table", "stream_id" to streamId)) { r ->
        val out = ArrayList<Pair<PastShow, Boolean>>()
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return@get emptyList() }
        r.beginObject()
        while (r.hasNext()) {
            if (r.nextName() != "epg_listings") { r.skipValue(); continue }
            r.forEachObject(setOf("title", "description", "start", "end", "start_timestamp", "stop_timestamp", "has_archive")) { m ->
                val start = m["start_timestamp"]?.toLongOrNull() ?: return@forEachObject
                val end = m["stop_timestamp"]?.toLongOrNull() ?: return@forEachObject
                if (start !in now - days * 86_400L until now) return@forEachObject
                out += PastShow(text(m["title"]).take(300), start, end, text(m["description"]).take(3_000), Archive.shift(m["start"], start)) to
                    (m["has_archive"] == "1" || end > now)
            }
        }
        r.endObject()
        val known = out.any { (show, has) -> has && show.end <= now }
        Archive.usable(out.filter { (_, has) -> has || !known }.map { it.first }, days, now)
    }

    /** Gespeicherte Sendung ab [from] (Unix-Sekunden): als HLS, als MPEG-TS und über die ältere Adresse derselben Panels. */
    fun archiveUrls(id: String, from: Long, minutes: Int, shift: Int): List<String> {
        val at = Archive.stamp(from, shift)
        val stem = "$base/timeshift/${cfg.username}/${cfg.password}/$minutes/$at/$id"
        return listOf("$stem.m3u8", "$stem.ts", Url.withQuery("$base/streaming/timeshift.php",
            listOf("username" to cfg.username, "password" to cfg.password, "stream" to id, "start" to at, "duration" to minutes.toString())))
    }

    fun liveUrl(id: String, format: String) = "$base/live/${cfg.username}/${cfg.password}/$id.$format"
    fun movieUrl(id: String, ext: String) = "$base/movie/${cfg.username}/${cfg.password}/$id.$ext"
    fun episodeUrl(id: String, ext: String) = "$base/series/${cfg.username}/${cfg.password}/$id.$ext"

    private fun api(action: String?, vararg extra: Pair<String, String>): String {
        val params = ArrayList<Pair<String, String>>()
        params += "username" to cfg.username
        params += "password" to cfg.password
        if (action != null) params += "action" to action
        params += extra
        return Url.withQuery("$base/player_api.php", params)
    }

    private fun <T> get(url: String, block: (JsonReader) -> T): T {
        return http.execute("GET", url).use { resp ->
            if (!resp.isSuccessful) throw IOException(refusal(resp.code))
            try {
                JsonReader(utf8Chars(resp.body)).use { r -> block(r) }
            } catch (e: JSONException) {
                throw IOException("$NONSENSE (${e.message})")        // Hinweisseite, abgebrochene Übertragung … – kein Fehler der App
            }
        }
    }

    companion object {
        private const val NONSENSE = "Unerwartete Antwort vom Anbieter – bitte später nochmal versuchen"

        /** So viele Tage zurück sind Sendungen gespeichert; fehlt die Zahl, sind drei Tage üblich. */
        internal fun archiveDays(on: String?, days: String?): Int =
            if (on != "1" && !on.equals("true", ignoreCase = true)) 0
            else days?.trim()?.takeWhile { it in '0'..'9' }?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(31) ?: 3

        /** Was eine Fehlernummer des Anbieters für den Benutzer heißt. */
        fun refusal(code: Int): String = when (code) {
            401, 403 -> "Der Anbieter lehnt den Zugang ab (HTTP $code) – Zugangsdaten und Abo prüfen"
            404 -> "Dort antwortet kein Anbieter (HTTP 404) – Server-Adresse prüfen"
            429 -> "Zu viele Anfragen beim Anbieter (HTTP 429) – in ein paar Minuten nochmal versuchen"
            in 500..599 -> "Der Anbieter ist gerade gestört (HTTP $code) – später nochmal versuchen"
            else -> "Der Anbieter antwortet mit HTTP $code"
        }

        /** "server.tv:8080/" -> "http://server.tv:8080" (ohne player_api.php / get.php). */
        fun normalizeBase(raw: String): String {
            var s = raw.trim()
            if (s.isEmpty()) return s
            if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            s = s.substringBefore('?').trimEnd('/')
            for (suffix in listOf("/player_api.php", "/get.php", "/xmltv.php", "/c")) {
                if (s.endsWith(suffix, true)) s = s.dropLast(suffix.length)
            }
            return s.trimEnd('/')
        }
    }
}

private fun JsonReader.str(): String? = when (peek()) {
    JsonToken.NULL -> { nextNull(); null }
    JsonToken.STRING, JsonToken.NUMBER -> nextString()
    JsonToken.BOOLEAN -> nextBoolean().toString()
    else -> { skipValue(); null }
}

private fun JsonReader.readObject(keys: Set<String>): Map<String, String?> {
    val m = HashMap<String, String?>(keys.size * 2)
    beginObject()
    while (hasNext()) {
        val n = nextName()
        if (n in keys) m[n] = str() else skipValue()
    }
    endObject()
    return m
}

/** Name eines Eintrags; Überlanges (kaputte Daten) gekürzt, sonst dauerte das Aufbereiten der Namen Sekunden. */
private fun nameOf(m: Map<String, String?>): String = m["name"].orEmpty().trim().take(300)

/** Liest ein Array von Objekten – oder ein Objekt {"0":{…},"1":{…}}, wie es manche Panels liefern. */
private fun JsonReader.forEachObject(keys: Set<String>, f: (Map<String, String?>) -> Unit) {
    when (peek()) {
        JsonToken.BEGIN_ARRAY -> {
            beginArray()
            while (hasNext()) if (peek() == JsonToken.BEGIN_OBJECT) f(readObject(keys)) else skipValue()
            endArray()
        }
        JsonToken.BEGIN_OBJECT -> {
            beginObject()
            while (hasNext()) {
                nextName()
                if (peek() == JsonToken.BEGIN_OBJECT) f(readObject(keys)) else skipValue()
            }
            endObject()
        }
        else -> skipValue()
    }
}
