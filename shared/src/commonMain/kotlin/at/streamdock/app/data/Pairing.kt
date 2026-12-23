package at.streamdock.app.data

import at.streamdock.app.net.HttpClient
import at.streamdock.app.net.Url
import at.streamdock.json.JSONObject

/** Was das Handy an das neue Gerät schickt (siehe [PairServer]). */
sealed class PairPayload {
    abstract val server: String
    data class Invite(override val server: String, val code: String) : PairPayload()
    data class Credentials(override val server: String, val username: String, val password: String) : PairPayload()
}

/**
 * „Mit Handy anmelden“: Empfänger im Heimnetz, dessen Adresse das neue Gerät als QR-Code zeigt
 * (Android/Desktop; auf iPhone/iPad nicht nötig – dort wird gescannt).
 */
interface PairServer {
    /** -> Adresse für den QR-Code; Fehler, wenn das Gerät in keinem Heimnetz hängt. */
    fun start(): String
    fun stop()
}

/** null = auf dieser Plattform nicht verfügbar. [onPayload] gibt null (ok) oder eine Fehlermeldung zurück. */
expect fun createPairServer(deviceName: String, onPayload: (PairPayload) -> String?): PairServer?

object Pairing {
    const val PORT = 8790

    /** Handy-Seite: Daten an das Gerät schicken, das den QR-Code zeigt (Antwort an den [PairServer]). */
    fun send(http: HttpClient, url: String, body: JSONObject): String {
        val u = Url.parse(url) ?: throw IllegalArgumentException("Das ist kein StreamDock-QR-Code")
        val target = "${u.scheme}://${u.host}:${if (u.port > 0) u.port else PORT}/pair"
        val r = try {
            http.execute("POST", target, body = body.toString(), contentType = "application/json", readTimeoutSeconds = 45)
        } catch (e: okio.IOException) {
            // Häufigster Grund: Handy nicht im selben WLAN (mobile Daten, Gäste-WLAN, VPN) – statt „failed to connect …“
            throw IllegalStateException(
                "Keine Verbindung zum Gerät mit dem QR-Code. Handy und Gerät müssen im selben WLAN sein – " +
                    "nicht über mobile Daten, kein Gäste-WLAN, kein VPN am Handy. Sonst am Gerät „Manuell anmelden“.",
            )
        }
        r.use {
            val o = runCatching { JSONObject(r.text()) }.getOrElse { JSONObject() }
            if (!r.isSuccessful) throw IllegalStateException(o.optString("error").ifEmpty { "Gerät antwortet nicht (HTTP ${r.code})" })
            return o.optString("device").ifEmpty { "Gerät" }
        }
    }

    /** Abfrage-Teil eines Links (ohne Leerzeichen), sonst null. */
    private fun queryOf(text: String): String? {
        val t = text.trim()
        if (t.any { it.isWhitespace() } || '?' !in t) return null
        return t.substringAfter('?').substringBefore('#')
    }

    /** Schlüssel aus einem gescannten QR-Code bzw. Link (`…/pair?k=…`), sonst null. */
    fun keyOf(url: String): String? =
        runCatching { Url.parseQuery(queryOf(url) ?: "")["k"] }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Kopplungs-Code aus einem gescannten QR-Code von /tv (`<Server>/pair?c=…`) bzw. eingetippt, sonst null. */
    fun codeOf(text: String): String? {
        val t = text.trim()
        val fromUrl = runCatching { queryOf(t)?.let { Url.parseQuery(it)["c"] } }.getOrNull()
        val raw = fromUrl ?: t.takeIf { !it.contains("/") }
        val code = raw?.uppercase()?.filter { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }
        return code?.takeIf { it.length in 6..8 }
    }
}
