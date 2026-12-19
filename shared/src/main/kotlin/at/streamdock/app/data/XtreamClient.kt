package at.streamdock.app.data

import at.streamdock.core.Channel
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import at.streamdock.core.MediaKind
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import java.io.IOException

/**
 * Xtream-Codes-API (player_api.php) – dieselbe Schnittstelle, die auch die Original-App nutzt.
 * Antworten werden gestreamt gelesen (JsonReader), damit auch 100.000 Filme
 * auf schwachen TV-Boxen nicht den Speicher sprengen.
 */
class XtreamClient(private val http: OkHttpClient, private val cfg: PlaylistConfig) {

    val base: String = normalizeBase(cfg.server)

    data class Account(val status: String?, val expires: Long?, val maxConnections: String?)
    data class Episode(val id: String, val season: Int, val number: Int, val title: String, val extension: String)
    data class EpgEntry(val title: String, val start: Long, val end: Long, val desc: String = "")

    fun authenticate(): Account = get(api(null)) { r ->
        if (r.peek() != JsonToken.BEGIN_OBJECT) {
            r.skipValue()
            throw IOException("Unerwartete Antwort – Server-Adresse prüfen")
        }
        var auth: String? = null
        var acc = Account(null, null, null)
        r.beginObject()
        while (r.hasNext()) {
            if (r.nextName() == "user_info" && r.peek() == JsonToken.BEGIN_OBJECT) {
                val m = r.readObject(setOf("auth", "status", "exp_date", "max_connections"))
                auth = m["auth"]
                acc = Account(m["status"], m["exp_date"]?.toLongOrNull(), m["max_connections"])
            } else r.skipValue()
        }
        r.endObject()
        if (auth != "1") throw IOException("Anmeldung fehlgeschlagen – Benutzername/Passwort prüfen")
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
        r.forEachObject(setOf("num", "name", "stream_id", "stream_icon", "epg_channel_id", "category_id")) { m ->
            val id = m["stream_id"] ?: return@forEachObject
            val cat = m["category_id"]
            out += Channel(
                streamId = id, name = m["name"].orEmpty().trim(), kind = MediaKind.LIVE,
                categoryId = cat, categoryName = cat?.let { cats[it] },
                epgId = m["epg_channel_id"]?.takeIf { it.isNotBlank() },
                logo = m["stream_icon"]?.takeIf { it.isNotBlank() },
                number = m["num"]?.toIntOrNull(),
            )
        }
        out
    }

    fun vodStreams(cats: Map<String, String>): List<Channel> = get(api("get_vod_streams")) { r ->
        val out = ArrayList<Channel>()
        r.forEachObject(setOf("name", "stream_id", "stream_icon", "category_id", "container_extension")) { m ->
            val id = m["stream_id"] ?: return@forEachObject
            val cat = m["category_id"]
            out += Channel(
                streamId = id, name = m["name"].orEmpty().trim(), kind = MediaKind.MOVIE,
                categoryId = cat, categoryName = cat?.let { cats[it] },
                logo = m["stream_icon"]?.takeIf { it.isNotBlank() },
                extension = m["container_extension"]?.takeIf { it.isNotBlank() },
            )
        }
        out
    }

    fun series(cats: Map<String, String>): List<Channel> = get(api("get_series")) { r ->
        val out = ArrayList<Channel>()
        r.forEachObject(setOf("name", "series_id", "cover", "category_id")) { m ->
            val id = m["series_id"] ?: return@forEachObject
            val cat = m["category_id"]
            out += Channel(
                streamId = id, name = m["name"].orEmpty().trim(), kind = MediaKind.SERIES,
                categoryId = cat, categoryName = cat?.let { cats[it] },
                logo = m["cover"]?.takeIf { it.isNotBlank() },
            )
        }
        out
    }

    fun seriesEpisodes(seriesId: String): List<Episode> = get(api("get_series_info", "series_id" to seriesId)) { r ->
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
            if (r.nextName() != "episodes") { r.skipValue(); continue }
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
                val raw = m["title"].orEmpty()
                val title = raw.decodeBase64()?.utf8() ?: raw
                out += EpgEntry(title.trim(), m["start_timestamp"]?.toLongOrNull() ?: 0, m["stop_timestamp"]?.toLongOrNull() ?: 0)
            }
        }
        r.endObject()
        out.sortedBy { it.start }
    }

    fun liveUrl(id: String, format: String) = "$base/live/${cfg.username}/${cfg.password}/$id.$format"
    fun movieUrl(id: String, ext: String) = "$base/movie/${cfg.username}/${cfg.password}/$id.$ext"
    fun episodeUrl(id: String, ext: String) = "$base/series/${cfg.username}/${cfg.password}/$id.$ext"

    private fun api(action: String?, vararg extra: Pair<String, String>): HttpUrl {
        val b = "$base/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", cfg.username)
            .addQueryParameter("password", cfg.password)
        if (action != null) b.addQueryParameter("action", action)
        extra.forEach { b.addQueryParameter(it.first, it.second) }
        return b.build()
    }

    private fun <T> get(url: HttpUrl, block: (JsonReader) -> T): T {
        val req = Request.Builder().url(url).build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Server antwortet mit HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Leere Antwort vom Server")
            JsonReader(body.charStream()).use { r ->
                r.isLenient = true
                block(r)
            }
        }
    }

    companion object {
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
