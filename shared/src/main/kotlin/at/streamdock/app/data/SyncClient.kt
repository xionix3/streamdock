package at.streamdock.app.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Spricht mit dem eigenen StreamDock-Sync-Server (siehe server/). */
class SyncClient(http: OkHttpClient, serverUrl: String, private val token: String?, private val device: String) {

    /** Kann sich ändern, wenn der Server auf HTTPS weiterleitet (z. B. Nginx Proxy Manager mit "Force SSL"). */
    var base: String = normalize(serverUrl)
        private set

    // Weiterleitungen selbst behandeln: OkHttp würde aus POST sonst ein GET machen (-> "Method Not Allowed")
    private val http: OkHttpClient = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** HTTP-Header dürfen nur ASCII enthalten (Gerätenamen wie "Windows 11 – PC" oder "Öffi-Tablet" nicht). */
    private val deviceHeader: String = java.text.Normalizer.normalize(device, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .map { if (it.code in 0x20..0x7e) it else '-' }.joinToString("").trim().ifEmpty { "Geraet" }.take(60)

    class HttpError(val code: Int, message: String) : IOException(message)

    data class Login(val account: Account)
    data class Me(
        val sources: List<PlaylistConfig>, val canAddSources: Boolean, val displayName: String, val favoritesVersion: Int,
        val device: Device? = null, val devices: List<Device> = emptyList(), val settingsVersion: Int = 0,
    )

    /** Ein angemeldetes Gerät des Kontos. [settingsSync] null = noch nicht entschieden. */
    data class Device(val id: String, val name: String, val lastSeen: Long, val settingsSync: Boolean?, val current: Boolean)
    data class Data(val version: Int, val data: JSONObject?)
    sealed class PutResult {
        data class Saved(val version: Int) : PutResult()
        data class Conflict(val remote: Data) : PutResult()
    }

    fun login(username: String, password: String): Login {
        val body = JSONObject().put("username", username).put("password", password).put("device", device)
        return loginResult(call("POST", "/api/v1/auth/login", body))
    }

    /** Einladung eines anderen Geräts desselben Kontos einlösen (Gerät hinzufügen per QR-Code). */
    fun redeem(code: String): Login =
        loginResult(call("POST", "/api/v1/auth/redeem", JSONObject().put("code", code).put("device", device)))

    private fun loginResult(o: JSONObject): Login {
        val u = o.getJSONObject("user")
        return Login(
            Account(
                serverUrl = base, token = o.getString("token"), username = u.optString("username"),
                displayName = u.optString("displayName", u.optString("username")), canAddSources = u.optBoolean("canAddSources", true),
            )
        )
    }

    /** Einladung (10 Min., einmal) für ein neues Gerät dieses Kontos. */
    fun createInvite(): String = call("POST", "/api/v1/pair/invite", JSONObject()).getString("code")

    /** Wartendes Gerät (Code vom Fernseher) für dieses Konto freigeben. -> Gerätename */
    fun approvePair(code: String): String =
        call("POST", "/api/v1/pair/approve", JSONObject().put("code", code)).optString("device").ifEmpty { "Gerät" }

    fun logout() { runCatching { call("POST", "/api/v1/auth/logout", JSONObject()) } }

    /** Eigenes Passwort ändern. [logoutOthers]: andere Geräte des Kontos abmelden. */
    fun changePassword(old: String, new: String, logoutOthers: Boolean) {
        call("POST", "/api/v1/me/password", JSONObject().put("old", old).put("new", new).put("logoutOthers", logoutOthers))
    }

    fun me(): Me {
        val o = call("GET", "/api/v1/me", null)
        val arr = o.optJSONArray("sources") ?: JSONArray()
        val sources = (0 until arr.length()).map { PlaylistConfig.fromServerJson(arr.getJSONObject(it)) }
        val u = o.getJSONObject("user")
        val favVersion = o.optJSONObject("data")?.optJSONObject("favorites")?.optInt("version") ?: 0
        val setVersion = o.optJSONObject("data")?.optJSONObject("settings")?.optInt("version") ?: 0
        fun dev(d: JSONObject) = Device(
            d.optString("id"), d.optString("name"), d.optLong("lastSeen"),
            if (d.isNull("settingsSync") || !d.has("settingsSync")) null else d.optBoolean("settingsSync"), d.optBoolean("current"),
        )
        val devs = o.optJSONArray("devices")?.let { a -> (0 until a.length()).map { dev(a.getJSONObject(it)) } }.orEmpty()
        return Me(sources, u.optBoolean("canAddSources", true), u.optString("displayName"), favVersion,
            o.optJSONObject("device")?.let { dev(it) }, devs, setVersion)
    }

    fun addSource(p: PlaylistConfig): PlaylistConfig =
        PlaylistConfig.fromServerJson(call("POST", "/api/v1/sources", p.toServerJson()))

    fun updateSource(p: PlaylistConfig): PlaylistConfig =
        PlaylistConfig.fromServerJson(call("PUT", "/api/v1/sources/${p.id}", p.toServerJson()))

    fun deleteSource(id: String) { call("DELETE", "/api/v1/sources/$id", null) }

    /** Beschreibung einer Sendung (nicht im kompakten Programm enthalten). */
    fun epgDetail(source: String, streamId: String, start: Long): String {
        val q = "s=" + java.net.URLEncoder.encode(source, "UTF-8") + "&i=" + java.net.URLEncoder.encode(streamId, "UTF-8") + "&start=$start"
        return call("GET", "/api/v1/epg/detail?$q", null).optString("desc")
    }

    data class EpgHit(val source: String, val streamId: String, val entry: XtreamClient.EpgEntry)

    /** Suche über das Programm am Server (Titel und Beschreibung). */
    fun epgSearch(query: String, limit: Int = 200): List<EpgHit> {
        val arr = callArray("/api/v1/epg/search?q=" + java.net.URLEncoder.encode(query, "UTF-8") + "&limit=$limit")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            EpgHit(o.optString("s"), o.optString("i"),
                XtreamClient.EpgEntry(o.optString("title"), o.optLong("start"), o.optLong("stop"), o.optString("desc")))
        }
    }

    private fun callArray(path: String): JSONArray {
        val b = Request.Builder().url(base + path).header("X-Device", deviceHeader)
        token?.let { b.header("Authorization", "Bearer $it") }
        http.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpError(resp.code, "Server-Fehler (HTTP ${resp.code})")
            return JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
        }
    }

    /** Stand des Programms am Server (Unix-Sekunden, 0 = noch keins). */
    fun epgGeneratedAt(): Long = call("GET", "/api/v1/epg/info", null).optLong("generatedAt")

    /** Programm (gzip-komprimiert übertragen) direkt in eine Datei schreiben – kann einige MB groß sein. */
    fun downloadEpg(dest: java.io.File, hours: Int = 36) {
        val b = Request.Builder().url("$base/api/v1/epg?hours=$hours").header("X-Device", deviceHeader)
        token?.let { b.header("Authorization", "Bearer $it") }
        val longHttp = http.newBuilder().readTimeout(180, java.util.concurrent.TimeUnit.SECONDS).build()
        longHttp.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpError(resp.code, "Programm nicht verfügbar (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("Leere Antwort")
            val tmp = java.io.File(dest.path + ".part")
            tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
            if (!tmp.renameTo(dest)) { dest.delete(); tmp.renameTo(dest) }
        }
    }

    /** Absturzbericht an den eigenen Server – in der Verwaltung unter "Fehlerberichte" sichtbar. */
    fun sendCrash(text: String, version: String) {
        call("POST", "/api/v1/crash", JSONObject().put("text", text).put("version", version))
    }

    fun getFavorites(): Data = getData("favorites")
    fun putFavorites(baseVersion: Int, data: JSONObject): PutResult = putData("favorites", baseVersion, data)

    fun getData(name: String): Data {
        val o = call("GET", "/api/v1/data/$name", null)
        return Data(o.optInt("version"), o.optJSONObject("data"))
    }

    fun putData(name: String, baseVersion: Int, data: JSONObject): PutResult = try {
        val o = call("PUT", "/api/v1/data/$name", JSONObject().put("baseVersion", baseVersion).put("data", data))
        PutResult.Saved(o.getInt("version"))
    } catch (e: Conflict409) {
        PutResult.Conflict(Data(e.body.optInt("version"), e.body.optJSONObject("data")))
    }

    data class UpdateInfo(val build: Int, val size: Long, val name: String, val notes: String, val available: Boolean = true)

    /** Neueste App-Version am eigenen Server (null = keine vorhanden); [UpdateInfo.available] = neuer als installiert. */
    fun updateInfo(platform: String, currentBuild: Int): UpdateInfo? {
        val o = call("GET", "/api/v1/update/$platform?build=$currentBuild", null)
        if (o.optInt("build") <= 0) return null
        return UpdateInfo(o.optInt("build"), o.optLong("size"), o.optString("name"), o.optString("notes"), o.optBoolean("available"))
    }

    /** Update-Datei laden (mit Fortschritt 0..1). */
    fun downloadUpdate(platform: String, dest: java.io.File, progress: (Float) -> Unit) {
        val b = Request.Builder().url("$base/api/v1/update/$platform/file").header("X-Device", deviceHeader)
        token?.let { b.header("Authorization", "Bearer $it") }
        val longHttp = http.newBuilder().readTimeout(300, java.util.concurrent.TimeUnit.SECONDS).build()
        longHttp.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpError(resp.code, "Update nicht verfügbar (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("Leere Antwort")
            val total = body.contentLength()
            dest.parentFile?.mkdirs()
            val tmp = java.io.File(dest.path + ".part")
            body.byteStream().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var last = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0 && done - last > total / 100) { last = done; progress(done.toFloat() / total) }
                    }
                }
            }
            dest.delete()
            if (!tmp.renameTo(dest)) throw IOException("Datei konnte nicht gespeichert werden")
        }
    }

    /** Gerät aus dem Konto entfernen (dort abgemeldet). */
    fun removeDevice(id: String) { call("DELETE", "/api/v1/devices/$id", null) }

    /** Gerät zum Einstellungs-Abgleich an-/abmelden (auch andere Geräte des Kontos). */
    fun setDeviceSync(id: String, on: Boolean) {
        call("PUT", "/api/v1/devices/$id", JSONObject().put("settingsSync", on))
    }

    private class Conflict409(val body: JSONObject) : IOException("Konflikt")

    private fun call(method: String, path: String, body: JSONObject?, redirects: Int = 0): JSONObject {
        val b = Request.Builder().url(base + path).header("X-Device", deviceHeader)
        token?.let { b.header("Authorization", "Bearer $it") }
        val rb = body?.toString()?.toRequestBody(JSON)
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            else -> b.method(method, rb ?: "{}".toRequestBody(JSON))
        }
        http.newCall(b.build()).execute().use { resp ->
            if (resp.code in 300..399 && redirects < 3) {
                val loc = resp.header("Location")
                if (loc != null && loc.startsWith("http", ignoreCase = true) && loc.contains(path)) {
                    // z. B. http://domain/api/... -> https://domain/api/...: neue Basis übernehmen und erneut senden
                    base = normalize(loc.substringBefore(path))
                    return call(method, path, body, redirects + 1)
                }
            }
            val text = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            if (resp.code == 409) throw Conflict409(json)
            if (!resp.isSuccessful) {
                val detail = json.opt("detail")
                val msg = if (detail is String) detail else when (resp.code) {
                    401 -> "Nicht (mehr) angemeldet"
                    404 -> "Kein StreamDock-Sync-Server unter dieser Adresse"
                    405 -> "Falsche Adresse – mit https:// statt http:// versuchen"
                    502, 503, 504 -> "Der Reverse-Proxy erreicht den Sync-Server nicht (HTTP ${resp.code}). " +
                        "Im Proxy muss das Schema \"http\" sein (Server läuft ohne HTTPS auf Port 8787)."
                    else -> "Server-Fehler (HTTP ${resp.code})"
                }
                throw HttpError(resp.code, msg)
            }
            return json
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun normalize(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return s
            if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            return s.removeSuffix("/admin").trimEnd('/')
        }
    }
}
